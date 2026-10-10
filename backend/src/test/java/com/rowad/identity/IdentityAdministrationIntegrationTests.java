package com.rowad.identity;

import com.rowad.operations.BusinessRuleException;
import com.rowad.testing.DisposableDatabaseGuard;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class IdentityAdministrationIntegrationTests {
    private static final String SCHEMA = "rowad_role_fixture_"
            + UUID.randomUUID().toString().replace("-", "");

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        try (Connection connection = DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),
                System.getenv("ROWAD_DB_MIGRATION_USER"), System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
                Statement sql = connection.createStatement()) {
            sql.execute("CREATE SCHEMA " + SCHEMA);
            sql.execute("GRANT USAGE ON SCHEMA " + SCHEMA + " TO rowad_runtime");
        }
        String url = System.getenv("ROWAD_DB_URL") + "?currentSchema=" + SCHEMA;
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.flyway.url", () -> url);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
    }

    @AfterAll
    static void removeIsolatedSchema() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        if (!SCHEMA.matches("rowad_role_fixture_[0-9a-f]{32}"))
            throw new IllegalStateException("Unsafe role test schema");
        try (Connection connection = DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),
                System.getenv("ROWAD_DB_MIGRATION_USER"), System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
                Statement sql = connection.createStatement()) {
            sql.execute("DROP SCHEMA " + SCHEMA + " CASCADE");
        }
    }
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordService passwords;
    @Autowired private IdentityAdministrationService administration;
    @Autowired private RoleAdminService roles;
    @Autowired private AuthorizationPolicy authorization;
    @Autowired private PlatformTransactionManager transactionManager;
    private UUID managerId;
    private UUID userId;
    private UUID customRoleId;

    @BeforeEach
    void seed() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        managerId = insertUser("manager");
        userId = insertUser("employee");
        customRoleId = UUID.randomUUID();
        jdbc.update("INSERT INTO app_role(id,code,name_ar,description_ar,protected) "
                + "VALUES (?,?,'دور اختبار','دور اختبار',false)", customRoleId,
                "TEST_" + customRoleId.toString().replace("-", "").toUpperCase());
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code = 'SYSTEM_MANAGER'", UUID.randomUUID(), managerId);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(managerId, 0), null, List.of()));
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        if (managerId != null) {
            DisposableDatabaseGuard.verifyEnvironmentAndServer();
            jdbc.update("DELETE FROM role_permission WHERE role_id = ?", customRoleId);
            jdbc.update("DELETE FROM user_role WHERE user_id IN (?,?)", managerId, userId);
            jdbc.update("DELETE FROM app_role WHERE id = ?", customRoleId);
            jdbc.update("DELETE FROM app_user WHERE id IN (?,?)", managerId, userId);
        }
    }

    private UUID insertUser(String prefix) {
        UUID id = UUID.randomUUID();
        String name = prefix + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'مستخدم اختبار',?,false)",
                id, name, name, passwords.hash("Test-Identity-2026!".toCharArray()));
        return id;
    }

    @Test
    void roleAndGrantEditsRevokeAffectedSessionsThenDisableRevokesAgain() {
        administration.replaceUserRoles(userId, Set.of(customRoleId));
        assertEquals(1L, jdbc.queryForObject("SELECT auth_version FROM app_user WHERE id = ?",
                Long.class, userId));
        administration.replaceRoleGrants(customRoleId, Set.of("orders.read.own"));
        assertEquals(2L, jdbc.queryForObject("SELECT auth_version FROM app_user WHERE id = ?",
                Long.class, userId));
        administration.disable(userId, false);
        assertEquals(3L, jdbc.queryForObject("SELECT auth_version FROM app_user WHERE id = ?",
                Long.class, userId));
        assertFalse(Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT active FROM app_user WHERE id = ?", Boolean.class, userId)));
    }

    @Test
    void assignedRoleGrantsAppearAndDisappearWithSessionRevocation() {
        UUID employeeRole = jdbc.queryForObject(
                "SELECT id FROM app_role WHERE code = 'EMPLOYEE'", UUID.class);
        administration.replaceUserRoles(userId, Set.of(employeeRole, customRoleId));
        long assignedVersion = authVersion(userId);

        roles.update(customRoleId, 0, new RoleAdminService.UpdateRole(
                "دور اختبار", "دور اختبار", List.of("reports.read", "catalog.manage")));
        long grantedVersion = authVersion(userId);
        assertEquals(assignedVersion + 1, grantedVersion);
        authenticate(userId, assignedVersion);
        assertThrows(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class,
                authorization::currentActor);
        authenticate(userId, grantedVersion);
        AuthorizationPolicy.Actor granted = authorization.currentActor();
        assertTrue(granted.has("orders.create"));
        assertTrue(granted.has("reports.read"));
        assertTrue(granted.has("catalog.manage"));
        assertFalse(granted.protectedManager());
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> authorization.requireProtectedManagerGrant(granted, "roles.manage"));

        authenticate(managerId, 0);
        assertEquals("ROLE_ASSIGNED", assertThrows(BusinessRuleException.class,
                () -> roles.delete(customRoleId, 1)).code());
        roles.update(customRoleId, 1, new RoleAdminService.UpdateRole(
                "دور اختبار", "دور اختبار", List.of("catalog.manage")));
        long reducedVersion = authVersion(userId);
        authenticate(userId, grantedVersion);
        assertThrows(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class,
                authorization::currentActor);
        authenticate(userId, reducedVersion);
        AuthorizationPolicy.Actor reduced = authorization.currentActor();
        assertFalse(reduced.has("reports.read"));
        assertTrue(reduced.has("catalog.manage"));

        authenticate(managerId, 0);
        administration.replaceUserRoles(userId, Set.of(employeeRole));
        long removedVersion = authVersion(userId);
        authenticate(userId, reducedVersion);
        assertThrows(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class,
                authorization::currentActor);
        authenticate(userId, removedVersion);
        AuthorizationPolicy.Actor removed = authorization.currentActor();
        assertTrue(removed.has("orders.create"));
        assertFalse(removed.has("reports.read"));
        assertFalse(removed.has("catalog.manage"));

        authenticate(managerId, 0);
        roles.delete(customRoleId, 2);
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM app_role WHERE id = ?",
                Integer.class, customRoleId));
    }

    @Test
    void roleEditorRejectsUnknownDuplicateAndStaleGrantChanges() {
        assertEquals("PERMISSIONS_INVALID", assertThrows(BusinessRuleException.class,
                () -> roles.update(customRoleId, 0, new RoleAdminService.UpdateRole(
                        "دور اختبار", "", List.of("unimplemented.permission")))).code());
        assertEquals("PERMISSIONS_INVALID", assertThrows(BusinessRuleException.class,
                () -> roles.update(customRoleId, 0, new RoleAdminService.UpdateRole(
                        "دور اختبار", "", List.of("reports.read", "reports.read")))).code());
        roles.update(customRoleId, 0, new RoleAdminService.UpdateRole(
                "دور اختبار", "", List.of("reports.read")));
        assertEquals("STALE_VERSION", assertThrows(BusinessRuleException.class,
                () -> roles.update(customRoleId, 0, new RoleAdminService.UpdateRole(
                        "دور اختبار", "", List.of()))).code());
    }

    private long authVersion(UUID id) {
        return jdbc.queryForObject("SELECT auth_version FROM app_user WHERE id = ?",
                Long.class, id);
    }

    @Test
    void managerCanCreateAndUpdateCustomRoleWithEveryImplementedPermission() {
        List<String> all = ImplementedPermissions.KEYS.stream().sorted().toList();
        RoleAdminService.RoleView created = roles.create(new RoleAdminService.CreateRole(
                "ALL_" + UUID.randomUUID().toString().replace("-", "").toUpperCase(),
                "دور شامل للاختبار", "", all));
        try {
            assertFalse(created.protectedRole());
            assertEquals(Set.copyOf(all), Set.copyOf(created.permissionKeys()));
            RoleAdminService.RoleView updated = roles.update(customRoleId, 0,
                    new RoleAdminService.UpdateRole("دور اختبار", "", all));
            assertEquals(Set.copyOf(all), Set.copyOf(updated.permissionKeys()));
            administration.replaceUserRoles(userId, Set.of(customRoleId));
            long before = authVersion(userId);
            authenticate(userId, before);
            AuthorizationPolicy.Actor delegated = authorization.currentActor();
            assertEquals(Set.copyOf(all), delegated.grants());
            assertFalse(delegated.protectedManager());
            assertThrows(org.springframework.security.access.AccessDeniedException.class,
                    () -> authorization.requireRefundConfirmation(delegated));
            assertThrows(org.springframework.security.access.AccessDeniedException.class,
                    () -> roles.create(new RoleAdminService.CreateRole("UNAUTHORIZED_ROLE",
                            "دور غير مخول", "", all)));
            authenticate(managerId, 0);
            roles.update(customRoleId, updated.version(),
                    new RoleAdminService.UpdateRole("دور اختبار", "", List.of()));
            authenticate(userId, before);
            assertThrows(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class,
                    authorization::currentActor);
        } finally {
            authenticate(managerId, 0);
            roles.delete(created.id(), created.version());
        }
    }

    private void authenticate(UUID id, long version) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, version), null, List.of()));
    }

    @Test
    void lastManagerAndCoreManagerGrantsCannotBeRemoved() {
        assertEquals("LAST_MANAGER_REQUIRED", assertThrows(BusinessRuleException.class,
                () -> administration.disable(managerId, true)).code());
        assertEquals("LAST_MANAGER_REQUIRED", assertThrows(BusinessRuleException.class,
                () -> administration.replaceUserRoles(managerId, Set.of())).code());
        UUID managerRole = jdbc.queryForObject("SELECT id FROM app_role WHERE code = 'SYSTEM_MANAGER'",
                UUID.class);
        assertEquals("LAST_MANAGER_REQUIRED", assertThrows(BusinessRuleException.class,
                () -> administration.replaceRoleGrants(managerRole, Set.of("users.manage"))).code());
        assertTrue(Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT active FROM app_user WHERE id = ?", Boolean.class, managerId)));
    }

    @Test
    void routineDisableCannotStrandInProgressTask() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            createInProgressTask();
            assertEquals("ASSIGNED_TASKS_IN_PROGRESS", assertThrows(BusinessRuleException.class,
                    () -> administration.disable(userId, false)).code());
            status.setRollbackOnly();
        });
    }

    @Test
    void emergencyDisableRevokesIdentityWithoutReassigningInProgressTask() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            UUID taskId = createInProgressTask();
            administration.disable(userId, true);
            assertFalse(Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT active FROM app_user WHERE id = ?", Boolean.class, userId)));
            assertEquals(userId, jdbc.queryForObject("SELECT assigned_technician_id "
                    + "FROM production_task WHERE id = ? AND status = 'IN_PROGRESS'",
                    UUID.class, taskId));
            status.setRollbackOnly();
        });
    }

    private UUID createInProgressTask() {
        UUID taskId = UUID.randomUUID();
        UUID fileId = UUID.randomUUID();
        jdbc.update("INSERT INTO file_object(id,storage_key,original_name,byte_size,"
                + "mime_classification,sha256,uploader_id,verified_at) "
                + "VALUES (?,?,'design.pdf',1,'application/pdf',?, ?,CURRENT_TIMESTAMP)",
                fileId, UUID.randomUUID(), "0".repeat(64), userId);
        jdbc.update("INSERT INTO production_task(id,number_value,created_by,title,status) "
                + "VALUES (?,nextval('task_number_seq'),?,'تصميم اختبار','CREATED')",
                taskId, userId);
        jdbc.update("INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) "
                + "VALUES (?,?,?,'DESIGN',1)", taskId, fileId, userId);
        jdbc.update("UPDATE production_task SET status = 'IN_PROGRESS', "
                + "assigned_technician_id = ?, started_at = CURRENT_TIMESTAMP, "
                + "version = version + 1, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                userId, taskId);
        return taskId;
    }
}
