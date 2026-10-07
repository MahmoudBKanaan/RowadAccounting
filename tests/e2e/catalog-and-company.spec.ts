import { expect, test, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

async function login(page: Page, origin: string, username: string) {
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
}

test("delegated company permission opens the real page without manager membership", async ({ browser }) => {
  test.setTimeout(90_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the disposable PostgreSQL/HTTPS backend started by test.ps1");
  const service = await startRealServiceOrigin();
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const page = await context.newPage();
    await login(page, service.origin, "e2e_custom");
    const me = await page.evaluate(async () => (await fetch(
      "/api/v1/auth/me", { credentials: "same-origin" })).json());
    expect(me.protectedManager).toBe(false);
    expect(me.permissions).toContain("settings.manage");
    await page.goto(`${service.origin}/admin/company`);
    await expect(page.getByRole("heading", { name: "إعدادات الشركة", exact: true })).toBeVisible();
    await expect(page.getByRole("heading", { name: "تعديل بيانات الشركة" })).toBeVisible();
    await expect(page.getByRole("button", { name: "حفظ بيانات الشركة" })).toBeVisible();
    expect(await page.evaluate(async () => (await fetch(
      "/api/v1/admin/company", { credentials: "same-origin" })).status)).toBe(200);
    expect(await page.evaluate(async () => (await fetch(
      "/api/v1/admin/operations", { credentials: "same-origin" })).status)).toBe(403);
  } finally { await context.close(); await service.close(); }
});

test("manager adds a catalog item and employee can select it for a new order", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the disposable PostgreSQL/HTTPS backend started by test.ps1");
  const service = await startRealServiceOrigin();
  const manager = await browser.newContext({ ignoreHTTPSErrors: true });
  const employee = await browser.newContext({ ignoreHTTPSErrors: true });
  const technician = await browser.newContext({ ignoreHTTPSErrors: true });
  let createdId: string | null = null;
  let createdVersion: number | null = null;
  let managerPage: Page | null = null;
  try {
    managerPage = await manager.newPage();
    const employeePage = await employee.newPage();
    const technicianPage = await technician.newPage();
    await login(managerPage, service.origin, "e2e_manager");
    await login(employeePage, service.origin, "e2e_employee");
    await login(technicianPage, service.origin, "e2e_technician");

    await managerPage.goto(`${service.origin}/admin/company`);
    await expect(managerPage.getByRole("heading", { name: "تعديل بيانات الشركة" })).toBeVisible();
    await expect(managerPage.getByRole("button", { name: "حفظ بيانات الشركة" })).toBeVisible();
    await employeePage.goto(`${service.origin}/admin/company`);
    await expect(employeePage.getByRole("heading", { name: "غير مصرح بالوصول" })).toBeVisible();
    expect(await employeePage.evaluate(async () => (await fetch(
      "/api/v1/admin/company", { credentials: "same-origin" })).status)).toBe(403);
    await managerPage.goto(`${service.origin}/catalog`);
    await expect(managerPage.getByRole("button", { name: "إضافة صنف" })).toBeEnabled();
    await managerPage.getByRole("button", { name: "إضافة صنف" }).click();
    await expect(managerPage.getByRole("heading", { name: "إضافة منتج أو خدمة" })).toBeVisible();
    const name = `TEST-ONLY كتالوج ${Date.now()}`;
    await managerPage.getByLabel("الاسم بالعربية").fill(name);
    await managerPage.getByLabel("الفئة").selectOption({ label: "الطباعة" });
    await managerPage.getByLabel("التصنيف").selectOption("PRODUCT");
    await managerPage.getByLabel("وحدة التسعير").selectOption("القطعة");
    await managerPage.getByLabel("السعر الشامل لضريبة القيمة المضافة (ر.س)").fill("17.25");
    await managerPage.getByLabel("نشط ومتاح للاختيار في الطلبات").check();
    await managerPage.getByRole("button", { name: "حفظ", exact: true }).click();
    await expect(managerPage.getByText("حُفظ الصنف في القائمة.")).toBeVisible();
    await expect(managerPage.getByRole("row", { name: new RegExp(name) })).toBeVisible();

    const created = await managerPage.evaluate(async (needle) => {
      const response = await fetch(`/api/v1/catalog/items?status=all&search=${encodeURIComponent(needle)}`,
        { credentials: "same-origin" });
      return { status: response.status, body: await response.json() };
    }, name);
    expect(created.status).toBe(200);
    expect(created.body.items).toHaveLength(1);
    createdId = created.body.items[0].id;
    createdVersion = created.body.items[0].version;
    expect(created.body.items[0].grossPrice).toBe("17.25");

    const direct = await managerPage.evaluate(async () => {
      const settings = await fetch("/api/v1/admin/company", { credentials: "same-origin" });
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const invalid = await fetch("/api/v1/admin/catalog/items", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token }, body: JSON.stringify({ nameAr: "TEST-ONLY عنصر",
          categoryId: "00000000-0000-4000-8000-000000000001", kind: "PRODUCT",
          unit: "قطعة", grossPrice: null, active: true }) });
      const all = await fetch("/api/v1/catalog/items?status=all", { credentials: "same-origin" });
      return { settings: settings.status, invalid: invalid.status, all: all.status,
        invalidBody: await invalid.json() };
    });
    expect(direct.invalid, JSON.stringify(direct)).toBe(422);
    expect(direct.invalidBody.code).toBe("CATALOG_PRICE_REQUIRED");
    expect(direct.settings).toBe(200);
    expect(direct.all).toBe(200);

    const employeeCatalog = await employeePage.evaluate(async (needle) => {
      const active = await fetch(`/api/v1/catalog/items?status=active&search=${encodeURIComponent(needle)}`,
        { credentials: "same-origin" });
      const all = await fetch("/api/v1/catalog/items?status=all", { credentials: "same-origin" });
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const create = await fetch("/api/v1/admin/catalog/items", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token }, body: "{}" });
      return { activeStatus: active.status, items: (await active.json()).items,
        allStatus: all.status, createStatus: create.status };
    }, name);
    expect(employeeCatalog.activeStatus).toBe(200);
    expect(employeeCatalog.items).toHaveLength(1);
    expect(employeeCatalog.items[0].id).toBe(createdId);
    expect(employeeCatalog.allStatus).toBe(403);
    expect(employeeCatalog.createStatus).toBe(403);
    await employeePage.goto(`${service.origin}/orders/new`);
    const line = employeePage.locator(".order-lines__item").first();
    await line.getByRole("button", { name: /فئة البند/ }).click();
    await line.getByRole("option", { name: "الطباعة", exact: true }).click();
    await line.getByRole("button", { name: /المنتج أو الخدمة/ }).click();
    await line.getByRole("option", { name, exact: true }).click();
    await expect(employeePage.getByRole("region", { name: "ملخص السعر المعتمد من الخادم" })
      .locator("li").filter({ hasText: name })).toContainText("17.25");
    const order = await employeePage.evaluate(async ({ id, version }) => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const response = await fetch("/api/v1/orders", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ customerName: "عميل اختبار الكتالوج",
          customerPhone: "0512345678", pricingMode: "CATALOG", discountPercent: 0,
          items: [{ catalogItemId: id, catalogVersion: version, quantity: "1.000" }] }) });
      return { status: response.status, body: await response.json() };
    }, { id: createdId!, version: createdVersion! });
    expect(order.status, JSON.stringify(order)).toBe(201);
    expect(order.body.lines[0].catalogUnitGross).toBe("17.25");
    await technicianPage.goto(`${service.origin}/catalog`);
    await expect(technicianPage.getByRole("heading", { name: "غير مصرح بالوصول" })).toBeVisible();
    expect(await technicianPage.evaluate(async () => (await fetch(
      "/api/v1/catalog/items?status=active", { credentials: "same-origin" })).status)).toBe(403);
  } finally {
    if (managerPage && createdId !== null && createdVersion !== null) {
      const cleanupStatus = await managerPage.evaluate(async ({ id, version }) => {
        const { token } = await (await fetch("/api/v1/auth/csrf",
          { credentials: "same-origin" })).json();
        const response = await fetch(`/api/v1/admin/catalog/items/${id}`, { method: "DELETE",
          credentials: "same-origin", headers: { "X-CSRF-TOKEN": token,
            "If-Match": `"${version}"` } });
        return response.status;
      }, { id: createdId, version: createdVersion });
      expect(cleanupStatus).toBe(204);
    }
    await Promise.all([manager.close(), employee.close(), technician.close()]);
    await service.close();
  }
});

test("catalog pricing units determine order dimensions and totals", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the disposable PostgreSQL/HTTPS backend started by test.ps1");
  const service = await startRealServiceOrigin();
  const manager = await browser.newContext({ ignoreHTTPSErrors: true });
  const employee = await browser.newContext({ ignoreHTTPSErrors: true });
  const created: { id: string; version: number }[] = [];
  let managerPage: Page | null = null;
  try {
    managerPage = await manager.newPage();
    const employeePage = await employee.newPage();
    await login(managerPage, service.origin, "e2e_manager");
    await login(employeePage, service.origin, "e2e_employee");
    await managerPage.goto(`${service.origin}/catalog`);
    const units = ["المتر الطولي", "المتر المربع", "القطعة"] as const;
    const names: string[] = [];
    for (const [index, unit] of units.entries()) {
      const name = `TEST-ONLY وحدة ${Date.now()}-${index}`;
      names.push(name);
      await managerPage.getByRole("button", { name: "إضافة صنف" }).click();
      const unitField = managerPage.getByLabel("وحدة التسعير");
      await expect(unitField.locator("option")).toHaveCount(4);
      expect(await unitField.locator("option").evaluateAll((options) =>
        options.map((option) => (option as HTMLOptionElement).value)))
        .toEqual(["", ...units]);
      await managerPage.getByLabel("الاسم بالعربية").fill(name);
      await managerPage.getByLabel("الفئة").selectOption({ label: "الطباعة" });
      await unitField.selectOption(unit);
      await managerPage.getByLabel("السعر الشامل لضريبة القيمة المضافة (ر.س)").fill("100.00");
      await managerPage.getByLabel("نشط ومتاح للاختيار في الطلبات").check();
      await managerPage.getByRole("button", { name: "حفظ", exact: true }).click();
      await expect(managerPage.getByText("حُفظ الصنف في القائمة.")).toBeVisible();
      const saved = await managerPage.evaluate(async (needle) =>
        (await (await fetch(`/api/v1/catalog/items?status=all&search=${encodeURIComponent(needle)}`,
          { credentials: "same-origin" })).json()).items[0], name);
      expect(saved.unit).toBe(unit);
      created.push({ id: saved.id, version: saved.version });
    }
    await employeePage.goto(`${service.origin}/orders/new`);
    await employeePage.getByLabel("اسم العميل").fill("عميل وحدات التسعير");
    await employeePage.getByLabel("جوال العميل").fill("0512345678");
    for (const [index, name] of names.entries()) {
      if (index) await employeePage.getByRole("button", { name: "إضافة بند" }).click();
      const row = employeePage.locator(".order-lines__item").nth(index);
      await row.getByRole("button", { name: /فئة البند/ }).click();
      await row.getByRole("option", { name: "الطباعة", exact: true }).click();
      await row.getByRole("button", { name: /المنتج أو الخدمة/ }).click();
      await row.getByRole("option", { name, exact: true }).click();
      if (index === 0) {
        await row.getByLabel("الطول بالسنتيمتر (cm)").fill("250");
        await expect(row.getByLabel("العرض بالسنتيمتر (cm)")).toBeDisabled();
      } else if (index === 1) {
        await row.getByLabel("الطول بالسنتيمتر (cm)").fill("200");
        await row.getByLabel("العرض بالسنتيمتر (cm)").fill("300");
      } else {
        await row.getByLabel("عدد الوحدات").fill("2");
        await expect(row.getByLabel("الطول بالسنتيمتر (cm)")).toBeDisabled();
        await expect(row.getByLabel("العرض بالسنتيمتر (cm)")).toBeDisabled();
      }
    }
    for (const amount of ["250.00", "600.00", "200.00"]) {
      await expect(employeePage.locator(".price-summary li").getByText(amount)).toBeVisible();
    }
    await expect(employeePage.locator(".price-summary").getByText("1,050.00").first())
      .toBeVisible();
  } finally {
    if (managerPage) {
      for (const item of created) {
        await managerPage.evaluate(async ({ id, version }) => {
          const { token } = await (await fetch("/api/v1/auth/csrf",
            { credentials: "same-origin" })).json();
          await fetch(`/api/v1/admin/catalog/items/${id}`, { method: "DELETE",
            credentials: "same-origin", headers: { "X-CSRF-TOKEN": token,
              "If-Match": `"${version}"` } });
        }, item);
      }
    }
    await Promise.all([manager.close(), employee.close()]);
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
