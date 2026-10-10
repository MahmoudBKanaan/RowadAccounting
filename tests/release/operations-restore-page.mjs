import assert from 'node:assert/strict';
import { createServer, request as upstreamRequest } from 'node:https';
import { readFile, writeFile, rename } from 'node:fs/promises';
import { resolve, extname, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium, expect } from '../e2e/node_modules/@playwright/test/index.mjs';

// Ephemeral synthetic credentials arrive only over stdin, never argv/evidence.
const chunks=[];for await(const chunk of process.stdin)chunks.push(chunk);
const config=JSON.parse(Buffer.concat(chunks).toString('utf8'));
assert.match(config.root,/^C:\\RowadBuildCache\\disposable\\operations-restore\\[a-f0-9]{32}$/);
assert.match(config.backendOrigin,/^https:\/\/127\.0\.0\.1:\d+$/);
const dist=resolve(dirname(fileURLToPath(import.meta.url)),'../../frontend/dist');
const pfx=await readFile(config.keyStore);
const backend=new URL(config.backendOrigin);
let holdReviewReads=false;
const heldReviewReads=[];
function releaseReviewReads(){holdReviewReads=false;for(const relay of heldReviewReads.splice(0))relay();}
const server=createServer({pfx,passphrase:'Manager-TLS-Test-2026!'},async(req,res)=>{
  try{
    const path=new URL(req.url,'https://127.0.0.1').pathname;
    if(path.startsWith('/api/')){
      const relay=()=>{
        if(res.destroyed)return;
        const proxy=upstreamRequest({protocol:backend.protocol,hostname:backend.hostname,port:backend.port,path:req.url,method:req.method,headers:req.headers,rejectUnauthorized:false},response=>{
          // Delay only revalidation GETs while a real competing decision commits.
          // The real stale POST is forwarded immediately; release on its actual 409.
          if(path.endsWith('/decision')&&response.statusCode===409)releaseReviewReads();
          res.writeHead(response.statusCode,response.headers);response.pipe(res);
        });
        res.on('close',()=>proxy.destroy());proxy.on('error',()=>{if(!res.headersSent)res.writeHead(502).end();else res.destroy();});req.pipe(proxy);
      };
      if(holdReviewReads&&req.method==='GET'&&path.startsWith('/api/v1/order-reviews'))heldReviewReads.push(relay);else relay();return;
    }
    const file=path.startsWith('/assets/')?resolve(dist,`.${path}`):resolve(dist,'index.html');
    assert.ok(file.startsWith(dist+'\\')||file===resolve(dist,'index.html'));
    const types={'.js':'text/javascript','.css':'text/css','.svg':'image/svg+xml','.ttf':'font/ttf'};
    const bytes=await readFile(file);res.writeHead(200,{'Content-Type':types[extname(file)]||'text/html'});res.end(bytes);
  }catch{if(!res.headersSent)res.writeHead(404).end();else res.destroy();}
});
await new Promise(done=>server.listen(0,'127.0.0.1',done));
const origin=`https://127.0.0.1:${server.address().port}`;
const browser=await chromium.launch({headless:true,executablePath:chromium.executablePath()});
const contexts=[];const decisions=[];let screenshot;
async function signIn(suffix){const context=await browser.newContext({ignoreHTTPSErrors:true});contexts.push(context);const page=await context.newPage();await page.goto(origin);await page.getByLabel('اسم المستخدم').fill(config.usernamePrefix+suffix);await page.getByLabel('كلمة المرور',{exact:true}).fill(config.password);await page.getByRole('button',{name:'تسجيل الدخول'}).click();await expect(page.locator('.topbar__identity strong')).toBeVisible();return {context,page};}
async function post(context,path,body,revision){const token=await (await context.request.get(origin+'/api/v1/auth/csrf')).json();return context.request.post(origin+path,{headers:{[token.headerName]:token.token,Origin:origin,'If-Match':`"${revision}"`,'Content-Type':'application/json'},data:body});}
function parse(text){const values={};for(const line of text.split(/\r?\n/).filter(Boolean)){const [key,...value]=line.split('=');assert.equal(values[key],undefined);values[key]=value.join('=');}return values;}
const submitted=[];
async function finishFixtureCommand(action,state){
  const path=resolve(config.root,'commands/request.pending');const body=parse(await readFile(path,'utf8'));
  assert.deepEqual(Object.keys(body).sort(),['action','requestId','requestedAtUtc','schemaVersion']);assert.equal(body.action,action);assert.equal(body.schemaVersion,'1');
  await rename(path,resolve(config.root,`browser-${action}-${state}-${body.requestId}.properties`));
  await writeFile(resolve(config.root,'host-status/rowad-backup-command.properties'),`schemaVersion=1\nrequestId=${body.requestId}\naction=${action}\nstate=${state}\natUtc=${new Date().toISOString()}\n`);
  return body;
}
try{
  const {page,context}=await signIn('manager');
  page.on('response',r=>{if(r.request().method()==='POST'&&r.url().includes('/admin/operations/'))submitted.push({path:new URL(r.url()).pathname,status:r.status(),body:r.request().postData()});});
  await page.goto(origin+'/admin/operations');await expect(page.getByRole('heading',{name:'حالة النظام والنسخ الاحتياطي',exact:true})).toBeVisible();
  await expect(page.getByText('آخر حد بيانات موثق',{exact:true})).toBeVisible();
  await expect(page.getByText('a'.repeat(64),{exact:true})).toBeVisible();
  await expect(page.getByText('الحد المقبول لفقد البيانات',{exact:true})).toBeVisible();
  // Synthetic host status verifies UI interpretation; it is not a recovery drill.
  const now=new Date();const cutoff=new Date(now.getTime()-27*3600000).toISOString();
  await writeFile(resolve(config.root,'host-status/rowad-backup-status.properties'),
    `schemaVersion=1\nbackupState=SUCCEEDED\nlastAttemptAtUtc=${now.toISOString()}\nlastSuccessfulAtUtc=${now.toISOString()}\nlastSuccessfulSnapshotId=${'a'.repeat(64)}\nlastSuccessfulGenerationId=dump-20261008T000000Z-1234abcd\nlastSuccessfulCutoffUtc=${cutoff}\nlastSuccessfulVerificationLevel=SNAPSHOT_SANITY_CHECKED\nrestoreTestState=PASSED\nlastRestoreTestAtUtc=${new Date(now.getTime()-86400000).toISOString()}\nlastRestoreTestDurationSeconds=1200\nlastRestoreTestCutoffUtc=${cutoff}\nlastRestoreTestOperator=Fixture Operator\nnextRestoreTestAtUtc=${new Date(now.getTime()-3600000).toISOString()}\nnextRestoreTestOwner=Fixture Operator\n`);
  await writeFile(resolve(config.root,'host-status/scheduled-backup-last-run.json'),JSON.stringify({
    schemaVersion:1,operation:'scheduled-backup',runId:'b'.repeat(32),state:'FAILED',
    step:'scheduled-backup-failed',exitCode:1,startedAtUtc:now.toISOString(),
    updatedAtUtc:new Date(now.getTime()+1).toISOString(),failureCode:'DOCKER_UNAVAILABLE'}));
  await writeFile(resolve(config.root,'host-status/rowad-backup-disk.properties'),
    `schemaVersion=1\nmeasuredAtUtc=${now.toISOString()}\npartition=C:\ntotalBytes=500000000000\nfreeBytes=200000000000\navailableForBackupBytes=128500000000\n`);
  await page.getByRole('button',{name:'تحديث الحالة',exact:true}).click();
  await expect(page.getByText(/تجاوز عمر حد البيانات الموثق الحد المقبول/)).toBeVisible();
  await expect(page.getByText(/مرّت أكثر من ٢٦ ساعة على آخر حد بيانات موثق/)).toBeVisible();
  await expect(page.getByText('محرك Docker غير متاح للمهمة المجدولة',{exact:true})).toBeVisible();
  await expect(page.getByText(/تأخر موعد تمرين الاستعادة الكامل/)).toBeVisible();
  await expect(page.getByText('200.0 غيغابايت',{exact:true})).toBeVisible();
  const visibleStatus=await (await context.request.get(origin+'/api/v1/admin/operations')).json();
  assert.equal(visibleStatus.backup.lastVerifiedSnapshotId,'a'.repeat(64));
  assert.ok(visibleStatus.backup.backupAgeSeconds>=27*3600);
  assert.equal(visibleStatus.backup.toleratedDataLossSeconds,86400);
  assert.equal(visibleStatus.backup.failureReasonCode,'DOCKER_UNAVAILABLE');
  assert.ok(!JSON.stringify(visibleStatus).match(/password|repositoryPath|synthetic-not-a-host-secret|C:\\\\/));
  await page.setViewportSize({width:393,height:852});
  assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth+1),'Snapshot ID overflowed the mobile viewport');
  await page.screenshot({path:resolve(config.root,'backup-window-152-mobile.png'),fullPage:true});
  await page.setViewportSize({width:1280,height:900});
  await page.screenshot({path:resolve(config.root,'backup-window-152-desktop.png'),fullPage:true});
  await writeFile(resolve(config.root,'backup-window-152-ui.json'),JSON.stringify({state:'PASS',scope:'REAL_PROTECTED_MANAGER_API_AND_BROWSER_WITH_SYNTHETIC_HOST_STATUS',cutoffVisible:true,snapshotIdVisible:true,ageFromCutoff:true,tolerance24Hours:true,failureReasonVisible:true,freeCapacityVisible:true,restoreVerificationVisible:true,mobileNoOverflow:true,productionRecoveryTested:false}));
  // Keep the fixed nine-case evidence count; retain this separate UI record nested.
  await rename(resolve(config.root,'backup-window-152-ui.json'),resolve(config.root,'host-status/backup-window-152-ui.json'));
  const backup=page.getByRole('button',{name:'إنشاء نسخة احتياطية (BACKUP)',exact:true});const restore=page.getByRole('button',{name:'استعادة نسخة للتحقق',exact:true});
  await expect(backup).toBeEnabled();await expect(restore).toBeEnabled();
  const backed=page.waitForResponse(r=>r.url().endsWith('/operations/backup'));await backup.click();assert.equal((await backed).status(),202);await expect(backup).toBeDisabled();await expect(restore).toBeDisabled();
  const b=await finishFixtureCommand('BACKUP','SUCCEEDED');await page.getByRole('button',{name:'تحديث الحالة',exact:true}).click();await expect(restore).toBeEnabled();
  const restored=page.waitForResponse(r=>r.url().endsWith('/operations/restore-verify'));await restore.click();assert.equal((await restored).status(),202);await expect(backup).toBeDisabled();await expect(restore).toBeDisabled();
  const r=await finishFixtureCommand('RESTORE_VERIFY','SUCCEEDED');await page.getByRole('button',{name:'تحديث الحالة',exact:true}).click();await expect(page.getByText('اكتملت الاستعادة والتحقق في مساحة منفصلة؛ لم تُستبدل البيانات الحية.',{exact:true})).toBeVisible();
  await expect(restore).toBeEnabled();const failed=page.waitForResponse(r=>r.url().endsWith('/operations/restore-verify'));await restore.click();assert.equal((await failed).status(),202);const retry=await finishFixtureCommand('RESTORE_VERIFY','FAILED');await page.getByRole('button',{name:'تحديث الحالة',exact:true}).click();await expect(page.getByText('فشلت العملية الأخيرة. لم تُنشر نسخة جديدة دون تحقق؛ راجع سجل المضيف.',{exact:true})).toBeVisible();await expect(restore).toBeEnabled();
  assert.deepEqual(submitted.map(r=>r.path),['/api/v1/admin/operations/backup','/api/v1/admin/operations/restore-verify','/api/v1/admin/operations/restore-verify']);assert.ok(submitted.every(r=>r.status===202&&!r.body));assert.notEqual(r.requestId,retry.requestId);
  const screenshot=resolve(config.root,'operations-page.png');await page.screenshot({path:screenshot,fullPage:true});
  const employee=await signIn('creator');await employee.page.goto(origin+'/admin/operations');await expect(employee.page.getByRole('heading',{name:'غير مصرح بالوصول'})).toBeVisible();assert.equal((await employee.context.request.get(origin+'/api/v1/admin/operations')).status(),403);
  await writeFile(resolve(config.root,'browser-evidence.json'),JSON.stringify({instruction:23,state:'PASS',actualBrowserAndService:true,submitted,queuePayloads:[b,r,retry],singleBusySlot:true,isolatedSuccessText:true,failureAndRetry:true,ordinaryUserDenied:true,screenshot,fixtureHostStatusOnly:true,installedHostWorkerExecuted:false,productionTouched:false}));process.stdout.write('PASS rendered manager Backup/Restore fixed commands and protected route.\n');
}finally{for(const context of contexts)await context.close();await browser.close();await new Promise((done,reject)=>server.close(error=>error?reject(error):done()));}
