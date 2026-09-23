import { apiRequest } from "../../shared/api/client.ts";
import type { ReportKey } from "./reportsApi";

export type ReportJobCreated = { id: string; state: "PENDING"; asOf: string; rowCount: number };
export type ReportJob = {
  id: string; reportType: string;
  state: "PENDING" | "RUNNING" | "RETRY" | "READY" | "FAILED" | "EXPIRED";
  progressPct: number; attempts: number; errorCode: string | null;
  asOf: string; createdAt: string; completedAt: string | null;
  expiresAt: string | null; partCount: number; downloadUrl: string | null;
};

export function exportFilters(params: URLSearchParams): Record<string, string> {
  const filters: Record<string, string> = {};
  params.forEach((value, key) => {
    if (key !== "page" && key !== "size" && value.trim()) filters[key] = value;
  });
  return filters;
}

export function reportJobCommand(type: ReportKey, filters: Record<string, string>) {
  return { operation: "reports.export" as const, path: "/api/v1/report-jobs",
    method: "POST" as const, body: { type, filters } };
}

export function getReportJob(id: string, signal?: AbortSignal): Promise<ReportJob> {
  return apiRequest<ReportJob>(`/api/v1/report-jobs/${id}`, { activity: "background", signal });
}

export function downloadReportJob(id: string, signal?: AbortSignal): Promise<Blob> {
  return apiRequest<Blob>(`/api/v1/report-jobs/${id}/download`,
    { responseType: "blob", activity: "human", signal });
}
