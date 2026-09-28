import { expect, test, type BrowserContext } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

async function login(context: BrowserContext, origin: string, username: string) {
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  return page;
}

test("order-list printing, payment, and refund stay on the list", async ({ browser }) => {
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
    const created = await employee.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const response = await fetch("/api/v1/orders", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ customerName: "طباعة وسداد من القائمة", customerPhone: "0512345678",
          pricingMode: "CATALOG", discountPercent: 0, items: [{
            catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "1.000" }] }) });
      return { status: response.status, body: await response.json(), token };
    });
    expect(created.status).toBe(201);
    const orderId = created.body.id as string;
    const number = created.body.number as string;
    const listUrl = `${service.origin}/orders?search=${number}`;
    await employee.goto(listUrl);
    const employeeActions = employee.getByRole("group", { name: `إجراءات الطلب ${number}` });
    await expect(employeeActions.getByRole("button", { name: "تأكيد السداد" })).toHaveCount(0);
    await employeeActions.getByRole("button", { name: "طباعة عرض السعر" }).click();
    await expect(employee).toHaveURL(listUrl);
    const quotationDialog = employee.getByRole("dialog", { name: "طباعة مستند الطلب" });
    const quotationLink = quotationDialog.getByRole("link", { name: "طباعة عرض السعر" });
    await expect(quotationLink)
      .toHaveAttribute("href", `/api/v1/orders/${orderId}/quotation/pdf`);
    await expect(quotationLink).toHaveCSS("border-radius", "24px");
    await expect(quotationLink).not.toHaveCSS("box-shadow", "none");
    await employee.setViewportSize({ width: 390, height: 844 });
    await expect(quotationLink).toBeVisible();
    expect(await quotationDialog.evaluate((dialog) =>
      dialog.scrollWidth <= dialog.clientWidth)).toBe(true);
    await employee.setViewportSize({ width: 1280, height: 800 });
    await quotationDialog.getByRole("button", { name: "إغلاق" }).click();
    await expect(employee).toHaveURL(listUrl);

    await cashier.goto(listUrl);
    const cashierActions = cashier.getByRole("group", { name: `إجراءات الطلب ${number}` });
    await expect(cashierActions.getByRole("button", { name: "طباعة عرض السعر" }))
      .toBeVisible();
    let paymentPosts = 0;
    await cashier.route(`**/api/v1/orders/${orderId}/payment`, async (route) => {
      paymentPosts += 1;
      await route.continue();
    });
    await cashierActions.getByRole("button", { name: "تأكيد السداد" }).click();
    await expect(cashier).toHaveURL(listUrl);
    const paymentDialog = cashier.getByRole("dialog", { name: "تأكيد السداد" });
    await expect(paymentDialog).toContainText("115.00");
    await paymentDialog.getByRole("button", { name: "نعم، أكد السداد" }).click();
    await expect(cashier).toHaveURL(listUrl);
    await expect(cashierActions.getByRole("button", { name: "تأكيد السداد" })).toHaveCount(0);
    await expect(cashierActions.getByRole("button", { name: "طباعة الفاتورة الضريبية" }))
      .toBeVisible();
    await expect(cashierActions.getByRole("button", { name: "طباعة سند القبض" }))
      .toHaveCount(0);
    expect(paymentPosts).toBe(1);

    const paid = await cashier.evaluate(async (id) =>
      (await fetch(`/api/v1/orders/${id}`, { credentials: "same-origin" })).json(), orderId);
    expect(paid.status).toBe("PAID");
    const receiptId = paid.payment.receiptId as string;
    await cashier.route(`**/api/v1/receipts/${receiptId}/render`, async (route) => {
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({
        documentId: receiptId, documentType: "RECEIPT", number: paid.payment.receiptNumber,
        renderState: "READY", jobState: "SUCCEEDED", attempts: 1,
        maxAutomaticAttempts: 5, nextAttemptAt: null, message: "", canRetry: false }) });
    });
    await cashierActions.getByRole("button", { name: "طباعة الفاتورة الضريبية" }).click();
    await expect(cashier).toHaveURL(listUrl);
    const receiptDialog = cashier.getByRole("dialog", { name: "طباعة مستند الطلب" });
    const receiptLink = receiptDialog.getByRole("link", { name: "طباعة الفاتورة الضريبية" });
    await expect(receiptLink)
      .toHaveAttribute("href", `/api/v1/receipts/${receiptId}/pdf`);
    await expect(receiptLink).toHaveCSS("border-radius", "24px");
    await expect(receiptDialog.getByRole("button", { name: "تحديث حالة الملف" }))
      .toHaveCSS("border-radius", "24px");
    await receiptDialog.getByRole("button", { name: "إغلاق" }).click();
    const afterPrint = await cashier.evaluate(async (id) =>
      (await fetch(`/api/v1/orders/${id}`, { credentials: "same-origin" })).json(), orderId);
    expect(afterPrint.version).toBe(paid.version);
    expect(afterPrint.status).toBe("PAID");
    expect(afterPrint.payment.receiptId).toBe(receiptId);

    await expect(cashierActions.getByRole("button", { name: "تأكيد الاسترداد" }))
      .toHaveCount(0);
    await manager.goto(listUrl);
    const managerActions = manager.getByRole("group", { name: `إجراءات الطلب ${number}` });
    let refundPosts = 0;
    await manager.route(`**/api/v1/orders/${orderId}/refund`, async (route) => {
      refundPosts += 1;
      await route.continue();
    });
    await managerActions.getByRole("button", { name: "تأكيد الاسترداد" }).click();
    await expect(manager).toHaveURL(listUrl);
    const refundDialog = manager.getByRole("dialog", { name: "تأكيد الاسترداد الكامل" });
    await expect(refundDialog).toContainText("115.00");
    await refundDialog.getByLabel("ملاحظة الاسترداد").fill("استرداد من قائمة الطلبات");
    await refundDialog.getByRole("button", { name: "نعم، أكد الاسترداد" }).click();
    await expect(refundDialog).toHaveCount(0);
    await expect(manager).toHaveURL(listUrl);
    await expect(managerActions.getByRole("button", { name: "تأكيد الاسترداد" }))
      .toHaveCount(0);
    expect(refundPosts).toBe(1);
    const refunded = await manager.evaluate(async (id) =>
      (await fetch(`/api/v1/orders/${id}`, { credentials: "same-origin" })).json(), orderId);
    expect(refunded.status).toBe("REFUNDED");
    expect(refunded.refund.note).toBe("استرداد من قائمة الطلبات");
  } finally {
    await Promise.all([employeeContext.close(), cashierContext.close(), managerContext.close()]);
    await service.close();
  }
});
