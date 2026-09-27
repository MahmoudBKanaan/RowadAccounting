// Disposable AT44/AT45/AT50 browser probe. The PowerShell runner owns Docker resources.
import { chromium } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { readFile, writeFile } from 'node:fs/promises';
import { request as httpsRequest } from 'node:https';

const [phase, statePath] = process.argv.slice(2);
const origin = 'https://127.0.0.1:8443';
const project = process.env.ROWAD_RECOVERY_PROJECT;
const composeFile = process.env.ROWAD_RECOVERY_COMPOSE;
const overrideFile = process.env.ROWAD_RECOVERY_OVERRIDE;
const envFile = process.env.ROWAD_RECOVERY_ENV_FILE;
if (!['seed', 'verify', 'crash', 'number'].includes(phase) || !statePath || !project || !composeFile || !envFile) {
  throw new Error('Use phase, state path and the marked disposable Compose environment.');
}

function docker(...args) {
  return execFileSync('docker', args, { encoding: 'utf8', timeout: 120_000 }).trim();
}
function compose(...args) {
  const files = ['--env-file', envFile, '-f', composeFile];
  if (overrideFile) files.push('-f', overrideFile);
  return docker('compose', '-p', project, ...files, ...args);
}
function container(service) {
  const id = compose('ps', '-q', service);
  if (!/^[a-f0-9]{12,64}$/.test(id)) throw new Error(`No disposable ${service} container`);
  const label = docker('inspect', '--format', '{{ index .Config.Labels "com.docker.compose.project" }}', id);
  if (label !== project) throw new Error(`Unexpected ${service} project label`);
  return id;
}
function sql(statement) {
  return docker('exec', container('db'), 'psql', '-U', 'rowad_migrator', '-d', 'rowad_dev',
    '-At', '-v', 'ON_ERROR_STOP=1', '-c', statement);
}
const pause = (ms) => new Promise((done) => setTimeout(done, ms));
async function ready(service, timeoutMs = 120_000) {
  const until = Date.now() + timeoutMs;
  while (Date.now() < until) {
    try {
      if (docker('inspect', '--format', '{{.State.Health.Status}}', container(service)) === 'healthy') return;
    } catch { /* container is restarting */ }
    await pause(1500);
  }
  throw new Error(`${service} did not become healthy`);
}
async function login(browser, username) {
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  const page = await context.newPage();
  await page.goto(origin);
  await page.getByLabel('اسم المستخدم').fill(username);
  await page.getByLabel('كلمة المرور', { exact: true }).fill('Rowad-Test-2026!');
  await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
  await page.locator('.topbar__identity strong').waitFor({ timeout: 30_000 });
  return { context, page };
}
async function api(page, method, path, body) {
  return page.evaluate(async ({ method, path, body }) => {
    const { token } = await (await fetch('/api/v1/auth/csrf', { credentials: 'same-origin' })).json();
    const headers = { 'X-CSRF-TOKEN': token, 'Idempotency-Key': crypto.randomUUID() };
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    const response = await fetch(path, { method, credentials: 'same-origin', headers,
      body: body === undefined ? undefined : JSON.stringify(body) });
    const type = response.headers.get('content-type') || '';
    return { status: response.status, body: type.includes('json')
      ? await response.json() : await response.text() };
  }, { method, path, body });
}
function requireStatus(result, status, label) {
  if (result.status !== status) throw new Error(`${label}: HTTP ${result.status} ${JSON.stringify(result.body)}`);
  return result.body;
}
const item = { catalogItemId: '00000000-0000-4000-8700-000000000001',
  catalogVersion: 0, quantity: '1.000' };
async function order(page, name) {
  return requireStatus(await api(page, 'POST', '/api/v1/orders', {
    customerName: name, customerPhone: '0512345678', pricingMode: 'CATALOG', discountPercent: 0, items: [item],
  }), 201, `create ${name}`);
}
async function upload(page, name) {
  const result = await page.evaluate(async (name) => {
    const { token } = await (await fetch('/api/v1/auth/csrf', { credentials: 'same-origin' })).json();
    const bytes = new TextEncoder().encode('%PDF-1.7\n1 0 obj<</Type/Catalog>>endobj\n%%EOF\n');
    const form = new FormData();
    form.append('file', new File([bytes], name, { type: 'application/pdf' }));
    const response = await fetch('/api/v1/uploads', { method: 'POST', credentials: 'same-origin',
      headers: { 'X-CSRF-TOKEN': token }, body: form });
    return { status: response.status, body: await response.json() };
  }, name);
  return requireStatus(result, 201, `upload ${name}`);
}
async function task(page, name) {
  const source = await order(page, `عميل ${name}`);
  const detail = requireStatus(await api(page, 'GET', `/api/v1/orders/${source.id}`), 200,
    `task order ${name}`);
  const staged = await upload(page, `${name}.pdf`);
  return requireStatus(await api(page, 'POST', '/api/v1/tasks', {
    title: name, description: 'اختبار تعافٍ معزول', conditions: '', applicationOptions: [],
    orderId: source.id, orderLineIds: [detail.lines[0].id], deliveryHours: 24,
    attachments: [{ uploadId: staged.uploadId, kind: 'DESIGN', position: 1 }],
  }), 201, `create task ${name}`);
}
async function digest(page, path) {
  return page.evaluate(async (path) => {
    const response = await fetch(path, { credentials: 'same-origin' });
    const bytes = await response.arrayBuffer();
    const hash = await crypto.subtle.digest('SHA-256', bytes);
    return { status: response.status, length: bytes.byteLength,
      sha256: Array.from(new Uint8Array(hash), (b) => b.toString(16).padStart(2, '0')).join('') };
  }, path);
}
async function pollSleep() {
  for (let i = 0; i < 90; i++) {
    // rowad_migrator cannot inspect another role's wait event. The disposable
    // database's local postgres account can observe this test-only hold.
    const count = docker('exec', container('db'), 'psql', '-U', 'postgres', '-d', 'rowad_dev',
      '-At', '-c', "SELECT count(*) FROM pg_stat_activity WHERE usename='rowad_runtime' AND wait_event='PgSleep'");
    if (Number(count) > 0) return;
    await pause(300);
  }
  throw new Error('Test transaction did not enter its disposable PostgreSQL hold');
}
function hold(table, timing, condition = '') {
  sql('CREATE OR REPLACE FUNCTION rowad_test_hold_2106() RETURNS trigger LANGUAGE plpgsql AS '
    + "$$BEGIN PERFORM pg_sleep(45); RETURN NEW; END$$");
  sql(`CREATE TRIGGER rowad_test_hold_2106 ${timing} ON ${table} FOR EACH ROW ${condition} EXECUTE FUNCTION rowad_test_hold_2106()`);
}
function releaseHold(table) {
  sql(`DROP TRIGGER IF EXISTS rowad_test_hold_2106 ON ${table}`);
  sql('DROP FUNCTION IF EXISTS rowad_test_hold_2106()');
}
async function crashCommand({ page, method, path, table, timing, condition, killService, assertSql, expected }) {
  hold(table, timing, condition);
  const pending = api(page, method, path).catch((error) => ({ transportError: String(error) }));
  const early = await Promise.race([pending, pause(1000).then(() => null)]);
  if (early !== null) throw new Error(`${table} request completed before the crash hold: ${JSON.stringify(early)}`);
  await pollSleep();
  docker('kill', container(killService));
  await Promise.race([pending, pause(12_000)]);
  if (killService === 'db') compose('up', '-d', '--no-build', 'db');
  else compose('up', '-d', '--no-build', 'app');
  await ready('db');
  releaseHold(table);
  compose('up', '-d', '--no-build', 'app', 'web');
  await ready('app');
  const actual = sql(assertSql);
  if (actual !== expected) throw new Error(`${table} crash left ${actual}; expected ${expected}`);
  console.log(JSON.stringify({ crash: killService, table, state: actual, result: 'rolled-back' }));
}
async function crashUpload(employee) {
  const before = sql("SELECT (SELECT count(*) FROM file_object)||'|'||(SELECT count(*) FROM temporary_upload)||'|'||(SELECT count(*) FROM task_attachment)");
  const token = await employee.page.evaluate(async () =>
    (await (await fetch('/api/v1/auth/csrf', { credentials: 'same-origin' })).json()).token);
  const cookie = (await employee.context.cookies(origin)).map((entry) => `${entry.name}=${entry.value}`).join('; ');
  const boundary = 'rowad21-06-crash-boundary';
  const prefix = Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="interrupted.pdf"\r\nContent-Type: application/pdf\r\n\r\n%PDF-1.7\n`);
  const total = 24 * 1024 * 1024;
  let responseStatus = null;
  const requestDone = new Promise((resolve) => {
    const req = httpsRequest(`${origin}/api/v1/uploads`, { method: 'POST', rejectUnauthorized: false,
      headers: { cookie, 'X-CSRF-TOKEN': token,
        'Content-Type': `multipart/form-data; boundary=${boundary}`,
        'Content-Length': total } }, (response) => {
      responseStatus = response.statusCode;
      response.resume(); response.on('end', resolve);
    });
    req.on('error', resolve);
    req.write(prefix);
    req.write(Buffer.alloc(1024 * 1024, 0x41));
    // Keep the declared multipart body incomplete until the app is killed.
  });
  await pause(1500);
  if (responseStatus !== null) throw new Error(`Upload completed before interruption: ${responseStatus}`);
  docker('kill', container('app'));
  await Promise.race([requestDone, pause(8000)]);
  compose('up', '-d', '--no-build', 'app', 'web');
  await ready('app');
  const after = sql("SELECT (SELECT count(*) FROM file_object)||'|'||(SELECT count(*) FROM temporary_upload)||'|'||(SELECT count(*) FROM task_attachment)");
  if (before !== after) throw new Error(`Interrupted upload changed valid references: ${before} -> ${after}`);
  console.log(JSON.stringify({ crash: 'app', operation: 'partial-upload',
    responseStatus, referenceCounts: after, result: 'no-valid-reference' }));
}

const browser = await chromium.launch({ channel: 'msedge', headless: true });
const sessions = [];
try {
  await ready('app');
  const employee = await login(browser, 'e2e_employee'); sessions.push(employee.context);
  const cashier = await login(browser, 'e2e_cashier'); sessions.push(cashier.context);
  const technician = await login(browser, 'e2e_technician'); sessions.push(technician.context);
  const manager = await login(browser, 'e2e_manager'); sessions.push(manager.context);
  if (phase === 'seed') {
    const persistedOrder = await order(employee.page, 'عميل حفظ الحاويات');
    requireStatus(await api(cashier.page, 'POST', `/api/v1/orders/${persistedOrder.id}/payment`), 200, 'pay baseline');
    const invoice = requireStatus(await api(employee.page, 'POST',
      `/api/v1/orders/${persistedOrder.id}/invoice`), 201, 'issue baseline');
    for (let i = 0; i < 90; i++) {
      const render = await api(employee.page, 'GET', `/api/v1/invoices/${invoice.id}/render`);
      if (render.body.renderState === 'READY') break;
      await pause(1000);
    }
    const persistedTask = await task(employee.page, 'تصميم حفظ الحاويات');
    requireStatus(await api(technician.page, 'POST', `/api/v1/tasks/${persistedTask.id}/start`), 200, 'start baseline');
    requireStatus(await api(technician.page, 'POST', `/api/v1/tasks/${persistedTask.id}/complete`), 200, 'complete baseline');
    const taskDetail = requireStatus(await api(employee.page, 'GET', `/api/v1/tasks/${persistedTask.id}`), 200, 'task detail');
    const paymentCrashOrder = await order(employee.page, 'عميل صدمة السداد');
    const refundCrashOrder = await order(employee.page, 'عميل صدمة الاسترداد');
    requireStatus(await api(cashier.page, 'POST', `/api/v1/orders/${refundCrashOrder.id}/payment`), 200, 'pay refund target');
    const claimCrashTask = await task(employee.page, 'تصميم صدمة المطالبة');
    const state = { persistedOrder: { id: persistedOrder.id, number: persistedOrder.number },
      invoice: { id: invoice.id, number: invoice.number },
      persistedTask: { id: persistedTask.id, fileId: taskDetail.attachments[0].id },
      paymentCrashOrder: paymentCrashOrder.id, refundCrashOrder: refundCrashOrder.id,
      claimCrashTask: claimCrashTask.id,
      file: await digest(employee.page, `/api/v1/files/${taskDetail.attachments[0].id}/download`),
      pdf: await digest(employee.page, `/api/v1/invoices/${invoice.id}/pdf`) };
    if (state.file.status !== 200 || state.pdf.status !== 200) throw new Error('Baseline bytes unavailable');
    await writeFile(statePath, JSON.stringify(state, null, 2));
    console.log(JSON.stringify({ phase, state }));
  } else {
    const state = JSON.parse(await readFile(statePath, 'utf8'));
    if (phase === 'verify') {
      const paid = requireStatus(await api(employee.page, 'GET', `/api/v1/orders/${state.persistedOrder.id}`), 200, 'baseline order');
      if (paid.status !== 'PAID' || paid.number !== state.persistedOrder.number) throw new Error('Baseline order changed');
      const completed = requireStatus(await api(employee.page, 'GET', `/api/v1/tasks/${state.persistedTask.id}`), 200, 'baseline task');
      if (completed.status !== 'COMPLETED') throw new Error('Baseline task changed');
      for (const [kind, path] of [['file', `/api/v1/files/${state.persistedTask.fileId}/download`],
        ['pdf', `/api/v1/invoices/${state.invoice.id}/pdf`]]) {
        const current = await digest(employee.page, path);
        if (JSON.stringify(current) !== JSON.stringify(state[kind])) throw new Error(`${kind} bytes changed`);
      }
      console.log(JSON.stringify({ phase, order: paid.number, task: completed.status,
        fileSha256: state.file.sha256, pdfSha256: state.pdf.sha256 }));
    } else if (phase === 'crash') {
      await crashCommand({ page: cashier.page, method: 'POST', path: `/api/v1/orders/${state.paymentCrashOrder}/payment`,
        table: 'order_payment', timing: 'AFTER INSERT', killService: 'app',
        assertSql: `SELECT status || '|' || (SELECT count(*) FROM order_payment WHERE order_id='${state.paymentCrashOrder}') || '|' || (SELECT count(*) FROM receipt r JOIN order_payment p ON p.id=r.payment_id WHERE p.order_id='${state.paymentCrashOrder}') FROM sales_order WHERE id='${state.paymentCrashOrder}'`,
        expected: 'PENDING_PAYMENT|0|0' });
      await crashCommand({ page: manager.page, method: 'POST', path: `/api/v1/orders/${state.refundCrashOrder}/refund`,
        table: 'order_refund', timing: 'AFTER INSERT', killService: 'db',
        assertSql: `SELECT status || '|' || (SELECT count(*) FROM order_refund WHERE order_id='${state.refundCrashOrder}') FROM sales_order WHERE id='${state.refundCrashOrder}'`,
        expected: 'PAID|0' });
      await crashCommand({ page: technician.page, method: 'POST', path: `/api/v1/tasks/${state.claimCrashTask}/start`,
        table: 'production_task', timing: 'AFTER UPDATE', condition: "WHEN (NEW.status='IN_PROGRESS')",
        killService: 'app',
        assertSql: `SELECT status || '|' || (assigned_technician_id IS NULL) FROM production_task WHERE id='${state.claimCrashTask}'`,
        expected: 'CREATED|true' });
      await crashUpload(employee);
      console.log(JSON.stringify({ phase, result: 'three interrupted transactions rolled back; partial upload has no valid reference' }));
    } else {
      const before = sql("SELECT (SELECT last_value FROM order_number_seq)||'|'||(SELECT last_value FROM invoice_number_seq)||'|'||(SELECT last_value FROM receipt_number_seq)||'|'||(SELECT last_value FROM task_number_seq)")
        .split('|').map(Number);
      const freshOrder = await order(employee.page, 'عميل بعد الاستعادة');
      const freshInvoice = requireStatus(await api(employee.page, 'POST',
        `/api/v1/orders/${freshOrder.id}/invoice`), 201, 'issue after restore');
      const payment = requireStatus(await api(cashier.page, 'POST',
        `/api/v1/orders/${freshOrder.id}/payment`), 200, 'pay after restore');
      const freshTask = await task(employee.page, 'تصميم بعد الاستعادة');
      const actual = [Number(freshOrder.number), Number(freshInvoice.number.slice(2)),
        Number(payment.receiptNumber.slice(2)), Number(freshTask.displayNumber.slice(2))];
      if (actual.some((value, index) => !Number.isSafeInteger(value) || value <= before[index])) {
        throw new Error(`Restored numbering reused or regressed: ${before} -> ${actual}`);
      }
      console.log(JSON.stringify({ phase, previousHighWater: before, newlyAllocated: actual,
        result: 'all four namespaces advanced without reuse' }));
    }
  }
} finally {
  await Promise.all(sessions.map((context) => context.close().catch(() => {})));
  await browser.close();
}
