import { expect, test } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("preview shows only confirmed server money, rejects invented totals and enforces grants", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const employee = await browser.newContext({ ignoreHTTPSErrors: true });
  const technician = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const page = await employee.newPage();
    await page.goto(service.origin);
    await page.getByLabel("اسم المستخدم").fill("e2e_employee");
    await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
    await page.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(page.locator(".topbar__identity strong")).toBeVisible();
    await page.goto(`${service.origin}/orders/preview`);
    await page.getByLabel("المنتج أو الخدمة").selectOption({ label: "صنف معاينة اختبار" });
    await page.getByLabel("الكمية").fill("2.000");
    await page.getByLabel("الخصم").selectOption("10");
    const summary = page.locator(".price-summary");
    await expect(summary.getByText("207.00 ر.س").first()).toBeVisible();
    await expect(summary.getByText("180.00 ر.س")).toBeVisible();
    await expect(summary.getByText("27.00 ر.س")).toBeVisible();
    await expect(summary.getByText("23.00 ر.س")).toBeVisible();
    await expect(summary.getByText("معاينة مؤكدة من الخادم؛ ليست طلباً محفوظاً.")).toBeVisible();
    await page.getByLabel("طريقة التسعير").selectOption("MANUAL");
    await expect(summary.getByText("207.00 ر.س")).toHaveCount(0);
    await page.getByLabel("سعر الوحدة اليدوي الشامل للضريبة (ر.س)").fill("80.00");
    await page.getByLabel("الكمية").fill("1.000");
    await expect(summary.getByText("80.00 ر.س").first()).toBeVisible();
    await expect(summary.getByText("69.57 ر.س")).toBeVisible();
    await expect(summary.getByText("10.43 ر.س")).toBeVisible();
    await page.getByLabel("سعر الوحدة اليدوي الشامل للضريبة (ر.س)").fill("1000000.01");
    await expect(summary.getByText("80.00 ر.س")).toHaveCount(0);
    await expect(summary.getByRole("alert")).toBeVisible();

    const direct = await page.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const item = { catalogItemId: "00000000-0000-4000-8700-000000000001",
        catalogVersion: 0, quantity: "2.000" };
      const body = { pricingMode: "CATALOG", discountPercent: 10, items: [item] };
      const send = (payload: object, csrf = token) => fetch("/api/v1/orders/preview", {
        method: "POST", credentials: "same-origin",
        headers: { "Content-Type": "application/json", ...(csrf ? { "X-CSRF-TOKEN": csrf } : {}) },
        body: JSON.stringify(payload),
      });
      const invented = await send({ ...body, grossTotal: "0.01", createdBy: "attacker" });
      const noCsrf = await send(body, "");
      const stale = await send({ ...body, items: [{ ...item, catalogVersion: 99 }] });
      return { invented: invented.status, noCsrf: noCsrf.status,
        stale: stale.status, staleBody: await stale.json() };
    });
    expect(direct.invented).toBe(400);
    expect(direct.noCsrf).toBe(403);
    expect(direct.stale).toBe(409);
    expect(direct.staleBody.code).toBe("CATALOG_PRICE_CHANGED");

    const techPage = await technician.newPage();
    await techPage.goto(service.origin);
    await techPage.getByLabel("اسم المستخدم").fill("e2e_technician");
    await techPage.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
    await techPage.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(techPage.locator(".topbar__identity strong")).toBeVisible();
    const forbidden = await techPage.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      return (await fetch("/api/v1/orders/preview", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token }, body: JSON.stringify({ pricingMode: "CATALOG",
          discountPercent: 0, items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "1.000" }] }) })).status;
    });
    expect(forbidden).toBe(403);
  } finally {
    await Promise.all([employee.close(), technician.close()]);
    await service.close();
  }
});
