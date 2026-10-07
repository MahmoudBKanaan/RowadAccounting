import { apiRequest } from "../../shared/api/client.ts";

export type AuditRow = {
  id: string; requestId: string; occurredAt: string; completedAt: string | null;
  actorUserId: string | null; actorUsername: string | null;
  attemptedUsername: string | null; method: string; requestPath: string;
  routePattern: string | null; sourceIp: string; userAgent: string | null;
  activity: "HUMAN" | "BACKGROUND" | "UNSPECIFIED";
  httpStatus: number | null; durationMs: number | null;
  outcome: "SUCCESS" | "DENIED" | "FAILED" | "PENDING";
};
export type AuditPage = { items: AuditRow[]; page: number; size: number;
  totalElements: number };
export type AuditFilters = { page: number; size: number; search: string;
  actorId: string; method: string; outcome: string; from: string; to: string };

function riyadhInstant(value: string): string {
  return new Date(`${value}T00:00:00+03:00`).toISOString();
}

export function listAudit(filters: AuditFilters, signal?: AbortSignal): Promise<AuditPage> {
  const params = new URLSearchParams({ page: String(filters.page), size: String(filters.size) });
  if (filters.search.trim()) params.set("search", filters.search.trim());
  if (filters.actorId.trim()) params.set("actorId", filters.actorId.trim());
  if (filters.method) params.set("method", filters.method);
  if (filters.outcome) params.set("outcome", filters.outcome);
  if (filters.from) params.set("from", riyadhInstant(filters.from));
  if (filters.to) {
    const next = new Date(riyadhInstant(filters.to));
    next.setUTCDate(next.getUTCDate() + 1);
    params.set("to", next.toISOString());
  }
  return apiRequest<AuditPage>(`/api/v1/admin/audit?${params}`, {
    signal, activity: "background" });
}
