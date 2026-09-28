import { expect, test, type Page } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

async function command(page: Page, method: string, path: string, body?: unknown) {
  return page.evaluate(async ({ method, path, body }) => {
    const { token } = await (await fetch("/api/v1/auth/csrf")).json();
    const headers: Record<string, string> = {
      "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID(),
    };
    if (body !== undefined) headers["Content-Type"] = "application/json";
    const response = await fetch(path, { method, headers,
      body: body === undefined ? undefined : JSON.stringify(body) });
    return { status: response.status, body: await response.json() };
  }, { method, path, body });
}

async function assertMobileFit(page: Page, width: number) {
  const dimensions = await page.evaluate(() => ({
    viewport: window.innerWidth,
    document: document.documentElement.scrollWidth,
    main: document.querySelector("main")?.scrollWidth ?? 0,
    mainWidth: document.querySelector("main")?.clientWidth ?? 0,
  }));
  expect(dimensions.document, `horizontal page overflow at ${width}px`).toBeLessThanOrEqual(width + 1);
  expect(dimensions.main, `main content overflow at ${width}px`)
    .toBeLessThanOrEqual(dimensions.mainWidth + 1);
}

test("order and task screens fit phones and keep filters and row actions usable", async (
    { browser }, testInfo) => {
  test.setTimeout(150_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const employeeContext = await browser.newContext({ ignoreHTTPSErrors: true,
    viewport: { width: 390, height: 844 } });
  const cashierContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const employee = await employeeContext.newPage();
    const cashier = await cashierContext.newPage();
    for (const [page, username] of [
      [employee, "e2e_employee"], [cashier, "e2e_cashier"],
    ] as const) {
      await page.goto(service.origin);
      await page.getByLabel("اسم المستخدم").fill(username);
      await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.locator(".topbar__identity strong")).toBeVisible();
    }

    const marker = `جوال-${crypto.randomUUID()}`;
    const order = await command(employee, "POST", "/api/v1/orders", {
      customerName: marker, customerPhone: "0512345678", pricingMode: "CATALOG",
      discountPercent: 0, items: [{
        catalogItemId: "00000000-0000-4000-8700-000000000001",
        catalogVersion: 0, quantity: "1.000",
      }],
    });
    expect(order.status).toBe(201);
    const orderId = order.body.id as string;
    const orderDetail = await command(employee, "GET", `/api/v1/orders/${orderId}`);
    expect(orderDetail.status).toBe(200);
    expect((await command(cashier, "POST", `/api/v1/orders/${orderId}/payment`)).status)
      .toBe(200);
    const upload = await employee.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf")).json();
      const form = new FormData();
      form.append("file", new File(["%PDF-1.7\nmobile layout\n%%EOF\n"],
        "mobile-layout.pdf", { type: "application/pdf" }));
      const response = await fetch("/api/v1/uploads", { method: "POST",
        headers: { "X-CSRF-TOKEN": token }, body: form });
      return { status: response.status, body: await response.json() };
    });
    expect(upload.status).toBe(201);
    const task = await command(employee, "POST", "/api/v1/tasks", {
      title: marker, description: "اختبار تخطيط الجوال", conditions: "اختبار تخطيط الجوال",
      orderId, orderLineIds: [orderDetail.body.lines[0].id], deliveryHours: 24,
      applicationOptions: [], attachments: [{ uploadId: upload.body.uploadId,
        kind: "DESIGN", position: 1, orderLineId: orderDetail.body.lines[0].id }],
    });
    expect(task.status, JSON.stringify(task.body)).toBe(201);

    for (const width of [390, 320]) {
      await employee.setViewportSize({ width, height: 844 });
      await employee.goto(`${service.origin}/orders?search=${encodeURIComponent(marker)}`);
      await expect(employee.locator(".orders-table tbody tr")).toHaveCount(1);
      await expect(employee.locator(".orders-table tbody tr")).toHaveCSS("display", "grid");
      await expect(employee.locator(".orders-table .paginated-table__cell-label").first())
        .toBeVisible();
      await expect(employee.getByRole("group", { name: /إجراءات الطلب/ })
        .getByRole("link", { name: "عرض الطلب" })).toBeVisible();
      await assertMobileFit(employee, width);
      await employee.getByRole("button", { name: /الفلاتر/ }).click();
      await expect(employee.getByRole("region", { name: "فلاتر الطلبات" })).toBeVisible();
      await assertMobileFit(employee, width);
      if (width === 390) await employee.screenshot({ path: testInfo.outputPath("orders-mobile.png"),
        fullPage: true });

      await employee.goto(`${service.origin}/tasks?search=${encodeURIComponent(marker)}`);
      await expect(employee.locator(".task-table tbody tr")).toHaveCount(1);
      await expect(employee.locator(".task-table tbody tr")).toHaveCSS("display", "grid");
      await expect(employee.locator(".task-table .paginated-table__cell-label").first())
        .toBeVisible();
      await expect(employee.getByRole("link", { name: "عرض المهمة" })).toBeVisible();
      await assertMobileFit(employee, width);
      await employee.getByRole("button", { name: "إظهار فلاتر المهام" }).click();
      await expect(employee.getByRole("region", { name: "فلاتر المهام" })).toBeVisible();
      await assertMobileFit(employee, width);
      if (width === 390) await employee.screenshot({ path: testInfo.outputPath("tasks-mobile.png"),
        fullPage: true });
    }

    await employee.setViewportSize({ width: 390, height: 844 });
    for (const route of [`/orders/${orderId}`, `/orders/new`,
      `/tasks/${task.body.id}`, `/tasks/new`]) {
      await employee.goto(`${service.origin}${route}`);
      await expect(employee.locator("main h1").first()).toBeVisible();
      await assertMobileFit(employee, 390);
    }
  } finally {
    await Promise.all([employeeContext.close(), cashierContext.close()]);
    await service.close();
  }
});
