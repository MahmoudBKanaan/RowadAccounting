import { test, expect } from '@playwright/test';

const origin = process.env.ROWAD_SHAPE_ORIGIN;
const largeUploadBytes = 20_000_000;
test.skip(!origin, 'Set ROWAD_SHAPE_ORIGIN for the isolated Compose test.');

async function login(browser, username) {
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel('اسم المستخدم').fill(username);
  await page.getByLabel('كلمة المرور', { exact: true }).fill('Rowad-Test-2026!');
  await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
  await expect(page.locator('.topbar__identity strong')).toBeVisible();
  return { page, context };
}

async function request(page, method, path, body) {
  return page.evaluate(async ({ method, path, body }) => {
    const { token } = await (await fetch('/api/v1/auth/csrf', { credentials: 'same-origin' })).json();
    const headers = { 'X-CSRF-TOKEN': token, 'Idempotency-Key': crypto.randomUUID() };
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    const response = await fetch(path, { method, credentials: 'same-origin', headers,
      body: body === undefined ? undefined : JSON.stringify(body) });
    const contentType = response.headers.get('content-type') || '';
    return { status: response.status, body: contentType.includes('json')
      ? await response.json() : await response.text() };
  }, { method, path, body });
}

test('production HTTPS order, payment, task, large upload and PDF flows', async ({ browser }) => {
  test.setTimeout(300_000);
  const sessions = [];
  try {
    const employee = await login(browser, 'e2e_employee'); sessions.push(employee.context);
    const cashier = await login(browser, 'e2e_cashier'); sessions.push(cashier.context);
    const technician = await login(browser, 'e2e_technician'); sessions.push(technician.context);
    const manager = await login(browser, 'e2e_manager'); sessions.push(manager.context);

    const order = await request(employee.page, 'POST', '/api/v1/orders', {
      customerName: 'عميل شكل الإنتاج', customerPhone: '0512345678', pricingMode: 'CATALOG', discountPercent: 0,
      items: [{ catalogItemId: '00000000-0000-4000-8700-000000000001',
        catalogVersion: 0, quantity: '1.000' }],
    });
    expect(order.status).toBe(201);
    expect(order.body.grossTotal).toBe('115.00');
    const orderId = order.body.id;
    const orderDetail = await request(employee.page, 'GET', `/api/v1/orders/${orderId}`);
    expect(orderDetail.status).toBe(200);
    const issued = await request(employee.page, 'POST', `/api/v1/orders/${orderId}/invoice`);
    expect(issued.status, JSON.stringify(issued.body)).toBe(201);
    const invoiceId = issued.body.id;
    const payment = await request(cashier.page, 'POST', `/api/v1/orders/${orderId}/payment`);
    expect(payment.status).toBe(200);
    const paid = await request(cashier.page, 'GET', `/api/v1/orders/${orderId}`);
    expect(paid.body.status).toBe('PAID');
    expect((await request(employee.page, 'POST', `/api/v1/orders/${orderId}/invoice`)).status)
      .toBe(409);
    await expect.poll(async () => {
      const result = await request(employee.page, 'GET', `/api/v1/invoices/${invoiceId}/render`);
      return result.body.renderState;
    }, { timeout: 120_000 }).toBe('READY');
    const pdf = await employee.page.evaluate(async (id) => {
      const response = await fetch(`/api/v1/invoices/${id}/pdf`, { credentials: 'same-origin' });
      const bytes = new Uint8Array(await response.arrayBuffer());
      return { status: response.status, length: bytes.length,
        header: String.fromCharCode(...bytes.slice(0, 5)) };
    }, invoiceId);
    expect(pdf).toMatchObject({ status: 200, header: '%PDF-' });
    expect(pdf.length).toBeGreaterThan(1000);

    const staged = await employee.page.evaluate(async (largeUploadBytes) => {
      const { token } = await (await fetch('/api/v1/auth/csrf', { credentials: 'same-origin' })).json();
      const bytes = new Uint8Array(largeUploadBytes);
      bytes.set(new TextEncoder().encode('%PDF-1.7\n'), 0);
      bytes.set(new TextEncoder().encode('\n%%EOF\n'), bytes.length - 7);
      const form = new FormData();
      form.append('file', new File([bytes], 'shape-design.pdf', { type: 'application/pdf' }));
      const response = await fetch('/api/v1/uploads', { method: 'POST', credentials: 'same-origin',
        headers: { 'X-CSRF-TOKEN': token }, body: form });
      return { status: response.status, body: await response.json() };
    }, largeUploadBytes);
    expect(staged.status).toBe(201);
    expect(staged.body.byteSize).toBe(largeUploadBytes);
    const oversized = await employee.page.evaluate(async (limit) => {
      const { token } = await (await fetch('/api/v1/auth/csrf')).json();
      const bytes = new Uint8Array(limit + 1);
      bytes.set(new TextEncoder().encode('%PDF-1.7\n'));
      const form = new FormData();
      form.append('file', new File([bytes], 'too-large.pdf', { type: 'application/pdf' }));
      return (await fetch('/api/v1/uploads', { method: 'POST',
        headers: { 'X-CSRF-TOKEN': token }, body: form })).status;
    }, largeUploadBytes);
    expect(oversized).toBe(413);

    const task = await request(employee.page, 'POST', '/api/v1/tasks', {
      title: 'مهمة شكل الإنتاج', description: 'اختبار الحفظ', conditions: 'اختبار الحفظ',
      orderId, orderLineIds: [orderDetail.body.lines[0].id], deliveryHours: 24,
      lineOptions: [{ orderLineId: orderDetail.body.lines[0].id, optionCodes: [] }],
      applicationOptions: [], attachments: [{ uploadId: staged.body.uploadId,
        kind: 'DESIGN', position: 1, orderLineId: orderDetail.body.lines[0].id }],
    });
    expect(task.status, JSON.stringify(task.body)).toBe(201);
    const taskId = task.body.id;
    expect((await request(technician.page, 'POST', `/api/v1/tasks/${taskId}/start`)).status).toBe(200);
    expect((await request(technician.page, 'POST', `/api/v1/tasks/${taskId}/complete`)).status).toBe(200);
    expect((await request(manager.page, 'GET', `/api/v1/tasks/${taskId}`)).body.status).toBe('COMPLETED');

    console.log(JSON.stringify({ orderId, invoiceId, taskId, pdfBytes: pdf.length,
      uploadBytes: staged.body.byteSize }));
  } finally {
    await Promise.all(sessions.map((session) => session.close()));
  }
});

test('saved records and uploaded bytes remain available after container recreation', async ({ browser }) => {
  const orderId = process.env.ROWAD_SHAPE_PERSIST_ORDER_ID;
  const invoiceId = process.env.ROWAD_SHAPE_PERSIST_INVOICE_ID;
  const taskId = process.env.ROWAD_SHAPE_PERSIST_TASK_ID;
  test.skip(!orderId || !invoiceId || !taskId, 'Set the identifiers from the first run.');
  const { page, context } = await login(browser, 'e2e_employee');
  try {
    const order = await request(page, 'GET', `/api/v1/orders/${orderId}`);
    expect(order.status).toBe(200);
    expect(order.body.status).toBe('PAID');
    const task = await request(page, 'GET', `/api/v1/tasks/${taskId}`);
    expect(task.status).toBe(200);
    expect(task.body.status).toBe('COMPLETED');
    const fileId = task.body.attachments[0].id;
    const files = await page.evaluate(async ({ fileId, invoiceId }) => {
      const download = await fetch(`/api/v1/files/${fileId}/download`, { credentials: 'same-origin' });
      const pdf = await fetch(`/api/v1/invoices/${invoiceId}/pdf`, { credentials: 'same-origin' });
      return { fileStatus: download.status, fileBytes: (await download.arrayBuffer()).byteLength,
        pdfStatus: pdf.status, pdfBytes: (await pdf.arrayBuffer()).byteLength };
    }, { fileId, invoiceId });
    expect(files.fileStatus).toBe(200);
    expect(files.fileBytes).toBe(largeUploadBytes);
    expect(files.pdfStatus).toBe(200);
    expect(files.pdfBytes).toBeGreaterThan(1000);
    console.log(JSON.stringify({ orderId, taskId, invoiceId, fileId, ...files }));
  } finally {
    await context.close();
  }
});
