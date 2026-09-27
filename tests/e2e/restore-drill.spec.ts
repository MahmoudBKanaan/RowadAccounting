import { expect, test, type Browser, type BrowserContext, type Page } from "@playwright/test";
import { createHash, randomUUID } from "node:crypto";
import { readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";

type Sample = { id: string; sha256: string };
type Drill = {
  origin: string; snapshotId: string; cutoffUtc: string; releaseId: string;
  designSamplePath: string; designSampleSha256: string;
  existing: { invoice: Sample; receipt: Sample; file: Sample };
  evidenceDirectory: string;
};
const configPath = process.env.ROWAD_RESTORE_DRILL_CONFIG;
const families = [
  ["order-register", "creation"], ["current-financial-position", "creation"],
  ["payment-refund-activity", "event"], ["sales-by-employee", "creation"],
  ["products-services", "creation"], ["internal-vat", "issue"],
  ["task-overview", "creation"], ["technician-activity", "start"],
] as const;
const sha256 = (bytes: Buffer) => createHash("sha256").update(bytes).digest("hex");

async function login(browser: Browser, origin: string, role: string) {
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel("اسم المستخدم").fill(`restore_drill_${role}`);
  await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
  await page.getByRole("button", { name: "تسجيل الدخول" }).click();
  await expect(page.locator(".topbar__identity strong")).toBeVisible();
  expect(await page.locator("html").getAttribute("lang")).toBe("ar");
  expect(await page.locator("html").getAttribute("dir")).toBe("rtl");
  const font = await page.evaluate(async () => {
    await document.fonts.load("400 16px Almarai");
    return document.fonts.check("400 16px Almarai");
  });
  expect(font).toBe(true);
  const me = await page.evaluate(async () => {
    const response = await fetch("/api/v1/auth/me", { credentials: "same-origin" });
    return { status: response.status, body: await response.json() };
  });
  expect(me.status).toBe(200);
  expect(me.body.username).toBe(`restore_drill_${role}`);
  return { context, page };
}

async function command(page: Page, path: string, method: string, body?: unknown) {
  return page.evaluate(async ({ path, method, body }) => {
    const { token } = await (await fetch("/api/v1/auth/csrf", { credentials: "same-origin" })).json();
    const response = await fetch(path, { method, credentials: "same-origin", headers: {
      "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID(),
      ...(body === undefined ? {} : { "Content-Type": "application/json" }),
    }, ...(body === undefined ? {} : { body: JSON.stringify(body) }) });
    const text = await response.text();
    let result: unknown = null;
    try { result = text ? JSON.parse(text) : null; } catch { result = text; }
    return { status: response.status, body: result };
  }, { path, method, body });
}

async function waitForPdf(context: BrowserContext, url: string) {
  await expect.poll(async () => (await context.request.get(url)).status(),
    { timeout: 180_000 }).toBe(200);
  const response = await context.request.get(url);
  expect(response.headers()["content-type"]).toContain("application/pdf");
  const bytes = await response.body();
  expect(bytes.subarray(0, 5).toString("ascii")).toBe("%PDF-");
  return bytes;
}

async function checkExisting(context: BrowserContext, origin: string, sample: Sample,
  path: string) {
  const response = await context.request.get(`${origin}${path.replace("{id}", sample.id)}`);
  expect(response.status()).toBe(200);
  const bytes = await response.body();
  expect(sha256(bytes)).toBe(sample.sha256);
  return { id: sample.id, bytes: bytes.length, sha256: sha256(bytes) };
}

test("restored copy passes complete Arabic business smoke workflow", async ({ browser }) => {
  test.setTimeout(900_000);
  test.skip(!configPath, "Only the guarded restore-drill runner may supply a verified restored copy");
  const cfg = JSON.parse(await readFile(configPath!, "utf8")) as Drill;
  expect(cfg.origin).toMatch(/^https:\/\/127\.0\.0\.1:\d{2,5}$/);
  expect(cfg.snapshotId).toMatch(/^[a-f0-9]{64}$/);
  const sessions: Array<{ context: BrowserContext; page: Page }> = [];
  const evidence: Record<string, unknown> = {
    snapshotId: cfg.snapshotId, cutoffUtc: cfg.cutoffUtc, releaseId: cfg.releaseId,
    startedAtUtc: new Date().toISOString(),
  };
  try {
    for (const role of ["manager", "employee", "cashier", "technician"]) {
      sessions.push(await login(browser, cfg.origin, role));
    }
    const [manager, employee, cashier, technician] = sessions.map((item) => item.page);
    await manager.screenshot({ path: join(cfg.evidenceDirectory, "arabic-manager.png"),
      fullPage: true });
    const readStatus = (page: Page, path: string) => page.evaluate(async (path) =>
      (await fetch(path, { credentials: "same-origin" })).status, path);
    expect(await readStatus(technician, "/api/v1/orders")).toBe(403);
    expect(await readStatus(technician,
      "/api/v1/reports/payment-refund-activity?dateBasis=event")).toBe(403);
    expect(await readStatus(employee, "/api/v1/admin/users")).toBe(403);
    expect(await readStatus(manager, "/api/v1/admin/users")).toBe(200);

    const existing = {
      invoice: await checkExisting(sessions[0].context, cfg.origin, cfg.existing.invoice,
        "/api/v1/invoices/{id}/pdf"),
      receipt: await checkExisting(sessions[0].context, cfg.origin, cfg.existing.receipt,
        "/api/v1/receipts/{id}/pdf"),
      file: await checkExisting(sessions[0].context, cfg.origin, cfg.existing.file,
        "/api/v1/files/{id}/download"),
    };
    evidence.existing = existing;

    await technician.getByRole("link", { name: "حسابي" }).click();
    await technician.getByRole("button", { name: "تفعيل التنبيهات الصوتية" }).click();
    await expect(technician.getByRole("button", { name: "إيقاف التنبيهات الصوتية" }))
      .toHaveAttribute("aria-pressed", "true");
    await technician.getByRole("button", { name: "تجربة الصوت" }).click();
    evidence.soundActivation = "manual-click-activated; audible output depends on browser/device";

    const order = await command(employee, "/api/v1/orders", "POST", {
      customerName: "عميل تجربة الاستعادة", pricingMode: "CATALOG", discountPercent: 0,
      customerPhone: "0512345678",
      items: [{ catalogItemId: "00000000-0000-4000-8900-000000000005",
        catalogVersion: 0, quantity: "1.000" }],
    });
    expect(order.status, JSON.stringify(order.body)).toBe(201);
    const orderId = (order.body as { id: string }).id;
    const detail = await employee.evaluate(async (id) =>
      (await (await fetch(`/api/v1/orders/${id}`)).json()), orderId);
    expect(detail.number).toMatch(/^[0-9]{8}$/);
    expect(detail.grossTotal).toBe("115.00");
    await employee.goto(`${cfg.origin}/orders/${orderId}`);
    await expect(employee.getByText("عميل تجربة الاستعادة")).toBeVisible();
    await employee.screenshot({ path: join(cfg.evidenceDirectory, "arabic-order.png"),
      fullPage: true });
    const issued = await command(employee, `/api/v1/orders/${orderId}/invoice`, "POST");
    expect(issued.status, JSON.stringify(issued.body)).toBe(201);
    const invoiceId = (issued.body as { id: string }).id;
    const invoicePdf = await waitForPdf(sessions[1].context,
      `${cfg.origin}/api/v1/invoices/${invoiceId}/pdf`);
    await writeFile(join(cfg.evidenceDirectory, "new-invoice.pdf"), invoicePdf);
    expect(await readStatus(technician, `/api/v1/invoices/${invoiceId}/pdf`)).toBe(403);
    const paid = await command(cashier, `/api/v1/orders/${orderId}/payment`, "POST");
    expect(paid.status, JSON.stringify(paid.body)).toBe(200);
    const receiptId = (paid.body as { receiptId: string }).receiptId;
    const receiptPdf = await waitForPdf(sessions[2].context,
      `${cfg.origin}/api/v1/receipts/${receiptId}/pdf`);
    await writeFile(join(cfg.evidenceDirectory, "new-receipt.pdf"), receiptPdf);
    const refunded = await command(manager, `/api/v1/orders/${orderId}/refund`, "POST",
      { note: "استرداد تجربة الاستعادة" });
    expect(refunded.status, JSON.stringify(refunded.body)).toBe(200);
    const afterRefund = await employee.evaluate(async (id) =>
      (await (await fetch(`/api/v1/orders/${id}`)).json()), orderId);
    expect(afterRefund.status).toBe("REFUNDED");
    expect(afterRefund.invoice.id).toBe(invoiceId);
    expect(afterRefund.payment.receiptId).toBe(receiptId);
    expect(sha256(await waitForPdf(sessions[1].context,
      `${cfg.origin}/api/v1/invoices/${invoiceId}/pdf`))).toBe(sha256(invoicePdf));
    expect(sha256(await waitForPdf(sessions[2].context,
      `${cfg.origin}/api/v1/receipts/${receiptId}/pdf`))).toBe(sha256(receiptPdf));
    evidence.order = { id: orderId, number: detail.number, invoiceId,
      invoiceSha256: sha256(invoicePdf), receiptId, receiptSha256: sha256(receiptPdf),
      finalStatus: afterRefund.status };

    const design = await readFile(cfg.designSamplePath);
    expect(sha256(design)).toBe(cfg.designSampleSha256);
    const uploadDesign = () => employee.evaluate(async (base64) => {
      const { token } = await (await fetch("/api/v1/auth/csrf")).json();
      const bytes = Uint8Array.from(atob(base64), (char) => char.charCodeAt(0));
      const form = new FormData();
      form.append("file", new Blob([bytes], { type: "application/pdf" }), "restore-design.pdf");
      const response = await fetch("/api/v1/uploads", { method: "POST",
        headers: { "X-CSRF-TOKEN": token }, body: form });
      return { status: response.status, body: await response.json() };
    }, design.toString("base64"));
    const uploaded = await uploadDesign();
    expect(uploaded.status, JSON.stringify(uploaded.body)).toBe(201);
    const makeTask = async (title: string, attachments: unknown[]) => {
      const source = await command(employee, "/api/v1/orders", "POST", {
        customerName: `عميل ${title}`, customerPhone: "0512345678",
        pricingMode: "CATALOG", discountPercent: 0,
        items: [{ catalogItemId: "00000000-0000-4000-8900-000000000005",
          catalogVersion: 0, quantity: "1.000" }],
      });
      expect(source.status, JSON.stringify(source.body)).toBe(201);
      const taskOrderId = (source.body as { id: string }).id;
      const taskOrder = await employee.evaluate(async (id) =>
        (await (await fetch(`/api/v1/orders/${id}`)).json()), taskOrderId);
      const result = await command(employee, "/api/v1/tasks", "POST", {
        title, description: "تجربة استعادة", conditions: null,
        applicationOptions: [], attachments, orderId: taskOrderId,
        orderLineIds: [taskOrder.lines[0].id], deliveryHours: 24,
      });
      expect(result.status, JSON.stringify(result.body)).toBe(201);
      return (result.body as { id: string }).id;
    };
    const taskId = await makeTask(`مهمة استعادة ${randomUUID()}`,
      [{ uploadId: uploaded.body.uploadId, kind: "DESIGN", position: 1 }]);
    const task = await employee.evaluate(async (id) =>
      (await (await fetch(`/api/v1/tasks/${id}`)).json()), taskId);
    const fileId = task.attachments[0].id as string;
    const downloaded = await sessions[1].context.request.get(
      `${cfg.origin}/api/v1/files/${fileId}/download`);
    expect(downloaded.status()).toBe(200);
    expect(sha256(await downloaded.body())).toBe(cfg.designSampleSha256);
    expect((await command(technician, `/api/v1/tasks/${taskId}/start`, "POST")).status).toBe(200);
    expect((await command(technician, `/api/v1/tasks/${taskId}/complete`, "POST")).status).toBe(200);
    const completedTask = await employee.evaluate(async (id) =>
      (await (await fetch(`/api/v1/tasks/${id}`)).json()), taskId);
    expect(completedTask.status).toBe("COMPLETED");
    const failedUpload = await uploadDesign();
    expect(failedUpload.status, JSON.stringify(failedUpload.body)).toBe(201);
    const failedTaskId = await makeTask(`مهمة فشل استعادة ${randomUUID()}`,
      [{ uploadId: failedUpload.body.uploadId, kind: "DESIGN", position: 1 }]);
    expect((await command(technician, `/api/v1/tasks/${failedTaskId}/start`, "POST")).status).toBe(200);
    expect((await command(technician, `/api/v1/tasks/${failedTaskId}/fail`, "POST",
      { failureReason: "سبب فشل تجريبي" })).status).toBe(200);
    const failedTask = await employee.evaluate(async (id) =>
      (await (await fetch(`/api/v1/tasks/${id}`)).json()), failedTaskId);
    expect(failedTask.status).toBe("FAILED");
    await technician.goto(`${cfg.origin}/tasks/${taskId}`);
    await technician.screenshot({ path: join(cfg.evidenceDirectory, "arabic-task.png"),
      fullPage: true });
    evidence.tasks = { completedId: taskId, failedId: failedTaskId,
      designSha256: cfg.designSampleSha256 };

    const exports: Array<{ type: string; rows: number; sha256: string }> = [];
    const from = new Date(Date.now() - 2 * 86_400_000).toISOString().slice(0, 10);
    const to = new Date(Date.now() + 2 * 86_400_000).toISOString().slice(0, 10);
    for (const [type, dateBasis] of families) {
      const filters = { dateBasis, from, to };
      const query = new URLSearchParams(filters);
      const screen = await manager.evaluate(async ({ type, query }) => {
        const response = await fetch(`/api/v1/reports/${type}?${query}`);
        return { status: response.status, body: await response.json() };
      }, { type, query: query.toString() });
      expect(screen.status, type).toBe(200);
      const job = await command(manager, "/api/v1/report-jobs", "POST", { type, filters });
      expect(job.status, type + JSON.stringify(job.body)).toBe(202);
      const { id, rowCount } = job.body as { id: string; rowCount: number };
      expect(rowCount, type).toBe(screen.body.totalElements);
      await expect.poll(async () => {
        const response = await sessions[0].context.request.get(
          `${cfg.origin}/api/v1/report-jobs/${id}`);
        return (await response.json()).state;
      }, { timeout: 180_000, message: type }).toBe("READY");
      const result = await sessions[0].context.request.get(
        `${cfg.origin}/api/v1/report-jobs/${id}/download`);
      expect(result.status(), type).toBe(200);
      const bytes = await result.body();
      expect(bytes.length, type).toBeGreaterThan(1_000);
      const archive = bytes.subarray(0, 4).toString("binary") === "PK\x03\x04";
      if (!archive) expect(bytes.subarray(0, 5).toString("ascii"), type).toBe("%PDF-");
      await writeFile(join(cfg.evidenceDirectory,
        `report-${type}.${archive ? "zip" : "pdf"}`), bytes);
      exports.push({ type, rows: rowCount, sha256: sha256(bytes) });
    }
    evidence.exports = exports;
    await manager.goto(`${cfg.origin}/reports/order-register?dateBasis=creation`);
    await manager.screenshot({ path: join(cfg.evidenceDirectory, "arabic-reports.png"),
      fullPage: true });
    evidence.existingAfter = {
      invoice: await checkExisting(sessions[0].context, cfg.origin, cfg.existing.invoice,
        "/api/v1/invoices/{id}/pdf"),
      receipt: await checkExisting(sessions[0].context, cfg.origin, cfg.existing.receipt,
        "/api/v1/receipts/{id}/pdf"),
      file: await checkExisting(sessions[0].context, cfg.origin, cfg.existing.file,
        "/api/v1/files/{id}/download"),
    };
    evidence.completedAtUtc = new Date().toISOString();
    await writeFile(join(cfg.evidenceDirectory, "workflow.json"),
      JSON.stringify(evidence, null, 2));
  } finally {
    await Promise.all(sessions.map((session) => session.context.close()));
  }
});
