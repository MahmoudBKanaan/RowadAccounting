import { expect, test, type BrowserContext, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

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
  const result = await page.evaluate(async (name) => {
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
        applicationOptions: [], attachments: [{ uploadId: staged.uploadId,
          kind: "DESIGN", position: 1 }] }) });
    return { status: response.status, body: await response.json() };
  }, title);
  expect(result.status, JSON.stringify(result.body)).toBe(201);
  return result.body.id;
}

test("activated task sound plays once; reconnect backlog is summarized without a burst", async ({ browser }) => {
  test.setTimeout(150_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const technicianContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    await technicianContext.addInitScript(() => {
      const state = window as typeof window & { rowadSoundCalls?: string[] };
      state.rowadSoundCalls = [];
      // Test-only playback spy; no unapproved sound file is packaged here.
      (window as any).Audio = class {
        src: string; preload = ""; currentTime = 0;
        constructor(src: string) { this.src = src; }
        pause() {}
        async play() { state.rowadSoundCalls!.push(this.src); }
      };
    });
    const employee = await login(employeeContext, service.origin, "e2e_employee");
    const technician = await login(technicianContext, service.origin, "e2e_technician");
    await technician.getByRole("button", { name: "تفعيل التنبيهات الصوتية" }).click();
    await expect(technician.getByRole("button", { name: "التنبيهات الصوتية مفعّلة" }))
      .toHaveAttribute("aria-pressed", "true");
    expect(await technician.evaluate(() => (window as any).rowadSoundCalls.length)).toBe(1);

    await createTask(employee, `تنبيه صوتي مباشر ${Date.now()}`);
    await expect.poll(() => technician.evaluate(() => (window as any).rowadSoundCalls.length))
      .toBe(2);
    await technician.waitForTimeout(1_000); // the duplicate technician-role hint must stay silent
    expect(await technician.evaluate(() => (window as any).rowadSoundCalls.length)).toBe(2);

    service.pauseEventStreams();
    await expect(technician.getByText(/انقطع بث التحديثات المباشرة|التحديث المباشر غير متاح/))
      .toBeVisible({ timeout: 10_000 });
    await createTask(employee, `تنبيه في انقطاع ${Date.now()}`);
    await technician.waitForTimeout(1_500);
    service.resumeEventStreams();
    await expect(technician.getByText("وصلت تنبيهات أثناء انقطاع الاتصال", { exact: false }))
      .toBeVisible({ timeout: 15_000 });
    expect(await technician.evaluate(() => (window as any).rowadSoundCalls.length)).toBe(2);

    await createTask(employee, `تنبيه بعد العودة ${Date.now()}`);
    await expect.poll(() => technician.evaluate(() => (window as any).rowadSoundCalls.length))
      .toBe(3);
    expect(await technician.evaluate(() => (window as any).rowadSoundCalls.every(
      (source: string) => source.includes("task-new.wav?v=")))).toBe(true);
  } finally {
    await Promise.all([employeeContext.close(), technicianContext.close()]);
    await service.close();
  }
});
