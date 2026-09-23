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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Task and historical-reference checks executed with rowad_runtime. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class TaskIntegrityTests {
    private static final String PRINTING_CATEGORY = "00000000-0000-4000-8000-000000000001";

    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    private record Fixture(UUID taskId, UUID creatorId, UUID technicianId, UUID fileId) {}

    private Connection runtimeTransaction() throws SQLException {
        Connection connection = DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),
                System.getenv("ROWAD_DB_RUNTIME_USER"), System.getenv("ROWAD_DB_RUNTIME_PASSWORD"));
        connection.setAutoCommit(false);
        return connection;
    }

    private UUID user(Statement sql) throws SQLException {
        UUID id = UUID.randomUUID();
        String username = "test" + id.toString().replace("-", "");
        sql.executeUpdate("INSERT INTO app_user (id, username, normalized_username, display_name, "
                + "password_hash) VALUES ('" + id + "', '" + username + "', '" + username
                + "', 'مستخدم تجريبي', 'test-only-hash')");
        return id;
    }

    private UUID file(Statement sql, UUID uploader) throws SQLException {
        UUID id = UUID.randomUUID();
        sql.executeUpdate("INSERT INTO file_object (id, storage_key, original_name, byte_size, "
                + "mime_classification, sha256, uploader_id, verified_at) VALUES ('" + id + "', '"
                + UUID.randomUUID() + "', 'design.pdf', 100, 'application/pdf', '"
                + "a".repeat(64) + "', '" + uploader + "', CURRENT_TIMESTAMP)");
        return id;
    }

    private Fixture createdTask(Statement sql) throws SQLException {
        UUID creator = user(sql);
        UUID technician = user(sql);
        UUID task = UUID.randomUUID();
        sql.executeUpdate("INSERT INTO production_task (id, number_value, created_by, title) VALUES ('"
                + task + "', nextval('task_number_seq'), '" + creator + "', 'مهمة تجريبية')");
        UUID design = file(sql, creator);
        sql.executeUpdate("INSERT INTO task_attachment (task_id, file_id, attached_by, kind, position) "
                + "VALUES ('" + task + "', '" + design + "', '" + creator + "', 'DESIGN', 1)");
        return new Fixture(task, creator, technician, design);
    }

    private void reject(Connection connection, Statement sql, String command, String state)
            throws SQLException {
        Savepoint before = connection.setSavepoint();
        SQLException failure = assertThrows(SQLException.class, () -> sql.executeUpdate(command));
        assertEquals(state, failure.getSQLState(), command);
        connection.rollback(before);
    }

    @Test
    void taskMustStartCreatedAndStateFieldsMustMatch() throws Exception {
        try (Connection connection = runtimeTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = createdTask(sql);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            reject(connection, sql, "INSERT INTO production_task (id, number_value, created_by, title, "
                    + "status, assigned_technician_id, started_at, ended_at) VALUES ('"
                    + UUID.randomUUID() + "', nextval('task_number_seq'), '" + fixture.creatorId()
                    + "', 'إدخال متجاوز', 'COMPLETED', '" + fixture.technicianId()
                    + "', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)", "23514");
            reject(connection, sql, "UPDATE production_task SET assigned_technician_id = '"
                    + fixture.technicianId() + "' WHERE id = '" + fixture.taskId() + "'", "23514");
            reject(connection, sql, "UPDATE production_task SET status = 'IN_PROGRESS', "
                    + "assigned_technician_id = '" + fixture.technicianId() + "' WHERE id = '"
                    + fixture.taskId() + "'", "23514");
            reject(connection, sql, "UPDATE production_task SET status = 'COMPLETED', "
                    + "assigned_technician_id = '" + fixture.technicianId()
                    + "', started_at = CURRENT_TIMESTAMP, ended_at = CURRENT_TIMESTAMP WHERE id = '"
                    + fixture.taskId() + "'", "23514");
            sql.executeUpdate("UPDATE production_task SET status = 'IN_PROGRESS', "
                    + "assigned_technician_id = '" + fixture.technicianId()
                    + "', started_at = CURRENT_TIMESTAMP, version = version + 1 WHERE id = '"
                    + fixture.taskId() + "'");
            reject(connection, sql, "UPDATE production_task SET status = 'CREATED', "
                    + "assigned_technician_id = NULL, started_at = NULL WHERE id = '"
                    + fixture.taskId() + "'", "23514");
            reject(connection, sql, "UPDATE production_task SET status = 'FAILED', "
                    + "ended_at = CURRENT_TIMESTAMP, failure_reason = '   ' WHERE id = '"
                    + fixture.taskId() + "'", "23514");
            reject(connection, sql, "UPDATE production_task SET status = 'FAILED', "
                    + "ended_at = started_at - INTERVAL '1 second', failure_reason = 'سبب' WHERE id = '"
                    + fixture.taskId() + "'", "23514");
            reject(connection, sql, "UPDATE production_task SET status = 'COMPLETED', "
                    + "ended_at = CURRENT_TIMESTAMP, failure_reason = 'سبب غير مسموح' WHERE id = '"
                    + fixture.taskId() + "'", "23514");
            sql.executeUpdate("UPDATE production_task SET status = 'COMPLETED', "
                    + "ended_at = CURRENT_TIMESTAMP, version = version + 1 WHERE id = '"
                    + fixture.taskId() + "'");
            reject(connection, sql, "UPDATE production_task SET status = 'IN_PROGRESS', "
                    + "ended_at = NULL WHERE id = '" + fixture.taskId() + "'", "23514");
            connection.rollback();
        }
    }

    @Test
    void claimingLocksSpecificationsOptionsAttachmentsAndMetadata() throws Exception {
        try (Connection connection = runtimeTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = createdTask(sql);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            sql.executeUpdate("UPDATE production_task SET title = 'تعديل قبل البدء' WHERE id = '"
                    + fixture.taskId() + "'");
            sql.executeUpdate("UPDATE production_task SET status = 'IN_PROGRESS', "
                    + "assigned_technician_id = '" + fixture.technicianId()
                    + "', started_at = CURRENT_TIMESTAMP, version = version + 1 WHERE id = '"
                    + fixture.taskId() + "'");
            reject(connection, sql, "UPDATE production_task SET title = 'تعديل ممنوع' WHERE id = '"
                    + fixture.taskId() + "'", "23514");
            reject(connection, sql, "UPDATE production_task SET assigned_technician_id = '"
                    + fixture.creatorId() + "' WHERE id = '" + fixture.taskId() + "'", "23514");
            reject(connection, sql, "UPDATE production_task SET version = version + 1 WHERE id = '"
                    + fixture.taskId() + "'", "23514");
            reject(connection, sql, "UPDATE production_task SET updated_at = CURRENT_TIMESTAMP + "
                    + "INTERVAL '1 day' WHERE id = '" + fixture.taskId() + "'", "23514");
            reject(connection, sql, "INSERT INTO task_application_option "
                    + "(task_id, option_code, label_snapshot) SELECT '" + fixture.taskId()
                    + "', code, name_ar FROM application_option WHERE code = 'FOREX'", "23514");
            reject(connection, sql, "DELETE FROM task_attachment WHERE task_id = '"
                    + fixture.taskId() + "'", "23514");
            reject(connection, sql, "DELETE FROM production_task WHERE id = '"
                    + fixture.taskId() + "'", "23514");
            connection.rollback();
        }
    }

    @Test
    void referencedHistoryIsProtectedButUnusedRecordsAndCreatedTasksCanBeDeleted() throws Exception {
        try (Connection connection = runtimeTransaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = createdTask(sql);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            reject(connection, sql, "DELETE FROM app_user WHERE id = '" + fixture.creatorId()
                    + "'", "23503");
            reject(connection, sql, "DELETE FROM file_object WHERE id = '" + fixture.fileId()
                    + "'", "23503");
            assertEquals(1, sql.executeUpdate("DELETE FROM production_task WHERE id = '"
                    + fixture.taskId() + "'"));
            try (ResultSet row = sql.executeQuery("SELECT count(*) FROM task_attachment WHERE task_id = '"
                    + fixture.taskId() + "'")) {
                assertTrue(row.next());
                assertEquals(0, row.getInt(1));
            }
            assertEquals(1, sql.executeUpdate("DELETE FROM file_object WHERE id = '"
                    + fixture.fileId() + "'"));
            assertEquals(1, sql.executeUpdate("DELETE FROM app_user WHERE id = '"
                    + fixture.creatorId() + "'"));
            assertEquals(1, sql.executeUpdate("DELETE FROM app_user WHERE id = '"
                    + fixture.technicianId() + "'"));
            connection.rollback();
        }
    }

    @Test
    void referencedCatalogAndDocumentsCannotBeHardDeletedThroughRuntimeRole() throws Exception {
        try (Connection connection = runtimeTransaction(); Statement sql = connection.createStatement()) {
            UUID creator = user(sql);
            UUID item = UUID.randomUUID();
            UUID unused = UUID.randomUUID();
            UUID order = UUID.randomUUID();
            UUID invoice = UUID.randomUUID();
            sql.executeUpdate("INSERT INTO catalog_item (id, name_ar, category_id, kind, unit, "
                    + "gross_price, active) VALUES ('" + item + "', 'صنف تاريخي', '"
                    + PRINTING_CATEGORY + "', 'PRODUCT', 'قطعة', 115.00, true)");
            sql.executeUpdate("INSERT INTO catalog_item (id, name_ar, category_id, kind, unit, "
                    + "gross_price, active) VALUES ('" + unused + "', 'صنف غير مستخدم', '"
                    + PRINTING_CATEGORY + "', 'PRODUCT', 'قطعة', 115.00, true)");
            sql.executeUpdate("INSERT INTO sales_order (id, number_value, created_by, pricing_mode, "
                    + "discount_pct, total_before_discount, discount_amount, net_amount, vat_amount, "
                    + "gross_total) VALUES ('" + order + "', nextval('order_number_seq'), '" + creator
                    + "', 'CATALOG', 0, 115.00, 0.00, 100.00, 15.00, 115.00)");
            sql.executeUpdate("INSERT INTO order_line (id, order_id, position, catalog_item_id, category_id, "
                    + "category_code_snapshot, category_name_snapshot, kind_snapshot, name_snapshot, "
                    + "unit_snapshot, catalog_price_gross_snapshot, applied_unit_price_gross, quantity, "
                    + "vat_rate_pct, gross_before_discount, discount_amount, net_amount, vat_amount, "
                    + "gross_after_discount) VALUES ('" + UUID.randomUUID() + "', '" + order + "', 1, '"
                    + item + "', '" + PRINTING_CATEGORY + "', 'PRINTING', 'الطباعة', 'PRODUCT', "
                    + "'صنف تاريخي', 'قطعة', 115.00, 115.00, 1.000, 15, 115.00, 0.00, "
                    + "100.00, 15.00, 115.00)");
            sql.executeUpdate("INSERT INTO invoice (id, order_id, number_value, issued_by, issued_at, "
                    + "snapshot_json, snapshot_html, template_version) VALUES ('" + invoice + "', '"
                    + order + "', nextval('invoice_number_seq'), '" + creator
                    + "', CURRENT_TIMESTAMP, '{}'::jsonb, '<p>فاتورة</p>', 'v1')");
            sql.executeUpdate("UPDATE sales_order SET invoice_id = '" + invoice
                    + "' WHERE id = '" + order + "'");
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            reject(connection, sql, "DELETE FROM catalog_item WHERE id = '" + item + "'", "23503");
            reject(connection, sql, "DELETE FROM catalog_category WHERE id = '"
                    + PRINTING_CATEGORY + "'", "23503");
            reject(connection, sql, "DELETE FROM app_user WHERE id = '" + creator + "'", "23503");
            reject(connection, sql, "DELETE FROM invoice WHERE id = '" + invoice + "'", "42501");
            reject(connection, sql, "DELETE FROM sales_order WHERE id = '" + order + "'", "23514");
            assertEquals(1, sql.executeUpdate("DELETE FROM catalog_item WHERE id = '" + unused + "'"));
            connection.rollback();
        }
    }

    @Test
    void runtimeCannotUseMigrationOrBrandHistoryPrivileges() throws Exception {
        try (Connection connection = runtimeTransaction(); Statement sql = connection.createStatement()) {
            try (ResultSet row = sql.executeQuery("SELECT current_user, "
                    + "pg_has_role(current_user, 'rowad_migrator', 'MEMBER'), "
                    + "has_schema_privilege(current_user, current_schema(), 'CREATE'), "
                    + "has_table_privilege(current_user, 'brand_asset', 'DELETE')")) {
                assertTrue(row.next());
                assertEquals("rowad_runtime", row.getString(1));
                assertFalse(row.getBoolean(2));
                assertFalse(row.getBoolean(3));
                assertFalse(row.getBoolean(4));
            }
            reject(connection, sql, "ALTER TABLE production_task DISABLE TRIGGER USER", "42501");
            reject(connection, sql, "SET ROLE rowad_migrator", "42501");
            UUID asset = UUID.randomUUID();
            sql.executeUpdate("INSERT INTO brand_asset (id, asset_code, asset_version, filename, "
                    + "media_type, checksum_sha256, image_data, approved_at) VALUES ('" + asset
                    + "', 'TEST_LOGO', 1, 'logo.png', 'image/png', "
                    + "encode(sha256(decode('89504e47', 'hex')), 'hex'), "
                    + "decode('89504e47', 'hex'), CURRENT_TIMESTAMP)");
            sql.executeUpdate("UPDATE company_settings SET active_logo_asset_id = '" + asset
                    + "', active_logo_version = 1 WHERE id = 1");
            reject(connection, sql, "DELETE FROM brand_asset WHERE id = '" + asset + "'", "42501");
            connection.rollback();
        }
    }
}
