package com.rowad;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.commands.CommandOperation;
import com.rowad.shared.commands.IdempotencyService;
import com.rowad.shared.concurrency.AtomicTaskClaimer;
import com.rowad.shared.concurrency.OrderRowLock;
import com.rowad.testing.DisposableDatabaseGuard;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class CommandTransactionIntegrationTests {
    private static final UUID PRINTING_CATEGORY = UUID.fromString("00000000-0000-4000-8000-000000000001");

    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private AuthorizationPolicy authorization;
    @Autowired private IdempotencyService idempotency;
    @Autowired private AtomicTaskClaimer claimer;
    @Autowired private OrderRowLock orderLock;
    @Autowired private PlatformTransactionManager transactions;
    private final List<UUID> testUsers = new ArrayList<>();
    private final List<UUID> testTasks = new ArrayList<>();
    private final List<UUID> testFiles = new ArrayList<>();
    private final List<UUID> testOrders = new ArrayList<>();
    private final List<UUID> testItems = new ArrayList<>();

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String username = "test" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user (id, username, normalized_username, display_name, password_hash, "
                + "must_change_password) VALUES (?, ?, ?, 'مستخدم اختباري', 'test-only-hash', false)",
                id, username, username);
        jdbc.update("INSERT INTO user_role (id, user_id, role_id) "
                + "SELECT ?, ?, id FROM app_role WHERE code = ?", UUID.randomUUID(), id, role);
        testUsers.add(id);
        return id;
    }

    private void session(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(new SessionActor(id, 0), null, List.of()));
    }

    @AfterEach
    void clearSessionAndDisposableFixtures() throws SQLException {
        SecurityContextHolder.clearContext();
        if (testUsers.isEmpty()) return;
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        try (Connection connection = DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"))) {
            connection.setAutoCommit(false);
            try {
                // Only this verified disposable database may remove started test tasks.
                // Both trigger changes and row deletions commit or roll back together.
                try (Statement sql = connection.createStatement()) {
                    sql.execute("ALTER TABLE task_attachment DISABLE TRIGGER task_attachment_guard");
                    sql.execute("ALTER TABLE production_task DISABLE TRIGGER production_task_transition_guard");
                }
                deleteByIds(connection, "idempotency_record", "actor_user_id", testUsers);
                deleteByIds(connection, "domain_event", "owner_user_id", testUsers);
                deleteByIds(connection, "task_attachment", "task_id", testTasks);
                deleteByIds(connection, "production_task", "id", testTasks);
                deleteByIds(connection, "file_object", "id", testFiles);
                deleteByIds(connection, "order_line", "order_id", testOrders);
                deleteByIds(connection, "sales_order", "id", testOrders);
                deleteByIds(connection, "catalog_item", "id", testItems);
                deleteByIds(connection, "user_role", "user_id", testUsers);
                deleteByIds(connection, "app_user", "id", testUsers);
                try (Statement sql = connection.createStatement()) {
                    sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
                    sql.execute("ALTER TABLE production_task ENABLE TRIGGER production_task_transition_guard");
                    sql.execute("ALTER TABLE task_attachment ENABLE TRIGGER task_attachment_guard");
                }
                connection.commit();
            } catch (SQLException failure) {
                connection.rollback();
                throw failure;
            }
        }
    }

    private static void deleteByIds(Connection connection, String table, String column,
            List<UUID> ids) throws SQLException {
        if (ids.isEmpty()) return;
        // Table/column names are private literals above; values are always bound UUIDs.
        try (PreparedStatement delete = connection.prepareStatement(
                "DELETE FROM " + table + " WHERE " + column + " = ?")) {
            for (UUID id : ids) {
                delete.setObject(1, id);
                delete.addBatch();
            }
            delete.executeBatch();
        }
    }

    private void event(UUID resourceId, UUID owner) {
        jdbc.update("INSERT INTO domain_event (event_type, entity_id, entity_version, "
                + "owner_user_id, recipient_scope) VALUES ('TEST_COMMAND', ?, 0, ?, 'OWNER')",
                resourceId, owner);
    }

    private int events(UUID resourceId) {
        return jdbc.queryForObject("SELECT count(*) FROM domain_event "
                + "WHERE event_type = 'TEST_COMMAND' AND entity_id = ?", Integer.class, resourceId);
    }

    @Test
    void concurrentSameKeyCommitsOneEffectAndResponseLossReplaysIt() throws Exception {
        UUID actor = user("EMPLOYEE");
        String key = "concurrent-" + UUID.randomUUID();
        UUID resource = UUID.randomUUID();
        AtomicInteger effects = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            Future<CommandResult> first = workers.submit(() -> {
                session(actor);
                try {
                    return idempotency.execute(CommandOperation.ORDERS_CREATE, key, null,
                            Map.of("item", "طباعة", "quantity", 2),
                            current -> authorization.requireGrant(current, "orders.create"), () -> {
                                effects.incrementAndGet();
                                event(resource, actor);
                                entered.countDown();
                                try { assertTrue(release.await(15, TimeUnit.SECONDS)); }
                                catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                    throw new IllegalStateException(interrupted);
                                }
                                return new CommandResult(201, resource, "/api/v1/orders/" + resource,
                                        "{\"id\":\"" + resource + "\"}");
                            });
                } finally { SecurityContextHolder.clearContext(); }
            });
            assertTrue(entered.await(15, TimeUnit.SECONDS));
            Future<CommandResult> second = workers.submit(() -> {
                session(actor);
                try {
                    secondStarted.countDown();
                    return idempotency.execute(CommandOperation.ORDERS_CREATE, key, null,
                            Map.of("quantity", 2, "item", "طباعة"),
                            current -> authorization.requireGrant(current, "orders.create"), () -> {
                                effects.incrementAndGet();
                                event(UUID.randomUUID(), actor);
                                return new CommandResult(201, UUID.randomUUID(), null, "{}");
                            });
                } finally { SecurityContextHolder.clearContext(); }
            });
            assertTrue(secondStarted.await(15, TimeUnit.SECONDS));
            release.countDown();
            CommandResult original = first.get(20, TimeUnit.SECONDS);
            CommandResult replay = second.get(20, TimeUnit.SECONDS);
            assertEquals(original, replay);
            assertEquals(1, effects.get());
            assertEquals(1, events(resource));
            session(actor);
            CommandResult afterLostResponse = idempotency.execute(CommandOperation.ORDERS_CREATE, key, null,
                    Map.of("item", "طباعة", "quantity", 2),
                    current -> authorization.requireGrant(current, "orders.create"),
                    () -> { throw new AssertionError("Replay ran the business effect"); });
            assertEquals(original, afterLostResponse);
            assertEquals(1, events(resource));
            assertTrue(Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT expires_at >= created_at + INTERVAL '24 hours' "
                    + "FROM idempotency_record WHERE actor_user_id = ? "
                    + "AND operation = 'orders.create' AND idempotency_key = ?",
                    Boolean.class, actor, key)));
            BusinessRuleException changed = assertThrows(BusinessRuleException.class,
                    () -> idempotency.execute(CommandOperation.ORDERS_CREATE, key, null,
                            Map.of("quantity", 3),
                            current -> authorization.requireGrant(current, "orders.create"),
                            () -> { throw new AssertionError("Changed key ran the business effect"); }));
            assertEquals("IDEMPOTENCY_KEY_REUSED", changed.code());
            jdbc.update("DELETE FROM user_role WHERE user_id = ?", actor);
            assertThrows(AccessDeniedException.class,
                    () -> idempotency.execute(CommandOperation.ORDERS_CREATE, key, null,
                            Map.of("item", "طباعة", "quantity", 2),
                            current -> authorization.requireGrant(current, "orders.create"),
                            () -> { throw new AssertionError("Unauthorized retry ran effect"); }));
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }

    @Test
    void failedBusinessTransactionLeavesNeitherEffectNorCompletedKey() {
        UUID actor = user("EMPLOYEE");
        session(actor);
        UUID resource = UUID.randomUUID();
        String key = "rollback-" + UUID.randomUUID();
        assertThrows(IllegalStateException.class,
                () -> idempotency.execute(CommandOperation.ORDERS_CREATE, key, null,
                        Map.of("task", "اختبار"),
                        current -> authorization.requireGrant(current, "orders.create"), () -> {
                            event(resource, actor);
                            throw new IllegalStateException("Simulated failure before commit");
                        }));
        assertEquals(0, events(resource));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM idempotency_record "
                + "WHERE actor_user_id = ? AND operation = 'orders.create' "
                + "AND idempotency_key = ?", Integer.class, actor, key));
        assertThrows(AccessDeniedException.class,
                () -> idempotency.execute(CommandOperation.REFUNDS_CONFIRM,
                        "forbidden-" + UUID.randomUUID(), resource, Map.of("resource", resource),
                        current -> {}, () -> { throw new AssertionError("Unauthorized refund callback"); }));
    }

    @Test
    void requiredOperationNamespacesUseTheSameAtomicReplayProtocol() {
        UUID actor = user("SYSTEM_MANAGER");
        for (String role : List.of("EMPLOYEE", "CASHIER", "TECHNICIAN")) {
            jdbc.update("INSERT INTO user_role (id, user_id, role_id) "
                    + "SELECT ?, ?, id FROM app_role WHERE code = ?", UUID.randomUUID(), actor, role);
        }
        session(actor);
        for (CommandOperation operation : CommandOperation.values()) {
            UUID resource = UUID.randomUUID();
            String key = "namespace-" + UUID.randomUUID();
            Map<String, Object> request = Map.of("resource", resource, "action", operation.code());
            UUID target = operation.requiresTarget() ? resource : null;
            CommandResult original = idempotency.execute(operation, key, target, request,
                    current -> assertEquals(actor, current.id()), () -> {
                        event(resource, actor);
                        return new CommandResult(200, resource, null, "{\"ok\":true}");
                    });
            assertEquals(original, idempotency.execute(operation, key, target, request,
                    current -> assertEquals(actor, current.id()),
                    () -> { throw new AssertionError("Namespace replay repeated effect"); }));
            assertEquals(1, events(resource));
            if (operation.requiresTarget()) {
                assertThrows(BusinessRuleException.class,
                        () -> idempotency.execute(operation, key, UUID.randomUUID(), request,
                                current -> assertEquals(actor, current.id()),
                                () -> { throw new AssertionError("Changed target repeated effect"); }));
            }
        }
    }

    private UUID createdTask(UUID creator) {
        UUID task = UUID.randomUUID();
        UUID file = UUID.randomUUID();
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            jdbc.update("INSERT INTO production_task (id, number_value, created_by, title) "
                    + "VALUES (?, nextval('task_number_seq'), ?, 'مهمة تنافس')", task, creator);
            jdbc.update("INSERT INTO file_object (id, storage_key, original_name, byte_size, "
                    + "mime_classification, sha256, uploader_id, verified_at) "
                    + "VALUES (?, ?, 'design.pdf', 100, 'application/pdf', ?, ?, CURRENT_TIMESTAMP)",
                    file, UUID.randomUUID(), "a".repeat(64), creator);
            jdbc.update("INSERT INTO task_attachment (task_id, file_id, attached_by, kind, position) "
                    + "VALUES (?, ?, ?, 'DESIGN', 1)", task, file, creator);
        });
        testTasks.add(task);
        testFiles.add(file);
        return task;
    }

    @Test
    void twoTechniciansCannotClaimSameTaskAndWinnerRetryDoesNotClaimTwice() throws Exception {
        UUID creator = user("EMPLOYEE");
        UUID firstTech = user("TECHNICIAN");
        UUID secondTech = user("TECHNICIAN");
        UUID task = createdTask(creator);
        String key = "start-" + UUID.randomUUID();
        var workers = Executors.newFixedThreadPool(2);
        try {
            Future<Object> first = workers.submit(() -> startAttempt(task, firstTech, key));
            Future<Object> second = workers.submit(() -> startAttempt(task, secondTech, key));
            Object left = first.get(20, TimeUnit.SECONDS);
            Object right = second.get(20, TimeUnit.SECONDS);
            assertTrue((left instanceof CommandResult) != (right instanceof CommandResult));
            assertTrue((left instanceof BusinessRuleException) != (right instanceof BusinessRuleException));
            CommandResult winner = left instanceof CommandResult result ? result : (CommandResult) right;
            UUID winnerId = left instanceof CommandResult ? firstTech : secondTech;
            assertEquals(task, winner.resourceId());
            assertEquals(winnerId, jdbc.queryForObject(
                    "SELECT assigned_technician_id FROM production_task WHERE id = ?", UUID.class, task));
            assertEquals(1L, jdbc.queryForObject(
                    "SELECT version FROM production_task WHERE id = ?", Long.class, task));
            assertEquals(1, events(task));
            session(winnerId);
            assertEquals(winner, idempotency.execute(CommandOperation.TASKS_START, key, task,
                    Map.of("taskId", task),
                    actor -> authorization.requireGrant(actor, "tasks.start"),
                    () -> { throw new AssertionError("Start replay claimed again"); }));
        } finally { workers.shutdownNow(); }
    }

    private Object startAttempt(UUID task, UUID technician, String key) {
        session(technician);
        try {
            return idempotency.execute(CommandOperation.TASKS_START, key, task,
                    Map.of("taskId", task),
                    actor -> authorization.requireGrant(actor, "tasks.start"), () -> {
                        AtomicTaskClaimer.Claim claim = claimer.claim(task);
                        assertEquals(technician, claim.technicianId());
                        event(task, technician);
                        return new CommandResult(200, task, "/api/v1/tasks/" + task,
                                "{\"taskId\":\"" + task + "\"}");
                    });
        } catch (BusinessRuleException conflict) {
            return conflict;
        } finally { SecurityContextHolder.clearContext(); }
    }

    @Test
    void orderLockNeedsTransactionAndChecksAuthorizationBeforeReturningFacts() {
        UUID actor = user("EMPLOYEE");
        UUID item = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            jdbc.update("INSERT INTO catalog_item (id, name_ar, category_id, kind, unit, gross_price, active) "
                    + "VALUES (?, 'منتج اختبار', ?, 'PRODUCT', 'قطعة', 115.00, true)", item, PRINTING_CATEGORY);
            jdbc.update("INSERT INTO sales_order (id, number_value, created_by, pricing_mode, "
                    + "discount_pct, total_before_discount, discount_amount, net_amount, vat_amount, gross_total) "
                    + "VALUES (?, nextval('order_number_seq'), ?, 'CATALOG', 0, 115.00, 0.00, 100.00, 15.00, 115.00)",
                    order, actor);
            jdbc.update("INSERT INTO order_line (id, order_id, position, catalog_item_id, category_id, "
                    + "category_code_snapshot, category_name_snapshot, kind_snapshot, name_snapshot, "
                    + "unit_snapshot, catalog_price_gross_snapshot, applied_unit_price_gross, quantity, "
                    + "vat_rate_pct, gross_before_discount, discount_amount, net_amount, vat_amount, "
                    + "gross_after_discount) VALUES (?, ?, 1, ?, ?, 'PRINTING', 'الطباعة', 'PRODUCT', "
                    + "'منتج اختبار', 'قطعة', 115.00, 115.00, 1.000, 15, 115.00, 0.00, 100.00, 15.00, 115.00)",
                    UUID.randomUUID(), order, item, PRINTING_CATEGORY);
        });
        testItems.add(item);
        testOrders.add(order);
        session(actor);
        assertThrows(org.springframework.transaction.IllegalTransactionStateException.class,
                () -> orderLock.lock(order, (current, facts) -> {}));
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            assertEquals(order, orderLock.lock(order, (current, facts) -> {
                authorization.requireGrant(current, "orders.update.own");
                assertEquals(current.id(), facts.createdBy());
            }).id());
        });
        assertNotNull(jdbc.queryForObject("SELECT id FROM sales_order WHERE id = ?", UUID.class, order));
    }
}
