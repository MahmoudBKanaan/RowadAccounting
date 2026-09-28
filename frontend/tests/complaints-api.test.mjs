import assert from "node:assert/strict";
import test from "node:test";
import { clearSessionClientState } from "../src/shared/api/client.ts";
import { complaintList, decideComplaint, myComplaints } from
  "../src/features/complaints/complaintsApi.ts";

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
