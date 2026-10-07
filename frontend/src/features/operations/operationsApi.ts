import { apiRequest } from "../../shared/api/client";

export type OperationsStatus = {
  deploymentMode: string;
  observedAtUtc: string;
  appReadiness: "UP" | "DOWN";
  database: "UP" | "DOWN";
  migrations: "UP" | "DOWN";
  maintenancePhase: string;
  maintenanceBlocked: boolean;
  clock: { anomalyCode: string; anomalyObservedAtUtc: string | null;
    anomalyMillis: number };
  disk: { totalBytes: number; usableBytes: number; stagedBytes: number;
    finalizedBytes: number; databaseBytes: number; hostReserveBytes: number;
    backupForecastBytes: number; databaseBudgetBytes: number;
    level: "NORMAL" | "WARNING" | "CRITICAL" | "BLOCKED"; warningAr: string;
    uploadTotalBytes: number; uploadUsableBytes: number };
  host: { availability: "NOT_CONFIGURED" | "UNAVAILABLE" | "STALE" | "CURRENT";
    clockState: "NOT_CHECKED" | "PASSED" | "DRIFT" | "BACKWARDS";
    checkedAtUtc: string | null; diskTotalBytes: number; diskUsableBytes: number };
  backupDisk: { availability: "NOT_CONFIGURED" | "UNAVAILABLE" | "STALE" | "CURRENT";
    partition: string | null; measuredAtUtc: string | null;
    totalBytes: number; freeBytes: number; availableForBackupBytes: number };
  command: BackupCommandStatus;
  backup: { backupState: "NOT_CONFIGURED" | "UNAVAILABLE" | "NEVER" | "RUNNING"
    | "STALE" | "FAILED" | "SUCCEEDED"; lastAttemptAtUtc: string | null;
    lastSuccessfulAtUtc: string | null; lastSuccessAgeSeconds: number | null;
    overdue: boolean;
    restoreTestState: "NOT_PERFORMED" | "PASSED" | "FAILED";
    lastRestoreTestAtUtc: string | null;
    lastRestoreTestDurationSeconds: number | null;
    lastRestoreTestCutoffUtc: string | null;
    lastRestoreTestOperator: string | null;
    nextRestoreTestAtUtc: string | null;
    nextRestoreTestOwner: string | null };
};

export type BackupCommandStatus = { availability: "NOT_CONFIGURED" | "CURRENT" | "UNAVAILABLE";
  requestId: string | null; action: "BACKUP" | "RESTORE_VERIFY" | "RESTORE_LIVE" | null;
  state: "IDLE" | "QUEUED" | "RUNNING" | "SUCCEEDED" | "FAILED" | "UNAVAILABLE";
  atUtc: string | null };

export function getOperationsStatus(signal?: AbortSignal): Promise<OperationsStatus> {
  return apiRequest<OperationsStatus>("/api/v1/admin/operations", { signal,
    activity: "background" });
}

export function startBackup(): Promise<BackupCommandStatus> {
  return apiRequest<BackupCommandStatus>("/api/v1/admin/operations/backup", { method: "POST" });
}

export function verifyBackupRestore(): Promise<BackupCommandStatus> {
  return apiRequest<BackupCommandStatus>("/api/v1/admin/operations/restore-verify",
    { method: "POST" });
}

export function restoreLiveBackup(expectedBackupAtUtc: string): Promise<BackupCommandStatus> {
  return apiRequest<BackupCommandStatus>("/api/v1/admin/operations/restore-live",
    { method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ expectedBackupAtUtc }) });
}
