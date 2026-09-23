package com.rowad;

import com.rowad.testing.DisposableDatabaseGuard;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import javax.sql.DataSource;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class IdentityMigrationTests {
    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private JdbcTemplate runtime;
    @Autowired private DataSource runtimeDataSource;

    private Connection migratorTransaction() throws SQLException {
        Connection connection = DriverManager.getConnection(
                System.getenv("ROWAD_DB_URL"), System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
        connection.setAutoCommit(false);
        return connection;
    }

    @Test
    void companyStartsWithOnlyKbApprovedIdentity() {
        assertEquals("شركة رواد التقدم للدعاية و الإعلان", runtime.queryForObject(
                "SELECT legal_name FROM company_settings WHERE id = 1", String.class));
        assertEquals("1009047542", runtime.queryForObject(
                "SELECT commercial_registration FROM company_settings WHERE id = 1", String.class));
        assertEquals("312329387200003", runtime.queryForObject(
                "SELECT vat_registration FROM company_settings WHERE id = 1", String.class));
        assertEquals("الرياض, صاحية اللبن, شارع حائل, ١٣٧٦٢", runtime.queryForObject(
                "SELECT address FROM company_settings WHERE id = 1", String.class));
        assertNull(runtime.queryForObject("SELECT phone FROM company_settings WHERE id = 1", String.class));
        assertNull(runtime.queryForObject("SELECT email FROM company_settings WHERE id = 1", String.class));
        assertNull(runtime.queryForObject("SELECT website FROM company_settings WHERE id = 1", String.class));
        assertNull(runtime.queryForObject("SELECT active_logo_asset_id FROM company_settings WHERE id = 1", UUID.class));
        assertEquals(1, runtime.queryForObject("SELECT count(*) FROM company_settings", Integer.class));
    }

    @Test
    void duplicateNormalizedUsernameIsRejected() throws Exception {
        String normalized = "test" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            sql.executeUpdate("INSERT INTO app_user (id, username, normalized_username, display_name, password_hash) "
                    + "VALUES ('" + UUID.randomUUID() + "', 'TestUser', '" + normalized
                    + "', 'مستخدم تجريبي', 'test-hash')");
            assertThrows(SQLException.class, () -> sql.executeUpdate(
                    "INSERT INTO app_user (id, username, normalized_username, display_name, password_hash) "
                            + "VALUES ('" + UUID.randomUUID() + "', 'TESTUSER', '" + normalized
                            + "', 'مستخدم آخر', 'test-hash')"));
            connection.rollback();
        }
    }

    @Test
    void duplicateRoleAndPermissionAssignmentsAreRejected() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        String permissionKey = "test.identity";
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            sql.executeUpdate("INSERT INTO app_user (id, username, normalized_username, display_name, password_hash) "
                    + "VALUES ('" + userId + "', 'fixture', 'fixture" + userId.toString().replace("-", "")
                    + "', 'مستخدم تجريبي', 'test-hash')");
            sql.executeUpdate("INSERT INTO app_role (id, code, name_ar) VALUES ('" + roleId
                    + "', 'TEST_ROLE', 'دور تجريبي')");
            sql.executeUpdate("INSERT INTO permission (id, permission_key, name_ar) VALUES ('"
                    + UUID.randomUUID() + "', '" + permissionKey + "', 'صلاحية تجريبية')");
            sql.executeUpdate("INSERT INTO user_role (id, user_id, role_id) VALUES ('"
                    + UUID.randomUUID() + "', '" + userId + "', '" + roleId + "')");
            assertThrows(SQLException.class, () -> sql.executeUpdate(
                    "INSERT INTO user_role (id, user_id, role_id) VALUES ('"
                            + UUID.randomUUID() + "', '" + userId + "', '" + roleId + "')"));
            connection.rollback();
        }
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            sql.executeUpdate("INSERT INTO app_role (id, code, name_ar) VALUES ('" + roleId
                    + "', 'TEST_ROLE', 'دور تجريبي')");
            sql.executeUpdate("INSERT INTO permission (id, permission_key, name_ar) VALUES ('"
                    + UUID.randomUUID() + "', '" + permissionKey + "', 'صلاحية تجريبية')");
            sql.executeUpdate("INSERT INTO role_permission (id, role_id, permission_key) VALUES ('"
                    + UUID.randomUUID() + "', '" + roleId + "', '" + permissionKey + "')");
            assertThrows(SQLException.class, () -> sql.executeUpdate(
                    "INSERT INTO role_permission (id, role_id, permission_key) VALUES ('"
                            + UUID.randomUUID() + "', '" + roleId + "', '" + permissionKey + "')"));
            connection.rollback();
        }
    }

    @Test
    void approvedBrandBytesAndIdentityCannotBeReplaced() throws Exception {
        UUID assetId = UUID.randomUUID();
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            sql.executeUpdate("INSERT INTO brand_asset (id, asset_code, asset_version, filename, media_type, "
                    + "checksum_sha256, image_data, approved_at) VALUES ('" + assetId
                    + "', 'TEST_LOGO', 1, 'logo.png', 'image/png', "
                    + "'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad', "
                    + "decode('616263', 'hex'), CURRENT_TIMESTAMP)");
            assertThrows(SQLException.class, () -> sql.executeUpdate(
                    "UPDATE brand_asset SET filename = 'changed.png' WHERE id = '" + assetId + "'"));
            connection.rollback();
        }
    }

    @Test
    void approvedBrandChecksumAndDeletionAreProtected() throws Exception {
        UUID assetId = UUID.randomUUID();
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            assertThrows(SQLException.class, () -> sql.executeUpdate(
                    "INSERT INTO brand_asset (id, asset_code, asset_version, filename, media_type, "
                            + "checksum_sha256, image_data, approved_at) VALUES ('" + assetId
                            + "', 'TEST_LOGO', 1, 'logo.png', 'image/png', '" + "0".repeat(64)
                            + "', decode('616263', 'hex'), CURRENT_TIMESTAMP)"));
            connection.rollback();
        }
        try (Connection connection = migratorTransaction(); Statement sql = connection.createStatement()) {
            sql.executeUpdate("INSERT INTO brand_asset (id, asset_code, asset_version, filename, media_type, "
                    + "checksum_sha256, image_data, approved_at) VALUES ('" + assetId
                    + "', 'TEST_LOGO', 1, 'logo.png', 'image/png', "
                    + "'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad', "
                    + "decode('616263', 'hex'), CURRENT_TIMESTAMP)");
            assertThrows(SQLException.class, () -> sql.executeUpdate(
                    "DELETE FROM brand_asset WHERE id = '" + assetId + "'"));
            connection.rollback();
        }
    }

    @Test
    void runtimeCanUseBusinessTablesButCannotAdministerSchema() throws Exception {
        assertEquals("rowad_runtime", runtime.queryForObject("SELECT current_user", String.class));
        assertTrue(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_table_privilege(current_user, 'app_user', 'INSERT')", Boolean.class)));
        assertFalse(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_table_privilege(current_user, 'permission', 'INSERT')", Boolean.class)));
        assertFalse(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_table_privilege(current_user, 'brand_asset', 'UPDATE')", Boolean.class)));
        assertFalse(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_schema_privilege(current_user, 'public', 'CREATE')", Boolean.class)));
        assertFalse(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_table_privilege(current_user, 'flyway_schema_history', 'UPDATE')", Boolean.class)));
        try (Connection connection = runtimeDataSource.getConnection(); Statement sql = connection.createStatement()) {
            connection.setAutoCommit(false);
            assertThrows(SQLException.class, () -> sql.execute("CREATE TABLE rowad_runtime_forbidden_ddl (id integer)"));
            connection.rollback();
        }
    }
}
