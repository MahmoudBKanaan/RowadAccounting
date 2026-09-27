import { chromium } from '../../../tests/e2e/node_modules/playwright/index.mjs';

const browser = await chromium.launch({ headless: true });
try {
  async function login(username) {
    const context = await browser.newContext({ ignoreHTTPSErrors: true });
    const page = await context.newPage();
    await page.goto('https://localhost:8443/');
    await page.getByLabel('اسم المستخدم').fill(username);
    await page.getByLabel('كلمة المرور', { exact: true }).fill('Rowad-Test-2026!');
    await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
    await page.locator('.topbar__identity strong').waitFor({ timeout: 20000 });
    return page;
  }
  const page = await login('syn26_cashier');
  const result = await page.evaluate(async () => {
    const csrfResponse = await fetch('/api/v1/auth/csrf');
    const csrf = (await csrfResponse.json()).token;
    const statuses = [];
    for (let n = 1; n <= 24; n++) {
      const name = `بيانات اصطناعية — عميل ${String(n).padStart(2, '0')}`;
      const list = await (await fetch(`/api/v1/orders?search=${encodeURIComponent(name)}&page=0&size=100`)).json();
      const order = list.items?.find(x => x.customerName === name);
      if (!order) throw new Error(`Missing order ${name}: ${JSON.stringify(list)}`);
      const id = order.id;
      const post = async (action, body) => {
        const response = await fetch(`/api/v1/orders/${id}/${action}`, {
          method: 'POST',
          headers: { 'X-CSRF-TOKEN': csrf, 'Idempotency-Key': `synthetic-2026-${n}-${action}`,
            ...(body ? { 'Content-Type': 'application/json' } : {}) },
          ...(body ? { body: JSON.stringify(body) } : {}),
        });
        const payload = await response.text();
        if (![200, 201].includes(response.status))
          throw new Error(`${action} order ${n}: ${response.status} ${payload}`);
        return JSON.parse(payload);
      };
      if ([2, 4, 6, 8, 10, 12].includes(n)) await post('invoice');
      if ([4, 6, 8, 10, 12, 14, 16, 18].includes(n)) await post('payment');
      statuses.push({ n, id, actions: [
        ...([2, 4, 6, 8, 10, 12].includes(n) ? ['invoice'] : []),
        ...([4, 6, 8, 10, 12, 14, 16, 18].includes(n) ? ['payment'] : []),
      ] });
    }
    return statuses;
  });
  const managerPage = await login('syn26_manager');
  const refunds = await managerPage.evaluate(async () => {
    const csrf = (await (await fetch('/api/v1/auth/csrf')).json()).token;
    const output = [];
    for (const n of [8, 16]) {
      const name = `بيانات اصطناعية — عميل ${String(n).padStart(2, '0')}`;
      const list = await (await fetch(`/api/v1/orders?search=${encodeURIComponent(name)}&page=0&size=100`)).json();
      const id = list.items.find(x => x.customerName === name).id;
      const response = await fetch(`/api/v1/orders/${id}/refund`, { method: 'POST',
        headers: { 'X-CSRF-TOKEN': csrf, 'Idempotency-Key': `synthetic-2026-${n}-refund`,
          'Content-Type': 'application/json' },
        body: JSON.stringify({ note: `استرداد بيانات اصطناعية ${n}` }) });
      const payload = await response.text();
      if (![200, 201].includes(response.status))
        throw new Error(`refund ${n}: ${response.status} ${payload}`);
      output.push({ n, result: JSON.parse(payload) });
    }
    return output;
  });
  console.log(JSON.stringify({ orders: result, refunds }));
} finally {
  await browser.close();
}
