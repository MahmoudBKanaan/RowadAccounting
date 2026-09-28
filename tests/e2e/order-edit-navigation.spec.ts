import { expect, test } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("the edit action opens a saved order without a blank page", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const page = await context.newPage();
    const pageErrors: string[] = [];
    page.on("pageerror", (error) => pageErrors.push(error.message));
    await page.goto(service.origin);
    await page.getByLabel("اسم المستخدم").fill("e2e_employee");
    await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
    await page.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(page.locator(".topbar__identity strong")).toBeVisible();

    const created = await page.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const response = await fetch("/api/v1/orders", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ customerName: "اختبار تعديل الطلب", customerPhone: "0512345678",
          pricingMode: "CATALOG", discountPercent: 0, items: [{
            catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "1.000" }] }) });
      return { status: response.status, body: await response.json() };
    });
    expect(created.status).toBe(201);
    await page.route(`**/api/v1/orders/${created.body.id}`, async (route) => {
      const response = await route.fetch();
      const detail = await response.json();
      // Jackson serializes saved BigDecimal dimensions as JSON numbers.
      detail.lines[0] = { ...detail.lines[0], unit: "المتر المربع",
        quantity: "2.250", itemCount: 1, lengthCm: 150, widthCm: 150 };
      await route.fulfill({ response, contentType: "application/json",
        body: JSON.stringify(detail) });
    });
    await page.goto(`${service.origin}/orders/${created.body.id}`);
    await page.getByRole("link", { name: "تعديل الطلب" }).click();
    await expect.poll(async () => (await page.locator("#order-editor-title").count())
      + pageErrors.length).toBeGreaterThan(0);
    expect(pageErrors).toEqual([]);
    await expect(page.locator("#order-editor-title")).toContainText(created.body.number);
    await expect(page.getByLabel("اسم العميل")).toHaveValue("اختبار تعديل الطلب");
    await expect(page.locator(".order-lines__item")).toHaveCount(1);
    await expect(page.getByLabel("الطول بالسنتيمتر (cm)")).toHaveValue("150");
    await expect(page.getByLabel("العرض بالسنتيمتر (cm)")).toHaveValue("150");
  } finally {
    await context.close();
    await service.close();
  }
});
