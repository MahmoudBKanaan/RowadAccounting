import { expect, test } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("issued invoice reads never create payment or receipt and document URLs remain scoped", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const owner = await browser.newContext({ ignoreHTTPSErrors: true });
  const technician = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const ownerPage = await owner.newPage();
    const technicianPage = await technician.newPage();
    for (const [page, username] of [[ownerPage, "e2e_employee"],
      [technicianPage, "e2e_technician"]] as const) {
      await page.goto(service.origin);
      await page.getByLabel("اسم المستخدم").fill(username);
      await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.locator(".topbar__identity strong")).toBeVisible();
    }
    const issued = await ownerPage.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const create = await fetch("/api/v1/orders", { method: "POST", credentials: "same-origin",
        headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": token,
          "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ customerName: "اختبار مستندات", customerPhone: "0512345678", pricingMode: "CATALOG",
          discountPercent: 0, items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "1.000" }] }) });
      const order = await create.json();
      const issue = await fetch(`/api/v1/orders/${order.id}/invoice`, {
        method: "POST", credentials: "same-origin", headers: { "X-CSRF-TOKEN": token,
          "Idempotency-Key": crypto.randomUUID() } });
      return { createStatus: create.status, issueStatus: issue.status,
        order, invoice: await issue.json() };
    });
    expect(issued.createStatus).toBe(201);
    expect(issued.issueStatus).toBe(201);
    const orderId = issued.order.id as string;
    const invoiceId = issued.invoice.id as string;
    const pdfPath = `/api/v1/invoices/${invoiceId}/pdf`;
    const before = await ownerPage.evaluate(async (id) =>
      (await fetch(`/api/v1/orders/${id}`, { credentials: "same-origin" })).json(), orderId);
    expect(before.invoice.id).toBe(invoiceId);
    expect(before.payment).toBeNull();
    expect(before.status).toBe("PENDING_PAYMENT");

    const ownerReads = await ownerPage.evaluate(async (path) => {
      const first = await fetch(path, { credentials: "same-origin" });
      const second = await fetch(path, { credentials: "same-origin" });
      return { first: first.status, second: second.status,
        contentType: first.headers.get("content-type") };
    }, pdfPath);
    expect(ownerReads.first).toBe(ownerReads.second);
    expect([200, 409]).toContain(ownerReads.first);
    if (ownerReads.first === 200) expect(ownerReads.contentType).toContain("application/pdf");
    const foreignStatus = await technicianPage.evaluate(async (path) =>
      (await fetch(path, { credentials: "same-origin" })).status, pdfPath);
    expect(foreignStatus).toBe(403);

    await ownerPage.goto(`${service.origin}/orders/${orderId}`);
    await expect(ownerPage.getByRole("link", { name: "طباعة عرض السعر" }))
      .toHaveAttribute("href", `/api/v1/orders/${orderId}/quotation/pdf`);
    await expect(ownerPage.getByRole("link", { name: "طباعة الفاتورة الضريبية" }))
      .toHaveCount(0);
    const after = await ownerPage.evaluate(async (id) =>
      (await fetch(`/api/v1/orders/${id}`, { credentials: "same-origin" })).json(), orderId);
    expect(after.invoice.id).toBe(invoiceId);
    expect(after.invoice.number).toBe(before.invoice.number);
    expect(after.version).toBe(before.version);
    expect(after.grossTotal).toBe(before.grossTotal);
    expect(after.status).toBe(before.status);
    expect(after.payment).toBeNull();
  } finally {
    await Promise.all([owner.close(), technician.close()]);
    await service.close();
  }
});
