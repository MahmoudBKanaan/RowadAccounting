import { chromium } from '../../../tests/e2e/node_modules/playwright/index.mjs';

const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ ignoreHTTPSErrors: true });
const page = await context.newPage();
try {
  await page.goto('https://localhost:8443/');
  await page.getByLabel('اسم المستخدم').fill('syn26_cashier');
  await page.getByLabel('كلمة المرور', { exact: true }).fill('Rowad-Test-2026!');
  await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
  await page.locator('.topbar__identity strong').waitFor({ timeout: 20000 });
  const result = await page.evaluate(async () => {
    const orderId = '34040197-ae35-48e0-b9d8-419288323bea';
    const csrf = (await (await fetch('/api/v1/auth/csrf')).json()).token;
    const before = await (await fetch(`/api/v1/orders/${orderId}`)).json();
    if (!before.manualReviewRequired) throw new Error('Manual review flag missing');
    for (const action of ['invoice', 'payment']) {
      const current = await (await fetch(`/api/v1/orders/${orderId}`)).json();
      if (action === 'invoice' && current.invoiceId) continue;
      if (action === 'payment' && current.status === 'PAID') continue;
      const response = await fetch(`/api/v1/orders/${orderId}/${action}`, {
        method: 'POST', headers: { 'X-CSRF-TOKEN': csrf,
          'Idempotency-Key': `synthetic-2026-manual-${action}` } });
      if (![200, 201].includes(response.status))
        throw new Error(`${action}: ${response.status} ${await response.text()}`);
    }
    const after = await (await fetch(`/api/v1/orders/${orderId}`)).json();
    if (!after.manualReviewRequired || after.status !== 'PAID')
      throw new Error(`Manual order mismatch: ${JSON.stringify(after)}`);
    return { orderId, status: after.status,
      manualReviewRequired: after.manualReviewRequired, grossTotal: after.grossTotal };
  });
  console.log(JSON.stringify(result));
} finally { await browser.close(); }
