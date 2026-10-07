import { expect, test, type BrowserContext, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";
import { createOrderWithTaskLines } from "./fixtures/task-order.mjs";

async function login(context: BrowserContext, origin: string, username: string): Promise<Page> {
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  return page;
}

async function createTask(page: Page, title: string): Promise<void> {
  const order = await createOrderWithTaskLines(page, 1);
  const result = await page.evaluate(async ({ name, orderId, lineId }) => {
    const { token } = await (await fetch("/api/v1/auth/csrf")).json();
    const form = new FormData();
    form.append("file", new Blob(["%PDF-1.7\nDisposable fallback design\n%%EOF\n"],
      { type: "application/pdf" }), "design.pdf");
    const upload = await fetch("/api/v1/uploads", { method: "POST",
      headers: { "X-CSRF-TOKEN": token }, body: form });
    const staged = await upload.json();
    if (upload.status !== 201) return { status: upload.status, body: staged };
    const response = await fetch("/api/v1/tasks", { method: "POST",
      headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": token,
        "Idempotency-Key": crypto.randomUUID() },
      body: JSON.stringify({ title: name, description: null, conditions: null,
        applicationOptions: [], orderId, orderLineIds: [lineId], deliveryHours: 24,
        attachments: [{ uploadId: staged.uploadId, orderLineId: lineId,
          kind: "DESIGN", position: 1 }] }) });
    return { status: response.status, body: await response.json() };
  }, { name: title, orderId: order.id, lineId: order.lines[0].id });
  expect(result.status, JSON.stringify(result.body)).toBe(201);
}

test("failed SSE falls back to background 15-second scoped polling and stops on recovery", async ({ browser }) => {
  test.setTimeout(150_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const technicianContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    await technicianContext.addInitScript(() => {
      (window as any).rowadSoundCalls = [];
      (window as any).Audio = class {
        src: string; preload = ""; currentTime = 0;
        constructor(src: string) { this.src = src; }
        pause() {}
        async play() { (window as any).rowadSoundCalls.push(this.src); }
      };
    });
    const employee = await login(employeeContext, service.origin, "e2e_employee");
    const technician = await login(technicianContext, service.origin, "e2e_technician");
    const title = `مهمة احتياطية ${Date.now()}`;
    await technician.goto(`${service.origin}/tasks?search=${encodeURIComponent(title)}`);
    await expect(technician.getByText("لا توجد مهام مطابقة", { exact: false })).toBeVisible();
    await technician.getByRole("link", { name: "حسابي" }).click();
    const activate = technician.getByRole("button", { name: "تفعيل التنبيهات الصوتية" });
    if (await activate.isVisible()) await activate.click();
    await technician.goBack();
    await expect(technician.getByText("لا توجد مهام مطابقة", { exact: false })).toBeVisible();
    const initialSounds = await technician.evaluate(() => (window as any).rowadSoundCalls.length);
    const taskRequests: string[] = [];
    technician.on("request", (request) => {
      if (new URL(request.url()).pathname === "/api/v1/tasks") {
        taskRequests.push(request.headers()["x-rowad-activity"] ?? "missing");
      }
    });

    service.pauseEventStreams();
    await expect(technician.getByText("تُحدّث البيانات المسموح بها كل ١٥ ثانية", { exact: false }))
      .toBeVisible({ timeout: 10_000 });
    const beforeCreate = taskRequests.length;
    await createTask(employee, title);
    await expect(technician.getByRole("row", { name: new RegExp(title) }))
      .toBeVisible({ timeout: 18_000 });
    expect(taskRequests.length).toBeGreaterThan(beforeCreate);
    expect(taskRequests.every((activity) => activity === "background")).toBe(true);
    expect(await technician.evaluate(() => (window as any).rowadSoundCalls.length))
      .toBe(initialSounds);

    service.resumeEventStreams();
    await expect(technician.locator(".event-connection")).toHaveCount(0, { timeout: 20_000 });
    await technician.waitForTimeout(1_000); // allow the one ready reconciliation
    const afterReady = taskRequests.length;
    await technician.waitForTimeout(16_000);
    expect(taskRequests.length).toBe(afterReady); // no 15-second fallback timer remains
    expect(await technician.evaluate(() => (window as any).rowadSoundCalls.length))
      .toBe(initialSounds); // replay/polling never causes a delayed sound
  } finally {
    await Promise.all([employeeContext.close(), technicianContext.close()]);
    await service.close();
  }
});
