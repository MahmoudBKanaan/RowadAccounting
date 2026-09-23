package com.rowad.operations;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MigrationHealthIndicatorTests {
    @Test
    void noResolvedMigrationsFailsStartupAndReadiness() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService info = mock(MigrationInfoService.class);
        when(flyway.info()).thenReturn(info);
        when(info.all()).thenReturn(new MigrationInfo[0]);

        MigrationHealthIndicator indicator = new MigrationHealthIndicator(flyway);
        assertThrows(IllegalStateException.class, () -> indicator.run(null));
        assertEquals(Status.DOWN, indicator.health().getStatus());
    }

    @Test
    void appliedButUnresolvedMigrationFailsStartupAndReadiness() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService info = mock(MigrationInfoService.class);
        MigrationInfo migration = mock(MigrationInfo.class);
        when(flyway.info()).thenReturn(info);
        when(info.all()).thenReturn(new MigrationInfo[] {migration});
        when(migration.getState()).thenReturn(MigrationState.MISSING_SUCCESS);

        MigrationHealthIndicator indicator = new MigrationHealthIndicator(flyway);
        assertThrows(IllegalStateException.class, () -> indicator.run(null));
        assertEquals(Status.DOWN, indicator.health().getStatus());
    }
}
