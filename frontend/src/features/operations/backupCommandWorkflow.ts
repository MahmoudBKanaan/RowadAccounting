import type { BackupCommandStatus } from "./operationsApi";

/** Keep an accepted request visible while a status poll still contains the previous result. */
export function visibleBackupCommand(
  observed: BackupCommandStatus,
  accepted: BackupCommandStatus | null,
): BackupCommandStatus {
  if (!accepted || observed.requestId === accepted.requestId
      || observed.availability !== "CURRENT") return observed;
  return accepted;
}

export function backupCommandActive(command: BackupCommandStatus): boolean {
  return command.state === "QUEUED" || command.state === "RUNNING";
}

export function canStartBackup(command: BackupCommandStatus, submitting: boolean): boolean {
  return !submitting && command.availability === "CURRENT" && !backupCommandActive(command);
}

export function canVerifyBackupRestore(command: BackupCommandStatus, submitting: boolean,
  lastSuccessfulAtUtc: string | null): boolean {
  return canStartBackup(command, submitting) && lastSuccessfulAtUtc !== null;
}
