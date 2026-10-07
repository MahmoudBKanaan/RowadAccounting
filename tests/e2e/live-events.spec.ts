import { expect, test, type BrowserContext, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";
import { createOrderWithTaskLines } from "./fixtures/task-order.mjs";

type Notice = { eventId: number; type: string; entityId: string; entityVersion: number };

async function login(context: BrowserContext, origin: string, username: string,
  password = "Rowad-Test-2026!"): Promise<Page> {
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill(password);
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  return page;
}

async function command(page: Page, path: string, method: string, body?: unknown) {
  return page.evaluate(async ({ path, method, body }) => {
    const { token } = await (await fetch("/api/v1/auth/csrf")).json();
    const response = await fetch(path, { method, headers: {
      "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID(),
      ...(body === undefined ? {} : { "Content-Type": "application/json" }),
    }, ...(body === undefined ? {} : { body: JSON.stringify(body) }) });
    return { status: response.status, body: response.status === 204 ? null
      : await response.json().catch(() => null) };
  }, { path, method, body });
}

async function createTask(page: Page, title: string, beforeCreate?: () => void) {
  const order = await createOrderWithTaskLines(page, 1);
  const uploaded = await page.evaluate(async () => {
    const { token } = await (await fetch("/api/v1/auth/csrf")).json();
    const form = new FormData();
    form.append("file", new Blob(["%PDF-1.7\nDisposable LAN-event design\n%%EOF\n"],
      { type: "application/pdf" }), "design.pdf");
    const response = await fetch("/api/v1/uploads", { method: "POST",
      headers: { "X-CSRF-TOKEN": token }, body: form });
    return { status: response.status, body: await response.json() };
  });
  expect(uploaded.status, JSON.stringify(uploaded.body)).toBe(201);
  beforeCreate?.();
  const created = await command(page, "/api/v1/tasks", "POST", {
    title, description: null, conditions: null, applicationOptions: [],
    orderId: order.id, orderLineIds: [order.lines[0].id], deliveryHours: 24,
    attachments: [{ uploadId: uploaded.body.uploadId, orderLineId: order.lines[0].id,
      kind: "DESIGN", position: 1 }],
  });
  expect(created.status, JSON.stringify(created.body)).toBe(201);
  return created.body.id as string;
}

async function observe(page: Page) {
  await page.evaluate(() => {
    const state = window as any;
    state.liveProbe = { ready: false, notices: [] as Notice[], gaps: [] as unknown[], errors: 0 };
    const stream = new EventSource("/api/v1/events");
    state.liveProbe.stream = stream;
    stream.addEventListener("ready", () => { state.liveProbe.ready = true; });
    stream.addEventListener("change", (event) => state.liveProbe.notices.push(
      { ...JSON.parse((event as MessageEvent).data), observedAt: performance.now() }));
    stream.addEventListener("replay-gap", (event) => state.liveProbe.gaps.push(
      JSON.parse((event as MessageEvent).data)));
    stream.addEventListener("error", () => { state.liveProbe.errors++; });
  });
  await page.waitForFunction(() => (window as any).liveProbe?.ready);
}

async function seen(page: Page, type: string, entityId: string) {
  await page.waitForFunction(({ type, entityId }) => (window as any).liveProbe.notices.some(
    (notice: Notice) => notice.type === type && notice.entityId === entityId),
  { type, entityId }, { timeout: 30_000 });
  return page.evaluate(({ type, entityId }) => (window as any).liveProbe.notices.find(
    (notice: Notice) => notice.type === type && notice.entityId === entityId),
  { type, entityId });
}

test("independent HTTPS clients see permitted task and financial transitions without leakage", async ({ browser }) => {
  test.setTimeout(180_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires guarded disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const contexts = await Promise.all(Array.from({ length: 4 }, () =>
    browser.newContext({ ignoreHTTPSErrors: true })));
  const latencies: Array<{ event: string; ms: number }> = [];
  try {
    const employee = await login(contexts[0], service.origin, "e2e_employee");
    const technician = await login(contexts[1], service.origin, "e2e_technician");
    const cashier = await login(contexts[2], service.origin, "e2e_cashier");
    const manager = await login(contexts[3], service.origin, "e2e_manager");
    await Promise.all([observe(employee), observe(technician), observe(cashier), observe(manager)]);
    const financialRequests: string[] = [];
    technician.on("request", (request) => {
      if (/\/api\/v1\/(orders|payments|refunds|reports)/.test(request.url()))
        financialRequests.push(new URL(request.url()).pathname);
    });

    let start = 0;
    const task = await createTask(employee, `LAN event task ${Date.now()}`,
      () => { start = Date.now(); });
    await seen(technician, "TASK_CREATED", task);
    latencies.push({ event: "TASK_CREATED", ms: Date.now() - start });
    start = Date.now();
    const claim = await command(technician, `/api/v1/tasks/${task}/start`, "POST");
    expect(claim.status, JSON.stringify(claim.body)).toBe(200);
    await seen(employee, "TASK_STARTED", task);
    latencies.push({ event: "TASK_STARTED", ms: Date.now() - start });
    start = Date.now();
    const complete = await command(technician, `/api/v1/tasks/${task}/complete`, "POST");
    expect(complete.status, JSON.stringify(complete.body)).toBe(200);
    await seen(employee, "TASK_COMPLETED", task);
    latencies.push({ event: "TASK_COMPLETED", ms: Date.now() - start });

    const failedTask = await createTask(employee, `LAN event fail ${Date.now()}`);
    await seen(technician, "TASK_CREATED", failedTask);
    expect((await command(technician, `/api/v1/tasks/${failedTask}/start`, "POST")).status).toBe(200);
    start = Date.now();
    const failed = await command(technician, `/api/v1/tasks/${failedTask}/fail`, "POST",
      { failureReason: "تعذر التنفيذ في اختبار البث" });
    expect(failed.status, JSON.stringify(failed.body)).toBe(200);
    await seen(employee, "TASK_FAILED", failedTask);
    latencies.push({ event: "TASK_FAILED", ms: Date.now() - start });

    const created = await command(employee, "/api/v1/orders", "POST", {
      customerName: `LAN event customer ${Date.now()}`, customerPhone: "0512345678", pricingMode: "CATALOG",
      discountPercent: 0, items: [{
        catalogItemId: "00000000-0000-4000-8700-000000000001",
        catalogVersion: 0, quantity: "1.000",
      }],
    });
    expect(created.status, JSON.stringify(created.body)).toBe(201);
    const order = created.body.id as string;
    start = Date.now();
    const invoice = await command(employee, `/api/v1/orders/${order}/invoice`, "POST");
    expect(invoice.status).toBe(201);
    await seen(manager, "INVOICE_ISSUED", invoice.body.id);
    latencies.push({ event: "INVOICE_ISSUED", ms: Date.now() - start });
    start = Date.now();
    expect((await command(cashier, `/api/v1/orders/${order}/payment`, "POST")).status).toBe(200);
    await seen(manager, "ORDER_PAID", order);
    latencies.push({ event: "ORDER_PAID", ms: Date.now() - start });
    start = Date.now();
    expect((await command(manager, `/api/v1/orders/${order}/refund`, "POST",
      { note: null })).status).toBe(200);
    await seen(cashier, "ORDER_REFUNDED", order);
    latencies.push({ event: "ORDER_REFUNDED", ms: Date.now() - start });

    const captured = await technician.evaluate(() => (window as any).liveProbe.notices);
    expect(captured.every((notice: Notice) => Object.keys(notice).sort().join(",")
      === "entityId,entityVersion,eventId,observedAt,type")).toBe(true);
    expect(captured.some((notice: Notice) => notice.entityId === order)).toBe(false);
    expect(JSON.stringify(captured)).not.toMatch(/gross|amount|customer/i);
    expect(financialRequests).toEqual([]);
    console.log(`14.06 disposable visibility measurements: ${JSON.stringify(latencies)}`);
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await service.close();
  }
});

test("reset, deactivation and re-role revoke an already-open event stream", async ({ browser }) => {
  test.setTimeout(180_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires guarded disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const managerContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const staffContexts: BrowserContext[] = [];
  try {
    const manager = await login(managerContext, service.origin, "e2e_manager");
    const roles = await manager.evaluate(async () =>
      (await fetch("/api/v1/admin/roles")).json() as Promise<Array<{ id: string; code: string }>>);
    const technicianRole = roles.find((role) => role.code === "TECHNICIAN")!.id;
    const employeeRole = roles.find((role) => role.code === "EMPLOYEE")!.id;
    for (const change of ["reset", "disable", "re-role"] as const) {
      const username = `event_${change.replace("-", "")}_${crypto.randomUUID().slice(0, 8)}`;
      const created = await command(manager, "/api/v1/admin/users", "POST", {
        username, displayName: `فني ${change}`, roleIds: [technicianRole],
      });
      expect(created.status, JSON.stringify(created.body)).toBe(201);
      const id = created.body.user.id as string;
      const context = await browser.newContext({ ignoreHTTPSErrors: true });
      staffContexts.push(context);
      const staff = await context.newPage();
      await staff.goto(service.origin);
      await staff.getByLabel("اسم المستخدم").fill(username);
      await staff.getByLabel("كلمة المرور", { exact: true })
        .fill(created.body.temporaryPassword);
      await staff.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(staff.getByRole("heading", { name: "تغيير كلمة المرور المؤقتة" })).toBeVisible();
      await staff.getByLabel("كلمة المرور الحالية").fill(created.body.temporaryPassword);
      const password = `Event-Test-${crypto.randomUUID()}!`;
      await staff.getByLabel("كلمة المرور الجديدة").fill(password);
      await staff.getByRole("button", { name: "تغيير كلمة المرور ومتابعة الدخول" }).click();
      await expect(staff.getByRole("heading", { name: "تسجيل الدخول" })).toBeVisible();
      await staff.getByLabel("اسم المستخدم").fill(username);
      await staff.getByLabel("كلمة المرور", { exact: true }).fill(password);
      await staff.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(staff.locator(".topbar__identity strong")).toBeVisible();
      await observe(staff);

      const version = await manager.evaluate(async (name) => {
        const response = await fetch(`/api/v1/admin/users?search=${encodeURIComponent(name)}`);
        const page = await response.json();
        return page.items.find((user: { username: string }) => user.username === name).version;
      }, username);

      const changed = await manager.evaluate(async ({ id, change, version, employeeRole }) => {
        const { token } = await (await fetch("/api/v1/auth/csrf")).json();
        const path = `/api/v1/admin/users/${id}`;
        const response = await fetch(change === "reset" ? `${path}/reset-password` : path, {
          method: change === "reset" ? "POST" : "PATCH",
          headers: { "X-CSRF-TOKEN": token, "If-Match": `"${version}"`,
            "Content-Type": "application/json" },
          ...(change === "reset" ? {} : { body: JSON.stringify(change === "disable"
            ? { active: false } : { roleIds: [employeeRole] }) }),
        });
        return { status: response.status, body: await response.json().catch(() => null) };
      }, { id, change, version, employeeRole });
      expect(changed.status, JSON.stringify(changed.body)).toBe(200);
      await expect.poll(async () => (await context.request.get(
        `${service.origin}/api/v1/auth/me`, { ignoreHTTPSErrors: true })).status(),
      { timeout: 12_000 }).toBe(401);
      const stream = await context.request.get(`${service.origin}/api/v1/events`,
        { ignoreHTTPSErrors: true, timeout: 5_000 });
      expect(stream.status()).toBe(401);
    }
  } finally {
    await Promise.all(staffContexts.map((context) => context.close()));
    await managerContext.close();
    await service.close();
  }
});

test("backend loss during payment shows uncertainty and same-key retry resolves once", async ({ browser }) => {
  test.setTimeout(90_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires guarded disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const cashierContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const employee = await login(employeeContext, service.origin, "e2e_employee");
    const cashier = await login(cashierContext, service.origin, "e2e_cashier");
    const created = await command(employee, "/api/v1/orders", "POST", {
      customerName: `Outage event ${Date.now()}`, customerPhone: "0512345678", pricingMode: "CATALOG",
      discountPercent: 0, items: [{
        catalogItemId: "00000000-0000-4000-8700-000000000001",
        catalogVersion: 0, quantity: "1.000",
      }],
    });
    expect(created.status).toBe(201);
    const order = created.body.id as string;
    await cashier.goto(`${service.origin}/orders/${order}`);
    await cashier.getByRole("button", { name: "تسجيل الدفعة", exact: true }).click();
    const keys: string[] = [];
    await cashier.route(`**/api/v1/orders/${order}/payment`, async (route) => {
      keys.push(route.request().headers()["idempotency-key"]);
      service.pauseBackendApi();
      await route.abort("failed");
      await cashier.unroute(`**/api/v1/orders/${order}/payment`);
    });
    await cashier.getByRole("dialog", { name: "تسجيل الدفعة" })
      .getByRole("button", { name: "نعم، سجل الدفعة" }).click();
    await expect(cashier.getByRole("button", {
      name: "التحقق من نتيجة الدفعة بالمفتاح نفسه" })).toBeVisible();
    await expect(cashier.getByText("تم تسجيل الدفعة في النظام.")).toHaveCount(0);
    service.resumeBackendApi();
    const beforeRetry = await command(cashier, `/api/v1/orders/${order}`, "GET");
    expect(beforeRetry.status).toBe(200);
    expect(beforeRetry.body.status).toBe("PENDING_PAYMENT");
    cashier.on("request", (request) => {
      if (request.url().endsWith(`/api/v1/orders/${order}/payment`))
        keys.push(request.headers()["idempotency-key"]);
    });
    await cashier.getByRole("button", {
      name: "التحقق من نتيجة الدفعة بالمفتاح نفسه" }).click();
    await expect(cashier.locator(".order-detail__facts .status-badge")).toContainText("مدفوع");
    expect(keys).toHaveLength(2);
    expect(keys[1]).toBe(keys[0]);
    const read = await command(cashier, `/api/v1/orders/${order}`, "GET");
    expect(read.status).toBe(200);
    expect(read.body.status).toBe("PAID");
  } finally {
    service.resumeBackendApi();
    await Promise.all([employeeContext.close(), cashierContext.close()]);
    await service.close();
  }
});
