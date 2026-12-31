package com.voting.votingportal.admin;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminAuthService {
    public static final String SESSION_ADMIN_ID = "adminId";
    public static final String SESSION_ADMIN_ROLE = "adminRole";
    public static final String SESSION_ADMIN_USERNAME = "adminUsername";
    public static final String SESSION_PENDING_2FA_ADMIN_ID = "pending2faAdminId";
    public static final String SESSION_REAUTH_AT = "adminReauthAt";
    public static final String SESSION_CSRF = "adminCsrfToken";

    private static final int DEFAULT_MAX_FAILED = 5;
    private static final int DEFAULT_LOCKOUT_MINUTES = 15;
    private static final Duration REAUTH_WINDOW = Duration.ofMinutes(5);

    private final AdminUserRepository admins;
    private final SystemSettingRepository settings;
    private final TotpService totp;
    private final AuditService audit;
    private final SecureRandom random = new SecureRandom();
    private final Pbkdf2PasswordEncoder encoder =
            new Pbkdf2PasswordEncoder("", 16, 600_000, Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);

    public AdminAuthService(AdminUserRepository admins,
                            SystemSettingRepository settings,
                            TotpService totp,
                            AuditService audit) {
        this.admins = admins;
        this.settings = settings;
        this.totp = totp;
        this.audit = audit;
    }

    /**
     * Bootstrap initial admin account only from environment variables (never hardcoded).
     */
    @PostConstruct
    public void bootstrapFromEnv() {
        String username = System.getenv("VOTEPRO_ADMIN_USERNAME");
        String password = System.getenv("VOTEPRO_ADMIN_PASSWORD");
        if (username == null || username.isBlank() || password == null || password.length() < 12) {
            return;
        }
        String cleanUser = username.trim();
        if (admins.findByUsernameIgnoreCase(cleanUser).isEmpty()) {
            AdminUser admin = new AdminUser();
            admin.setUsername(cleanUser);
            admin.setDisplayName("System Administrator");
            admin.setRole("ADMIN");
            admin.setPasswordHash(encoder.encode(password));
            admin.setActive(true);
            admins.save(admin);
            audit.log("SYSTEM", null, "bootstrap", "ADMIN_BOOTSTRAP", "ADMIN", cleanUser,
                    "Bootstrapped initial administrator account from environment configuration.", null);
        }
    }

    public String ensureCsrfToken(HttpSession session) {
        Object token = session.getAttribute(SESSION_CSRF);
        if (token instanceof String s && !s.isBlank()) {
            return s;
        }
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        String created = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        session.setAttribute(SESSION_CSRF, created);
        return created;
    }

    public void verifyCsrf(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            throw new AdminException(HttpStatus.FORBIDDEN, "CSRF_MISSING", "Missing session for CSRF verification.");
        }
        String expected = (String) session.getAttribute(SESSION_CSRF);
        String actual = request.getHeader("X-CSRF-TOKEN");
        if (expected == null || actual == null || !expected.equals(actual)) {
            throw new AdminException(HttpStatus.FORBIDDEN, "CSRF_INVALID", "Invalid or missing CSRF token.");
        }
    }

    public record LoginOutcome(boolean requiresTwoFactor, AdminUser admin) {}

    @Transactional(noRollbackFor = AdminException.class)
    public LoginOutcome login(String username, String password, HttpServletRequest request) {
        HttpSession prev = request.getSession(false);
        if (prev != null) prev.invalidate();

        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw new AdminException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid administrator credentials.");
        }
        AdminUser admin = admins.findByUsernameIgnoreCase(username.trim()).orElse(null);
        if (admin == null || !admin.isActive()) {
            audit.log("ADMIN", null, username.trim(), "ADMIN_LOGIN_FAILED", "ADMIN", username.trim(),
                    "Failed login attempt for unknown or inactive administrator.", null);
            throw new AdminException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid administrator credentials.");
        }
        Instant now = Instant.now();
        if (admin.getLockedUntil() != null && admin.getLockedUntil().isAfter(now)) {
            audit.logAdmin(admin, "ADMIN_LOGIN_LOCKED", "ADMIN", admin.getUsername(),
                    "Blocked login attempt while account is temporarily locked.");
            throw new AdminException(HttpStatus.LOCKED, "ACCOUNT_LOCKED",
                    "Account temporarily locked due to repeated failed attempts. Try again later.");
        }

        if (!encoder.matches(password, admin.getPasswordHash())) {
            int maxAttempts = getIntSetting("security.max_failed_attempts", DEFAULT_MAX_FAILED);
            int lockMinutes = getIntSetting("security.lockout_minutes", DEFAULT_LOCKOUT_MINUTES);
            int next = admin.getFailedAttempts() + 1;
            admin.setFailedAttempts(next);
            if (next >= maxAttempts) {
                admin.setLockedUntil(now.plus(Duration.ofMinutes(lockMinutes)));
                admin.setFailedAttempts(0);
            }
            admins.save(admin);
            audit.logAdmin(admin, "ADMIN_LOGIN_FAILED", "ADMIN", admin.getUsername(),
                    "Failed administrator password verification.");
            throw new AdminException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid administrator credentials.");
        }

        admin.setFailedAttempts(0);
        admin.setLockedUntil(null);

        HttpSession session = request.getSession(true);
        ensureCsrfToken(session);
        if (admin.isTotpEnabled()) {
            session.setAttribute(SESSION_PENDING_2FA_ADMIN_ID, admin.getAdminId());
            admins.save(admin);
            return new LoginOutcome(true, admin);
        }

        completeSessionLogin(admin, session);
        return new LoginOutcome(false, admin);
    }

    @Transactional(noRollbackFor = AdminException.class)
    public AdminUser verifyTwoFactor(String code, String recoveryCode, HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(SESSION_PENDING_2FA_ADMIN_ID) instanceof Long adminId)) {
            throw new AdminException(HttpStatus.UNAUTHORIZED, "NO_PENDING_2FA", "No pending two-factor challenge.");
        }
        AdminUser admin = admins.findById(adminId)
                .orElseThrow(() -> new AdminException(HttpStatus.UNAUTHORIZED, "INVALID_SESSION", "Administrator not found."));

        boolean ok = false;
        boolean usedRecovery = false;
        if (code != null && !code.isBlank()) {
            ok = totp.verifyCode(admin.getTotpSecret(), code.trim());
        } else if (recoveryCode != null && !recoveryCode.isBlank()) {
            ok = consumeRecoveryCode(admin, recoveryCode);
            usedRecovery = ok;
        }

        if (!ok) {
            audit.logAdmin(admin, "ADMIN_2FA_FAILED", "ADMIN", admin.getUsername(),
                    "Failed two-factor authentication verification.");
            throw new AdminException(HttpStatus.UNAUTHORIZED, "INVALID_2FA", "Invalid verification or recovery code.");
        }

        session.removeAttribute(SESSION_PENDING_2FA_ADMIN_ID);
        completeSessionLogin(admin, session);
        if (usedRecovery) {
            audit.logAdmin(admin, "ADMIN_2FA_RECOVERY_USED", "ADMIN", admin.getUsername(),
                    "Signed in using a one-time 2FA recovery code.");
        }
        return admin;
    }

    private void completeSessionLogin(AdminUser admin, HttpSession session) {
        admin.setLastLoginAt(Instant.now());
        admins.save(admin);
        session.setAttribute(SESSION_ADMIN_ID, admin.getAdminId());
        session.setAttribute(SESSION_ADMIN_ROLE, admin.getRole());
        session.setAttribute(SESSION_ADMIN_USERNAME, admin.getUsername());
        session.setAttribute(SESSION_REAUTH_AT, Instant.now());
        ensureCsrfToken(session);
        audit.logAdmin(admin, "ADMIN_LOGIN", "ADMIN", admin.getUsername(),
                "Administrator signed in (" + admin.getRole() + ").");
    }

    public AdminUser requireAdmin(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(SESSION_ADMIN_ID) instanceof Long adminId)) {
            throw new AdminException(HttpStatus.UNAUTHORIZED, "ADMIN_AUTH_REQUIRED", "Administrator authentication required.");
        }
        AdminUser admin = admins.findById(adminId)
                .filter(AdminUser::isActive)
                .orElseThrow(() -> new AdminException(HttpStatus.UNAUTHORIZED, "ADMIN_AUTH_REQUIRED", "Administrator session invalid."));
        return admin;
    }

    public AdminUser requireWriteAdmin(HttpServletRequest request) {
        AdminUser admin = requireAdmin(request);
        if (!"ADMIN".equals(admin.getRole())) {
            throw new AdminException(HttpStatus.FORBIDDEN, "READ_ONLY_ADMIN",
                    "Read-only administrators cannot perform mutating actions.");
        }
        return admin;
    }

    public AdminUser requireRecentReauth(HttpServletRequest request) {
        AdminUser admin = requireWriteAdmin(request);
        HttpSession session = request.getSession(false);
        Object ts = session != null ? session.getAttribute(SESSION_REAUTH_AT) : null;
        if (!(ts instanceof Instant instant) || instant.plus(REAUTH_WINDOW).isBefore(Instant.now())) {
            throw new AdminException(HttpStatus.PRECONDITION_REQUIRED, "REAUTH_REQUIRED",
                    "Please re-authenticate to confirm this sensitive action.");
        }
        return admin;
    }

    public void reauthenticate(HttpServletRequest request, String password, String totpCode) {
        AdminUser admin = requireAdmin(request);
        if (password == null || !encoder.matches(password, admin.getPasswordHash())) {
            audit.logAdmin(admin, "ADMIN_REAUTH_FAILED", "ADMIN", admin.getUsername(), "Re-authentication password failed.");
            throw new AdminException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Incorrect password.");
        }
        if (admin.isTotpEnabled() && !totp.verifyCode(admin.getTotpSecret(), totpCode)) {
            audit.logAdmin(admin, "ADMIN_REAUTH_FAILED", "ADMIN", admin.getUsername(), "Re-authentication 2FA failed.");
            throw new AdminException(HttpStatus.UNAUTHORIZED, "INVALID_2FA", "Valid 2FA code required.");
        }
        request.getSession(false).setAttribute(SESSION_REAUTH_AT, Instant.now());
        audit.logAdmin(admin, "ADMIN_REAUTH", "ADMIN", admin.getUsername(), "Sensitive action re-authentication succeeded.");
    }

    @Transactional
    public void changePassword(AdminUser admin, String currentPassword, String newPassword) {
        if (currentPassword == null || !encoder.matches(currentPassword, admin.getPasswordHash())) {
            throw new AdminException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Current password is incorrect.");
        }
        if (newPassword == null || newPassword.length() < 12 || newPassword.length() > 128 || newPassword.isBlank()) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "WEAK_PASSWORD", "New password must be 12–128 non-blank characters.");
        }
        admin.setPasswordHash(encoder.encode(newPassword));
        admins.save(admin);
        audit.logAdmin(admin, "ADMIN_PASSWORD_CHANGED", "ADMIN", admin.getUsername(), "Administrator password updated.");
    }

    @Transactional
    public Map<String, Object> beginTotpEnrollment(AdminUser admin) {
        if (admin.isTotpEnabled()) {
            throw new AdminException(HttpStatus.CONFLICT, "ALREADY_ENABLED",
                    "Two-factor authentication is already enabled. Disable it before re-enrolling.");
        }
        String secret = totp.generateSecret();
        admin.setTotpSecret(secret);
        admins.saveAndFlush(admin);
        String otpauthUri = totp.buildOtpAuthUri("VotePro", admin.getUsername(), secret);
        audit.logAdmin(admin, "ADMIN_2FA_ENROLL_STARTED", "ADMIN", admin.getUsername(),
                "Generated new pending TOTP enrollment key.");
        return Map.of(
                "secret", secret,
                "otpauthUri", otpauthUri,
                "qrSvg", totp.buildQrSvg(otpauthUri)
        );
    }

    @Transactional
    public List<String> confirmTotpEnrollment(AdminUser admin, String code) {
        if (admin.isTotpEnabled()) {
            throw new AdminException(HttpStatus.CONFLICT, "ALREADY_ENABLED",
                    "Two-factor authentication is already enabled.");
        }
        if (admin.getTotpSecret() == null || admin.getTotpSecret().isBlank()) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "NO_PENDING_ENROLLMENT",
                    "No active enrollment key found. Click Enroll TOTP 2FA or Regenerate Key first.");
        }
        if (code == null || !code.trim().matches("\\d{6}")) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_2FA_FORMAT",
                    "Enter a 6-digit numerical verification code.");
        }
        if (!totp.verifyCode(admin.getTotpSecret(), code.trim())) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_2FA",
                    "Verification code is invalid or expired. Check your authenticator clock and try again.");
        }
        List<String> recoveryCodes = totp.generateRecoveryCodes(8);
        List<String> hashes = recoveryCodes.stream().map(totp::hashRecoveryCode).toList();
        admin.setTotpEnabled(true);
        admin.setTotpRecoveryHashes(String.join(",", hashes));
        admins.saveAndFlush(admin);
        audit.logAdmin(admin, "ADMIN_2FA_ENABLED", "ADMIN", admin.getUsername(), "Enabled TOTP two-factor authentication.");
        return recoveryCodes;
    }

    @Transactional
    public void disableTotp(AdminUser admin) {
        admin.setTotpEnabled(false);
        admin.setTotpSecret(null);
        admin.setTotpRecoveryHashes(null);
        admins.save(admin);
        audit.logAdmin(admin, "ADMIN_2FA_DISABLED", "ADMIN", admin.getUsername(), "Disabled TOTP two-factor authentication.");
    }

    @Transactional
    public AdminUser createAdminAccount(AdminUser actor, String username, String displayName, String role, String password) {
        if (username == null || !username.matches("[A-Za-z0-9._-]{3,40}")) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_USERNAME", "Username must be 3–40 alphanumeric/._- characters.");
        }
        if (admins.findByUsernameIgnoreCase(username).isPresent()) {
            throw new AdminException(HttpStatus.CONFLICT, "USERNAME_EXISTS", "Administrator username already exists.");
        }
        if (role == null || !Set.of("ADMIN", "READ_ONLY_ADMIN").contains(role)) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_ROLE", "Role must be ADMIN or READ_ONLY_ADMIN.");
        }
        if (password == null || password.length() < 12 || password.length() > 128 || password.isBlank()) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "WEAK_PASSWORD", "Password must be 12–128 non-blank characters.");
        }
        AdminUser created = new AdminUser();
        created.setUsername(username.trim());
        created.setDisplayName(displayName == null || displayName.isBlank() ? username.trim() : displayName.trim());
        created.setRole(role);
        created.setPasswordHash(encoder.encode(password));
        created.setActive(true);
        admins.save(created);
        audit.logAdmin(actor, "ADMIN_ACCOUNT_CREATED", "ADMIN", created.getUsername(),
                "Created administrator account " + created.getUsername() + " (" + role + ").");
        return created;
    }

    public void logout(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            Object username = session.getAttribute(SESSION_ADMIN_USERNAME);
            Object id = session.getAttribute(SESSION_ADMIN_ID);
            if (username instanceof String u) {
                audit.log("ADMIN", id instanceof Long l ? l : null, u, "ADMIN_LOGOUT", "ADMIN", u,
                        "Administrator signed out.", null);
            }
            session.invalidate();
        }
    }

    private boolean consumeRecoveryCode(AdminUser admin, String code) {
        if (admin.getTotpRecoveryHashes() == null || admin.getTotpRecoveryHashes().isBlank()) return false;
        String targetHash = totp.hashRecoveryCode(code);
        List<String> list = new ArrayList<>(Arrays.asList(admin.getTotpRecoveryHashes().split(",")));
        boolean removed = list.removeIf(h -> h.equals(targetHash));
        if (removed) {
            admin.setTotpRecoveryHashes(String.join(",", list));
            admins.save(admin);
        }
        return removed;
    }

    private int getIntSetting(String key, int fallback) {
        return settings.findById(key)
                .map(SystemSetting::getSettingValue)
                .map(v -> {
                    try { return Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return fallback; }
                })
                .orElse(fallback);
    }
}
