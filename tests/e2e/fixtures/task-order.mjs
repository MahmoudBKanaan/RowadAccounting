/** Create disposable order lines owned by the logged-in browser user. */
export async function createOrderWithTaskLines(page, count = 3) {
  if (!Number.isInteger(count) || count < 1 || count > 3) throw new Error("Invalid line count");
  return page.evaluate(async (lineCount) => {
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
    return { id: created.id, number: created.number,
      lines: detail.lines.map((line) => ({ id: line.id, nameAr: line.nameAr,
        quantity: line.quantity, grossAfterDiscount: line.grossAfterDiscount,
        note: line.note })) };
  }, count);
}
