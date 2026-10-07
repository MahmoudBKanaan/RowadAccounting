package com.rowad.operations;

import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Sanitized read model assembled only from bounded application and host-status probes. */
@Service
public final class OperationsStatusService {
    private final HealthService health;
    private final StorageCapacityService storage;
    private final BackupStatusManifest backup;
    private final BackupDiskStatusReader backupDisk;
    private final BackupCommandService commands;
    private final HostStatusReader host;
    private final String deploymentMode;

    public OperationsStatusService(HealthService health, StorageCapacityService storage,
            BackupStatusManifest backup, BackupDiskStatusReader backupDisk,
            BackupCommandService commands, HostStatusReader host,
            @Value("${spring.profiles.active:dev}") String deploymentMode) {
        this.health = health;
        this.storage = storage;
        this.backup = backup;
        this.backupDisk = backupDisk;
        this.commands = commands;
        this.host = host;
        this.deploymentMode = deploymentMode;
    }

    public record Disk(long totalBytes, long usableBytes, long stagedBytes,
            long finalizedBytes, long databaseBytes, long hostReserveBytes,
            long backupForecastBytes, long databaseBudgetBytes, String level,
            String warningAr, long uploadTotalBytes, long uploadUsableBytes) {}
    public record Status(String deploymentMode, Instant observedAtUtc, String appReadiness, String database,
            String migrations, String maintenancePhase, boolean maintenanceBlocked,
            ClockMonitor.Observation clock, Disk disk, BackupStatusManifest.Status backup,
            BackupDiskStatusReader.Status backupDisk, BackupCommandService.Status command,
            HostStatusReader.Status host) {}

    public Status read() {
        HealthService.OperationsSummary ready = health.summary();
        StorageCapacityService.Snapshot space = storage.snapshot();
        StorageCapacityService.Budget budget = storage.budget();
        return new Status(deploymentMode, ready.observedAtUtc(), ready.businessReadiness(),
                ready.database(), ready.migrations(), ready.maintenancePhase(),
                ready.maintenanceBlocked(), ready.clock(),
                new Disk(space.hostTotalBytes(), space.hostUsableBytes(),
                        space.stagedBytes(), space.finalizedBytes(), space.databaseBytes(),
                        budget.hostReserveBytes(), budget.backupForecastBytes(),
                        budget.databaseBudgetBytes(), space.level().name(), space.messageAr(),
                        space.uploadTotalBytes(), space.uploadUsableBytes()),
                backup.read(), backupDisk.read(), commands.read(), host.read());
    }

    public BackupCommandService.Status requestBackup() { return commands.request("BACKUP"); }

    public BackupCommandService.Status requestRestoreVerification() {
        if (backup.read().lastSuccessfulAtUtc() == null) {
            throw BusinessRuleException.conflict("NO_VERIFIED_BACKUP",
                    "لا توجد نسخة احتياطية مكتملة للتحقق من استعادتها.");
        }
        return commands.request("RESTORE_VERIFY");
    }

    public BackupCommandService.Status requestLiveRestore(String expectedBackupAtUtc) {
        if (!"dev".equals(deploymentMode)) {
            throw BusinessRuleException.invalidInput("LIVE_RESTORE_DEV_ONLY",
                    "الاستعادة الحية متاحة فقط لبيانات التطوير التجريبية.");
        }
        BackupStatusManifest.Status current = backup.read();
        if (current.lastSuccessfulAtUtc() == null || expectedBackupAtUtc == null
                || !current.lastSuccessfulAtUtc().toString().equals(expectedBackupAtUtc)) {
            throw BusinessRuleException.conflict("BACKUP_CHANGED",
                    "تغيرت النسخة الناجحة الأخيرة؛ حدّث الصفحة وراجع تاريخ النسخة.");
        }
        return commands.request("RESTORE_LIVE");
    }
}
