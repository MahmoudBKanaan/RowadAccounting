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
    private final OperationsStatusService service = new OperationsStatusService(health, storage,
            backup, backupDisk, commands, host, "dev");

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

    @Test void liveRestoreRequiresExactCurrentBackupAndDevelopmentDeployment() {
        Instant latest = Instant.parse("2026-09-27T11:00:00Z");
        when(backup.read()).thenReturn(backupStatus(latest));
        assertThrows(BusinessRuleException.class,
                () -> service.requestLiveRestore("2026-09-26T11:00:00Z"));
        verifyNoInteractions(commands);
        service.requestLiveRestore(latest.toString());
        verify(commands).request("RESTORE_LIVE");
        var production = new OperationsStatusService(health, storage, backup, backupDisk,
                commands, host, "prod");
        assertThrows(BusinessRuleException.class,
                () -> production.requestLiveRestore(latest.toString()));
        verify(commands, times(1)).request("RESTORE_LIVE");
    }

    private static BackupStatusManifest.Status backupStatus(Instant lastSuccess) {
        return new BackupStatusManifest.Status(lastSuccess == null ? "NEVER" : "SUCCEEDED",
                lastSuccess, lastSuccess, null, false, "NOT_PERFORMED", null, null, null,
                null, null, null);
    }
}
