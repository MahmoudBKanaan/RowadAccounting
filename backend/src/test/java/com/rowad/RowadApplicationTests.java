package com.rowad;

import com.rowad.operations.MigrationHealthIndicator;
import com.rowad.testing.DisposableDatabaseGuard;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class RowadApplicationTests {
    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired
    private Flyway flyway;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MigrationHealthIndicator migrationHealth;

    @Test
    void databaseMigrationAndLimitedRuntimeRoleAreReady() {
        assertNotNull(flyway.info().current());
        assertEquals("48", flyway.info().current().getVersion().getVersion());
        assertTrue(flyway.validateWithResult().validationSuccessful);
        assertEquals(Status.UP, migrationHealth.health().getStatus());
        assertEquals("rowad_runtime", jdbc.queryForObject("SELECT current_user", String.class));
        assertEquals("UTC", jdbc.queryForObject("SELECT current_setting('TimeZone')", String.class));
        assertTrue(Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT has_table_privilege(current_user, 'spring_session', 'INSERT')",
                Boolean.class)));
        assertFalse(Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT has_table_privilege(current_user, 'spring_session', 'TRUNCATE')",
                Boolean.class)));
    }
}
