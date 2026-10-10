import { test, expect } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("real manager creates, updates and removes a custom role with every implemented permission", async ({ browser }) => {
  test.setTimeout(90_000);
  // This scenario is mandatory in the official test runner; missing fixture is a failure.
  expect(process.env.ROWAD_REAL_AUTH_ORIGIN).toBeTruthy();
  expect(process.env.ROWAD_REAL_AUTH_PFX).toBeTruthy();
  const service = await startRealServiceOrigin();
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  const page = await context.newPage();
  const code = `E2E_ALL_${Date.now()}`;
  let roleId;
  try {
    await page.goto(`${service.origin}/admin/roles`);
    await page.getByLabel("اسم المستخدم").fill("e2e_manager");
    await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
    await page.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(page.getByRole("heading", { name: "الأدوار والصلاحيات" })).toBeVisible();
    const catalog = await page.evaluate(async () => (await fetch("/api/v1/admin/permissions")).json());
    expect(catalog.length).toBe(29);
    await page.getByRole("button", { name: "إنشاء دور" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("رمز الدور الثابت").fill(code);
    await dialog.getByLabel("اسم الدور بالعربية").fill("اختبار إسناد كل الصلاحيات");
    const boxes = dialog.getByRole("checkbox");
    expect(await boxes.count()).toBe(catalog.length);
    for (const box of await boxes.all()) { await expect(box).toBeEnabled(); await box.check(); }
    await dialog.getByRole("button", { name: "حفظ الدور" }).click();
    const card = page.getByRole("article").filter({ hasText: code });
    await expect(card).toBeVisible();
    let saved = await page.evaluate(async (code) => (await (await fetch("/api/v1/admin/roles")).json()).find(r => r.code === code), code);
    roleId = saved.id;
    expect([...saved.permissionKeys].sort()).toEqual(catalog.map(p => p.key).sort());
    await card.getByRole("button", { name: "تعديل" }).click();
    await page.getByRole("dialog").getByLabel("اسم الدور بالعربية").fill("اختبار تعديل كل الصلاحيات");
    await page.getByRole("dialog").getByRole("button", { name: "حفظ الدور" }).click();
    await expect(card.getByRole("heading", { name: "اختبار تعديل كل الصلاحيات" })).toBeVisible();
    saved = await page.evaluate(async (code) => (await (await fetch("/api/v1/admin/roles")).json()).find(r => r.code === code), code);
    expect(saved.version).toBe(1);
    expect([...saved.permissionKeys].sort()).toEqual(catalog.map(p => p.key).sort());
    await card.getByRole("button", { name: "حذف" }).click();
    await page.getByRole("button", { name: "تأكيد الحذف" }).click();
    await expect(card).toHaveCount(0);
    roleId = null;
  } finally {
    if (roleId) await page.evaluate(async (id) => {
      const roles = await (await fetch("/api/v1/admin/roles")).json();
      const role = roles.find(r => r.id === id);
      if (!role) return;
      const csrf = await (await fetch("/api/v1/auth/csrf")).json();
      const response = await fetch(`/api/v1/admin/roles/${id}`, { method: "DELETE", headers: {
        [csrf.headerName]: csrf.token, "If-Match": `"${role.version}"` } });
      if (response.status !== 204) throw new Error("Disposable role cleanup failed");
    }, roleId);
    await context.close();
    await service.close();
  }
});
