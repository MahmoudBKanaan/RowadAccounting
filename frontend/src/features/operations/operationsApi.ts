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

export function getOperationsStatus(signal?: AbortSignal): Promise<OperationsStatus> {
  return apiRequest<OperationsStatus>("/api/v1/admin/operations", { signal,
    activity: "background" });
}
