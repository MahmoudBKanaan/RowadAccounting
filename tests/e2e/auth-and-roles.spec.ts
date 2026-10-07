import { test, expect } from "@playwright/test";
import { join } from "node:path";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

const employee = ["orders.create", "orders.read.own", "orders.update.own", "orders.delete.own",
  "invoices.issue.own", "documents.print.own", "tasks.create", "tasks.read.own",
  "tasks.update.own", "tasks.delete.own"];
const cashier = ["orders.create", "orders.read.all", "orders.update.own", "orders.delete.own",
  "invoices.issue.all", "documents.print.all", "payments.confirm", "tasks.create",
  "tasks.read.all", "tasks.update.own", "tasks.delete.own"];
const manager = ["orders.read.all", "documents.print.all", "refunds.confirm", "tasks.read.all",
  "reports.read", "reports.export", "users.manage", "roles.manage", "catalog.manage",
  "settings.manage", "operations.read", "complaints.read", "orders.review", "audit.read"];
const technician = ["tasks.read.all", "tasks.start", "tasks.complete.assigned", "tasks.fail.assigned"];
const actors = [
  { username: "e2e_employee", grants: employee, protectedManager: false, orderLabel: "طلباتي" },
  { username: "e2e_cashier", grants: cashier, protectedManager: false, orderLabel: "الطلبات" },
  { username: "e2e_manager", grants: manager, protectedManager: true, orderLabel: "الطلبات" },
  { username: "e2e_technician", grants: technician, protectedManager: false, orderLabel: null },
  { username: "e2e_manager_employee", grants: employee,
    protectedManager: false, orderLabel: "طلباتي" },
  { username: "e2e_manager_cashier", grants: cashier,
    protectedManager: false, orderLabel: "الطلبات" },
];

test("six real sessions allow only one protected manager", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the disposable PostgreSQL/HTTPS backend started by test.ps1");
  const service = await startRealServiceOrigin();
  const contexts = [];
  try {
    for (const actor of actors) {
      const context = await browser.newContext({ ignoreHTTPSErrors: true });
      contexts.push(context);
      const page = await context.newPage();
      await page.goto(service.origin);
      await expect(page.getByRole("heading", { name: "تسجيل الدخول" })).toBeVisible();
      await page.getByLabel("اسم المستخدم").fill(actor.username);
      await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.locator(".topbar__identity strong")).toBeVisible();
      const me = await page.evaluate(async () => {
        const response = await fetch("/api/v1/auth/me", { credentials: "same-origin" });
        return { status: response.status, body: await response.json() };
      });
      expect(me.status).toBe(200);
      expect(me.body.username).toBe(actor.username);
      expect(me.body.protectedManager).toBe(actor.protectedManager);
      expect(me.body.permissions.sort()).toEqual([...actor.grants].sort());
      const nav = page.getByRole("navigation", { name: "الأقسام" });
      await expect(nav.getByRole("link", { name: "المستخدمون" }))
        .toHaveCount(actor.protectedManager ? 1 : 0);
      await expect(nav.getByRole("link", { name: "الأدوار والصلاحيات" }))
        .toHaveCount(actor.protectedManager ? 1 : 0);
      await expect(nav.getByRole("link", { name: "حالة النظام" }))
        .toHaveCount(actor.protectedManager ? 1 : 0);
      await expect(nav.getByRole("link", { name: "سجل الإجراءات" }))
        .toHaveCount(actor.protectedManager ? 1 : 0);
      if (actor.orderLabel) {
        await expect(nav.getByRole("link", { name: actor.orderLabel, exact: true }))
          .toBeVisible();
      } else {
        await expect(nav.locator(".navigation__item").filter({ hasText: "الطلبات" }))
          .toHaveCount(0);
        await expect(nav.locator(".navigation__item").filter({ hasText: "طلباتي" }))
          .toHaveCount(0);
      }
      const serviceStatus = await page.evaluate(async () => ({
        users: (await fetch("/api/v1/admin/users", { credentials: "same-origin" })).status,
        roles: (await fetch("/api/v1/admin/roles", { credentials: "same-origin" })).status,
        permissions: (await fetch("/api/v1/admin/permissions", { credentials: "same-origin" })).status,
        scopedOrders: (await fetch("/api/v1/orders", { credentials: "same-origin" })).status,
        undecidedReports: (await fetch("/api/v1/reports", { credentials: "same-origin" })).status,
        operations: (await fetch("/api/v1/admin/operations",
          { credentials: "same-origin" })).status,
        audit: (await fetch("/api/v1/admin/audit",
          { credentials: "same-origin" })).status,
      }));
      expect(serviceStatus.users).toBe(actor.protectedManager ? 200 : 403);
      expect(serviceStatus.roles).toBe(actor.protectedManager ? 200 : 403);
      expect(serviceStatus.permissions).toBe(actor.protectedManager ? 200 : 403);
      expect(serviceStatus.scopedOrders).toBe(actor.username === "e2e_technician" ? 403 : 200);
      expect(serviceStatus.undecidedReports).toBe(403);
      expect(serviceStatus.operations).toBe(actor.protectedManager ? 200 : 403);
      expect(serviceStatus.audit).toBe(actor.protectedManager ? 200 : 403);

      if (actor.username === "e2e_technician") {
        const financialRequests: string[] = [];
        page.on("request", (request) => {
          if (/\/api\/v1\/(orders|invoices|receipts|reports|report-jobs)(\/|\?|$)/
            .test(request.url())) financialRequests.push(request.url());
        });
        // Browser-only reruns retain disposable tasks from earlier suites.
        // Scope this empty-state assertion to a fresh impossible search.
        const absentTask = `صلاحية-فارغة-${crypto.randomUUID()}`;
        await page.goto(`${service.origin}/tasks?search=${encodeURIComponent(absentTask)}`);
        await expect(page.getByRole("heading", { name: "المهام", exact: true })).toBeVisible();
        await expect(page.getByText("لا توجد مهام مطابقة لهذه الحالة أو الفلاتر."))
          .toBeVisible();
        await page.goto(`${service.origin}/tasks/test-id`);
        await expect(page.getByRole("heading", { name: "تعذر عرض المهمة" })).toBeVisible();
        for (const forbiddenTaskPath of ["tasks/new", "tasks/test-id/edit"]) {
          await page.goto(`${service.origin}/${forbiddenTaskPath}`);
          await expect(page.getByRole("heading", { name: "غير مصرح بالوصول" })).toBeVisible();
        }
        for (const forbiddenPath of ["orders", "orders/new", "orders/test-id",
          "reports", "catalog", "admin/company", "admin/operations", "admin/audit"]) {
          await page.goto(`${service.origin}/${forbiddenPath}`);
          await expect(page.getByRole("heading", { name: "غير مصرح بالوصول" })).toBeVisible();
        }
        await page.goto(service.origin);
        await expect(page.getByRole("heading", { name: "بيانات العمل" })).toBeVisible();
        await expect(page.locator(".navigation__item").filter({ hasText: "الطلبات" })).toHaveCount(0);
        if (process.env.ROWAD_TEST_EVIDENCE_DIR) {
          await page.screenshot({ path: join(process.env.ROWAD_TEST_EVIDENCE_DIR,
            "browser-artifacts", "06.05-technician-home.png"), fullPage: true });
        }
        expect(financialRequests).toEqual([]);
      }
      if (actor.username === "e2e_employee") {
        await page.goto(`${service.origin}/orders`);
        await expect(page.getByRole("heading", { name: "الطلبات", exact: true })).toBeVisible();
        await page.goto(`${service.origin}/orders/new`);
        await expect(page.getByRole("heading", { name: "إنشاء طلب" })).toBeVisible();
        await page.goto(`${service.origin}/orders/test-id/edit`);
        await expect(page.getByRole("heading", { name: "تعذر تحميل الطلب للتعديل" })).toBeVisible();
        await page.goto(`${service.origin}/tasks/new`);
        await expect(page.getByRole("heading", { name: "إنشاء مهمة" })).toBeVisible();
        await page.goto(`${service.origin}/tasks/test-id/edit`);
        await expect(page.getByRole("heading", { name: "تعذر فتح المهمة" })).toBeVisible();
      }
      if (actor.username === "e2e_manager") {
        await page.goto(service.origin);
        await expect(page.getByRole("heading", { name: "بيانات العمل" })).toBeVisible();
        if (process.env.ROWAD_TEST_EVIDENCE_DIR) {
          await page.screenshot({ path: join(process.env.ROWAD_TEST_EVIDENCE_DIR,
            "browser-artifacts", "06.05-manager-home.png"), fullPage: true });
        }
        await page.goto(`${service.origin}/orders`);
        await expect(page.getByRole("heading", { name: "الطلبات", exact: true })).toBeVisible();
        await page.goto(`${service.origin}/orders/00000000-0000-4000-8000-ffffffffffff`);
        await expect(page.getByRole("heading", { name: "تعذر عرض الطلب" })).toBeVisible();
        await page.goto(`${service.origin}/tasks/test-id`);
        await expect(page.getByRole("heading", { name: "تعذر عرض المهمة" })).toBeVisible();
        await page.goto(`${service.origin}/orders/new`);
        await expect(page.getByRole("heading", { name: "غير مصرح بالوصول" })).toBeVisible();
        await page.goto(`${service.origin}/reports`);
        await expect(page.getByRole("heading", { name: "التقارير والتحليلات" })).toBeVisible();
        await page.goto(`${service.origin}/admin/operations`);
        await expect(page.getByRole("heading", { name: "حالة النظام والنسخ الاحتياطي" }))
          .toBeVisible();
        await page.goto(`${service.origin}/admin/audit`);
        await expect(page.getByRole("heading", { name: "سجل الإجراءات" })).toBeVisible();
        await expect(page.getByRole("table", { name: /إجراءات المستخدمين/ })).toBeVisible();
        expect(await page.evaluate(async () => (await fetch(
          "/api/v1/admin/audit?from=2026-01-01T00%3A00%3A00Z&to=2027-01-01T00%3A00%3A00Z",
          { credentials: "same-origin" })).status)).toBe(200);
        const loginAudit = await page.evaluate(async () => {
          const response = await fetch(
            "/api/v1/admin/audit?method=POST&search=%2Fapi%2Fv1%2Fauth%2Flogin",
            { credentials: "same-origin" });
          return response.json();
        });
        expect(loginAudit.items).toEqual(expect.arrayContaining([expect.objectContaining({
          actorUsername: "e2e_manager", attemptedUsername: "e2e_manager",
          requestPath: "/api/v1/auth/login",
          httpStatus: 200, outcome: "SUCCESS",
        })]));
        await page.goto(`${service.origin}/catalog`);
        await expect(page.getByRole("heading", { name: "المنتجات والخدمات" })).toBeVisible();
        await expect(page.getByRole("button", { name: "إضافة صنف" })).toBeEnabled();
        expect(await page.evaluate(async () => (await fetch(
          "/api/v1/catalog/items?status=all", { credentials: "same-origin" })).status)).toBe(200);
        const settingsAccess = await page.evaluate(async () => {
          const read = await fetch("/api/v1/admin/company", { credentials: "same-origin" });
          const settings = await read.json();
          const { token } = await (await fetch("/api/v1/auth/csrf",
            { credentials: "same-origin" })).json();
          const update = await fetch("/api/v1/admin/company", {
            method: "PUT", credentials: "same-origin",
            headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": token,
              "If-Match": `"${settings.version}"` },
            body: JSON.stringify({ legalName: "", commercialRegistration: settings.commercialRegistration,
              vatRegistration: settings.vatRegistration, address: settings.address,
              phone: settings.phone, email: settings.email, website: settings.website }),
          });
          return { read: read.status, update: update.status };
        });
        expect(settingsAccess).toEqual({ read: 200, update: 422 });
        await page.goto(`${service.origin}/admin/company`);
        await expect(page.getByRole("heading", { name: "تعديل بيانات الشركة" })).toBeVisible();
        const logoAccess = await page.evaluate(async () => {
          const id = "00000000-0000-4000-8000-000000000001";
          const read = await fetch(`/api/v1/admin/brand-assets/${id}`,
            { credentials: "same-origin" });
          const { token } = await (await fetch("/api/v1/auth/csrf",
            { credentials: "same-origin" })).json();
          const upload = await fetch("/api/v1/admin/brand-assets?variant=FULL_COLOR&filename=logo.png", {
            method: "POST", credentials: "same-origin",
            headers: { "Content-Type": "image/png", "X-CSRF-TOKEN": token,
              "If-Match": '"0"' }, body: new Blob(["not-an-approved-png"], { type: "image/png" }),
          });
          return { read: read.status, upload: upload.status };
        });
        expect(logoAccess).toEqual({ read: 404, upload: 422 });
      }
    }

    const managerPage = contexts[2].pages()[0];
    const negative = await managerPage.evaluate(async () => {
      const guessed = "e6a7fe49-0a11-49ee-97e2-5d68ed1c6d89";
      const missingCsrf = await fetch("/api/v1/admin/users", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json" }, body: "{}" });
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const guessedUser = await fetch(`/api/v1/admin/users/${guessed}`, { method: "PATCH",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "If-Match": '"0"' },
        body: JSON.stringify({ displayName: "لا يوجد" }) });
      return { csrf: missingCsrf.status, guessed: guessedUser.status };
    });
    expect(negative.csrf).toBe(403);
    expect(negative.guessed).toBe(404);
    expect((await contexts[4].pages()[0].evaluate(async () =>
      (await fetch("/api/v1/auth/me", { credentials: "same-origin" })).json())).permissions)
      .not.toContain("payments.confirm");
    expect((await contexts[5].pages()[0].evaluate(async () =>
      (await fetch("/api/v1/auth/me", { credentials: "same-origin" })).json())).permissions)
      .toContain("payments.confirm");
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await service.close();
  }
});
