import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFile, writeFile } from 'node:fs/promises';
import { resolve, extname, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium, expect } from '../e2e/node_modules/@playwright/test/index.mjs';

const root = process.argv[2];
assert.match(root, /^C:\\RowadBuildCache\\disposable\\operations-167\\[a-f0-9]{32}$/);
assert.equal((await readFile(resolve(root, 'ROWAD_OPERATIONS167_DISPOSABLE.marker'), 'utf8')).trim(),
  'ROWAD_OPERATIONS167_DISPOSABLE_V1');
const dist = resolve(dirname(fileURLToPath(import.meta.url)), '../../frontend/dist');
let mode = 'healthy'; let protectedManager = true;
const reads = [], mutations = [], cases = [], pageErrors = [];
function status() {
  const now = Date.now(), at = (delta = 0) => new Date(now + delta).toISOString();
  const jobs = () => ({ availability: 'CURRENT', measuredAtUtc: at(), failed: 0, retrying: 0,
    queued: 0, running: 0, expiredLeases: 0, overdueDueWork: 0, oldestActiveAtUtc: null,
    lastProblemUpdateAtUtc: null, delayWarningSeconds: 300 });
  const value = {
    observedAtUtc: at(), appReadiness: 'UP', database: 'UP', migrations: 'UP', maintenancePhase: 'OPEN', maintenanceBlocked: false,
    clock: { anomalyCode: 'NONE', anomalyObservedAtUtc: null, anomalyMillis: 0 },
    disk: { totalBytes: 1e12, usableBytes: 8e11, stagedBytes: 0, finalizedBytes: 1e9, databaseBytes: 1e8,
      hostReserveBytes: 5e10, backupForecastBytes: 2e10, databaseBudgetBytes: 1e10, level: 'NORMAL', warningAr: '',
      uploadTotalBytes: 1e12, uploadUsableBytes: 8e11 },
    host: { availability: 'CURRENT', clockState: 'PASSED', checkedAtUtc: at(), diskTotalBytes: 1e12, diskUsableBytes: 8e11 },
    backupDisk: { availability: 'CURRENT', partition: 'C:', measuredAtUtc: at(), totalBytes: 1e12, freeBytes: 8e11, availableForBackupBytes: 7e11 },
    command: { availability: 'CURRENT', requestId: null, action: null, state: 'IDLE', atUtc: at() },
    backup: { backupState: 'SUCCEEDED', lastAttemptAtUtc: at(-3600000), lastSuccessfulAtUtc: at(-3500000), lastSuccessAgeSeconds: 3500,
      overdue: false, restoreTestState: 'PASSED', lastRestoreTestAtUtc: at(-86400000), lastRestoreTestDurationSeconds: 600,
      lastRestoreTestCutoffUtc: at(-86500000), lastRestoreTestOperator: 'Synthetic operator', nextRestoreTestAtUtc: at(20 * 86400000),
      nextRestoreTestOwner: 'Synthetic owner', lastVerifiedCutoffUtc: at(-3600000), lastVerifiedSnapshotId: 'a'.repeat(64), backupAgeSeconds: 3600,
      toleratedDataLossSeconds: 86400, approachingTolerance: false, toleranceExceeded: false, failureReasonCode: null,
      failureAtUtc: null, restoreVerificationOverdue: false },
    work: { rendererConfiguration: 'CONFIGURED', exportStorageConfiguration: 'CONFIGURED', documents: jobs(), exports: jobs(),
      logins: { availability: 'CURRENT', measuredAtUtc: at(), failuresInActiveIpWindows: 0, blockedIpWindows: 0, blockedUsernameWindows: 0, windowSeconds: 900 } },
    certificate: { availability: 'CURRENT', state: 'OK', measuredAtUtc: at(), serverNotAfterUtc: at(100 * 86400000),
      caNotAfterUtc: at(400 * 86400000), scope: 'LOCAL_CERTIFICATE_FILES_ONLY', servedCertificateVerified: false, clientTrustVerified: false }
  };
  const queue = () => ({ availability: 'CURRENT', measuredAtUtc: at(), pending: 0, retrying: 0,
    expiredLeases: 0, overdueDueWork: 0, oldestPendingAtUtc: null });
  value.maintenance = { fileCleanup: queue(), eventDelivery: queue(),
    expiry: { availability: 'CURRENT', measuredAtUtc: at(), uploads: 0, reportDatasets: 0, reportArtifacts: 0,
      completedIdempotency: 0, expiredInProgressIdempotency: 0, deliveryEvents: 0 },
    database: { availability: 'CURRENT', measuredAtUtc: at(), autovacuumEnabled: true, maximumTransactionAge: 100,
      freezeMaxAge: 200000000, estimatedDeadTuples: 5, tableCount: 50, tablesWithoutVacuumObservation: 30,
      lastVacuumAtUtc: null, lastAnalyzeAtUtc: null, statisticsResetAtUtc: null } };
  if (mode === 'failures') {
    Object.assign(value.maintenance.fileCleanup, { retrying: 2, pending: 2 });
    Object.assign(value.maintenance.eventDelivery, { expiredLeases: 1, overdueDueWork: 2, pending: 2 });
    Object.assign(value.maintenance.expiry, { uploads: 4, expiredInProgressIdempotency: 1 });
    value.maintenance.database.autovacuumEnabled = false;
    Object.assign(value.work.documents, { failed: 2, expiredLeases: 1, overdueDueWork: 3 });
    Object.assign(value.work.exports, { retrying: 1, queued: 1 });
    Object.assign(value.work.logins, { failuresInActiveIpWindows: 7, blockedIpWindows: 1 });
    Object.assign(value.certificate, { state: 'EXPIRED', serverNotAfterUtc: at(-1000) });
  }
  if (mode === 'unknown') {
    for (const measurement of Object.values(value.maintenance)) measurement.measuredAtUtc = at(-16000);
    Object.assign(value.work.documents, { availability: 'UNAVAILABLE', measuredAtUtc: null, failed: null });
    value.work.exports.measuredAtUtc = at(-16000);
    value.work.logins.measuredAtUtc = at(-16000);
    value.host.availability = 'STALE';
    value.certificate.measuredAtUtc = at(-3600001);
    value.backup.backupAgeSeconds = null;
    value.backup.lastRestoreTestDurationSeconds = null;
  }
  if (mode === 'stale') value.observedAtUtc = at(-16000);
  return value;
}
const server = createServer(async (req, res) => {
  try {
    const path = new URL(req.url, 'http://127.0.0.1').pathname;
    if (path.startsWith('/api/')) {
      if (req.method !== 'GET') mutations.push(path); else reads.push(path);
      const json = (body, code = 200) => { res.writeHead(code, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' }); res.end(JSON.stringify(body)); };
      if (path === '/api/v1/auth/me') return json({ id: '11111111-1111-1111-1111-111111111111', username: 'fixture',
        displayName: 'Synthetic manager', mustChangePassword: false, protectedManager, permissions: ['operations.read'], maintenanceActive: false });
      if (path === '/api/v1/admin/operations') return mode === 'error' ? json({ code: 'STATUS_UNAVAILABLE', message: 'Synthetic unavailable' }, 503) : json(status());
      if (path === '/api/v1/system/notices') return json({ maintenanceActive: false, storageLevel: 'NORMAL',
        storageMessageAr: '', clockAnomalyCode: 'NONE', hostStatusAvailability: 'NOT_CONFIGURED', hostClockState: 'NOT_CHECKED' });
      if (path === '/api/v1/events') { res.writeHead(204); return res.end(); }
      return json({ code: 'NOT_FOUND', message: 'Synthetic endpoint not provided' }, 404);
    }
    const file = path.startsWith('/assets/') ? resolve(dist, `.${path}`) : resolve(dist, 'index.html');
    assert.ok(file.startsWith(dist + '\\'));
    const types = { '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.ttf': 'font/ttf', '.woff2': 'font/woff2' };
    const bytes = await readFile(file);
    res.writeHead(200, { 'Content-Type': types[extname(file)] || 'text/html' }); res.end(bytes);
  } catch { if (!res.headersSent) res.writeHead(404); res.end(); }
});
await new Promise(done => server.listen(0, '127.0.0.1', done));
const origin = `http://127.0.0.1:${server.address().port}`;
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const page = await context.newPage(); page.on('pageerror', error => pageErrors.push(error.message));
const card = title => page.locator('.operations-card').filter({ has: page.getByRole('heading', { name: title, exact: true }) });
const refresh = async next => { mode = next; await page.getByRole('button', { name: 'تحديث الحالة', exact: true }).click(); };
const noGreen = async title => { await expect(card(title).locator('.operations-pill--positive')).toHaveCount(0); };
try {
  await page.goto(origin + '/admin/operations');
  await expect(card('تحويل المستندات').locator('.operations-pill--positive')).toHaveCount(1);
  await expect(card('صلاحية الشهادات').locator('.operations-pill--positive')).toHaveCount(1);
  await expect(card('صيانة قاعدة البيانات').getByText('غير متاح', { exact: true })).toHaveCount(3);
  for (const title of ['تنظيف الملفات', 'توصيل الأحداث', 'انتهاء البيانات المؤقتة', 'صيانة قاعدة البيانات']) await noGreen(title);
  cases.push('fresh successful measurements render');
  await refresh('failures');
  await expect(card('تحويل المستندات').locator('.operations-pill--danger')).toHaveCount(1);
  await expect(card('تصدير التقارير').locator('.operations-pill--warning')).toHaveCount(1);
  await expect(card('محاولات الدخول الفاشلة').locator('.operations-pill--danger')).toHaveCount(1);
  await expect(card('صلاحية الشهادات').locator('.operations-pill--danger')).toHaveCount(1);
  await expect(card('تنظيف الملفات').locator('.operations-pill--warning')).toHaveCount(1);
  await expect(card('توصيل الأحداث').locator('.operations-pill--danger')).toHaveCount(1);
  await expect(card('انتهاء البيانات المؤقتة').locator('.operations-pill--warning')).toHaveCount(1);
  await expect(card('صيانة قاعدة البيانات').locator('.operations-pill--danger')).toHaveCount(1);
  cases.push('job failures, lease expiry, delay, retry, login blocks and certificate expiry render');
  await page.screenshot({ path: resolve(root, 'operations-failures-desktop.png'), fullPage: true });
  await refresh('unknown');
  await expect(card('تحويل المستندات').getByText('تعذر قياس حالة العمل الحالية', { exact: true })).toBeVisible();
  for (const title of ['تحويل المستندات', 'تصدير التقارير', 'محاولات الدخول الفاشلة', 'صلاحية الشهادات', 'الساعة', 'اختبار الاستعادة']) await noGreen(title);
  for (const title of ['تنظيف الملفات', 'توصيل الأحداث', 'انتهاء البيانات المؤقتة', 'صيانة قاعدة البيانات'])
    await expect(card(title).locator('.operations-pill--warning')).toHaveCount(1);
  await expect(card('النسخ الاحتياطي').locator(':scope > .operations-pill--positive')).toHaveCount(0);
  cases.push('unavailable and stale signals, stale PASSED host clock, unknown backup age and incomplete recovery stay nonhealthy');
  await page.setViewportSize({ width: 390, height: 844 });
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, 'Mobile overflow');
  await page.screenshot({ path: resolve(root, 'operations-unknown-mobile.png'), fullPage: true });
  cases.push('mobile layout has no horizontal overflow');
  await refresh('healthy'); await expect(page.locator('.operations-readiness')).toBeVisible();
  await refresh('error');
  await expect(page.getByText('بيانات الحالة السابقة قديمة أو تعذر تحديثها؛ لا تمثل حالة سليمة حالية.', { exact: true })).toBeVisible();
  await expect(page.locator('.operations-grid')).toHaveCount(0);
  await expect(page.locator('.operations-readiness')).toHaveCount(0);
  cases.push('failed refresh clears cached healthy states and command controls');
  await refresh('stale');
  await expect(page.locator('.operations-grid')).toHaveCount(0);
  cases.push('new response containing old observations stays nonhealthy');
  protectedManager = false; mode = 'healthy';
  await page.reload();
  await expect(page.getByRole('heading', { name: 'غير مصرح بالوصول', exact: true })).toBeVisible();
  cases.push('delegated operations grant without protected membership cannot open page');
  assert.deepEqual(mutations, [], 'No operational actions should execute');
  assert.deepEqual(pageErrors, [], 'Browser runtime errors');
  await writeFile(resolve(root, 'browser-evidence.json'), JSON.stringify({ state: 'PASS', cases,
    syntheticApiOnly: true, productionTouched: false, rowadStarted: false, mutations,
    unexpectedReads: [...new Set(reads)].filter(p => !['/api/v1/auth/me','/api/v1/admin/operations','/api/v1/events','/api/v1/system/notices'].includes(p)),
    pageErrors, screenshots: ['operations-failures-desktop.png', 'operations-unknown-mobile.png'] }, null, 2));
  process.stdout.write(`PASS ${cases.length} browser cases; fixture API only; no Rowad service started.\n`);
} finally { await context.close(); await browser.close(); await new Promise(done => server.close(done)); }
