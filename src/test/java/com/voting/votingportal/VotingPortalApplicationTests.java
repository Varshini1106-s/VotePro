package com.voting.votingportal;

import java.net.*;
import java.net.http.*;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class VotingPortalApplicationTests {
    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:mysql://localhost:3306/votepro_test");
        properties.add("spring.datasource.username", () -> "votepro_test");
        properties.add("spring.datasource.password", () -> java.util.Objects.requireNonNull(
                System.getenv("VOTEPRO_TEST_PASSWORD"), "Load test credentials first"));
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("spring.sql.init.mode", () -> "never");
    }

    @LocalServerPort int port;
    @Autowired JdbcTemplate sql;
    @Autowired UserService service;
    @Autowired TransactionTemplate transaction;
    final HttpClient browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
    final String voter = "TST" + new java.util.Random().nextInt(1000000, 10000000);
    final String identifier = "000" + String.format("%09d", new java.util.Random().nextInt(1000000000));
    final String password = UUID.randomUUID().toString();

    @BeforeEach void checkIsolation() {
        assertEquals("votepro_test", sql.queryForObject("select database()", String.class));
        assertEquals("votepro_test@localhost", sql.queryForObject("select current_user()", String.class));
    }

    CompletableFuture<Integer> post(String path, String json) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/" + path))
                .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build();
        return browser.sendAsync(request, HttpResponse.BodyHandlers.discarding()).thenApply(HttpResponse::statusCode);
    }

    String draft(String dob) {
        return """
                {"name":"Demo Voter","voterId":"%s","aadharId":"%s","dob":"%s","phone":"9000000000","gender":"Other"}
                """.formatted(voter, identifier, dob);
    }

    String credentials(String value) {
        return """
                {"voterId":"%s","aadharId":"%s","password":"%s","confirmPassword":"%3$s"}
                """.formatted(voter, identifier, value);
    }

    void register() {
        assertEquals(200, post("draft", draft("2000-01-01")).join());
        assertEquals(201, post("register", credentials(password)).join());
    }

    @Test void registrationAndLogin() {
        assertEquals(400, post("draft", draft("2099-01-01")).join());
        assertEquals(200, post("draft", draft("2000-01-01")).join());
        assertEquals(400, post("register", credentials("short")).join());
        register();
        assertNotEquals(password, sql.queryForObject("select password from users where voter_id=?", String.class, voter));
        assertEquals(200, post("draft", draft("2000-01-01")).join());
        assertEquals(409, post("register", credentials(password)).join());
        assertEquals(401, post("login", credentials("incorrect")).join());
        assertEquals(200, post("login", credentials(password)).join());
    }

    int count() {
        return sql.queryForObject("select count(*) from ballots where candidate='Candidate B'", Integer.class);
    }

    @Test void rollbackReleasesParticipationAndDiscardsBallot() {
        register();
        long id = sql.queryForObject("select user_id from users where voter_id=?", Long.class, voter);
        int before = count();
        transaction.executeWithoutResult(status -> {
            assertTrue(service.vote(id, "Candidate B"));
            assertEquals(before + 1, count());
            status.setRollbackOnly();
        });
        assertEquals(before, count());
        assertTrue(service.vote(id, "NOTA"));
    }

    @Test void concurrentVotingAndLogout() {
        String choice = "{\"candidate\":\"Candidate B\"}";
        assertEquals(401, post("vote", choice).join());
        register();
        assertEquals(200, post("login", credentials(password)).join());
        assertEquals(400, post("vote", "{\"candidate\":\"Invalid\"}").join());
        int before = count();
        var first = post("vote", choice);
        var second = post("vote", choice);
        assertEquals(java.util.List.of(201,409), java.util.stream.Stream.of(first.join(),second.join()).sorted().toList());
        assertEquals(409, post("vote", choice).join());
        assertEquals(before + 1, count());
        assertEquals(1, sql.queryForObject("select count(*) from users where voter_id=? and has_voted=1", Integer.class, voter));
        assertEquals(204, post("logout", "{}").join());
        assertEquals(401, post("vote", choice).join());
        assertEquals(200, post("login", credentials(password)).join());
        assertEquals(409, post("vote", choice).join());
    }
}
