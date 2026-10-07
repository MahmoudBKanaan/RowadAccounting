package com.rowad.audit;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.SessionActor;
import com.rowad.testing.DisposableDatabaseGuard;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class UserActionAuditIntegrationTests {
    @DynamicPropertySource static void disposableOnly(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserActionAuditStore store;
    @Autowired private UserActionAuditQuery query;
    @Autowired private AuthorizationPolicy authorization;

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    private UUID user(String role) {
        if ("SYSTEM_MANAGER".equals(role)) {
            var existing = jdbc.query("SELECT ur.user_id FROM user_role ur JOIN app_role r "
                    + "ON r.id=ur.role_id WHERE r.code='SYSTEM_MANAGER'", (row, index) ->
                    row.getObject(1, UUID.class));
            if (!existing.isEmpty()) return existing.getFirst();
        }
        UUID id = UUID.randomUUID();
        String name = "audit" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'اختبار السجل','test',false)",
                id, name, name);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role WHERE code=?",
                UUID.randomUUID(), id, role);
        return id;
    }

    private void as(UUID user) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(user, 0), null, List.of()));
    }

    @Test void preservesBothAttemptAndOutcomeAndRestrictsTheQueryToSystemManager() {
        UUID manager = user("SYSTEM_MANAGER");
        UUID employee = user("EMPLOYEE");
        UUID requestId = UUID.randomUUID();
        UUID auditId = UUID.randomUUID();
        store.begin(auditId, requestId, employee, "POST", "/api/v1/orders",
                "127.0.0.1", "Test browser", "HUMAN");
        store.finish(auditId, employee, null, "/api/v1/orders", 201, 12);
        as(employee);
        assertThrows(AccessDeniedException.class,
                () -> query.list(0, 25, employee, null, null, null, null, null));
        as(manager);
        assertTrue(authorization.currentActor().has("audit.read"));
        var result = query.list(0, 25, employee, "POST", "SUCCESS", "/api/v1/orders", null, null);
        assertEquals(1, result.totalElements());
        var row = result.items().getFirst();
        assertEquals(requestId, row.requestId());
        assertEquals(employee, row.actorUserId());
        assertEquals(201, row.httpStatus());
        assertEquals("Test browser", row.userAgent());
        assertEquals("HUMAN", row.activity());
        assertEquals("SUCCESS", row.outcome());
        assertEquals(0, query.list(0, 25, employee, "GET", null, null, null, null).totalElements());
        assertEquals(1, query.list(0, 25, employee, "POST", null, null,
                Instant.now().minus(1, ChronoUnit.DAYS),
                Instant.now().plus(1, ChronoUnit.DAYS)).totalElements());
    }

    @Test void unfinishedAttemptRemainsVisibleAndRuntimeCannotRewriteHistory() {
        UUID manager = user("SYSTEM_MANAGER");
        UUID id = UUID.randomUUID();
        store.begin(id, UUID.randomUUID(), manager, "GET", "/api/v1/admin/audit",
                "127.0.0.1", null, "BACKGROUND");
        as(manager);
        var rows = query.list(0, 25, manager, null, "PENDING", null, null, null);
        assertTrue(rows.items().stream().anyMatch(row -> row.id().equals(id)));
        // The runtime role has SELECT/INSERT only, so UI or application code
        // cannot silently alter or erase an earlier audit record.
        assertThrows(org.springframework.dao.DataAccessException.class,
                () -> jdbc.update("UPDATE user_action_audit SET request_path='/changed' WHERE id=?", id));
    }
}
