/** Delivery hints select API refetches; they never grant access or supply totals. */
export type EventViewer = { id: string; permissions: readonly string[]; protectedManager: boolean };
export type EventNotice = { eventId: number; type: string; entityId: string; entityVersion: number };

const orderEvents = new Set(["ORDER_CREATED", "ORDER_UPDATED", "ORDER_DELETED",
  "INVOICE_ISSUED", "ORDER_PAID", "ORDER_REFUNDED"]);
const taskEvents = new Set(["TASK_CREATED", "TASK_UPDATED", "TASK_DELETED",
  "TASK_STARTED", "TASK_COMPLETED", "TASK_FAILED"]);
const financialEvents = new Set(["INVOICE_ISSUED", "ORDER_PAID", "ORDER_REFUNDED"]);

function has(viewer: EventViewer, ...grants: string[]): boolean {
  return grants.some((grant) => viewer.permissions.includes(grant));
}

function mayReadOrders(viewer: EventViewer): boolean {
  return has(viewer, "orders.read.own", "orders.read.all");
}

function mayReadTasks(viewer: EventViewer): boolean {
  return has(viewer, "tasks.read.own", "tasks.read.all");
}

/** Only currently implemented, permission-eligible caches are refreshed. */
function cachedCreator(data: unknown): string | null {
  if (typeof data !== "object" || data === null || !("createdBy" in data)) return null;
  return typeof data.createdBy === "string" ? data.createdBy : null;
}

export function mayRefetchQuery(key: readonly unknown[], viewer: EventViewer,
    cachedData?: unknown): boolean {
  switch (key[0]) {
    case "orders": return key[1] === viewer.id && mayReadOrders(viewer);
    case "order-detail": return has(viewer, "orders.read.all")
      || (has(viewer, "orders.read.own") && cachedCreator(cachedData) === viewer.id);
    case "document-render": return has(viewer, "documents.print.own", "documents.print.all");
    case "tasks": return key[1] === viewer.id && mayReadTasks(viewer);
    case "task-detail": return has(viewer, "tasks.read.all")
      || (has(viewer, "tasks.read.own") && cachedCreator(cachedData) === viewer.id);
    case "order-preview-catalog":
    case "order-editor-catalog": return has(viewer, "orders.create");
    case "task-options": return has(viewer, "tasks.create", "tasks.update.own");
    case "catalog-manage-access":
    case "catalog-items":
    case "catalog-categories": return key[1] === viewer.id && has(viewer, "catalog.manage");
    case "company-settings": return key[1] === viewer.id && has(viewer, "settings.manage");
    case "admin-users": return key[1] === viewer.id
      && viewer.protectedManager && has(viewer, "users.manage");
    case "admin-role-options": return viewer.protectedManager && has(viewer, "users.manage");
    case "admin-roles":
    case "admin-permissions": return viewer.protectedManager && has(viewer, "roles.manage");
    case "reports": return key[1] === viewer.id && has(viewer, "reports.read");
    default: return false;
  }
}

export function shouldRefetchForEvent(key: readonly unknown[], viewer: EventViewer,
    notice: EventNotice, cachedData?: unknown): boolean {
  if (!mayRefetchQuery(key, viewer, cachedData)) return false;
  if (orderEvents.has(notice.type)) {
    if (key[0] === "reports") return true;
    if (key[0] === "orders") return true;
    if (key[0] === "order-detail") {
      // INVOICE_ISSUED names the invoice, not its order. An authorized order
      // detail must be reloaded through its scoped API to learn that link.
      return notice.type === "INVOICE_ISSUED" || key[1] === notice.entityId;
    }
    return key[0] === "document-render" && financialEvents.has(notice.type);
  }
  if (taskEvents.has(notice.type)) {
    if (key[0] === "reports") return true;
    return key[0] === "tasks" || (key[0] === "task-detail" && key[1] === notice.entityId);
  }
  return false;
}
