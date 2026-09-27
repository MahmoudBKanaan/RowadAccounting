import { expect, test } from "@playwright/test";
import { join } from "node:path";

test("company settings fill the workspace and stack cleanly on mobile", async ({ browser }) => {
  test.skip(!process.env.ROWAD_UI_ORIGIN, "Requires an explicit local UI origin");
  const context = await browser.newContext({ ignoreHTTPSErrors: true,
    viewport: { width: 1440, height: 900 } });
  try {
    const page = await context.newPage();
    await page.route("**/api/v1/**", async (route) => {
      const pathname = new URL(route.request().url()).pathname;
      const json = (body: unknown) => route.fulfill({ status: 200,
        contentType: "application/json", body: JSON.stringify(body) });
      if (pathname === "/api/v1/auth/me") return json({
        id: "00000000-0000-4000-8000-000000000001", username: "company-preview",
        displayName: "مدير المعاينة", mustChangePassword: false, protectedManager: false,
        permissions: ["settings.manage"], maintenanceActive: false,
      });
      if (pathname === "/api/v1/admin/company") return json({
        legalName: "شركة رواد للتجربة", commercialRegistration: "1234567890",
        vatRegistration: "300000000000003", address: "الرياض، المملكة العربية السعودية",
        phone: null, email: null, website: null, currency: "SAR",
        timeZone: "Asia/Riyadh", logoAssetId: null, logoVersion: null,
        version: 1, updatedAt: "2026-09-27T00:00:00Z",
      });
      if (pathname === "/api/v1/system/notices") return json({
        maintenanceActive: false, storageLevel: "NORMAL", storageMessageAr: "",
        clockAnomalyCode: "", hostStatusAvailability: "FRESH", hostClockState: "NORMAL",
      });
      if (pathname === "/api/v1/events") return route.fulfill({ status: 204 });
      return route.fulfill({ status: 503, contentType: "application/json",
        body: JSON.stringify({ code: "UI_TEST_ONLY", message: "اختبار واجهة فقط",
          fieldErrors: {}, requestId: "ui-test" }) });
    });
    await page.goto(`${process.env.ROWAD_UI_ORIGIN}/admin/company`);
    await expect(page.getByRole("heading", { name: "إعدادات الشركة" })).toBeVisible();
    const overview = page.locator(".company-details--overview");
    const editor = page.locator(".company-details--editor");
    const logo = page.locator(".company-logo");
    await expect(overview).toBeVisible();
    await expect(editor).toBeVisible();
    await expect(logo).toBeVisible();
    await expect(page.getByLabel("الاسم القانوني")).toBeVisible();
    const desktop = await page.evaluate(() => {
      const rect = (selector: string) => document.querySelector(selector)!.getBoundingClientRect();
      return { overview: rect(".company-details--overview").width,
        editorTop: rect(".company-details--editor").top,
        logoTop: rect(".company-logo").top };
    });
    expect(desktop.overview).toBeGreaterThan(900);
    expect(Math.abs(desktop.editorTop - desktop.logoTop)).toBeLessThan(2);
    if (process.env.ROWAD_UI_SCREENSHOT_DIR) {
      await page.screenshot({ path: join(process.env.ROWAD_UI_SCREENSHOT_DIR,
        "company-layout-desktop.png"), fullPage: true });
    }
    await page.setViewportSize({ width: 390, height: 844 });
    const mobile = await page.evaluate(() => {
      const editor = document.querySelector(".company-details--editor")!.getBoundingClientRect();
      const logo = document.querySelector(".company-logo")!.getBoundingClientRect();
      return { editorBottom: editor.bottom, logoTop: logo.top,
        scrollWidth: document.documentElement.scrollWidth };
    });
    expect(mobile.logoTop).toBeGreaterThan(mobile.editorBottom);
    expect(mobile.scrollWidth).toBeLessThanOrEqual(390);
    if (process.env.ROWAD_UI_SCREENSHOT_DIR) {
      await page.screenshot({ path: join(process.env.ROWAD_UI_SCREENSHOT_DIR,
        "company-layout-mobile.png"), fullPage: true });
    }
  } finally { await context.close(); }
});
