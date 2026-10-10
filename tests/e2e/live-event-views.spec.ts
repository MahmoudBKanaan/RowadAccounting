import { expect, test, type BrowserContext, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";
import { createOrderWithTaskLines } from "./fixtures/task-order.mjs";

// The functional view test tolerates the disposable host's PDF and DB load;
// the separate live-events case records actual delivery latency for NFR05.
const live = expect.configure({ timeout: 15_000 });

async function login(context: BrowserContext, origin: string, username: string): Promise<Page> {
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  return page;
}

test("cross-session order and task views refetch only permitted API data", async ({ browser }) => {
  test.setTimeout(180_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const contexts = await Promise.all(Array.from({ length: 4 }, () =>
    browser.newContext({ ignoreHTTPSErrors: true })));
  try {
    const employee = await login(contexts[0], service.origin, "e2e_employee");
    const cashier = await login(contexts[1], service.origin, "e2e_cashier");
    const manager = await login(contexts[2], service.origin, "e2e_manager");
    const technician = await login(contexts[3], service.origin, "e2e_technician");
    const technicianFinancialRequests: string[] = [];
    technician.on("request", (request) => {
      if (/\/api\/v1\/(orders|invoices|receipts|reports)/.test(request.url())) {
        technicianFinancialRequests.push(request.url());
      }
    });

    const customer = `عميل بث مباشر ${Date.now()}`;
    await cashier.goto(`${service.origin}/orders?search=${encodeURIComponent(customer)}`);
    await expect(cashier.getByText("لا توجد طلبات مطابقة لهذه الفلاتر.")).toBeVisible();
    const created = await employee.evaluate(async (name) => {
      const { token } = await (await fetch("/api/v1/auth/csrf")).json();
      const response = await fetch("/api/v1/orders", { method: "POST",
        headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": token,
          "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ customerName: name, customerPhone: "0512345678", pricingMode: "CATALOG",
          discountPercent: 0, items: [{
            catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "1.000" }] }) });
      return { status: response.status, body: await response.json() };
    }, customer);
    expect(created.status).toBe(201);
    const orderId = created.body.id as string;
    const row = cashier.getByRole("row", { name: new RegExp(customer) });
    await live(row).toBeVisible(); // no navigation/reload after create
    await employee.goto(`${service.origin}/orders/${orderId}`);
    await manager.goto(`${service.origin}/orders/${orderId}`);
    await expect(manager.locator(".order-detail__facts")).toContainText("عرض سعر");
    await expect(row).toContainText("عرض سعر");

    const payment = await cashier.evaluate(async (id) => {
      const { token } = await (await fetch("/api/v1/auth/csrf")).json();
      return (await fetch(`/api/v1/orders/${id}/payment`, { method: "POST",
        headers: { "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() } })).status;
    }, orderId);
    expect(payment).toBe(200);
    await live(employee.locator(".order-detail__facts .status-badge")).toContainText("مدفوع");
    await live(row.locator(".status-badge")).toContainText("مدفوع");
    await live(manager.locator(".order-detail__facts")).toContainText("فاتورة ضريبية");
    await live(row).toContainText("فاتورة ضريبية");

    const refund = await manager.evaluate(async (id) => {
      const { token } = await (await fetch("/api/v1/auth/csrf")).json();
      return (await fetch(`/api/v1/orders/${id}/refund`, { method: "POST",
        headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": token,
          "Idempotency-Key": crypto.randomUUID() }, body: JSON.stringify({ note: null }) })).status;
    }, orderId);
    expect(refund).toBe(200);
    await live(employee.locator(".order-detail__facts .status-badge")).toContainText("مسترد");
    await live(row.locator(".status-badge")).toContainText("مسترد");

    const title = `مهمة بث مباشر ${Date.now()}`;
    await technician.goto(`${service.origin}/tasks?search=${encodeURIComponent(title)}`);
    await expect(technician.getByText("لا توجد مهام مطابقة", { exact: false })).toBeVisible();
    const taskOrder = await createOrderWithTaskLines(employee, 1);
    const task = await employee.evaluate(async ({ name, orderId, lineId }) => {
      const { token } = await (await fetch("/api/v1/auth/csrf")).json();
      const form = new FormData();
      form.append("file", new Blob(["%PDF-1.7\nDisposable live-view design\n%%EOF\n"],
        { type: "application/pdf" }), "design.pdf");
      const uploaded = await fetch("/api/v1/uploads", { method: "POST",
        headers: { "X-CSRF-TOKEN": token }, body: form });
      const staged = await uploaded.json();
      if (uploaded.status !== 201) return { status: uploaded.status, body: staged };
      const response = await fetch("/api/v1/tasks", { method: "POST",
        headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": token,
          "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ title: name, description: null, conditions: null,
          applicationOptions: [], orderId, orderLineIds: [lineId], deliveryHours: 24,
          attachments: [{ uploadId: staged.uploadId, orderLineId: lineId,
            kind: "DESIGN", position: 1 }] }) });
      return { status: response.status, body: await response.json() };
    }, { name: title, orderId: taskOrder.id, lineId: taskOrder.lines[0].id });
    expect(task.status, JSON.stringify(task.body)).toBe(201);
    const taskId = task.body.id as string;
    const taskRow = technician.getByRole("row", { name: new RegExp(title) });
    await live(taskRow).toBeVisible(); // no navigation/reload after create
    await employee.goto(`${service.origin}/tasks/${taskId}`);
    await taskRow.getByRole("link", { name: "عرض المهمة" }).click();
    await technician.getByRole("button", { name: "بدء التنفيذ" }).click();
    await live(employee.locator(".task-detail__heading .status-badge"))
      .toContainText("قيد التنفيذ");
    await technician.getByRole("button", { name: "إكمال المهمة" }).click();
    await technician.getByRole("dialog", { name: "تأكيد إكمال المهمة" })
      .getByRole("button", { name: "تأكيد الإكمال" }).click();
    await live(employee.locator(".task-detail__heading .status-badge"))
      .toContainText("مكتملة");
    expect(technicianFinancialRequests).toEqual([]);

    await employee.getByRole("button", { name: "تسجيل الخروج" }).click();
    await expect(employee.getByLabel("اسم المستخدم")).toBeVisible();
    expect(await employee.evaluate(() => Object.keys(sessionStorage).filter((key) =>
      key.startsWith("rowad.events.lastSeen.")))).toEqual([]);
    await employee.getByLabel("اسم المستخدم").fill("e2e_technician");
    await employee.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
    await employee.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(employee.locator(".topbar__identity strong")).toBeVisible();
    await employee.goto(`${service.origin}/orders/${orderId}`);
    await expect(employee.getByRole("heading", { name: "غير مصرح بالوصول" })).toBeVisible();
    await expect(employee.getByText(customer)).toHaveCount(0);
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await service.close();
  }
});
