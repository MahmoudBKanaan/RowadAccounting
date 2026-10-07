import { expect, test } from "@playwright/test";
import { join } from "node:path";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("sidebar starts collapsed, expands by keyboard and stays usable on mobile", async ({ browser }) => {
  test.setTimeout(120_000);
  const useRunner = Boolean(process.env.ROWAD_REAL_AUTH_ORIGIN && process.env.ROWAD_REAL_AUTH_PFX);
  test.skip(!useRunner && !process.env.ROWAD_UI_ORIGIN,
    "Requires the disposable HTTPS runner or an explicit local UI origin");
  const service = useRunner ? await startRealServiceOrigin() : null;
  const origin = service?.origin ?? process.env.ROWAD_UI_ORIGIN!;
  const context = await browser.newContext({ ignoreHTTPSErrors: true,
    viewport: { width: 1280, height: 800 } });
  try {
    const page = await context.newPage();
    // Presentation-only fixture: the test does not create an account or claim
    // that server authorization has been exercised.
    await page.route("**/api/v1/**", async (route) => {
      const path = new URL(route.request().url()).pathname;
      if (path === "/api/v1/auth/me") {
        await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({
          id: "00000000-0000-4000-8000-000000000001", username: "layout-test",
          displayName: "مستخدم تجريبي", mustChangePassword: false, protectedManager: true,
          permissions: ["orders.read.all", "tasks.read.all", "users.manage", "roles.manage"],
          maintenanceActive: false,
        }) });
      } else if (path === "/api/v1/events") {
        await route.fulfill({ status: 204, body: "" });
      } else {
        await route.fulfill({ status: 503, contentType: "application/json", body: JSON.stringify({
          code: "UI_TEST_ONLY", message: "اختبار واجهة فقط", fieldErrors: {}, requestId: "ui-test",
        }) });
      }
    });
    await page.goto(origin);
    await expect(page.locator(".topbar__identity strong")).toBeVisible();
    const topbarActions = page.locator(".topbar__actions");
    expect(await topbarActions.locator(":scope > *").evaluateAll((items) =>
      items.map((item) => item.classList[0]))).toEqual([
      "backend-status", "topbar__user", "topbar__logout",
    ]);
    const userCard = page.getByRole("group", { name: "المستخدم الحالي" });
    await expect(userCard).toHaveText("مستخدم تجريبي");
    await expect(userCard).toHaveCSS("border-top-left-radius", "999px");
    await expect(userCard).toHaveCSS("width", "156px");
    expect(await userCard.evaluate((card) => getComputedStyle(card).boxShadow))
      .toContain("7px 18px");

    const sidebar = page.getByRole("complementary", { name: "التنقل الرئيسي" });
    const toggle = page.getByRole("button", { name: "توسيع القائمة الجانبية" });
    await expect(toggle).toHaveAttribute("aria-expanded", "false");
    await expect(sidebar).toHaveCSS("width", "78px");
    await expect(page.getByRole("link", { name: "الرئيسية" })).toBeVisible();
    await expect(page.locator(".navigation__text").first()).toBeHidden();
    expect(await sidebar.evaluate((element) => getComputedStyle(element).backgroundImage))
      .toContain("linear-gradient");
    expect(await page.locator(".topbar").evaluate((element) =>
      getComputedStyle(element).backgroundImage)).toContain("linear-gradient");
    if (process.env.ROWAD_UI_SCREENSHOT_DIR) {
      await page.screenshot({ path: join(process.env.ROWAD_UI_SCREENSHOT_DIR,
        "sidebar-collapsed-desktop.png"), fullPage: true });
    }

    await toggle.focus();
    await page.keyboard.press("Enter");
    await expect(page.getByRole("button", { name: "طي القائمة الجانبية" }))
      .toHaveAttribute("aria-expanded", "true");
    await expect(sidebar).toHaveCSS("width", "254px");
    await expect(page.locator(".navigation__text").first()).toBeVisible();
    if (process.env.ROWAD_UI_SCREENSHOT_DIR) {
      await page.screenshot({ path: join(process.env.ROWAD_UI_SCREENSHOT_DIR,
        "sidebar-expanded-desktop.png"), fullPage: true });
    }
    await page.getByRole("button", { name: "طي القائمة الجانبية" }).click();
    await expect(sidebar).toHaveCSS("width", "78px");

    await page.setViewportSize({ width: 390, height: 844 });
    await page.reload();
    await expect(userCard).toBeVisible();
    await expect(page.getByRole("button", { name: "توسيع القائمة الجانبية" }))
      .toHaveAttribute("aria-expanded", "false");
    await expect(page.getByRole("navigation", { name: "الأقسام" })).toBeHidden();
    await page.getByRole("button", { name: "توسيع القائمة الجانبية" }).click();
    await expect(page.getByRole("navigation", { name: "الأقسام" })).toBeVisible();
    await expect(page.getByRole("link", { name: "الرئيسية" })).toBeVisible();
    if (process.env.ROWAD_UI_SCREENSHOT_DIR) {
      await page.screenshot({ path: join(process.env.ROWAD_UI_SCREENSHOT_DIR,
        "sidebar-expanded-mobile.png"), fullPage: true });
    }
    expect(await page.evaluate(() => document.documentElement.scrollWidth))
      .toBeLessThanOrEqual(390);
  } finally {
    await context.close();
    await service?.close();
  }
});
