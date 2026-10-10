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

async function createTask(page: Page, title: string): Promise<string> {
  const order = await createOrderWithTaskLines(page, 1);
  const result = await page.evaluate(async ({ name, orderId, lineId }) => {
    const { token } = await (await fetch("/api/v1/auth/csrf")).json();
    const form = new FormData();
    form.append("file", new Blob(["%PDF-1.7\nDisposable sound test design\n%%EOF\n"],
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
  return result.body.id;
}

async function executeTask(page: Page, taskId: string, action: "start" | "complete" | "fail") {
  const result = await page.evaluate(async ({ id, step }) => {
    const { token } = await (await fetch("/api/v1/auth/csrf")).json();
    const response = await fetch(`/api/v1/tasks/${id}/${step}`, { method: "POST",
      headers: { "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID(),
        ...(step === "fail" ? { "Content-Type": "application/json" } : {}) },
      ...(step === "fail" ? { body: JSON.stringify({ failureReason: "اختبار تنبيه الفشل" }) } : {}) });
    return { status: response.status, body: await response.json() };
  }, { id: taskId, step: action });
  expect(result.status, JSON.stringify(result.body)).toBe(200);
}

test("default task sounds reach technician on creation and creator on completion", async ({ browser }) => {
  test.setTimeout(240_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const technicianContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const spyAudio = () => {
      const state = window as typeof window & { rowadSoundCalls?: string[] };
      state.rowadSoundCalls = [];
    // Observe playback routing without relying on the test PC's speakers.
      (window as any).Audio = class {
        src: string; preload = ""; currentTime = 0;
        constructor(src: string) { this.src = src; }
        pause() {}
        async play() { state.rowadSoundCalls!.push(this.src); }
      };
    };
    await employeeContext.addInitScript(spyAudio);
    await technicianContext.addInitScript(spyAudio);
    const employee = await login(employeeContext, service.origin, "e2e_employee");
    const technician = await login(technicianContext, service.origin, "e2e_technician");
    await employee.getByRole("link", { name: "حسابي" }).click();
    await technician.getByRole("link", { name: "حسابي" }).click();
    // Sound starts inactive; activation requires an explicit browser gesture.
    for (const page of [employee, technician]) {
      await expect(page.getByRole("button", { name: "تفعيل التنبيهات الصوتية", exact: true }))
        .toHaveAttribute("aria-pressed", "false");
      await page.getByRole("button", { name: "تفعيل التنبيهات الصوتية", exact: true }).click();
      // This legacy routing test uses Audio spies. Native decode/playback is
      // qualified separately by tests/release/audio-notifications.mjs.
      await expect.poll(() => page.evaluate(() => (window as any).rowadSoundCalls.length)).toBe(1);
      await page.evaluate(() => { (window as any).rowadSoundCalls = []; });
    }
    await expect(employee.getByRole("button", { name: "إيقاف التنبيهات الصوتية" }))
      .toHaveAttribute("aria-pressed", "true");
    await expect(technician.getByRole("button", { name: "إيقاف التنبيهات الصوتية" }))
      .toHaveAttribute("aria-pressed", "true");
    expect(await technician.evaluate(() => (window as any).rowadSoundCalls.length)).toBe(0);

    const completedTask = await createTask(employee, `تنبيه صوتي مباشر ${Date.now()}`);
    await expect.poll(() => technician.evaluate(() => (window as any).rowadSoundCalls.length),
      { timeout: 30_000 })
      .toBe(1);
    expect(await employee.evaluate(() => (window as any).rowadSoundCalls.length)).toBe(0);
    await technician.waitForTimeout(1_000); // the duplicate technician-role hint must stay silent
    expect(await technician.evaluate(() => (window as any).rowadSoundCalls.length)).toBe(1);

    await executeTask(technician, completedTask, "start");
    expect(await technician.evaluate(() => (window as any).rowadSoundCalls.length)).toBe(1);
    await executeTask(technician, completedTask, "complete");
    await expect.poll(() => employee.evaluate(() => (window as any).rowadSoundCalls.length),
      { timeout: 30_000 })
      .toBe(1);
    expect(await technician.evaluate(() => (window as any).rowadSoundCalls.length)).toBe(1);
    expect(await employee.evaluate(() => (window as any).rowadSoundCalls[0]
      .includes("task-completed.wav?v="))).toBe(true);
    const failedTask = await createTask(employee, `تنبيه فشل مباشر ${Date.now()}`);
    await expect.poll(() => technician.evaluate(() => (window as any).rowadSoundCalls.length),
      { timeout: 30_000 })
      .toBe(2);
    await executeTask(technician, failedTask, "start");
    await executeTask(technician, failedTask, "fail");
    await expect.poll(() => employee.evaluate(() => (window as any).rowadSoundCalls.length),
      { timeout: 30_000 })
      .toBe(2);
    expect(await employee.evaluate(() => (window as any).rowadSoundCalls[1]
      .includes("task-failed.wav?v="))).toBe(true);

    service.pauseEventStreams();
    await expect(technician.getByText(/انقطع بث التحديثات المباشرة|التحديث المباشر غير متاح/))
      .toBeVisible({ timeout: 10_000 });
    await createTask(employee, `تنبيه في انقطاع ${Date.now()}`);
    await technician.waitForTimeout(1_500);
    service.resumeEventStreams();
    await expect(technician.getByText("وصلت تنبيهات أثناء انقطاع الاتصال", { exact: false }))
      .toBeVisible({ timeout: 15_000 });
    await expect(technician.locator(".event-connection")).toHaveCount(0, { timeout: 20_000 });
    expect(await technician.evaluate(() => (window as any).rowadSoundCalls.length)).toBe(2);

    await createTask(employee, `تنبيه بعد العودة ${Date.now()}`);
    await expect.poll(() => technician.evaluate(() => (window as any).rowadSoundCalls.length),
      { timeout: 30_000 })
      .toBe(3);
    expect(await technician.evaluate(() => (window as any).rowadSoundCalls.every(
      (source: string) => source.includes("task-new.wav?v=")))).toBe(true);
  } finally {
    await Promise.all([employeeContext.close(), technicianContext.close()]);
    await service.close();
  }
});
