package com.rowad.operations;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HealthServiceTests {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final MigrationHealthIndicator migration = mock(MigrationHealthIndicator.class);
    private final MaintenanceService maintenance = mock(MaintenanceService.class);
    private final ClockMonitor clock = new ClockMonitor(
            Clock.fixed(Instant.parse("2026-09-22T02:00:00Z"), java.time.ZoneOffset.UTC), () -> 1L);

    @Test
    void disconnectedDatabaseNeverReportsBusinessReady() {
        when(jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class))
                .thenThrow(new DataAccessResourceFailureException("password=do-not-log"));
        when(migration.health()).thenReturn(Health.up().build());
        HealthService service = new HealthService(jdbc, migration, maintenance, clock);
        assertEquals("DOWN", service.summary().businessReadiness());
        assertEquals("DOWN", service.summary().database());
        assertEquals("NOT_CONFIGURED", service.summary().backupStatus());
        assertEquals(Status.DOWN, service.health().getStatus());
    }

    @Test
    void migrationOrMaintenanceFailurePreventsBusinessReady() {
        when(jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class))
                .thenReturn(Timestamp.from(Instant.parse("2026-09-22T02:00:00Z")));
        when(migration.health()).thenReturn(Health.down().build());
        when(jdbc.queryForObject(HealthService.RUNTIME_PROBE, Integer.class)).thenReturn(0);
        when(maintenance.status()).thenReturn(new MaintenanceService.Status(
                MaintenancePhase.QUIESCED, true, "operator", null, null, 0));
        HealthService service = new HealthService(jdbc, migration, maintenance, clock);
        assertEquals("DOWN", service.summary().businessReadiness());
        assertEquals("QUIESCED", service.summary().maintenancePhase());
        assertEquals(Status.DOWN, service.health().getStatus());
    }

    @Test
    void damagedRuntimeSchemaFailsReadinessAndRecoversAfterRepair() {
        when(jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class))
                .thenReturn(Timestamp.from(Instant.parse("2026-09-22T02:00:00Z")));
        when(migration.health()).thenReturn(Health.up().build());
        when(maintenance.status()).thenReturn(new MaintenanceService.Status(
                MaintenancePhase.IDLE, false, null, null, null, 0));
        when(jdbc.queryForObject(HealthService.RUNTIME_PROBE, Integer.class))
                .thenThrow(new DataAccessResourceFailureException("private database diagnostic"))
                .thenReturn(0);
        HealthService service = new HealthService(jdbc, migration, maintenance, clock);
        assertEquals("DOWN", service.summary().businessReadiness());
        assertEquals(Status.UP, service.health().getStatus());
    }
}
