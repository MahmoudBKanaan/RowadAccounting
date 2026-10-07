import { expect, test, type BrowserContext, type Page } from "@playwright/test";
import { mkdir, writeFile } from "node:fs/promises";
import { resolve } from "node:path";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

const families = [
  ["order-register", "creation"], ["current-financial-position", "creation"],
  ["payment-refund-activity", "event"], ["sales-by-employee", "creation"],
  ["products-services", "creation"], ["internal-vat", "issue"],
  ["task-overview", "creation"], ["technician-activity", "start"],
] as const;

async function login(context: BrowserContext, origin: string, username: string,
  password = "Rowad-Test-2026!") {
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill(password);
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  return page;
}

async function post(page: Page, path: string, body: unknown) {
  return page.evaluate(async ({ path, body }) => {
    const { token } = await (await fetch("/api/v1/auth/csrf")).json();
    const response = await fetch(path, { method: "POST", headers: {
      "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID(),
      "Content-Type": "application/json",
    }, body: JSON.stringify(body) });
    return { status: response.status, body: await response.json().catch(() => null) };
  }, { path, body });
}

test("all eight empty-period exports finish locally with protected, complete PDFs",
  async ({ browser }) => {
    test.setTimeout(600_000);
    test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
      "Requires disposable PostgreSQL/HTTPS service");
    const service = await startRealServiceOrigin();
    const context = await browser.newContext({ ignoreHTTPSErrors: true });
    const external: string[] = [];
    await context.route("**/*", (route) => {
      const url = new URL(route.request().url());
      if (url.origin !== service.origin) { external.push(url.href); return route.abort(); }
      return route.continue();
    });
    try {
      const page = await login(context, service.origin, "e2e_manager");
      for (const [type, dateBasis] of families) {
        const expectedRows = type === "internal-vat" ? 4 : 0;
        const filters = { dateBasis, from: "2099-03-01", to: "2099-03-01" };
        const screen = await page.evaluate(async ({ type, filters }) => {
          const query = new URLSearchParams(filters);
          const response = await fetch(`/api/v1/reports/${type}?${query}`);
          return { status: response.status, body: await response.json() };
        }, { type, filters });
        expect(screen.status, type).toBe(200);
        if (type === "current-financial-position")
          expect(screen.body.totalElements, type).toBeGreaterThanOrEqual(3);
        else expect(screen.body.totalElements, type).toBe(expectedRows);
        const created = await post(page, "/api/v1/report-jobs", { type, filters });
        expect(created.status, type + JSON.stringify(created.body)).toBe(202);
        expect(created.body.rowCount, type).toBe(screen.body.totalElements);
        const id = created.body.id as string;
        await expect.poll(async () => (await context.request.get(
          `${service.origin}/api/v1/report-jobs/${id}`)).json().then((job) => job.state),
        { timeout: 180_000, message: type }).toBe("READY");
        const downloaded = await context.request.get(
          `${service.origin}/api/v1/report-jobs/${id}/download`);
        expect(downloaded.status(), type).toBe(200);
        expect(downloaded.headers()["content-type"], type).toContain("application/pdf");
        const bytes = await downloaded.body();
        expect(bytes.subarray(0, 5).toString("ascii"), type).toBe("%PDF-");
        expect(bytes.length, type).toBeGreaterThan(1_000);
        const guessed = "e6a7fe49-0a11-49ee-97e2-5d68ed1c6d89";
        expect((await context.request.get(
          `${service.origin}/api/v1/report-jobs/${guessed}`)).status()).toBe(404);
      }
      expect(external).toEqual([]);
    } finally { await context.close(); await service.close(); }
  });

test("revoking a report requester's role stops status and cached download",
  async ({ browser }) => {
    test.setTimeout(240_000);
    test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
      "Requires disposable PostgreSQL/HTTPS service");
    const service = await startRealServiceOrigin();
    const managerContext = await browser.newContext({ ignoreHTTPSErrors: true });
    const reviewerContext = await browser.newContext({ ignoreHTTPSErrors: true });
    try {
      const manager = await login(managerContext, service.origin, "e2e_manager");
      const code = `REPORT${crypto.randomUUID().replaceAll("-", "").slice(0, 8).toUpperCase()}`;
      const role = await post(manager, "/api/v1/admin/roles", {
        code, nameAr: "مراجع تصدير اختباري", descriptionAr: "اختبار إلغاء الوصول",
        permissionKeys: ["reports.read", "reports.export"],
      });
      expect(role.status, JSON.stringify(role.body)).toBe(201);
      const username = `report_${crypto.randomUUID().slice(0, 8)}`;
      const created = await post(manager, "/api/v1/admin/users", {
        username, displayName: "مراجع اختباري", roleIds: [role.body.id],
      });
      expect(created.status, JSON.stringify(created.body)).toBe(201);
      const reviewer = await reviewerContext.newPage();
      await reviewer.goto(service.origin);
      await reviewer.getByLabel("اسم المستخدم").fill(username);
      await reviewer.getByLabel("كلمة المرور", { exact: true })
        .fill(created.body.temporaryPassword);
      await reviewer.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(reviewer.getByRole("heading", { name: "تغيير كلمة المرور المؤقتة" }))
        .toBeVisible();
      const newPassword = `Report-Test-${crypto.randomUUID()}!`;
      await reviewer.getByLabel("كلمة المرور الحالية").fill(created.body.temporaryPassword);
      await reviewer.getByLabel("كلمة المرور الجديدة").fill(newPassword);
      await reviewer.getByRole("button", { name: "تغيير كلمة المرور ومتابعة الدخول" }).click();
      await expect(reviewer.getByRole("heading", { name: "تسجيل الدخول" })).toBeVisible();
      await reviewer.getByLabel("اسم المستخدم").fill(username);
      await reviewer.getByLabel("كلمة المرور", { exact: true }).fill(newPassword);
      await reviewer.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(reviewer.locator(".topbar__identity strong")).toBeVisible();
      const job = await post(reviewer, "/api/v1/report-jobs", {
        type: "order-register", filters: { dateBasis: "creation",
          from: "2099-03-01", to: "2099-03-01" },
      });
      expect(job.status, JSON.stringify(job.body)).toBe(202);
      const id = job.body.id as string;
      await expect.poll(async () => (await reviewerContext.request.get(
        `${service.origin}/api/v1/report-jobs/${id}`)).json().then((body) => body.state),
      { timeout: 180_000 }).toBe("READY");
      expect((await reviewerContext.request.get(
        `${service.origin}/api/v1/report-jobs/${id}/download`)).status()).toBe(200);
      const roles = await manager.evaluate(async () =>
        (await fetch("/api/v1/admin/roles")).json() as Promise<Array<{ id: string; code: string }>>);
      const technicianRole = roles.find((item) => item.code === "TECHNICIAN")!.id;
      const user = await manager.evaluate(async (name) => {
        const result = await (await fetch(`/api/v1/admin/users?search=${name}`)).json();
        return result.items.find((item: { username: string }) => item.username === name);
      }, username);
      const changed = await manager.evaluate(async ({ id, version, technicianRole }) => {
        const { token } = await (await fetch("/api/v1/auth/csrf")).json();
        return (await fetch(`/api/v1/admin/users/${id}`, { method: "PATCH", headers: {
          "X-CSRF-TOKEN": token, "If-Match": `"${version}"`,
          "Content-Type": "application/json",
        }, body: JSON.stringify({ roleIds: [technicianRole] }) })).status;
      }, { id: created.body.user.id, version: user.version, technicianRole });
      expect(changed).toBe(200);
      await expect.poll(async () => [401, 403].includes((await reviewerContext.request.get(
        `${service.origin}/api/v1/report-jobs/${id}`)).status()),
      { timeout: 12_000 }).toBe(true);
      expect([401, 403]).toContain((await reviewerContext.request.get(
        `${service.origin}/api/v1/report-jobs/${id}/download`)).status());
    } finally {
      await reviewerContext.close(); await managerContext.close(); await service.close();
    }
  });

test("one discounted order reconciles screen, invoice PDF and filtered report export",
  async ({ browser }) => {
    test.setTimeout(180_000);
    test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
      "Requires disposable PostgreSQL/HTTPS service");
    const service = await startRealServiceOrigin();
    const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
    const managerContext = await browser.newContext({ ignoreHTTPSErrors: true });
    try {
      const employee = await login(employeeContext, service.origin, "e2e_employee");
      const manager = await login(managerContext, service.origin, "e2e_manager");
      const created = await post(employee, "/api/v1/orders", {
        customerName: `مطابقة التصدير ${crypto.randomUUID().slice(0, 8)}`,
        customerPhone: "0512345678",
        pricingMode: "CATALOG", discountPercent: 10,
        items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
          catalogVersion: 0, quantity: "2.000" }],
      });
      expect(created.status, JSON.stringify(created.body)).toBe(201);
      expect(created.body).toMatchObject({ grossTotal: "207.00", netAmount: "180.00",
        vatAmount: "27.00" });
      const orderId = created.body.id as string;
      await employee.goto(`${service.origin}/orders/${orderId}`);
      await expect(employee.locator(".order-detail__totals")).toContainText("207.00");
      await expect(employee.locator(".order-detail__totals")).toContainText("180.00");
      await expect(employee.locator(".order-detail__totals")).toContainText("27.00");
      const issued = await post(employee, `/api/v1/orders/${orderId}/invoice`, {});
      expect(issued.status, JSON.stringify(issued.body)).toBe(201);
      const detail = await employee.evaluate(async (id) =>
        (await fetch(`/api/v1/orders/${id}`)).json(), orderId);
      const invoiceId = detail.invoice.id as string;
      const number = detail.number as string;
      const query = new URLSearchParams({ dateBasis: "creation", number });
      const screenReport = await manager.evaluate(async (query) =>
        (await fetch(`/api/v1/reports/order-register?${query}`)).json(), query.toString());
      expect(screenReport.totalElements).toBe(1);
      expect(screenReport.totals).toMatchObject({ gross: "207.00", net: "180.00",
        vat: "27.00" });
      expect(screenReport.rows[0].id).toBe(orderId);
      const exported = await post(manager, "/api/v1/report-jobs", {
        type: "order-register", filters: { dateBasis: "creation", number },
      });
      expect(exported.status, JSON.stringify(exported.body)).toBe(202);
      expect(exported.body.rowCount).toBe(1);
      const jobId = exported.body.id as string;
      await expect.poll(async () => (await managerContext.request.get(
        `${service.origin}/api/v1/report-jobs/${jobId}`)).json().then((body) => body.state),
      { timeout: 90_000 }).toBe("READY");
      const reportPdf = await managerContext.request.get(
        `${service.origin}/api/v1/report-jobs/${jobId}/download`);
      expect(reportPdf.status()).toBe(200);
      let invoicePdf = await employeeContext.request.get(
        `${service.origin}/api/v1/invoices/${invoiceId}/pdf`);
      await expect.poll(async () => {
        invoicePdf = await employeeContext.request.get(
          `${service.origin}/api/v1/invoices/${invoiceId}/pdf`);
        return invoicePdf.status();
      }, { timeout: 90_000 }).toBe(200);
      const output = resolve(import.meta.dirname, "../../output/pdf/16.05");
      await mkdir(output, { recursive: true });
      await writeFile(resolve(output, "cross-feature-report.pdf"), await reportPdf.body());
      await writeFile(resolve(output, "cross-feature-invoice.pdf"), await invoicePdf.body());
    } finally {
      await employeeContext.close(); await managerContext.close(); await service.close();
    }
  });

test("an open authorized report refetches after a second client's order event",
  async ({ browser }) => {
    test.setTimeout(90_000);
    test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
      "Requires disposable PostgreSQL/HTTPS service");
    const service = await startRealServiceOrigin();
    const managerContext = await browser.newContext({ ignoreHTTPSErrors: true });
    const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
    try {
      const manager = await login(managerContext, service.origin, "e2e_manager");
      const employee = await login(employeeContext, service.origin, "e2e_employee");
      const response = manager.waitForResponse((item) => item.url().includes(
        "/api/v1/reports/order-register?") && item.status() === 200);
      await manager.goto(`${service.origin}/reports/order-register?dateBasis=creation`);
      const before = await (await response).json();
      const refreshed = manager.waitForResponse(async (item) => item.url().includes(
        "/api/v1/reports/order-register?") && item.status() === 200
        && (await item.json()).totalElements === before.totalElements + 1,
      { timeout: 15_000 });
      const created = await post(employee, "/api/v1/orders", {
        customerName: `تحديث التقرير ${crypto.randomUUID().slice(0, 8)}`,
        customerPhone: "0512345678",
        pricingMode: "CATALOG", discountPercent: 0,
        items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
          catalogVersion: 0, quantity: "1.000" }],
      });
      expect(created.status, JSON.stringify(created.body)).toBe(201);
      const after = await (await refreshed).json();
      expect(after.totalElements).toBe(before.totalElements + 1);
      expect(Number(after.totals.gross) - Number(before.totals.gross)).toBeCloseTo(115, 2);
    } finally {
      await managerContext.close(); await employeeContext.close(); await service.close();
    }
  });
