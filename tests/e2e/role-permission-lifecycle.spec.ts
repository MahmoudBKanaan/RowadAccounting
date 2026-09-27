import { expect, test, type Browser, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

async function login(browser: Browser, origin: string, username: string) {
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  return { context, page };
}

async function meStatus(page: Page) {
  return page.evaluate(async () => (await fetch("/api/v1/auth/me",
    { credentials: "same-origin" })).status);
}

test("role page grants and removes permission through real user sessions", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const contexts = [];
  const suffix = crypto.randomUUID().slice(0, 8).toUpperCase();
  const code = `TEST_REPORT_${suffix}`;
  const roleName = `دور تقارير اختبار ${suffix}`;
  let manager: Page | null = null;
  let createdRoleId: string | null = null;
  try {
    const managerSession = await login(browser, service.origin, "e2e_manager");
    contexts.push(managerSession.context);
    manager = managerSession.page;
    let employeeSession = await login(browser, service.origin, "e2e_employee");
    contexts.push(employeeSession.context);
    expect(await employeeSession.page.evaluate(async () =>
      (await (await fetch("/api/v1/auth/me")).json()).permissions.includes("reports.read")))
      .toBe(false);

    await manager.goto(`${service.origin}/admin/roles`);
    await manager.getByRole("button", { name: "إنشاء دور" }).click();
    let dialog = manager.getByRole("dialog");
    await dialog.getByLabel("رمز الدور الثابت").fill(code);
    await dialog.getByLabel("اسم الدور بالعربية").fill(roleName);
    await dialog.getByRole("checkbox", { name: /عرض التقارير/ }).check();
    await expect(dialog.getByRole("checkbox", { name: /تأكيد الاسترداد/ })).toBeDisabled();
    await dialog.getByRole("button", { name: "حفظ الدور" }).click();
    const roleCard = manager.getByRole("article").filter({ hasText: code });
    await expect(roleCard).toBeVisible();
    createdRoleId = await manager.evaluate(async (roleCode) => {
      const roles = await (await fetch("/api/v1/admin/roles")).json();
      return roles.find((role: { code: string }) => role.code === roleCode)?.id ?? null;
    }, code);
    expect(createdRoleId).toBeTruthy();

    await manager.goto(`${service.origin}/admin/users?search=e2e_employee`);
    const userRow = manager.getByRole("row").filter({ hasText: "e2e_employee" });
    await expect(userRow).toBeVisible();
    await userRow.getByRole("button", { name: "تعديل" }).click();
    dialog = manager.getByRole("dialog");
    await dialog.getByRole("checkbox", { name: roleName }).check();
    await dialog.getByRole("button", { name: "حفظ التعديلات" }).click();
    await expect(dialog).toHaveCount(0);
    expect(await meStatus(employeeSession.page)).toBe(401);

    employeeSession = await login(browser, service.origin, "e2e_employee");
    contexts.push(employeeSession.context);
    const granted = await employeeSession.page.evaluate(async () =>
      (await (await fetch("/api/v1/auth/me")).json()).permissions);
    expect(granted).toContain("reports.read");
    expect(granted).toContain("orders.create");
    await employeeSession.page.goto(`${service.origin}/reports`);
    await expect(employeeSession.page.getByRole("heading", { name: "التقارير والتحليلات" }))
      .toBeVisible();

    await manager.goto(`${service.origin}/admin/roles`);
    await manager.getByRole("article").filter({ hasText: code })
      .getByRole("button", { name: "تعديل" }).click();
    dialog = manager.getByRole("dialog");
    await dialog.getByRole("checkbox", { name: /عرض التقارير/ }).uncheck();
    await dialog.getByRole("button", { name: "حفظ الدور" }).click();
    await expect(dialog).toHaveCount(0);
    expect(await meStatus(employeeSession.page)).toBe(401);

    employeeSession = await login(browser, service.origin, "e2e_employee");
    contexts.push(employeeSession.context);
    const reduced = await employeeSession.page.evaluate(async () =>
      (await (await fetch("/api/v1/auth/me")).json()).permissions);
    expect(reduced).not.toContain("reports.read");
    expect(reduced).toContain("orders.create");
    await employeeSession.page.goto(`${service.origin}/reports`);
    await expect(employeeSession.page.getByRole("heading", { name: "غير مصرح بالوصول" }))
      .toBeVisible();

    await manager.goto(`${service.origin}/admin/users?search=e2e_employee`);
    await manager.getByRole("row").filter({ hasText: "e2e_employee" })
      .getByRole("button", { name: "تعديل" }).click();
    dialog = manager.getByRole("dialog");
    await dialog.getByRole("checkbox", { name: roleName }).uncheck();
    await dialog.getByRole("button", { name: "حفظ التعديلات" }).click();
    await expect(dialog).toHaveCount(0);
    expect(await meStatus(employeeSession.page)).toBe(401);

    await manager.goto(`${service.origin}/admin/roles`);
    await manager.getByRole("article").filter({ hasText: code })
      .getByRole("button", { name: "حذف" }).click();
    await manager.getByRole("button", { name: "تأكيد الحذف" }).click();
    await expect(manager.getByRole("article").filter({ hasText: code })).toHaveCount(0);
    createdRoleId = null;
  } finally {
    if (manager && createdRoleId) {
      await manager.evaluate(async (roleId) => {
        try {
          const { token } = await (await fetch("/api/v1/auth/csrf")).json();
          const users = await (await fetch("/api/v1/admin/users?search=e2e_employee")).json();
          const user = users.items.find((item: { username: string }) => item.username === "e2e_employee");
          const roles = await (await fetch("/api/v1/admin/roles")).json();
          const employeeRole = roles.find((role: { code: string }) => role.code === "EMPLOYEE");
          if (user && employeeRole && user.roleIds.includes(roleId)) {
            await fetch(`/api/v1/admin/users/${user.id}`, { method: "PATCH",
              headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": token,
                "If-Match": `"${user.version}"` },
              body: JSON.stringify({ roleIds: [employeeRole.id] }) });
          }
          const role = roles.find((item: { id: string }) => item.id === roleId);
          if (role) await fetch(`/api/v1/admin/roles/${roleId}`, { method: "DELETE",
            headers: { "X-CSRF-TOKEN": token, "If-Match": `"${role.version}"` } });
        } catch { /* The marked disposable test database is not production data. */ }
      }, createdRoleId).catch(() => {});
    }
    await Promise.all(contexts.map((context) => context.close()));
    await service.close();
  }
});
