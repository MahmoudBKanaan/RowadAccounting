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
        expect(response.body).toContain('"backupDisk":{"availability":"NOT_CONFIGURED"');
        await expect(page.getByRole("button", { name: "تحديث الحالة" })).toBeVisible();
        await expect(page.getByRole("button", { name: "إنشاء نسخة احتياطية (BACKUP)" }))
          .toBeDisabled();
        await expect(page.getByRole("button", { name: "استعادة نسخة للتحقق" }))
          .toBeDisabled();
        await expect(page.getByRole("button", { name: "استبدال بيانات التطوير بالنسخة الاحتياطية" }))
          .toHaveCount(0);
        const commands = await page.evaluate(async () => {
          const { token } = await (await fetch("/api/v1/auth/csrf")).json();
          return Promise.all(["backup", "restore-verify", "restore-live"].map(async (action) =>
            (await fetch(`/api/v1/admin/operations/${action}`,
              { method: "POST", headers: { "X-CSRF-TOKEN": token,
                "Content-Type": "application/json" },
                body: action === "restore-live" ? JSON.stringify({
                  expectedBackupAtUtc: "2026-09-22T09:00:00Z" }) : undefined })).status));
        });
        expect(commands).toEqual([503, 409, 422]);
      } else {
        await expect(page.getByRole("heading", { name: "غير مصرح بالوصول" })).toBeVisible();
        const code = await page.evaluate(async () => (await fetch("/api/v1/admin/operations",
          { credentials: "same-origin" })).status);
        expect(code).toBe(403);
        const commandCodes = await page.evaluate(async () => {
          const { token } = await (await fetch("/api/v1/auth/csrf")).json();
          return Promise.all(["backup", "restore-verify", "restore-live"].map(async (action) =>
            (await fetch(`/api/v1/admin/operations/${action}`, { method: "POST",
              headers: { "X-CSRF-TOKEN": token, "Content-Type": "application/json" },
              body: action === "restore-live" ? JSON.stringify({
                expectedBackupAtUtc: "2026-09-22T09:00:00Z" }) : undefined })).status));
        });
        expect(commandCodes).toEqual([403, 403, 403]);
      }
    }
  } finally {
    await Promise.all([managerContext.close(), employeeContext.close(), customContext.close()]);
    await service.close();
  }
});

test("manager sees failed attempt and true last-success age independently", async ({ browser }) => {
  test.setTimeout(90_000);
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
    const commands: string[] = [];
    type Command = { availability: "CURRENT"; requestId: string | null;
      action: "BACKUP" | "RESTORE_VERIFY" | "RESTORE_LIVE" | null;
      state: "IDLE" | "QUEUED" | "RUNNING" | "SUCCEEDED" | "FAILED";
      atUtc: string | null };
    let hostCommand: Command = { availability: "CURRENT", requestId: null,
      action: null, state: "IDLE", atUtc: null };
    let acceptedCommand: Command | null = null;
    let rejectNext = false;
    let statusUnavailable = false;
    await page.route("**/api/v1/admin/operations", async (route) => {
      if (statusUnavailable) {
        await route.fulfill({ status: 503, contentType: "application/json", body: JSON.stringify({
          code: "STATUS_UNAVAILABLE", message: "تعذر قراءة الحالة.",
          fieldErrors: {}, requestId: "",
        }) });
        return;
      }
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({
        deploymentMode: "dev", observedAtUtc: "2026-09-24T12:00:00Z", appReadiness: "UP", database: "UP",
        migrations: "UP", maintenancePhase: "NONE", maintenanceBlocked: false,
        clock: { anomalyCode: "NONE", anomalyObservedAtUtc: null, anomalyMillis: 0 },
        disk: { totalBytes: 100_000_000_000, usableBytes: 50_000_000_000,
          stagedBytes: 0, finalizedBytes: 0, databaseBytes: 1_000_000,
          hostReserveBytes: 10_000_000_000, backupForecastBytes: 1_000_000_000,
          databaseBudgetBytes: 10_000_000_000, level: "NORMAL", warningAr: "",
          uploadTotalBytes: 100_000_000_000, uploadUsableBytes: 50_000_000_000 },
        host: { availability: "NOT_CONFIGURED", clockState: "NOT_CHECKED",
          checkedAtUtc: null, diskTotalBytes: 0, diskUsableBytes: 0 },
        backupDisk: { availability: "CURRENT", partition: "D:",
          measuredAtUtc: "2026-09-24T11:59:00Z", totalBytes: 500_000_000_000,
          freeBytes: 200_000_000_000, availableForBackupBytes: 128_525_163_520 },
        command: hostCommand,
        backup: { backupState: "FAILED", lastAttemptAtUtc: "2026-09-23T11:00:00Z",
          lastSuccessfulAtUtc: "2026-09-22T09:00:00Z", lastSuccessAgeSeconds: 27 * 3600,
          overdue: true, restoreTestState: "NOT_PERFORMED", lastRestoreTestAtUtc: null,
          lastRestoreTestDurationSeconds: null, lastRestoreTestCutoffUtc: null,
          lastRestoreTestOperator: null, nextRestoreTestAtUtc: null,
          nextRestoreTestOwner: null },
      }) });
    });
    await page.route("**/api/v1/admin/operations/*", async (route) => {
      commands.push(route.request().url().split("/").pop() ?? "");
      if (rejectNext) {
        rejectNext = false;
        await route.fulfill({ status: 503, contentType: "application/json", body: JSON.stringify({
          code: "BACKUP_HOST_UNAVAILABLE", message: "تعذر إرسال العملية إلى المضيف.",
          fieldErrors: {}, requestId: "",
        }) });
        return;
      }
      const action = route.request().url().endsWith("restore-verify") ? "RESTORE_VERIFY"
        : route.request().url().endsWith("restore-live") ? "RESTORE_LIVE" : "BACKUP";
      if (action === "RESTORE_LIVE") {
        expect(route.request().postDataJSON()).toEqual({
          expectedBackupAtUtc: "2026-09-22T09:00:00Z",
        });
      }
      acceptedCommand = { availability: "CURRENT",
        requestId: `00000000-0000-0000-0000-00000000000${commands.length}`,
        action, state: "QUEUED", atUtc: "2026-09-24T12:00:00Z" };
      await route.fulfill({ status: 202, contentType: "application/json", body: JSON.stringify({
        ...acceptedCommand,
      }) });
    });
    await page.goto(`${service.origin}/admin/operations`);
    await expect(page.getByText("فشلت آخر محاولة نسخ احتياطي"))
      .toBeVisible({ timeout: 30_000 });
    await expect(page.getByText(/مرّت أكثر من ٢٦ ساعة/)).toBeVisible();
    await expect(page.getByText(/٢٧ ساعة|27 ساعة/)).toBeVisible();
    await expect(page.getByText("لم يُنفّذ اختبار استعادة بعد")).toBeVisible();
    await expect(page.getByText("D:", { exact: true })).toBeVisible();
    await expect(page.getByText("500.0 غيغابايت")).toBeVisible();
    await expect(page.getByText("128.5 غيغابايت")).toBeVisible();
    await page.getByRole("button", { name: "إنشاء نسخة احتياطية (BACKUP)" }).click();
    await expect(page.getByText("إنشاء النسخة الاحتياطية في انتظار المضيف.")).toBeVisible();
    await expect(page.getByRole("button", { name: "استعادة نسخة للتحقق" })).toBeDisabled();
    expect(commands).toEqual(["backup"]);
    hostCommand = { ...acceptedCommand!, state: "RUNNING" };
    await expect(page.getByRole("button", { name: "تحديث الحالة" })).toBeEnabled();
    await page.getByRole("button", { name: "تحديث الحالة" }).click();
    await expect(page.getByText("إنشاء النسخة الاحتياطية قيد التنفيذ.")).toBeVisible();
    hostCommand = { ...acceptedCommand!, state: "SUCCEEDED" };
    await expect(page.getByRole("button", { name: "تحديث الحالة" })).toBeEnabled();
    await page.getByRole("button", { name: "تحديث الحالة" }).click();
    await expect(page.getByText("اكتمل النسخ والتحقق من سلامة اللقطة.")).toBeVisible();
    await page.getByRole("button", { name: "استعادة نسخة للتحقق" }).click();
    await expect(page.getByText("الاستعادة المنعزلة في انتظار المضيف.")).toBeVisible();
    await expect(page.getByRole("button", { name: "إنشاء نسخة احتياطية (BACKUP)" })).toBeDisabled();
    hostCommand = { ...acceptedCommand!, state: "FAILED" };
    await expect(page.getByRole("button", { name: "تحديث الحالة" })).toBeEnabled();
    await page.getByRole("button", { name: "تحديث الحالة" }).click();
    await expect(page.getByText(/فشل التحقق من الاستعادة المنعزلة/)).toBeVisible();
    await page.getByRole("button", { name: "استعادة نسخة للتحقق" }).click();
    await expect(page.getByText("الاستعادة المنعزلة في انتظار المضيف.")).toBeVisible();
    hostCommand = { ...acceptedCommand!, state: "SUCCEEDED" };
    await expect(page.getByRole("button", { name: "تحديث الحالة" })).toBeEnabled();
    await page.getByRole("button", { name: "تحديث الحالة" }).click();
    await expect(page.getByText("اكتملت الاستعادة والتحقق في مساحة منفصلة؛ لم تُستبدل البيانات الحية.")).toBeVisible();
    page.once("dialog", (dialog) => void dialog.accept("استعادة بيانات التطوير"));
    await page.getByRole("button", { name: "استبدال بيانات التطوير بالنسخة الاحتياطية" }).click();
    await expect(page.getByText("استبدال البيانات الحية في انتظار المضيف.")).toBeVisible();
    hostCommand = { ...acceptedCommand!, state: "SUCCEEDED" };
    await page.getByRole("button", { name: "تحديث الحالة" }).click();
    await expect(page.getByText(/اكتملت الاستعادة الحية/)).toBeVisible();
    rejectNext = true;
    await page.getByRole("button", { name: "إنشاء نسخة احتياطية (BACKUP)" }).click();
    await expect(page.getByText("تعذر إرسال العملية إلى المضيف.")).toBeVisible();
    await expect(page.getByRole("button", { name: "إنشاء نسخة احتياطية (BACKUP)" })).toBeEnabled();
    statusUnavailable = true;
    await expect(page.getByRole("button", { name: "تحديث الحالة" })).toBeEnabled();
    await page.getByRole("button", { name: "تحديث الحالة" }).click();
    await expect(page.getByText("تعذر قراءة حالة النظام. حاول التحديث لاحقاً.")).toBeVisible();
    await expect(page.getByRole("button", { name: "إنشاء نسخة احتياطية (BACKUP)" })).toBeDisabled();
    statusUnavailable = false;
    await expect(page.getByRole("button", { name: "تحديث الحالة" })).toBeEnabled();
    await page.getByRole("button", { name: "تحديث الحالة" }).click();
    await expect(page.getByRole("button", { name: "إنشاء نسخة احتياطية (BACKUP)" })).toBeEnabled();
    expect(commands).toEqual(["backup", "restore-verify", "restore-verify", "restore-live", "backup"]);
  } finally {
    await context.close();
    await service.close();
  }
});
