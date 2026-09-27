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

async function createOrder(page: Page, token: string) {
  return page.evaluate(async ({ csrfToken }) => {
    const response = await fetch("/api/v1/orders", { method: "POST",
      credentials: "same-origin", headers: { "Content-Type": "application/json",
        "X-CSRF-TOKEN": csrfToken, "Idempotency-Key": crypto.randomUUID() },
      body: JSON.stringify({ customerName: "عميل استرداد تجريبي", customerPhone: "0512345678", pricingMode: "CATALOG",
        discountPercent: 0, items: [{
          catalogItemId: "00000000-0000-4000-8700-000000000001",
          catalogVersion: 0, quantity: "1.000" }] }) });
    return { status: response.status, body: await response.json() };
  }, { csrfToken: token });
}

test("only a protected manager records one exact full refund over real HTTPS", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const financialOperatorContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const managerContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const employee = await login(employeeContext, service.origin, "e2e_employee");
    const financialOperator = await login(financialOperatorContext, service.origin,
      "e2e_manager_cashier");
    const manager = await login(managerContext, service.origin, "e2e_manager");
    const employeeCsrf = await csrf(employee);
    const financialOperatorCsrf = await csrf(financialOperator);
    const managerCsrf = await csrf(manager);

    const order = await createOrder(employee, employeeCsrf);
    expect(order.status).toBe(201);

    const issuedAndPaid = await financialOperator.evaluate(async ({ orderId, token }) => {
      const invoice = await fetch(`/api/v1/orders/${orderId}/invoice`, { method: "POST",
        credentials: "same-origin", headers: { "X-CSRF-TOKEN": token,
          "Idempotency-Key": crypto.randomUUID() } });
      const invoiceBody = await invoice.json();
      const payment = await fetch(`/api/v1/orders/${orderId}/payment`, { method: "POST",
        credentials: "same-origin", headers: { "X-CSRF-TOKEN": token,
          "Idempotency-Key": crypto.randomUUID() } });
      return { invoiceStatus: invoice.status, invoiceBody,
        paymentStatus: payment.status, paymentBody: await payment.json() };
    }, { orderId: order.body.id, token: financialOperatorCsrf });
    expect(issuedAndPaid.invoiceStatus).toBe(201);
    expect(issuedAndPaid.paymentStatus).toBe(200);

    const nonManagerDenied = await employee.evaluate(async ({ orderId, token }) =>
      (await fetch(`/api/v1/orders/${orderId}/refund`, { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ note: "محاولة غير مدير" }) })).status,
    { orderId: order.body.id, token: employeeCsrf });
    expect(nonManagerDenied).toBe(403);

    const key = crypto.randomUUID();
    const result = await manager.evaluate(async ({ orderId, token, idempotencyKey }) => {
      const send = (keyValue: string, body: object, csrfToken = token) => fetch(
        `/api/v1/orders/${orderId}/refund`, { method: "POST", credentials: "same-origin",
          headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": csrfToken,
            "Idempotency-Key": keyValue }, body: JSON.stringify(body) });
      const partial = await send(crypto.randomUUID(), { note: "مرفوض", grossAmount: "1.00" });
      const missingCsrf = await send(crypto.randomUUID(), { note: "مرفوض" }, "");
      const first = await send(idempotencyKey, { note: "استرداد كامل اختباري" });
      const firstBody = await first.json();
      const replay = await send(idempotencyKey, { note: "استرداد كامل اختباري" });
      const replayBody = await replay.json();
      const changedPayload = await send(idempotencyKey, { note: "سبب مختلف" });
      const secondEffect = await send(crypto.randomUUID(), { note: "محاولة ثانية" });
      const detail = await (await fetch(`/api/v1/orders/${orderId}`,
        { credentials: "same-origin" })).json();
      return { partialStatus: partial.status, missingCsrfStatus: missingCsrf.status,
        firstStatus: first.status, firstBody, replayStatus: replay.status, replayBody,
        changedPayloadStatus: changedPayload.status, secondEffectStatus: secondEffect.status,
        detail };
    }, { orderId: order.body.id, token: managerCsrf, idempotencyKey: key });

    expect(result.partialStatus).toBe(400);
    expect(result.missingCsrfStatus).toBe(403);
    expect(result.firstStatus).toBe(200);
    expect(result.replayStatus).toBe(200);
    expect(result.replayBody).toEqual(result.firstBody);
    expect(result.changedPayloadStatus).toBe(409);
    expect(result.secondEffectStatus).toBe(409);
    expect(result.firstBody.paymentId).toBe(issuedAndPaid.paymentBody.id);
    expect(result.firstBody.netAmount).toBe(issuedAndPaid.paymentBody.netAmount);
    expect(result.firstBody.vatAmount).toBe(issuedAndPaid.paymentBody.vatAmount);
    expect(result.firstBody.grossAmount).toBe(issuedAndPaid.paymentBody.grossAmount);
    expect(result.firstBody.note).toBe("استرداد كامل اختباري");
    expect(result.detail.status).toBe("REFUNDED");
    expect(result.detail.refund.id).toBe(result.firstBody.id);
    expect(result.detail.payment.id).toBe(issuedAndPaid.paymentBody.id);
    expect(result.detail.payment.receiptId).toBe(issuedAndPaid.paymentBody.receiptId);
    expect(result.detail.invoice.id).toBe(issuedAndPaid.invoiceBody.id);

    const pending = await createOrder(employee, employeeCsrf);
    const pendingRejected = await manager.evaluate(async ({ orderId, token }) =>
      (await fetch(`/api/v1/orders/${orderId}/refund`, { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
        body: "{}" })).status, { orderId: pending.body.id, token: managerCsrf });
    expect(pendingRejected).toBe(409);

    const creatorDetail = await employee.evaluate(async (orderId) =>
      await (await fetch(`/api/v1/orders/${orderId}`,
        { credentials: "same-origin" })).json(), order.body.id);
    expect(creatorDetail.status).toBe("REFUNDED");
    expect(creatorDetail.payment.id).toBe(issuedAndPaid.paymentBody.id);
    expect(creatorDetail.refund.id).toBe(result.firstBody.id);
    expect(creatorDetail.refund.confirmedByName).toBe("مدير اختبار");
    expect(creatorDetail.invoice.id).toBe(issuedAndPaid.invoiceBody.id);
    await employee.goto(`${service.origin}/orders/${order.body.id}`);
    await expect(employee.locator(".order-detail__facts .status-badge")).toContainText("مسترد");
    await expect(employee.getByText("مدير اختبار", { exact: false })).toBeVisible();
    await expect(employee.getByText("استرداد كامل اختباري", { exact: false })).toBeVisible();
  } finally {
    await Promise.all([employeeContext.close(), financialOperatorContext.close(),
      managerContext.close()]);
    await service.close();
  }
});
