import { apiRequest } from "../../shared/api/client";

export type OperationsStatus = {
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
  maintenance?: MaintenanceStatus;
  work?: { rendererConfiguration: string; exportStorageConfiguration: string;
    documents: OperationalJobs; exports: OperationalJobs;
    logins: { availability: string; measuredAtUtc: string | null;
      failuresInActiveIpWindows: number | null; blockedIpWindows: number | null;
      blockedUsernameWindows: number | null; windowSeconds: number } };
  certificate?: { availability: string; state: string; measuredAtUtc: string | null;
    serverNotAfterUtc: string | null; caNotAfterUtc: string | null;
    scope: string; servedCertificateVerified: boolean; clientTrustVerified: boolean };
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
    nextRestoreTestOwner: string | null;
    lastVerifiedCutoffUtc: string | null; lastVerifiedSnapshotId: string | null;
    backupAgeSeconds: number | null; toleratedDataLossSeconds: number;
    approachingTolerance: boolean; toleranceExceeded: boolean;
    failureReasonCode: string | null; failureAtUtc: string | null;
    restoreVerificationOverdue: boolean };
};

export type OperationalJobs = { availability: string; measuredAtUtc: string | null;
  failed: number | null; retrying: number | null; queued: number | null; running: number | null;
  expiredLeases: number | null; overdueDueWork: number | null;
  oldestActiveAtUtc: string | null; lastProblemUpdateAtUtc: string | null;
  delayWarningSeconds: number };

export type MaintenanceQueue = { availability: string; measuredAtUtc: string | null;
  pending: number | null; retrying: number | null; expiredLeases: number | null;
  overdueDueWork: number | null; oldestPendingAtUtc: string | null };
export type MaintenanceStatus = { fileCleanup: MaintenanceQueue; eventDelivery: MaintenanceQueue;
  expiry: { availability: string; measuredAtUtc: string | null; uploads: number | null;
    reportDatasets: number | null; reportArtifacts: number | null; completedIdempotency: number | null;
    expiredInProgressIdempotency: number | null; deliveryEvents: number | null };
  database: { availability: string; measuredAtUtc: string | null; autovacuumEnabled: boolean | null;
    maximumTransactionAge: number | null; freezeMaxAge: number | null; estimatedDeadTuples: number | null;
    tableCount: number | null; tablesWithoutVacuumObservation: number | null; lastVacuumAtUtc: string | null;
    lastAnalyzeAtUtc: string | null; statisticsResetAtUtc: string | null } };

export type BackupCommandStatus = { availability: "NOT_CONFIGURED" | "CURRENT" | "UNAVAILABLE";
  requestId: string | null; action: "BACKUP" | "RESTORE_VERIFY" | null;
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
