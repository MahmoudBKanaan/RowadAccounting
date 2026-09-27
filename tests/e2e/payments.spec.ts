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

test("cashier confirms one whole-order payment and receipt over real HTTPS", async ({ browser }) => {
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

    const employeeCsrf = await csrf(employee);
    const order = await employee.evaluate(async ({ token }) => {
      const response = await fetch("/api/v1/orders", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ customerName: "عميل دفع تجريبي", customerPhone: "0512345678", pricingMode: "CATALOG",
          discountPercent: 0, items: [{
            catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "1.000" }] }) });
      return { status: response.status, body: await response.json() };
    }, { token: employeeCsrf });
    expect(order.status).toBe(201);
    expect(order.body.status).toBe("PENDING_PAYMENT");
    expect(order.body.invoiceIssued).toBeUndefined();

    const cashierCsrf = await csrf(cashier);
    const paymentKey = crypto.randomUUID();
    const confirmation = await cashier.evaluate(async ({ orderId, token, key }) => {
      const send = (csrfToken: string, idempotencyKey: string) => fetch(
        `/api/v1/orders/${orderId}/payment`, { method: "POST", credentials: "same-origin",
          headers: { "X-CSRF-TOKEN": csrfToken, "Idempotency-Key": idempotencyKey } });
      const first = await send(token, key);
      const firstBody = await first.json();
      const replay = await send(token, key);
      const replayBody = await replay.json();
      const secondKey = await send(token, crypto.randomUUID());
      const missingCsrf = await send("", crypto.randomUUID());
      const payload = await fetch(`/api/v1/orders/${orderId}/payment`, {
        method: "POST", credentials: "same-origin", headers: {
          "Content-Type": "application/json", "X-CSRF-TOKEN": token,
          "Idempotency-Key": crypto.randomUUID() }, body: JSON.stringify({
            amount: "1.00", method: "cash", bankReference: "invented" }) });
      const detail = await (await fetch(`/api/v1/orders/${orderId}`,
        { credentials: "same-origin" })).json();
      return { firstStatus: first.status, firstBody, replayStatus: replay.status,
        replayBody, secondKeyStatus: secondKey.status, missingCsrfStatus: missingCsrf.status,
        payloadStatus: payload.status, detail };
    }, { orderId: order.body.id, token: cashierCsrf, key: paymentKey });

    expect(confirmation.firstStatus).toBe(200);
    expect(confirmation.replayStatus).toBe(200);
    expect(confirmation.replayBody).toEqual(confirmation.firstBody);
    expect(confirmation.secondKeyStatus).toBe(409);
    expect(confirmation.missingCsrfStatus).toBe(403);
    expect(confirmation.payloadStatus).toBe(400);
    expect(confirmation.firstBody.netAmount).toBe(order.body.netAmount);
    expect(confirmation.firstBody.vatAmount).toBe(order.body.vatAmount);
    expect(confirmation.firstBody.grossAmount).toBe(order.body.grossTotal);
    expect(confirmation.firstBody.receiptNumber).toMatch(/^R-[0-9]{8}$/);
    expect(confirmation.firstBody.receiptRenderState).toBe("PENDING");
    expect(confirmation.detail.status).toBe("PAID");
    expect(confirmation.detail.invoiceIssued).toBe(false);
    expect(confirmation.detail.payment.id).toBe(confirmation.firstBody.id);
    expect(confirmation.detail.payment.receiptId).toBe(confirmation.firstBody.receiptId);
    expect(confirmation.detail.payment.receiptNumber).toBe(confirmation.firstBody.receiptNumber);

    const managerCsrf = await csrf(manager);
    const managerDenied = await manager.evaluate(async ({ orderId, token }) =>
      (await fetch(`/api/v1/orders/${orderId}/payment`, { method: "POST",
        credentials: "same-origin", headers: { "X-CSRF-TOKEN": token,
          "Idempotency-Key": crypto.randomUUID() } })).status,
    { orderId: order.body.id, token: managerCsrf });
    expect(managerDenied).toBe(403);

    const employeeDetail = await employee.evaluate(async (orderId) =>
      (await (await fetch(`/api/v1/orders/${orderId}`,
        { credentials: "same-origin" })).json()), order.body.id);
    expect(employeeDetail.status).toBe("PAID");
    expect(employeeDetail.payment.id).toBe(confirmation.firstBody.id);
    expect(employeeDetail.availableActions.every((action: { permitted: boolean }) =>
      !action.permitted)).toBe(true);
  } finally {
    await Promise.all([employeeContext.close(), cashierContext.close(), managerContext.close()]);
    await service.close();
  }
});
