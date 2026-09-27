import { expect, test } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("real HTTPS draft update needs creator, CSRF and current version", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const contexts = await Promise.all(["e2e_employee", "e2e_manager"].map(() =>
    browser.newContext({ ignoreHTTPSErrors: true })));
  try {
    for (const [index, username] of ["e2e_employee", "e2e_manager"].entries()) {
      const page = await contexts[index].newPage();
      await page.goto(service.origin);
      await page.getByLabel("اسم المستخدم").fill(username);
      await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.locator(".topbar__identity strong")).toBeVisible();
    }
    const employee = contexts[0].pages()[0];
    const result = await employee.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const created = await fetch("/api/v1/orders", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ customerName: "عميل أصلي", customerPhone: "0512345678",
          pricingMode: "CATALOG", discountPercent: 0,
          items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "1.000" }] }) });
      const order = await created.json();
      const detail = await (await fetch(`/api/v1/orders/${order.id}`)).json();
      const body = { customerName: "عميل معدل", customerPhone: "0512345678", pricingMode: "CATALOG",
        discountPercent: 0, items: [{ savedLineId: detail.lines[0].id,
          catalogItemId: detail.lines[0].catalogItemId, quantity: "2.000",
          note: "ملاحظة جديدة", refreshCatalog: false }] };
      const send = (payload: object, version?: string, csrf = token) =>
        fetch(`/api/v1/orders/${order.id}`, { method: "PUT", credentials: "same-origin",
          headers: { "Content-Type": "application/json", ...(csrf ? { "X-CSRF-TOKEN": csrf } : {}),
            ...(version ? { "If-Match": version } : {}) }, body: JSON.stringify(payload) });
      const updated = await send(body, '"0"');
      const updatedBody = await updated.json();
      const stale = await send(body, '"0"');
      const missingVersion = await send(body);
      const missingCsrf = await send(body, '"1"', "");
      const forbiddenField = await send({ ...body, status: "PAID", grossTotal: "0.01" }, '"1"');
      const saved = await (await fetch(`/api/v1/orders/${order.id}`)).json();
      return { id: order.id, lineId: detail.lines[0].id,
        catalogItemId: detail.lines[0].catalogItemId,
        updatedStatus: updated.status, updatedBody,
        staleStatus: stale.status, missingVersionStatus: missingVersion.status,
        missingCsrfStatus: missingCsrf.status, forbiddenFieldStatus: forbiddenField.status,
        saved };
    });
    expect(result.updatedStatus).toBe(200);
    expect(result.updatedBody.version).toBe(1);
    expect(result.updatedBody.grossTotal).toBe("230.00");
    expect(result.saved.lines[0].id).toBeTruthy();
    expect(result.saved.customerName).toBe("عميل معدل");
    expect(result.saved.lines[0].note).toBe("ملاحظة جديدة");
    expect(result.staleStatus).toBe(409);
    expect(result.missingVersionStatus).toBe(400);
    expect(result.missingCsrfStatus).toBe(403);
    expect(result.forbiddenFieldStatus).toBe(400);
    const managerStatus = await contexts[1].pages()[0].evaluate(async ({ id, lineId,
      catalogItemId }) => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      return (await fetch(`/api/v1/orders/${id}`, { method: "PUT",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "If-Match": '"1"' },
        body: JSON.stringify({ customerName: "تعديل مدير مرفوض", customerPhone: "0512345678",
          pricingMode: "CATALOG", discountPercent: 0,
          items: [{ savedLineId: lineId, catalogItemId, quantity: "1.000",
            refreshCatalog: false }] }) })).status;
    }, { id: result.id, lineId: result.lineId, catalogItemId: result.catalogItemId });
    expect(managerStatus).toBe(403);
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await service.close();
  }
});
