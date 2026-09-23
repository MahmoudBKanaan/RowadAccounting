import { test, expect, chromium } from "@playwright/test";
import { join } from "node:path";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("English-locale Edge and Chrome keep the app shell Arabic and return modal focus", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the disposable PostgreSQL/HTTPS backend started by test.ps1");
  const service = await startRealServiceOrigin();
  const chrome = await chromium.launch({ channel: "chrome", headless: true });
  const contexts = [];
  try {
    for (const [label, engine] of [["edge", browser], ["chrome", chrome]] as const) {
      const context = await engine.newContext({ ignoreHTTPSErrors: true, locale: "en-US",
        viewport: { width: 1024, height: 768 } });
      contexts.push(context);
      const page = await context.newPage();
      const remoteRequests: string[] = [];
      page.on("request", (request) => {
        if (/^https?:/i.test(request.url()) && new URL(request.url()).origin !== service.origin) {
          remoteRequests.push(request.url());
        }
      });

      await page.goto(`${service.origin}/admin/users`);
      await expect(page.getByRole("heading", { name: "تسجيل الدخول" })).toBeVisible();
      expect(await page.locator(".auth-form").evaluate((form: HTMLFormElement) => form.noValidate))
        .toBe(true);
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.getByRole("alert")).toHaveText("اسم المستخدم وكلمة المرور مطلوبان.");
      await page.getByLabel("اسم المستخدم").fill("e2e_manager");
      await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.getByRole("heading", { name: "المستخدمون" })).toBeVisible();
      expect(await page.evaluate(() => [document.documentElement.lang,
        document.documentElement.dir])).toEqual(["ar", "rtl"]);
      await page.evaluate(() => document.fonts.load("400 16px Almarai"));
      expect(await page.evaluate(() => document.fonts.check("400 16px Almarai"))).toBe(true);

      const customText = await page.locator("button, label, [role=alert]").allTextContents();
      for (const value of customText) {
        expect(value).not.toMatch(/\b(?:Submit|Save|Cancel|Search|Clear|Loading|Next|Previous|Required)\b/i);
      }
      const search = page.getByRole("searchbox");
      expect(await search.getAttribute("type")).toBe("text");
      await search.fill("اختبار");
      await expect(page.getByRole("button", { name: "مسح" })).toBeVisible();
      await page.getByRole("button", { name: "مسح" }).click();
      await expect(search).toHaveValue("");
      await expect(page.getByLabel("عدد الصفوف في الصفحة").locator("option"))
        .toHaveText(["25", "50", "100"]);

      const opener = page.getByRole("button", { name: "إضافة مستخدم" });
      await opener.click();
      const editor = page.getByRole("dialog");
      await expect(editor.getByRole("button", { name: "إغلاق" })).toBeFocused();
      await page.keyboard.press("Shift+Tab");
      await expect(editor.getByRole("button", { name: "إلغاء" })).toBeFocused();
      await page.keyboard.press("Tab");
      await expect(editor.getByRole("button", { name: "إغلاق" })).toBeFocused();

      const longArabic = "اسم عربي طويل ".repeat(12) + "ID-ABC-0042";
      await editor.getByLabel("اسم العرض بالعربية").fill(longArabic);
      await editor.getByLabel("اسم المستخدم").fill("arabic-test-0042");
      await expect(editor.getByLabel("اسم العرض بالعربية")).toHaveValue(longArabic);
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(1024);
      if (process.env.ROWAD_TEST_EVIDENCE_DIR) {
        await page.screenshot({ path: join(process.env.ROWAD_TEST_EVIDENCE_DIR,
          "browser-artifacts", `06.06-${label}-long-arabic-dialog.png`), fullPage: true });
      }
      await page.keyboard.press("Escape");
      await expect(editor).toHaveCount(0);
      await expect(opener).toBeFocused();

      const deleteOpener = page.getByRole("button", { name: "تعطيل أو حذف" }).first();
      await deleteOpener.click();
      const confirmation = page.getByRole("dialog");
      await expect(confirmation.getByRole("button", { name: "إلغاء" })).toBeFocused();
      await page.keyboard.press("Shift+Tab");
      await expect(confirmation.getByRole("button", { name: "تأكيد العملية" })).toBeFocused();
      await page.keyboard.press("Escape");
      await expect(confirmation).toHaveCount(0);
      await expect(deleteOpener).toBeFocused();

      await page.goto(`${service.origin}/account`);
      await page.getByRole("button", { name: "تغيير كلمة المرور", exact: true }).click();
      await expect(page.getByRole("alert")).toHaveText("كلمة المرور الحالية مطلوبة.");
      expect(remoteRequests).toEqual([]);
    }
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await chrome.close();
    await service.close();
  }
});
