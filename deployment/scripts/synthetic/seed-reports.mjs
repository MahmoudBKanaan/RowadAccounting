import { chromium } from '../../../tests/e2e/node_modules/playwright/index.mjs';

const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ ignoreHTTPSErrors: true });
const page = await context.newPage();
try {
  await page.goto('https://localhost:8443/');
  await page.getByLabel('اسم المستخدم').fill('syn26_manager');
  await page.getByLabel('كلمة المرور', { exact: true }).fill('Rowad-Test-2026!');
  await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
  await page.locator('.topbar__identity strong').waitFor({ timeout: 20000 });
  const result = await page.evaluate(async () => {
    const csrf = (await (await fetch('/api/v1/auth/csrf')).json()).token;
    const types = ['order-register', 'current-financial-position',
      'payment-refund-activity', 'sales-by-employee', 'products-services',
      'internal-vat', 'task-overview', 'technician-activity'];
    const jobs = [];
    for (const type of types) {
      const filters = type === 'internal-vat' ? { dateBasis: 'issue' } : {};
      const params = new URLSearchParams(filters);
      const read = await fetch(`/api/v1/reports/${type}?${params}`);
      if (read.status !== 200) throw new Error(`Report ${type}: ${read.status} ${await read.text()}`);
      const response = await fetch('/api/v1/report-jobs', { method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': csrf,
          'Idempotency-Key': `synthetic-2026-report-${type}` },
        body: JSON.stringify({ type, filters }) });
      const job = await response.json();
      if (response.status !== 202)
        throw new Error(`Export ${type}: ${response.status} ${JSON.stringify(job)}`);
      jobs.push({ type, id: job.id, rowCount: job.rowCount });
    }
    return jobs;
  });
  console.log(JSON.stringify(result));
} finally { await browser.close(); }
