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

test("financial reports show event actors separately from the order creator over HTTPS",
  async ({ browser }) => {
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
      const employeeId = await employee.evaluate(async () =>
        (await (await fetch("/api/v1/auth/me", { credentials: "same-origin" })).json()).id as string);
      const cashierId = await cashier.evaluate(async () =>
        (await (await fetch("/api/v1/auth/me", { credentials: "same-origin" })).json()).id as string);
      const managerId = await manager.evaluate(async () =>
        (await (await fetch("/api/v1/auth/me", { credentials: "same-origin" })).json()).id as string);

      const order = await employee.evaluate(async (token) => {
        const response = await fetch("/api/v1/orders", { method: "POST",
          credentials: "same-origin", headers: { "Content-Type": "application/json",
            "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
          body: JSON.stringify({ customerName: "عميل تقارير مالية تجريبي",
            customerPhone: "0512345678",
            pricingMode: "CATALOG", discountPercent: 0, items: [{
              catalogItemId: "00000000-0000-4000-8700-000000000001",
              catalogVersion: 0, quantity: "1.000" }] }) });
        return { status: response.status, body: await response.json() };
      }, await csrf(employee));
      expect(order.status).toBe(201);

      const payment = await cashier.evaluate(async ({ id, token }) => {
        const response = await fetch(`/api/v1/orders/${id}/payment`, { method: "POST",
          credentials: "same-origin", headers: { "X-CSRF-TOKEN": token,
            "Idempotency-Key": crypto.randomUUID() } });
        return response.status;
      }, { id: order.body.id, token: await csrf(cashier) });
      expect(payment).toBe(200);
      const refund = await manager.evaluate(async ({ id, token }) => {
        const response = await fetch(`/api/v1/orders/${id}/refund`, { method: "POST",
          credentials: "same-origin", headers: { "Content-Type": "application/json",
            "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
          body: JSON.stringify({ note: "استرداد اختبار التقرير" }) });
        return response.status;
      }, { id: order.body.id, token: await csrf(manager) });
      expect(refund).toBe(200);

      const activity = await manager.evaluate(async (id) => {
        const response = await fetch(`/api/v1/reports/payment-refund-activity?orderId=${id}`,
          { credentials: "same-origin" });
        return { status: response.status, body: await response.json() };
      }, order.body.id);
      expect(activity.status).toBe(200);
      expect(activity.body.totalElements).toBe(2);
      expect(activity.body.totals).toMatchObject({ grossCollections: "115.00",
        refundOutflow: "115.00", netCollections: "0.00" });
      expect(activity.body.rows.find((row: { eventType: string }) => row.eventType === "PAYMENT")
        .actorId).toBe(cashierId);
      expect(activity.body.rows.find((row: { eventType: string }) => row.eventType === "REFUND")
        .actorId).toBe(managerId);
      await manager.goto(`${service.origin}/reports/payment-refund-activity?orderId=${order.body.id}`);
      await expect(manager.getByRole("heading", { name: "حركة السداد والاسترداد" })).toBeVisible();
      await expect(manager.locator("tbody tr")).toHaveCount(2);
      await expect(manager.getByText("منفذ التأكيد")).toBeVisible();

      const employeeReport = await manager.evaluate(async (creator) => {
        const response = await fetch(`/api/v1/reports/sales-by-employee?creatorId=${creator}`
          + "&status=REFUNDED&itemId=00000000-0000-4000-8700-000000000001",
        { credentials: "same-origin" });
        return { status: response.status, body: await response.json() };
      }, employeeId);
      expect(employeeReport.status).toBe(200);
      expect(employeeReport.body.rows[0].creatorId).toBe(employeeId);
      expect(employeeReport.body.totals.paidValue).toBe("0.00");
      expect(Number(employeeReport.body.totals.refundedValue)).toBeGreaterThanOrEqual(115);
      await manager.goto(`${service.origin}/reports/sales-by-employee?creatorId=${employeeId}`
        + "&status=REFUNDED&itemId=00000000-0000-4000-8700-000000000001");
      await expect(manager.getByRole("heading", { name: "المبيعات حسب الموظف" })).toBeVisible();
      await expect(manager.locator("tbody tr")).toHaveCount(1);
      await manager.getByRole("button", { name: "عرض عوامل التصفية" }).click();
      await expect(manager.getByText("منشئ الطلب", { exact: true })).toBeVisible();
    } finally {
      await Promise.all([employeeContext.close(), cashierContext.close(), managerContext.close()]);
      await service.close();
    }
  });

test("partial payment amounts appear in the manager report pages", async ({ browser }) => {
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
    const creatorId = await employee.evaluate(async () =>
      (await (await fetch("/api/v1/auth/me", { credentials: "same-origin" })).json()).id as string);
    const vatBefore = await manager.evaluate(async () =>
      (await (await fetch("/api/v1/reports/internal-vat?dateBasis=event",
        { credentials: "same-origin" })).json()).totals.paidGross as string);
    const positionBefore = await manager.evaluate(async (id) =>
      (await (await fetch(`/api/v1/reports/current-financial-position?creatorId=${id}`,
        { credentials: "same-origin" })).json()).totals,
    creatorId);
    const salesBefore = await manager.evaluate(async (id) =>
      (await (await fetch(`/api/v1/reports/sales-by-employee?creatorId=${id}`,
        { credentials: "same-origin" })).json()).totals,
    creatorId);
    const created = await employee.evaluate(async (token) => {
      const response = await fetch("/api/v1/orders", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ customerName: "عميل تقرير الدفعات الجزئية",
          customerPhone: "0512345678", pricingMode: "CATALOG", discountPercent: 0,
          items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "1.000" }] }) });
      return { status: response.status, body: await response.json() };
    }, await csrf(employee));
    expect(created.status).toBe(201);
    const paymentStatus = await cashier.evaluate(async ({ id, token }) => {
      const response = await fetch(`/api/v1/orders/${id}/payment`, { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ amount: "30.00" }) });
      return response.status;
    }, { id: created.body.id, token: await csrf(cashier) });
    expect(paymentStatus).toBe(200);

    const registerUrl = `${service.origin}/reports/order-register?status=PARTIALLY_PAID`
      + `&number=${created.body.number}`;
    await manager.goto(registerUrl);
    await expect(manager.getByRole("heading", { name: "سجل الطلبات" })).toBeVisible();
    await expect(manager.getByRole("columnheader", { name: "السداد المسجل" })).toBeVisible();
    await expect(manager.getByRole("columnheader", { name: "المتبقي" })).toBeVisible();
    await expect(manager.locator("tbody tr")).toHaveCount(1);
    const register = await manager.evaluate(async (number) =>
      (await (await fetch(`/api/v1/reports/order-register?number=${number}`,
        { credentials: "same-origin" })).json()), created.body.number);
    expect(register.totals).toMatchObject({ paidTotal: "30.00", remainingBalance: "85.00" });

    await manager.goto(`${service.origin}/reports/current-financial-position?creatorId=${creatorId}`);
    await expect(manager.getByRole("columnheader", { name: "المدفوع حالياً" })).toBeVisible();
    await expect(manager.getByRole("columnheader", { name: "المتبقي المعلق" })).toBeVisible();
    const position = await manager.evaluate(async (id) =>
      (await (await fetch(`/api/v1/reports/current-financial-position?creatorId=${id}`,
        { credentials: "same-origin" })).json()), creatorId);
    expect(Number(position.totals.currentlyPaid) - Number(positionBefore.currentlyPaid))
      .toBeCloseTo(30, 2);
    expect(Number(position.totals.pendingBalance) - Number(positionBefore.pendingBalance))
      .toBeCloseTo(85, 2);

    await manager.goto(`${service.origin}/reports/payment-refund-activity?orderId=${created.body.id}`);
    await expect(manager.getByRole("heading", { name: "حركة السداد والاسترداد" }))
      .toBeVisible();
    await expect(manager.locator("tbody tr")).toHaveCount(1);
    const activity = await manager.evaluate(async (id) =>
      (await (await fetch(`/api/v1/reports/payment-refund-activity?orderId=${id}`,
        { credentials: "same-origin" })).json()), created.body.id);
    expect(activity.totals.grossCollections).toBe("30.00");
    expect(activity.totalElements).toBe(1);

    await manager.goto(`${service.origin}/reports/sales-by-employee?creatorId=${creatorId}`);
    await expect(manager.getByRole("heading", { name: "المبيعات حسب الموظف" })).toBeVisible();
    const sales = await manager.evaluate(async (id) =>
      (await (await fetch(`/api/v1/reports/sales-by-employee?creatorId=${id}`,
        { credentials: "same-origin" })).json()).totals,
    creatorId);
    expect(Number(sales.paidValue) - Number(salesBefore.paidValue)).toBeCloseTo(30, 2);
    expect(Number(sales.pendingValue) - Number(salesBefore.pendingValue)).toBeCloseTo(85, 2);

    await manager.goto(`${service.origin}/reports/internal-vat?dateBasis=event`);
    await expect(manager.getByRole("heading", { name: "ملخص ضريبة القيمة المضافة الداخلي" }))
      .toBeVisible();
    await expect(manager.getByText("تخصيص السداد المسجل")).toBeVisible();
    const vatAfter = await manager.evaluate(async () =>
      (await (await fetch("/api/v1/reports/internal-vat?dateBasis=event",
        { credentials: "same-origin" })).json()).totals.paidGross as string);
    expect(Number(vatAfter) - Number(vatBefore)).toBeCloseTo(30, 2);
  } finally {
    await Promise.all([employeeContext.close(), cashierContext.close(), managerContext.close()]);
    await service.close();
  }
});
