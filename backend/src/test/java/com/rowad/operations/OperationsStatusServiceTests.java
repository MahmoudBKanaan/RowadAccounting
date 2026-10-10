package com.rowad.operations;

import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationsStatusServiceTests {
    private final HealthService health = mock(HealthService.class);
    private final StorageCapacityService storage = mock(StorageCapacityService.class);
    private final BackupStatusManifest backup = mock(BackupStatusManifest.class);
    private final BackupDiskStatusReader backupDisk = mock(BackupDiskStatusReader.class);
    private final BackupCommandService commands = mock(BackupCommandService.class);
    private final HostStatusReader host = mock(HostStatusReader.class);
    private final OperationalSignals signals = mock(OperationalSignals.class);
    private final CertificateStatusReader certificate = mock(CertificateStatusReader.class);
    private final OperationsStatusService service = new OperationsStatusService(health, storage,
            backup, backupDisk, commands, host, signals, certificate, mock(MaintenanceSignals.class));

    @Test void readPreservesUnavailableMeasurementsAndIndependentSignals() {
        Instant now = Instant.parse("2026-10-08T16:00:00Z");
        var observation = new ClockMonitor.Observation(now, now, "NONE", null, 0);
        when(health.summary()).thenReturn(new HealthService.OperationsSummary(now, "DOWN", "DOWN",
                "UP", "UNKNOWN", true, observation, "NOT_CONFIGURED", "NOT_TESTED"));
        when(storage.snapshot()).thenReturn(new StorageCapacityService.Snapshot(0, 0, 0, 0, 0,
                StorageCapacityService.Level.BLOCKED, "unavailable", 0, 0));
        when(storage.budget()).thenReturn(new StorageCapacityService.Budget(1, 2, 3));
        var missing = new OperationalSignals.Jobs("UNAVAILABLE", null, null, null, null,
                null, null, null, null, null, 300);
        var work = new OperationalSignals.Status("CONFIGURED", "CONFIGURED", missing, missing,
                new OperationalSignals.Logins("UNAVAILABLE", null, null, null, null, 900));
        var cert = new CertificateStatusReader.Status("STALE", "OK", now.minusSeconds(3601),
                now.plusSeconds(8640000), now.plusSeconds(34560000),
                "LOCAL_CERTIFICATE_FILES_ONLY", false, false);
        when(signals.read()).thenReturn(work);
        when(certificate.read()).thenReturn(cert);
        var result = service.read();
        assertEquals("DOWN", result.appReadiness());
        assertEquals("BLOCKED", result.disk().level());
        assertSame(work, result.work());
        assertNull(result.work().documents().failed());
        assertSame(cert, result.certificate());
        assertEquals("STALE", result.certificate().availability());
    }

    @Test void restoreCannotQueueWithoutSuccessfulBackup() {
        when(backup.read()).thenReturn(backupStatus(null));
        assertThrows(BusinessRuleException.class, service::requestRestoreVerification);
        verifyNoInteractions(commands);
    }

    @Test void restoreQueuesFiniteActionAfterSuccessfulBackup() {
        when(backup.read()).thenReturn(backupStatus(Instant.parse("2026-09-27T11:00:00Z")));
        var queued = new BackupCommandService.Status("CURRENT", "request-id",
                "RESTORE_VERIFY", "QUEUED", Instant.parse("2026-09-27T12:00:00Z"));
        when(commands.request("RESTORE_VERIFY")).thenReturn(queued);
        assertSame(queued, service.requestRestoreVerification());
        verify(commands).request("RESTORE_VERIFY");
    }

    @Test void backupQueuesFiniteAction() {
        service.requestBackup();
        verify(commands).request("BACKUP");
    }

    private static BackupStatusManifest.Status backupStatus(Instant lastSuccess) {
        return new BackupStatusManifest.Status(lastSuccess == null ? "NEVER" : "SUCCEEDED",
                lastSuccess, lastSuccess, null, false, "NOT_PERFORMED", null, null, null,
                null, null, null, lastSuccess, lastSuccess == null ? null : "a".repeat(64),
                null, 86400, false, false, null, null, false);
    }
}
