import { apiRequest } from "../../../shared/api/client";
import { versionHeader } from "../../../shared/api/commands";
import { requirePageResult } from "../../../shared/tables/page";

export type StaffUser = {
  id: string;
  username: string;
  displayName: string;
  active: boolean;
  mustChangePassword: boolean;
  roleIds: string[];
  version: number;
  createdAt: string;
  updatedAt: string;
};

export type RoleOption = {
  id: string;
  code: string;
  nameAr: string;
  protectedRole: boolean;
};

export type StaffPage = {
  items: StaffUser[];
  page: number;
  size: number;
  totalElements: number;
};

export type StaffResult = {
  user: StaffUser;
  temporaryPassword: string | null;
  expiresAt: string | null;
};

export type StaffInput = {
  username: string;
  displayName: string;
  roleIds: string[];
};

export async function listStaff(page: number, size: number, search: string,
  signal?: AbortSignal): Promise<StaffPage> {
  const query = new URLSearchParams({ page: String(page), size: String(size) });
  if (search.trim()) query.set("search", search.trim());
  const response = await apiRequest<StaffPage>(`/api/v1/admin/users?${query.toString()}`,
    { signal, activity: "background" });
  return requirePageResult(response, page, size);
}

export function listRoleOptions(): Promise<RoleOption[]> {
  return apiRequest<RoleOption[]>("/api/v1/admin/roles", { activity: "background" });
}

export function createStaff(input: StaffInput): Promise<StaffResult> {
  return apiRequest<StaffResult>("/api/v1/admin/users", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(input),
  });
}

export function updateStaff(user: StaffUser, input: StaffInput & { active: boolean }): Promise<StaffResult> {
  return apiRequest<StaffResult>(`/api/v1/admin/users/${encodeURIComponent(user.id)}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json", "If-Match": versionHeader(user.version) },
    body: JSON.stringify(input),
  });
}

export function deleteOrDeactivateStaff(user: StaffUser): Promise<void> {
  return apiRequest<void>(`/api/v1/admin/users/${encodeURIComponent(user.id)}`, {
    method: "DELETE",
    headers: { "If-Match": versionHeader(user.version) },
  });
}

export type TemporaryCredential = {
  userId: string;
  temporaryPassword: string;
  expiresAt: string;
};

export function resetStaffPassword(user: StaffUser): Promise<TemporaryCredential> {
  return apiRequest<TemporaryCredential>(
    `/api/v1/admin/users/${encodeURIComponent(user.id)}/reset-password`,
    { method: "POST" },
  );
}
