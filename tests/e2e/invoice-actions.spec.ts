import { expect, test } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("invoice issue confirms saved totals, reconciles a lost response, and keeps print read-only", async ({ browser }) => {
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

    const created = await page.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const response = await fetch("/api/v1/orders", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ customerName: "اختبار إصدار الفاتورة", pricingMode: "CATALOG",
          discountPercent: 10, items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "2.000" }] }) });
      return { status: response.status, body: await response.json() };
    });
    expect(created.status).toBe(201);
    const orderId = created.body.id as string;
    await page.goto(`${service.origin}/orders/${orderId}`);
    await expect(page.getByRole("link", { name: "طباعة الفاتورة" })).toHaveCount(0);
    await page.getByRole("button", { name: "إصدار الفاتورة", exact: true }).click();
    const dialog = page.getByRole("dialog", { name: "تأكيد إصدار الفاتورة" });
    await expect(dialog).toContainText("إصدار الفاتورة سيقفل بيانات الطلب نهائياً. هل تريد المتابعة؟");
    await expect(dialog).toContainText("207.00");
    await expect(dialog).toContainText("180.00");
    await expect(dialog).toContainText("27.00");

    let firstKey = "";
    let posts = 0;
    await page.route(`**/api/v1/orders/${orderId}/invoice`, async (route) => {
      posts += 1;
      const key = route.request().headers()["idempotency-key"];
      if (posts === 1) firstKey = key;
      else expect(key).toBe(firstKey);
      const response = await route.fetch();
      expect(response.status()).toBe(201);
      if (posts === 1) await route.abort("failed");
      else await route.fulfill({ response });
    });
    await dialog.getByRole("button", { name: "نعم، أصدر الفاتورة" }).click();
    await expect(page.getByRole("button", { name: "التحقق من نتيجة الإصدار بالمفتاح نفسه" }))
      .toBeVisible();
    await expect(page.locator(".order-detail__facts")).toContainText("صدرت الفاتورة");
    await expect(page.getByRole("link", { name: "تعديل الطلب" })).toHaveCount(0);
    await expect(page.getByRole("button", { name: "حذف الطلب نهائياً" })).toHaveCount(0);
    await page.getByRole("button", { name: "التحقق من نتيجة الإصدار بالمفتاح نفسه" }).click();
    await expect(page.getByText("صدرت الفاتورة، وأصبحت بيانات الطلب مقفلة.",
      { exact: false })).toBeVisible();
    expect(posts).toBe(2);
    expect(firstKey).toMatch(/^[0-9a-f-]{36}$/);

    const before = await page.evaluate(async (id) =>
      (await fetch(`/api/v1/orders/${id}`, { credentials: "same-origin" })).json(), orderId);
    expect(before.invoice).not.toBeNull();
    expect(before.payment).toBeNull();
    const invoiceId = before.invoice.id as string;
    await page.route(`**/api/v1/invoices/${invoiceId}/render`, async (route) => {
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({
        documentId: invoiceId, documentType: "INVOICE", number: before.invoice.number,
        renderState: "READY", jobState: "SUCCEEDED", attempts: 1,
        maxAutomaticAttempts: 5, nextAttemptAt: null, message: "", canRetry: false }) });
    });
    await page.reload();
    const print = page.getByRole("link", { name: "طباعة الفاتورة" });
    await expect(print).toHaveAttribute("href", `/api/v1/invoices/${invoiceId}/pdf`);
    await expect(print).toHaveAttribute("target", "_blank");
    await page.evaluate(async (id) => {
      await fetch(`/api/v1/invoices/${id}/pdf`, { credentials: "same-origin" });
      await fetch(`/api/v1/invoices/${id}/pdf`, { credentials: "same-origin" });
    }, invoiceId);
    const after = await page.evaluate(async (id) =>
      (await fetch(`/api/v1/orders/${id}`, { credentials: "same-origin" })).json(), orderId);
    expect(after.invoice.id).toBe(invoiceId);
    expect(after.invoice.number).toBe(before.invoice.number);
    expect(after.status).toBe(before.status);
    expect(after.grossTotal).toBe(before.grossTotal);
    expect(after.version).toBe(before.version);
    expect(after.payment).toBeNull();
  } finally {
    await context.close();
    await service.close();
  }
});
