package com.rowad;

import com.rowad.testing.DisposableDatabaseGuard;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class OperationalStateMigrationTests {
    private static final String PRINTING_CATEGORY = "00000000-0000-4000-8000-000000000001";

    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private JdbcTemplate runtime;

    private Connection transaction() throws SQLException {
        Connection connection = DriverManager.getConnection(
                System.getenv("ROWAD_DB_URL"), System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
        connection.setAutoCommit(false);
        return connection;
    }

    private void insertUser(Statement sql, UUID userId) throws SQLException {
        String username = "test" + userId.toString().replace("-", "");
        sql.executeUpdate("INSERT INTO app_user (id, username, normalized_username, display_name, "
                + "password_hash) VALUES ('" + userId + "', '" + username + "', '" + username
                + "', 'مستخدم تجريبي', 'test-only-hash')");
    }

    private UUID insertInvoice(Statement sql, UUID userId) throws SQLException {
        UUID itemId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID invoiceId = UUID.randomUUID();
        sql.executeUpdate("INSERT INTO catalog_item (id, name_ar, category_id, kind, unit, gross_price, active) "
                + "VALUES ('" + itemId + "', 'منتج تجريبي', '" + PRINTING_CATEGORY
                + "', 'PRODUCT', 'قطعة', 115.00, true)");
        sql.executeUpdate("INSERT INTO sales_order (id, number_value, created_by, pricing_mode, "
                + "discount_pct, total_before_discount, discount_amount, net_amount, vat_amount, gross_total) "
                + "VALUES ('" + orderId + "', nextval('order_number_seq'), '" + userId
                + "', 'CATALOG', 0, 115.00, 0.00, 100.00, 15.00, 115.00)");
        sql.executeUpdate("INSERT INTO order_line (id, order_id, position, catalog_item_id, category_id, "
                + "category_code_snapshot, category_name_snapshot, kind_snapshot, name_snapshot, unit_snapshot, "
                + "catalog_price_gross_snapshot, applied_unit_price_gross, quantity, vat_rate_pct, "
                + "gross_before_discount, discount_amount, net_amount, vat_amount, gross_after_discount) "
                + "VALUES ('" + UUID.randomUUID() + "', '" + orderId + "', 1, '" + itemId + "', '"
                + PRINTING_CATEGORY + "', 'PRINTING', 'الطباعة', 'PRODUCT', 'منتج تجريبي', 'قطعة', "
                + "115.00, 115.00, 1.000, 15, 115.00, 0.00, 100.00, 15.00, 115.00)");
        sql.executeUpdate("INSERT INTO invoice (id, order_id, number_value, issued_by, issued_at, "
                + "snapshot_json, snapshot_html, template_version) VALUES ('" + invoiceId + "', '"
                + orderId + "', nextval('invoice_number_seq'), '" + userId
                + "', CURRENT_TIMESTAMP, '{}'::jsonb, '<p>فاتورة تجريبية</p>', 'v1')");
        sql.executeUpdate("UPDATE sales_order SET invoice_id = '" + invoiceId + "' WHERE id = '" + orderId + "'");
        return invoiceId;
    }

    private void expectSqlState(Connection connection, Statement sql, String command, String expected)
            throws SQLException {
        Savepoint savepoint = connection.setSavepoint();
        SQLException failure = assertThrows(SQLException.class, () -> sql.executeUpdate(command));
        assertEquals(expected, failure.getSQLState());
        connection.rollback(savepoint);
    }

    @Test
    void eventsGetOrderedIdsAndConstrainedRecipientScopes() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            UUID userId = UUID.randomUUID();
            UUID entityId = UUID.randomUUID();
            insertUser(sql, userId);
            long first = insertEvent(sql, "OWNER", entityId, userId);
            long second = insertEvent(sql, "USER", entityId, userId);
            assertTrue(second > first);
            expectSqlState(connection, sql, "INSERT INTO domain_event (event_type, entity_id, "
                    + "entity_version, recipient_scope) VALUES ('TASK.CREATED', '" + entityId
                    + "', 0, 'USER')", "23514");
            try (ResultSet row = sql.executeQuery(
                    "SELECT payload::text FROM domain_event WHERE event_id = " + first)) {
                assertTrue(row.next());
                assertEquals("{}", row.getString(1));
            }
            connection.rollback();
        }
    }

    private long insertEvent(Statement sql, String scope, UUID entityId, UUID userId)
            throws SQLException {
        String recipientColumn = scope.equals("OWNER") ? "owner_user_id" : "recipient_user_id";
        try (ResultSet row = sql.executeQuery("INSERT INTO domain_event (event_type, entity_id, "
                + "entity_version, recipient_scope, " + recipientColumn + ") VALUES ('TASK.CREATED', '"
                + entityId + "', 1, '" + scope + "', '" + userId + "') RETURNING event_id")) {
            assertTrue(row.next());
            return row.getLong(1);
        }
    }

    @Test
    void documentJobHasOneRealTargetAndDurableClaimFields() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            UUID userId = UUID.randomUUID();
            insertUser(sql, userId);
            UUID invoiceId = insertInvoice(sql, userId);
            UUID jobId = UUID.randomUUID();
            sql.executeUpdate("INSERT INTO document_job (id, invoice_id) VALUES ('" + jobId + "', '"
                    + invoiceId + "')");
            expectSqlState(connection, sql, "UPDATE document_job SET invoice_id = NULL WHERE id = '"
                    + jobId + "'", "23514");
            expectSqlState(connection, sql, "INSERT INTO document_job (id, invoice_id) VALUES ('"
                    + UUID.randomUUID() + "', '" + invoiceId + "')", "23505");
            expectSqlState(connection, sql, "INSERT INTO document_job (id) VALUES ('"
                    + UUID.randomUUID() + "')", "23514");
            expectSqlState(connection, sql, "UPDATE document_job SET state = 'RUNNING', "
                    + "next_attempt_at = NULL, attempts = 1 WHERE id = '" + jobId + "'", "23514");
            UUID token = UUID.randomUUID();
            sql.executeUpdate("UPDATE document_job SET state = 'RUNNING', next_attempt_at = NULL, "
                    + "attempts = 1, claimed_at = CURRENT_TIMESTAMP, claim_token = '" + token
                    + "', lease_expires_at = CURRENT_TIMESTAMP + INTERVAL '5 minutes', "
                    + "worker_id = 'test-worker', version = version + 1 WHERE id = '" + jobId + "'");
            try (ResultSet row = sql.executeQuery(
                    "SELECT claim_token FROM document_job WHERE id = '" + jobId + "'")) {
                assertTrue(row.next());
                assertEquals(token, row.getObject(1, UUID.class));
            }
            sql.executeUpdate("UPDATE document_job SET state = 'RETRY', next_attempt_at = "
                    + "CURRENT_TIMESTAMP + INTERVAL '1 minute', claim_token = NULL, "
                    + "lease_expires_at = NULL, worker_id = NULL, last_error_code = 'RENDER_FAILED', "
                    + "version = version + 1 WHERE id = '" + jobId + "'");
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            connection.rollback();
        }
    }

    @Test
    void reportJobPersistsOwnerFiltersAsOfAndBoundedResultExpiry() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            UUID userId = UUID.randomUUID();
            UUID jobId = UUID.randomUUID();
            insertUser(sql, userId);
            sql.executeUpdate("INSERT INTO report_job (id, requester_id, report_type, filters_json, as_of) "
                    + "VALUES ('" + jobId + "', '" + userId
                    + "', 'ORDER_REGISTER', '{\"status\":\"PAID\"}'::jsonb, CURRENT_TIMESTAMP)");
            expectSqlState(connection, sql, "UPDATE report_job SET filters_json = '{}'::jsonb "
                    + "WHERE id = '" + jobId + "'", "23514");
            expectSqlState(connection, sql, "UPDATE report_job SET state = 'READY', "
                    + "next_attempt_at = NULL, progress_pct = 100, completed_at = CURRENT_TIMESTAMP "
                    + "WHERE id = '" + jobId + "'", "23514");
            UUID resultKey = UUID.randomUUID();
            sql.executeUpdate("UPDATE report_job SET state = 'READY', next_attempt_at = NULL, "
                    + "progress_pct = 100, completed_at = CURRENT_TIMESTAMP, "
                    + "expires_at = CURRENT_TIMESTAMP + INTERVAL '24 hours', result_storage_key = '"
                    + resultKey + "', result_sha256 = '" + "a".repeat(64)
                    + "', result_byte_size = 1234, result_part_count = 1, "
                    + "result_media_type = 'application/pdf', version = version + 1 WHERE id = '"
                    + jobId + "'");
            try (ResultSet row = sql.executeQuery("SELECT requester_id, filters_json ->> 'status', "
                    + "as_of, expires_at = completed_at + INTERVAL '24 hours' FROM report_job "
                    + "WHERE id = '" + jobId + "'")) {
                assertTrue(row.next());
                assertEquals(userId, row.getObject(1, UUID.class));
                assertEquals("PAID", row.getString(2));
                assertNotNull(row.getObject(3));
                assertTrue(row.getBoolean(4));
            }
            connection.rollback();
        }
    }

    @Test
    void maintenanceSingletonRemainsBlockingWhenLeaseIsStale() throws Exception {
        assertEquals("IDLE", runtime.queryForObject(
                "SELECT phase FROM maintenance_state WHERE singleton_id = 1", String.class));
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            expectSqlState(connection, sql, "INSERT INTO maintenance_state (singleton_id) VALUES (2)", "23514");
            expectSqlState(connection, sql, "UPDATE maintenance_state SET phase = 'QUIESCED' "
                    + "WHERE singleton_id = 1", "23514");
            sql.executeUpdate("UPDATE maintenance_state SET phase = 'QUIESCED', "
                    + "business_writes_blocked = TRUE, lease_token = '" + UUID.randomUUID()
                    + "', owner_id = 'test-host', heartbeat_at = CURRENT_TIMESTAMP - INTERVAL '2 hours', "
                    + "lease_expires_at = CURRENT_TIMESTAMP - INTERVAL '1 hour', "
                    + "version = version + 1 WHERE singleton_id = 1");
            try (ResultSet row = sql.executeQuery("SELECT business_writes_blocked, "
                    + "lease_expires_at < CURRENT_TIMESTAMP FROM maintenance_state WHERE singleton_id = 1")) {
                assertTrue(row.next());
                assertTrue(row.getBoolean(1));
                assertTrue(row.getBoolean(2));
            }
            connection.rollback();
        }
        assertFalse(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_table_privilege(current_user, 'maintenance_state', 'DELETE')", Boolean.class)));
    }

    @Test
    void idempotencyKeysAreUniquePerActorAndOperation() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            UUID firstUser = UUID.randomUUID();
            UUID secondUser = UUID.randomUUID();
            insertUser(sql, firstUser);
            insertUser(sql, secondUser);
            UUID recordId = insertIdempotency(sql, firstUser, "orders.create", "same-key");
            expectSqlState(connection, sql, "UPDATE idempotency_record SET request_hash = '"
                    + "b".repeat(64) + "' WHERE id = '" + recordId + "'", "23514");
            insertIdempotency(sql, secondUser, "orders.create", "same-key");
            insertIdempotency(sql, firstUser, "tasks.create", "same-key");
            expectSqlState(connection, sql, "INSERT INTO idempotency_record (id, actor_user_id, "
                    + "operation, idempotency_key, request_hash) VALUES ('" + UUID.randomUUID()
                    + "', '" + firstUser + "', 'orders.create', 'same-key', '" + "b".repeat(64)
                    + "')", "23505");
            sql.executeUpdate("UPDATE idempotency_record SET state = 'COMPLETED', "
                    + "resource_id = '" + UUID.randomUUID() + "', result_code = 201, "
                    + "result_location = '/api/v1/orders/example', "
                    + "response_body = '{\"id\":\"example\"}'::jsonb, completed_at = CURRENT_TIMESTAMP "
                    + "WHERE id = '" + recordId + "'");
            expectSqlState(connection, sql, "UPDATE idempotency_record SET result_code = 202 "
                    + "WHERE id = '" + recordId + "'", "23514");
            try (ResultSet row = sql.executeQuery("SELECT result_code, response_body ->> 'id', "
                    + "expires_at >= created_at + INTERVAL '24 hours' FROM idempotency_record "
                    + "WHERE id = '" + recordId + "'")) {
                assertTrue(row.next());
                assertEquals(201, row.getInt(1));
                assertEquals("example", row.getString(2));
                assertTrue(row.getBoolean(3));
            }
            connection.rollback();
        }
    }

    private UUID insertIdempotency(Statement sql, UUID userId, String operation, String key)
            throws SQLException {
        UUID id = UUID.randomUUID();
        sql.executeUpdate("INSERT INTO idempotency_record (id, actor_user_id, operation, "
                + "idempotency_key, request_hash) VALUES ('" + id + "', '" + userId + "', '"
                + operation + "', '" + key + "', '" + "a".repeat(64) + "')");
        return id;
    }

    @Test
    void committedEventAndJobSurviveSeparateApplicationContexts() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID entityId = UUID.randomUUID();
        UUID jobId = UUID.randomUUID();
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            insertUser(sql, userId);
            connection.commit();
        }
        try {
            try (ConfigurableApplicationContext first = new SpringApplicationBuilder(RowadApplication.class)
                    .profiles("test").run()) {
                JdbcTemplate jdbc = first.getBean(JdbcTemplate.class);
                jdbc.update("INSERT INTO domain_event (event_type, entity_id, entity_version, "
                                + "recipient_scope, recipient_user_id) VALUES ('TASK.CREATED', ?, 1, 'USER', ?)",
                        entityId, userId);
                jdbc.update("INSERT INTO report_job (id, requester_id, report_type, filters_json, as_of) "
                                + "VALUES (?, ?, 'TASK_OVERVIEW', '{}'::jsonb, CURRENT_TIMESTAMP)",
                        jobId, userId);
            }
            try (ConfigurableApplicationContext second = new SpringApplicationBuilder(RowadApplication.class)
                    .profiles("test").run()) {
                JdbcTemplate jdbc = second.getBean(JdbcTemplate.class);
                assertEquals(1, jdbc.queryForObject(
                        "SELECT count(*) FROM domain_event WHERE entity_id = ?", Integer.class, entityId));
                assertEquals(1, jdbc.queryForObject(
                        "SELECT count(*) FROM report_job WHERE id = ?", Integer.class, jobId));
            }
        } finally {
            try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
                sql.executeUpdate("DELETE FROM domain_event WHERE entity_id = '" + entityId + "'");
                sql.executeUpdate("DELETE FROM report_job WHERE id = '" + jobId + "'");
                sql.executeUpdate("DELETE FROM app_user WHERE id = '" + userId + "'");
                connection.commit();
            }
        }
    }
}
