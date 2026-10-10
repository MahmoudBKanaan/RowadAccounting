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
    case "dashboard": return key[1] === viewer.id
      && (mayReadOrders(viewer) || mayReadTasks(viewer));
    case "orders": return key[1] === viewer.id && mayReadOrders(viewer);
    case "payment-tracking": return key[1] === viewer.id && has(viewer, "orders.read.all");
    case "partial-orders": return key[1] === viewer.id
      && has(viewer, "payments.confirm") && mayReadOrders(viewer);
    case "order-reviews": return key[1] === viewer.id
      && viewer.protectedManager && has(viewer, "orders.review");
    case "order-review-detail": return key[1] === viewer.id
      && viewer.protectedManager && has(viewer, "orders.review");
    case "order-detail": return has(viewer, "orders.read.all")
      || (has(viewer, "orders.read.own") && cachedCreator(cachedData) === viewer.id);
    case "document-render": return has(viewer, "documents.print.own", "documents.print.all");
    case "tasks": return key[1] === viewer.id && mayReadTasks(viewer);
    case "task-detail": return has(viewer, "tasks.read.all")
      || (has(viewer, "tasks.read.own") && cachedCreator(cachedData) === viewer.id);
    case "order-preview-catalog":
    case "order-editor-catalog": return has(viewer, "orders.create");
    case "task-options": return has(viewer, "tasks.create", "tasks.update.own");
    case "task-eligible-orders":
    case "task-order-items": return has(viewer, "tasks.create");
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

/** A ready signal reconciles cached views, but an in-flight API read is already doing so. */
export function shouldRefetchOnReady(key: readonly unknown[], viewer: EventViewer,
    fetchStatus: "fetching" | "paused" | "idle", cachedData?: unknown): boolean {
  return fetchStatus !== "fetching" && mayRefetchQuery(key, viewer, cachedData);
}

export function shouldRefetchForEvent(key: readonly unknown[], viewer: EventViewer,
    notice: EventNotice, cachedData?: unknown): boolean {
  if (!mayRefetchQuery(key, viewer, cachedData)) return false;
  if (orderEvents.has(notice.type)) {
    if (key[0] === "task-eligible-orders") return notice.type === "ORDER_PAID"
      || notice.type === "ORDER_REFUNDED";
    if (key[0] === "task-order-items") return key[1] === notice.entityId
      && (notice.type === "ORDER_PAID" || notice.type === "ORDER_REFUNDED");
    if (key[0] === "order-editor-catalog") return notice.type === "ORDER_CREATED";
    if (key[0] === "dashboard") return mayReadOrders(viewer);
    if (key[0] === "reports") return true;
    if (key[0] === "orders") return true;
    if (key[0] === "payment-tracking") return true;
    if (key[0] === "partial-orders") return true;
    if (key[0] === "order-reviews") return true;
    if (key[0] === "order-review-detail") return key[2] === notice.entityId;
    if (key[0] === "order-detail") {
      // INVOICE_ISSUED names the invoice, not its order. An authorized order
      // detail must be reloaded through its scoped API to learn that link.
      return notice.type === "INVOICE_ISSUED" || key[1] === notice.entityId;
    }
    return key[0] === "document-render" && financialEvents.has(notice.type);
  }
  if (taskEvents.has(notice.type)) {
    if (notice.type === "TASK_CREATED" && (key[0] === "task-eligible-orders"
      || key[0] === "task-order-items")) return true;
    if (key[0] === "dashboard") return mayReadTasks(viewer);
    if (key[0] === "reports") return true;
    return key[0] === "tasks" || (key[0] === "task-detail" && key[1] === notice.entityId);
  }
  return false;
}
