import assert from "node:assert/strict";
import test from "node:test";
import { deadlineLabel } from "../src/features/tasks/deadlineTime.ts";

test("deadline countdown distinguishes upcoming and overdue tasks", () => {
  const now = Date.parse("2026-09-26T12:00:00Z");
  assert.equal(deadlineLabel("2026-09-26T14:30:00Z", now), "متبقي 2 س 30 د");
  assert.equal(deadlineLabel("2026-09-26T11:45:00Z", now), "متأخرة 0 س 15 د");
});
