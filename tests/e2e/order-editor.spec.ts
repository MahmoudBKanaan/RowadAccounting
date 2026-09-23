import { expect, test } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("Arabic editor creates and edits a real two-line order with saved totals", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const page = await context.newPage();
    await page.goto(service.origin);
    await page.getByLabel("اسم المستخدم").fill("e2e_employee");
    await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
    await page.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(page.locator(".topbar__identity strong")).toBeVisible();
    await page.goto(`${service.origin}/orders/new`);
    await page.getByLabel("اسم العميل").fill("عميل واجهة الاختبار");
    await page.getByLabel("جوال العميل").fill("٠٥١٢٣٤٥٦٧٨");
    await page.getByLabel("الرقم الضريبي للمشتري").fill("١٢٣٤٥");
    await page.getByLabel("عنوان المشتري").fill("الرياض - اختبار");
    const first = page.locator(".order-lines__item").first();
    await first.getByLabel("المنتج أو الخدمة").selectOption({ label: "صنف معاينة اختبار — قطعة" });
    await first.getByLabel("الكمية").fill("2.000");
    await first.getByLabel("ملاحظة البند").fill("ملاحظة أولى");
    await page.getByRole("button", { name: "إضافة بند" }).click();
    const second = page.locator(".order-lines__item").nth(1);
    await second.getByLabel("المنتج أو الخدمة").selectOption({ label: "خدمة تصميم اختبار — خدمة" });
    await second.getByLabel("الكمية").fill("1.000");
    await page.getByLabel("الخصم").selectOption("10");
    await page.getByLabel("طريقة التسعير").selectOption("MANUAL");
    await expect(page.getByLabel("الخصم")).toHaveCount(0);
    await expect(first.getByLabel("سعر الوحدة اليدوي الشامل للضريبة (ر.س)")).toHaveValue("");
    await page.getByLabel("طريقة التسعير").selectOption("CATALOG");
    await expect(page.getByLabel("الخصم")).toHaveValue("0");
    await page.getByLabel("الخصم").selectOption("10");
    await first.getByLabel("الكمية").fill("100000.001");
    await expect(page.locator(".price-summary").getByRole("alert")).toBeVisible();
    await expect(page.getByLabel("اسم العميل")).toHaveValue("عميل واجهة الاختبار");
    await first.getByLabel("الكمية").fill("2.000");
    await expect(page.locator(".price-summary").getByText("248.40")).toBeVisible();
    await page.getByRole("button", { name: "إنشاء الطلب" }).click();
    await expect(page).toHaveURL(/\/orders\/[0-9a-f-]{36}$/);
    const detail = await page.evaluate(async () =>
      (await fetch(`/api/v1${location.pathname}`, { credentials: "same-origin" })).json());
    expect(detail.number).toMatch(/^[0-9]{8}$/);
    expect(detail.grossTotal).toBe("248.40");
    expect(detail.lines).toHaveLength(2);
    expect(detail.customerPhone).toBe("0512345678");
    expect(detail.buyerVatNumber).toBe("١٢٣٤٥");
    await expect(page.locator("#order-detail-title")).toContainText(detail.number);
    await expect(page.getByText("248.40", { exact: false }).first()).toBeVisible();
    const editPreview = await page.evaluate(async (saved) => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const response = await fetch("/api/v1/orders/preview", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token }, body: JSON.stringify({ orderId: saved.id,
          orderVersion: saved.version, pricingMode: "CATALOG", discountPercent: 10,
          items: saved.lines.map((line: { id: string; catalogItemId: string;
            quantity: string }) => ({ savedLineId: line.id,
            catalogItemId: line.catalogItemId, quantity: line.quantity })) }) });
      const body = await response.json();
      const after = await (await fetch(`/api/v1/orders/${saved.id}`)).json();
      return { status: response.status, body, afterVersion: after.version };
    }, detail);
    expect(editPreview.status).toBe(200);
    expect(editPreview.body.grossTotal).toBe("248.40");
    expect(editPreview.afterVersion).toBe(detail.version);
    const manager = await browser.newContext({ ignoreHTTPSErrors: true });
    try {
      const managerPage = await manager.newPage();
      await managerPage.goto(service.origin);
      await managerPage.getByLabel("اسم المستخدم").fill("e2e_manager");
      await managerPage.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
      await managerPage.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(managerPage.locator(".topbar__identity strong")).toBeVisible();
      const denied = await managerPage.evaluate(async (saved) => {
        const { token } = await (await fetch("/api/v1/auth/csrf",
          { credentials: "same-origin" })).json();
        return (await fetch("/api/v1/orders/preview", { method: "POST",
          credentials: "same-origin", headers: { "Content-Type": "application/json",
            "X-CSRF-TOKEN": token }, body: JSON.stringify({ orderId: saved.id,
            orderVersion: saved.version, pricingMode: "CATALOG", discountPercent: 0,
            items: saved.lines.map((line: { id: string; catalogItemId: string;
              quantity: string }) => ({ savedLineId: line.id,
              catalogItemId: line.catalogItemId, quantity: line.quantity })) }) })).status;
      }, detail);
      expect(denied).toBe(403);
    } finally { await manager.close(); }
    await page.getByRole("link", { name: "تعديل الطلب" }).click();
    await expect(page.locator("#order-editor-title")).toContainText(detail.number);
    await page.getByLabel("اسم العميل").fill("عميل واجهة معدل");
    await page.locator(".order-lines__item").first().getByLabel("الكمية").fill("1.000");
    await expect(page.locator(".price-summary").getByText("144.90")).toBeVisible();
    await page.getByRole("button", { name: "حفظ التعديلات" }).click();
    await expect(page).toHaveURL(/\/orders\/[0-9a-f-]{36}$/);
    const updated = await page.evaluate(async () =>
      (await fetch(`/api/v1${location.pathname}`, { credentials: "same-origin" })).json());
    expect(updated.id).toBe(detail.id);
    expect(updated.number).toBe(detail.number);
    expect(updated.customerName).toBe("عميل واجهة معدل");
    expect(updated.grossTotal).toBe("144.90");
    expect(updated.lines).toHaveLength(2);
    await expect(page.locator("#order-detail-title")).toContainText(updated.number);
    await page.goto(`${service.origin}/orders/new`);
    await page.locator(".order-lines__item").first().getByLabel("المنتج أو الخدمة")
      .selectOption({ label: "صنف معاينة اختبار — قطعة" });
    await page.getByLabel("طريقة التسعير").selectOption("MANUAL");
    await page.getByLabel("سعر الوحدة اليدوي الشامل للضريبة (ر.س)").fill("80.00");
    await expect(page.locator(".price-summary").getByText("80.00").first()).toBeVisible();
    await page.getByRole("button", { name: "إنشاء الطلب" }).click();
    await expect(page).toHaveURL(/\/orders\/[0-9a-f-]{36}$/);
    const manual = await page.evaluate(async () =>
      (await fetch(`/api/v1${location.pathname}`, { credentials: "same-origin" })).json());
    expect(manual.id).not.toBe(detail.id);
    expect(manual.grossTotal).toBe("80.00");
    expect(manual.netAmount).toBe("69.57");
    expect(manual.vatAmount).toBe("10.43");
    expect(manual.discountPercent).toBe(0);
    expect(manual.lines[0].appliedUnitGross).toBe("80.00");
    expect(manual.lines[0].catalogUnitGross).toBe("115.00");
  } finally {
    await context.close();
    await service.close();
  }
});
