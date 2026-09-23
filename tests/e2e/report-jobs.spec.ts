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

async function create(page: Page, token: string | null, key: string,
  filters: Record<string, string>) {
  return page.evaluate(async ({ token, key, filters }) => {
    const headers: Record<string, string> = { "Content-Type": "application/json",
      "Idempotency-Key": key };
    if (token) headers["X-CSRF-TOKEN"] = token;
    const response = await fetch("/api/v1/report-jobs", { method: "POST",
      credentials: "same-origin", headers,
      body: JSON.stringify({ type: "order-register", filters }) });
    return { status: response.status, body: await response.json(),
      location: response.headers.get("Location") };
  }, { token, key, filters });
}

test("report export creation is authorized, durable and idempotent over HTTPS",
  async ({ browser }) => {
    test.setTimeout(90_000);
    test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
      "Requires the disposable PostgreSQL/HTTPS service");
    const service = await startRealServiceOrigin();
    const managerContext = await browser.newContext({ ignoreHTTPSErrors: true });
    const technicianContext = await browser.newContext({ ignoreHTTPSErrors: true });
    try {
      const manager = await login(managerContext, service.origin, "e2e_manager");
      const technician = await login(technicianContext, service.origin, "e2e_technician");
      const filters = { dateBasis: "creation", from: "2099-03-01", to: "2099-03-01" };
      const key = crypto.randomUUID();
      expect((await create(manager, null, key, filters)).status).toBe(403);
      const token = await csrf(manager);
      const first = await create(manager, token, key, filters);
      expect(first.status).toBe(202);
      expect(first.body).toMatchObject({ state: "PENDING", rowCount: 0 });
      expect(first.body.id).toMatch(/^[0-9a-f-]{36}$/);
      expect(first.body.asOf).toBeTruthy();
      expect(first.location).toBe(`/api/v1/report-jobs/${first.body.id}`);
      const replay = await create(manager, token, key, filters);
      expect(replay.status).toBe(202);
      expect(replay.body.id).toBe(first.body.id);
      expect((await create(manager, token, key, { ...filters, to: "2099-03-02" })).status)
        .toBe(409);
      expect((await create(technician, await csrf(technician),
        crypto.randomUUID(), filters)).status).toBe(403);
    } finally {
      await Promise.all([managerContext.close(), technicianContext.close()]);
      await service.close();
    }
  });
