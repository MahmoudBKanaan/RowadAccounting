package com.rowad.operations;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.output.ValidateResult;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/** Readiness is down when the installed schema is absent or no longer validates. */
@Component("migrationHealthIndicator")
public class MigrationHealthIndicator implements HealthIndicator, ApplicationRunner {
    private final Flyway flyway;

    public MigrationHealthIndicator(Flyway flyway) {
        this.flyway = flyway;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        verifyMigrations();
    }

    @Override
    public Health health() {
        try {
            MigrationInfo current = verifyMigrations();
            return Health.up().withDetail("schemaVersion", current.getVersion().toString()).build();
        } catch (Exception ex) {
            return Health.down().build();
        }
    }

    private MigrationInfo verifyMigrations() {
        MigrationInfo[] migrations = flyway.info().all();
        if (migrations.length == 0) {
            throw new IllegalStateException("No schema migrations were resolved");
        }
        for (MigrationInfo migration : migrations) {
            MigrationState state = migration.getState();
            if (state != MigrationState.SUCCESS && state != MigrationState.OUT_OF_ORDER) {
                throw new IllegalStateException("Schema migration is not resolved and applied: "
                        + migration.getVersion() + " (" + state + ")");
            }
        }
        ValidateResult validation = flyway.validateWithResult();
        if (!validation.validationSuccessful) {
            throw new IllegalStateException("Schema migration validation failed");
        }
        MigrationInfo current = flyway.info().current();
        if (current == null || !current.getState().isResolved()) {
            throw new IllegalStateException("Current schema migration is unavailable");
        }
        return current;
    }
}
