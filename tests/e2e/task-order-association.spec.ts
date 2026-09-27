import { expect, test } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";
import { createOrderWithTaskLines } from "./fixtures/task-order.mjs";

const PDF = Buffer.from("%PDF-1.7\nOrder linked task design\n%%EOF\n");

test("task items come only from one saved order and each line is claimed once", async ({ browser }) => {
  test.setTimeout(150_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const technicianContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    async function login(context: typeof employeeContext, username: string) {
      const page = await context.newPage();
      await page.goto(service.origin);
      await page.getByLabel("اسم المستخدم").fill(username);
      await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.locator(".topbar__identity strong")).toBeVisible();
      return page;
    }
    const employee = await login(employeeContext, "e2e_employee");
    const technician = await login(technicianContext, "e2e_technician");
    const order = await createOrderWithTaskLines(employee, 3);
    await employee.goto(`${service.origin}/orders/${order.id}`);
    await employee.getByRole("link", { name: "إنشاء مهمة من بنود هذا الطلب" }).click();
    await expect(employee.getByRole("combobox", { name: "الطلب" })).toHaveValue(order.id);
    await expect(employee.locator(".task-editor__form > .task-editor__card")).toHaveCount(5);
    await expect(employee.locator(".task-editor__form > .task-editor__card h2"))
      .toHaveText(["تفاصيل المهمة", "الطلب وبنوده", "بنود الطلب للمهمة",
        "خيارات التطبيق", "ملفات التصميم"]);
    await expect(employee.getByText("ابحث برقم الطلب أو اسم العميل")).toHaveCount(0);
    const orderChoice = employee.getByRole("combobox", { name: "الطلب" })
      .locator(`option[value="${order.id}"]`);
    await expect(orderChoice).toContainText(order.lines[0].nameAr);
    await expect(orderChoice).toContainText(order.lines[1].nameAr);
    const lineChecks = employee.getByRole("group", { name: /بنود الطلب للمهمة/ })
      .getByRole("checkbox");
    await expect(lineChecks).toHaveCount(3);
    await lineChecks.nth(0).check();
    await lineChecks.nth(1).check();
    const optionGroups = employee.locator(".task-editor__options .task-editor__line-group");
    await expect(optionGroups).toHaveCount(2);
    await optionGroups.first().getByRole("checkbox", { name: "تطبيق على فوركس" }).check();
    await expect(optionGroups.nth(1).getByRole("checkbox", { name: "تطبيق على فوركس" }))
      .not.toBeChecked();
    await employee.getByLabel("عنوان المهمة").fill("مهمة مرتبطة ببندين");
    await employee.getByLabel("مهلة التسليم (بالساعات)").fill("2");
    const picker = employee.getByLabel("اختيار ملف واحد").first();
    await expect(picker).toBeEnabled();
    await picker.setInputFiles({
      name: "design.pdf", mimeType: "application/pdf", buffer: PDF,
    });
    await expect(employee.getByText("رُفع مؤقتاً فقط.", { exact: false }))
      .toBeVisible({ timeout: 30_000 });
    await employee.getByLabel("تصنيف الملف الجديد").nth(1).selectOption("MOCKUP");
    await employee.getByLabel("اختيار ملف واحد").nth(1).setInputFiles({
      name: "second-item.pdf", mimeType: "application/pdf", buffer: PDF,
    });
    await expect(employee.getByText("رُفع مؤقتاً فقط.", { exact: false }))
      .toHaveCount(2, { timeout: 30_000 });
    await employee.getByRole("button", { name: "حفظ المهمة وربط الملفات" }).click();
    await expect(employee).toHaveURL(/\/tasks\/[0-9a-f-]{36}$/);
    const taskId = new URL(employee.url()).pathname.split("/").at(-1)!;
    const employeeDetail = await employee.evaluate(async (id) =>
      (await (await fetch(`/api/v1/tasks/${id}`)).json()), taskId);
    expect(employeeDetail.orderId).toBe(order.id);
    expect(employeeDetail.deliveryHours).toBe(2);
    expect(Date.parse(employeeDetail.deliveryDeadlineAt) - Date.parse(employeeDetail.createdAt))
      .toBe(2 * 60 * 60 * 1000);
    expect(employeeDetail.items.map((item: { orderLineId: string }) => item.orderLineId))
      .toEqual(order.lines.slice(0, 2).map((item: { id: string }) => item.id));
    expect(employeeDetail.items[0].quantity).toBe(order.lines[0].quantity);
    expect(employeeDetail.items[0].grossAmount).toBe(order.lines[0].grossAfterDiscount);
    expect(employeeDetail.items[0].note).toBe(order.lines[0].note);
    expect(employeeDetail.attachments.map((file: { orderLineId: string }) => file.orderLineId))
      .toEqual([order.lines[0].id, order.lines[1].id]);
    expect(employeeDetail.lineOptions).toEqual(expect.arrayContaining([
      expect.objectContaining({ orderLineId: order.lines[0].id, code: "FOREX" }),
    ]));

    await technician.goto(`${service.origin}/tasks/${taskId}`);
    await expect(technician.getByRole("heading", { name: "بنود الطلب المرتبطة" })).toBeVisible();
    const technicianDetail = await technician.evaluate(async (id) =>
      (await (await fetch(`/api/v1/tasks/${id}`)).json()), taskId);
    expect(technicianDetail.items).toHaveLength(2);
    expect(technicianDetail.items[0].grossAmount).toBeNull();
    expect(technicianDetail.items[0].quantity).toBe(order.lines[0].quantity);

    const rejected = await employee.evaluate(async ({ orderId, claimed, remaining }) => {
      const { token } = await (await fetch("/api/v1/auth/csrf")).json();
      async function send(orderLineIds: string[], chosenOrder = orderId) {
        const form = new FormData();
        form.append("file", new Blob(["%PDF-1.7\nSecond design\n%%EOF\n"],
          { type: "application/pdf" }), "second.pdf");
        const upload = await fetch("/api/v1/uploads", { method: "POST",
          headers: { "X-CSRF-TOKEN": token }, body: form });
        const staged = await upload.json();
        const response = await fetch("/api/v1/tasks", { method: "POST",
          headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": token,
            "Idempotency-Key": crypto.randomUUID() },
          body: JSON.stringify({ title: "مهمة ثانية", description: null, conditions: null,
            applicationOptions: [], orderId: chosenOrder, orderLineIds, deliveryHours: 48,
            attachments: [{ uploadId: staged.uploadId, kind: "DESIGN", position: 1,
              orderLineId: orderLineIds[0] ?? null }] }),
        });
        return { status: response.status, body: await response.json() };
      }
      const duplicate = await send([claimed]);
      const invented = await send([crypto.randomUUID()]);
      const missing = await send([]);
      const valid = await send([remaining]);
      const orderDelete = await fetch(`/api/v1/orders/${orderId}`, { method: "DELETE",
        headers: { "X-CSRF-TOKEN": token, "If-Match": '"0"' } });
      return { duplicate, invented, missing, valid, orderDelete: orderDelete.status };
    }, { orderId: order.id, claimed: order.lines[0].id, remaining: order.lines[2].id });
    expect(rejected.duplicate.status).toBe(409);
    expect(rejected.invented.status).toBe(409);
    expect(rejected.missing.status).toBe(422);
    expect(rejected.valid.status).toBe(201);
    expect(rejected.orderDelete).toBe(409);
    await technician.goto(`${service.origin}/tasks?status=CREATED`);
    await expect(technician.getByText("المهام الأقرب لموعد التسليم تظهر أولاً.")).toBeVisible();
    const priority = await technician.evaluate(async (creatorId) =>
      (await (await fetch(`/api/v1/tasks?status=CREATED&deadlinePriority=true&size=100&creatorId=${creatorId}`))
        .json()).items, employeeDetail.createdBy);
    const urgentIndex = priority.findIndex((task: { id: string }) => task.id === taskId);
    const slowIndex = priority.findIndex((task: { id: string }) =>
      task.id === rejected.valid.body.id);
    expect(urgentIndex).toBeGreaterThanOrEqual(0);
    expect(slowIndex).toBeGreaterThan(urgentIndex);
    const items = await employee.evaluate(async (orderId) =>
      (await (await fetch(`/api/v1/tasks/order-items?orderId=${orderId}`)).json()), order.id);
    expect(items.every((item: { available: boolean }) => !item.available)).toBe(true);
  } finally {
    await employeeContext.close();
    await technicianContext.close();
    await service.close();
  }
});
