import assert from "node:assert/strict";
import test from "node:test";
import { clearSessionClientState } from "../src/shared/api/client.ts";
import { decideOrderReview } from "../src/features/orders/reviewApi.ts";

test("review decisions send the review revision and the written investigation reason", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (path, init) => {
    calls.push({ path, init });
    if (path === "/api/v1/auth/csrf") return Response.json(
      { headerName: "X-CSRF-TOKEN", token: "review-test-token" });
    return Response.json({ order: { reviewVersion: 8, version: 15,
      reviewStatus: "INVESTIGATING" }, manualLines: [], history: [] });
  };
  try {
    const result = await decideOrderReview("review-order", 7, "INVESTIGATE", "  تحقق من السعر  ");
    assert.equal(result.order.reviewVersion, 8);
    const decision = calls.find((call) => String(call.path).endsWith("/decision"));
    assert.equal(decision.init.headers.get("If-Match"), '"7"');
    assert.equal(decision.init.headers.get("X-CSRF-TOKEN"), "review-test-token");
    assert.deepEqual(JSON.parse(decision.init.body),
      { action: "INVESTIGATE", note: "تحقق من السعر" });
  } finally { globalThis.fetch = original; clearSessionClientState(); }
});
