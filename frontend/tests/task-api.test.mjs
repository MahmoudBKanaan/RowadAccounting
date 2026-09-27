import assert from "node:assert/strict";
import test from "node:test";
import { clearSessionClientState } from "../src/shared/api/client.ts";
import { allowedTaskAction, listTasks, taskActionSpec } from
  "../src/features/tasks/taskApi.ts";

test("task queue sends only server-supported status and personal filters", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (path, init) => {
    calls.push({ path, init });
    return Response.json({ items: [], page: Number(new URL(path, "http://local.test")
      .searchParams.get("page")), size: 25, totalElements: 0 });
  };
  try {
    const signal = new AbortController().signal;
    const page = await listTasks({ page: 1, size: 25, search: "  لوحة  ",
      status: "IN_PROGRESS", myInProgress: true, deadlinePriority: true }, signal);
    assert.equal(page.totalElements, 0);
    const url = new URL(calls[0].path, "http://local.test");
    assert.equal(url.pathname, "/api/v1/tasks");
    assert.equal(url.searchParams.get("status"), "IN_PROGRESS");
    assert.equal(url.searchParams.get("myInProgress"), "true");
    assert.equal(url.searchParams.get("deadlinePriority"), "true");
    assert.equal(url.searchParams.get("search"), "لوحة");
    assert.equal(calls[0].init.signal, signal);
    assert.equal(calls[0].init.headers.get("X-Rowad-Activity"), "background");
    assert.equal(calls[0].init.credentials, "same-origin");
    assert.equal(url.searchParams.has("creatorId"), false);
    await listTasks({ page: 0, size: 25, status: "NOT_COMPLETED",
      createdFrom: "2026-09-20T21:00:00.000Z",
      createdTo: "2026-09-27T21:00:00.000Z" });
    const defaultUrl = new URL(calls[1].path, "http://local.test");
    assert.equal(defaultUrl.searchParams.get("status"), "NOT_COMPLETED");
    assert.equal(defaultUrl.searchParams.get("createdFrom"), "2026-09-20T21:00:00.000Z");
    assert.equal(defaultUrl.searchParams.get("createdTo"), "2026-09-27T21:00:00.000Z");
    await listTasks({ page: 1, size: 25 });
    const allStatesUrl = new URL(calls[2].path, "http://local.test");
    assert.equal(allStatesUrl.searchParams.has("status"), false);
    assert.equal(allStatesUrl.searchParams.has("myInProgress"), false);
  } finally { globalThis.fetch = original; clearSessionClientState(); }
});

test("task action inputs never carry an assignee, order or proof upload", () => {
  const task = "00000000-0000-4000-8000-000000000123";
  const start = taskActionSpec(task, "START");
  const complete = taskActionSpec(task, "COMPLETE");
  const fail = taskActionSpec(task, "FAIL", "  تعذر التنفيذ  ");
  assert.equal(start.path, `/api/v1/tasks/${task}/start`);
  assert.equal(start.operation, "tasks.start");
  assert.equal(start.body, undefined);
  assert.equal(complete.body, undefined);
  assert.deepEqual(fail.body, { failureReason: "تعذر التنفيذ" });
  assert.deepEqual(Object.keys(fail.body), ["failureReason"]);
  const detail = { availableActions: [
    { name: "START", permitted: false, reason: "مهمة بدأت" },
    { name: "COMPLETE", permitted: true, reason: null },
  ] };
  assert.equal(allowedTaskAction(detail, "START"), false);
  assert.equal(allowedTaskAction(detail, "COMPLETE"), true);
  assert.equal(allowedTaskAction(detail, "FAIL"), false);
});
