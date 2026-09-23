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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class TaskAttachmentMigrationTests {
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

    private record Fixture(UUID taskId, UUID creatorId, UUID technicianId, UUID fileId) {}

    private void insertUser(Statement sql, UUID userId) throws SQLException {
        String username = "test" + userId.toString().replace("-", "");
        sql.executeUpdate("INSERT INTO app_user (id, username, normalized_username, display_name, "
                + "password_hash) VALUES ('" + userId + "', '" + username + "', '" + username
                + "', 'مستخدم تجريبي', 'test-only-hash')");
    }

    private UUID insertFile(Statement sql, UUID uploaderId, String name) throws SQLException {
        UUID fileId = UUID.randomUUID();
        sql.executeUpdate("INSERT INTO file_object (id, storage_key, original_name, byte_size, "
                + "mime_classification, sha256, uploader_id, verified_at) VALUES ('" + fileId + "', '"
                + UUID.randomUUID() + "', '" + name + "', 12345, 'application/pdf', '"
                + "a".repeat(64) + "', '" + uploaderId + "', CURRENT_TIMESTAMP)");
        return fileId;
    }

    private Fixture insertTaskWithDesign(Statement sql) throws SQLException {
        UUID creatorId = UUID.randomUUID();
        UUID technicianId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        insertUser(sql, creatorId);
        insertUser(sql, technicianId);
        sql.executeUpdate("INSERT INTO production_task (id, number_value, created_by, title, "
                + "description, conditions) VALUES ('" + taskId + "', nextval('task_number_seq'), '"
                + creatorId + "', 'لوحة تجريبية', 'وصف تجريبي', 'شروط الإنتاج')");
        UUID fileId = insertFile(sql, creatorId, "design.pdf");
        sql.executeUpdate("INSERT INTO task_attachment (task_id, file_id, attached_by, kind, position) "
                + "VALUES ('" + taskId + "', '" + fileId + "', '" + creatorId + "', 'DESIGN', 1)");
        return new Fixture(taskId, creatorId, technicianId, fileId);
    }

    private void expectSqlState(Connection connection, Statement sql, String command, String expected)
            throws SQLException {
        Savepoint savepoint = connection.setSavepoint();
        SQLException failure = assertThrows(SQLException.class, () -> sql.executeUpdate(command));
        assertEquals(expected, failure.getSQLState());
        connection.rollback(savepoint);
    }

    @Test
    void taskHasOwnNumberAndNoOrderLink() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertTaskWithDesign(sql);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            try (ResultSet row = sql.executeQuery("SELECT display_number, title, status, created_by "
                    + "FROM production_task WHERE id = '" + fixture.taskId() + "'")) {
                assertTrue(row.next());
                assertTrue(row.getString(1).matches("T-[0-9]{8}"));
                assertEquals("لوحة تجريبية", row.getString(2));
                assertEquals("CREATED", row.getString(3));
                assertEquals(fixture.creatorId(), row.getObject(4, UUID.class));
                assertFalse(row.next());
            }
            connection.rollback();
        }
        assertEquals(0, runtime.queryForObject(
                "SELECT count(*) FROM information_schema.columns WHERE table_name = 'production_task' "
                        + "AND column_name IN ('order_id', 'sales_order_id')", Integer.class));
        assertEquals(0, runtime.queryForObject(
                "SELECT count(*) FROM pg_constraint c JOIN pg_class child ON child.oid = c.conrelid "
                        + "JOIN pg_class parent ON parent.oid = c.confrelid "
                        + "WHERE c.contype = 'f' AND child.relname = 'production_task' "
                        + "AND parent.relname = 'sales_order'", Integer.class));
        assertTrue(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_sequence_privilege(current_user, 'task_number_seq', 'USAGE')", Boolean.class)));
    }

    @Test
    void allSevenOptionSnapshotsSurviveLiveDefinitionEdits() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertTaskWithDesign(sql);
            assertEquals(7, runtime.queryForObject("SELECT count(*) FROM application_option", Integer.class));
            expectSqlState(connection, sql,
                    "INSERT INTO task_application_option (task_id, option_code, label_snapshot) VALUES ('"
                            + fixture.taskId() + "', 'FOREX', 'تسمية مزورة')", "23514");
            sql.executeUpdate("INSERT INTO task_application_option (task_id, option_code, label_snapshot) "
                    + "SELECT '" + fixture.taskId() + "', code, name_ar FROM application_option");
            sql.executeUpdate("UPDATE application_option SET name_ar = 'تسمية جديدة' "
                    + "WHERE code = 'VINYL_BOARD'");
            expectSqlState(connection, sql,
                    "UPDATE application_option SET code = 'CHANGED' WHERE code = 'FOREX'", "23514");
            try (ResultSet row = sql.executeQuery("SELECT label_snapshot FROM task_application_option "
                    + "WHERE task_id = '" + fixture.taskId() + "' AND option_code = 'VINYL_BOARD'")) {
                assertTrue(row.next());
                assertEquals("تطبيق على لوح فينيل", row.getString(1));
            }
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            connection.rollback();
        }
    }

    @Test
    void attachmentsRequireVerifiedOwnFilesAndRespectPositions() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertTaskWithDesign(sql);
            expectSqlState(connection, sql, "INSERT INTO file_object (id, storage_key, original_name, "
                    + "byte_size, mime_classification, sha256, uploader_id) VALUES ('" + UUID.randomUUID()
                    + "', '" + UUID.randomUUID() + "', 'partial.pdf', 20, 'application/pdf', '"
                    + "a".repeat(64) + "', '" + fixture.creatorId() + "')", "23502");
            UUID otherFile = insertFile(sql, fixture.technicianId(), "other.pdf");
            expectSqlState(connection, sql, "INSERT INTO task_attachment (task_id, file_id, "
                    + "attached_by, kind, position) VALUES ('" + fixture.taskId() + "', '" + otherFile
                    + "', '" + fixture.creatorId() + "', 'MOCKUP', 2)", "23503");
            UUID ownMockup = insertFile(sql, fixture.creatorId(), "mockup.png");
            sql.executeUpdate("INSERT INTO task_attachment (task_id, file_id, attached_by, kind, position) "
                    + "VALUES ('" + fixture.taskId() + "', '" + ownMockup + "', '"
                    + fixture.creatorId() + "', 'MOCKUP', 2)");
            try (ResultSet file = sql.executeQuery("SELECT original_name, byte_size, "
                    + "mime_classification, sha256, uploader_id, verified_at IS NOT NULL "
                    + "FROM file_object WHERE id = '" + fixture.fileId() + "'")) {
                assertTrue(file.next());
                assertEquals("design.pdf", file.getString(1));
                assertEquals(12345L, file.getLong(2));
                assertEquals("application/pdf", file.getString(3));
                assertEquals("a".repeat(64), file.getString(4));
                assertEquals(fixture.creatorId(), file.getObject(5, UUID.class));
                assertTrue(file.getBoolean(6));
            }
            expectSqlState(connection, sql, "INSERT INTO task_attachment (task_id, file_id, "
                    + "attached_by, kind, position) VALUES ('" + fixture.taskId() + "', '" + otherFile
                    + "', '" + fixture.technicianId() + "', 'MOCKUP', 3)", "23503");
            expectSqlState(connection, sql, "INSERT INTO task_attachment (task_id, file_id, "
                    + "attached_by, kind, position) VALUES ('" + fixture.taskId() + "', '" + ownMockup
                    + "', '" + fixture.creatorId() + "', 'MOCKUP', 11)", "23514");
            expectSqlState(connection, sql, "UPDATE file_object SET sha256 = '" + "b".repeat(64)
                    + "' WHERE id = '" + fixture.fileId() + "'", "23514");
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            connection.rollback();
        }
    }

    @Test
    void taskCannotExistWithoutDesign() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            UUID creatorId = UUID.randomUUID();
            insertUser(sql, creatorId);
            sql.executeUpdate("INSERT INTO production_task (id, number_value, created_by, title) "
                    + "VALUES ('" + UUID.randomUUID() + "', nextval('task_number_seq'), '"
                    + creatorId + "', 'مهمة بلا تصميم')");
            SQLException failure = assertThrows(SQLException.class,
                    () -> sql.execute("SET CONSTRAINTS ALL IMMEDIATE"));
            assertEquals("23514", failure.getSQLState());
            connection.rollback();
        }
    }

    @Test
    void startedTaskLocksContentOptionsAndAttachments() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertTaskWithDesign(sql);
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            expectSqlState(connection, sql, "UPDATE production_task SET status = 'COMPLETED', "
                    + "assigned_technician_id = '" + fixture.technicianId() + "', started_at = "
                    + "CURRENT_TIMESTAMP, ended_at = CURRENT_TIMESTAMP WHERE id = '" + fixture.taskId()
                    + "'", "23514");
            expectSqlState(connection, sql, "UPDATE production_task SET status = 'IN_PROGRESS', "
                    + "assigned_technician_id = '" + fixture.technicianId()
                    + "', started_at = CURRENT_TIMESTAMP, title = 'تعديل أثناء البدء' WHERE id = '"
                    + fixture.taskId() + "'", "23514");
            sql.executeUpdate("UPDATE production_task SET status = 'IN_PROGRESS', "
                    + "assigned_technician_id = '" + fixture.technicianId()
                    + "', started_at = CURRENT_TIMESTAMP, version = version + 1 WHERE id = '"
                    + fixture.taskId() + "'");
            expectSqlState(connection, sql, "UPDATE production_task SET title = 'تعديل ممنوع' WHERE id = '"
                    + fixture.taskId() + "'", "23514");
            expectSqlState(connection, sql, "DELETE FROM task_attachment WHERE task_id = '"
                    + fixture.taskId() + "'", "23514");
            expectSqlState(connection, sql, "INSERT INTO task_application_option "
                    + "(task_id, option_code, label_snapshot) VALUES ('" + fixture.taskId()
                    + "', 'FOREX', 'تطبيق على فوركس')", "23514");
            expectSqlState(connection, sql, "DELETE FROM production_task WHERE id = '"
                    + fixture.taskId() + "'", "23514");
            expectSqlState(connection, sql, "UPDATE production_task SET status = 'FAILED', "
                    + "ended_at = CURRENT_TIMESTAMP, failure_reason = '  ' WHERE id = '"
                    + fixture.taskId() + "'", "23514");
            sql.executeUpdate("UPDATE production_task SET status = 'FAILED', ended_at = CURRENT_TIMESTAMP, "
                    + "failure_reason = 'تعذر التنفيذ', version = version + 1 WHERE id = '"
                    + fixture.taskId() + "'");
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            connection.rollback();
        }
    }

    @Test
    void temporaryUploadTracksOwnerVerifiedFileAndExpiry() throws Exception {
        try (Connection connection = transaction(); Statement sql = connection.createStatement()) {
            Fixture fixture = insertTaskWithDesign(sql);
            UUID tempId = UUID.randomUUID();
            UUID token = UUID.randomUUID();
            sql.executeUpdate("INSERT INTO temporary_upload (id, token, uploader_id, storage_key) "
                    + "VALUES ('" + tempId + "', '" + token + "', '" + fixture.creatorId()
                    + "', '" + UUID.randomUUID() + "')");
            try (ResultSet row = sql.executeQuery("SELECT state, byte_size, file_id, "
                    + "expires_at > created_at, token, uploader_id "
                    + "FROM temporary_upload WHERE id = '" + tempId + "'")) {
                assertTrue(row.next());
                assertEquals("STAGING", row.getString(1));
                assertEquals(null, row.getObject(2));
                assertEquals(null, row.getObject(3));
                assertTrue(row.getBoolean(4));
                assertEquals(token, row.getObject(5, UUID.class));
                assertEquals(fixture.creatorId(), row.getObject(6, UUID.class));
            }
            UUID wrongFile = insertFile(sql, fixture.technicianId(), "wrong.pdf");
            expectSqlState(connection, sql, "UPDATE temporary_upload SET state = 'VERIFIED', "
                    + "byte_size = 12345, file_id = '" + wrongFile + "' WHERE id = '" + tempId + "'", "23503");
            sql.executeUpdate("UPDATE temporary_upload SET state = 'VERIFIED', byte_size = 12345, "
                    + "file_id = '" + fixture.fileId() + "' WHERE id = '" + tempId + "'");
            sql.executeUpdate("UPDATE temporary_upload SET state = 'CONSUMED' WHERE id = '" + tempId + "'");
            sql.execute("SET CONSTRAINTS ALL IMMEDIATE");
            connection.rollback();
        }
    }

    @Test
    void runtimeRoleCannotRewriteVerifiedFileMetadata() {
        assertFalse(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_column_privilege(current_user, 'file_object', 'sha256', 'UPDATE')",
                Boolean.class)));
        assertTrue(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_table_privilege(current_user, 'task_attachment', 'INSERT')",
                Boolean.class)));
        assertEquals("uuid", runtime.queryForObject(
                "SELECT atttypid::regtype::text FROM pg_attribute "
                        + "WHERE attrelid = 'file_object'::regclass AND attname = 'storage_key'",
                String.class));
    }
}
