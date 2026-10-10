import { expect, test, chromium } from "@playwright/test";
import { mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

const reports = ["order-register", "current-financial-position", "payment-refund-activity",
  "sales-by-employee", "products-services", "internal-vat", "task-overview",
  "technician-activity"];
const pages = ["/", "/account", "/orders", "/orders/new", "/order-reviews", "/tasks", "/tasks/new",
  "/reports", "/catalog", "/admin/company", "/admin/operations", "/admin/users",
  "/admin/roles", "/this-page-does-not-exist", ...reports.map((type) => `/reports/${type}`)];
const englishUi = /\b(?:Submit|Save|Cancel|Search|Clear|Loading|Next|Previous|Required|Export|Download|Print|Error|Forbidden|Not Found)\b/i;

test("Arabic custom pages and eight reports stay Arabic in English-locale client browsers", async () => {
  test.setTimeout(600_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const evidenceRoot = process.env.ROWAD_TEST_EVIDENCE_DIR;
  const outcomes: Array<{ browser: string; path: string; title: string; controls: number }> = [];
  try {
    for (const channel of ["msedge", "chrome"] as const) {
      const client = await chromium.launch({ channel, headless: true });
      const context = await client.newContext({ ignoreHTTPSErrors: true,
        locale: "en-US", viewport: { width: 1280, height: 800 } });
      try {
        const page = await context.newPage();
        await page.goto(service.origin);
        await page.getByLabel("اسم المستخدم").fill("e2e_manager");
        await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
        await page.getByRole("button", { name: "تسجيل الدخول" }).click();
        await expect(page.locator(".topbar__identity strong")).toBeVisible();
        for (const path of pages) {
          await page.goto(`${service.origin}${path}`);
          await page.locator("main, [role=alert]").first().waitFor({ state: "visible",
            timeout: 20_000 });
          for (let retry = 0; retry < 2; retry++) {
            const reconnect = page.getByRole("button", { name: "إعادة المحاولة" });
            if (!await reconnect.isVisible()) break;
            await reconnect.click();
            await page.locator("main, [role=alert]").first().waitFor({ state: "visible",
              timeout: 20_000 });
          }
          await expect(page.locator("main")).toBeVisible({ timeout: 20_000 });
          const showFilters = page.getByRole("button", { name: "عرض عوامل التصفية" });
          if (await showFilters.isVisible()) await showFilters.click();
          expect(await page.locator("html").getAttribute("lang"), path).toBe("ar");
          expect(await page.locator("html").getAttribute("dir"), path).toBe("rtl");
          await page.evaluate(() => document.fonts.load("400 16px Almarai"));
          expect(await page.evaluate(() => document.fonts.check("400 16px Almarai")), path)
            .toBe(true);
          const review = await page.evaluate(() => {
            const controls = [...document.querySelectorAll<HTMLElement>(
              "main button, main label, main [role=alert], main [role=status], main option")]
              .filter((element) => element.getClientRects().length > 0)
              .map((element) => element.innerText.trim()).filter(Boolean);
            return { title: document.querySelector("main h1")?.textContent?.trim() ?? "",
              controls, pageWidth: document.documentElement.scrollWidth,
              viewportWidth: window.innerWidth };
          });
          expect(review.title, path).not.toBe("");
          expect(review.controls.join(" "), path).not.toMatch(englishUi);
          expect(review.pageWidth, path).toBeLessThanOrEqual(review.viewportWidth + 2);
          if (path.startsWith("/reports/") && path !== "/reports/internal-vat") {
            const overlaps = await page.locator("form.form-grid").evaluate((form) => {
              const boxes = [...form.querySelectorAll("label")].map((item) =>
                item.getBoundingClientRect());
              return boxes.flatMap((a, index) => boxes.slice(index + 1).filter((b) =>
                a.left < b.right - 2 && a.right > b.left + 2 &&
                a.top < b.bottom - 2 && a.bottom > b.top + 2));
            });
            expect(overlaps, `${path}: filter labels overlap`).toHaveLength(0);
          }
          if (path === "/reports/order-register") {
            expect(await page.locator('form.form-grid input[name="from"]').getAttribute("type"))
              .toBe("date");
            await page.locator('form.form-grid input[name="from"]').fill("2026-02-28");
            await expect(page.locator('form.form-grid input[name="from"]'))
              .toHaveValue("2026-02-28");
            await page.getByRole("button", { name: "تطبيق عوامل التصفية" }).click();
            await expect(page).toHaveURL(/from=2026-02-28/);
          }
          outcomes.push({ browser: channel, path, title: review.title,
            controls: review.controls.length });
          if (evidenceRoot && ["/orders/new", "/tasks/new", "/reports/order-register",
            "/admin/roles"].includes(path)) {
            const directory = join(evidenceRoot, "arabic-review");
            await mkdir(directory, { recursive: true });
            await page.screenshot({ path: join(directory,
              `${channel}-${path.slice(1).replaceAll("/", "-")}.png`), fullPage: true });
          }
        }
      } finally { await context.close(); await client.close(); }
    }
    expect(outcomes).toHaveLength(pages.length * 2);
    if (evidenceRoot) {
      await writeFile(join(evidenceRoot, "arabic-review", "page-inventory.json"),
        JSON.stringify({ scope: "disposable localhost; en-US Edge and Chrome", outcomes }, null, 2));
    }
  } finally { await service.close(); }
});
