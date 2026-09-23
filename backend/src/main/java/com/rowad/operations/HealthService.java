package com.rowad.operations;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Internal readiness and a sanitized local-operator summary. */
@Component("businessReadinessHealthIndicator")
public class HealthService implements HealthIndicator {
    private static final Logger LOG = LoggerFactory.getLogger(HealthService.class);
    private final JdbcTemplate jdbc;
    private final MigrationHealthIndicator migrations;
    private final MaintenanceService maintenance;
    private final ClockMonitor clock;
    private final AtomicReference<String> lastReadiness = new AtomicReference<>();

    public HealthService(JdbcTemplate jdbc, MigrationHealthIndicator migrations,
            MaintenanceService maintenance, ClockMonitor clock) {
        this.jdbc = jdbc;
        this.migrations = migrations;
        this.maintenance = maintenance;
        this.clock = clock;
    }

    public record OperationsSummary(Instant observedAtUtc, String businessReadiness,
            String database, String migrations, String maintenancePhase,
            boolean maintenanceBlocked, ClockMonitor.Observation clock,
            String backupStatus, String restoreTestStatus) {}

    public OperationsSummary summary() {
        ClockMonitor.Observation observation = clock.observe();
        Instant observedAt = observation.observedAtUtc();
        String database = "DOWN";
        try {
            Timestamp value = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class);
            if (value != null) {
                database = "UP";
                observation = clock.observeDatabaseClock(value.toInstant());
            }
        } catch (RuntimeException unavailable) {
            // Do not disclose JDBC URLs, credentials or SQL diagnostics.
        }
        String migration = migrations.health().getStatus().equals(Status.UP) ? "UP" : "DOWN";
        String phase = "UNKNOWN";
        boolean blocked = true;
        if ("UP".equals(database)) {
            try {
                MaintenanceService.Status state = maintenance.status();
                phase = state.phase().name();
                blocked = state.blocked();
            } catch (RuntimeException unavailable) {
                // Inability to inspect the durable barrier fails readiness.
            }
        }
        String readiness = "UP".equals(database) && "UP".equals(migration) && !blocked
                ? "UP" : "DOWN";
        String stateKey = readiness + "/" + database + "/" + migration + "/" + phase;
        String prior = lastReadiness.getAndSet(stateKey);
        if (!stateKey.equals(prior)) {
            if ("UP".equals(readiness)) {
                LOG.info("event=readiness_change readiness={} database={} migration={} "
                        + "maintenancePhase={}", readiness, database, migration, phase);
            } else {
                LOG.warn("event=readiness_change readiness={} database={} migration={} "
                        + "maintenancePhase={}", readiness, database, migration, phase);
            }
        }
        // Readiness never infers backup success; the protected operations view
        // reads the host status manifest separately.
        return new OperationsSummary(observedAt, readiness, database, migration,
                phase, blocked, observation, "NOT_CONFIGURED", "NOT_TESTED");
    }

    @Override
    public Health health() {
        OperationsSummary state = summary();
        return "UP".equals(state.businessReadiness())
                ? Health.up().build()
                : Health.down().build();
    }
}
