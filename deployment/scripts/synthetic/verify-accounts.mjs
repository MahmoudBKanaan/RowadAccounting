import { chromium } from '../../../tests/e2e/node_modules/playwright/index.mjs';

const browser = await chromium.launch({ headless: true });
const usernames = ['syn26_manager', 'syn26_sales_a', 'syn26_sales_b',
  'syn26_cashier', 'syn26_tech_a', 'syn26_tech_b', 'syn26_designer',
  'syn26_auditor'];
try {
  for (const username of usernames) {
    const context = await browser.newContext({ ignoreHTTPSErrors: true });
    const page = await context.newPage();
    await page.goto('https://localhost:8443/');
    await page.getByLabel('اسم المستخدم').fill(username);
    await page.getByLabel('كلمة المرور', { exact: true }).fill('Rowad-Test-2026!');
    await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
    await page.locator('.topbar__identity strong').waitFor({ timeout: 20000 });
    console.log(`${username}: login OK`);
    await context.close();
  }
} finally { await browser.close(); }
