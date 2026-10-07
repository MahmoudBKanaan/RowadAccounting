import { expect, test, type BrowserContext, type Page } from "@playwright/test";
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

async function csrf(page: Page) {
  return page.evaluate(async () => (await (await fetch("/api/v1/auth/csrf",
    { credentials: "same-origin" })).json()).token as string);
}

async function create(page: Page, token: string, customerName: string) {
  return page.evaluate(async ({ csrfToken, name }) => {
    const response = await fetch("/api/v1/orders", { method: "POST",
      credentials: "same-origin", headers: { "Content-Type": "application/json",
        "X-CSRF-TOKEN": csrfToken, "Idempotency-Key": crypto.randomUUID() },
      body: JSON.stringify({ customerName: name, customerPhone: "0512345678", pricingMode: "CATALOG", discountPercent: 0,
        items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
          catalogVersion: 0, quantity: "1.000" }] }) });
    return { status: response.status, body: await response.json() };
  }, { csrfToken: token, name: customerName });
}

test("payment and invoice issuance preserve both chronological orders over HTTPS", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const financeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const employee = await login(employeeContext, service.origin, "e2e_employee");
    const finance = await login(financeContext, service.origin, "e2e_manager_cashier");
    const employeeCsrf = await csrf(employee);
    const financeCsrf = await csrf(finance);
    const payFirst = await create(employee, employeeCsrf, "سداد ثم فاتورة");
    const issueFirst = await create(employee, employeeCsrf, "فاتورة ثم سداد");
    expect(payFirst.status).toBe(201);
    expect(issueFirst.status).toBe(201);

    const chronology = await finance.evaluate(async ({ firstId, secondId, token }) => {
      const command = async (orderId: string, action: "payment" | "invoice") => {
        const response = await fetch(`/api/v1/orders/${orderId}/${action}`, { method: "POST",
          credentials: "same-origin", headers: { "X-CSRF-TOKEN": token,
            "Idempotency-Key": crypto.randomUUID() } });
        return { status: response.status, body: await response.json() };
      };
      const firstPayment = await command(firstId, "payment");
      const firstBeforeInvoice = await (await fetch(`/api/v1/orders/${firstId}`,
        { credentials: "same-origin" })).json();
      const firstInvoice = await command(firstId, "invoice");
      const firstAfterInvoice = await (await fetch(`/api/v1/orders/${firstId}`,
        { credentials: "same-origin" })).json();

      const secondInvoice = await command(secondId, "invoice");
      const secondPayment = await command(secondId, "payment");
      const secondAfterPayment = await (await fetch(`/api/v1/orders/${secondId}`,
        { credentials: "same-origin" })).json();
      return { firstPayment, firstBeforeInvoice, firstInvoice, firstAfterInvoice,
        secondInvoice, secondPayment, secondAfterPayment };
    }, { firstId: payFirst.body.id, secondId: issueFirst.body.id, token: financeCsrf });

    expect(chronology.firstPayment.status).toBe(200);
    expect(chronology.firstBeforeInvoice.status).toBe("PAID");
    expect(chronology.firstBeforeInvoice.invoice).toBeNull();
    expect(chronology.firstBeforeInvoice.payment.receiptId)
      .toBe(chronology.firstPayment.body.receiptId);
    expect(chronology.firstInvoice.status).toBe(409);
    expect(chronology.firstInvoice.body.code).toBe("INVOICE_ORDER_STATE");
    expect(chronology.firstAfterInvoice.status).toBe("PAID");
    expect(chronology.firstAfterInvoice.invoice).toBeNull();
    expect(chronology.firstAfterInvoice.payment.receiptId)
      .toBe(chronology.firstPayment.body.receiptId);

    expect(chronology.secondInvoice.status).toBe(201);
    expect(chronology.secondPayment.status).toBe(200);
    expect(chronology.secondAfterPayment.status).toBe("PAID");
    expect(chronology.secondAfterPayment.invoice.id).toBe(chronology.secondInvoice.body.id);
    expect(chronology.secondAfterPayment.payment.receiptId)
      .toBe(chronology.secondPayment.body.receiptId);
  } finally {
    await Promise.all([employeeContext.close(), financeContext.close()]);
    await service.close();
  }
});
