import { expect, test, type BrowserContext, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("Arabic order list, saved detail and action slots respect real order scope", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const contexts: BrowserContext[] = await Promise.all([0, 1, 2].map(() =>
    browser.newContext({ ignoreHTTPSErrors: true })));
  try {
    const pages: Page[] = [];
    for (const [index, username] of ["e2e_employee", "e2e_cashier", "e2e_manager"].entries()) {
      const page = await contexts[index].newPage();
      pages.push(page);
      await page.goto(service.origin);
      await page.getByLabel("اسم المستخدم").fill(username);
      await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.locator(".topbar__identity strong")).toBeVisible();
    }
    const marker = `قائمة-${crypto.randomUUID()}`;
    async function create(page: Page, customerName: string) {
      const result = await page.evaluate(async (name) => {
        const { token } = await (await fetch("/api/v1/auth/csrf",
          { credentials: "same-origin" })).json();
        const response = await fetch("/api/v1/orders", { method: "POST",
          credentials: "same-origin", headers: { "Content-Type": "application/json",
            "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
          body: JSON.stringify({ customerName: name, customerPhone: "0512345678",
            buyerAddress: "عنوان مشتري اختباري", pricingMode: "CATALOG", discountPercent: 0,
            items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
              catalogVersion: 0, quantity: "1.000", note: "ملاحظة لقطة محفوظة" }] }) });
        return { status: response.status, body: await response.json() };
      }, customerName);
      expect(result.status).toBe(201);
      return result.body as { id: string; number: string };
    }
    const mine = await create(pages[0], `${marker}-موظف`);
    const cashierOrder = await create(pages[1], `${marker}-صندوق`);

    const employee = pages[0];
    await employee.goto(`${service.origin}/orders?search=${encodeURIComponent(marker)}`);
    await expect(employee.getByRole("heading", { name: "الطلبات", exact: true })).toBeVisible();
    await expect(employee.getByRole("searchbox")).toHaveValue(marker);
    await expect(employee.getByText("إجمالي النتائج: 1")).toBeVisible();
    await expect(employee.getByRole("link", { name: mine.number })).toBeVisible();
    await expect(employee.getByRole("link", { name: cashierOrder.number })).toHaveCount(0);
    await expect(employee.getByRole("table")).toContainText("بانتظار السداد");
    await expect(employee.getByRole("table")).toContainText("لم تصدر الفاتورة");
    await employee.getByLabel("حالة الفاتورة").selectOption("UNISSUED");
    await expect(employee).toHaveURL(/issueState=UNISSUED/);
    await employee.getByLabel("الحالة المالية").selectOption("PENDING_PAYMENT");
    await expect(employee).toHaveURL(/status=PENDING_PAYMENT/);
    await employee.getByLabel("عدد الصفوف في الصفحة").selectOption("50");
    await expect(employee).toHaveURL(/size=50/);
    await employee.reload();
    await expect(employee.getByText("إجمالي النتائج: 1")).toBeVisible();
    await expect(employee.getByLabel("عدد الصفوف في الصفحة")).toHaveValue("50");

    await employee.getByRole("link", { name: mine.number }).click();
    await expect(employee.getByRole("heading", { name: `طلب رقم ${mine.number}` })).toBeVisible();
    await expect(employee.locator(".order-detail__facts")).toContainText("المنشئ");
    await expect(employee.locator(".order-detail__facts")).toContainText("تاريخ الإنشاء");
    await expect(employee.locator(".order-detail__facts")).toContainText("لم تصدر الفاتورة");
    await expect(employee.locator(".order-detail__lines")).toContainText("صنف معاينة اختبار");
    await expect(employee.locator(".order-detail__lines")).toContainText("ملاحظة لقطة محفوظة");
    await expect(employee.locator(".order-detail__lines")).toContainText("115.00");
    await expect(employee.getByRole("link", { name: "تعديل الطلب" })).toBeVisible();
    await expect(employee.getByRole("button", { name: "حذف الطلب نهائياً" })).toBeVisible();
    await expect(employee.getByRole("button", { name: "إصدار الفاتورة", exact: true }))
      .toBeEnabled();
    await expect(employee.getByRole("button", { name: "تأكيد السداد", exact: true })).toHaveCount(0);
    await expect(employee.getByRole("button", { name: "تأكيد الاسترداد", exact: true })).toHaveCount(0);
    await expect(employee.getByRole("link", { name: "طباعة الفاتورة" })).toHaveCount(0);
    await expect(employee.getByRole("link", { name: "طباعة سند القبض" })).toHaveCount(0);
    const prematurePdf = await employee.evaluate(async () =>
      (await fetch(`/api/v1/invoices/${crypto.randomUUID()}/pdf`,
        { credentials: "same-origin" })).status);
    expect(prematurePdf).toBe(404);
    await employee.reload();
    await expect(employee.locator(".order-detail__facts")).toContainText("لم تصدر الفاتورة");

    const manager = pages[2];
    await manager.goto(`${service.origin}/orders?search=${encodeURIComponent(marker)}`);
    await expect(manager.getByText("إجمالي النتائج: 2")).toBeVisible();
    await expect(manager.getByRole("link", { name: mine.number })).toBeVisible();
    await expect(manager.getByRole("link", { name: cashierOrder.number })).toBeVisible();
    await manager.goto(`${service.origin}/orders/${mine.id}`);
    await expect(manager.getByText("هذا الطلب متاح لك للعرض فقط.", { exact: false })).toBeVisible();
    await expect(manager.getByRole("link", { name: "تعديل الطلب" })).toHaveCount(0);
    await expect(manager.getByRole("button", { name: "حذف الطلب نهائياً" })).toHaveCount(0);
    await expect(manager.getByRole("button", { name: "إصدار الفاتورة", exact: true }))
      .toHaveCount(0);

    // Presentation-only locked state; this route mock does not issue a document.
    const mockInvoiceId = crypto.randomUUID();
    await employee.route(`**/api/v1/invoices/${mockInvoiceId}/render`, async (route) => {
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({
        documentId: mockInvoiceId, documentType: "INVOICE", number: "I-00000042",
        renderState: "READY", jobState: "SUCCEEDED", attempts: 1,
        maxAutomaticAttempts: 5, nextAttemptAt: null, message: "", canRetry: false }) });
    });
    await employee.route(`**/api/v1/orders/${mine.id}`, async (route) => {
      const response = await route.fetch();
      const body = await response.json();
      await route.fulfill({ response, json: { ...body, invoiceIssued: true,
        invoice: { id: mockInvoiceId, number: "INV-TEST", issuedBy: body.createdBy,
          issuedAt: body.createdAt } } });
    });
    await employee.reload();
    await expect(employee.getByText("هذا الطلب مقفل ولا يمكن تعديل بياناته.")).toBeVisible();
    await expect(employee.getByText(/إصدار الفاتورة يقفل الطلب غير المسدد نهائياً/)).toBeVisible();
    await expect(employee.getByRole("link", { name: "تعديل الطلب" })).toHaveCount(0);
    await expect(employee.getByRole("button", { name: "حذف الطلب نهائياً" })).toHaveCount(0);
    const printLink = employee.getByRole("link", { name: "طباعة الفاتورة" });
    await expect(printLink).toHaveAttribute("href", `/api/v1/invoices/${mockInvoiceId}/pdf`);
    await expect(printLink).toHaveAttribute("target", "_blank");
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await service.close();
  }
});
