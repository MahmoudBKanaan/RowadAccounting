/** Create disposable order lines owned by the logged-in browser user. */
export async function createOrderWithTaskLines(page, count = 3) {
  if (!Number.isInteger(count) || count < 1 || count > 3) throw new Error("Invalid line count");
  const order = await page.evaluate(async (lineCount) => {
    const { token } = await (await fetch("/api/v1/auth/csrf")).json();
    const catalogIds = [
      "00000000-0000-4000-8700-000000000001",
      "00000000-0000-4000-8700-000000000002",
      "00000000-0000-4000-8700-000000000001",
    ];
    const items = catalogIds.slice(0, lineCount).map((catalogItemId, index) => ({
      catalogItemId, catalogVersion: 0, quantity: `${index + 1}.000`,
      note: `مواصفة المهمة ${index + 1}`,
    }));
    const response = await fetch("/api/v1/orders", { method: "POST",
      headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": token,
        "Idempotency-Key": crypto.randomUUID() },
      body: JSON.stringify({ customerName: `عميل مهمة ${Date.now()}`,
        customerPhone: "0512345678", pricingMode: "CATALOG", discountPercent: 0, items }),
    });
    const created = await response.json();
    if (response.status !== 201) throw new Error(`Order fixture failed: ${JSON.stringify(created)}`);
    const detail = await (await fetch(`/api/v1/orders/${created.id}`)).json();
    return { id: created.id, number: created.number, grossTotal: detail.grossTotal,
      lines: detail.lines.map((line) => ({ id: line.id, nameAr: line.nameAr,
        quantity: line.quantity, grossAfterDiscount: line.grossAfterDiscount,
        note: line.note })) };
  }, count);
  const browser = page.context().browser();
  if (!browser) throw new Error("A browser is required to settle the task order fixture");
  const cashierContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const cashier = await cashierContext.newPage();
    await cashier.goto(new URL(page.url()).origin);
    await cashier.getByLabel("اسم المستخدم").fill("e2e_cashier");
    await cashier.getByLabel("كلمة المرور", { exact: true }).fill("Rowad-Test-2026!");
    await cashier.getByRole("button", { name: "تسجيل الدخول" }).click();
    await cashier.locator(".topbar__identity strong").waitFor();
    const payment = await cashier.evaluate(async ({ orderId, amount }) => {
      const { token } = await (await fetch("/api/v1/auth/csrf")).json();
      const response = await fetch(`/api/v1/orders/${orderId}/payment`, { method: "POST",
        headers: { "Content-Type": "application/json", "X-CSRF-TOKEN": token,
          "Idempotency-Key": crypto.randomUUID() }, body: JSON.stringify({ amount }) });
      return { status: response.status, body: await response.json() };
    }, { orderId: order.id, amount: order.grossTotal });
    if (payment.status !== 200 || payment.body.orderStatus !== "PAID")
      throw new Error(`Task order payment failed: ${JSON.stringify(payment)}`);
  } finally { await cashierContext.close(); }
  return order;
}
