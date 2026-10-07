import { test, expect } from "@playwright/test";
import { join } from "node:path";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

const fixturePassword = "Rowad-Test-2026!";
const actors = [
  { username: "e2e_manager", heading: "مدير اختبار", visible: ["الطلبات", "المهام", "المستخدمون", "الأدوار"],
    hidden: ["طلباتي", "مهامي"] },
  { username: "e2e_employee", heading: "موظف اختبار", visible: ["طلباتي", "مهامي"],
    hidden: ["المستخدمون", "الأدوار"] },
  { username: "e2e_cashier", heading: "كاشير اختبار", visible: ["الطلبات", "المهام"],
    hidden: ["المستخدمون", "الأدوار"] },
  { username: "e2e_technician", heading: "فني اختبار", visible: ["المهام"],
    hidden: ["المستخدمون", "الأدوار", "الطلبات", "طلباتي"] },
];

test("four independent browsers use real HTTPS auth and grant-scoped Arabic navigation", async ({ browser }) => {
  test.setTimeout(90_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the disposable PostgreSQL/HTTPS backend started by test.ps1");
  const service = await startRealServiceOrigin();
  const origin = service.origin;
  const contexts = [];
  const remoteRequests = [];
  try {
    for (const actor of actors) {
      const context = await browser.newContext({ ignoreHTTPSErrors: true });
      contexts.push(context);
      const page = await context.newPage();
      page.on("request", (request) => {
        if (/^https?:/i.test(request.url()) && new URL(request.url()).origin !== origin) {
          remoteRequests.push(request.url());
        }
      });
      await page.goto(`${origin}/admin/users`);
      await expect(page.getByRole("heading", { name: "تسجيل الدخول" })).toBeVisible();
      await expect(page.locator(".auth-card__logo")).toBeVisible();
      await page.getByLabel("اسم المستخدم").fill(actor.username);
      if (actor.username === "e2e_manager") {
        await page.getByLabel("كلمة المرور", { exact: true }).fill("wrong-test-password");
        await page.getByRole("button", { name: "تسجيل الدخول" }).click();
        await expect(page.getByRole("alert")).toHaveText("اسم المستخدم أو كلمة المرور غير صحيحين.");
      }
      await page.getByLabel("كلمة المرور", { exact: true }).fill(fixturePassword);
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.locator(".topbar__identity strong")).toHaveText(actor.heading);
      await expect(page.locator(".topbar__logo")).toBeVisible();
      const me = await page.evaluate(async () => {
        const response = await fetch("/api/v1/auth/me", { credentials: "same-origin" });
        return { status: response.status, body: await response.json() };
      });
      expect(me.status).toBe(200);
      expect(me.body.username).toBe(actor.username);
      const navigation = page.getByRole("navigation", { name: "الأقسام" });
      for (const label of actor.visible) {
        await expect(navigation.getByRole("link", { name: label,
          exact: label !== "الأدوار" })).toBeVisible();
      }
      for (const label of actor.hidden) {
        await expect(navigation.getByRole("link", { name: label,
          exact: label !== "الأدوار" })).toHaveCount(0);
      }
      if (actor.username === "e2e_manager") {
        await expect(page.getByRole("heading", { name: "المستخدمون" })).toBeVisible();
      } else {
        await expect(page.getByRole("heading", { name: "غير مصرح بالوصول" })).toBeVisible();
        await expect(page.locator(".paginated-table, .users-table")).toHaveCount(0);
        const forbidden = await page.evaluate(async () =>
          (await fetch("/api/v1/admin/users", { credentials: "same-origin" })).status);
        expect(forbidden).toBe(403);
      }
    }

    const managerPage = contexts[0].pages()[0];
    const layout = await managerPage.evaluate(async () => {
      await document.fonts.load("400 16px Almarai");
      return {
        lang: document.documentElement.lang,
        direction: document.documentElement.dir,
        font: getComputedStyle(document.body).fontFamily,
        fontLoaded: document.fonts.check("400 16px Almarai"),
        logoLoaded: document.querySelector(".topbar__logo").naturalWidth > 0,
      };
    });
    expect(layout).toMatchObject({ lang: "ar", direction: "rtl", fontLoaded: true,
      logoLoaded: true });
    expect(layout.font).toContain("Almarai");
    await expect(managerPage.locator(".topbar__logo")).toHaveCount(1);
    await expect(managerPage.locator(".brand__name")).toHaveText("رواد");
    if (process.env.ROWAD_TEST_EVIDENCE_DIR) {
      await managerPage.screenshot({ path: join(process.env.ROWAD_TEST_EVIDENCE_DIR,
        "browser-artifacts", "06.01-manager-layout.png"), fullPage: true });
    }
    expect(remoteRequests).toEqual([]);
    await managerPage.getByRole("button", { name: "تسجيل الخروج" }).click();
    await expect(managerPage.getByRole("heading", { name: "تسجيل الدخول" })).toBeVisible();
    const afterLogout = await managerPage.evaluate(async () =>
      (await fetch("/api/v1/auth/me", { credentials: "same-origin" })).status);
    expect(afterLogout).toBe(401);
    await expect(contexts[1].pages()[0].locator(".topbar__identity strong")).toHaveText("موظف اختبار");

    const employeePage = contexts[1].pages()[0];
    await employeePage.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf", { credentials: "same-origin" })).json();
      const response = await fetch("/api/v1/auth/logout", { method: "POST",
        credentials: "same-origin", headers: { "X-CSRF-TOKEN": token } });
      if (response.status !== 204) throw new Error(`Unexpected external logout: ${response.status}`);
      window.dispatchEvent(new Event("focus"));
    });
    await expect(employeePage.getByRole("heading", { name: "تسجيل الدخول" })).toBeVisible();
    await expect(contexts[2].pages()[0].locator(".topbar__identity strong")).toHaveText("كاشير اختبار");

    const forced = await browser.newContext({ ignoreHTTPSErrors: true });
    contexts.push(forced);
    const forcedPage = await forced.newPage();
    await forcedPage.goto(origin);
    await forcedPage.getByLabel("اسم المستخدم").fill("e2e_forced");
    await forcedPage.getByLabel("كلمة المرور", { exact: true }).fill(fixturePassword);
    await forcedPage.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(forcedPage.getByRole("heading", { name: "تغيير كلمة المرور المؤقتة" })).toBeVisible();
    await expect(forcedPage.locator(".auth-card__logo")).toBeVisible();
    await forcedPage.getByLabel("كلمة المرور الحالية").fill(fixturePassword);
    await forcedPage.getByLabel("كلمة المرور الجديدة").fill("Changed-Test-2026!");
    await forcedPage.getByRole("button", { name: "تغيير كلمة المرور ومتابعة الدخول" }).click();
    await expect(forcedPage.getByRole("heading", { name: "تسجيل الدخول" })).toBeVisible();
    await forcedPage.getByLabel("اسم المستخدم").fill("e2e_forced");
    await forcedPage.getByLabel("كلمة المرور", { exact: true }).fill("Changed-Test-2026!");
    await forcedPage.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(forcedPage.locator(".topbar__identity strong")).toHaveText("تغيير اختبار");
    await expect(forcedPage.getByRole("heading", { name: "بيانات العمل" })).toBeVisible();

    const cashierPage = contexts[2].pages()[0];
    await cashierPage.getByRole("link", { name: "حسابي" }).click();
    await expect(cashierPage.getByRole("heading", { name: "إعدادات الحساب" })).toBeVisible();
    await cashierPage.getByLabel("كلمة المرور الحالية").fill(fixturePassword);
    await cashierPage.getByLabel("كلمة المرور الجديدة").fill("Cashier-New-2026!");
    await cashierPage.getByRole("button", { name: "تغيير كلمة المرور", exact: true }).click();
    await expect(cashierPage.getByRole("heading", { name: "تسجيل الدخول" })).toBeVisible();
    await cashierPage.getByLabel("اسم المستخدم").fill("e2e_cashier");
    await cashierPage.getByLabel("كلمة المرور", { exact: true }).fill("Cashier-New-2026!");
    await cashierPage.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(cashierPage.locator(".topbar__identity strong")).toHaveText("كاشير اختبار");
    await expect(cashierPage.getByRole("heading", { name: "إعدادات الحساب" })).toBeVisible();
    // Leave the shared disposable fixture usable for subsequent browser specs.
    await cashierPage.getByLabel("كلمة المرور الحالية").fill("Cashier-New-2026!");
    await cashierPage.getByLabel("كلمة المرور الجديدة").fill(fixturePassword);
    await cashierPage.getByRole("button", { name: "تغيير كلمة المرور", exact: true }).click();
    await expect(cashierPage.getByRole("heading", { name: "تسجيل الدخول" })).toBeVisible();
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await service.close();
  }
});
