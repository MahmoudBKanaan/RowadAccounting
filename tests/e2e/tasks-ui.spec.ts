import { expect, test, type BrowserContext, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";
import { createOrderWithTaskLines } from "./fixtures/task-order.mjs";

const PDF = Buffer.from("%PDF-1.7\nRowad disposable task design\n%%EOF\n");

async function login(context: BrowserContext, origin: string, username: string) {
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  return page;
}

async function createTask(page: Page, origin: string, title: string, withMockup: boolean) {
  const order = await createOrderWithTaskLines(page, 1);
  await page.goto(`${origin}/tasks/new?orderId=${order.id}`);
  await page.getByRole("group", { name: /بنود الطلب للمهمة/ }).getByRole("checkbox").check();
  await page.getByLabel("عنوان المهمة").fill(title);
  await page.getByLabel("مهلة التسليم (بالساعات)").fill("24");
  await page.getByLabel("الوصف").fill("وصف إنتاج تجريبي");
  await page.getByLabel("شروط التنفيذ").fill("شروط تنفيذ تجريبية");
  await page.getByLabel("تطبيق على فوركس").check();
  const picker = page.getByLabel("اختيار ملف واحد");
  await expect(picker).toBeEnabled();
  const designUpload = page.waitForResponse((response) =>
    response.url().endsWith("/api/v1/uploads") && response.request().method() === "POST");
  await picker.setInputFiles({ name: "design.pdf", mimeType: "application/pdf", buffer: PDF });
  expect((await designUpload).status()).toBe(201);
  await expect(page.getByText("رُفع مؤقتاً فقط.", { exact: false })).toHaveCount(1);
  if (withMockup) {
    await page.getByLabel("تصنيف الملف الجديد").selectOption("MOCKUP");
    const mockupUpload = page.waitForResponse((response) =>
      response.url().endsWith("/api/v1/uploads") && response.request().method() === "POST");
    await picker.setInputFiles({ name: "mockup.pdf", mimeType: "application/pdf", buffer: PDF });
    expect((await mockupUpload).status()).toBe(201);
    await expect(page.getByText("رُفع مؤقتاً فقط.", { exact: false })).toHaveCount(2);
  }
  await expect(page.getByRole("button", { name: "حفظ المهمة وربط الملفات" })).toBeEnabled();
  await page.getByRole("button", { name: "حفظ المهمة وربط الملفات" }).click();
  await expect(page).toHaveURL(/\/tasks\/[0-9a-f-]{36}$/);
  await expect(page.getByRole("heading", { name: title })).toBeVisible();
  const id = new URL(page.url()).pathname.split("/").at(-1)!;
  const detail = await page.evaluate(async (taskId) =>
    (await fetch(`/api/v1/tasks/${taskId}`, { credentials: "same-origin" })).json(), id);
  expect(detail.status).toBe("CREATED");
  expect(detail.lineOptions.map((option: { label: string }) => option.label))
    .toContain("تطبيق على فوركس");
  expect(detail.attachments.every((file: { orderLineId: string }) =>
    file.orderLineId === order.lines[0].id)).toBe(true);
  expect(detail.attachments).toHaveLength(withMockup ? 2 : 1);
  expect(detail.attachments[0].kind).toBe("DESIGN");
  if (withMockup) expect(detail.attachments[1].kind).toBe("MOCKUP");
  expect(detail.orderId).toBe(order.id);
  expect(detail.items.map((item: { orderLineId: string }) => item.orderLineId))
    .toEqual([order.lines[0].id]);
  expect(detail.grossTotal).toBeUndefined();
  return id;
}

test("employee creates tasks and a separate technician completes and fails through the Arabic queue", async ({ browser }) => {
  test.setTimeout(150_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const technicianContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const employee = await login(employeeContext, service.origin, "e2e_employee");
    const technician = await login(technicianContext, service.origin, "e2e_technician");
    await employee.goto(`${service.origin}/tasks`);
    const createLink = employee.getByRole("link", { name: "إنشاء مهمة ورفع ملفات التصميم" });
    await expect(createLink).toBeVisible();
    const createStyle = await createLink.evaluate((link) => {
      const style = getComputedStyle(link);
      return { radius: style.borderTopLeftRadius, shadow: style.boxShadow };
    });
    expect(createStyle.radius).toBe("24px");
    expect(createStyle.shadow).toContain("7px 18px");
    await expect(employee.getByRole("button", { name: "إظهار فلاتر المهام" }))
      .toBeVisible();
    const title = `مهمة إكمال تجريبية ${Date.now()}`;
    const taskId = await createTask(employee, service.origin, title, true);
    await expect(employee.getByRole("button", { name: "بدء التنفيذ" })).toHaveCount(0);
    await expect(employee.getByRole("link", { name: "تعديل المهمة ومرفقاتها" })).toBeVisible();
    await expect(employee.getByRole("link", { name: "تنزيل الملف" })).toHaveCount(2);

    await technician.goto(`${service.origin}/tasks`);
    const showFilters = technician.getByRole("button", { name: "إظهار فلاتر المهام" });
    await expect(showFilters).toHaveAttribute("aria-expanded", "false");
    await expect(technician.getByRole("region", { name: "فلاتر المهام" })).toBeHidden();
    await showFilters.click();
    await expect(technician.getByRole("button", { name: "الكل عدا المكتملة" }))
      .toHaveAttribute("aria-pressed", "true");
    await expect(technician.getByLabel("الفترة")).toHaveValue("LAST_7_DAYS");
    await expect(technician.getByRole("group", { name: "حالات المهام" }).getByRole("button"))
      .toHaveCount(6);
    await technician.getByRole("searchbox", { name: "ابحث برقم المهمة أو عنوانها" }).fill(title);
    const row = technician.getByRole("row", { name: new RegExp(title) });
    await expect(row).toBeVisible();
    await row.getByRole("link", { name: "عرض المهمة" }).click();
    await expect(technician.getByRole("button", { name: "بدء التنفيذ" })).toBeVisible();
    await expect(technician.getByRole("link", { name: "تعديل المهمة ومرفقاتها" })).toHaveCount(0);
    await technician.getByRole("button", { name: "بدء التنفيذ" }).click();
    await expect(technician.getByText("قيد التنفيذ", { exact: true })).toBeVisible();
    await expect(technician.locator(".task-detail__facts").getByText("فني اختبار"))
      .toBeVisible();
    await expect(technician.getByRole("button", { name: "بدء التنفيذ" })).toHaveCount(0);
    await expect(technician.getByRole("button", { name: "إكمال المهمة" })).toBeVisible();

    await technician.goto(`${service.origin}/tasks?status=IN_PROGRESS`);
    await technician.getByRole("button", { name: "إظهار فلاتر المهام" }).click();
    await technician.getByLabel("مهامي قيد التنفيذ").click();
    await expect(technician.getByLabel("مهامي قيد التنفيذ")).toBeChecked();
    await expect(technician.getByRole("row", { name: new RegExp(title) })).toBeVisible();
    await technician.goto(`${service.origin}/tasks/${taskId}`);
    await technician.getByRole("button", { name: "إكمال المهمة" }).click();
    const completeDialog = technician.getByRole("dialog", { name: "تأكيد إكمال المهمة" });
    await expect(completeDialog).toContainText("نهائياً");
    await completeDialog.getByRole("button", { name: "تأكيد الإكمال" }).click();
    await expect(technician.getByText("مكتملة", { exact: true })).toBeVisible();
    await expect(technician.getByRole("button", { name: "تسجيل فشل المهمة" })).toHaveCount(0);
    await technician.goto(`${service.origin}/tasks?status=COMPLETED&search=${encodeURIComponent(title)}`);
    await expect(technician.getByRole("row", { name: new RegExp(title) })).toBeVisible();

    const failTitle = `مهمة فشل تجريبية ${Date.now()}`;
    const failedId = await createTask(employee, service.origin, failTitle, false);
    await technician.goto(`${service.origin}/tasks/${failedId}`);
    await technician.getByRole("button", { name: "بدء التنفيذ" }).click();
    await expect(technician.getByRole("button", { name: "تسجيل فشل المهمة" })).toBeVisible();
    await technician.getByRole("button", { name: "تسجيل فشل المهمة" }).click();
    const failDialog = technician.getByRole("dialog", { name: "تسجيل فشل المهمة" });
    await expect(failDialog).toContainText("مهمة جديدة مستقلة");
    await failDialog.getByRole("button", { name: "تأكيد تسجيل الفشل" }).click();
    await expect(failDialog.getByRole("alert")).toContainText("اكتب سبباً واضحاً");
    await failDialog.getByLabel("سبب الفشل").fill("تعذر التنفيذ في الاختبار");
    await failDialog.getByRole("button", { name: "تأكيد تسجيل الفشل" }).click();
    await expect(technician.getByText("فاشلة", { exact: true })).toBeVisible();
    await expect(technician.getByText("تعذر التنفيذ في الاختبار")).toBeVisible();
    await expect(technician.getByRole("button", { name: "إكمال المهمة" })).toHaveCount(0);
    await technician.goto(`${service.origin}/tasks?status=FAILED&search=${encodeURIComponent(failTitle)}`);
    await expect(technician.getByRole("row", { name: new RegExp(failTitle) })).toBeVisible();
  } finally {
    await employeeContext.close();
    await technicianContext.close();
    await service.close();
  }
});
