import { apiRequest } from "../../../shared/api/client";
import { versionHeader } from "../../../shared/api/commands";

export type Role = {
  id: string; code: string; nameAr: string; descriptionAr: string;
  protectedRole: boolean; permissionKeys: string[]; assignedUsers: number; version: number;
};
export type Permission = {
  key: string; nameAr: string; descriptionAr: string; protectedScope: boolean;
};
export type RoleInput = {
  nameAr: string; descriptionAr: string; permissionKeys: string[];
};

export function listRoles(): Promise<Role[]> {
  return apiRequest<Role[]>("/api/v1/admin/roles", { activity: "background" });
}

export function listPermissions(): Promise<Permission[]> {
  return apiRequest<Permission[]>("/api/v1/admin/permissions", { activity: "background" });
}

export function createRole(input: RoleInput & { code: string }): Promise<Role> {
  return apiRequest<Role>("/api/v1/admin/roles", {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(input),
  });
}

export function updateRole(role: Role, input: RoleInput): Promise<Role> {
  return apiRequest<Role>(`/api/v1/admin/roles/${role.id}`, {
    method: "PUT", headers: { "Content-Type": "application/json", "If-Match": versionHeader(role.version) },
    body: JSON.stringify(input),
  });
}

export function deleteRole(role: Role): Promise<void> {
  return apiRequest<void>(`/api/v1/admin/roles/${role.id}`, {
    method: "DELETE", headers: { "If-Match": versionHeader(role.version) },
  });
}
