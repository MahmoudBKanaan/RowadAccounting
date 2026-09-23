import { expect, test } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("protected manager sees sanitized read-only system status over HTTPS", async ({ browser }) => {
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the disposable PostgreSQL/HTTPS backend started by test.ps1");
  const service = await startRealServiceOrigin();
  const managerContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const customContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    for (const [context, username] of [[managerContext, "e2e_manager"],
      [employeeContext, "e2e_employee"],
      [customContext, "e2e_custom"]] as const) {
      const page = await context.newPage();
      await page.goto(service.origin);
      await page.getByLabel("اسم المستخدم").fill(username);
      await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.locator(".topbar__identity strong")).toBeVisible();
      await page.goto(`${service.origin}/admin/operations`);
      if (username === "e2e_manager") {
        await expect(page.getByRole("heading", { name: "حالة النظام والنسخ الاحتياطي" }))
          .toBeVisible();
        await expect(page.getByRole("heading", { name: "النسخ الاحتياطي" })).toBeVisible();
        await expect(page.getByText("لم يُضبط مصدر حالة النسخ الاحتياطي")).toBeVisible();
        const response = await page.evaluate(async () => {
          const result = await fetch("/api/v1/admin/operations", { credentials: "same-origin" });
          return { status: result.status, body: await result.text() };
        });
        expect(response.status).toBe(200);
        expect(response.body).not.toMatch(/password|repository|secret|jdbc:|C:\\/i);
        expect(response.body).toContain('"backupState":"NOT_CONFIGURED"');
        await expect(page.getByRole("button", { name: "تحديث الحالة" })).toBeVisible();
        await expect(page.getByRole("button", { name: /استعادة|Docker|أمر/ })).toHaveCount(0);
      } else {
        await expect(page.getByRole("heading", { name: "غير مصرح بالوصول" })).toBeVisible();
        const code = await page.evaluate(async () => (await fetch("/api/v1/admin/operations",
          { credentials: "same-origin" })).status);
        expect(code).toBe(403);
      }
    }
  } finally {
    await Promise.all([managerContext.close(), employeeContext.close(), customContext.close()]);
    await service.close();
  }
});

test("manager sees failed attempt and true last-success age independently", async ({ browser }) => {
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the disposable PostgreSQL/HTTPS backend started by test.ps1");
  const service = await startRealServiceOrigin();
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const page = await context.newPage();
    await page.goto(service.origin);
    await page.getByLabel("اسم المستخدم").fill("e2e_manager");
    await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
    await page.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(page.locator(".topbar__identity strong")).toBeVisible();
    await page.route("**/api/v1/admin/operations", async (route) => {
      const response = await route.fetch();
      const body = await response.json();
      body.backup = { backupState: "FAILED", lastAttemptAtUtc: "2026-09-23T11:00:00Z",
        lastSuccessfulAtUtc: "2026-09-22T09:00:00Z", lastSuccessAgeSeconds: 27 * 3600,
        overdue: true, restoreTestState: "NOT_PERFORMED", lastRestoreTestAtUtc: null };
      await route.fulfill({ response, json: body });
    });
    await page.goto(`${service.origin}/admin/operations`);
    await expect(page.getByText("فشلت آخر محاولة نسخ احتياطي")).toBeVisible();
    await expect(page.getByText(/مرّت أكثر من ٢٦ ساعة/)).toBeVisible();
    await expect(page.getByText(/٢٧ ساعة|27 ساعة/)).toBeVisible();
    await expect(page.getByText("لم يُنفّذ اختبار استعادة بعد")).toBeVisible();
  } finally {
    await context.close();
    await service.close();
  }
});
