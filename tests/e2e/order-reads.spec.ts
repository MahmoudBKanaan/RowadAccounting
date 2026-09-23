import { expect, test } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("real HTTPS order list and detail keep employee scope on every filter and UUID", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const users = ["e2e_employee", "e2e_manager_employee", "e2e_cashier",
    "e2e_manager", "e2e_technician"];
  const contexts = await Promise.all(users.map(() =>
    browser.newContext({ ignoreHTTPSErrors: true })));
  try {
    for (const [index, username] of users.entries()) {
      const page = await contexts[index].newPage();
      await page.goto(service.origin);
      await page.getByLabel("اسم المستخدم").fill(username);
      await page.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
      await page.getByRole("button", { name: "تسجيل الدخول" }).click();
      await expect(page.locator(".topbar__identity strong")).toBeVisible();
    }
    const marker = `قراءة-${crypto.randomUUID()}`;
    async function create(index: number) {
      return contexts[index].pages()[0].evaluate(async (label) => {
        const { token } = await (await fetch("/api/v1/auth/csrf",
          { credentials: "same-origin" })).json();
        const response = await fetch("/api/v1/orders", { method: "POST",
          credentials: "same-origin", headers: { "Content-Type": "application/json",
            "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
          body: JSON.stringify({ customerName: label, customerPhone: "0512345678",
            pricingMode: "CATALOG", discountPercent: 0,
            items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
              catalogVersion: 0, quantity: "1.000", note: "لقطة محفوظة" }] }) });
        return { status: response.status, body: await response.json() };
      }, `${marker}-${index}`);
    }
    const mine = await create(0);
    const others = await create(1);
    expect(mine.status).toBe(201);
    expect(others.status).toBe(201);
    const otherCreator = others.body.createdBy;

    async function read(index: number) {
      return contexts[index].pages()[0].evaluate(async ({ prefix, ownId, otherId,
        creatorId, orderNumber }) => {
        const list = async (suffix: string) => {
          const response = await fetch(`/api/v1/orders?${suffix}`,
            { credentials: "same-origin" });
          return { status: response.status, body: await response.json() };
        };
        const detail = async (id: string) => {
          const response = await fetch(`/api/v1/orders/${id}`,
            { credentials: "same-origin" });
          return { status: response.status, body: await response.json() };
        };
        return {
          found: await list(`search=${encodeURIComponent(prefix)}`),
          byCreator: await list(`search=${encodeURIComponent(prefix)}&creatorId=${creatorId}`),
          byItem: await list(`search=${encodeURIComponent(prefix)}&itemId=00000000-0000-4000-8700-000000000001`),
          byIssue: await list(`search=${encodeURIComponent(prefix)}&issueState=UNISSUED`),
          byNumber: await list(`search=${orderNumber}`),
          page: await list(`search=${encodeURIComponent(prefix)}&page=0&size=1&sort=number:asc`),
          own: await detail(ownId), other: await detail(otherId),
          missing: await detail(crypto.randomUUID()),
          duplicate: await list(`search=${encodeURIComponent(prefix)}&search=other`),
          invalidSort: await list(`sort=created_at%3BDROP:desc`),
        };
      }, { prefix: marker, ownId: mine.body.id, otherId: others.body.id,
        creatorId: otherCreator, orderNumber: mine.body.number });
    }

    const employee = await read(0);
    expect(employee.found.status).toBe(200);
    expect(employee.found.body.totalElements).toBe(1);
    expect(employee.found.body.items[0].id).toBe(mine.body.id);
    expect(employee.byCreator.body.totalElements).toBe(0);
    expect(employee.byItem.body.totalElements).toBe(1);
    expect(employee.byIssue.body.totalElements).toBe(1);
    expect(employee.byNumber.body.totalElements).toBe(1);
    expect(employee.page.body.size).toBe(1);
    expect(employee.own.status).toBe(200);
    expect(employee.own.body.lines[0].nameAr).toBe("صنف معاينة اختبار");
    expect(employee.own.body.lines[0].grossAfterDiscount).toBe("115.00");
    expect(employee.own.body.invoiceIssued).toBe(false);
    expect(employee.other.status).toBe(404);
    expect(employee.missing.status).toBe(404);
    expect(employee.other.body).toEqual(expect.objectContaining({
      code: employee.missing.body.code, message: employee.missing.body.message,
    }));
    expect(employee.duplicate.status).toBe(400);
    expect(employee.invalidSort.status).toBe(422);

    for (const index of [2, 3]) {
      const all = await read(index);
      expect(all.found.status).toBe(200);
      expect(all.found.body.totalElements).toBe(2);
      expect(all.byCreator.body.totalElements).toBe(1);
      expect(all.byItem.body.totalElements).toBe(2);
      expect(all.page.body.items).toHaveLength(1);
      expect(all.other.status).toBe(200);
    }
    const technician = await read(4);
    expect(technician.found.status).toBe(403);
    expect(technician.other.status).toBe(403);
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await service.close();
  }
});
