import { createServer, type Server } from "node:http";
import { readFile } from "node:fs/promises";
import { extname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { expect, test } from "@playwright/test";

const dist = fileURLToPath(new URL("../../frontend/dist/", import.meta.url));
const reports = [
  ["order-register", "سجل الطلبات", ["gross", "net", "vat"]],
  ["current-financial-position", "المركز المالي الحالي", ["pendingBalance", "currentlyPaid", "recordedRefunds"]],
  ["payment-refund-activity", "حركة السداد والاسترداد", ["grossCollections", "refundOutflow", "netCollections"]],
  ["sales-by-employee", "المبيعات حسب الموظف", ["createdValue", "issuedValue", "paidValue"]],
  ["products-services", "المنتجات والخدمات", ["net", "vat", "gross"]],
  ["internal-vat", "ملخص ضريبة القيمة المضافة الداخلي", ["issuedVat", "paidVat", "refundedVat", "currentIssuedVat"]],
  ["task-overview", "نظرة عامة على المهام", ["createdCount", "inProgressCount", "completedCount", "failedCount"]],
  ["technician-activity", "نشاط الفنيين", ["startedCount", "completedCount", "failedCount", "activeCount"]],
] as const;

async function mockOrigin(permissions: string[], delayedType?: string) {
  const requested: string[] = [];
  const cancelled: string[] = [];
  const server = createServer(async (req, res) => {
    const pathname = new URL(req.url ?? "/", "http://127.0.0.1").pathname;
    if (pathname === "/api/v1/auth/me") {
      res.setHeader("content-type", "application/json");
      res.end(JSON.stringify({ id: "00000000-0000-4000-8000-000000000001",
        username: "reviewer", displayName: "مراجع", permissions,
        mustChangePassword: false, protectedManager: false, maintenanceActive: false }));
      return;
    }
    if (pathname === "/api/v1/events") { res.writeHead(204).end(); return; }
    if (pathname.startsWith("/api/v1/reports/")) {
      const key = pathname.slice("/api/v1/reports/".length);
      requested.push(key);
      res.on("close", () => {
        if (!res.writableEnded) cancelled.push(key);
      });
      if (key === delayedType) await new Promise((done) => setTimeout(done, 3_000));
      if (res.destroyed) return;
      const definition = reports.find(([type]) => type === key);
      if (!permissions.includes("reports.read") || !definition) {
        res.writeHead(403).end(); return;
      }
      const summaries = definition[2].map((field) => ({ key: field, label: field }));
      const totals = Object.fromEntries(definition[2].map((field) => [field, "1.00"]));
      res.setHeader("content-type", "application/json");
      res.end(JSON.stringify({ type: key, title: definition[1],
        columns: [{ key: "label", label: "البند" }], summaries,
        rows: [{ id: "one", label: "بند تجريبي" }],
        totals: { ...totals, orderCount: 1, issuedCount: 1, distinctTaskCount: 1 },
        filterDescription: { "نطاق التقرير": "بيانات تجريبية" },
        dateBasis: "creation", dateBasisLabel: "التاريخ المختار",
        page: 0, size: 25, totalElements: 1 }));
      return;
    }
    if (pathname.startsWith("/api/")) { res.writeHead(204).end(); return; }
    const file = pathname.startsWith("/assets/") ? resolve(dist, `.${pathname}`)
      : resolve(dist, "index.html");
    if (!file.startsWith(resolve(dist) + "\\") && file !== resolve(dist, "index.html")) {
      res.writeHead(404).end(); return;
    }
    try {
      const mime = extname(file) === ".js" ? "text/javascript"
        : extname(file) === ".css" ? "text/css" : "text/html";
      res.setHeader("content-type", mime);
      res.end(await readFile(file));
    } catch { res.writeHead(404).end(); }
  });
  await new Promise<void>((done) => server.listen(0, "127.0.0.1", done));
  return { origin: `http://127.0.0.1:${(server.address() as { port: number }).port}`,
    requested, cancelled, close: () => close(server) };
}

function close(server: Server): Promise<void> {
  server.closeAllConnections();
  return new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve()));
}

test("authorized reviewer can inspect all eight Arabic report views", async ({ page }) => {
  const app = await mockOrigin(["reports.read"]);
  try {
    for (const [key, label] of reports) {
      await page.goto(`${app.origin}/reports/${key}`);
      if (key === "internal-vat") {
        await expect(page.getByText("اختر تاريخ إصدار الفاتورة أو تاريخ الحركة صراحةً لعرض الملخص.")).toBeVisible();
        await page.getByRole("button", { name: "عرض عوامل التصفية" }).click();
        await page.getByLabel("أساس التاريخ").selectOption("issue");
        await page.getByRole("button", { name: "تطبيق عوامل التصفية" }).click();
      }
      await expect(page.getByRole("heading", { name: label, exact: true })).toBeVisible();
      await expect(page.locator(".report-summary__card").first()).toBeVisible();
      await expect(page.locator(".report-chart li").first()).toBeVisible();
      await expect(page.locator("tbody tr")).toHaveCount(1);
      await expect(page.getByRole("button", { name: "تصدير PDF" })).toBeDisabled();
    }
    expect(new Set(app.requested)).toEqual(new Set(reports.map(([key]) => key)));
  } finally { await app.close(); }
});

test("report filters start collapsed and reset applied filters", async ({ page }) => {
  const app = await mockOrigin(["reports.read"]);
  try {
    await page.goto(`${app.origin}/reports/order-register?dateBasis=creation&from=2026-09-01&status=PAID&page=2`);
    const toggle = page.getByRole("button", { name: "عرض عوامل التصفية" });
    await expect(toggle).toHaveAttribute("aria-expanded", "false");
    await expect(page.getByLabel("من تاريخ")).toBeHidden();
    await toggle.click();
    await expect(page.getByLabel("من تاريخ")).toHaveValue("2026-09-01");
    await expect(page.getByLabel("حالة الطلب الحالية")).toHaveValue("PAID");
    await page.getByRole("button", { name: "إعادة تعيين عوامل التصفية" }).click();
    await expect.poll(() => new URL(page.url()).search).toBe("?dateBasis=creation");
    await expect(page.getByLabel("من تاريخ")).toHaveValue("");
    await expect(page.getByLabel("حالة الطلب الحالية")).toHaveValue("");
    await page.getByRole("button", { name: "إخفاء عوامل التصفية" }).click();
    await expect(page.getByLabel("من تاريخ")).toBeHidden();

    await page.goto(`${app.origin}/reports/internal-vat?dateBasis=issue&from=2026-09-01`);
    await page.getByRole("button", { name: "عرض عوامل التصفية" }).click();
    await page.getByRole("button", { name: "إعادة تعيين عوامل التصفية" }).click();
    await expect.poll(() => new URL(page.url()).search).toBe("");
    await expect(page.getByLabel("أساس التاريخ")).toHaveValue("");
    await expect(page.getByText("اختر تاريخ إصدار الفاتورة أو تاريخ الحركة صراحةً لعرض الملخص.")).toBeVisible();
  } finally { await app.close(); }
});

test("account without report grant makes no restricted report request", async ({ page }) => {
  const app = await mockOrigin([]);
  try {
    await page.goto(`${app.origin}/reports/internal-vat?dateBasis=issue`);
    await expect(page.getByRole("heading", { name: "غير مصرح بالوصول" })).toBeVisible();
    expect(app.requested).toEqual([]);
  } finally { await app.close(); }
});

test("switching report types cancels the stale filter request", async ({ page }) => {
  const app = await mockOrigin(["reports.read"], "order-register");
  try {
    await page.goto(`${app.origin}/reports/order-register`);
    await expect.poll(() => app.requested.includes("order-register")).toBe(true);
    await page.getByLabel("نوع التقرير").selectOption("payment-refund-activity");
    await expect(page.getByRole("heading", { name: "حركة السداد والاسترداد", exact: true })).toBeVisible();
    await expect(page.locator("tbody tr")).toHaveCount(1);
    await expect.poll(() => app.cancelled.includes("order-register")).toBe(true);
  } finally { await app.close(); }
});

test("a removed report grant is reapplied before reading the next family", async ({ page }) => {
  const permissions = ["reports.read"];
  const app = await mockOrigin(permissions);
  try {
    await page.goto(`${app.origin}/reports/order-register`);
    await expect(page.locator("tbody tr")).toHaveCount(1);
    permissions.splice(0);
    await page.getByLabel("نوع التقرير").selectOption("internal-vat");
    await expect(page.getByRole("heading", { name: "غير مصرح بالوصول" })).toBeVisible();
    expect(app.requested).toEqual(["order-register"]);
  } finally { await app.close(); }
});
