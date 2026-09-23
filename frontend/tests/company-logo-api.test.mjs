import assert from "node:assert/strict";
import test from "node:test";
import { clearSessionClientState } from "../src/shared/api/client.ts";
import { getActiveLogo, getCompanySettings, updateCompanySettings, uploadApprovedLogo } from
  "../src/features/company/companyApi.ts";

test("company logo API keeps raw PNG bytes local, versioned and authenticated", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  const calls = [];
  const png = new Uint8Array([137, 80, 78, 71]);
  globalThis.fetch = async (path, init) => {
    calls.push({ path, init });
    if (path === "/api/v1/auth/csrf") return Response.json(
      { headerName: "X-CSRF-TOKEN", token: "logo-test-csrf" });
    if (path === "/api/v1/admin/company") return Response.json({
      legalName: "شركة اختبار", version: 4, logoAssetId: "test-id", logoVersion: 1,
    });
    if (String(path).startsWith("/api/v1/admin/brand-assets?")) return Response.json({
      id: "test-id", variant: "FULL_COLOR", version: 1, companySettingsVersion: 5,
    }, { status: 201 });
    return new Response(png, { status: 200, headers: { "Content-Type": "image/png" } });
  };
  try {
    assert.equal((await getCompanySettings()).version, 4);
    const file = new File([png], "شعار.png", { type: "image/png" });
    assert.equal((await uploadApprovedLogo(file, "FULL_COLOR", 4)).companySettingsVersion, 5);
    assert.equal((await getActiveLogo("test-id")).type, "image/png");
    const upload = calls.find((call) => String(call.path).startsWith(
      "/api/v1/admin/brand-assets?"));
    assert.equal(upload.init.method, "POST");
    assert.equal(upload.init.headers.get("If-Match"), '"4"');
    assert.equal(upload.init.headers.get("Content-Type"), "image/png");
    assert.equal(upload.init.headers.get("X-CSRF-TOKEN"), "logo-test-csrf");
    assert.equal(upload.init.body, file);
    assert.equal(new URL(upload.path, "http://local.test").searchParams.get("filename"), "شعار.png");
    assert.equal(calls.at(-1).init.credentials, "same-origin");
  } finally { globalThis.fetch = original; clearSessionClientState(); }
});

test("company settings update sends only editable fields with CSRF and If-Match", async () => {
  clearSessionClientState();
  const original = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (path, init) => {
    calls.push({ path, init });
    if (path === "/api/v1/auth/csrf") return Response.json(
      { headerName: "X-CSRF-TOKEN", token: "company-test-csrf" });
    return Response.json({ version: 8, legalName: "شركة اختبار فقط" });
  };
  try {
    const input = { legalName: "شركة اختبار فقط", commercialRegistration: "1009047542",
      vatRegistration: "312329387200003", address: "عنوان اختبار فقط",
      phone: null, email: null, website: null };
    assert.equal((await updateCompanySettings(input, 7)).version, 8);
    const update = calls.find((call) => call.init?.method === "PUT");
    assert.equal(update.path, "/api/v1/admin/company");
    assert.equal(update.init.headers.get("If-Match"), '"7"');
    assert.equal(update.init.headers.get("X-CSRF-TOKEN"), "company-test-csrf");
    assert.deepEqual(JSON.parse(update.init.body), input);
    assert.equal(update.init.credentials, "same-origin");
  } finally { globalThis.fetch = original; clearSessionClientState(); }
});
