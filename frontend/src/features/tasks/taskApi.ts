import { apiRequest } from "../../shared/api/client.ts";
import type { CommandSpec } from "../../shared/api/commands.ts";
import { requirePageResult, type PageResult } from "../../shared/tables/page.ts";
import type { TaskAttachmentView } from "./attachmentsApi.ts";
import type { TaskOrderItem } from "./taskFiles.ts";

export type TaskStatus = "CREATED" | "IN_PROGRESS" | "COMPLETED" | "FAILED";
export type TaskAction = "UPDATE" | "DELETE" | "START" | "COMPLETE" | "FAIL";
export type TaskActionHint = { name: TaskAction; permitted: boolean; reason: string | null };
export type TaskSummary = {
  id: string; displayNumber: string; createdBy: string; creatorName: string;
  title: string; status: TaskStatus; assignedTechnicianId: string | null;
  technicianName: string | null; createdAt: string; updatedAt: string;
  startedAt: string | null; endedAt: string | null;
  deliveryHours: number | null; deliveryDeadlineAt: string | null; version: number;
};
export type TaskDetail = TaskSummary & {
  description: string | null; conditions: string | null; failureReason: string | null;
  orderId: string | null; orderNumber: string | null; items: TaskOrderItem[];
  applicationOptions: { code: string; label: string }[];
  lineOptions: { orderLineId: string; code: string; label: string }[];
  attachments: TaskAttachmentView[]; availableActions: TaskActionHint[];
};
export type TaskOutcome = {
  id: string; displayNumber: string; status: TaskStatus;
  assignedTechnicianId: string; startedAt: string; endedAt?: string;
  failureReason?: string | null; version: number;
};
export type TaskListFilters = { page: number; size: number; search?: string;
  status?: TaskStatus | "NOT_COMPLETED"; myInProgress?: boolean;
  deadlinePriority?: boolean; createdFrom?: string; createdTo?: string };

export function listTasks(filters: TaskListFilters, signal?: AbortSignal): Promise<PageResult<TaskSummary>> {
  const query = new URLSearchParams({ page: String(filters.page), size: String(filters.size),
    sort: "createdAt:desc" });
  if (filters.search?.trim()) query.set("search", filters.search.trim());
  if (filters.status) query.set("status", filters.status);
  if (filters.myInProgress) query.set("myInProgress", "true");
  if (filters.deadlinePriority) query.set("deadlinePriority", "true");
  if (filters.createdFrom) query.set("createdFrom", filters.createdFrom);
  if (filters.createdTo) query.set("createdTo", filters.createdTo);
  return apiRequest<PageResult<TaskSummary>>(`/api/v1/tasks?${query}`, { signal,
    activity: "background" }).then((page) => requirePageResult(page, filters.page, filters.size));
}

export function getTask(id: string, signal?: AbortSignal): Promise<TaskDetail> {
  return apiRequest<TaskDetail>(`/api/v1/tasks/${encodeURIComponent(id)}`,
    { signal, activity: "background" });
}

export function taskActionSpec(id: string, action: "START" | "COMPLETE" | "FAIL",
    failureReason?: string): CommandSpec {
  const suffix = { START: "start", COMPLETE: "complete", FAIL: "fail" }[action];
  const operation = { START: "tasks.start", COMPLETE: "tasks.complete",
    FAIL: "tasks.fail" } as const;
  return { path: `/api/v1/tasks/${encodeURIComponent(id)}/${suffix}`,
    method: "POST", operation: operation[action],
    ...(action === "FAIL" ? { body: { failureReason: failureReason?.trim() ?? "" } } : {}) };
}

export function allowedTaskAction(task: TaskDetail, action: TaskAction): boolean {
  return task.availableActions.some((item) => item.name === action && item.permitted);
}
