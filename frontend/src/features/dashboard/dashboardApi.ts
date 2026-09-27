import { apiRequest } from "../../shared/api/client";

export type DashboardMetric = {
  key: string;
  label: string;
  description: string;
  unit: "COUNT" | "SAR";
  scope: "OWN" | "ALL";
  value: string;
};

export type DashboardView = {
  availableMetrics: DashboardMetric[];
  selectedKeys: string[];
  preferencesVersion: number;
};

export const dashboardQueryKey = (userId: string | undefined) => ["dashboard", userId] as const;

export function getDashboard(): Promise<DashboardView> {
  return apiRequest<DashboardView>("/api/v1/dashboard", { activity: "background" });
}

export function saveDashboardSelection(metricKeys: string[], version: number): Promise<DashboardView> {
  return apiRequest<DashboardView>("/api/v1/dashboard/preferences", {
    method: "PUT",
    headers: { "Content-Type": "application/json", "If-Match": `"${version}"` },
    body: JSON.stringify({ metricKeys }),
  });
}
