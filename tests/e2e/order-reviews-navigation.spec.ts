import { expect, test, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("order reviews is an independent manager page with its own permission gate", async ({ browser }) => {
  test.setTimeout(90_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const managerContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    async function signIn(page: Page, username: string) {
      await page.goto(service.origin);
      await page.getByLabel("اسم المستخدم").fill(username);
      await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.locator(".topbar__identity strong")).toBeVisible();
    }

    const manager = await managerContext.newPage();
    await signIn(manager, "e2e_manager");
    await manager.goto(`${service.origin}/orders`);
    const managerNav = manager.getByRole("navigation", { name: "الأقسام" });
    const reviewLink = managerNav.getByRole("link", { name: "مراجعة الطلبات" });
    await expect(reviewLink).toHaveAttribute("href", "/order-reviews");
    await expect(manager.getByRole("main").getByRole("link", { name: "مراجعة الطلبات" }))
      .toHaveCount(0);
    await reviewLink.click();
    await expect(manager).toHaveURL(`${service.origin}/order-reviews`);
    await expect(manager.getByRole("heading", { name: "مراجعة الطلبات", exact: true }))
      .toBeVisible();
    await expect(reviewLink).toHaveClass(/navigation__item--active/);
    await expect(managerNav.getByRole("link", { name: "الطلبات", exact: true }))
      .not.toHaveClass(/navigation__item--active/);
    await manager.goto(`${service.origin}/orders/reviews`);
    await expect(manager).toHaveURL(`${service.origin}/order-reviews`);

    const employee = await employeeContext.newPage();
    await signIn(employee, "e2e_employee");
    await expect(employee.getByRole("navigation", { name: "الأقسام" })
      .getByRole("link", { name: "مراجعة الطلبات" })).toHaveCount(0);
    await employee.goto(`${service.origin}/order-reviews`);
    await expect(employee.getByRole("heading", { name: "غير مصرح بالوصول" }))
      .toBeVisible();
    const response = await employeeContext.request.get(`${service.origin}/api/v1/order-reviews`);
    expect(response.status()).toBe(403);
  } finally {
    await managerContext.close();
    await employeeContext.close();
    await service.close();
  }
});
