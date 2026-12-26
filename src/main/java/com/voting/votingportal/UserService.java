package com.voting.votingportal;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Set;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {
    private final UserRepository users;
    private final Pbkdf2PasswordEncoder encoder =
            new Pbkdf2PasswordEncoder("", 16, 600_000, Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
    private static final Set<String> OPTIONS = Set.of("Candidate A", "Candidate B", "Candidate C", "NOTA");

    public UserService(UserRepository users) {
        this.users = users;
    }

    static String normalizeVoterId(String value) {
        return value != null && value.matches("[A-Za-z]{3}[0-9]{7}")
                ? value.toUpperCase(java.util.Locale.ROOT) : null;
    }

    static boolean validPassword(String value) {
        return value != null && value.length() >= 8 && value.length() <= 128 && !value.isBlank();
    }

    public record Details(String name, String voterId, String aadharId, String dob, String gender, String phone) {
        public Details {
            voterId = normalizeVoterId(voterId);
        }

        public boolean valid() {
            if (name == null || name.strip().length() < 2 || name.length() > 100
                    || !name.matches(" *\\p{L}[\\p{L}\\p{M}]*(?:[.'’\\- ] *\\p{L}[\\p{L}\\p{M}]*)*\\.? *")
                    || voterId == null
                    || aadharId == null || !aadharId.matches("[0-9]{12}")
                    || phone == null || !phone.matches("[6-9][0-9]{9}")
                    || gender == null || !Set.of("Male","Female","Other").contains(gender)
                    || dob == null || !dob.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) return false;
            try {
                LocalDate birth = LocalDate.parse(dob);
                return birth.getYear() >= 1900 && !birth.isAfter(LocalDate.now().minusYears(18));
            } catch (DateTimeParseException ex) {
                return false;
            }
        }
    }

    public void register(Details details, String password) {
        if (details == null || !details.valid() || !validPassword(password)) {
            throw new IllegalArgumentException();
        }
        User user = new User();
        user.setName(details.name().strip());
        user.setVoterId(details.voterId());
        user.setAadharId(details.aadharId());
        user.setDob(details.dob());
        user.setGender(details.gender());
        user.setPhone(details.phone());
        user.setPassword(encoder.encode(password));
        users.saveAndFlush(user);
    }

    public Long authenticate(LoginRequest request) {
        String voterId = normalizeVoterId(request.voterId());
        if (voterId == null
                || request.aadharId() == null || !request.aadharId().matches("[0-9]{12}")
                || !validPassword(request.password())) return null;
        return users.findByVoterId(voterId)
                .filter(user -> user.getAadharId().equals(request.aadharId()))
                .filter(user -> encoder.matches(request.password(), user.getPassword()))
                .map(User::getUserId).orElse(null);
    }

    @Transactional
    public boolean vote(long userId, String candidate) {
        if (candidate == null || !OPTIONS.contains(candidate)) throw new IllegalArgumentException();
        // InnoDB locks this row until commit. A competing update rechecks the predicate.
        if (users.markParticipation(userId) == 0) return false;
        if (users.insertBallot(candidate) != 1) throw new IllegalStateException("Ballot insert failed");
        return true;
    }
}
