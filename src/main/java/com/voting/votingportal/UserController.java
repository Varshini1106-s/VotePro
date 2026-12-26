package com.voting.votingportal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.voting.votingportal.UserService.Details;

@RestController
@RequestMapping("/api")
public class UserController {
    private final UserService service;

    public UserController(UserService service) {
        this.service = service;
    }

    // Keep the two-step registration draft in the short-lived server session.
    @PostMapping(value = "/draft", consumes = "application/json")
    public void draft(@RequestBody Details details, HttpSession session) {
        if (!details.valid()) throw new IllegalArgumentException();
        session.setAttribute("draft", details);
    }

    @GetMapping("/draft")
    public ResponseEntity<Details> draft(HttpSession session) {
        Details details = (Details) session.getAttribute("draft");
        return details == null ? ResponseEntity.notFound().build()
                : ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(details);
    }

    public record Registration(String password, String confirmPassword) {}

    @PostMapping(value = "/register", consumes = "application/json")
    public ResponseEntity<String> register(@RequestBody Registration registration, HttpSession session) {
        if (registration.password() == null || !registration.password().equals(registration.confirmPassword())) {
            return ResponseEntity.badRequest().body("Passwords must match exactly.");
        }
        try {
            service.register((Details) session.getAttribute("draft"), registration.password());
        } catch (DataIntegrityViolationException ex) {
            return ResponseEntity.status(409).body("Registration conflict. Check your demo identifiers.");
        }
        session.invalidate();
        return ResponseEntity.status(201).body("Registration successful!");
    }

    @PostMapping(value = "/login", consumes = "application/json")
    public ResponseEntity<String> login(@RequestBody LoginRequest credentials, HttpServletRequest request) {
        HttpSession previous = request.getSession(false);
        if (previous != null) previous.invalidate();
        Long id = service.authenticate(credentials);
        if (id == null) return ResponseEntity.status(401).body("Invalid credentials.");
        request.getSession(true).setAttribute("userId", id);
        return ResponseEntity.ok("Login successful!");
    }

    @GetMapping("/session")
    public ResponseEntity<Void> session(@SessionAttribute(required = false) Long userId) {
        return ResponseEntity.status(userId == null ? 401 : 204).build();
    }

    @PostMapping(value = "/vote", consumes = "application/json")
    public ResponseEntity<String> vote(@SessionAttribute(required = false) Long userId,
                                       @RequestBody VoteRequest request) {
        if (userId == null) return ResponseEntity.status(401).body("Please sign in.");
        if (!service.vote(userId, request.candidate())) return ResponseEntity.status(409).body("Already voted.");
        return ResponseEntity.status(201).body("Vote recorded.");
    }

    @PostMapping(value = "/logout", consumes = "application/json")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) session.invalidate();
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<String> invalid() {
        return ResponseEntity.badRequest().body("Check all details, age (18+) and password length (8–128).");
    }
}
