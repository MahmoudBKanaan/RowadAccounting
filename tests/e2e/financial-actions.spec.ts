import { expect, test, type BrowserContext } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

async function login(context: BrowserContext, origin: string, username: string) {
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
  const loginResponse = page.waitForResponse((response) =>
    response.url().endsWith("/api/v1/auth/login") && response.request().method() === "POST");
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  expect((await loginResponse).status()).toBe(200);
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  return page;
}

test("cashier and manager complete the financial order actions with same-key reconciliation", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const cashierContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const managerContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const employee = await login(employeeContext, service.origin, "e2e_employee");
    const cashier = await login(cashierContext, service.origin, "e2e_cashier");
    const manager = await login(managerContext, service.origin, "e2e_manager");
    const order = await employee.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf", { credentials: "same-origin" })).json();
      const response = await fetch("/api/v1/orders", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ customerName: "عميل إجراء مالي تجريبي",
          customerPhone: "0512345678",
          pricingMode: "CATALOG", discountPercent: 0, items: [{
            catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "1.000" }] }) });
      return response.json();
    });
    expect(order.grossTotal).toBe("115.00");

    await cashier.goto(`${service.origin}/orders/${order.id}`);
    await manager.goto(`${service.origin}/orders/${order.id}`);
    await expect(cashier.getByRole("button", { name: "تسجيل الدفعة", exact: true })).toBeVisible();
    await expect(manager.getByRole("button", { name: "تسجيل الدفعة", exact: true })).toHaveCount(0);
    await expect(cashier.getByRole("link", { name: "طباعة الفاتورة الضريبية" })).toHaveCount(0);
    await cashier.getByRole("button", { name: "تسجيل الدفعة", exact: true }).click();
    const paymentDialog = cashier.getByRole("dialog", { name: "تسجيل الدفعة" });
    await expect(paymentDialog).toContainText("115.00");
    await expect(paymentDialog).toContainText("خارج النظام");

    const keys: string[] = [];
    await cashier.route(`**/api/v1/orders/${order.id}/payment`, async (route) => {
      keys.push(route.request().headers()["idempotency-key"]);
      await route.abort("failed");
      await cashier.unroute(`**/api/v1/orders/${order.id}/payment`);
    });
    await paymentDialog.getByRole("button", { name: "نعم، سجل الدفعة" }).click();
    await expect(cashier.getByRole("button", {
      name: "التحقق من نتيجة الدفعة بالمفتاح نفسه" })).toBeVisible();
    cashier.on("request", (request) => {
      if (request.url().endsWith(`/api/v1/orders/${order.id}/payment`)) {
        keys.push(request.headers()["idempotency-key"]);
      }
    });
    await cashier.getByRole("button", { name: "التحقق من نتيجة الدفعة بالمفتاح نفسه" }).click();
    await expect(cashier.locator(".order-detail__facts .status-badge"))
      .toContainText("مدفوع");
    expect(keys).toHaveLength(2);
    expect(keys[1]).toBe(keys[0]);
    await expect(cashier.getByRole("button", { name: "تسجيل الدفعة", exact: true })).toHaveCount(0);
    const paid = await cashier.evaluate(async (id) =>
      (await (await fetch(`/api/v1/orders/${id}`, { credentials: "same-origin" })).json()), order.id);
    await expect(cashier.getByRole("region", { name: "الفاتورة والسداد" }))
      .toContainText(paid.payment.receiptNumber);
    const receiptId = paid.payment.receiptId as string;
    await cashier.route(`**/api/v1/receipts/${receiptId}/render`, async (route) => {
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({
        documentId: receiptId, documentType: "RECEIPT", number: paid.payment.receiptNumber,
        renderState: "READY", jobState: "SUCCEEDED", attempts: 1,
        maxAutomaticAttempts: 5, nextAttemptAt: null, message: "", canRetry: false }) });
    });
    await cashier.reload();
    await expect(cashier.getByRole("link", { name: "طباعة الفاتورة الضريبية" }))
      .toHaveAttribute("href", `/api/v1/receipts/${receiptId}/pdf`);

    await manager.reload();
    await expect(manager.getByRole("button", { name: "تأكيد الاسترداد", exact: true })).toBeVisible();
    await expect(cashier.getByRole("button", { name: "تأكيد الاسترداد", exact: true })).toHaveCount(0);
    await manager.getByRole("button", { name: "تأكيد الاسترداد", exact: true }).click();
    const refundDialog = manager.getByRole("dialog", { name: "تأكيد الاسترداد الكامل" });
    await expect(refundDialog).toContainText("115.00");
    await refundDialog.getByLabel("ملاحظة الاسترداد").fill("استرداد واجهة اختباري");
    await refundDialog.getByRole("button", { name: "نعم، أكد الاسترداد" }).click();
    await expect(manager.locator(".order-detail__facts .status-badge")).toContainText("مسترد");
    await expect(manager.getByText("استرداد واجهة اختباري", { exact: false })).toBeVisible();
    await expect(manager.getByRole("button", { name: "تأكيد الاسترداد", exact: true })).toHaveCount(0);
    await cashier.reload();
    await expect(cashier.locator(".order-detail__facts .status-badge")).toContainText("مسترد");
    await expect(cashier.getByRole("region", { name: "الفاتورة والسداد" }))
      .toContainText(paid.payment.receiptNumber);
  } finally {
    await Promise.all([employeeContext.close(), cashierContext.close(), managerContext.close()]);
    await service.close();
  }
});
