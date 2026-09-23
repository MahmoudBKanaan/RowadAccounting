/** Presentation gate only. Each future API must apply its own grant and object scope. */
export const routeGrants = {
  ordersRead: ["orders.read.own", "orders.read.all"],
  ordersCreate: ["orders.create"],
  ordersEdit: ["orders.update.own"],
  tasksRead: ["tasks.read.own", "tasks.read.all"],
  tasksCreate: ["tasks.create"],
  tasksEdit: ["tasks.update.own"],
  reports: ["reports.read"],
  catalog: ["catalog.manage"],
  company: ["settings.manage"],
  operations: ["operations.read"],
} as const;

export function hasAnyGrant(permissions: readonly string[], required: readonly string[]): boolean {
  return required.some((grant) => permissions.includes(grant));
}

export const policyBlockedScreens = ["catalog", "company"] as const;

/** Redirect only to known in-app paths after authentication. */
export function safeReturnPath(candidate: string | undefined): string {
  if (!candidate) return "/";
  if (["/", "/account", "/reports", "/catalog", "/admin/users", "/admin/roles",
    "/admin/company", "/admin/operations"].includes(candidate)) return candidate;
  if (/^\/reports\/(order-register|current-financial-position|payment-refund-activity|sales-by-employee|products-services|internal-vat|task-overview|technician-activity)$/.test(candidate)) return candidate;
  if (/^\/(orders|tasks)(\/(new|[^/]+(\/edit)?))?$/.test(candidate)) return candidate;
  return "/";
}
