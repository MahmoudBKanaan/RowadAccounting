import { expect, test, type BrowserContext, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

async function login(browser: BrowserContext, origin: string, username: string) {
  const page = await browser.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  return page;
}

async function command(page: Page, path: string, method: string, key?: string,
  body?: object, version?: number) {
  return page.evaluate(async ({ path, method, key, body, version }) => {
    const { token } = await (await fetch("/api/v1/auth/csrf",
      { credentials: "same-origin" })).json();
    const headers: Record<string, string> = { "X-CSRF-TOKEN": token };
    if (key) headers["Idempotency-Key"] = key;
    if (body) headers["Content-Type"] = "application/json";
    if (version !== undefined) headers["If-Match"] = `"${version}"`;
    const response = await fetch(path, { method, credentials: "same-origin", headers,
      body: body ? JSON.stringify(body) : undefined });
    const text = await response.text();
    let value: unknown = null;
    try { value = text ? JSON.parse(text) : null; } catch { value = text; }
    return { status: response.status, body: value };
  }, { path, method, key, body, version });
}

async function create(page: Page) {
  return command(page, "/api/v1/orders", "POST", crypto.randomUUID(), {
    customerName: "عميل اختبار تنافس مالي", customerPhone: "0512345678", pricingMode: "CATALOG", discountPercent: 0,
    items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
      catalogVersion: 0, quantity: "1.000" }] });
}

test("separate HTTPS sessions reconcile competing payment and refund commands", async ({ browser }) => {
  test.setTimeout(180_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const contexts: BrowserContext[] = [];
  async function session(username: string) {
    const context = await browser.newContext({ ignoreHTTPSErrors: true });
    contexts.push(context);
    return login(context, service.origin, username);
  }
  try {
    const employee = await session("e2e_employee");
    const technician = await session("e2e_technician");
    const cashierA = await session("e2e_cashier");
    const cashierB = await session("e2e_cashier");
    const managerA = await session("e2e_manager");
    const managerB = await session("e2e_manager");
    const managerEmployee = await session("e2e_manager_employee");
    const managerCashier = await session("e2e_manager_cashier");
    const customGrantOnly = await session("e2e_custom");
    const created = await create(employee);
    expect(created.status).toBe(201);
    const orderId = (created.body as { id: string }).id;
    const paymentPath = `/api/v1/orders/${orderId}/payment`;
    const refundPath = `/api/v1/orders/${orderId}/refund`;

    // Different keys from separate sessions compete; only one may commit.
    const paymentKeys = [crypto.randomUUID(), crypto.randomUUID()];
    const payments = await Promise.all([
      command(cashierA, paymentPath, "POST", paymentKeys[0]),
      command(cashierB, paymentPath, "POST", paymentKeys[1])]);
    expect(payments.map((result) => result.status).sort()).toEqual([200, 409]);
    const winner = payments.findIndex((result) => result.status === 200);
    const paid = payments[winner].body;
    // Treat the first response as lost. Another authenticated session for the
    // same cashier account receives the exact committed result with its key.
    const paymentReplay = await command(winner === 0 ? cashierB : cashierA,
      paymentPath, "POST", paymentKeys[winner]);
    expect(paymentReplay).toEqual(payments[winner]);
    const paidDetail = await command(employee, `/api/v1/orders/${orderId}`, "GET");
    expect(paidDetail.status).toBe(200);
    expect((paidDetail.body as any).payment.id).toBe((paid as any).id);
    expect((paidDetail.body as any).payment.receiptId).toBe((paid as any).receiptId);

    for (const forbidden of [employee, technician, customGrantOnly]) {
      expect((await command(forbidden, refundPath, "POST", crypto.randomUUID(),
        { note: "محاولة غير مدير" })).status).toBe(403);
    }
    const refundKeys = [crypto.randomUUID(), crypto.randomUUID()];
    const refunds = await Promise.all([
      command(managerA, refundPath, "POST", refundKeys[0], { note: "استرداد كامل" }),
      command(managerB, refundPath, "POST", refundKeys[1], { note: "استرداد كامل" })]);
    expect(refunds.map((result) => result.status).sort()).toEqual([200, 409]);
    const refundWinner = refunds.findIndex((result) => result.status === 200);
    const refundReplay = await command(refundWinner === 0 ? managerB : managerA,
      refundPath, "POST", refundKeys[refundWinner], { note: "استرداد كامل" });
    expect(refundReplay).toEqual(refunds[refundWinner]);
    expect((await command(managerA, refundPath, "POST", refundKeys[refundWinner],
      { note: "سبب مختلف" })).status).toBe(409);
    const refunded = await command(employee, `/api/v1/orders/${orderId}`, "GET");
    expect((refunded.body as any).status).toBe("REFUNDED");
    expect((refunded.body as any).payment.id).toBe((paid as any).id);
    expect((refunded.body as any).payment.receiptId).toBe((paid as any).receiptId);
    expect((refunded.body as any).refund.id).toBe((refunds[refundWinner].body as any).id);
    expect((refunded.body as any).refund.grossAmount).toBe((paid as any).grossAmount);
    expect((await command(employee, `/api/v1/orders/${orderId}`, "DELETE",
      undefined, undefined, (refunded.body as any).version)).status).toBe(409);
    expect((await command(cashierA, paymentPath, "POST", crypto.randomUUID())).status).toBe(409);
    expect((await command(managerEmployee, refundPath, "POST", crypto.randomUUID(),
      { note: "محاولة ثانية" })).status).toBe(409);

    // A protected manager + employee cannot edit somebody else's pending order.
    const other = await create(employee);
    const otherId = (other.body as { id: string }).id;
    expect((await command(managerEmployee, `/api/v1/orders/${otherId}`, "PUT",
      undefined, { customerName: "تجاوز مرفوض", customerPhone: "0512345678", pricingMode: "CATALOG",
        discountPercent: 0, items: [{ catalogItemId:
          "00000000-0000-4000-8700-000000000001", catalogVersion: 0,
          quantity: "1.000", refreshCatalog: false }] }, 0)).status).toBe(403);
    const otherPayment = await command(cashierA,
      `/api/v1/orders/${otherId}/payment`, "POST", crypto.randomUUID());
    expect(otherPayment.status).toBe(200);
    expect((await command(managerA, `/api/v1/orders/${otherId}/refund`, "POST",
      crypto.randomUUID(), {})).status).toBe(200);
    expect((await command(managerCashier, `/api/v1/orders/${otherId}/invoice`, "POST",
      crypto.randomUUID())).status).toBe(409);
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await service.close();
  }
});
