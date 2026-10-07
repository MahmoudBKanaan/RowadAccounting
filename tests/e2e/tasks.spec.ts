import { expect, test, type BrowserContext, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";
import { createOrderWithTaskLines } from "./fixtures/task-order.mjs";

const PDF = Buffer.from("%PDF-1.7\nDisposable task acceptance design\n%%EOF\n");

async function login(context: BrowserContext, origin: string, username: string): Promise<Page> {
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  return page;
}

async function read(page: Page, path: string) {
  return page.evaluate(async (target) => {
    const response = await fetch(target, { credentials: "same-origin" });
    return { status: response.status, body: response.headers.get("content-type")?.includes("json")
      ? await response.json() : await response.text() };
  }, path);
}

async function command(page: Page, method: string, path: string, body?: unknown,
    version?: number) {
  return page.evaluate(async ({ method, path, body, version }) => {
    const tokenResponse = await fetch("/api/v1/auth/csrf", { credentials: "same-origin" });
    const { token } = await tokenResponse.json();
    const headers: Record<string, string> = { "X-CSRF-TOKEN": token,
      "Idempotency-Key": crypto.randomUUID() };
    if (body !== undefined) headers["Content-Type"] = "application/json";
    if (version !== undefined) headers["If-Match"] = `"${version}"`;
    const response = await fetch(path, { method, credentials: "same-origin", headers,
      body: body === undefined ? undefined : JSON.stringify(body) });
    return { status: response.status, body: response.headers.get("content-type")?.includes("json")
      ? await response.json() : await response.text() };
  }, { method, path, body, version });
}

test("task ownership, all seven options and post-claim locks survive direct browser requests", async ({ browser }) => {
  test.setTimeout(150_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const contexts = await Promise.all(Array.from({ length: 5 }, () =>
    browser.newContext({ ignoreHTTPSErrors: true })));
  try {
    // The real login throttle is shared by loopback IP; stagger test accounts.
    const employee = await login(contexts[0], service.origin, "e2e_employee");
    const cashier = await login(contexts[1], service.origin, "e2e_cashier");
    const technician = await login(contexts[2], service.origin, "e2e_technician");
    const manager = await login(contexts[3], service.origin, "e2e_manager");
    const otherCreator = await login(contexts[4], service.origin, "e2e_manager_employee");
    const optionResponse = await read(employee, "/api/v1/tasks/options");
    expect(optionResponse.status).toBe(200);
    const options = optionResponse.body as { code: string; label: string }[];
    expect(options).toHaveLength(7);
    const title = `قبول مهمة مستقلة ${Date.now()}`;
    const order = await createOrderWithTaskLines(employee, 1);
    await employee.goto(`${service.origin}/tasks/new?orderId=${order.id}`);
    await employee.getByRole("group", { name: /بنود الطلب للمهمة/ })
      .getByRole("checkbox").check();
    await employee.getByLabel("عنوان المهمة").fill(title);
    await employee.getByLabel("مهلة التسليم (بالساعات)").fill("24");
    await employee.getByLabel("شروط التنفيذ").fill("شروط قبول محفوظة");
    for (const option of options) await employee.getByLabel(option.label).check();
    const upload = employee.getByLabel("اختيار ملف واحد");
    await expect(upload).toBeEnabled();
    const designUpload = employee.waitForResponse((response) =>
      response.url().endsWith("/api/v1/uploads") && response.request().method() === "POST");
    await upload.setInputFiles({ name: "design.pdf", mimeType: "application/pdf", buffer: PDF });
    expect((await designUpload).status()).toBe(201);
    await expect(employee.getByText("رُفع مؤقتاً فقط.", { exact: false })).toHaveCount(1);
    await employee.getByLabel("تصنيف الملف الجديد").selectOption("MOCKUP");
    const mockupUpload = employee.waitForResponse((response) =>
      response.url().endsWith("/api/v1/uploads") && response.request().method() === "POST");
    await upload.setInputFiles({ name: "mockup.pdf", mimeType: "application/pdf", buffer: PDF });
    expect((await mockupUpload).status()).toBe(201);
    await expect(employee.getByText("رُفع مؤقتاً فقط.", { exact: false })).toHaveCount(2);
    await employee.getByRole("button", { name: "حفظ المهمة وربط الملفات" }).click();
    await expect(employee).toHaveURL(/\/tasks\/[0-9a-f-]{36}$/);
    const taskId = new URL(employee.url()).pathname.split("/").at(-1)!;
    const path = `/api/v1/tasks/${taskId}`;
    const saved = await read(employee, path);
    expect(saved.status).toBe(200);
    expect(saved.body.status).toBe("CREATED");
    expect(saved.body.conditions).toBe("شروط قبول محفوظة");
    expect(saved.body.applicationOptions).toHaveLength(0);
    expect(saved.body.lineOptions).toHaveLength(7);
    expect(new Set(saved.body.lineOptions.map((item: { label: string }) => item.label)))
      .toEqual(new Set(options.map((item) => item.label)));
    expect(saved.body.lineOptions.every((item: { orderLineId: string }) =>
      item.orderLineId === order.lines[0].id)).toBe(true);
    expect(saved.body.attachments.map((item: { kind: string }) => item.kind))
      .toEqual(["DESIGN", "MOCKUP"]);
    expect(saved.body.attachments.every((item: { orderLineId: string }) =>
      item.orderLineId === order.lines[0].id)).toBe(true);
    expect(saved.body.orderId).toBe(order.id);
    expect(saved.body.items[0].orderLineId).toBe(order.lines[0].id);
    expect(saved.body.paymentStatus).toBeUndefined();

    const currentDraft = { title: "تعديل قبل البدء", description: "وصف قبول",
      conditions: "شروط قبول محفوظة", applicationOptions: options.map((item) => item.code),
      attachments: saved.body.attachments.map((item: { id: string; kind: string;
        position: number }) => ({ retainedFileId: item.id, kind: item.kind,
        position: item.position })) };
    expect((await command(otherCreator, "PUT", path, currentDraft, 0)).status).toBe(403);
    expect((await command(otherCreator, "DELETE", path, undefined, 0)).status).toBe(403);
    const cashierRead = await read(cashier, path);
    expect(cashierRead.status).toBe(200);
    expect(cashierRead.body.id).toBe(taskId);
    expect((await read(cashier,
      `/api/v1/files/${saved.body.attachments[0].id}/download`)).status).toBe(200);
    expect((await read(technician, "/api/v1/orders")).status).toBe(403);
    expect((await read(technician, "/api/v1/reports")).status).toBe(403);
    await technician.goto(service.origin);
    await expect(technician.locator(".navigation__item").filter({ hasText: "الطلبات" }))
      .toHaveCount(0);
    expect((await command(manager, "POST", `${path}/start`)).status).toBe(403);

    expect((await command(technician, "POST", `${path}/start`)).status).toBe(200);
    const started = await read(employee, path);
    expect(started.body.status).toBe("IN_PROGRESS");
    await employee.goto(`${service.origin}/tasks/${taskId}`);
    await expect(employee.getByRole("link", { name: "تعديل المهمة ومرفقاتها" }))
      .toHaveCount(0);
    await employee.goto(`${service.origin}/tasks/${taskId}/edit`);
    await expect(employee.getByText("هذه المهمة مقفلة أو لا تملك حق تعديلها."))
      .toBeVisible();
    await expect(employee.getByLabel("اختيار ملف واحد")).toBeDisabled();
    expect((await command(employee, "PUT", path, currentDraft, started.body.version)).status)
      .toBe(409);
    expect((await command(employee, "DELETE", path, undefined, started.body.version)).status)
      .toBe(409);
    expect((await command(manager, "POST", `${path}/complete`)).status).toBe(403);
    expect((await command(otherCreator, "POST", `${path}/complete`)).status).toBe(403);
    expect((await command(technician, "POST", `${path}/complete`)).status).toBe(200);
    const terminal = await read(employee, path);
    expect(terminal.body.status).toBe("COMPLETED");
    expect(terminal.body.title).toBe(title);
    expect(terminal.body.attachments).toEqual(saved.body.attachments);
    expect((await command(technician, "POST", `${path}/start`)).status).toBe(409);
    expect((await command(technician, "POST", `${path}/fail`,
      { failureReason: "محاولة عكس" })).status).toBe(409);
    expect((await command(employee, "PUT", path, currentDraft, terminal.body.version)).status)
      .toBe(409);
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await service.close();
  }
});
