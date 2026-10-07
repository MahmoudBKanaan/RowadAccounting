import { expect, test, type BrowserContext, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";
import { createOrderWithTaskLines } from "./fixtures/task-order.mjs";

async function login(context: BrowserContext, origin: string, username: string): Promise<Page> {
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(username);
  await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  return page;
}

async function stream(page: Page) {
  await page.evaluate(() => {
    const state = window as typeof window & { rowadSse?: {
      ready: boolean; errors: number; notices: Array<Record<string, unknown>>;
      source: EventSource } };
    const source = new EventSource("/api/v1/events");
    state.rowadSse = { ready: false, errors: 0, notices: [], source };
    source.addEventListener("ready", () => { state.rowadSse!.ready = true; });
    source.addEventListener("error", () => { state.rowadSse!.errors += 1; });
    source.addEventListener("change", (event) => {
      state.rowadSse!.notices.push(JSON.parse((event as MessageEvent).data));
    });
  });
  await page.waitForFunction(() => (window as any).rowadSse?.ready === true);
}

test("SSE scopes committed task and financial notices to live role sessions", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const contexts = await Promise.all(Array.from({ length: 3 }, () =>
    browser.newContext({ ignoreHTTPSErrors: true })));
  try {
    const employee = await login(contexts[0], service.origin, "e2e_employee");
    const technician = await login(contexts[1], service.origin, "e2e_technician");
    const cashier = await login(contexts[2], service.origin, "e2e_cashier");
    await Promise.all([stream(employee), stream(technician), stream(cashier)]);

    const order = await employee.evaluate(async () => {
      const csrf = await (await fetch("/api/v1/auth/csrf")).json();
      const response = await fetch("/api/v1/orders", { method: "POST",
        headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": csrf.token,
          "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ customerName: "عميل أحداث", customerPhone: "0512345678",
          pricingMode: "CATALOG", discountPercent: 0,
          items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "1.000" }] }) });
      return { status: response.status, body: await response.json() };
    });
    expect(order.status).toBe(201);
    await employee.waitForFunction((id) => (window as any).rowadSse.notices.some(
      (notice: any) => notice.entityId === id && notice.type === "ORDER_CREATED"), order.body.id);
    const orderEventId = await employee.evaluate((id) => (window as any).rowadSse.notices.find(
      (notice: any) => notice.entityId === id && notice.type === "ORDER_CREATED").eventId,
    order.body.id);
    await employee.waitForFunction((id) => Object.keys(sessionStorage).some((key) =>
      key.startsWith("rowad.events.lastSeen.") && Number(sessionStorage.getItem(key)) >= id),
    orderEventId);
    await expect.poll(() => technician.evaluate(() => (window as any).rowadSse.notices.length))
      .toBe(0);
    await contexts[0].setOffline(true);
    await employee.waitForTimeout(1_500);
    await contexts[0].setOffline(false);
    const invoice = await employee.evaluate(async (orderId) => {
      const csrf = await (await fetch("/api/v1/auth/csrf")).json();
      const response = await fetch(`/api/v1/orders/${orderId}/invoice`, { method: "POST",
        headers: { "X-CSRF-TOKEN": csrf.token, "Idempotency-Key": crypto.randomUUID() } });
      return { status: response.status, body: await response.json() };
    }, order.body.id);
    expect(invoice.status).toBe(201);
    await employee.waitForFunction(() => (window as any).rowadSse.notices.some(
      (notice: any) => notice.type === "INVOICE_ISSUED"));
    await employee.waitForFunction((id) => Object.keys(sessionStorage).some((key) =>
      key.startsWith("rowad.events.lastSeen.") && Number(sessionStorage.getItem(key)) > id),
    orderEventId);

    const taskOrder = await createOrderWithTaskLines(employee, 1);
    const task = await employee.evaluate(async ({ orderId, lineId }) => {
      const csrf = await (await fetch("/api/v1/auth/csrf")).json();
      const form = new FormData();
      form.append("file", new Blob(["%PDF-1.7\nDisposable SSE test design\n%%EOF\n"],
        { type: "application/pdf" }), "design.pdf");
      const upload = await fetch("/api/v1/uploads", { method: "POST",
        headers: { "X-CSRF-TOKEN": csrf.token }, body: form });
      const staged = await upload.json();
      if (upload.status !== 201) return { status: upload.status, body: staged };
      const response = await fetch("/api/v1/tasks", { method: "POST",
        headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": csrf.token,
          "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ title: `إشعار للفني ${Date.now()}`, description: null,
          conditions: null, applicationOptions: [], orderId, orderLineIds: [lineId],
          deliveryHours: 24,
          attachments: [{ uploadId: staged.uploadId, orderLineId: lineId,
            kind: "DESIGN", position: 1 }] }) });
      return { status: response.status, body: await response.json() };
    }, { orderId: taskOrder.id, lineId: taskOrder.lines[0].id });
    expect(task.status, JSON.stringify(task.body)).toBe(201);
    const taskId = task.body.id;
    await technician.waitForFunction((id) => (window as any).rowadSse.notices.some(
      (notice: any) => notice.entityId === id && notice.type === "TASK_CREATED"), taskId);
    const techNotices = await technician.evaluate(() => (window as any).rowadSse.notices);
    expect(techNotices.every((notice: any) => Object.keys(notice).sort().join(",")
      === "entityId,entityVersion,eventId,type")).toBe(true);
    expect(techNotices.some((notice: any) => notice.entityId === order.body.id)).toBe(false);
    expect(JSON.stringify(techNotices)).not.toContain("grossTotal");
    expect(JSON.stringify(techNotices)).not.toContain("115.00");
    expect(await technician.evaluate(() => (window as any).rowadSse.errors)).toBe(0);
    const replay = await technician.evaluate(async ({ cursor, taskId }) => {
      const abort = new AbortController();
      const timer = setTimeout(() => abort.abort(), 7_000);
      try {
        const response = await fetch("/api/v1/events", {
          headers: { "Last-Event-ID": String(cursor) }, signal: abort.signal });
        const reader = response.body!.getReader();
        let body = "";
        while (!body.includes(taskId)) {
          const next = await reader.read();
          if (next.done) break;
          body += new TextDecoder().decode(next.value);
        }
        return { status: response.status, body };
      } finally { clearTimeout(timer); abort.abort(); }
    }, { cursor: orderEventId - 1, taskId });
    expect(replay.status).toBe(200);
    expect(replay.body).toContain(taskId);
    expect(replay.body).not.toContain(order.body.id);
    expect(replay.body).not.toContain("INVOICE_ISSUED");
    const queryReplay = await technician.evaluate(async ({ cursor, taskId }) => {
      const abort = new AbortController();
      const timer = setTimeout(() => abort.abort(), 7_000);
      try {
        const response = await fetch(`/api/v1/events?after=${cursor}`, { signal: abort.signal });
        const reader = response.body!.getReader();
        let body = "";
        while (!body.includes(taskId)) {
          const next = await reader.read();
          if (next.done) break;
          body += new TextDecoder().decode(next.value);
        }
        return { status: response.status, body };
      } finally { clearTimeout(timer); abort.abort(); }
    }, { cursor: orderEventId - 1, taskId });
    expect(queryReplay.status).toBe(200);
    expect(queryReplay.body).toContain(taskId);

    const badCursor = await cashier.evaluate(async () => {
      const response = await fetch("/api/v1/events", { headers: { "Last-Event-ID": "not-a-number" } });
      return { status: response.status, body: await response.json() };
    });
    expect(badCursor.status).toBe(400);
    expect(badCursor.body.code).toBe("EVENT_CURSOR_INVALID");

    const logout = await technician.evaluate(async () => {
      const csrf = await (await fetch("/api/v1/auth/csrf")).json();
      return (await fetch("/api/v1/auth/logout", { method: "POST",
        headers: { "X-CSRF-TOKEN": csrf.token } })).status;
    });
    expect(logout).toBe(204);
    await technician.waitForFunction(() => (window as any).rowadSse.errors > 0);
    expect(await technician.evaluate(async () => (await fetch("/api/v1/events")).status))
      .toBe(401);
  } finally {
    await Promise.all(contexts.map(async (context) => {
      for (const page of context.pages()) {
        await page.evaluate(() => (window as any).rowadSse?.source?.close()).catch(() => {});
      }
      await context.close();
    }));
    await service.close();
  }
});
