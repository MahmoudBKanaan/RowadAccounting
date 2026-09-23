package com.rowad.operations;

import java.time.Instant;
import org.springframework.stereotype.Service;

/** Sanitized read model assembled only from bounded application and host-status probes. */
@Service
public final class OperationsStatusService {
    private final HealthService health;
    private final StorageCapacityService storage;
    private final BackupStatusManifest backup;
    private final HostStatusReader host;

    public OperationsStatusService(HealthService health, StorageCapacityService storage,
            BackupStatusManifest backup, HostStatusReader host) {
        this.health = health;
        this.storage = storage;
        this.backup = backup;
        this.host = host;
    }

    public record Disk(long totalBytes, long usableBytes, long stagedBytes,
            long finalizedBytes, long databaseBytes, long hostReserveBytes,
            long backupForecastBytes, long databaseBudgetBytes, String level,
            String warningAr, long uploadTotalBytes, long uploadUsableBytes) {}
    public record Status(Instant observedAtUtc, String appReadiness, String database,
            String migrations, String maintenancePhase, boolean maintenanceBlocked,
            ClockMonitor.Observation clock, Disk disk, BackupStatusManifest.Status backup,
            HostStatusReader.Status host) {}

    public Status read() {
        HealthService.OperationsSummary ready = health.summary();
        StorageCapacityService.Snapshot space = storage.snapshot();
        StorageCapacityService.Budget budget = storage.budget();
        return new Status(ready.observedAtUtc(), ready.businessReadiness(),
                ready.database(), ready.migrations(), ready.maintenancePhase(),
                ready.maintenanceBlocked(), ready.clock(),
                new Disk(space.hostTotalBytes(), space.hostUsableBytes(),
                        space.stagedBytes(), space.finalizedBytes(), space.databaseBytes(),
                        budget.hostReserveBytes(), budget.backupForecastBytes(),
                        budget.databaseBudgetBytes(), space.level().name(), space.messageAr(),
                        space.uploadTotalBytes(), space.uploadUsableBytes()),
                backup.read(), host.read());
    }
}
