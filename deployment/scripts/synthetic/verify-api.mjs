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
    const taskId = '0360c9fe-18bb-46d7-8d91-21e80b9ea364';
    const taskResponse = await fetch(`/api/v1/tasks/${taskId}`);
    const task = await taskResponse.json();
    if (taskResponse.status !== 200 || task.items.length !== 1 || task.attachments.length !== 1)
      throw new Error(`Task detail mismatch ${taskResponse.status}: ${JSON.stringify(task)}`);
    const fileResponse = await fetch(`/api/v1/files/${task.attachments[0].id}/download`);
    const fileBytes = new Uint8Array(await fileResponse.arrayBuffer());
    const filePrefix = String.fromCharCode(...fileBytes.slice(0, 5));
    if (fileResponse.status !== 200 || filePrefix !== '%PDF-')
      throw new Error(`File download mismatch: ${fileResponse.status} ${filePrefix}`);
    const reports = await Promise.all([
      'order-register', 'payment-refund-activity', 'task-overview', 'technician-activity',
    ].map(async type => {
      const response = await fetch(`/api/v1/reports/${type}`);
      const body = await response.json();
      if (response.status !== 200 || body.totalElements < 1)
        throw new Error(`Report read ${type}: ${response.status} ${JSON.stringify(body)}`);
      return { type, rows: body.totalElements };
    }));
    return { taskId, taskStatus: task.status, fileBytes: fileBytes.length, reports };
  });
  console.log(JSON.stringify(result));
} finally { await browser.close(); }
