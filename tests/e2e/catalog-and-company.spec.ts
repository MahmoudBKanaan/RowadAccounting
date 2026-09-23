import { expect, test, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

async function login(page: Page, origin: string, username: string) {
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
}

test("catalog and company stay fail-closed on real HTTPS until owner decision 00.02", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the disposable PostgreSQL/HTTPS backend started by test.ps1");
  const service = await startRealServiceOrigin();
  const manager = await browser.newContext({ ignoreHTTPSErrors: true });
  const employee = await browser.newContext({ ignoreHTTPSErrors: true });
  const technician = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const managerPage = await manager.newPage();
    const employeePage = await employee.newPage();
    const technicianPage = await technician.newPage();
    await login(managerPage, service.origin, "e2e_manager");
    await login(employeePage, service.origin, "e2e_employee");
    await login(technicianPage, service.origin, "e2e_technician");

    await managerPage.goto(`${service.origin}/admin/company`);
    await expect(managerPage.getByText("إعدادات الشركة غير متاحة حالياً")).toBeVisible();
    await expect(managerPage.getByRole("button", { name: "حفظ بيانات الشركة" })).toHaveCount(0);
    await managerPage.goto(`${service.origin}/catalog`);
    await expect(managerPage.getByText("إدارة الكتالوج غير متاحة حالياً")).toBeVisible();
    await expect(managerPage.getByRole("button", { name: "إضافة صنف" })).toBeDisabled();

    const direct = await managerPage.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const sample = { legalName: "TEST-ONLY شركة", commercialRegistration: "1009047542",
        vatRegistration: "312329387200003", address: "TEST-ONLY عنوان",
        phone: null, email: null, website: null };
      const settings = await fetch("/api/v1/admin/company", { method: "PUT",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "If-Match": '"0"' }, body: JSON.stringify(sample) });
      const price = await fetch("/api/v1/admin/catalog/items", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token }, body: JSON.stringify({ nameAr: "TEST-ONLY عنصر",
          categoryId: "00000000-0000-4000-8000-000000000001", kind: "PRODUCT",
          unit: "قطعة", grossPrice: "17.25", active: true }) });
      const all = await fetch("/api/v1/catalog/items?status=all", { credentials: "same-origin" });
      return { settings: settings.status, price: price.status, all: all.status,
        priceBody: await price.text() };
    });
    expect(direct.price, JSON.stringify(direct)).toBe(403);
    expect(direct.settings).toBe(403);
    expect(direct.all).toBe(403);

    const employeeCatalog = await employeePage.evaluate(async () => {
      const active = await fetch("/api/v1/catalog/items?status=active&search=طباعة%20بنر",
        { credentials: "same-origin" });
      const all = await fetch("/api/v1/catalog/items?status=all", { credentials: "same-origin" });
      return { activeStatus: active.status, items: (await active.json()).items,
        allStatus: all.status };
    });
    expect(employeeCatalog).toEqual({ activeStatus: 200, items: [], allStatus: 403 });
    await technicianPage.goto(`${service.origin}/catalog`);
    await expect(technicianPage.getByRole("heading", { name: "غير مصرح بالوصول" })).toBeVisible();
    expect(await technicianPage.evaluate(async () => (await fetch(
      "/api/v1/catalog/items?status=active", { credentials: "same-origin" })).status)).toBe(403);
  } finally {
    await Promise.all([manager.close(), employee.close(), technician.close()]);
    await service.close();
  }
});

test("test-only company form sends a reviewed versioned edit and future-document notice", async ({ browser }) => {
  test.setTimeout(90_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the disposable PostgreSQL/HTTPS backend started by test.ps1");
  const service = await startRealServiceOrigin();
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const page = await context.newPage();
    await login(page, service.origin, "e2e_manager");
    let company = { legalName: "شركة رواد التقدم للدعاية و الإعلان",
      commercialRegistration: "1009047542", vatRegistration: "312329387200003",
      address: "الرياض, صاحية اللبن, شارع حائل, ١٣٧٦٢", phone: null,
      email: null, website: null, currency: "SAR", timeZone: "Asia/Riyadh",
      logoAssetId: null, logoVersion: null, version: 0,
      updatedAt: "2026-09-22T00:00:00Z" };
    let submitted: Record<string, unknown> | null = null;
    await page.route("**/api/v1/admin/company", async (route) => {
      if (route.request().method() === "PUT") {
        expect(route.request().headers()["if-match"]).toBe('"0"');
        submitted = route.request().postDataJSON();
        company = { ...company, ...submitted, version: 1 };
      }
      await route.fulfill({ status: 200, contentType: "application/json",
        body: JSON.stringify(company) });
    });
    await page.goto(`${service.origin}/admin/company`);
    await expect(page.getByRole("heading", { name: "تعديل بيانات الشركة" })).toBeVisible();
    await expect(page.getByText("تؤثر التعديلات في الفواتير والإيصالات", { exact: false }))
      .toBeVisible();
    await page.getByLabel("هاتف الشركة").fill("0555555555");
    await page.getByRole("button", { name: "حفظ بيانات الشركة" }).click();
    await expect(page.getByText("حُفظت إعدادات الشركة.", { exact: false })).toBeVisible();
    expect(submitted?.phone).toBe("0555555555");
    expect(submitted?.address).toBe("الرياض, صاحية اللبن, شارع حائل, ١٣٧٦٢");
  } finally { await context.close(); await service.close(); }
});
