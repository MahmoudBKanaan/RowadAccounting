import assert from "node:assert/strict";
import test from "node:test";
import { clearSessionClientState } from "../src/shared/api/client.ts";
import { listAudit } from "../src/features/audit/auditApi.ts";

test("audit filters send bounded server query with Riyadh day boundaries and no mutation", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (path, init) => {
    calls.push({ path, init });
    return Response.json({ items: [], page: 0, size: 25, totalElements: 0 });
  };
  try {
    await listAudit({ page: 2, size: 25, search: "  orders ", actorId: "user-id",
      method: "POST", outcome: "DENIED", from: "2026-09-01", to: "2026-09-30" });
    const url = new URL(calls[0].path, "https://example.test");
    assert.equal(url.pathname, "/api/v1/admin/audit");
    assert.deepEqual(Object.fromEntries(url.searchParams), {
      page: "2", size: "25", search: "orders", actorId: "user-id", method: "POST",
      outcome: "DENIED", from: "2026-08-31T21:00:00.000Z",
      to: "2026-09-30T21:00:00.000Z",
    });
    assert.equal(calls[0].init.method, "GET");
    assert.equal(calls[0].init.headers.get("X-Rowad-Activity"), "background");
  } finally { globalThis.fetch = original; clearSessionClientState(); }
});
