import { chromium } from '../../../tests/e2e/node_modules/playwright/index.mjs';

const browser = await chromium.launch({ headless: true });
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

try {
  const creator = await login('syn26_sales_a');
  const tasks = [];
  for (const n of [1, 3, 5, 7, 9, 11]) {
    const task = await creator.evaluate(async (n) => {
      const orderName = `بيانات اصطناعية — عميل ${String(n).padStart(2, '0')}`;
      const list = await (await fetch(`/api/v1/orders?search=${encodeURIComponent(orderName)}&page=0&size=100`)).json();
      const order = list.items?.find(x => x.customerName === orderName);
      if (!order) throw new Error(`Missing order ${n}`);
      const detail = await (await fetch(`/api/v1/orders/${order.id}`)).json();
      const csrf = (await (await fetch('/api/v1/auth/csrf')).json()).token;
      const options = await (await fetch('/api/v1/tasks/options')).json();
      const pdf = '%PDF-1.4\n1 0 obj<</Type/Catalog>>endobj\n%%EOF\n';
      const form = new FormData();
      form.append('file', new Blob([pdf], { type: 'application/pdf' }), `synthetic-design-${n}.pdf`);
      const uploadResponse = await fetch('/api/v1/uploads', {
        method: 'POST', headers: { 'X-CSRF-TOKEN': csrf }, body: form });
      const upload = await uploadResponse.json();
      if (uploadResponse.status !== 201)
        throw new Error(`Upload ${n}: ${uploadResponse.status} ${JSON.stringify(upload)}`);
      const body = {
        title: `مهمة اصطناعية ${String(n).padStart(2, '0')}`,
        description: `تنفيذ الطلب الاصطناعي ${n} مع فحص التصميم والمقاس`,
        conditions: 'التأكد من الجودة قبل التسليم',
        applicationOptions: [options[(n - 1) % options.length].code],
        attachments: [{ uploadId: upload.uploadId, kind: 'DESIGN', position: 1 }],
        orderId: order.id, orderLineIds: [detail.lines[0].id],
      };
      const response = await fetch('/api/v1/tasks', { method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': csrf,
          'Idempotency-Key': `synthetic-2026-task-${n}` },
        body: JSON.stringify(body) });
      const created = await response.json();
      if (response.status !== 201)
        throw new Error(`Task ${n}: ${response.status} ${JSON.stringify(created)}`);
      return { n, id: created.id, orderId: order.id, uploadId: upload.uploadId };
    }, n);
    tasks.push(task);
    console.log(JSON.stringify({ created: task }));
  }

  const techA = await login('syn26_tech_a');
  const techB = await login('syn26_tech_b');
  for (const task of tasks.filter(t => t.n !== 1)) {
    const page = task.n === 7 || task.n === 11 ? techB : techA;
    const action = task.n === 5 || task.n === 11 ? 'fail'
      : task.n === 3 || task.n === 9 ? 'complete' : null;
    const result = await page.evaluate(async ({ task, action }) => {
      const csrf = (await (await fetch('/api/v1/auth/csrf')).json()).token;
      const post = async (operation, body) => {
        const response = await fetch(`/api/v1/tasks/${task.id}/${operation}`, {
          method: 'POST', headers: { 'X-CSRF-TOKEN': csrf,
            'Idempotency-Key': `synthetic-2026-${task.n}-${operation}`,
            ...(body ? { 'Content-Type': 'application/json' } : {}) },
          ...(body ? { body: JSON.stringify(body) } : {}),
        });
        const payload = await response.json();
        if (response.status !== 200)
          throw new Error(`${operation} task ${task.n}: ${response.status} ${JSON.stringify(payload)}`);
        return payload;
      };
      await post('start');
      return action ? await post(action, action === 'fail'
        ? { failureReason: `تعذر التنفيذ لأسباب اختبارية في المهمة ${task.n}` } : null)
        : { status: 'IN_PROGRESS' };
    }, { task, action });
    console.log(JSON.stringify({ transitioned: task.n, result }));
  }
} finally {
  await browser.close();
}
