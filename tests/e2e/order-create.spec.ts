import { expect, test } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("employee and cashier create one pending order per intended command over real HTTPS", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const contexts = await Promise.all(Array.from({ length: 3 }, () =>
    browser.newContext({ ignoreHTTPSErrors: true })));
  try {
    for (const [index, username] of ["e2e_employee", "e2e_cashier", "e2e_technician"].entries()) {
      const page = await contexts[index].newPage();
      await page.goto(service.origin);
      await page.getByLabel("اسم المستخدم").fill(username);
      await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.locator(".topbar__identity strong")).toBeVisible();
    }

    async function create(index: number, mode: "CATALOG" | "MANUAL") {
      const page = contexts[index].pages()[0];
      return page.evaluate(async (pricingMode) => {
        const { token } = await (await fetch("/api/v1/auth/csrf",
          { credentials: "same-origin" })).json();
        const key = crypto.randomUUID();
        const item = { catalogItemId: "00000000-0000-4000-8700-000000000001",
          catalogVersion: 0, quantity: "2.000", note: "ملاحظة اختبار",
          ...(pricingMode === "MANUAL" ? { unitPriceGross: "80.00" } : {}) };
        const body = { customerName: "عميل تجريبي", customerPhone: "٠٥١٢٣٤٥٦٧٨",
          pricingMode, discountPercent: pricingMode === "CATALOG" ? 10 : 0, items: [item] };
        const send = (payload: object, csrf = token, idempotencyKey = key) =>
          fetch("/api/v1/orders", { method: "POST", credentials: "same-origin",
            headers: { "Content-Type": "application/json", "Idempotency-Key": idempotencyKey,
              ...(csrf ? { "X-CSRF-TOKEN": csrf } : {}) }, body: JSON.stringify(payload) });
        const first = await send(body);
        const firstBody = await first.json();
        const replay = await send(body);
        const replayBody = await replay.json();
        const changed = await send({ ...body, discountPercent: 0 });
        const noCsrf = await send(body, "", crypto.randomUUID());
        const invented = await send({ ...body, grossTotal: "0.01", createdBy: "attacker" },
          token, crypto.randomUUID());
        return { firstStatus: first.status, firstBody,
          location: first.headers.get("location"), replayStatus: replay.status, replayBody,
          changedStatus: changed.status, noCsrfStatus: noCsrf.status,
          inventedStatus: invented.status };
      }, mode);
    }

    const employee = await create(0, "CATALOG");
    expect(employee.firstStatus).toBe(201);
    expect(employee.firstBody.status).toBe("PENDING_PAYMENT");
    expect(employee.firstBody.number).toMatch(/^[0-9]{8}$/);
    expect(employee.firstBody.grossTotal).toBe("207.00");
    expect(employee.firstBody.netAmount).toBe("180.00");
    expect(employee.firstBody.vatAmount).toBe("27.00");
    expect(employee.firstBody.customerPhone).toBe("0512345678");
    expect(employee.firstBody.lines[0].catalogVersion).toBe(0);
    expect(employee.location).toBe(`/api/v1/orders/${employee.firstBody.id}`);
    expect(employee.replayStatus).toBe(201);
    expect(employee.replayBody).toEqual(employee.firstBody);
    expect(employee.changedStatus).toBe(409);
    expect(employee.noCsrfStatus).toBe(403);
    expect(employee.inventedStatus).toBe(400);

    const cashier = await create(1, "MANUAL");
    expect(cashier.firstStatus).toBe(201);
    expect(cashier.firstBody.grossTotal).toBe("160.00");
    expect(cashier.firstBody.lines[0].catalogUnitGross).toBe("115.00");
    expect(cashier.firstBody.lines[0].appliedUnitGross).toBe("80.00");
    expect(cashier.replayBody).toEqual(cashier.firstBody);

    const forbidden = await contexts[2].pages()[0].evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      return (await fetch("/api/v1/orders", { method: "POST", credentials: "same-origin",
        headers: { "Content-Type": "application/json", "Idempotency-Key": crypto.randomUUID(),
          "X-CSRF-TOKEN": token }, body: JSON.stringify({ customerName: "عميل ممنوع",
          customerPhone: "0512345678", pricingMode: "CATALOG",
          discountPercent: 0, items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "1.000" }] }) })).status;
    });
    expect(forbidden).toBe(403);
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await service.close();
  }
});
