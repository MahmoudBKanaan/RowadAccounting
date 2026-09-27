import assert from "node:assert/strict";
import test from "node:test";
import { riyadhCalendarDay, taskCreatedBounds } from
  "../src/features/tasks/taskDateFilters.ts";

test("task date presets use Riyadh calendar days and an exclusive end", () => {
  assert.equal(riyadhCalendarDay(new Date("2026-09-26T20:59:59Z")), "2026-09-26");
  assert.equal(riyadhCalendarDay(new Date("2026-09-26T21:00:00Z")), "2026-09-27");
  assert.deepEqual(taskCreatedBounds("LAST_7_DAYS", "2026-09-27"), {
    createdFrom: "2026-09-20T21:00:00.000Z",
    createdTo: "2026-09-27T21:00:00.000Z",
  });
  assert.deepEqual(taskCreatedBounds("TODAY", "2026-09-27"), {
    createdFrom: "2026-09-26T21:00:00.000Z",
    createdTo: "2026-09-27T21:00:00.000Z",
  });
  assert.deepEqual(taskCreatedBounds("ALL", "2026-09-27"), {});
});
