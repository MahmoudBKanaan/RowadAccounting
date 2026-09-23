import assert from "node:assert/strict";
import test from "node:test";
import { clearSessionClientState } from "../src/shared/api/client.ts";
import { fetchOrderPreview } from "../src/features/orders/previewApi.ts";

test("order preview sends only selection inputs and preserves the abort signal", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (path, init) => {
    calls.push({ path, init });
    if (path === "/api/v1/auth/csrf") return Response.json(
      { headerName: "X-CSRF-TOKEN", token: "preview-test-csrf" });
    return Response.json({ pricingMode: "CATALOG", discountPercent: 10,
      lines: [], totalBeforeDiscount: "230.00", discountAmount: "23.00",
      netAmount: "180.00", vatAmount: "27.00", grossTotal: "207.00" });
  };
  try {
    const controller = new AbortController();
    const input = { pricingMode: "CATALOG", discountPercent: 10, items: [{
      catalogItemId: "test-item-id", catalogVersion: 4, quantity: "2.000" }] };
    const result = await fetchOrderPreview(input, controller.signal);
    assert.equal(result.grossTotal, "207.00");
    assert.equal(result.netAmount, "180.00");
    const request = calls.find((call) => call.path === "/api/v1/orders/preview");
    assert.equal(request.init.method, "POST");
    assert.equal(request.init.signal, controller.signal);
    assert.equal(request.init.headers.get("X-CSRF-TOKEN"), "preview-test-csrf");
    assert.equal(request.init.headers.get("X-Rowad-Activity"), "background");
    assert.deepEqual(JSON.parse(request.init.body), input);
    assert.equal(request.init.credentials, "same-origin");
    assert.equal(request.init.cache, "no-store");
  } finally { globalThis.fetch = original; clearSessionClientState(); }
});
