import { expect, test } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("order boundaries reconcile preview and persisted snapshots without task/payment coupling", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const cashierContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    for (const [context, username] of [[employeeContext, "e2e_employee"],
      [cashierContext, "e2e_cashier"]] as const) {
      const page = await context.newPage();
      await page.goto(service.origin);
      await page.getByLabel("اسم المستخدم").fill(username);
      await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.locator(".topbar__identity strong")).toBeVisible();
    }
    const employee = employeeContext.pages()[0];
    await employee.goto(`${service.origin}/orders/new`);
    await expect(employee.getByLabel("اسم العميل")).toBeVisible();
    await expect(employee.getByLabel("جوال العميل")).toBeVisible();
    await expect(employee.getByLabel("اسم العميل")).toHaveAttribute("required", "");
    await expect(employee.getByLabel("جوال العميل")).toHaveAttribute("required", "");
    await employee.getByLabel("نوع الفاتورة").selectOption("COMPANY");
    await expect(employee.getByLabel("اسم الشركة القانوني")).toHaveAttribute("required", "");
    await expect(employee.getByLabel("جوال التواصل")).toHaveAttribute("required", "");
    await employee.getByLabel("نوع الفاتورة").selectOption("CUSTOMER");
    await expect(employee.locator("[name='taskId'],[name='paymentMethod']")).toHaveCount(0);
    await expect(employee.getByText("اختر مهمة")).toHaveCount(0);

    const flow = await employee.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const items = [
        { catalogItemId: "00000000-0000-4000-8700-000000000001",
          catalogVersion: 0, quantity: "2.000", note: "سطر أول" },
        { catalogItemId: "00000000-0000-4000-8700-000000000002",
          catalogVersion: 0, quantity: "0.500", note: "سطر ثان" },
      ];
      const body = { customerName: "عميل اختبار الطلب", customerPhone: "0512345678",
        pricingMode: "CATALOG", discountPercent: 10, items };
      const post = (path: string, payload: object, key?: string) => fetch(path, {
        method: "POST", credentials: "same-origin",
        headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": token,
          ...(key ? { "Idempotency-Key": key } : {}) }, body: JSON.stringify(payload),
      });
      const previewResponse = await post("/api/v1/orders/preview", {
        pricingMode: body.pricingMode, discountPercent: body.discountPercent,
        items: items.map(({ catalogItemId, catalogVersion, quantity }) =>
          ({ catalogItemId, catalogVersion, quantity })),
      });
      const preview = await previewResponse.json();
      const malformedResponse = await post("/api/v1/orders",
        { ...body, customerPhone: "123" }, crypto.randomUUID());
      const malformed = await malformedResponse.json();
      const missingNameResponse = await post("/api/v1/orders",
        { ...body, customerName: "   " }, crypto.randomUUID());
      const missingPhoneResponse = await post("/api/v1/orders",
        { ...body, customerPhone: null }, crypto.randomUUID());
      const tamperedCreate: number[] = [];
      for (const injected of [{ createdBy: crypto.randomUUID() }, { status: "PAID" },
        { grossTotal: "0.01" }, { taskId: crypto.randomUUID() }]) {
        tamperedCreate.push((await post("/api/v1/orders",
          { ...body, ...injected }, crypto.randomUUID())).status);
      }
      const createdResponse = await post("/api/v1/orders", body, crypto.randomUUID());
      const created = await createdResponse.json();
      const detail = await (await fetch(`/api/v1/orders/${created.id}`)).json();
      const persianResponse = await post("/api/v1/orders",
        { ...body, customerName: "عميل فارسي", customerPhone: "۰۵۱۲۳۴۵۶۷۸" },
        crypto.randomUUID());
      const persian = await persianResponse.json();
      const arabicResponse = await post("/api/v1/orders",
        { ...body, customerName: "عميل عربي", customerPhone: "٠٥١٢٣٤٥٦٧٨" },
        crypto.randomUUID());
      const arabic = await arabicResponse.json();
      const edit = { customerName: "تعديل غير مسموح", customerPhone: "0512345678",
        pricingMode: "CATALOG", discountPercent: 10,
        items: detail.lines.map((line: { id: string; catalogItemId: string;
          quantity: string }) => ({ savedLineId: line.id,
          catalogItemId: line.catalogItemId, quantity: line.quantity })) };
      const tamperedUpdate: number[] = [];
      for (const injected of [{ createdBy: crypto.randomUUID() }, { status: "PAID" },
        { grossTotal: "0.01" }, { taskId: crypto.randomUUID() }]) {
        tamperedUpdate.push((await fetch(`/api/v1/orders/${created.id}`, {
          method: "PUT", credentials: "same-origin",
          headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": token,
            "If-Match": '"0"' }, body: JSON.stringify({ ...edit, ...injected }),
        })).status);
      }
      const after = await (await fetch(`/api/v1/orders/${created.id}`)).json();
      return { previewStatus: previewResponse.status, preview,
        malformedStatus: malformedResponse.status, malformed,
        missingNameStatus: missingNameResponse.status,
        missingPhoneStatus: missingPhoneResponse.status,
        tamperedCreate, createdStatus: createdResponse.status, created, detail,
        persianStatus: persianResponse.status, persian,
        arabicStatus: arabicResponse.status, arabic, tamperedUpdate,
        afterVersion: after.version };
    });
    expect(flow.previewStatus).toBe(200);
    expect(flow.malformedStatus).toBe(422);
    expect(flow.malformed.message).toMatch(/[\u0600-\u06ff]/);
    expect(flow.missingNameStatus).toBe(422);
    expect(flow.missingPhoneStatus).toBe(422);
    expect(flow.tamperedCreate).toEqual([400, 400, 400, 400]);
    expect(flow.createdStatus).toBe(201);
    expect(flow.created.number).toMatch(/^[0-9]{8}$/);
    expect(typeof flow.created.number).toBe("string");
    expect(flow.created.status).toBe("PENDING_PAYMENT");
    expect(flow.created.customerName).toBe("عميل اختبار الطلب");
    expect(flow.created.customerPhone).toBe("0512345678");
    expect(flow.created).not.toHaveProperty("taskId");
    expect(flow.created).not.toHaveProperty("paymentMethod");
    expect(flow.detail.invoiceIssued).toBe(false);
    expect(flow.detail.payment).toBeNull();
    expect(flow.detail.lines).toHaveLength(2);
    for (const field of ["totalBeforeDiscount", "discountAmount", "netAmount",
      "vatAmount", "grossTotal"]) {
      expect(flow.detail[field]).toBe(flow.preview[field]);
    }
    for (const [index, line] of flow.detail.lines.entries()) {
      for (const field of ["nameAr", "quantity", "grossBeforeDiscount",
        "discountAmount", "netAmount", "vatAmount", "grossAfterDiscount"]) {
        expect(line[field]).toBe(flow.preview.lines[index][field]);
      }
    }
    expect(flow.persianStatus).toBe(201);
    expect(flow.persian.customerPhone).toBe("0512345678");
    expect(flow.arabicStatus).toBe(201);
    expect(flow.arabic.customerPhone).toBe("0512345678");
    expect(flow.tamperedUpdate).toEqual([400, 400, 400, 400]);
    expect(flow.afterVersion).toBe(0);

    const cashier = cashierContext.pages()[0];
    const forbidden = await cashier.evaluate(async (orderId) => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const edit = await fetch(`/api/v1/orders/${orderId}`, { method: "PUT",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "If-Match": '"0"' },
        body: JSON.stringify({ customerName: "تعديل صندوق", customerPhone: "0512345678", pricingMode: "CATALOG",
          discountPercent: 0, items: [{ catalogItemId:
            "00000000-0000-4000-8700-000000000001", catalogVersion: 0,
            quantity: "1.000", refreshCatalog: false }] }) });
      const deletion = await fetch(`/api/v1/orders/${orderId}`, { method: "DELETE",
        credentials: "same-origin", headers: { "X-CSRF-TOKEN": token, "If-Match": '"0"' } });
      return { edit: edit.status, deletion: deletion.status };
    }, flow.created.id);
    expect(forbidden).toEqual({ edit: 403, deletion: 403 });
  } finally {
    await employeeContext.close();
    await cashierContext.close();
    await service.close();
  }
});
