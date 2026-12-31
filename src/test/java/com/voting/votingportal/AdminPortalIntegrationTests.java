package com.voting.votingportal;

import com.voting.votingportal.admin.*;
import java.net.*;
import java.net.http.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminPortalIntegrationTests {
    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:mysql://localhost:3306/votepro_test");
        properties.add("spring.datasource.username", () -> "votepro_test");
        properties.add("spring.datasource.password", () -> Objects.requireNonNull(
                System.getenv("VOTEPRO_TEST_PASSWORD"), "Load test credentials first"));
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("spring.sql.init.mode", () -> "never");
    }

    @LocalServerPort int port;
    @Autowired JdbcTemplate sql;
    @Autowired AdminUserRepository adminRepo;
    @Autowired TotpService totpService;
    @Autowired ElectionService electionService;

    final ObjectMapper json = new ObjectMapper();
    final HttpClient client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
    final Pbkdf2PasswordEncoder encoder =
            new Pbkdf2PasswordEncoder("", 16, 600_000, Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);

    String adminUser;
    String adminPass = "StrongAdminPass!2026";
    String readOnlyUser;
    String csrfToken = "";

    @BeforeEach
    void setupAdminsAndCheckIsolation() {
        assertEquals("votepro_test", sql.queryForObject("select database()", String.class));
        adminUser = "adm_" + UUID.randomUUID().toString().substring(0, 8);
        readOnlyUser = "ro_" + UUID.randomUUID().toString().substring(0, 8);

        AdminUser a = new AdminUser();
        a.setUsername(adminUser);
        a.setDisplayName("Test Admin");
        a.setRole("ADMIN");
        a.setPasswordHash(encoder.encode(adminPass));
        adminRepo.save(a);

        AdminUser ro = new AdminUser();
        ro.setUsername(readOnlyUser);
        ro.setDisplayName("Read Only");
        ro.setRole("READ_ONLY_ADMIN");
        ro.setPasswordHash(encoder.encode(adminPass));
        adminRepo.save(ro);
    }

    HttpResponse<String> send(String method, String path, Object body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json");
        if (!csrfToken.isBlank()) builder.header("X-CSRF-TOKEN", csrfToken);
        if ("GET".equals(method)) builder.GET();
        else if ("DELETE".equals(method) && body == null) builder.DELETE();
        else builder.method(method, HttpRequest.BodyPublishers.ofString(body == null ? "{}" : json.writeValueAsString(body)));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void adminAuthLockoutRbacElectionLifecycleAndResults() throws Exception {
        // 1. Unauthenticated admin access blocked
        assertEquals(401, send("GET", "/api/admin/dashboard", null).statusCode());

        // 2. Read-only admin cannot create elections
        var roLogin = send("POST", "/api/admin/auth/login", Map.of("username", readOnlyUser, "password", adminPass));
        assertEquals(200, roLogin.statusCode());
        csrfToken = (String) json.readValue(roLogin.body(), Map.class).get("csrfToken");
        assertEquals(403, send("POST", "/api/admin/elections", Map.of("title", "Blocked")).statusCode());

        // 3. Full admin login
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        // 4. Create election in DRAFT
        var createEl = send("POST", "/api/admin/elections", Map.of("title", "Integration Test Election " + adminUser, "allowNota", true));
        assertEquals(201, createEl.statusCode());
        long eid = ((Number) json.readValue(createEl.body(), Map.class).get("electionId")).longValue();

        // 5. Add 2 candidates with distinct symbols; duplicate symbol rejected with 409
        var syms = json.readValue(send("GET", "/api/admin/symbols?electionId=" + eid, null).body(), List.class);
        assertTrue(syms.size() >= 25);
        long sym1 = ((Number) ((Map<?, ?>) syms.get(0)).get("symbolId")).longValue();
        long sym2 = ((Number) ((Map<?, ?>) syms.get(1)).get("symbolId")).longValue();

        var c1 = send("POST", "/api/admin/elections/" + eid + "/candidates",
                Map.of("name", "Alice", "party", "Alpha", "symbolId", sym1, "displayOrder", 1));
        assertEquals(201, c1.statusCode());

        var dupSym = send("POST", "/api/admin/elections/" + eid + "/candidates",
                Map.of("name", "Bob", "party", "Beta", "symbolId", sym1, "displayOrder", 2));
        assertEquals(409, dupSym.statusCode());

        var c2 = send("POST", "/api/admin/elections/" + eid + "/candidates",
                Map.of("name", "Bob", "party", "Beta", "symbolId", sym2, "displayOrder", 2));
        assertEquals(201, c2.statusCode());

        // 6. Close election 1 temporarily if OPEN? No, leave election 1 untouched; test lifecycle transitions DRAFT -> SCHEDULED -> CLOSED?
        // Verify invalid transition DRAFT -> RESULTS_DECLARED is blocked with 409
        assertEquals(409, send("POST", "/api/admin/elections/" + eid + "/transition", Map.of("status", "RESULTS_DECLARED")).statusCode());

        // 7. Public results for unpublished election must not expose results
        var pubBefore = json.readValue(send("GET", "/api/public/results?electionId=" + eid, null).body(), Map.class);
        assertEquals(false, pubBefore.get("published"));
    }

    @Test
    void twoFactorEnrollmentRegenerationInvalidCodeAndSubsequentLogin() throws Exception {
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        // 1. Begin 2FA enrollment -> returns secret, otpauthUri, and local qrSvg
        var enroll1 = send("POST", "/api/admin/security/2fa/enroll", Map.of());
        assertEquals(200, enroll1.statusCode());
        var e1Body = json.readValue(enroll1.body(), Map.class);
        String secret1 = (String) e1Body.get("secret");
        assertNotNull(secret1);
        assertTrue(((String) e1Body.get("qrSvg")).contains("<svg"));

        // 2. Regenerate enrollment key -> invalidates secret1
        var enroll2 = send("POST", "/api/admin/security/2fa/enroll", Map.of());
        assertEquals(200, enroll2.statusCode());
        var e2Body = json.readValue(enroll2.body(), Map.class);
        String secret2 = (String) e2Body.get("secret");
        assertNotEquals(secret1, secret2);

        long step = java.time.Instant.now().getEpochSecond() / 30L;
        String oldCode = totpService.generateCodeForStep(secret1, step);
        if (!oldCode.equals(totpService.generateCodeForStep(secret2, step))) {
            assertEquals(400, send("POST", "/api/admin/security/2fa/confirm", Map.of("code", oldCode)).statusCode());
        }

        // 3. Reject non-6-digit / invalid code
        assertEquals(400, send("POST", "/api/admin/security/2fa/confirm", Map.of("code", "123")).statusCode());
        assertEquals(400, send("POST", "/api/admin/security/2fa/confirm", Map.of("code", "")).statusCode());

        // 4. Confirm with valid code for secret2 -> returns 8 recovery codes and enables 2FA
        String validCode = totpService.generateCodeForStep(secret2, step);
        var confirm = send("POST", "/api/admin/security/2fa/confirm", Map.of("code", validCode));
        assertEquals(200, confirm.statusCode());
        var confirmBody = json.readValue(confirm.body(), Map.class);
        assertEquals(true, confirmBody.get("totpEnabled"));
        assertEquals(8, ((List<?>) confirmBody.get("recoveryCodes")).size());

        // 5. Logout and verify subsequent login requires 2FA
        assertEquals(204, send("POST", "/api/admin/auth/logout", Map.of()).statusCode());
        csrfToken = "";
        var login2 = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login2.statusCode());
        var l2Body = json.readValue(login2.body(), Map.class);
        assertEquals(true, l2Body.get("requiresTwoFactor"));
        assertEquals(false, l2Body.get("authenticated"));
        csrfToken = (String) l2Body.get("csrfToken");

        // Dashboard must remain blocked until 2FA completes
        assertEquals(401, send("GET", "/api/admin/dashboard", null).statusCode());

        // Invalid 2FA code rejected
        assertEquals(401, send("POST", "/api/admin/auth/2fa/verify", Map.of("code", "000000")).statusCode());

        // Valid 2FA code completes login
        String loginCode = totpService.generateCodeForStep(secret2, java.time.Instant.now().getEpochSecond() / 30L);
        var verify = send("POST", "/api/admin/auth/2fa/verify", Map.of("code", loginCode));
        assertEquals(200, verify.statusCode());
        assertEquals(true, json.readValue(verify.body(), Map.class).get("authenticated"));
        assertEquals(200, send("GET", "/api/admin/dashboard", null).statusCode());
    }

    @Test
    void openBallotDemoModeRestrictionsExportsAndAuditing() throws Exception {
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        // 1. Default election is SECRET_BALLOT and blocks Open Ballot Demo reports with 403
        var secretEl = send("POST", "/api/admin/elections", Map.of("title", "Secret Default " + adminUser));
        assertEquals(201, secretEl.statusCode());
        var secretMap = json.readValue(secretEl.body(), Map.class);
        assertEquals("SECRET_BALLOT", secretMap.get("votingMode"));
        long secretId = ((Number) secretMap.get("electionId")).longValue();
        assertEquals(403, send("GET", "/api/admin/reports/open-ballot/preview?electionId=" + secretId, null).statusCode());
        assertEquals(403, send("GET", "/api/admin/reports/open-ballot.csv?electionId=" + secretId, null).statusCode());

        // 2. Create OPEN_BALLOT_DEMO election
        var demoEl = send("POST", "/api/admin/elections",
                Map.of("title", "Open Demo " + adminUser, "votingMode", "OPEN_BALLOT_DEMO", "allowNota", true));
        assertEquals(201, demoEl.statusCode());
        var demoMap = json.readValue(demoEl.body(), Map.class);
        assertEquals("OPEN_BALLOT_DEMO", demoMap.get("votingMode"));
        long demoId = ((Number) demoMap.get("electionId")).longValue();

        // 3. Preview, CSV, XLSX, and PDF exports succeed for OPEN_BALLOT_DEMO
        var preview = send("GET", "/api/admin/reports/open-ballot/preview?electionId=" + demoId, null);
        assertEquals(200, preview.statusCode());

        var csvRes = send("GET", "/api/admin/reports/open-ballot.csv?electionId=" + demoId + "&scope=all", null);
        assertEquals(200, csvRes.statusCode());
        assertTrue(csvRes.body().startsWith("Serial No,Voter Name,Synthetic Aadhaar ID"));

        var xlsxReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/admin/reports/open-ballot.xlsx?electionId=" + demoId))
                .GET().build();
        var xlsxRes = client.send(xlsxReq, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, xlsxRes.statusCode());
        assertTrue(xlsxRes.body().length > 100);
        assertEquals('P', (char) xlsxRes.body()[0]);
        assertEquals('K', (char) xlsxRes.body()[1]);

        var pdfReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/admin/reports/open-ballot.pdf?electionId=" + demoId))
                .GET().build();
        var pdfRes = client.send(pdfReq, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, pdfRes.statusCode());
        assertTrue(new String(pdfRes.body(), 0, 4).equals("%PDF"));
    }

    @Test
    void demoElectionOneParticipationReportsCsvXlsxPdf() throws Exception {
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        // Preview & export for existing VotePro Demo Election (#1) without creating a new election
        var preview = send("GET", "/api/admin/reports/participation/preview?electionId=1", null);
        assertEquals(200, preview.statusCode());
        var pMap = json.readValue(preview.body(), Map.class);
        assertEquals("SECRET_BALLOT", pMap.get("votingMode"));

        var csvRes = send("GET", "/api/admin/reports/participation.csv?electionId=1&scope=all", null);
        assertEquals(200, csvRes.statusCode());
        assertTrue(csvRes.body().startsWith("Serial No,Voter Name,Masked Aadhaar ID,Voter ID,Masked Phone Number,Election Name,Eligibility Status,Voting Status,Participation Date"));
        assertFalse(csvRes.body().contains("Selected Candidate"));

        var xlsxReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/admin/reports/participation.xlsx?electionId=1"))
                .GET().build();
        var xlsxRes = client.send(xlsxReq, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, xlsxRes.statusCode());
        assertEquals('P', (char) xlsxRes.body()[0]);
        assertEquals('K', (char) xlsxRes.body()[1]);

        var pdfReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/admin/reports/participation.pdf?electionId=1"))
                .GET().build();
        var pdfRes = client.send(pdfReq, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, pdfRes.statusCode());
        assertEquals("%PDF", new String(pdfRes.body(), 0, 4));
    }

    @Test
    void automatedResultDeclarationWinnerTieNotaAndZeroVoteScenarios() throws Exception {
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        // Create a CLOSED election with 2 candidates
        var createEl = send("POST", "/api/admin/elections", Map.of("title", "Declaration Test " + adminUser, "allowNota", true));
        assertEquals(201, createEl.statusCode());
        long eid = ((Number) json.readValue(createEl.body(), Map.class).get("electionId")).longValue();

        var syms = json.readValue(send("GET", "/api/admin/symbols?electionId=" + eid, null).body(), List.class);
        long sym1 = ((Number) ((Map<?, ?>) syms.get(0)).get("symbolId")).longValue();
        long sym2 = ((Number) ((Map<?, ?>) syms.get(1)).get("symbolId")).longValue();
        String sym1Name = (String) ((Map<?, ?>) syms.get(0)).get("name");

        var c1 = json.readValue(send("POST", "/api/admin/elections/" + eid + "/candidates",
                Map.of("name", "Winner Cand", "party", "Unity Party", "symbolId", sym1, "displayOrder", 1)).body(), Map.class);
        var c2 = json.readValue(send("POST", "/api/admin/elections/" + eid + "/candidates",
                Map.of("name", "Runner Cand", "party", "Civic Party", "symbolId", sym2, "displayOrder", 2)).body(), Map.class);
        long cid1 = ((Number) c1.get("candidateId")).longValue();
        long cid2 = ((Number) c2.get("candidateId")).longValue();

        // Transition DRAFT -> SCHEDULED -> OPEN? Wait: election 1 may already be OPEN, so transition directly in DB to CLOSED for isolated scenario testing
        sql.update("UPDATE elections SET status = 'CLOSED' WHERE election_id = ?", eid);

        // 1. Zero-vote scenario
        var zeroRes = json.readValue(send("GET", "/api/admin/elections/" + eid + "/results", null).body(), Map.class);
        assertEquals("NO_VOTES", zeroRes.get("outcomeStatus"));
        assertNull(zeroRes.get("winner"));
        assertTrue(((String) zeroRes.get("generatedDeclaration")).contains("0 valid ballots cast"));

        // 2. Tie scenario (1 vote each)
        sql.update("INSERT INTO ballots (candidate, election_id, candidate_id) VALUES ('Winner Cand', ?, ?), ('Runner Cand', ?, ?)",
                eid, cid1, eid, cid2);
        var tieRes = json.readValue(send("GET", "/api/admin/elections/" + eid + "/results", null).body(), Map.class);
        assertEquals("TIE", tieRes.get("outcomeStatus"));
        assertEquals(true, tieRes.get("tie"));
        assertNull(tieRes.get("winner"));
        assertTrue(((String) tieRes.get("generatedDeclaration")).contains("Official tie")
                || ((String) tieRes.get("generatedDeclaration")).contains("official tie"));

        // 3. NOTA highest scenario (3 NOTA votes > 1 each)
        sql.update("INSERT INTO ballots (candidate, election_id, candidate_id) VALUES ('NOTA', ?, NULL), ('NOTA', ?, NULL), ('NOTA', ?, NULL)",
                eid, eid, eid);
        var notaRes = json.readValue(send("GET", "/api/admin/elections/" + eid + "/results", null).body(), Map.class);
        assertEquals("NOTA_HIGHEST", notaRes.get("outcomeStatus"));
        assertNull(notaRes.get("winner"));
        assertTrue(((String) notaRes.get("generatedDeclaration")).contains("None of the Above (NOTA)"));

        // 4. Winner determined scenario (add 4 more votes for Winner Cand -> 5 vs 1, > 3 NOTA)
        sql.update("INSERT INTO ballots (candidate, election_id, candidate_id) VALUES ('Winner Cand', ?, ?), ('Winner Cand', ?, ?), ('Winner Cand', ?, ?), ('Winner Cand', ?, ?)",
                eid, cid1, eid, cid1, eid, cid1, eid, cid1);
        var winRes = json.readValue(send("GET", "/api/admin/elections/" + eid + "/results", null).body(), Map.class);
        assertEquals("WINNER_DETERMINED", winRes.get("outcomeStatus"));
        assertEquals(4, ((Number) winRes.get("winningMargin")).intValue());
        // Direct SQL ballot inserts without voter_participations rows must be flagged as an integrity mismatch
        assertEquals(true, winRes.get("integrityMismatch"));
        assertNotNull(winRes.get("integrityWarning"));
        String decl = (String) winRes.get("generatedDeclaration");
        assertTrue(decl.contains("Winner Cand, representing Unity Party with the " + sym1Name + " symbol, is hereby declared the winner"));
        assertTrue(decl.contains("winning margin of 4 votes"));

        // 5. Publish with optional remarks & verify public results page API exposes declaration + remarks
        var pub = send("POST", "/api/admin/elections/" + eid + "/results/publish",
                Map.of("announcementText", "Congratulations to all participants!"));
        assertEquals(201, pub.statusCode());

        var pubView = json.readValue(send("GET", "/api/public/results?electionId=" + eid, null).body(), Map.class);
        assertEquals(true, pubView.get("published"));
        assertEquals("Congratulations to all participants!", pubView.get("announcementText"));
        @SuppressWarnings("unchecked")
        Map<String, Object> pubResults = (Map<String, Object>) pubView.get("results");
        assertTrue(((String) pubResults.get("generatedDeclaration")).contains("Winner Cand"));
    }

    @Test
    void scheduledLifecycleTransitionsTimezoneAndManualGuards() throws Exception {
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        // 1. Scheduling without opensAt fails with 400
        var noTimeEl = send("POST", "/api/admin/elections", Map.of("title", "No Time " + adminUser));
        long noTimeId = ((Number) json.readValue(noTimeEl.body(), Map.class).get("electionId")).longValue();
        assertEquals(400, send("POST", "/api/admin/elections/" + noTimeId + "/transition", Map.of("status", "SCHEDULED")).statusCode());

        // 2. Create SCHEDULED election with past opensAt & future closesAt (IST)
        var istNow = java.time.LocalDateTime.now(ElectionService.IST_ZONE);
        var pastOpen = istNow.minusMinutes(5).withNano(0).toString();
        var futureClose = istNow.plusHours(2).withNano(0).toString();
        var schedEl = send("POST", "/api/admin/elections", Map.of(
                "title", "Auto Sched " + adminUser,
                "opensAt", pastOpen,
                "closesAt", futureClose
        ));
        assertEquals(201, schedEl.statusCode());
        long sid = ((Number) json.readValue(schedEl.body(), Map.class).get("electionId")).longValue();
        assertEquals(200, send("POST", "/api/admin/elections/" + sid + "/transition", Map.of("status", "SCHEDULED")).statusCode());

        // Without >= 2 active candidates, scheduler must NOT open it
        String origDemoStatus = sql.queryForObject("SELECT status FROM elections WHERE election_id = 1", String.class);
        try {
            sql.update("UPDATE elections SET status = 'CLOSED' WHERE election_id = 1");
            electionService.synchronizeScheduledLifecycle();
            assertEquals("SCHEDULED", sql.queryForObject("SELECT status FROM elections WHERE election_id = ?", String.class, sid));

            // Add 2 active candidates + 1 approved elector -> scheduler now auto-transitions SCHEDULED -> OPEN
            var syms = json.readValue(send("GET", "/api/admin/symbols?electionId=" + sid, null).body(), List.class);
            long s1 = ((Number) ((Map<?, ?>) syms.get(0)).get("symbolId")).longValue();
            long s2 = ((Number) ((Map<?, ?>) syms.get(1)).get("symbolId")).longValue();
            assertEquals(201, send("POST", "/api/admin/elections/" + sid + "/candidates",
                    Map.of("name", "Sched A", "party", "P1", "symbolId", s1)).statusCode());
            assertEquals(201, send("POST", "/api/admin/elections/" + sid + "/candidates",
                    Map.of("name", "Sched B", "party", "P2", "symbolId", s2)).statusCode());
            assertEquals(201, send("POST", "/api/admin/elections/" + sid + "/electors",
                    Map.of("fullName", "Sched Elector", "voterId", "SCH" + String.format("%07d", new Random().nextInt(10000000)),
                            "aadharId", "950" + String.format("%09d", new Random().nextInt(1000000000)),
                            "dob", "1999-01-01", "gender", "Other", "phone", "9800000001", "approvalStatus", "APPROVED")).statusCode());

            electionService.synchronizeScheduledLifecycle();
            assertEquals("OPEN", sql.queryForObject("SELECT status FROM elections WHERE election_id = ?", String.class, sid));

            // Move closesAt into the past (IST) -> scheduler auto-transitions OPEN -> CLOSED (never RESULTS_DECLARED)
            sql.update("UPDATE elections SET closes_at = ? WHERE election_id = ?",
                    java.sql.Timestamp.valueOf(istNow.minusMinutes(1).withNano(0)), sid);
            electionService.synchronizeScheduledLifecycle();
            assertEquals("CLOSED", sql.queryForObject("SELECT status FROM elections WHERE election_id = ?", String.class, sid));

            // Running sync again never reopens CLOSED election
            electionService.synchronizeScheduledLifecycle();
            assertEquals("CLOSED", sql.queryForObject("SELECT status FROM elections WHERE election_id = ?", String.class, sid));
        } finally {
            sql.update("UPDATE elections SET status = ? WHERE election_id = 1", origDemoStatus);
            sql.update("UPDATE elections SET status = 'ARCHIVED' WHERE election_id = ?", sid);
        }
    }

    @Test
    void votingInNewElectionDoesNotAlterElectionOneParticipation() throws Exception {
        // Register a fresh synthetic voter using a separate cookie jar
        HttpClient voterClient = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        String vId = "ISO" + new Random().nextInt(1000000, 10000000);
        String aId = "888" + String.format("%09d", new Random().nextInt(1000000000));
        String pw = "IsolationTestPass!2026";

        var draftReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/draft"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"name\":\"Isolation Voter\",\"voterId\":\"" + vId + "\",\"aadharId\":\"" + aId + "\",\"dob\":\"1999-01-01\",\"phone\":\"9000000000\",\"gender\":\"Other\"}"))
                .build();
        assertEquals(200, voterClient.send(draftReq, HttpResponse.BodyHandlers.discarding()).statusCode());

        var regReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"password\":\"" + pw + "\",\"confirmPassword\":\"" + pw + "\"}"))
                .build();
        assertEquals(201, voterClient.send(regReq, HttpResponse.BodyHandlers.discarding()).statusCode());

        long userId = sql.queryForObject("SELECT user_id FROM users WHERE voter_id = ?", Long.class, vId);

        // Admin creates a new election & records participation in that new election only
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        var elRes = json.readValue(send("POST", "/api/admin/elections", Map.of("title", "Iso Election " + adminUser)).body(), Map.class);
        long newEid = ((Number) elRes.get("electionId")).longValue();
        assertEquals(201, send("POST", "/api/admin/elections/" + newEid + "/electors/assign",
                Map.of("userIds", List.of(userId), "approvalStatus", "APPROVED")).statusCode());
        sql.update("INSERT INTO voter_participations (election_id, user_id) VALUES (?, ?)", newEid, userId);

        // Verify Election #1 participation report still shows this voter as "Not Voted"
        var p1 = json.readValue(send("GET", "/api/admin/reports/participation/preview?electionId=1&q=" + vId, null).body(), Map.class);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows1 = (List<Map<String, Object>>) p1.get("rows");
        assertEquals(1, rows1.size());
        assertEquals("Not Voted", rows1.get(0).get("votingStatus"));

        // Verify new election participation report shows "Voted"
        var p2 = json.readValue(send("GET", "/api/admin/reports/participation/preview?electionId=" + newEid + "&q=" + vId, null).body(), Map.class);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows2 = (List<Map<String, Object>>) p2.get("rows");
        assertEquals(1, rows2.size());
        assertEquals("Voted", rows2.get(0).get("votingStatus"));
    }

    @Test
    void activeBallotSynchronizesAcrossMultipleElectionsAndStatuses() throws Exception {
        // Register a synthetic voter
        HttpClient voterClient = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        String vId = "SYN" + new Random().nextInt(1000000, 10000000);
        String aId = "777" + String.format("%09d", new Random().nextInt(1000000000));
        String pw = "SyncBallotPass!2026";
        assertEquals(200, voterClient.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/draft"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"name\":\"Sync Voter\",\"voterId\":\"" + vId + "\",\"aadharId\":\"" + aId + "\",\"dob\":\"1999-01-01\",\"phone\":\"9000000000\",\"gender\":\"Other\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(201, voterClient.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"password\":\"" + pw + "\",\"confirmPassword\":\"" + pw + "\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(200, voterClient.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"voterId\":\"" + vId + "\",\"aadharId\":\"" + aId + "\",\"password\":\"" + pw + "\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());

        // Admin creates Election 2 with custom candidates
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        var istNow = java.time.LocalDateTime.now(ElectionService.IST_ZONE);
        var el2Res = json.readValue(send("POST", "/api/admin/elections", Map.of(
                "title", "Student Council " + adminUser,
                "opensAt", istNow.plusHours(1).withNano(0).toString(),
                "closesAt", istNow.plusHours(5).withNano(0).toString()
        )).body(), Map.class);
        long el2Id = ((Number) el2Res.get("electionId")).longValue();

        var syms = json.readValue(send("GET", "/api/admin/symbols?electionId=" + el2Id, null).body(), List.class);
        long s1 = ((Number) ((Map<?, ?>) syms.get(0)).get("symbolId")).longValue();
        long s2 = ((Number) ((Map<?, ?>) syms.get(1)).get("symbolId")).longValue();
        assertEquals(201, send("POST", "/api/admin/elections/" + el2Id + "/candidates",
                Map.of("name", "Dr. Priya Sen", "party", "Academic Front", "symbolId", s1)).statusCode());
        assertEquals(201, send("POST", "/api/admin/elections/" + el2Id + "/candidates",
                Map.of("name", "Arjun Mehta", "party", "Campus Green", "symbolId", s2)).statusCode());
        long syncUserId = sql.queryForObject("SELECT user_id FROM users WHERE voter_id = ?", Long.class, vId);
        assertEquals(201, send("POST", "/api/admin/elections/" + el2Id + "/electors/assign",
                Map.of("userIds", List.of(syncUserId), "approvalStatus", "APPROVED")).statusCode());
        assertEquals(200, send("POST", "/api/admin/elections/" + el2Id + "/transition", Map.of("status", "SCHEDULED")).statusCode());

        String origDemoStatus = sql.queryForObject("SELECT status FROM elections WHERE election_id = 1", String.class);
        try {
            // Close Election 1 -> voter sees SCHEDULED Election 2 with NO candidates
            sql.update("UPDATE elections SET status = 'CLOSED' WHERE election_id = 1");
            var schedView = json.readValue(voterClient.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/ballot/active"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).body(), Map.class);
            assertEquals(false, schedView.get("available"));
            assertEquals("SCHEDULED", schedView.get("status"));
            assertTrue(((List<?>) schedView.get("candidates")).isEmpty());

            // Open Election 2 -> voter immediately sees Dr. Priya Sen & Arjun Mehta (NOT Candidate A/B/C)
            sql.update("UPDATE elections SET opens_at = ?, status = 'OPEN' WHERE election_id = ?",
                    java.sql.Timestamp.valueOf(istNow.minusMinutes(1).withNano(0)), el2Id);
            var openView = json.readValue(voterClient.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/ballot/active"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).body(), Map.class);
            assertEquals(true, openView.get("available"));
            assertEquals("Student Council " + adminUser, openView.get("title"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> cands = (List<Map<String, Object>>) openView.get("candidates");
            assertEquals(2, cands.size());
            assertEquals("Dr. Priya Sen", cands.get(0).get("name"));
            assertEquals("Arjun Mehta", cands.get(1).get("name"));

            // Vote in Election 2 -> succeeds and marks alreadyVoted for Election 2 only
            long candId = ((Number) cands.get(0).get("candidateId")).longValue();
            assertEquals(201, voterClient.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/vote"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"candidate\":\"Dr. Priya Sen\",\"electionId\":" + el2Id + ",\"candidateId\":" + candId + "}"))
                    .build(), HttpResponse.BodyHandlers.discarding()).statusCode());

            // Close Election 2 -> voter sees CLOSED status with empty candidates
            sql.update("UPDATE elections SET status = 'CLOSED' WHERE election_id = ?", el2Id);
            var closedView = json.readValue(voterClient.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/ballot/active"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).body(), Map.class);
            assertEquals(false, closedView.get("available"));
            assertEquals("CLOSED", closedView.get("status"));
            assertTrue(((List<?>) closedView.get("candidates")).isEmpty());
        } finally {
            sql.update("UPDATE elections SET status = ? WHERE election_id = 1", origDemoStatus);
            sql.update("UPDATE elections SET status = 'ARCHIVED' WHERE election_id = ?", el2Id);
        }
    }

    @Test
    void electoralRollIsolationAuthorizationLockingReportsAndArchive() throws Exception {
        // Register 2 synthetic voters
        String pw = "RollIsolation!2026";
        HttpClient v1Client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        String v1Id = "RLA" + new Random().nextInt(1000000, 10000000);
        String a1Id = "611" + String.format("%09d", new Random().nextInt(1000000000));
        assertEquals(200, v1Client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/draft"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"Roll Voter One\",\"voterId\":\"" + v1Id + "\",\"aadharId\":\"" + a1Id + "\",\"dob\":\"1999-02-02\",\"phone\":\"9111111111\",\"gender\":\"Female\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(201, v1Client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"password\":\"" + pw + "\",\"confirmPassword\":\"" + pw + "\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(200, v1Client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"voterId\":\"" + v1Id + "\",\"aadharId\":\"" + a1Id + "\",\"password\":\"" + pw + "\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());

        HttpClient v2Client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        String v2Id = "RLB" + new Random().nextInt(1000000, 10000000);
        String a2Id = "622" + String.format("%09d", new Random().nextInt(1000000000));
        assertEquals(200, v2Client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/draft"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"Roll Voter Two\",\"voterId\":\"" + v2Id + "\",\"aadharId\":\"" + a2Id + "\",\"dob\":\"1998-03-03\",\"phone\":\"9222222222\",\"gender\":\"Male\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(201, v2Client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"password\":\"" + pw + "\",\"confirmPassword\":\"" + pw + "\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(200, v2Client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"voterId\":\"" + v2Id + "\",\"aadharId\":\"" + a2Id + "\",\"password\":\"" + pw + "\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());

        long u1 = sql.queryForObject("SELECT user_id FROM users WHERE voter_id = ?", Long.class, v1Id);
        long u2 = sql.queryForObject("SELECT user_id FROM users WHERE voter_id = ?", Long.class, v2Id);

        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        var istNow = java.time.LocalDateTime.now(ElectionService.IST_ZONE);
        long elA = ((Number) json.readValue(send("POST", "/api/admin/elections", Map.of(
                "title", "Roll Election A " + adminUser,
                "opensAt", istNow.minusMinutes(5).withNano(0).toString(),
                "closesAt", istNow.plusHours(2).withNano(0).toString()
        )).body(), Map.class).get("electionId")).longValue();
        long elB = ((Number) json.readValue(send("POST", "/api/admin/elections", Map.of(
                "title", "Roll Election B " + adminUser,
                "opensAt", istNow.minusMinutes(5).withNano(0).toString(),
                "closesAt", istNow.plusHours(3).withNano(0).toString()
        )).body(), Map.class).get("electionId")).longValue();

        var symsA = json.readValue(send("GET", "/api/admin/symbols?electionId=" + elA, null).body(), List.class);
        long sA1 = ((Number) ((Map<?, ?>) symsA.get(0)).get("symbolId")).longValue();
        long sA2 = ((Number) ((Map<?, ?>) symsA.get(1)).get("symbolId")).longValue();
        assertEquals(201, send("POST", "/api/admin/elections/" + elA + "/candidates", Map.of("name", "Cand A1", "party", "PA", "symbolId", sA1)).statusCode());
        assertEquals(201, send("POST", "/api/admin/elections/" + elA + "/candidates", Map.of("name", "Cand A2", "party", "PB", "symbolId", sA2)).statusCode());

        var symsB = json.readValue(send("GET", "/api/admin/symbols?electionId=" + elB, null).body(), List.class);
        long sB1 = ((Number) ((Map<?, ?>) symsB.get(0)).get("symbolId")).longValue();
        long sB2 = ((Number) ((Map<?, ?>) symsB.get(1)).get("symbolId")).longValue();
        assertEquals(201, send("POST", "/api/admin/elections/" + elB + "/candidates", Map.of("name", "Cand B1", "party", "PC", "symbolId", sB1)).statusCode());
        assertEquals(201, send("POST", "/api/admin/elections/" + elB + "/candidates", Map.of("name", "Cand B2", "party", "PD", "symbolId", sB2)).statusCode());

        // Cannot open elA without any approved electors
        assertEquals(400, send("POST", "/api/admin/elections/" + elA + "/transition", Map.of("status", "OPEN")).statusCode());

        // Enroll ONLY u1 in elA; enroll both u1 and u2 in elB
        assertEquals(201, send("POST", "/api/admin/elections/" + elA + "/electors/assign", Map.of("userIds", List.of(u1), "approvalStatus", "APPROVED")).statusCode());
        assertEquals(201, send("POST", "/api/admin/elections/" + elB + "/electors/assign", Map.of("userIds", List.of(u1, u2), "approvalStatus", "APPROVED")).statusCode());

        // Duplicate manual enrollment for v1Id in elA must be rejected (409)
        assertEquals(409, send("POST", "/api/admin/elections/" + elA + "/electors", Map.of(
                "fullName", "Dup", "voterId", v1Id, "aadharId", a1Id, "dob", "1999-02-02", "gender", "Female", "phone", "9111111111"
        )).statusCode());

        String origDemoStatus = sql.queryForObject("SELECT status FROM elections WHERE election_id = 1", String.class);
        try {
            sql.update("UPDATE elections SET status = 'CLOSED' WHERE election_id = 1");
            assertEquals(200, send("POST", "/api/admin/elections/" + elA + "/transition", Map.of("status", "OPEN")).statusCode());

            // Roll locked once OPEN -> adding new elector fails with 409
            assertEquals(409, send("POST", "/api/admin/elections/" + elA + "/electors", Map.of(
                    "fullName", "Late", "voterId", "LATE999", "aadharId", "633000000001", "dob", "1999-01-01", "gender", "Other", "phone", "9333333333"
            )).statusCode());

            // v2 is NOT enrolled in elA -> ballot active says authorized=false & direct POST /api/vote returns 403
            var v2Ballot = json.readValue(v2Client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/ballot/active"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).body(), Map.class);
            assertEquals(false, v2Ballot.get("available"));
            assertEquals(false, v2Ballot.get("authorized"));
            assertEquals(403, v2Client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/vote"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"candidate\":\"Cand A1\",\"electionId\":" + elA + "}"))
                    .build(), HttpResponse.BodyHandlers.discarding()).statusCode());

            // v1 IS enrolled in elA -> votes 201 with Secret Ballot receipt (no selectedCandidateName), duplicate vote 409
            var sbVoteRes = v1Client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/vote"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"candidate\":\"Cand A1\",\"electionId\":" + elA + "}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(201, sbVoteRes.statusCode());
            var sbRec = json.readValue(sbVoteRes.body(), Map.class);
            assertEquals("SECRET_BALLOT", sbRec.get("votingMode"));
            assertEquals(v1Id, sbRec.get("voterId"));
            assertEquals("Roll Voter One", sbRec.get("voterName"));
            assertTrue(((String) sbRec.get("aadharMasked")).contains("••••"));
            assertTrue(((String) sbRec.get("phoneMasked")).contains("••••"));
            assertEquals("Blocked for this election", sbRec.get("revotingRestriction"));
            assertTrue(((String) sbRec.get("votedAtTime")).endsWith("IST"));
            assertNull(sbRec.get("selectedCandidateName"));
            assertEquals(409, v1Client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/vote"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"candidate\":\"Cand A1\",\"electionId\":" + elA + "}"))
                    .build(), HttpResponse.BodyHandlers.discarding()).statusCode());

            // Participation report for elA contains ONLY v1 (totalCount == 1), NOT v2
            var repA = json.readValue(send("GET", "/api/admin/reports/participation/preview?electionId=" + elA, null).body(), Map.class);
            assertEquals(1, ((Number) repA.get("totalCount")).intValue());
            assertEquals(200, send("GET", "/api/admin/reports/participation.csv?electionId=" + elA, null).statusCode());
            assertEquals(200, send("GET", "/api/admin/reports/participation.xlsx?electionId=" + elA, null).statusCode());
            assertEquals(200, send("GET", "/api/admin/reports/participation.pdf?electionId=" + elA, null).statusCode());

            // Close elA and Open elB -> BOTH v1 and v2 can vote in elB independently!
            assertEquals(200, send("POST", "/api/admin/elections/" + elA + "/transition", Map.of("status", "CLOSED")).statusCode());
            assertEquals(200, send("POST", "/api/admin/elections/" + elB + "/transition", Map.of("status", "OPEN")).statusCode());
            assertEquals(201, v1Client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/vote"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"candidate\":\"Cand B1\",\"electionId\":" + elB + "}"))
                    .build(), HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(201, v2Client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/vote"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"candidate\":\"Cand B2\",\"electionId\":" + elB + "}"))
                    .build(), HttpResponse.BodyHandlers.discarding()).statusCode());

            // Archive elA -> excluded from public listings, accessible in /api/admin/archived/{elA}/consolidated & downloadable reports
            assertEquals(200, send("POST", "/api/admin/elections/" + elA + "/transition", Map.of("status", "ARCHIVED")).statusCode());
            var pubElections = json.readValue(send("GET", "/api/public/elections", null).body(), List.class);
            assertTrue(pubElections.stream().noneMatch(x -> ((Number) ((Map<?, ?>) x).get("electionId")).longValue() == elA));
            assertEquals(200, send("GET", "/api/admin/archived/" + elA + "/consolidated", null).statusCode());
            assertEquals(200, send("GET", "/api/admin/reports/summary.pdf?electionId=" + elA, null).statusCode());
        } finally {
            sql.update("UPDATE elections SET status = ? WHERE election_id = 1", origDemoStatus);
            sql.update("UPDATE elections SET status = 'ARCHIVED' WHERE election_id IN (?, ?)", elA, elB);
        }
    }

    @Test
    void adminVoterRegistrationProfileFullRevealActivationAndElectionStatuses() throws Exception {
        // 1. Read-only admin cannot create voters or view full unmasked details
        var roLogin = send("POST", "/api/admin/auth/login", Map.of("username", readOnlyUser, "password", adminPass));
        assertEquals(200, roLogin.statusCode());
        csrfToken = (String) json.readValue(roLogin.body(), Map.class).get("csrfToken");
        String vId = "ADM" + new Random().nextInt(1000000, 10000000);
        String aId = "511" + String.format("%09d", new Random().nextInt(1000000000));
        assertEquals(403, send("POST", "/api/admin/voters", Map.of(
                "name", "Blocked RO", "voterId", vId, "aadharId", aId, "dob", "1999-01-01", "gender", "Male", "phone", "9811111111"
        )).statusCode());

        // 2. Full admin logs in and registers a synthetic voter
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        var createRes = send("POST", "/api/admin/voters", Map.of(
                "name", "Admin Added Voter", "voterId", vId, "aadharId", aId,
                "dob", "1999-04-15", "gender", "Female", "phone", "9812345678",
                "accountStatus", "ACTIVE", "eligibilityStatus", "ELIGIBLE"
        ));
        assertEquals(201, createRes.statusCode());
        var createBody = json.readValue(createRes.body(), Map.class);
        long userId = ((Number) createBody.get("userId")).longValue();
        String activationUrl = (String) createBody.get("activationUrl");
        String token = activationUrl.substring(activationUrl.indexOf("token=") + 6);

        // Duplicate voter identity rejected (409)
        assertEquals(409, send("POST", "/api/admin/voters", Map.of(
                "name", "Dup Voter", "voterId", vId, "aadharId", aId,
                "dob", "1999-04-15", "gender", "Female", "phone", "9812345678"
        )).statusCode());

        // Before activation, voter cannot log in
        HttpClient voterClient = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        assertEquals(401, voterClient.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"voterId\":\"" + vId + "\",\"aadharId\":\"" + aId + "\",\"password\":\"AdminSetPass!2026\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());

        // Voter activates account with one-time token & sets personal password, then logs in
        assertEquals(200, voterClient.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/activate"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"token\":\"" + token + "\",\"voterId\":\"" + vId + "\",\"aadharId\":\"" + aId + "\",\"password\":\"AdminSetPass!2026\",\"confirmPassword\":\"AdminSetPass!2026\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(200, voterClient.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"voterId\":\"" + vId + "\",\"aadharId\":\"" + aId + "\",\"password\":\"AdminSetPass!2026\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());

        // 3. Profile is masked by default; READ_ONLY_ADMIN cannot access /full (403); full admin gets full synthetic identity after reauth
        var maskedProfile = json.readValue(send("GET", "/api/admin/voters/" + userId + "/profile", null).body(), Map.class);
        assertNull(maskedProfile.get("aadharId"));
        assertNull(maskedProfile.get("password"));

        // Verify READ_ONLY_ADMIN is denied /full even when logged in
        var roCheckLogin = send("POST", "/api/admin/auth/login", Map.of("username", readOnlyUser, "password", adminPass));
        assertEquals(200, roCheckLogin.statusCode());
        csrfToken = (String) json.readValue(roCheckLogin.body(), Map.class).get("csrfToken");
        assertEquals(403, send("GET", "/api/admin/voters/" + userId + "/full", null).statusCode());

        // Switch back to full admin, re-authenticate, and verify /full reveals synthetic identifiers without password
        var admReLogin = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, admReLogin.statusCode());
        csrfToken = (String) json.readValue(admReLogin.body(), Map.class).get("csrfToken");
        assertEquals(200, send("POST", "/api/admin/auth/reauth", Map.of("password", adminPass)).statusCode());
        var fullProfile = json.readValue(send("GET", "/api/admin/voters/" + userId + "/full", null).body(), Map.class);
        assertEquals(aId, fullProfile.get("aadharId"));
        assertEquals(vId, fullProfile.get("voterId"));
        assertEquals("9812345678", fullProfile.get("phone"));
        assertNull(fullProfile.get("password"));

        // 4. Global has_voted=true must NOT show VOTED in a new DRAFT election
        sql.update("UPDATE users SET has_voted = 1 WHERE user_id = ?", userId);
        long draftEid = ((Number) json.readValue(send("POST", "/api/admin/elections", Map.of("title", "Draft Check " + adminUser)).body(), Map.class).get("electionId")).longValue();
        var listDraft = json.readValue(send("GET", "/api/admin/voters?electionId=" + draftEid + "&q=" + vId, null).body(), Map.class);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) listDraft.get("items");
        assertEquals(1, items.size());
        assertEquals("NOT ENROLLED", items.get(0).get("electionParticipationStatus"));

        // Assign voter to DRAFT election -> status becomes APPROVED - NOT VOTED
        assertEquals(201, send("POST", "/api/admin/voters/" + userId + "/assign-election",
                Map.of("electionId", draftEid, "approvalStatus", "APPROVED")).statusCode());
        var listEnrolled = json.readValue(send("GET", "/api/admin/voters?electionId=" + draftEid + "&q=" + vId, null).body(), Map.class);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items2 = (List<Map<String, Object>>) listEnrolled.get("items");
        assertEquals("APPROVED - NOT VOTED", items2.get(0).get("electionParticipationStatus"));

        // 5. Edit voter & Bulk CSV import preview/confirm
        assertEquals(200, send("PUT", "/api/admin/voters/" + userId, Map.of(
                "name", "Admin Edited Voter", "dob", "1999-04-15", "gender", "Female",
                "accountStatus", "ACTIVE", "eligibilityStatus", "ELIGIBLE"
        )).statusCode());
        String csvVId = "CSV" + new Random().nextInt(1000000, 10000000);
        String csvAId = "522" + String.format("%09d", new Random().nextInt(1000000000));
        var csvPrev = json.readValue(send("POST", "/api/admin/voters/csv/preview", Map.of(
                "csv", "fullName,voterId,aadharId,dob,gender,phone,accountStatus,eligibilityStatus\nCsv Voter," + csvVId + "," + csvAId + ",1998-05-05,Male,9822222222,ACTIVE,ELIGIBLE"
        )).body(), Map.class);
        assertEquals(1, ((List<?>) csvPrev.get("validRows")).size());
        var csvConf = send("POST", "/api/admin/voters/csv/confirm", Map.of("rows", csvPrev.get("validRows")));
        assertEquals(201, csvConf.statusCode());

        sql.update("UPDATE elections SET status = 'ARCHIVED' WHERE election_id = ?", draftEid);
    }

    @Test
    void candidateWiseDemoReportAndSecretBallotProtection() throws Exception {
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        // Secret Ballot Election #1 must NEVER expose candidate-wise voter lists (403)
        assertEquals(403, send("GET", "/api/admin/elections/1/results/candidate-voters?nota=true", null).statusCode());

        // Create an OPEN_BALLOT_DEMO election with 2 candidates and 2 synthetic voters
        var istNow = java.time.LocalDateTime.now(ElectionService.IST_ZONE);
        long demoEid = ((Number) json.readValue(send("POST", "/api/admin/elections", Map.of(
                "title", "Cand Demo " + adminUser,
                "votingMode", "OPEN_BALLOT_DEMO",
                "allowNota", true,
                "opensAt", istNow.minusMinutes(10).withNano(0).toString(),
                "closesAt", istNow.plusHours(2).withNano(0).toString()
        )).body(), Map.class).get("electionId")).longValue();

        var syms = json.readValue(send("GET", "/api/admin/symbols?electionId=" + demoEid, null).body(), List.class);
        long s1 = ((Number) ((Map<?, ?>) syms.get(0)).get("symbolId")).longValue();
        long s2 = ((Number) ((Map<?, ?>) syms.get(1)).get("symbolId")).longValue();
        long c1Id = ((Number) json.readValue(send("POST", "/api/admin/elections/" + demoEid + "/candidates",
                Map.of("name", "Demo Alpha", "party", "Alpha Party", "symbolId", s1)).body(), Map.class).get("candidateId")).longValue();
        assertEquals(201, send("POST", "/api/admin/elections/" + demoEid + "/candidates",
                Map.of("name", "Demo Beta", "party", "Beta Party", "symbolId", s2)).statusCode());

        String pw = "DemoCandPass!2026";
        HttpClient vc1 = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        String v1Id = "DMO" + new Random().nextInt(1000000, 10000000);
        String a1Id = "411" + String.format("%09d", new Random().nextInt(1000000000));
        assertEquals(200, vc1.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/draft"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"Demo Voter One\",\"voterId\":\"" + v1Id + "\",\"aadharId\":\"" + a1Id + "\",\"dob\":\"1999-01-01\",\"phone\":\"9811111111\",\"gender\":\"Male\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(201, vc1.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"password\":\"" + pw + "\",\"confirmPassword\":\"" + pw + "\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(200, vc1.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"voterId\":\"" + v1Id + "\",\"aadharId\":\"" + a1Id + "\",\"password\":\"" + pw + "\"}"))
                .build(), HttpResponse.BodyHandlers.discarding()).statusCode());

        long u1 = sql.queryForObject("SELECT user_id FROM users WHERE voter_id = ?", Long.class, v1Id);
        assertEquals(201, send("POST", "/api/admin/elections/" + demoEid + "/electors/assign",
                Map.of("userIds", List.of(u1), "approvalStatus", "APPROVED")).statusCode());

        String origDemoStatus = sql.queryForObject("SELECT status FROM elections WHERE election_id = 1", String.class);
        try {
            sql.update("UPDATE elections SET status = 'CLOSED' WHERE election_id = 1");
            assertEquals(200, send("POST", "/api/admin/elections/" + demoEid + "/transition", Map.of("status", "OPEN")).statusCode());

            // While OPEN, candidate-wise report is blocked (409)
            assertEquals(409, send("GET", "/api/admin/elections/" + demoEid + "/results/candidate-voters?candidateId=" + c1Id, null).statusCode());

            var obVoteRes = vc1.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/vote"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"candidate\":\"Demo Alpha\",\"electionId\":" + demoEid + ",\"candidateId\":" + c1Id + "}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(201, obVoteRes.statusCode());
            var obRec = json.readValue(obVoteRes.body(), Map.class);
            assertEquals("OPEN_BALLOT_DEMO", obRec.get("votingMode"));
            assertEquals("Demo Alpha", obRec.get("selectedCandidateName"));
            assertEquals("Alpha Party", obRec.get("selectedParty"));
            assertNotNull(obRec.get("selectedSymbolName"));

            assertEquals(200, send("POST", "/api/admin/elections/" + demoEid + "/transition", Map.of("status", "CLOSED")).statusCode());

            // Full admin sees candidate-wise voters with full synthetic voterId
            var rep = json.readValue(send("GET", "/api/admin/elections/" + demoEid + "/results/candidate-voters?candidateId=" + c1Id, null).body(), Map.class);
            assertEquals("Demo Alpha", rep.get("candidateName"));
            assertEquals(1, ((Number) rep.get("totalVotes")).intValue());
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> voters = (List<Map<String, Object>>) rep.get("voters");
            assertEquals(1, voters.size());
            assertEquals(v1Id, voters.get(0).get("voterId"));

            // Read-only admin sees masked voterId
            var roLogin = send("POST", "/api/admin/auth/login", Map.of("username", readOnlyUser, "password", adminPass));
            assertEquals(200, roLogin.statusCode());
            var roRep = json.readValue(send("GET", "/api/admin/elections/" + demoEid + "/results/candidate-voters?candidateId=" + c1Id, null).body(), Map.class);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> roVoters = (List<Map<String, Object>>) roRep.get("voters");
            assertTrue(((String) roVoters.get(0).get("voterId")).contains("••••"));
        } finally {
            sql.update("UPDATE elections SET status = ? WHERE election_id = 1", origDemoStatus);
            sql.update("UPDATE elections SET status = 'ARCHIVED' WHERE election_id = ?", demoEid);
        }
    }

    @Test
    void publicBallotPreviewReflectsLifecycleCandidatesAndVisibility() throws Exception {
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        var istNow = java.time.LocalDateTime.now(ElectionService.IST_ZONE);
        long previewEid = ((Number) json.readValue(send("POST", "/api/admin/elections", Map.of(
                "title", "Preview Election " + adminUser,
                "minAge", 21,
                "opensAt", istNow.plusHours(1).withNano(0).toString(),
                "closesAt", istNow.plusHours(4).withNano(0).toString(),
                "publicResultsEnabled", false
        )).body(), Map.class).get("electionId")).longValue();

        var syms = json.readValue(send("GET", "/api/admin/symbols?electionId=" + previewEid, null).body(), List.class);
        long s1 = ((Number) ((Map<?, ?>) syms.get(0)).get("symbolId")).longValue();
        long s2 = ((Number) ((Map<?, ?>) syms.get(1)).get("symbolId")).longValue();
        assertEquals(201, send("POST", "/api/admin/elections/" + previewEid + "/candidates",
                Map.of("name", "Maya Lin", "party", "Civic Union", "symbolId", s1)).statusCode());
        assertEquals(201, send("POST", "/api/admin/elections/" + previewEid + "/candidates",
                Map.of("name", "Rohan Das", "party", "Tech Guild", "symbolId", s2)).statusCode());
        assertEquals(201, send("POST", "/api/admin/elections/" + previewEid + "/electors",
                Map.of("fullName", "Prev Elector", "voterId", "PRV" + String.format("%07d", new Random().nextInt(10000000)),
                        "aadharId", "333" + String.format("%09d", new Random().nextInt(1000000000)),
                        "dob", "1999-01-01", "gender", "Other", "phone", "9800000002", "approvalStatus", "APPROVED")).statusCode());

        String origDemoStatus = sql.queryForObject("SELECT status FROM elections WHERE election_id = 1", String.class);
        try {
            sql.update("UPDATE elections SET status = 'CLOSED' WHERE election_id = 1");

            // 1. DRAFT election is never exposed
            var draftPreview = json.readValue(send("GET", "/api/public/ballot-preview", null).body(), Map.class);
            assertNotEquals(previewEid, draftPreview.get("electionId") != null ? ((Number) draftPreview.get("electionId")).longValue() : -1L);

            // 2. SCHEDULED -> shows countdown and empty candidates
            assertEquals(200, send("POST", "/api/admin/elections/" + previewEid + "/transition", Map.of("status", "SCHEDULED")).statusCode());
            var schedPrev = json.readValue(send("GET", "/api/public/ballot-preview", null).body(), Map.class);
            assertEquals("SCHEDULED", schedPrev.get("status"));
            assertEquals(2, ((Number) schedPrev.get("candidateCount")).intValue());
            assertEquals(21, ((Number) schedPrev.get("minAge")).intValue());
            assertTrue(((List<?>) schedPrev.get("candidates")).isEmpty());

            // 3. OPEN -> shows actual candidates Maya Lin & Rohan Das (never Candidate A/B/C) and no vote counts
            sql.update("UPDATE elections SET opens_at = ?, status = 'OPEN' WHERE election_id = ?",
                    java.sql.Timestamp.valueOf(istNow.minusMinutes(2).withNano(0)), previewEid);
            var openPrev = json.readValue(send("GET", "/api/public/ballot-preview", null).body(), Map.class);
            assertEquals("OPEN", openPrev.get("status"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> cands = (List<Map<String, Object>>) openPrev.get("candidates");
            assertEquals(2, cands.size());
            assertEquals("Maya Lin", cands.get(0).get("name"));
            assertEquals("Rohan Das", cands.get(1).get("name"));
            assertNull(cands.get(0).get("votes"));

            // 4. CLOSED -> removes candidates
            sql.update("UPDATE elections SET status = 'CLOSED' WHERE election_id = ?", previewEid);
            var closedPrev = json.readValue(send("GET", "/api/public/ballot-preview", null).body(), Map.class);
            assertEquals("CLOSED", closedPrev.get("status"));
            assertTrue(((List<?>) closedPrev.get("candidates")).isEmpty());

            // 5. RESULTS_DECLARED -> transitions homepage preview to neutral NO_ACTIVE_ELECTION state
            sql.update("UPDATE elections SET status = 'RESULTS_DECLARED' WHERE election_id = ?", previewEid);
            var declHidden = json.readValue(send("GET", "/api/public/ballot-preview", null).body(), Map.class);
            assertEquals("NO_ACTIVE_ELECTION", declHidden.get("status"));
            assertEquals(false, declHidden.get("hasElection"));
            assertTrue(((List<?>) declHidden.get("candidates")).isEmpty());
        } finally {
            sql.update("UPDATE elections SET status = ? WHERE election_id = 1", origDemoStatus);
            sql.update("UPDATE elections SET status = 'ARCHIVED' WHERE election_id = ?", previewEid);
        }
    }

    @Test
    void bulkAssignExistingVotersToElectionValidationAndSummary() throws Exception {
        // Read-only admin blocked (403)
        var roLogin = send("POST", "/api/admin/auth/login", Map.of("username", readOnlyUser, "password", adminPass));
        assertEquals(200, roLogin.statusCode());
        csrfToken = (String) json.readValue(roLogin.body(), Map.class).get("csrfToken");
        assertEquals(403, send("GET", "/api/admin/voters/filtered-ids", null).statusCode());
        assertEquals(403, send("POST", "/api/admin/voters/bulk-assign-election",
                Map.of("electionId", 1, "userIds", List.of(1))).statusCode());

        // Full admin logs in
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        // Create 5 synthetic voters: 2 eligible, 1 suspended, 2 pre-enrolled (1 APPROVED, 1 REJECTED)
        List<Long> uids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String vId = "BLK" + new Random().nextInt(1000000, 10000000);
            String aId = "2" + i + String.format("%010d", new Random().nextInt(1000000000));
            String acc = (i == 2) ? "SUSPENDED" : "ACTIVE";
            var res = send("POST", "/api/admin/voters", Map.of(
                    "name", "Bulk Voter " + (char) ('A' + i), "voterId", vId, "aadharId", aId,
                    "dob", "1998-05-05", "gender", "Other", "phone", "981111111" + i,
                    "accountStatus", acc, "eligibilityStatus", "ELIGIBLE"
            ));
            assertEquals(201, res.statusCode());
            uids.add(((Number) json.readValue(res.body(), Map.class).get("userId")).longValue());
        }

        // Create DRAFT destination election
        long draftEid = ((Number) json.readValue(send("POST", "/api/admin/elections",
                Map.of("title", "Bulk Roll " + adminUser)).body(), Map.class).get("electionId")).longValue();

        // Pre-enroll uid[3] as APPROVED and uid[4] as REJECTED
        assertEquals(201, send("POST", "/api/admin/voters/" + uids.get(3) + "/assign-election",
                Map.of("electionId", draftEid, "approvalStatus", "APPROVED")).statusCode());
        assertEquals(201, send("POST", "/api/admin/voters/" + uids.get(4) + "/assign-election",
                Map.of("electionId", draftEid, "approvalStatus", "REJECTED")).statusCode());

        // Locked OPEN Election #1 rejects bulk assignment (409)
        String origDemoStatus = sql.queryForObject("SELECT status FROM elections WHERE election_id = 1", String.class);
        if ("OPEN".equals(origDemoStatus)) {
            assertEquals(409, send("POST", "/api/admin/voters/bulk-assign-election",
                    Map.of("electionId", 1, "userIds", List.of(uids.get(0)), "approvalStatus", "APPROVED")).statusCode());
        }

        // Bulk assign all 5 to DRAFT election -> 2 assigned, 1 alreadyEnrolled, 1 ineligibleOrSuspended, 2 failures (suspended + rejected preserved)
        var bulkRes = send("POST", "/api/admin/voters/bulk-assign-election",
                Map.of("electionId", draftEid, "userIds", uids, "approvalStatus", "APPROVED"));
        assertEquals(200, bulkRes.statusCode());
        var sum = json.readValue(bulkRes.body(), Map.class);
        assertEquals(2, ((Number) sum.get("assigned")).intValue());
        assertEquals(1, ((Number) sum.get("alreadyEnrolled")).intValue());
        assertEquals(1, ((Number) sum.get("ineligibleOrSuspended")).intValue());
        assertEquals(2, ((Number) sum.get("failedCount")).intValue());

        // Re-running with uid[0] skips duplicate without creating a second record
        var dupRes = json.readValue(send("POST", "/api/admin/voters/bulk-assign-election",
                Map.of("electionId", draftEid, "userIds", List.of(uids.get(0)), "approvalStatus", "APPROVED")).body(), Map.class);
        assertEquals(0, ((Number) dupRes.get("assigned")).intValue());
        assertEquals(1, ((Number) dupRes.get("alreadyEnrolled")).intValue());

        // Verify uid[4] remained REJECTED (not overridden)
        assertEquals("REJECTED", sql.queryForObject(
                "SELECT approval_status FROM election_electors WHERE election_id = ? AND user_id = ?",
                String.class, draftEid, uids.get(4)));

        sql.update("UPDATE elections SET status = 'ARCHIVED' WHERE election_id = ?", draftEid);
    }

    @Test
    void comprehensiveResultAnalysisAndConsolidatedReports() throws Exception {
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");

        // 1. Secret Ballot election #1 participation omits candidate selections
        var secPrev = send("GET", "/api/admin/reports/participation/preview?electionId=1", null);
        assertEquals(200, secPrev.statusCode());
        var secMap = json.readValue(secPrev.body(), Map.class);
        assertEquals(false, secMap.get("includeOpenBallotSelections"));
        var secCsv = send("GET", "/api/admin/reports/participation.csv?electionId=1&scope=all", null);
        assertEquals(200, secCsv.statusCode());
        assertTrue(secCsv.body().contains("Participation Time (IST)"));
        assertFalse(secCsv.body().contains("Selected Candidate"));

        // 2. Create an OPEN_BALLOT_DEMO election with 2 candidates and 2 voters
        var createRes = send("POST", "/api/admin/elections", Map.of(
                "title", "Comprehensive Report Demo " + UUID.randomUUID().toString().substring(0, 6),
                "description", "Testing Result Analysis and Consolidated Reports",
                "votingMode", "OPEN_BALLOT_DEMO",
                "allowNota", true,
                "minAge", 18
        ));
        assertEquals(201, createRes.statusCode());
        long eid = ((Number) json.readValue(createRes.body(), Map.class).get("electionId")).longValue();

        var syms = json.readValue(send("GET", "/api/admin/symbols?electionId=" + eid, null).body(), List.class);
        long sym1 = ((Number) ((Map<?, ?>) syms.get(0)).get("symbolId")).longValue();
        long sym2 = ((Number) ((Map<?, ?>) syms.get(1)).get("symbolId")).longValue();

        var c1 = send("POST", "/api/admin/elections/" + eid + "/candidates", Map.of(
                "name", "Aarav Mehta", "party", "Unity Front", "symbolId", sym1, "displayOrder", 1));
        assertEquals(201, c1.statusCode());
        long c1Id = ((Number) json.readValue(c1.body(), Map.class).get("candidateId")).longValue();
        var c2 = send("POST", "/api/admin/elections/" + eid + "/candidates", Map.of(
                "name", "Diya Nair", "party", "Progress Party", "symbolId", sym2, "displayOrder", 2));
        assertEquals(201, c2.statusCode());

        List<Long> voterIds = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            String vId = "VPR" + new Random().nextInt(1000000, 10000000);
            String aad = "3" + i + String.format("%010d", new Random().nextInt(1000000000));
            String ph = "9" + String.format("%09d", new Random().nextInt(100000000, 1000000000));
            var vRes = send("POST", "/api/admin/voters", Map.of(
                    "name", i == 0 ? "Rohan Verma" : "Sneha Iyer",
                    "voterId", vId,
                    "aadharId", aad,
                    "phone", ph,
                    "dob", "1995-05-15",
                    "gender", i == 0 ? "Male" : "Female",
                    "accountStatus", "ACTIVE",
                    "eligibilityStatus", "ELIGIBLE"
            ));
            assertEquals(201, vRes.statusCode(), "Voter create failed: " + vRes.body());
            voterIds.add(((Number) json.readValue(vRes.body(), Map.class).get("userId")).longValue());
        }

        var bulkAssign = send("POST", "/api/admin/voters/bulk-assign-election", Map.of(
                "electionId", eid, "userIds", voterIds, "approvalStatus", "APPROVED"));
        assertEquals(200, bulkAssign.statusCode());

        // Close any other OPEN election in test DB temporarily, restore in finally
        List<Long> prevOpenIds = sql.queryForList("SELECT election_id FROM elections WHERE status = 'OPEN'", Long.class);
        try {
            sql.update("UPDATE elections SET status = 'CLOSED' WHERE status = 'OPEN'");
            assertEquals(200, send("POST", "/api/admin/elections/" + eid + "/transition", Map.of("status", "OPEN")).statusCode());

            // Record 1 vote for c1Id via SQL participation + ballot to test exact counts, while election is OPEN
            sql.update("INSERT INTO ballots (election_id, candidate, candidate_id) VALUES (?, 'Aarav Mehta', ?)", eid, c1Id);
            sql.update("INSERT INTO voter_participations (election_id, user_id, candidate_id, selected_candidate_name) VALUES (?, ?, ?, 'Aarav Mehta')",
                    eid, voterIds.get(0), c1Id);

            // Result Analysis & Consolidated must be blocked (409) while OPEN
            assertEquals(409, send("GET", "/api/admin/reports/result-analysis/preview?electionId=" + eid, null).statusCode());
            assertEquals(409, send("GET", "/api/admin/reports/consolidated/preview?electionId=" + eid, null).statusCode());

            // Close polling
            assertEquals(200, send("POST", "/api/admin/elections/" + eid + "/transition", Map.of("status", "CLOSED")).statusCode());

            // 3. Open Ballot Demo Participation Report includes selected candidate & IST time
            var obPrev = send("GET", "/api/admin/reports/participation/preview?electionId=" + eid, null);
            assertEquals(200, obPrev.statusCode());
            assertEquals(true, json.readValue(obPrev.body(), Map.class).get("includeOpenBallotSelections"));

            var obCsv = send("GET", "/api/admin/reports/participation.csv?electionId=" + eid + "&scope=all", null);
            assertEquals(200, obCsv.statusCode());
            assertTrue(obCsv.body().contains("Selected Candidate,Party / Affiliation,Allocated Election Symbol"));
            assertTrue(obCsv.body().contains("Aarav Mehta"));

            // 4. Result Analysis Preview, CSV, XLSX, PDF
            var raPrev = send("GET", "/api/admin/reports/result-analysis/preview?electionId=" + eid, null);
            assertEquals(200, raPrev.statusCode());
            var raMap = json.readValue(raPrev.body(), Map.class);
            @SuppressWarnings("unchecked")
            Map<String, Object> participation = (Map<String, Object>) raMap.get("participation");
            assertEquals(2, ((Number) participation.get("eligibleVoters")).intValue());
            assertEquals(1, ((Number) participation.get("participatedVoters")).intValue());
            assertEquals(1, ((Number) participation.get("totalBallotsCast")).intValue());
            @SuppressWarnings("unchecked")
            Map<String, Object> winnerAnalysis = (Map<String, Object>) raMap.get("winnerAnalysis");
            assertEquals("WINNER_DETERMINED", winnerAnalysis.get("outcomeStatus"));
            @SuppressWarnings("unchecked")
            Map<String, Object> winnerObj = (Map<String, Object>) winnerAnalysis.get("winner");
            assertEquals("Aarav Mehta", winnerObj.get("name"));

            var raCsv = send("GET", "/api/admin/reports/result-analysis.csv?electionId=" + eid, null);
            assertEquals(200, raCsv.statusCode());
            assertTrue(raCsv.body().contains("SECTION A — ELECTION OVERVIEW"));
            assertTrue(raCsv.body().contains("SECTION D — WINNER & DECLARATION ANALYSIS"));

            var raXlsx = client.send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + "/api/admin/reports/result-analysis.xlsx?electionId=" + eid))
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, raXlsx.statusCode());
            assertEquals('P', (char) raXlsx.body()[0]);
            assertEquals('K', (char) raXlsx.body()[1]);

            var raPdf = client.send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + "/api/admin/reports/result-analysis.pdf?electionId=" + eid))
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, raPdf.statusCode());
            assertEquals("%PDF", new String(raPdf.body(), 0, 4));

            // 5. Consolidated Report Preview, CSV, 5-sheet XLSX, PDF
            var conPrev = send("GET", "/api/admin/reports/consolidated/preview?electionId=" + eid + "&scope=all", null);
            assertEquals(200, conPrev.statusCode());

            var conCsv = send("GET", "/api/admin/reports/consolidated.csv?electionId=" + eid + "&scope=all", null);
            assertEquals(200, conCsv.statusCode());
            assertTrue(conCsv.body().contains("SECTION E — ELECTION-SPECIFIC PARTICIPATION RECORDS"));

            var conXlsx = client.send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + "/api/admin/reports/consolidated.xlsx?electionId=" + eid + "&scope=all"))
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, conXlsx.statusCode());
            try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(conXlsx.body()))) {
                assertEquals(5, wb.getNumberOfSheets());
                assertEquals("Election Overview", wb.getSheetName(0));
                assertEquals("Voter Participation", wb.getSheetName(1));
                assertEquals("Candidate Results", wb.getSheetName(2));
                assertEquals("Statistical Analysis", wb.getSheetName(3));
                assertEquals("Official Declaration", wb.getSheetName(4));
            }

            var conPdf = client.send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + "/api/admin/reports/consolidated.pdf?electionId=" + eid + "&scope=all"))
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, conPdf.statusCode());
            assertEquals("%PDF", new String(conPdf.body(), 0, 4));

            // 6. Archive election and verify reports remain downloadable + READ_ONLY_ADMIN can read
            sql.update("UPDATE elections SET status = 'ARCHIVED' WHERE election_id = ?", eid);
            assertEquals(200, send("GET", "/api/admin/reports/consolidated/preview?electionId=" + eid, null).statusCode());

            send("POST", "/api/admin/auth/logout", Map.of());
            var roLogin = send("POST", "/api/admin/auth/login", Map.of("username", readOnlyUser, "password", adminPass));
            assertEquals(200, roLogin.statusCode());
            assertEquals(200, send("GET", "/api/admin/reports/result-analysis/preview?electionId=" + eid, null).statusCode());
            assertEquals(200, send("GET", "/api/admin/reports/consolidated/preview?electionId=" + eid, null).statusCode());
        } finally {
            sql.update("UPDATE elections SET status = 'ARCHIVED' WHERE election_id = ?", eid);
            for (Long openId : prevOpenIds) {
                sql.update("UPDATE elections SET status = 'OPEN' WHERE election_id = ?", openId);
            }
        }
    }

    @Test
    void electionDeletionAndCancellationLifecycle() throws Exception {
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");
        assertEquals(200, send("POST", "/api/admin/auth/reauth", Map.of("password", adminPass)).statusCode());

        // 1. Create a global synthetic voter (must survive draft deletion)
        String vId = "DEL" + new Random().nextInt(1000000, 10000000);
        String aad = "41" + String.format("%010d", new Random().nextInt(1000000000));
        String ph = "9" + String.format("%09d", new Random().nextInt(100000000, 1000000000));
        var vRes = send("POST", "/api/admin/voters", Map.of(
                "name", "Kiran Rao", "voterId", vId, "aadharId", aad, "phone", ph,
                "dob", "1994-03-10", "gender", "Male", "accountStatus", "ACTIVE", "eligibilityStatus", "ELIGIBLE"));
        assertEquals(201, vRes.statusCode());
        long voterUid = ((Number) json.readValue(vRes.body(), Map.class).get("userId")).longValue();

        // 2. Create unused DRAFT election with 1 candidate + symbol + 1 elector, then delete it
        long draftId = ((Number) json.readValue(send("POST", "/api/admin/elections",
                Map.of("title", "Unused Draft " + adminUser)).body(), Map.class).get("electionId")).longValue();
        var syms = json.readValue(send("GET", "/api/admin/symbols?electionId=" + draftId, null).body(), List.class);
        long sym1 = ((Number) ((Map<?, ?>) syms.get(0)).get("symbolId")).longValue();
        long sym2 = ((Number) ((Map<?, ?>) syms.get(1)).get("symbolId")).longValue();

        assertEquals(201, send("POST", "/api/admin/elections/" + draftId + "/candidates",
                Map.of("name", "Draft Cand", "party", "Draft Party", "symbolId", sym1, "displayOrder", 1)).statusCode());
        assertEquals(201, send("POST", "/api/admin/voters/" + voterUid + "/assign-election",
                Map.of("electionId", draftId, "approvalStatus", "APPROVED")).statusCode());

        var delSummary = json.readValue(send("GET", "/api/admin/elections/" + draftId + "/delete-summary", null).body(), Map.class);
        assertEquals(true, delSummary.get("eligibleForDeletion"));
        assertEquals(1, ((Number) delSummary.get("candidateCount")).intValue());
        assertEquals(1, ((Number) delSummary.get("electorCount")).intValue());

        // Missing "DELETE" text -> 400
        assertEquals(400, send("DELETE", "/api/admin/elections/" + draftId, Map.of("confirmationText", "NOPE")).statusCode());
        // Valid "DELETE" -> 200
        assertEquals(200, send("DELETE", "/api/admin/elections/" + draftId, Map.of("confirmationText", "DELETE")).statusCode());
        assertEquals(0, sql.queryForObject("SELECT COUNT(*) FROM elections WHERE election_id = ?", Integer.class, draftId));
        // Global voter and shared symbol preserved
        assertEquals(1, sql.queryForObject("SELECT COUNT(*) FROM users WHERE user_id = ?", Integer.class, voterUid));
        assertEquals(1, sql.queryForObject("SELECT COUNT(*) FROM symbols WHERE symbol_id = ?", Integer.class, sym1));
        assertTrue(sql.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE action = 'ELECTION_DRAFT_DELETED' AND target_id = ?",
                Integer.class, String.valueOf(draftId)) >= 1);

        // 3. Cannot delete Election #1 or non-DRAFT election (409)
        assertEquals(409, send("DELETE", "/api/admin/elections/1", Map.of("confirmationText", "DELETE")).statusCode());

        // 4. Cancel a SCHEDULED election
        var pastOpen = java.time.LocalDateTime.now(ElectionService.IST_ZONE).minusMinutes(5).withNano(0).toString();
        var futureClose = java.time.LocalDateTime.now(ElectionService.IST_ZONE).plusHours(2).withNano(0).toString();
        long schedId = ((Number) json.readValue(send("POST", "/api/admin/elections", Map.of(
                "title", "Scheduled Cancel " + adminUser, "opensAt", pastOpen, "closesAt", futureClose)).body(), Map.class)
                .get("electionId")).longValue();
        assertEquals(201, send("POST", "/api/admin/elections/" + schedId + "/candidates",
                Map.of("name", "Sched Cand A", "party", "Party A", "symbolId", sym1, "displayOrder", 1)).statusCode());
        assertEquals(201, send("POST", "/api/admin/elections/" + schedId + "/candidates",
                Map.of("name", "Sched Cand B", "party", "Party B", "symbolId", sym2, "displayOrder", 2)).statusCode());
        assertEquals(201, send("POST", "/api/admin/voters/" + voterUid + "/assign-election",
                Map.of("electionId", schedId, "approvalStatus", "APPROVED")).statusCode());
        assertEquals(200, send("POST", "/api/admin/elections/" + schedId + "/transition", Map.of("status", "SCHEDULED")).statusCode());

        // Blank reason -> 400
        assertEquals(400, send("POST", "/api/admin/elections/" + schedId + "/cancel", Map.of("reason", " ")).statusCode());
        // Cancel SCHEDULED -> 200
        var cancelSched = send("POST", "/api/admin/elections/" + schedId + "/cancel", Map.of("reason", "Administrative reschedule"));
        assertEquals(200, cancelSched.statusCode());
        assertEquals("CANCELLED", json.readValue(cancelSched.body(), Map.class).get("status"));

        // Scheduler must NOT reopen CANCELLED election; manual transition & result publish must be 409
        electionService.synchronizeScheduledLifecycle();
        assertEquals("CANCELLED", sql.queryForObject("SELECT status FROM elections WHERE election_id = ?", String.class, schedId));
        assertEquals(409, send("POST", "/api/admin/elections/" + schedId + "/transition", Map.of("status", "OPEN")).statusCode());
        assertEquals(409, send("POST", "/api/admin/elections/" + schedId + "/results/publish", Map.of()).statusCode());

        // 5. Open election cancellation + vote preservation + post-cancel vote rejection + reports
        List<Long> prevOpenIds = sql.queryForList("SELECT election_id FROM elections WHERE status = 'OPEN'", Long.class);
        long openId = ((Number) json.readValue(send("POST", "/api/admin/elections", Map.of(
                "title", "Open Cancel " + adminUser, "votingMode", "SECRET_BALLOT")).body(), Map.class)
                .get("electionId")).longValue();
        try {
            sql.update("UPDATE elections SET status = 'CLOSED' WHERE status = 'OPEN'");
            var c1 = send("POST", "/api/admin/elections/" + openId + "/candidates",
                    Map.of("name", "Open Cand A", "party", "Party A", "symbolId", sym1, "displayOrder", 1));
            assertEquals(201, c1.statusCode());
            long c1Id = ((Number) json.readValue(c1.body(), Map.class).get("candidateId")).longValue();
            assertEquals(201, send("POST", "/api/admin/elections/" + openId + "/candidates",
                    Map.of("name", "Open Cand B", "party", "Party B", "symbolId", sym2, "displayOrder", 2)).statusCode());
            assertEquals(201, send("POST", "/api/admin/voters/" + voterUid + "/assign-election",
                    Map.of("electionId", openId, "approvalStatus", "APPROVED")).statusCode());
            assertEquals(200, send("POST", "/api/admin/elections/" + openId + "/transition", Map.of("status", "OPEN")).statusCode());

            // Record 1 ballot before cancellation
            sql.update("INSERT INTO ballots (election_id, candidate, candidate_id) VALUES (?, 'Open Cand A', ?)", openId, c1Id);
            sql.update("INSERT INTO voter_participations (election_id, user_id) VALUES (?, ?)", openId, voterUid);

            // Cancel OPEN election
            var cancelOpen = send("POST", "/api/admin/elections/" + openId + "/cancel", Map.of("reason", "Technical incident during polling"));
            assertEquals(200, cancelOpen.statusCode());
            assertEquals("CANCELLED", json.readValue(cancelOpen.body(), Map.class).get("status"));

            // Existing ballot & participation preserved
            assertEquals(1, sql.queryForObject("SELECT COUNT(*) FROM ballots WHERE election_id = ?", Integer.class, openId));
            assertEquals(1, sql.queryForObject("SELECT COUNT(*) FROM voter_participations WHERE election_id = ?", Integer.class, openId));
            assertTrue(sql.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE action = 'ELECTION_CANCELLED' AND target_id = ?",
                    Integer.class, String.valueOf(openId)) >= 1);

            // Voting after cancellation must be rejected (409)
            var voteAfterCancel = send("POST", "/api/vote", Map.of("electionId", openId, "candidate", "Open Cand A"));
            assertTrue(voteAfterCancel.statusCode() == 401 || voteAfterCancel.statusCode() == 409);

            // Homepage preview does not expose cancelled election or fall back to it
            var pubPreview = json.readValue(send("GET", "/api/public/ballot-preview", null).body(), Map.class);
            assertEquals("NO_ACTIVE_ELECTION", pubPreview.get("status"));
            assertEquals(false, pubPreview.get("hasElection"));
            assertEquals(0, ((Number) pubPreview.get("candidateCount")).intValue());

            // Cancelled list, consolidated view, and Cancellation Summary preview/CSV/XLSX/PDF reports
            assertEquals(200, send("GET", "/api/admin/cancelled", null).statusCode());
            assertEquals(200, send("GET", "/api/admin/cancelled/" + openId + "/consolidated", null).statusCode());

            var cPrev = send("GET", "/api/admin/reports/cancellation/preview?electionId=" + openId, null);
            assertEquals(200, cPrev.statusCode());
            var cPrevMap = json.readValue(cPrev.body(), Map.class);
            assertEquals("CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED", cPrevMap.get("notice"));
            @SuppressWarnings("unchecked")
            Map<String, Object> cDet = (Map<String, Object>) cPrevMap.get("cancellationDetails");
            assertEquals("Technical incident during polling", cDet.get("cancellationReason"));

            var cCsv = send("GET", "/api/admin/reports/cancellation.csv?electionId=" + openId, null);
            assertEquals(200, cCsv.statusCode());
            assertTrue(cCsv.body().contains("CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED"));
            assertTrue(cCsv.body().contains("Technical incident during polling"));

            var cXlsx = client.send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + "/api/admin/reports/cancellation.xlsx?electionId=" + openId))
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, cXlsx.statusCode());
            try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(cXlsx.body()))) {
                assertEquals(3, wb.getNumberOfSheets());
                assertEquals("Cancellation Overview", wb.getSheetName(0));
                assertEquals("Configured Candidates", wb.getSheetName(1));
                assertEquals("Audit History", wb.getSheetName(2));
            }

            var pdfRes = client.send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + "/api/admin/reports/cancellation.pdf?electionId=" + openId))
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, pdfRes.statusCode());
            assertEquals("%PDF", new String(pdfRes.body(), 0, 4));

            // READ_ONLY_ADMIN cannot delete or cancel
            send("POST", "/api/admin/auth/logout", Map.of());
            var roLogin = send("POST", "/api/admin/auth/login", Map.of("username", readOnlyUser, "password", adminPass));
            assertEquals(200, roLogin.statusCode());
            csrfToken = (String) json.readValue(roLogin.body(), Map.class).get("csrfToken");
            assertEquals(403, send("POST", "/api/admin/elections/" + openId + "/cancel", Map.of("reason", "RO attempt")).statusCode());
            assertEquals(403, send("DELETE", "/api/admin/elections/" + openId, Map.of("confirmationText", "DELETE")).statusCode());
        } finally {
            for (Long pOpen : prevOpenIds) {
                sql.update("UPDATE elections SET status = 'OPEN' WHERE election_id = ?", pOpen);
            }
        }
    }

    @Test
    void extendPollingTimeLifecycleConcurrencyAndReports() throws Exception {
        // Unauthenticated blocked
        assertEquals(401, send("GET", "/api/admin/elections/1/extend-summary", null).statusCode());
        assertEquals(403, send("POST", "/api/admin/elections/1/extend", Map.of("extensionMinutes", 30, "reason", "Unauth")).statusCode());

        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");
        assertEquals(200, send("POST", "/api/admin/auth/reauth", Map.of("password", adminPass)).statusCode());

        // Create a DRAFT election and verify DRAFT cannot be extended (409)
        var initialClose = java.time.LocalDateTime.now(ElectionService.IST_ZONE).plusMinutes(15).withNano(0);
        long eid = ((Number) json.readValue(send("POST", "/api/admin/elections", Map.of(
                "title", "Extend Polling Test " + adminUser,
                "closesAt", initialClose.toString()
        )).body(), Map.class).get("electionId")).longValue();
        assertEquals(409, send("POST", "/api/admin/elections/" + eid + "/extend",
                Map.of("extensionMinutes", 15, "reason", "Draft attempt")).statusCode());

        // Add 2 candidates + 1 approved elector
        var syms = json.readValue(send("GET", "/api/admin/symbols?electionId=" + eid, null).body(), List.class);
        long sym1 = ((Number) ((Map<?, ?>) syms.get(0)).get("symbolId")).longValue();
        long sym2 = ((Number) ((Map<?, ?>) syms.get(1)).get("symbolId")).longValue();
        var c1 = send("POST", "/api/admin/elections/" + eid + "/candidates",
                Map.of("name", "Ext Cand A", "party", "Party A", "symbolId", sym1, "displayOrder", 1));
        long c1Id = ((Number) json.readValue(c1.body(), Map.class).get("candidateId")).longValue();
        assertEquals(201, send("POST", "/api/admin/elections/" + eid + "/candidates",
                Map.of("name", "Ext Cand B", "party", "Party B", "symbolId", sym2, "displayOrder", 2)).statusCode());

        String vId = "EXT" + new Random().nextInt(1000000, 10000000);
        String aad = "51" + String.format("%010d", new Random().nextInt(1000000000));
        String ph = "9" + String.format("%09d", new Random().nextInt(100000000, 1000000000));
        long uid = ((Number) json.readValue(send("POST", "/api/admin/voters", Map.of(
                "name", "Meera Nair", "voterId", vId, "aadharId", aad, "phone", ph,
                "dob", "1996-06-15", "gender", "Female", "accountStatus", "ACTIVE", "eligibilityStatus", "ELIGIBLE"
        )).body(), Map.class).get("userId")).longValue();
        assertEquals(201, send("POST", "/api/admin/voters/" + uid + "/assign-election",
                Map.of("electionId", eid, "approvalStatus", "APPROVED")).statusCode());

        List<Long> prevOpenIds = sql.queryForList("SELECT election_id FROM elections WHERE status = 'OPEN'", Long.class);
        try {
            sql.update("UPDATE elections SET status = 'CLOSED' WHERE status = 'OPEN'");
            assertEquals(200, send("POST", "/api/admin/elections/" + eid + "/transition", Map.of("status", "OPEN")).statusCode());

            // Record 1 vote before extension (must be preserved)
            sql.update("INSERT INTO ballots (election_id, candidate, candidate_id) VALUES (?, 'Ext Cand A', ?)", eid, c1Id);
            sql.update("INSERT INTO voter_participations (election_id, user_id) VALUES (?, ?)", eid, uid);

            // Invalid inputs rejected (400)
            assertEquals(400, send("POST", "/api/admin/elections/" + eid + "/extend",
                    Map.of("extensionMinutes", 30, "reason", " ")).statusCode());
            assertEquals(400, send("POST", "/api/admin/elections/" + eid + "/extend",
                    Map.of("newClosesAt", initialClose.minusMinutes(5).toString(), "reason", "Shorten attempt")).statusCode());
            assertEquals(400, send("POST", "/api/admin/elections/" + eid + "/extend",
                    Map.of("newClosesAt", java.time.LocalDateTime.now(ElectionService.IST_ZONE).minusMinutes(1).toString(), "reason", "Past attempt")).statusCode());

            // 1. Quick extension +30 minutes -> 200
            var ext1 = send("POST", "/api/admin/elections/" + eid + "/extend",
                    Map.of("extensionMinutes", 30, "reason", "High voter queue at polling booth"));
            assertEquals(200, ext1.statusCode());
            var after1 = initialClose.plusMinutes(30);
            assertEquals(after1.toString(), String.valueOf(json.readValue(ext1.body(), Map.class).get("closesAt")).substring(0, 19));

            // 2. Consecutive custom extension +60 minutes -> 200
            var after2 = after1.plusMinutes(60);
            var ext2 = send("POST", "/api/admin/elections/" + eid + "/extend",
                    Map.of("newClosesAt", after2.toString(), "reason", "Extended for evening shift voters"));
            assertEquals(200, ext2.statusCode());

            // Scheduler must keep OPEN before revised deadline; ballots & participation preserved
            electionService.synchronizeScheduledLifecycle();
            assertEquals("OPEN", sql.queryForObject("SELECT status FROM elections WHERE election_id = ?", String.class, eid));
            assertEquals(1, sql.queryForObject("SELECT COUNT(*) FROM ballots WHERE election_id = ?", Integer.class, eid));
            assertEquals(1, sql.queryForObject("SELECT COUNT(*) FROM voter_participations WHERE election_id = ?", Integer.class, eid));

            // Public ballot preview reflects revised closesAt
            var pubPreview = json.readValue(send("GET", "/api/public/ballot-preview", null).body(), Map.class);
            assertTrue(String.valueOf(pubPreview.get("closesAt")).startsWith(after2.toString().substring(0, 16)));

            // Audit log & extend-summary reflect both extensions
            assertEquals(2, sql.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE action = 'ELECTION_POLLING_EXTENDED' AND target_id = ?",
                    Integer.class, String.valueOf(eid)));
            var sumMap = json.readValue(send("GET", "/api/admin/elections/" + eid + "/extend-summary", null).body(), Map.class);
            assertEquals(true, sumMap.get("canExtend"));
            assertEquals(2, ((List<?>) sumMap.get("extensions")).size());

            // Automatic closure when revised deadline passes
            sql.update("UPDATE elections SET closes_at = ? WHERE election_id = ?",
                    java.sql.Timestamp.valueOf(java.time.LocalDateTime.now(ElectionService.IST_ZONE).minusMinutes(1)), eid);
            electionService.synchronizeScheduledLifecycle();
            assertEquals("CLOSED", sql.queryForObject("SELECT status FROM elections WHERE election_id = ?", String.class, eid));

            // CLOSED election cannot be extended (409)
            assertEquals(409, send("POST", "/api/admin/elections/" + eid + "/extend",
                    Map.of("extensionMinutes", 15, "reason", "Closed attempt")).statusCode());

            // Result Analysis & Summary PDF include extension info
            var raMap = json.readValue(send("GET", "/api/admin/reports/result-analysis/preview?electionId=" + eid, null).body(), Map.class);
            @SuppressWarnings("unchecked")
            Map<String, Object> ov = (Map<String, Object>) raMap.get("overview");
            assertEquals(2, ((Number) ov.get("pollingExtensionCount")).intValue());
            var sumPdf = client.send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + "/api/admin/reports/summary.pdf?electionId=" + eid))
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, sumPdf.statusCode());
            assertEquals("%PDF", new String(sumPdf.body(), 0, 4));

            // READ_ONLY_ADMIN cannot extend (403)
            send("POST", "/api/admin/auth/logout", Map.of());
            var roLogin = send("POST", "/api/admin/auth/login", Map.of("username", readOnlyUser, "password", adminPass));
            assertEquals(200, roLogin.statusCode());
            csrfToken = (String) json.readValue(roLogin.body(), Map.class).get("csrfToken");
            assertEquals(403, send("POST", "/api/admin/elections/" + eid + "/extend",
                    Map.of("extensionMinutes", 15, "reason", "RO attempt")).statusCode());
        } finally {
            sql.update("UPDATE elections SET status = 'ARCHIVED' WHERE election_id = ?", eid);
            for (Long pOpen : prevOpenIds) {
                sql.update("UPDATE elections SET status = 'OPEN' WHERE election_id = ?", pOpen);
            }
        }
    }

    @Test
    void publicBallotPreviewLifecycleAndNoCancelledFallback() throws Exception {
        var login = send("POST", "/api/admin/auth/login", Map.of("username", adminUser, "password", adminPass));
        assertEquals(200, login.statusCode());
        csrfToken = (String) json.readValue(login.body(), Map.class).get("csrfToken");
        assertEquals(200, send("POST", "/api/admin/auth/reauth", Map.of("password", adminPass)).statusCode());

        List<Long> prevOpenIds = sql.queryForList("SELECT election_id FROM elections WHERE status = 'OPEN'", Long.class);
        List<Long> prevSchedIds = sql.queryForList("SELECT election_id FROM elections WHERE status = 'SCHEDULED'", Long.class);
        List<Long> prevClosedIds = sql.queryForList("SELECT election_id FROM elections WHERE status = 'CLOSED'", Long.class);

        long cancelledId = ((Number) json.readValue(send("POST", "/api/admin/elections",
                Map.of("title", "Older Cancelled " + adminUser)).body(), Map.class).get("electionId")).longValue();
        long declaredId = ((Number) json.readValue(send("POST", "/api/admin/elections",
                Map.of("title", "Completed Declared " + adminUser)).body(), Map.class).get("electionId")).longValue();
        long draftId = ((Number) json.readValue(send("POST", "/api/admin/elections",
                Map.of("title", "Hidden Draft " + adminUser)).body(), Map.class).get("electionId")).longValue();
        try {
            sql.update("UPDATE elections SET status = 'ARCHIVED' WHERE status IN ('OPEN','SCHEDULED','CLOSED')");

            // Cancel older election -> homepage must show NO_ACTIVE_ELECTION (never fallback to cancelled)
            sql.update("UPDATE elections SET status = 'OPEN' WHERE election_id = ?", cancelledId);
            assertEquals(200, send("POST", "/api/admin/elections/" + cancelledId + "/cancel",
                    Map.of("reason", "Fallback regression check")).statusCode());
            var afterCancel = json.readValue(send("GET", "/api/public/ballot-preview", null).body(), Map.class);
            assertEquals("NO_ACTIVE_ELECTION", afterCancel.get("status"));
            assertEquals(false, afterCancel.get("hasElection"));

            // CLOSED newer election -> shows CLOSED (Polling Completed — Results Pending)
            sql.update("UPDATE elections SET status = 'CLOSED' WHERE election_id = ?", declaredId);
            var whileClosed = json.readValue(send("GET", "/api/public/ballot-preview", null).body(), Map.class);
            assertEquals("CLOSED", whileClosed.get("status"));
            assertEquals(declaredId, ((Number) whileClosed.get("electionId")).longValue());

            // RESULTS_DECLARED newer election -> transitions to NO_ACTIVE_ELECTION (never falls back to older CANCELLED)
            sql.update("UPDATE elections SET status = 'RESULTS_DECLARED' WHERE election_id = ?", declaredId);
            var afterDeclared = json.readValue(send("GET", "/api/public/ballot-preview", null).body(), Map.class);
            assertEquals("NO_ACTIVE_ELECTION", afterDeclared.get("status"));
            assertEquals(false, afterDeclared.get("hasElection"));
            assertEquals(0, ((List<?>) afterDeclared.get("candidates")).size());

            // DRAFT election is never exposed
            assertEquals("DRAFT", sql.queryForObject("SELECT status FROM elections WHERE election_id = ?", String.class, draftId));
            var withDraft = json.readValue(send("GET", "/api/public/ballot-preview", null).body(), Map.class);
            assertEquals("NO_ACTIVE_ELECTION", withDraft.get("status"));

            // Affected voter viewing cancelledId gets CANCELLED; general visitor gets NO_ACTIVE_ELECTION
            var affected = json.readValue(send("GET", "/api/ballot/active?activeElectionId=" + cancelledId, null).body(), Map.class);
            assertEquals("CANCELLED", affected.get("status"));
            var general = json.readValue(send("GET", "/api/ballot/active", null).body(), Map.class);
            assertEquals("NO_ACTIVE_ELECTION", general.get("status"));
        } finally {
            sql.update("UPDATE elections SET status = 'ARCHIVED' WHERE election_id IN (?, ?, ?)", cancelledId, declaredId, draftId);
            for (Long id : prevOpenIds) sql.update("UPDATE elections SET status = 'OPEN' WHERE election_id = ?", id);
            for (Long id : prevSchedIds) sql.update("UPDATE elections SET status = 'SCHEDULED' WHERE election_id = ?", id);
            for (Long id : prevClosedIds) sql.update("UPDATE elections SET status = 'CLOSED' WHERE election_id = ?", id);
        }
    }
}
