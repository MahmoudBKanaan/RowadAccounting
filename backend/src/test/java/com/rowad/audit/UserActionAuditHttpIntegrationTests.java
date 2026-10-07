package com.rowad.audit;

import com.rowad.testing.DisposableDatabaseGuard;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class UserActionAuditHttpIntegrationTests {
    @DynamicPropertySource static void disposableOnly(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @LocalServerPort private int port;
    @Autowired private JdbcTemplate jdbc;

    @Test void deniedReadAndMutationAreBothRecordedWithNoBodyOrQueryString() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        String marker = "sensitive-" + UUID.randomUUID();
        HttpResponse<String> read = client.send(HttpRequest.newBuilder(URI.create(
                "http://127.0.0.1:" + port + "/api/v1/admin/audit?password=" + marker))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> mutation = client.send(HttpRequest.newBuilder(URI.create(
                "http://127.0.0.1:" + port + "/api/v1/orders"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"password\":\"" + marker + "\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(401, read.statusCode());
        assertTrue(mutation.statusCode() == 401 || mutation.statusCode() == 403);
        for (HttpResponse<String> response : List.of(read, mutation)) {
            UUID requestId = UUID.fromString(response.headers().firstValue("X-Request-Id").orElseThrow());
            var rows = jdbc.queryForList("SELECT a.method,a.request_path,r.http_status,r.outcome "
                    + "FROM user_action_audit a JOIN user_action_audit_result r ON r.audit_id=a.id "
                    + "WHERE a.request_id=?", requestId);
            assertEquals(1, rows.size());
            assertFalse(rows.getFirst().get("request_path").toString().contains(marker));
            assertEquals("DENIED", rows.getFirst().get("outcome"));
        }
        assertEquals("/api/v1/admin/audit", jdbc.queryForObject(
                "SELECT request_path FROM user_action_audit WHERE request_id=?", String.class,
                UUID.fromString(read.headers().firstValue("X-Request-Id").orElseThrow())));
    }
}
