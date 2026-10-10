import assert from "node:assert/strict";
import test from "node:test";
import { clearSessionClientState } from "../src/shared/api/client.ts";
import { complaintList, decideComplaint, myComplaints } from
  "../src/features/complaints/complaintsApi.ts";
import { ApiError } from "../src/shared/api/client.ts";
import { ComplaintRetryGuard } from "../src/features/complaints/complaintRetry.ts";

test("complaint filters stay on the server and a decision carries the saved version and reply", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (path, init) => {
    calls.push({ path, init });
    if (path === "/api/v1/auth/csrf") return Response.json(
      { headerName: "X-CSRF-TOKEN", token: "complaint-test-token" });
    if (String(path).endsWith("/decision")) return Response.json({ complaint: {
      status: "ACCEPTED", decisionReply: "تمت المعالجة", version: 1 },
    body: "تفاصيل", attachments: [] });
    return Response.json({ items: [], page: 0, size: 20, totalElements: 0 });
  };
  try {
    await complaintList(2, { status: "PENDING", typeCode: "DESIGN",
      search: "  جودة ", anonymous: "true", from: "2026-09-01", to: "2026-09-28" });
    const listUrl = new URL(calls[0].path, "https://example.test");
    assert.equal(listUrl.pathname, "/api/v1/complaints");
    assert.deepEqual(Object.fromEntries(listUrl.searchParams), {
      page: "2", size: "20", status: "PENDING", typeCode: "DESIGN",
      search: "جودة", anonymous: "true", from: "2026-09-01", to: "2026-09-28",
    });
    await myComplaints(0);
    assert.match(String(calls[1].path), /\/complaints\/mine\?page=0&size=20$/);
    const result = await decideComplaint("complaint-id", {
      status: "ACCEPTED", reply: "تمت المعالجة", version: 0 });
    assert.equal(result.complaint.version, 1);
    const decision = calls.find((call) => String(call.path).endsWith("/decision"));
    assert.equal(decision.init.headers.get("X-CSRF-TOKEN"), "complaint-test-token");
    assert.deepEqual(JSON.parse(decision.init.body), {
      status: "ACCEPTED", reply: "تمت المعالجة", version: 0 });
  } finally { globalThis.fetch = original; clearSessionClientState(); }
});

const draft = { anonymous: true, typeCode: "DESIGN", title: "عنوان خاص", body: "نص خاص", uploadIds: [] };
const created = { id: "5195c8e1-2ec7-45c4-bfce-dc5022bb4d68", createdAt: "2026-10-07T12:00:00Z" };
function store() {
  const data = new Map();
  return { getItem: (key) => data.get(key) ?? null,
    setItem: (key, value) => { data.set(key, value); }, removeItem: (key) => { data.delete(key); } };
}
function locks() {
  const held = new Set();
  return { request: async (key, options, callback) => {
    if (held.has(key)) return callback(null);
    held.add(key);
    try { return await callback({ name: key }); } finally { held.delete(key); }
  } };
}
async function withComplaintFetch(fn, run) {
  clearSessionClientState(); const original = globalThis.fetch;
  globalThis.fetch = (path, init) => path === "/api/v1/auth/csrf"
    ? Promise.resolve(Response.json({ headerName: "X-CSRF-TOKEN", token: "retry-test" })) : fn(path, init);
  try { await run(); } finally { globalThis.fetch = original; clearSessionClientState(); }
}

test("lost complaint response blocks another POST after remount, across tabs and while files are consumed", async () => {
  const disk = store(), lockManager = locks(); let posts = 0;
  const request = { ...draft, uploadIds: [created.id] };
  await withComplaintFetch(async () => { posts++; throw new TypeError("lost after commit"); }, async () => {
    const guard = new ComplaintRetryGuard(disk, "owner-a", lockManager);
    await assert.rejects(guard.submit(request, () => {}), /قد تكون الشكوى وصلت/);
    assert.equal(guard.read().kind, "pending");
    const persisted = disk.getItem(guard.storageKey);
    assert.ok(!persisted.includes(request.title) && !persisted.includes(request.body)
      && !persisted.includes(request.uploadIds[0]));
    const remounted = new ComplaintRetryGuard(disk, "owner-a", lockManager);
    await assert.rejects(remounted.submit(request, () => {}), /قد تكون الشكوى وصلت/);
    assert.equal(posts, 1);
    assert.equal(new ComplaintRetryGuard(disk, "owner-b", lockManager).read().kind, "clear");
    const detail = { complaint: { ...draft, id: created.id }, body: draft.body,
      attachments: [{ id: created.id, name: "design.pdf", byteSize: 50 }] };
    assert.equal(await remounted.matches(detail), true);
    assert.equal(await remounted.matches({ ...detail, attachments: [] }), false);
    await assert.rejects(remounted.acknowledgeReceived({ ...detail, body: "other" },
      remounted.read().marker.id), /قد تكون/);
    await remounted.acknowledgeReceived(detail, remounted.read().marker.id);
    assert.equal(remounted.read().kind, "clear"); assert.equal(posts, 1);
  });
});

test("simultaneous tabs and repeated clicks dispatch only once", async () => {
  const disk = store(), lockManager = locks(); let resolve, posts = 0;
  const response = new Promise((done) => { resolve = done; });
  await withComplaintFetch(async () => { posts++; return response; }, async () => {
    const first = new ComplaintRetryGuard(disk, "owner-a", lockManager);
    const second = new ComplaintRetryGuard(disk, "owner-a", lockManager);
    const saving = first.submit(draft, () => {});
    while (posts === 0) await new Promise((done) => setTimeout(done, 1));
    await assert.rejects(second.submit(draft, () => {}), /تبويب آخر/);
    resolve(Response.json(created)); await saving;
    assert.equal(posts, 1); assert.equal(first.read().kind, "clear");
  });
});

test("known rejection releases the guard; successful fresh intent releases it too", async () => {
  for (const [status, code] of [[422, "COMPLAINT_INVALID"], [401, "SESSION_REVOKED"],
    [401, "SESSION_EXPIRED"], [403, "FORBIDDEN"]]) {
  const guard = new ComplaintRetryGuard(store(), "owner-a", locks()); let posts = 0;
  await withComplaintFetch(async () => ++posts === 1 ? Response.json({ code,
    message: "بيانات غير صالحة", fieldErrors: {}, requestId: "test" }, { status })
    : Response.json(created), async () => {
    await assert.rejects(guard.submit(draft, () => {}), (e) => e instanceof ApiError && e.status === status);
    assert.equal(guard.read().kind, "clear");
    await guard.submit(draft, () => {}); assert.equal(guard.read().kind, "clear"); assert.equal(posts, 2);
  });
  }
});

test("server error, gateway rejection and malformed success remain uncertain", async () => {
  for (const make of [() => Response.json({ code: "INTERNAL_ERROR", message: "خطأ" }, { status: 500 }),
    () => new Response("gateway", { status: 502 }), () => new Response("invalid json", { status: 201 }),
    () => Response.json({}), () => new Response("gateway", { status: 408 })]) {
    const guard = new ComplaintRetryGuard(store(), "owner-a", locks()); let posts = 0;
    await withComplaintFetch(async () => { posts++; return make(); }, async () => {
      await assert.rejects(guard.submit(draft, () => {}), /قد تكون الشكوى وصلت/);
      assert.equal(guard.read().kind, "pending");
      await assert.rejects(guard.submit(draft, () => {}), /قد تكون الشكوى وصلت/); assert.equal(posts, 1);
    });
  }
});

test("CSRF acquisition failure before dispatch permits a safe retry without a marker", async () => {
  clearSessionClientState(); const original = globalThis.fetch;
  const guard = new ComplaintRetryGuard(store(), "owner-a", locks()); let posts = 0;
  globalThis.fetch = async (path) => { assert.equal(path, "/api/v1/auth/csrf"); throw new TypeError("before POST"); };
  try { await assert.rejects(guard.submit(draft, () => {})); assert.equal(guard.read().kind, "clear"); }
  finally { globalThis.fetch = original; clearSessionClientState(); }
  await withComplaintFetch(async () => { posts++; return Response.json(created); }, async () => {
    await guard.submit(draft, () => {}); assert.equal(posts, 1);
  });
});

test("blocked, corrupt or unwritable storage and missing Web Locks fail before POST", async () => {
  const corrupt = store(); corrupt.setItem("rowad:complaint-attempt:v1:owner-a", "not-json");
  const unwritable = { ...store(), setItem: () => { throw new Error("quota"); } };
  for (const guard of [new ComplaintRetryGuard(undefined, "owner-a", locks()),
    new ComplaintRetryGuard(corrupt, "owner-a", locks()),
    new ComplaintRetryGuard(unwritable, "owner-a", locks()),
    new ComplaintRetryGuard(store(), "owner-a", undefined)]) {
    let posts = 0;
    await withComplaintFetch(async () => { posts++; return Response.json(created); }, async () => {
      await assert.rejects(guard.submit(draft, () => {}), /حماية تكرار/); assert.equal(posts, 0);
    });
  }
});

test("CSRF rejection refresh keeps one marker and clears it only after the accepted reply", async () => {
  const guard = new ComplaintRetryGuard(store(), "owner-a", locks()); let posts = 0;
  const ids = [];
  await withComplaintFetch(async () => {
    ids.push(guard.read().marker.id);
    return ++posts === 1 ? Response.json({ code: "CSRF_INVALID", message: "رمز غير صالح",
      fieldErrors: {}, requestId: "test" }, { status: 403 }) : Response.json(created);
  }, async () => {
    await guard.submit(draft, () => {});
    assert.equal(posts, 2); assert.equal(ids[0], ids[1]); assert.equal(guard.read().kind, "clear");
  });
});
