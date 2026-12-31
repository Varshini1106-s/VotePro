package com.voting.votingportal.admin;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin")
public class AdminAuthController {
    private final AdminAuthService auth;
    private final AdminUserRepository admins;
    private final AuditLogRepository auditLogs;
    private final SystemSettingRepository settings;
    private final AuditService audit;

    public AdminAuthController(AdminAuthService auth,
                               AdminUserRepository admins,
                               AuditLogRepository auditLogs,
                               SystemSettingRepository settings,
                               AuditService audit) {
        this.auth = auth;
        this.admins = admins;
        this.auditLogs = auditLogs;
        this.settings = settings;
        this.audit = audit;
    }

    @GetMapping("/auth/me")
    public ResponseEntity<Map<String, Object>> me(HttpServletRequest request) {
        HttpSession session = request.getSession(true);
        String csrf = auth.ensureCsrfToken(session);
        boolean pending2fa = session.getAttribute(AdminAuthService.SESSION_PENDING_2FA_ADMIN_ID) instanceof Long;
        if (!(session.getAttribute(AdminAuthService.SESSION_ADMIN_ID) instanceof Long adminId)) {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(Map.of(
                            "authenticated", false,
                            "pendingTwoFactor", pending2fa,
                            "csrfToken", csrf,
                            "hasAdminAccounts", admins.countByActiveTrue() > 0
                    ));
        }
        AdminUser admin = admins.findById(adminId).filter(AdminUser::isActive).orElse(null);
        if (admin == null) {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(Map.of("authenticated", false, "pendingTwoFactor", false, "csrfToken", csrf));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("authenticated", true);
        body.put("pendingTwoFactor", false);
        body.put("csrfToken", csrf);
        body.put("adminId", admin.getAdminId());
        body.put("username", admin.getUsername());
        body.put("displayName", admin.getDisplayName());
        body.put("role", admin.getRole());
        body.put("totpEnabled", admin.isTotpEnabled());
        body.put("lastLoginAt", admin.getLastLoginAt());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PostMapping("/auth/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody Map<String, String> body, HttpServletRequest request) {
        var outcome = auth.login(body.get("username"), body.get("password"), request);
        String csrf = auth.ensureCsrfToken(request.getSession(false));
        if (outcome.requiresTwoFactor()) {
            return ResponseEntity.ok(Map.of(
                    "authenticated", false,
                    "requiresTwoFactor", true,
                    "csrfToken", csrf
            ));
        }
        return ResponseEntity.ok(Map.of(
                "authenticated", true,
                "requiresTwoFactor", false,
                "csrfToken", csrf,
                "role", outcome.admin().getRole(),
                "username", outcome.admin().getUsername()
        ));
    }

    @PostMapping("/auth/2fa/verify")
    public ResponseEntity<Map<String, Object>> verify2fa(@RequestBody Map<String, String> body, HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser admin = auth.verifyTwoFactor(body.get("code"), body.get("recoveryCode"), request);
        String csrf = auth.ensureCsrfToken(request.getSession(false));
        return ResponseEntity.ok(Map.of(
                "authenticated", true,
                "csrfToken", csrf,
                "role", admin.getRole(),
                "username", admin.getUsername()
        ));
    }

    @PostMapping("/auth/reauth")
    public ResponseEntity<Map<String, Object>> reauth(@RequestBody Map<String, String> body, HttpServletRequest request) {
        auth.verifyCsrf(request);
        auth.reauthenticate(request, body.get("password"), body.get("totpCode"));
        return ResponseEntity.ok(Map.of("reauthenticated", true));
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        auth.verifyCsrf(request);
        auth.logout(request);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/security/change-password")
    public ResponseEntity<Map<String, String>> changePassword(@RequestBody Map<String, String> body,
                                                              HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser admin = auth.requireRecentReauth(request);
        auth.changePassword(admin, body.get("currentPassword"), body.get("newPassword"));
        return ResponseEntity.ok(Map.of("message", "Password updated successfully."));
    }

    @PostMapping("/security/2fa/enroll")
    public ResponseEntity<Map<String, Object>> enroll2fa(HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser admin = auth.requireRecentReauth(request);
        return ResponseEntity.ok(auth.beginTotpEnrollment(admin));
    }

    @PostMapping("/security/2fa/confirm")
    public ResponseEntity<Map<String, Object>> confirm2fa(@RequestBody Map<String, String> body,
                                                          HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser admin = auth.requireAdmin(request);
        List<String> recoveryCodes = auth.confirmTotpEnrollment(admin, body.get("code"));
        return ResponseEntity.ok(Map.of("totpEnabled", true, "recoveryCodes", recoveryCodes));
    }

    @PostMapping("/security/2fa/disable")
    public ResponseEntity<Map<String, Object>> disable2fa(HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser admin = auth.requireRecentReauth(request);
        auth.disableTotp(admin);
        return ResponseEntity.ok(Map.of("totpEnabled", false));
    }

    @GetMapping("/security/admins")
    public ResponseEntity<List<Map<String, Object>>> listAdmins(HttpServletRequest request) {
        auth.requireAdmin(request);
        List<Map<String, Object>> out = new ArrayList<>();
        for (AdminUser a : admins.findAll()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("adminId", a.getAdminId());
            m.put("username", a.getUsername());
            m.put("displayName", a.getDisplayName());
            m.put("role", a.getRole());
            m.put("totpEnabled", a.isTotpEnabled());
            m.put("active", a.isActive());
            m.put("lastLoginAt", a.getLastLoginAt());
            out.add(m);
        }
        return ResponseEntity.ok(out);
    }

    @PostMapping("/security/admins")
    public ResponseEntity<Map<String, Object>> createAdmin(@RequestBody Map<String, String> body,
                                                           HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireRecentReauth(request);
        AdminUser created = auth.createAdminAccount(actor, body.get("username"), body.get("displayName"),
                body.get("role"), body.get("password"));
        return ResponseEntity.status(201).body(Map.of(
                "adminId", created.getAdminId(),
                "username", created.getUsername(),
                "role", created.getRole()
        ));
    }

    @GetMapping("/audit-logs")
    public ResponseEntity<Map<String, Object>> auditLogs(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String actorType,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest request) {
        auth.requireAdmin(request);
        var result = auditLogs.search(q, action, actorType, PageRequest.of(Math.max(0, page), Math.min(50, Math.max(1, size))));
        return ResponseEntity.ok(Map.of(
                "items", result.getContent(),
                "totalElements", result.getTotalElements(),
                "totalPages", result.getTotalPages(),
                "page", result.getNumber()
        ));
    }

    @GetMapping("/settings")
    public ResponseEntity<Map<String, String>> getSettings(HttpServletRequest request) {
        auth.requireAdmin(request);
        Map<String, String> out = new LinkedHashMap<>();
        settings.findAll().forEach(s -> out.put(s.getSettingKey(), s.getSettingValue()));
        return ResponseEntity.ok(out);
    }

    @PutMapping("/settings")
    public ResponseEntity<Map<String, String>> updateSettings(@RequestBody Map<String, String> body,
                                                              HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireRecentReauth(request);
        for (var entry : body.entrySet()) {
            if (entry.getKey() == null || entry.getKey().length() > 64 || entry.getValue() == null) continue;
            SystemSetting s = settings.findById(entry.getKey()).orElse(new SystemSetting());
            s.setSettingKey(entry.getKey().trim());
            s.setSettingValue(entry.getValue().trim());
            s.setUpdatedBy(actor.getUsername());
            settings.save(s);
        }
        audit.logAdmin(actor, "SETTINGS_UPDATED", "SETTINGS", "system",
                "Updated " + body.size() + " system setting(s).");
        return getSettings(request);
    }
}
