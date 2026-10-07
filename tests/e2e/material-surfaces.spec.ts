import { readdirSync } from "node:fs";
import { fileURLToPath } from "node:url";
import path from "node:path";
import { expect, test } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

const repository = fileURLToPath(new URL("../../", import.meta.url));
const assets = path.join(repository, "frontend", "dist", "assets");
const stylesheet = path.join(assets, readdirSync(assets).find((name) =>
  /^index-.*\.css$/.test(name)) ?? "missing.css");

test("material surfaces are borderless, rounded, elevated and keyboard-discernible", async ({ page }) => {
  await page.setContent(`<div id="root"><div class="app-shell"><main class="content">
    <section class="intro">لوحة</section>
    <section class="status-card">حالة</section>
    <div class="status-grid"><a class="status-card status-card--link" href="/orders" aria-label="فتح قسم الطلبات">
      <span class="status-card__eyebrow">قسم متاح</span>
      <h3>الطلبات</h3><p>الصفحة التمهيدية متاحة؛ بيانات العمل لم تُفعّل بعد.</p>
      <span class="status-card__action" aria-hidden="true">فتح القسم <span class="status-card__arrow">←</span></span>
    </a></div>
    <section class="detail-panel">تفاصيل</section>
    <section class="roles-card">صلاحيات</section>
    <section class="report-summary__card">تقرير</section>
    <div class="paginated-table__scroll"><table class="paginated-table"><tbody>
      <tr><td>صف</td></tr><tr><td>صف ثان</td></tr></tbody></table></div>
    <button type="button" id="plain-button">حفظ</button>
    <button type="button" class="users-button">إضافة</button>
    <button type="button" class="order-catalog-select__option">خيار</button>
    <button type="button" class="orders-page__filters-reset">مسح</button>
    <button type="button" id="disabled-button" disabled>غير متاح</button>
    <input type="text" aria-label="نص" value="قيمة" />
    <input type="checkbox" aria-label="اختيار" checked />
  </main></div></div>`);
  await page.addStyleTag({ path: stylesheet });
  await page.waitForTimeout(250); // allow the initial elevation transition to settle

  const inspected = await page.evaluate(() => {
    const selectors = [".intro", ".status-card", ".detail-panel",
      ".roles-card", ".report-summary__card", ".paginated-table__scroll",
      "#plain-button", ".users-button", "input[type=text]", "input[type=checkbox]"];
    return selectors.map((selector) => {
      const style = getComputedStyle(document.querySelector(selector)!);
      return { selector, border: style.borderTopWidth, borderStyle: style.borderTopStyle,
        outline: style.outlineStyle, radius: style.borderTopLeftRadius,
        shadow: style.boxShadow, appearance: style.appearance };
    });
  });
  for (const item of inspected) {
    expect(item.border, item.selector).toBe("0px");
    expect(item.borderStyle, item.selector).toBe("none");
    expect(item.outline, item.selector).toBe("none");
    expect(item.radius, item.selector).not.toBe("0px");
    expect(item.shadow, item.selector).not.toBe("none");
  }
  expect(inspected.find((item) => item.selector === "#plain-button")?.appearance).toBe("none");
  for (const selector of ["#plain-button", ".users-button", ".order-catalog-select__option",
    ".orders-page__filters-reset", "#disabled-button"]) {
    const style = await page.locator(selector).evaluate((button) => {
      const computed = getComputedStyle(button);
      return { radius: computed.borderTopLeftRadius, shadow: computed.boxShadow,
        background: computed.backgroundColor };
    });
    expect(style.radius, selector).toBe("24px");
    expect(style.shadow, selector).toContain("7px 18px");
    expect(style.background, selector).not.toBe("rgba(0, 0, 0, 0)");
  }
  expect(await page.locator("input[type=checkbox]").evaluate((control) =>
    getComputedStyle(control, "::after").content)).toContain("✓");
  const card = page.getByRole("link", { name: "فتح قسم الطلبات" });
  await page.keyboard.press("Tab");
  await expect(card).toBeFocused();
  await page.waitForTimeout(200);
  expect(await card.evaluate((link) => getComputedStyle(link).boxShadow))
    .toContain("75, 224, 207");
  await page.keyboard.press("Tab");
  await expect(page.locator("#plain-button")).toBeFocused();
  await page.waitForTimeout(200); // let the elevation transition settle
  const focusedShadow = await page.locator("#plain-button").evaluate((button) =>
    getComputedStyle(button).boxShadow);
  expect(focusedShadow).toContain("9px 5px");
  await page.locator("#plain-button").hover();
  await page.waitForTimeout(200);
  expect(await page.locator("#plain-button").evaluate((button) =>
    getComputedStyle(button).boxShadow)).toContain("10px 24px");
  const cardStyle = await card.evaluate((link) => {
    const style = getComputedStyle(link);
    return { radius: style.borderTopLeftRadius, shadow: style.boxShadow };
  });
  expect(cardStyle.radius).toBe("28px");
  expect(cardStyle.shadow).toContain("7px 18px");
  await card.screenshot({ path: path.join(repository, "tests", "evidence", "material-card-desktop.png") });
  await page.setViewportSize({ width: 390, height: 844 });
  expect(await page.evaluate(() => document.documentElement.scrollWidth))
    .toBeLessThanOrEqual(390);
  await card.screenshot({ path: path.join(repository, "tests", "evidence", "material-card-mobile.png") });
});

test("authenticated work screens keep buttons and visible surfaces borderless", async ({ browser }) => {
  test.setTimeout(90_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const page = await context.newPage();
    await page.goto(service.origin);
    await page.getByLabel("اسم المستخدم").fill("e2e_manager");
    await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
    await page.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(page.locator(".topbar__identity strong")).toBeVisible();
    for (const route of ["/", "/orders", "/tasks", "/reports", "/catalog",
      "/admin/users", "/admin/roles", "/admin/company", "/admin/operations", "/admin/audit"]) {
      await page.goto(`${service.origin}${route}`);
      await expect(page.locator(".topbar")).toBeVisible();
      const styles = await page.evaluate(() => {
        const visible = (element: Element) => {
          const rect = element.getBoundingClientRect();
          const style = getComputedStyle(element);
          return rect.width > 0 && rect.height > 0 && style.visibility !== "hidden";
        };
        const elements = Array.from(document.querySelectorAll("button, input, select, textarea, " +
          ".intro, .status-card, .detail-panel, .list-search, .paginated-table__scroll, " +
          ".roles-card, .report-summary__card, .company-details, .company-logo, " +
          ".users-panel, .users-table-wrap, .reports-page .table-wrap, .audit-panel"))
          .filter(visible);
        return elements.map((element) => {
          const style = getComputedStyle(element);
          return { tag: element.tagName, className: element.className,
            border: style.borderTopWidth, radius: style.borderTopLeftRadius,
            shadow: style.boxShadow,
            button: element.matches('button, input[type="button"], input[type="submit"], input[type="reset"]') };
        });
      });
      expect(styles.length, route).toBeGreaterThan(1);
      for (const style of styles) {
        expect(style.border, `${route} ${style.tag} ${style.className}`).toBe("0px");
        expect(style.radius, `${route} ${style.tag} ${style.className}`).not.toBe("0px");
        expect(style.shadow, `${route} ${style.tag} ${style.className}`).not.toBe("none");
        if (style.button) {
          expect(style.radius, `${route} ${style.tag} ${style.className}`).toBe("24px");
          expect(style.shadow, `${route} ${style.tag} ${style.className}`).toContain("7px 18px");
        }
      }
    }
    await page.goto(service.origin);
    await expect(page.locator(".topbar")).toBeVisible();
    await page.screenshot({ path: path.join(repository, "tests", "evidence", "material-manager.png"),
      fullPage: true });
  } finally {
    await context.close();
    await service.close();
  }
});

test("audit page uses Rowad M3 surfaces and readable metadata on desktop and mobile", async ({ browser }) => {
  test.setTimeout(90_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const context = await browser.newContext({ ignoreHTTPSErrors: true,
    viewport: { width: 1440, height: 1000 } });
  try {
    const page = await context.newPage();
    await page.goto(service.origin);
    await page.getByLabel("اسم المستخدم").fill("e2e_manager");
    await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
    await page.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(page.locator(".topbar__identity strong")).toBeVisible();
    await page.goto(`${service.origin}/admin/audit`);
    await expect(page.getByRole("heading", { name: "سجل الإجراءات", exact: true })).toBeVisible();
    await expect(page.locator(".audit-table tbody tr").first()).toBeVisible();
    const themed = await page.locator(".audit-filters").evaluate((panel) => {
      const style = getComputedStyle(panel);
      const field = getComputedStyle(panel.querySelector("input")!);
      return { radius: style.borderTopLeftRadius, border: style.borderTopWidth,
        shadow: style.boxShadow, fieldRadius: field.borderTopLeftRadius,
        fieldBorder: field.borderTopWidth };
    });
    expect(themed).toMatchObject({ radius: "24px", border: "0px",
      fieldRadius: "16px", fieldBorder: "0px" });
    expect(themed.shadow).not.toBe("none");
    await page.getByLabel("بحث في المسار أو اسم المستخدم").fill("/api/v1/auth/login");
    await page.getByRole("button", { name: "تطبيق", exact: true }).click();
    await expect(page.locator(".audit-table tbody tr").first()).toContainText("/api/v1/auth/login");
    const details = page.locator(".audit-details").first();
    await details.locator("summary").focus();
    await page.keyboard.press("Enter");
    await expect(details).toHaveAttribute("open", "");
    await expect(details.getByText("معرّف الطلب", { exact: true })).toBeVisible();
    await page.screenshot({ path: path.join(repository, "tests", "evidence", "audit-m3-desktop.png") });
    await page.setViewportSize({ width: 390, height: 844 });
    await expect(details.locator("dl")).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
    expect(await page.locator(".audit-table tbody tr").first().evaluate((row) =>
      getComputedStyle(row).display)).toBe("grid");
    await page.evaluate(() => window.scrollTo(0, 0));
    await page.screenshot({ path: path.join(repository, "tests", "evidence", "audit-m3-mobile.png") });
    await details.screenshot({ path: path.join(repository, "tests", "evidence", "audit-m3-mobile-details.png") });
    await page.getByLabel("بحث في المسار أو اسم المستخدم").fill(`audit-absent-${Date.now()}`);
    await page.getByRole("button", { name: "تطبيق", exact: true }).click();
    await expect(page.getByText("لا توجد إجراءات مطابقة.", { exact: true })).toBeVisible();
    await page.getByRole("button", { name: "مسح", exact: true }).click();
    await expect(page.locator(".audit-table tbody tr").first()).toBeVisible();
  } finally {
    await context.close();
    await service.close();
  }
});

test("authenticated dashboard section cards are elevated and navigate on desktop and mobile", async ({ browser }) => {
  test.setTimeout(90_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const page = await context.newPage();
    await page.goto(service.origin);
    await page.getByLabel("اسم المستخدم").fill("e2e_manager");
    await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
    await page.getByRole("button", { name: "تسجيل الدخول" }).click();
    await expect(page.locator(".topbar__identity strong")).toBeVisible();
    const sectionCard = page.locator(".status-card--link").first();
    await expect(sectionCard).toBeVisible();
    await expect(sectionCard).toHaveAttribute("aria-label", /^فتح قسم /);
    const destination = await sectionCard.getAttribute("href");
    expect(destination).toBeTruthy();
    const desktopStyle = await sectionCard.evaluate((card) => {
      const style = getComputedStyle(card);
      return { radius: style.borderTopLeftRadius, shadow: style.boxShadow };
    });
    expect(desktopStyle.radius).toBe("28px");
    expect(desktopStyle.shadow).toContain("7px 18px");
    await page.screenshot({ path: path.join(repository, "tests", "evidence", "material-manager-desktop.png"),
      fullPage: true });
    await page.setViewportSize({ width: 390, height: 844 });
    await expect(sectionCard).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth))
      .toBeLessThanOrEqual(390);
    await page.screenshot({ path: path.join(repository, "tests", "evidence", "material-manager-mobile.png"),
      fullPage: true });
    await sectionCard.click();
    await expect(page).toHaveURL(new URL(destination!, service.origin).href);
  } finally {
    await context.close();
    await service.close();
  }
});
