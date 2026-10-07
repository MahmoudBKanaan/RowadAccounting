import assert from "node:assert/strict";
import test from "node:test";
import { hasAnyGrant, routeGrants,
  safeReturnPath } from "../src/app/routePolicy.ts";

test("every KB work screen has an explicit presentation grant boundary", () => {
  assert.deepEqual(Object.keys(routeGrants).sort(), ["ordersRead", "ordersCreate", "ordersEdit",
    "orderReviews", "paymentTracking",
    "tasksRead", "tasksCreate", "tasksEdit", "reports", "catalog", "company",
    "operations", "audit"].sort());
  for (const grants of Object.values(routeGrants)) {
    assert.ok(grants.length > 0);
    assert.equal(hasAnyGrant([], grants), false);
  }
  assert.equal(hasAnyGrant(["tasks.read.all"], routeGrants.ordersRead), false);
  assert.equal(hasAnyGrant(["tasks.read.all"], routeGrants.tasksRead), true);
  assert.equal(hasAnyGrant(["orders.read.all"], routeGrants.ordersEdit), false);
  assert.equal(hasAnyGrant(["orders.update.own"], routeGrants.ordersEdit), true);
  assert.deepEqual(routeGrants.company, ["settings.manage"]);
  assert.deepEqual(routeGrants.orderReviews, ["orders.review"]);
  assert.deepEqual(routeGrants.paymentTracking, ["orders.read.all"]);
  assert.deepEqual(routeGrants.audit, ["audit.read"]);
});

test("post-login return paths stay inside known local screens", () => {
  assert.equal(safeReturnPath("/orders/123/edit"), "/orders/123/edit");
  assert.equal(safeReturnPath("/order-reviews"), "/order-reviews");
  assert.equal(safeReturnPath("/payment-tracking"), "/payment-tracking");
  assert.equal(safeReturnPath("/orders/reviews"), "/order-reviews");
  assert.equal(safeReturnPath("/tasks/new"), "/tasks/new");
  assert.equal(safeReturnPath("/admin/company"), "/admin/company");
  assert.equal(safeReturnPath("/admin/audit"), "/admin/audit");
  assert.equal(safeReturnPath("//outside.example"), "/");
  assert.equal(safeReturnPath("https://outside.example"), "/");
  assert.equal(safeReturnPath("/unknown"), "/");
});
