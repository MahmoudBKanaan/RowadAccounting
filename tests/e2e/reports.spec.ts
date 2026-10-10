import { expect, test, type BrowserContext, type Page } from "@playwright/test";
import { readFile } from "node:fs/promises";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

const families = [
  ["order-register", "سجل الطلبات", "creation", ["gross", "paidTotal", "remainingBalance"]],
  ["current-financial-position", "المركز المالي الحالي", "creation",
    ["pendingBalance", "currentlyPaid", "recordedRefunds"]],
  ["payment-refund-activity", "حركة السداد والاسترداد", "event",
    ["grossCollections", "refundOutflow", "netCollections"]],
  ["sales-by-employee", "المبيعات حسب الموظف", "creation",
    ["createdValue", "issuedValue", "paidValue"]],
  ["products-services", "المنتجات والخدمات", "creation", ["net", "vat", "gross"]],
  ["internal-vat", "ملخص ضريبة القيمة المضافة الداخلي", "issue",
    ["issuedVat", "paidVat", "refundedVat", "currentIssuedVat"]],
  ["task-overview", "نظرة عامة على المهام", "creation",
    ["createdCount", "inProgressCount", "completedCount", "failedCount"]],
  ["technician-activity", "نشاط الفنيين", "start",
    ["startedCount", "completedCount", "failedCount", "activeCount"]],
] as const;

type Report = { rows: Record<string, unknown>[]; totals: Record<string, unknown>;
  columns: { key: string; label: string }[]; summaries: { key: string; label: string }[];
  size: number; totalElements: number;
  dateBasis: string; filterDescription: Record<string, string> };

async function login(context: BrowserContext, origin: string, username: string) {
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  return page;
}

function sum(rows: Record<string, unknown>[], field: string) {
  return rows.reduce((total, row) => total + Number(row[field] ?? 0), 0);
}

function reconcile(type: string, report: Report) {
  expect(report.rows.length, `${type}: reconciliation requires every page`)
    .toBe(report.totalElements);
  const { rows, totals } = report;
  const equal = (field: string, rowField = field) =>
    expect(sum(rows, rowField), `${type}: ${field} must sum from visible rows`)
      .toBeCloseTo(Number(totals[field]), 2);
  switch (type) {
    case "order-register":
    case "products-services":
      for (const field of ["gross", "net", "vat", "discount"]) equal(field);
      break;
    case "current-financial-position":
      equal("pendingBalance");
      equal("currentlyPaid");
      expect(sum(rows.filter((row) => row.status === "REFUNDED"), "gross"),
        `${type}: refundedOrderValue`).toBeCloseTo(Number(totals.refundedOrderValue), 2);
      break;
    case "payment-refund-activity":
      equal("netCollections", "signedGross");
      expect(sum(rows.filter((row) => row.eventType === "PAYMENT"), "gross"))
        .toBeCloseTo(Number(totals.grossCollections), 2);
      expect(sum(rows.filter((row) => row.eventType === "REFUND"), "gross"))
        .toBeCloseTo(Number(totals.refundOutflow), 2);
      break;
    case "sales-by-employee":
      for (const field of ["orderCount", "createdValue", "issuedValue", "paidValue",
        "pendingValue", "refundedValue", "discount"]) equal(field);
      break;
    case "internal-vat":
      for (const [prefix, source] of [["issued", "ORIGINAL_ISSUED"],
        ["paid", "PAYMENT"], ["refunded", "REFUND"],
        ["currentIssued", "CURRENT_NON_REFUNDED"]]) {
        const row = rows.find((entry) => entry.source === source);
        expect(row, `${type}: ${source}`).toBeDefined();
        for (const field of ["Net", "Vat", "Gross"])
          expect(Number(row![field.toLowerCase()]), `${type}: ${prefix}${field}`)
            .toBeCloseTo(Number(totals[`${prefix}${field}`]), 2);
      }
      break;
    case "task-overview":
      expect(rows.length).toBe(Number(totals.distinctTaskCount));
      for (const [field, status] of [["createdCount", "CREATED"],
        ["inProgressCount", "IN_PROGRESS"], ["completedCount", "COMPLETED"],
        ["failedCount", "FAILED"]])
        expect(rows.filter((row) => row.status === status).length)
          .toBe(Number(totals[field]));
      break;
    case "technician-activity":
      for (const field of ["startedCount", "completedCount", "failedCount", "activeCount"])
        equal(field);
  }
}

test("eight live Arabic reports reconcile charts, tables and URL filters over HTTPS",
  async ({ browser }) => {
    test.setTimeout(360_000);
    test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
      "Requires the disposable PostgreSQL/HTTPS service");
    const service = await startRealServiceOrigin();
    const context = await browser.newContext({ ignoreHTTPSErrors: true });
    try {
      const page = await login(context, service.origin, "e2e_manager");
      const creator = await browser.newContext({ ignoreHTTPSErrors: true });
      try {
        const employee = await login(creator, service.origin, "e2e_employee");
        const statuses = await employee.evaluate(async () => {
          const { token } = await (await fetch("/api/v1/auth/csrf")).json();
          const statuses: number[] = [];
          for (let n = 0; n < 3; n++) {
            statuses.push((await fetch("/api/v1/orders", { method: "POST", headers: {
              "Content-Type": "application/json", "X-CSRF-TOKEN": token,
              "Idempotency-Key": crypto.randomUUID(),
            }, body: JSON.stringify({ customerName: `عميل صفحات ${n}`,
              customerPhone: "0512345678", pricingMode: "CATALOG", discountPercent: 0,
              items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
                catalogVersion: 0, quantity: "1.000" }] }) })).status);
          }
          return statuses;
        });
        expect(statuses).toEqual([201, 201, 201]);
      } finally { await creator.close(); }
      let lastJob = "";
      for (const [type, title, basis, chartKeys] of families) {
        const url = `${service.origin}/reports/${type}?dateBasis=${basis}&size=${type === "order-register" ? 2 : 100}`;
        const received = page.waitForResponse((response) =>
          response.url().includes(`/api/v1/reports/${type}?`) && response.status() === 200);
        await page.goto(url);
        const report = await (await received).json() as Report;
        if (type === "order-register") expect(report.totalElements).toBeGreaterThan(report.size);
        await expect(page.getByRole("heading", { name: title, exact: true })).toBeVisible();
        await expect(page.locator("tbody tr")).toHaveCount(report.rows.length);
        if (report.rows.length) {
          const tableKey = ({ "order-register": "gross",
            "current-financial-position": "gross", "payment-refund-activity": "gross",
            "sales-by-employee": "createdValue", "products-services": "gross",
            "internal-vat": "vat", "task-overview": "taskNumber",
            "technician-activity": "startedCount" } as Record<string, string>)[type];
          const visible = type === "internal-vat"
            ? [{ key: "source" }, { key: "count" },
              ...report.columns.filter((column) => column.key !== "source")]
            : report.columns;
          const index = visible.findIndex((column) => column.key === tableKey);
          expect(index, `${type}: ${tableKey} column`).toBeGreaterThanOrEqual(0);
          const raw = String(report.rows[0][tableKey]);
          const shown = /^(gross|vat|createdValue)$/.test(tableKey)
            ? Number(raw).toLocaleString("en-US", { minimumFractionDigits: 2,
              maximumFractionDigits: 2 }) : raw;
          await expect(page.locator("tbody tr").first().locator("td").nth(index))
            .toContainText(shown);
        }
        expect(new URL(page.url()).searchParams.get("dateBasis")).toBe(basis);
        await expect(page.getByText(`أساس التاريخ:`, { exact: false })).toBeVisible();
        expect(report.dateBasis).toBe(basis);
        expect(Object.keys(report.filterDescription).length).toBeGreaterThan(0);
        await expect(page.locator(".report-chart [role=img]")).toHaveCount(chartKeys.length);
        for (const key of chartKeys) {
          const summary = report.summaries.find((field) => field.key === key);
          expect(summary, `${type}: ${key}`).toBeDefined();
          const value = Number(report.totals[key]);
          await expect(page.getByRole("img", {
            name: `${summary!.label}: ${value.toLocaleString("ar-SA-u-nu-latn")}`,
          })).toBeVisible();
        }
        const allRows = [...report.rows];
        for (let number = 1; number < Math.ceil(report.totalElements / report.size); number++) {
          const nextUrl = new URL(`/api/v1/reports/${type}`, service.origin);
          nextUrl.search = new URL(page.url()).search;
          nextUrl.searchParams.set("page", String(number));
          const next = await context.request.get(nextUrl.href);
          expect(next.status()).toBe(200);
          const nextReport = await next.json() as Report;
          expect(nextReport.totalElements).toBe(report.totalElements);
          allRows.push(...nextReport.rows);
        }
        reconcile(type, { ...report, rows: allRows });
        console.log(`Reconciled ${type}: ${allRows.length}/${report.totalElements} rows`);
        const exportButton = page.getByRole("button", { name: "تصدير PDF" });
        await expect(exportButton).toBeEnabled();
        const createdResponse = page.waitForResponse((response) =>
          response.url().endsWith("/api/v1/report-jobs")
          && response.request().method() === "POST" && response.status() === 202);
        await exportButton.click();
        const created = await createdResponse;
        const submitted = created.request().postDataJSON() as {
          type: string; filters: Record<string, string> };
        const expectedFilters = Object.fromEntries([...new URL(page.url()).searchParams]
          .filter(([key, value]) => key !== "page" && key !== "size" && value.trim()));
        expect(submitted).toEqual({ type, filters: expectedFilters });
        const job = await created.json() as { id: string; asOf: string; rowCount: number };
        lastJob = job.id;
        expect(job.rowCount).toBe(report.totalElements);
        await expect(page.getByText("وقت تثبيت البيانات", { exact: true })).toBeVisible();
        const downloadButton = page.getByRole("button", { name: "تنزيل التقرير" });
        await expect(downloadButton).toBeVisible({ timeout: 90_000 });
        const downloadEvent = page.waitForEvent("download");
        await downloadButton.click();
        const download = await downloadEvent;
        expect(download.suggestedFilename()).toMatch(new RegExp(`^report-${job.id}\\.(pdf|zip)$`));
        const path = await download.path();
        expect(path).toBeTruthy();
        const bytes = await readFile(path!);
        const signature = bytes.subarray(0, 4).toString("ascii");
        expect(["%PDF", "PK\u0003\u0004"]).toContain(signature);
      }
      const technician = await browser.newContext({ ignoreHTTPSErrors: true });
      try {
        await login(technician, service.origin, "e2e_technician");
        expect((await technician.request.get(`${service.origin}/api/v1/report-jobs/${lastJob}`)).status())
          .toBe(403);
        expect((await technician.request.get(`${service.origin}/api/v1/report-jobs/${lastJob}/download`)).status())
          .toBe(403);
      } finally { await technician.close(); }
      await page.goto(`${service.origin}/reports/order-register?dateBasis=creation`);
      await page.getByRole("button", { name: "عرض عوامل التصفية" }).click();
      await page.getByLabel("من تاريخ").fill("2099-02-01");
      await page.getByLabel("إلى تاريخ").fill("2099-02-01");
      await page.getByRole("button", { name: "تطبيق عوامل التصفية" }).click();
      await expect(page.getByText("لا توجد نتائج مطابقة لعوامل التصفية.")).toBeVisible();
      expect(new URL(page.url()).searchParams.get("from")).toBe("2099-02-01");
      expect(new URL(page.url()).searchParams.get("to")).toBe("2099-02-01");
    } finally {
      await context.close();
      await service.close();
    }
  });

test("anonymous and technician sessions cannot read any report family",
  async ({ browser }) => {
    test.setTimeout(90_000);
    test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
      "Requires the disposable PostgreSQL/HTTPS service");
    const service = await startRealServiceOrigin();
    const anonymous = await browser.newContext({ ignoreHTTPSErrors: true });
    const technician = await browser.newContext({ ignoreHTTPSErrors: true });
    try {
      const page = await login(technician, service.origin, "e2e_technician");
      for (const [type, , basis] of families) {
        const path = `/api/v1/reports/${type}?dateBasis=${basis}`;
        expect((await anonymous.request.get(`${service.origin}${path}`)).status(), type)
          .toBe(401);
        expect((await technician.request.get(`${service.origin}${path}`)).status(), type)
          .toBe(403);
      }
      await page.goto(`${service.origin}/reports/internal-vat?dateBasis=issue`);
      await expect(page.getByRole("heading", { name: "غير مصرح بالوصول" })).toBeVisible();
    } finally {
      await Promise.all([anonymous.close(), technician.close()]);
      await service.close();
    }
  });
