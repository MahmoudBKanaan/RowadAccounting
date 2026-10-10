import type { OperationalJobs, OperationsStatus } from "./operationsApi";

export function currentMeasurement(availability: string | undefined, measuredAt: string | null | undefined,
  now: number, maxAgeMs: number): boolean {
  const at = measuredAt ? Date.parse(measuredAt) : NaN;
  return availability === "CURRENT" && Number.isFinite(at)
    && at <= now + 120_000 && now - at <= maxAgeMs;
}

export function operationsFresh(state: OperationsStatus | undefined, failed: boolean,
  updatedAt: number, now: number): boolean {
  return !failed && updatedAt > 0 && now - updatedAt <= 15_000
    && updatedAt <= now + 120_000
    && currentMeasurement("CURRENT", state?.observedAtUtc, now, 15_000);
}

export function jobsCurrent(jobs: OperationalJobs | undefined, now: number): boolean {
  return Boolean(jobs && currentMeasurement(jobs.availability, jobs.measuredAtUtc, now, 15_000)
    && [jobs.failed, jobs.retrying, jobs.queued, jobs.running, jobs.expiredLeases, jobs.overdueDueWork]
      .every(value => value !== null && Number.isSafeInteger(value) && value >= 0));
}

export function jobsTone(jobs: OperationalJobs | undefined, configured: boolean, now: number) {
  if (!jobsCurrent(jobs, now) || !configured) return "warning";
  if (jobs!.failed! > 0 || jobs!.expiredLeases! > 0 || jobs!.overdueDueWork! > 0) return "danger";
  if (jobs!.retrying! > 0) return "warning";
  if (jobs!.queued! > 0 || jobs!.running! > 0) return "neutral";
  return "positive";
}

export function certificateTone(certificate: OperationsStatus["certificate"], now: number) {
  if (!currentMeasurement(certificate?.availability, certificate?.measuredAtUtc, now, 3_600_000))
    return "warning";
  if (["EXPIRED", "INVALID", "NOT_YET_VALID"].includes(certificate?.state ?? "")) return "danger";
  const serverEnd = Date.parse(certificate?.serverNotAfterUtc ?? "");
  const caEnd = Date.parse(certificate?.caNotAfterUtc ?? "");
  return certificate?.state === "OK" && Number.isFinite(serverEnd) && Number.isFinite(caEnd)
    && serverEnd > now + 30 * 86_400_000 && caEnd > now + 90 * 86_400_000 ? "positive" : "warning";
}
