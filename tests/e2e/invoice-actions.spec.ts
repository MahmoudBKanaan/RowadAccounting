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

test("saved unpaid orders print quotations and paid orders print tax-invoice previews without print side effects", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const cashierContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const technicianContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const employee = await login(employeeContext, service.origin, "e2e_employee");
    const cashier = await login(cashierContext, service.origin, "e2e_cashier");
    const technician = await login(technicianContext, service.origin, "e2e_technician");
    const created = await employee.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const response = await fetch("/api/v1/orders", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ customerName: "اختبار عرض السعر", customerPhone: "0512345678",
          pricingMode: "CATALOG", discountPercent: 10, items: [{
            catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "2.000" }] }) });
      return { status: response.status, body: await response.json() };
    });
    expect(created.status).toBe(201);
    const orderId = created.body.id as string;
    const quotePath = `/api/v1/orders/${orderId}/quotation/pdf`;
    await employee.goto(`${service.origin}/orders/${orderId}`);
    await expect(employee.getByRole("link", { name: "طباعة عرض السعر" }))
      .toHaveAttribute("href", quotePath);
    await expect(employee.getByRole("button", { name: "إصدار الفاتورة", exact: true }))
      .toHaveCount(0);
    const before = await employee.evaluate(async (id) =>
      (await fetch(`/api/v1/orders/${id}`, { credentials: "same-origin" })).json(), orderId);
    expect(before.status).toBe("PENDING_PAYMENT");
    expect(before.invoice).toBeNull();
    expect(before.payment).toBeNull();
    const quote = await employee.evaluate(async (path) => {
      const response = await fetch(path, { credentials: "same-origin" });
      const bytes = new Uint8Array(await response.arrayBuffer());
      return { status: response.status, type: response.headers.get("content-type"),
        filename: response.headers.get("content-disposition"),
        signature: new TextDecoder().decode(bytes.slice(0, 5)) };
    }, quotePath);
    expect(quote.status).toBe(200);
    expect(quote.type).toContain("application/pdf");
    expect(quote.filename).toContain(`Q-${before.number}.pdf`);
    expect(quote.signature).toBe("%PDF-");
    const foreignQuote = await technician.evaluate(async (path) =>
      (await fetch(path, { credentials: "same-origin" })).status, quotePath);
    expect(foreignQuote).toBe(403);
    const afterQuote = await employee.evaluate(async (id) =>
      (await fetch(`/api/v1/orders/${id}`, { credentials: "same-origin" })).json(), orderId);
    expect(afterQuote.version).toBe(before.version);
    expect(afterQuote.payment).toBeNull();

    const confirmed = await cashier.evaluate(async (id) => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const response = await fetch(`/api/v1/orders/${id}/payment`, {
        method: "POST", credentials: "same-origin", headers: { "X-CSRF-TOKEN": token,
          "Idempotency-Key": crypto.randomUUID() } });
      return { status: response.status, body: await response.json() };
    }, orderId);
    expect(confirmed.status).toBe(200);
    const receiptId = confirmed.body.receiptId as string;
    await expect.poll(async () => employee.evaluate(async (id) =>
      (await (await fetch(`/api/v1/receipts/${id}/render`,
        { credentials: "same-origin" })).json()).renderState, receiptId),
    { timeout: 45_000 }).toBe("READY");
    await employee.reload();
    await expect(employee.getByRole("link", { name: "طباعة عرض السعر" })).toHaveCount(0);
    await expect(employee.getByRole("link", { name: "طباعة الفاتورة الضريبية" }))
      .toHaveAttribute("href", `/api/v1/receipts/${receiptId}/pdf`);
    const paidBeforePrint = await employee.evaluate(async (id) =>
      (await fetch(`/api/v1/orders/${id}`, { credentials: "same-origin" })).json(), orderId);
    const taxInvoice = await employee.evaluate(async (id) => {
      const response = await fetch(`/api/v1/receipts/${id}/pdf`,
        { credentials: "same-origin" });
      const bytes = new Uint8Array(await response.arrayBuffer());
      return { status: response.status, type: response.headers.get("content-type"),
        filename: response.headers.get("content-disposition"),
        signature: new TextDecoder().decode(bytes.slice(0, 5)) };
    }, receiptId);
    expect(taxInvoice.status).toBe(200);
    expect(taxInvoice.type).toContain("application/pdf");
    expect(taxInvoice.filename).toContain(`TI-${before.number}.pdf`);
    expect(taxInvoice.signature).toBe("%PDF-");
    const quoteAfterPayment = await employee.evaluate(async (path) =>
      (await fetch(path, { credentials: "same-origin" })).status, quotePath);
    expect(quoteAfterPayment).toBe(409);
    const paidAfterPrint = await employee.evaluate(async (id) =>
      (await fetch(`/api/v1/orders/${id}`, { credentials: "same-origin" })).json(), orderId);
    expect(paidAfterPrint.status).toBe("PAID");
    expect(paidAfterPrint.version).toBe(paidBeforePrint.version);
    expect(paidAfterPrint.grossTotal).toBe(paidBeforePrint.grossTotal);
    expect(paidAfterPrint.payment.receiptId).toBe(receiptId);
  } finally {
    await Promise.all([employeeContext.close(), cashierContext.close(), technicianContext.close()]);
    await service.close();
  }
});
