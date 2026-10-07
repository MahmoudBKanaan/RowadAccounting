import { expect, test, type Locator, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

async function selectOrderItem(page: Page, line: Locator, name: string) {
  const category = await page.evaluate(async (itemName) => {
    const response = await fetch("/api/v1/catalog/items?page=0&size=100&status=active");
    const result = await response.json();
    return result.items.find((item: { nameAr: string }) => item.nameAr === itemName)?.categoryNameAr;
  }, name);
  expect(category).toBeTruthy();
  await line.getByRole("button", { name: /فئة البند/ }).click();
  await line.getByRole("option", { name: category, exact: true }).click();
  await line.getByRole("button", { name: /المنتج أو الخدمة/ }).click();
  await expect(line.getByRole("option", { name, exact: true })).toBeVisible();
  await line.getByRole("option", { name, exact: true }).click();
}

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
    await expect(page.getByLabel("نوع الفاتورة")).toHaveValue("CUSTOMER");
    await expect(page.getByLabel("نوع الفاتورة").locator('option[value=""]')).toHaveCount(0);
    await page.getByLabel("اسم العميل").fill("عميل واجهة الاختبار");
    await page.getByLabel("جوال العميل").fill("٠٥١٢٣٤٥٦٧٨");
    const first = page.locator(".order-lines__item").first();
    await selectOrderItem(page, first, "صنف معاينة اختبار");
    await first.getByLabel("عدد الوحدات").fill("2");
    await first.getByLabel("تفاصيل هذا البند").fill("ملاحظة أولى");
    await page.getByRole("button", { name: "إضافة بند" }).click();
    const second = page.locator(".order-lines__item").nth(1);
    await selectOrderItem(page, second, "خدمة تصميم اختبار");
    await second.getByLabel("عدد الوحدات").fill("1");
    await expect(page.getByRole("combobox", { name: "طريقة التسعير", exact: true }))
      .toHaveCount(0);
    await first.getByLabel("تسعير البند 1").selectOption("MANUAL");
    await expect(first.getByLabel(/السعر اليدوي الشامل/)).toHaveValue("");
    await expect(second.getByLabel("تسعير البند 2")).toHaveValue("CATALOG");
    await expect(first.getByLabel("خصم البند 1")).toBeDisabled();
    await first.getByLabel("تسعير البند 1").selectOption("CATALOG");
    await first.getByLabel("خصم البند 1").selectOption("DISCOUNT_10");
    await expect(second.getByLabel("خصم البند 2")).toHaveValue("NONE");
    await first.getByLabel("عدد الوحدات").fill("100001");
    await expect(page.locator(".price-summary").getByText("أكمل البنود", { exact: false })).toBeVisible();
    await expect(page.getByLabel("اسم العميل")).toHaveValue("عميل واجهة الاختبار");
    await first.getByLabel("عدد الوحدات").fill("2");
    await expect(page.locator(".price-summary").getByText("253.00")).toBeVisible();
    await page.getByRole("button", { name: "إنشاء الطلب" }).click();
    await expect(page).toHaveURL(/\/orders\/[0-9a-f-]{36}$/);
    const detail = await page.evaluate(async () =>
      (await fetch(`/api/v1${location.pathname}`, { credentials: "same-origin" })).json());
    expect(detail.number).toMatch(/^[0-9]{8}$/);
    expect(detail.grossTotal).toBe("253.00");
    expect(detail.lines).toHaveLength(2);
    expect(detail.customerPhone).toBe("0512345678");
    expect(detail.billingType).toBe("CUSTOMER");
    expect(detail.buyerVatNumber).toBeNull();
    await expect(page.locator("#order-detail-title")).toContainText(detail.number);
    await expect(page.getByText("253.00", { exact: false }).first()).toBeVisible();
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
    await page.locator(".order-lines__item").first().getByLabel("عدد الوحدات").fill("1");
    await expect(page.locator(".price-summary").getByText("149.50")).toBeVisible();
    await page.getByRole("button", { name: "حفظ التعديلات" }).click();
    await expect(page).toHaveURL(/\/orders\/[0-9a-f-]{36}$/);
    const updated = await page.evaluate(async () =>
      (await fetch(`/api/v1${location.pathname}`, { credentials: "same-origin" })).json());
    expect(updated.id).toBe(detail.id);
    expect(updated.number).toBe(detail.number);
    expect(updated.customerName).toBe("عميل واجهة معدل");
    expect(updated.grossTotal).toBe("149.50");
    expect(updated.lines).toHaveLength(2);
    await expect(page.locator("#order-detail-title")).toContainText(updated.number);
    await page.goto(`${service.origin}/orders/new`);
    await page.getByLabel("اسم العميل").fill("عميل سعر يدوي");
    await page.getByLabel("جوال العميل").fill("0512345678");
    await selectOrderItem(page, page.locator(".order-lines__item").first(), "صنف معاينة اختبار");
    await page.getByLabel("تسعير البند 1").selectOption("MANUAL");
    await page.getByLabel(/السعر اليدوي الشامل/).fill("80.00");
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
    expect(manual.customerName).toBe("عميل سعر يدوي");
    expect(manual.customerPhone).toBe("0512345678");
    expect(manual.lines[0].appliedUnitGross).toBe("80.00");
    expect(manual.lines[0].catalogUnitGross).toBe("115.00");
  } finally {
    await context.close();
    await service.close();
  }
});

test("item and order discounts apply the larger percentage once per item", async ({ browser }) => {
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
    await page.getByLabel("اسم العميل").fill("عميل الخصومات");
    await page.getByLabel("جوال العميل").fill("0512345678");
    const first = page.locator(".order-lines__item").first();
    await selectOrderItem(page, first, "صنف معاينة اختبار");
    await first.getByLabel("عدد الوحدات").fill("2");
    await first.getByLabel("خصم البند 1").selectOption("DISCOUNT_10");
    await page.getByRole("button", { name: "إضافة بند" }).click();
    const second = page.locator(".order-lines__item").nth(1);
    await selectOrderItem(page, second, "خدمة تصميم اختبار");
    await expect(second.getByLabel("خصم البند 2")).toHaveValue("NONE");
    await page.setViewportSize({ width: 1600, height: 900 });
    const layout = await first.evaluate((card) => {
      const rows = ["identity", "configuration", "options"].map((part) =>
        card.querySelector(`.order-lines__row--${part}`)!.getBoundingClientRect());
      const controls = Array.from(card.querySelectorAll(
        ".order-lines__row--identity > *, .order-lines__row--configuration > *"));
      return { rowTops: rows.map((row) => Math.round(row.top)),
        firstRow: controls.slice(0, 4).map((field) => Math.round(field.getBoundingClientRect().x)),
        secondRow: controls.slice(4, 8).map((field) => Math.round(field.getBoundingClientRect().x)),
        visibleLabels: Array.from(card.querySelectorAll(
          ".field__label, .order-catalog-select__label")).filter((label) =>
          getComputedStyle(label).clipPath !== "inset(50%)").length };
    });
    expect(layout.rowTops[0]).toBeLessThan(layout.rowTops[1]);
    expect(layout.rowTops[1]).toBeLessThan(layout.rowTops[2]);
    expect(layout.firstRow).toEqual([...layout.firstRow].sort((a, b) => b - a));
    expect(layout.secondRow).toEqual([...layout.secondRow].sort((a, b) => b - a));
    expect(layout.visibleLabels).toBe(0);
    await expect(first.locator(".order-lines__metadata")).toHaveCount(0);
    await page.getByLabel("خصم لجميع البنود").selectOption("5");
    await expect(first.getByLabel("خصم البند 1")).toHaveValue("DISCOUNT_10");
    await expect(second.getByLabel("خصم البند 2")).toHaveValue("NONE");
    await expect(page.locator(".price-summary").getByText("250.70")).toBeVisible();
    await page.getByRole("button", { name: "إنشاء الطلب" }).click();
    await expect(page).toHaveURL(/\/orders\/[0-9a-f-]{36}$/);
    const detail = await page.evaluate(async () =>
      (await fetch(`/api/v1${location.pathname}`, { credentials: "same-origin" })).json());
    expect(detail.totalBeforeDiscount).toBe("276.00");
    expect(detail.discountAmount).toBe("25.30");
    expect(detail.grossTotal).toBe("250.70");
    expect(detail.discountPercent).toBe(5);
    expect(detail.lines[0].lineDiscountPercent).toBe(10);
    expect(detail.lines[0].discountAmount).toBe("23.00");
    expect(detail.lines[1].lineDiscountPercent).toBe(0);
    expect(detail.lines[1].discountAmount).toBe("2.30");
    await page.getByRole("link", { name: "تعديل الطلب" }).click();
    await expect(page.getByLabel("خصم لجميع البنود")).toHaveValue("5");
    await expect(page.locator(".order-lines__item").first()
      .getByLabel("خصم البند 1")).toHaveValue("DISCOUNT_10");
  } finally {
    await context.close();
    await service.close();
  }
});
