import { expect, test } from "@playwright/test";
import { startRealServiceOrigin } from "./fixtures/real-service.mjs";

test("only the owner's eligible draft has an Arabic permanent-delete confirmation", async ({ browser }) => {
  test.setTimeout(120_000);
  test.skip(!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX,
    "Requires the marked disposable PostgreSQL/HTTPS service");
  const service = await startRealServiceOrigin();
  const users = ["e2e_employee", "e2e_cashier", "e2e_manager"];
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
    const employee = contexts[0].pages()[0];
    const created = await employee.evaluate(async () => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const response = await fetch("/api/v1/orders", { method: "POST",
        credentials: "same-origin", headers: { "Content-Type": "application/json",
          "X-CSRF-TOKEN": token, "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ customerName: "عميل حذف اختباري",
          customerPhone: "0512345678",
          pricingMode: "CATALOG", discountPercent: 0,
          items: [{ catalogItemId: "00000000-0000-4000-8700-000000000001",
            catalogVersion: 0, quantity: "1.000" }] }) });
      return { status: response.status, body: await response.json() };
    });
    expect(created.status).toBe(201);
    const id = created.body.id as string;
    const number = created.body.number as string;

    for (const index of [1, 2]) {
      const status = await contexts[index].pages()[0].evaluate(async (orderId) => {
        const { token } = await (await fetch("/api/v1/auth/csrf",
          { credentials: "same-origin" })).json();
        return (await fetch(`/api/v1/orders/${orderId}`, { method: "DELETE",
          credentials: "same-origin", headers: { "If-Match": '"0"',
            "X-CSRF-TOKEN": token } })).status;
      }, id);
      expect(status).toBe(403);
    }
    const manager = contexts[2].pages()[0];
    await manager.goto(`${service.origin}/orders/${id}`);
    await expect(manager.getByRole("heading", { name: `طلب رقم ${number}` })).toBeVisible();
    await expect(manager.getByRole("button", { name: "حذف الطلب نهائياً" })).toHaveCount(0);

    const boundaries = await employee.evaluate(async (orderId) => {
      const { token } = await (await fetch("/api/v1/auth/csrf",
        { credentials: "same-origin" })).json();
      const send = (version?: string, csrf = token) =>
        fetch(`/api/v1/orders/${orderId}`, { method: "DELETE", credentials: "same-origin",
          headers: { ...(version ? { "If-Match": version } : {}),
            ...(csrf ? { "X-CSRF-TOKEN": csrf } : {}) } });
      return { stale: (await send('"8"')).status,
        missingVersion: (await send()).status,
        missingCsrf: (await send('"0"', "")).status,
        remaining: (await fetch(`/api/v1/orders/${orderId}`)).status };
    }, id);
    expect(boundaries).toEqual({ stale: 409, missingVersion: 400,
      missingCsrf: 403, remaining: 200 });

    await employee.goto(`${service.origin}/orders/${id}`);
    await expect(employee.getByRole("heading", { name: `طلب رقم ${number}` })).toBeVisible();
    await employee.getByRole("button", { name: "حذف الطلب نهائياً" }).click();
    const dialog = employee.getByRole("dialog", { name: "تأكيد الحذف النهائي للطلب" });
    await expect(dialog).toContainText("لا يمكن التراجع");
    await dialog.getByRole("button", { name: "إلغاء" }).click();
    await expect(dialog).toHaveCount(0);
    expect(await employee.evaluate(async (orderId) =>
      (await fetch(`/api/v1/orders/${orderId}`)).status, id)).toBe(200);

    await employee.getByRole("button", { name: "حذف الطلب نهائياً" }).click();
    await employee.getByRole("dialog").getByRole("button",
      { name: "نعم، احذف الطلب نهائياً" }).click();
    await expect(employee.getByRole("heading", { name: "حُذف الطلب نهائياً" })).toBeVisible();
    const after = await employee.evaluate(async (orderId) =>
      (await fetch(`/api/v1/orders/${orderId}`)).status, id);
    expect(after).toBe(404);
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await service.close();
  }
});
