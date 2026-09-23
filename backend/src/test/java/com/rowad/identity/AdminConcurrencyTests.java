package com.rowad.identity;

import com.rowad.operations.BusinessRuleException;
import com.rowad.testing.DisposableDatabaseGuard;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class AdminConcurrencyTests {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordService passwords;
    @Autowired private IdentityAdministrationService administration;
    @Autowired private UserAdminService users;
    @Autowired private RoleAdminService roles;
    @Autowired private PlatformTransactionManager transactionManager;
    private UUID managerA;
    private UUID managerB;
    private UUID technician;
    private UUID employeeRole;
    private UUID technicianRole;

    @BeforeEach
    void seed() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        managerA = insertUser("managera");
        managerB = insertUser("managerb");
        technician = insertUser("technician");
        employeeRole = jdbc.queryForObject("SELECT id FROM app_role WHERE code='EMPLOYEE'", UUID.class);
        technicianRole = jdbc.queryForObject("SELECT id FROM app_role WHERE code='TECHNICIAN'", UUID.class);
        UUID managerRole = jdbc.queryForObject("SELECT id FROM app_role WHERE code='SYSTEM_MANAGER'", UUID.class);
        assign(managerA, managerRole);
        assign(managerB, managerRole);
        assign(technician, technicianRole);
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        jdbc.update("DELETE FROM user_role WHERE user_id IN (?,?,?)", managerA, managerB, technician);
        jdbc.update("DELETE FROM app_user WHERE id IN (?,?,?)", managerA, managerB, technician);
    }

    private UUID insertUser(String prefix) {
        UUID id = UUID.randomUUID();
        String name = prefix + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'اختبار الإدارة',?,false)",
                id, name, name, passwords.hash("Test-Admin-2026!".toCharArray()));
        return id;
    }

    private void assign(UUID user, UUID role) {
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",
                UUID.randomUUID(), user, role);
    }

    private void authenticate(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }

    private record Outcome(boolean succeeded, String errorCode) {}

    private Outcome runAs(UUID actor, Runnable command, CountDownLatch ready,
            CountDownLatch start) {
        try {
            authenticate(actor);
            ready.countDown();
            assertTrue(start.await(10, TimeUnit.SECONDS));
            command.run();
            return new Outcome(true, null);
        } catch (BusinessRuleException denied) {
            return new Outcome(false, denied.code());
        } catch (org.springframework.security.access.AccessDeniedException
                | org.springframework.security.authentication.AuthenticationCredentialsNotFoundException denied) {
            return new Outcome(false, "STALE_ADMIN_SESSION");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private List<Outcome> race(Callable<Outcome> first, Callable<Outcome> second,
            CountDownLatch ready, CountDownLatch start) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Outcome> a = pool.submit(first);
            Future<Outcome> b = pool.submit(second);
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            return List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private void assertExactlyOneManagerAction(List<Outcome> outcomes) {
        assertEquals(1, outcomes.stream().filter(Outcome::succeeded).count(), outcomes.toString());
        assertTrue(outcomes.stream().filter(outcome -> !outcome.succeeded())
                .allMatch(outcome -> Set.of("LAST_MANAGER_REQUIRED", "STALE_ADMIN_SESSION")
                        .contains(outcome.errorCode())), outcomes.toString());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM app_user u "
                + "JOIN user_role ur ON ur.user_id=u.id JOIN app_role r ON r.id=ur.role_id "
                + "WHERE u.active=true AND r.code='SYSTEM_MANAGER' AND u.id IN (?,?)",
                Integer.class, managerA, managerB));
    }

    @Test
    void twoSimultaneousManagerDeactivationsCannotRemoveBoth() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Outcome> outcomes = race(
                () -> runAs(managerA, () -> administration.disable(managerB, false), ready, start),
                () -> runAs(managerB, () -> administration.disable(managerA, false), ready, start),
                ready, start);
        assertExactlyOneManagerAction(outcomes);
    }

    @Test
    void concurrentRoleRemovalAndAccountDeactivationPreserveOneManager() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Outcome> outcomes = race(
                () -> runAs(managerA, () -> users.patch(managerB, 0,
                        new UserAdminService.PatchUser(null, null, null,
                                List.of(employeeRole))), ready, start),
                () -> runAs(managerB, () -> administration.disable(managerA, false), ready, start),
                ready, start);
        assertExactlyOneManagerAction(outcomes);
    }

    @Test
    void concurrentGrantEditAndAccountDeactivationKeepAdministratorUsable() throws Exception {
        UUID managerRole = jdbc.queryForObject("SELECT id FROM app_role WHERE code='SYSTEM_MANAGER'",
                UUID.class);
        UUID originalCatalogGrant = jdbc.queryForObject("SELECT id FROM role_permission "
                + "WHERE role_id=? AND permission_key='catalog.manage'", UUID.class, managerRole);
        long originalVersion = jdbc.queryForObject("SELECT version FROM app_role WHERE id=?",
                Long.class, managerRole);
        Set<String> replacement = Set.copyOf(jdbc.query("SELECT permission_key FROM role_permission "
                + "WHERE role_id=? AND permission_key <> 'catalog.manage'",
                (row, index) -> row.getString(1), managerRole));
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            race(() -> runAs(managerA, () -> administration.replaceRoleGrants(
                            managerRole, replacement), ready, start),
                    () -> runAs(managerB, () -> administration.disable(managerA, false), ready, start),
                    ready, start);
            assertTrue(jdbc.queryForObject("SELECT count(*) FROM app_user u JOIN user_role ur "
                    + "ON ur.user_id=u.id WHERE u.active=true AND ur.role_id=? AND u.id IN (?,?)",
                    Integer.class, managerRole, managerA, managerB) >= 1);
            assertEquals(Set.of("users.manage", "roles.manage"), Set.copyOf(jdbc.query(
                    "SELECT permission_key FROM role_permission WHERE role_id=? "
                    + "AND permission_key IN ('users.manage','roles.manage')",
                    (row, index) -> row.getString(1), managerRole)));
        } finally {
            jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) "
                    + "VALUES (?,?,'catalog.manage') ON CONFLICT (role_id,permission_key) DO NOTHING",
                    originalCatalogGrant, managerRole);
            jdbc.update("UPDATE app_role SET version=? WHERE id=?", originalVersion, managerRole);
        }
    }

    @Test
    void inProgressTechnicianBlocksRoutineRoleAndGrantRemovalWithTaskNumber() {
        authenticate(managerA);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            UUID taskId = createInProgressTask();
            String number = jdbc.queryForObject("SELECT display_number FROM production_task "
                    + "WHERE id=?", String.class, taskId);
            BusinessRuleException deactivation = assertThrows(BusinessRuleException.class,
                    () -> administration.disable(technician, false));
            assertEquals("ASSIGNED_TASKS_IN_PROGRESS", deactivation.code());
            assertTrue(deactivation.getMessage().contains(number));
            BusinessRuleException unassignment = assertThrows(BusinessRuleException.class,
                    () -> administration.replaceUserRoles(technician, Set.of(employeeRole)));
            assertEquals("ASSIGNED_TASKS_IN_PROGRESS", unassignment.code());
            assertTrue(unassignment.getMessage().contains(number));
            BusinessRuleException grantRemoval = assertThrows(BusinessRuleException.class,
                    () -> administration.replaceRoleGrants(technicianRole,
                            Set.of("tasks.read.all", "tasks.start")));
            assertEquals("ASSIGNED_TASKS_IN_PROGRESS", grantRemoval.code());
            assertTrue(grantRemoval.getMessage().contains(number));
            assertEquals(technician, jdbc.queryForObject("SELECT assigned_technician_id "
                    + "FROM production_task WHERE id=?", UUID.class, taskId));
            assertTrue(Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT active FROM app_user WHERE id=?", Boolean.class, technician)));
            status.setRollbackOnly();
        });
    }

    @Test
    void laterRoleChangeDoesNotRewriteCompletedTaskIdentity() {
        authenticate(managerA);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            UUID taskId = createInProgressTask();
            jdbc.update("UPDATE production_task SET status='COMPLETED', "
                    + "ended_at=CURRENT_TIMESTAMP, version=version+1 WHERE id=?", taskId);
            administration.replaceUserRoles(technician, Set.of(employeeRole));
            assertEquals(technician, jdbc.queryForObject("SELECT created_by "
                    + "FROM production_task WHERE id=?", UUID.class, taskId));
            assertEquals(technician, jdbc.queryForObject("SELECT assigned_technician_id "
                    + "FROM production_task WHERE id=?", UUID.class, taskId));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM app_user WHERE id=?",
                    Integer.class, technician));
            status.setRollbackOnly();
        });
    }

    @Test
    void assignedCustomRoleCannotBeDeletedUntilAssignmentsAreResolved() {
        authenticate(managerA);
        String code = "CUSTOM_" + UUID.randomUUID().toString().replace("-", "").toUpperCase();
        RoleAdminService.RoleView created = roles.create(new RoleAdminService.CreateRole(
                code, "دور مؤقت", "اختبار", List.of("tasks.read.all")));
        try {
            administration.replaceUserRoles(technician, Set.of(technicianRole, created.id()));
            assertEquals("ROLE_ASSIGNED", assertThrows(BusinessRuleException.class,
                    () -> roles.delete(created.id(), created.version())).code());
            administration.replaceUserRoles(technician, Set.of(technicianRole));
            roles.delete(created.id(), created.version());
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM app_role WHERE id=?",
                    Integer.class, created.id()));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM app_user WHERE id=?",
                    Integer.class, technician));
        } finally {
            jdbc.update("DELETE FROM user_role WHERE role_id=?", created.id());
            jdbc.update("DELETE FROM app_role WHERE id=?", created.id());
        }
    }

    private UUID createInProgressTask() {
        UUID taskId = UUID.randomUUID();
        UUID fileId = UUID.randomUUID();
        jdbc.update("INSERT INTO file_object(id,storage_key,original_name,byte_size,"
                + "mime_classification,sha256,uploader_id,verified_at) "
                + "VALUES (?,?,'design.pdf',1,'application/pdf',?, ?,CURRENT_TIMESTAMP)",
                fileId, UUID.randomUUID(), "0".repeat(64), technician);
        jdbc.update("INSERT INTO production_task(id,number_value,created_by,title,status) "
                + "VALUES (?,nextval('task_number_seq'),?,'تصميم اختبار','CREATED')",
                taskId, technician);
        jdbc.update("INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) "
                + "VALUES (?,?,?,'DESIGN',1)", taskId, fileId, technician);
        jdbc.update("UPDATE production_task SET status='IN_PROGRESS', assigned_technician_id=?, "
                + "started_at=CURRENT_TIMESTAMP, version=version+1, "
                + "updated_at=CURRENT_TIMESTAMP WHERE id=?", technician, taskId);
        return taskId;
    }
}
