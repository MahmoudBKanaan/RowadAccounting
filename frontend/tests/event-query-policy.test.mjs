import assert from "node:assert/strict";
import test from "node:test";
import { mayRefetchQuery, shouldRefetchForEvent, shouldRefetchOnReady } from
  "../src/shared/events/eventQueryPolicy.ts";

const employee = { id: "employee", permissions: ["orders.read.own", "tasks.read.own"],
  protectedManager: false };
const cashier = { id: "cashier", permissions: ["orders.read.all", "tasks.read.all",
  "documents.print.all"],
  protectedManager: false };
const technician = { id: "technician", permissions: ["tasks.read.all", "tasks.start"],
  protectedManager: false };
const reviewer = { id: "reviewer", permissions: ["reports.read"],
  protectedManager: false };
const event = (type, entityId = "order-1") => ({ eventId: 10, type, entityId,
  entityVersion: 1 });

test("financial changes refresh only eligible order lists and scoped details", () => {
  assert.equal(shouldRefetchForEvent(["orders", "employee", {}], employee,
    event("ORDER_PAID")), true);
  assert.equal(shouldRefetchForEvent(["order-detail", "order-1"], employee,
    event("ORDER_REFUNDED"), { createdBy: "employee" }), true);
  assert.equal(shouldRefetchForEvent(["order-detail", "order-2"], employee,
    event("ORDER_REFUNDED"), { createdBy: "employee" }), false);
  assert.equal(shouldRefetchForEvent(["order-detail", "order-2"], cashier,
    event("INVOICE_ISSUED", "invoice-1")), true);
  assert.equal(shouldRefetchForEvent(["document-render", "INVOICE", "invoice-1"], cashier,
    event("INVOICE_ISSUED", "invoice-1")), true);
  assert.equal(shouldRefetchForEvent(["orders", "other-account", {}], employee,
    event("ORDER_PAID")), false);
  assert.equal(shouldRefetchForEvent(["orders", "technician", {}], technician,
    event("ORDER_PAID")), false);
  assert.equal(shouldRefetchForEvent(["payment-tracking", "cashier", {}], cashier,
    event("ORDER_PAID")), true);
  assert.equal(shouldRefetchForEvent(["payment-tracking", "employee", {}], employee,
    event("ORDER_PAID")), false);
  assert.equal(shouldRefetchForEvent(["order-detail", "order-1"], technician,
    event("ORDER_PAID")), false);
});

test("a saved order refreshes catalog usage choices for permitted editors", () => {
  const creator = { ...employee, permissions: [...employee.permissions, "orders.create"] };
  assert.equal(shouldRefetchForEvent(["order-editor-catalog"], creator,
    event("ORDER_CREATED")), true);
  assert.equal(shouldRefetchForEvent(["order-editor-catalog"], creator,
    event("ORDER_UPDATED")), false);
  assert.equal(shouldRefetchForEvent(["order-editor-catalog"], employee,
    event("ORDER_CREATED")), false);
});

test("payment, refund and task creation refresh permitted task order choices", () => {
  const creator = { ...employee, permissions: [...employee.permissions, "tasks.create"] };
  assert.equal(shouldRefetchForEvent(["task-eligible-orders"], creator,
    event("ORDER_PAID")), true);
  assert.equal(shouldRefetchForEvent(["task-eligible-orders"], creator,
    event("ORDER_REFUNDED")), true);
  assert.equal(shouldRefetchForEvent(["task-order-items", "order-1"], creator,
    event("ORDER_REFUNDED")), true);
  assert.equal(shouldRefetchForEvent(["task-order-items", "order-2"], creator,
    event("ORDER_REFUNDED")), false);
  assert.equal(shouldRefetchForEvent(["task-eligible-orders"], creator,
    event("TASK_CREATED", "task-1")), true);
  assert.equal(shouldRefetchForEvent(["task-order-items", "order-1"], creator,
    event("TASK_CREATED", "task-1")), true);
  assert.equal(shouldRefetchForEvent(["task-eligible-orders"], employee,
    event("ORDER_PAID")), false);
});

test("task changes refresh task queue and matching detail, never financial views", () => {
  assert.equal(shouldRefetchForEvent(["tasks", "technician", {}], technician,
    event("TASK_CREATED", "task-1")), true);
  assert.equal(shouldRefetchForEvent(["task-detail", "task-1"], technician,
    event("TASK_COMPLETED", "task-1")), true);
  assert.equal(shouldRefetchForEvent(["task-detail", "task-2"], technician,
    event("TASK_FAILED", "task-1")), false);
  assert.equal(shouldRefetchForEvent(["orders", "cashier", {}], cashier,
    event("TASK_STARTED", "task-1")), false);
  assert.equal(shouldRefetchForEvent(["tasks", "other-account", {}], technician,
    event("TASK_CREATED", "task-1")), false);
});

test("reconnect refetches only known currently permitted caches", () => {
  assert.equal(mayRefetchQuery(["tasks", "technician", {}], technician), true);
  assert.equal(mayRefetchQuery(["orders", "technician", {}], technician), false);
  assert.equal(mayRefetchQuery(["order-detail", "order-1"], technician), false);
  assert.equal(mayRefetchQuery(["order-detail", "order-1"], employee,
    { createdBy: "other-account" }), false);
  assert.equal(mayRefetchQuery(["order-detail", "order-1"], employee,
    { createdBy: "employee" }), true);
  assert.equal(mayRefetchQuery(["catalog-items", "technician", 0], technician), false);
  assert.equal(mayRefetchQuery(["document-render", "INVOICE", "invoice-1"], employee), false);
  assert.equal(mayRefetchQuery(["reports", "technician"], technician), false);
  assert.equal(mayRefetchQuery(["reports", "reviewer", "internal-vat"], reviewer), true);
  assert.equal(mayRefetchQuery(["reports", "other-account", "internal-vat"], reviewer), false);
  assert.equal(mayRefetchQuery(["financial-summary", "employee"], employee), false);
  assert.equal(mayRefetchQuery(["unknown-sensitive-data"], cashier), false);
});

test("ready reconciliation leaves an active initial read alone", () => {
  const key = ["orders", "employee", {}];
  assert.equal(shouldRefetchOnReady(key, employee, "fetching"), false);
  assert.equal(shouldRefetchOnReady(key, employee, "idle"), true);
  assert.equal(shouldRefetchOnReady(key, employee, "paused"), true);
  assert.equal(shouldRefetchOnReady(key, technician, "idle"), false);
});

test("order and task notices refresh only authorized report queries", () => {
  const key = ["reports", "reviewer", "payment-refund-activity", "dateBasis=event"];
  for (const type of ["ORDER_CREATED", "INVOICE_ISSUED", "ORDER_PAID",
    "ORDER_REFUNDED", "TASK_CREATED", "TASK_COMPLETED", "TASK_FAILED"]) {
    assert.equal(shouldRefetchForEvent(key, reviewer, event(type)), true, type);
    assert.equal(shouldRefetchForEvent(key, technician, event(type)), false, type);
  }
  assert.equal(shouldRefetchForEvent(["reports", "other-account", "task-overview"],
    reviewer, event("TASK_CREATED")), false);
});

test("dashboard refetches for relevant readable domains without crossing accounts", () => {
  assert.equal(mayRefetchQuery(["dashboard", "employee"], employee), true);
  assert.equal(mayRefetchQuery(["dashboard", "other-account"], employee), false);
  assert.equal(mayRefetchQuery(["dashboard", "technician"], technician), true);
  assert.equal(mayRefetchQuery(["dashboard", "reviewer"], reviewer), false);
  assert.equal(shouldRefetchForEvent(["dashboard", "employee"], employee,
    event("ORDER_PAID")), true);
  assert.equal(shouldRefetchForEvent(["dashboard", "technician"], technician,
    event("ORDER_PAID")), false);
  assert.equal(shouldRefetchForEvent(["dashboard", "technician"], technician,
    event("TASK_COMPLETED")), true);
});

test("existing final-payment events and reconnect reconcile the account-scoped installment chooser", () => {
  const authorized = { id: "cashier", permissions: ["orders.read.all", "payments.confirm"], protectedManager: false };
  const key = ["partial-orders", "cashier", "", 0];
  assert.equal(mayRefetchQuery(key, authorized), true);
  assert.equal(shouldRefetchOnReady(key, authorized, "idle"), true);
  assert.equal(shouldRefetchForEvent(key, authorized, event("ORDER_PAID")), true);
  assert.equal(shouldRefetchForEvent(key, authorized, event("ORDER_REFUNDED")), true);
  assert.equal(mayRefetchQuery(["partial-orders", "other", "", 0], authorized), false);
  assert.equal(mayRefetchQuery(key, { ...authorized, permissions: ["orders.read.all"] }), false);
  assert.equal(mayRefetchQuery(key, { ...authorized, permissions: ["payments.confirm"] }), false);
});
