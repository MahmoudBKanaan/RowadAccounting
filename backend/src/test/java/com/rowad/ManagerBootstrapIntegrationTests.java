package com.rowad;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.BootstrapManagerInitializer;
import com.rowad.identity.InitialCredentialService;
import com.rowad.identity.PasswordService;
import com.rowad.identity.SessionActor;
import com.rowad.testing.DisposableDatabaseGuard;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class ManagerBootstrapIntegrationTests {
    @DynamicPropertySource
    static void requireDisposableDatabase(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private PasswordService passwords;

    @Test
    void committedBootstrapSurvivesReconnectionAndCannotRunTwice() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        String schema = "rowad_bootstrap_fixture_" + UUID.randomUUID().toString().replace("-", "");
        String baseUrl = System.getenv("ROWAD_DB_URL");
        String migrator = System.getenv("ROWAD_DB_MIGRATION_USER");
        String migratorPassword = System.getenv("ROWAD_DB_MIGRATION_PASSWORD");
        try (Connection admin = DriverManager.getConnection(baseUrl, migrator, migratorPassword);
             Statement sql = admin.createStatement()) {
            sql.execute("CREATE SCHEMA " + schema);
            try {
                sql.execute("GRANT USAGE ON SCHEMA " + schema + " TO rowad_runtime");
                Flyway.configure().dataSource(baseUrl, migrator, migratorPassword)
                        .schemas(schema).defaultSchema(schema)
                        .locations("classpath:db/migration").load().migrate();
                String url = baseUrl + "?currentSchema=" + schema;
                var source = new DriverManagerDataSource(url,
                        System.getenv("ROWAD_DB_RUNTIME_USER"),
                        System.getenv("ROWAD_DB_RUNTIME_PASSWORD"));
                var jdbc = new JdbcTemplate(source);
                var transactions = new DataSourceTransactionManager(source);
                var initializer = new BootstrapManagerInitializer(jdbc, transactions, passwords);
                UUID manager = initializer.bootstrap("  مدير١  ", "مدير الاختبار",
                        "Temporary-Manager-2026!".toCharArray());
                assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM app_user", Integer.class));
                assertEquals(manager, jdbc.queryForObject("SELECT manager_user_id FROM manager_bootstrap",
                        UUID.class));
                assertTrue(Boolean.TRUE.equals(jdbc.queryForObject(
                        "SELECT must_change_password FROM app_user WHERE id=?", Boolean.class, manager)));
                assertTrue(Boolean.TRUE.equals(jdbc.queryForObject(
                        "SELECT temporary_credential_expires_at > clock_timestamp() "
                        + "FROM app_user WHERE id=?", Boolean.class, manager)));
                String hash = jdbc.queryForObject("SELECT password_hash FROM app_user WHERE id=?",
                        String.class, manager);
                assertTrue(passwords.matches("Temporary-Manager-2026!".toCharArray(), hash));
                assertThrows(AccessDeniedException.class, () -> {
                    SecurityContextHolder.getContext().setAuthentication(
                            UsernamePasswordAuthenticationToken.authenticated(
                                    new SessionActor(manager, 0), null, List.of()));
                    new AuthorizationPolicy(jdbc).currentActor();
                });
                SecurityContextHolder.clearContext();

                // A new service/connection represents restart; the consumed DB row persists.
                var reconnected = new DriverManagerDataSource(url,
                        System.getenv("ROWAD_DB_RUNTIME_USER"),
                        System.getenv("ROWAD_DB_RUNTIME_PASSWORD"));
                var afterRestart = new BootstrapManagerInitializer(new JdbcTemplate(reconnected),
                        new DataSourceTransactionManager(reconnected), passwords);
                assertThrows(IllegalStateException.class, () -> afterRestart.bootstrap(
                        "another", "مدير آخر", "Another-Manager-2026!".toCharArray()));
                assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM app_user", Integer.class));

                var change = new InitialCredentialService(jdbc, transactions, passwords,
                        new com.rowad.identity.SessionRevocationService(jdbc),
                        new com.rowad.operations.BusinessMutationInterceptor(jdbc));
                assertThrows(IllegalArgumentException.class, () -> change.changeInitialCredential(
                        manager, "Wrong-Manager-2026!".toCharArray(),
                        "Replacement-Manager-2026!".toCharArray()));
                jdbc.update("UPDATE app_user SET temporary_credential_expires_at = "
                        + "clock_timestamp() - INTERVAL '1 second' WHERE id=?", manager);
                assertThrows(IllegalArgumentException.class, () -> change.changeInitialCredential(
                        manager, "Temporary-Manager-2026!".toCharArray(),
                        "Replacement-Manager-2026!".toCharArray()));
                jdbc.update("UPDATE app_user SET temporary_credential_expires_at = "
                        + "clock_timestamp() + INTERVAL '1 hour' WHERE id=?", manager);
                change.changeInitialCredential(manager, "Temporary-Manager-2026!".toCharArray(),
                        "Replacement-Manager-2026!".toCharArray());
                assertFalse(Boolean.TRUE.equals(jdbc.queryForObject(
                        "SELECT must_change_password FROM app_user WHERE id=?", Boolean.class, manager)));
                assertNull(jdbc.queryForObject("SELECT temporary_credential_expires_at "
                        + "FROM app_user WHERE id=?", Object.class, manager));
                assertEquals(1L, jdbc.queryForObject("SELECT auth_version FROM app_user WHERE id=?",
                        Long.class, manager));
                assertTrue(passwords.matches("Replacement-Manager-2026!".toCharArray(),
                        jdbc.queryForObject("SELECT password_hash FROM app_user WHERE id=?",
                                String.class, manager)));
                assertThrows(IllegalArgumentException.class, () -> change.changeInitialCredential(
                        manager, "Temporary-Manager-2026!".toCharArray(),
                        "Another-Manager-2026!".toCharArray()));
            } finally {
                SecurityContextHolder.clearContext();
                if (!schema.matches("rowad_bootstrap_fixture_[0-9a-f]{32}")) {
                    throw new IllegalStateException("Unsafe fixture schema");
                }
                sql.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }
}
