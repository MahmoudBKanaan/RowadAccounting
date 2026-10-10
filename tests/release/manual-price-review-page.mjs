import assert from 'node:assert/strict';
import { createServer, request as upstreamRequest } from 'node:https';
import { readFile, writeFile } from 'node:fs/promises';
import { resolve, extname, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium, expect } from '../e2e/node_modules/@playwright/test/index.mjs';

// Ephemeral synthetic credentials arrive only over stdin, never argv/evidence.
const chunks=[];for await(const chunk of process.stdin)chunks.push(chunk);
const config=JSON.parse(Buffer.concat(chunks).toString('utf8'));
assert.match(config.root,/^C:\\RowadBuildCache\\disposable\\manual-price-review\\[a-f0-9]{32}$/);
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
const browser=await chromium.launch({headless:true,executablePath:'C:/RowadBuildCache/packages/playwright-browsers-1.63.0/chromium-1243/chrome-win64/chrome.exe'});
const contexts=[];const decisions=[];let screenshot;
async function signIn(suffix){const context=await browser.newContext({ignoreHTTPSErrors:true});contexts.push(context);const page=await context.newPage();await page.goto(origin);await page.getByLabel('اسم المستخدم').fill(config.usernamePrefix+suffix);await page.getByLabel('كلمة المرور',{exact:true}).fill(config.password);await page.getByRole('button',{name:'تسجيل الدخول'}).click();await expect(page.locator('.topbar__identity strong')).toBeVisible();return {context,page};}
async function post(context,path,body,revision){const token=await (await context.request.get(origin+'/api/v1/auth/csrf')).json();return context.request.post(origin+path,{headers:{[token.headerName]:token.token,Origin:origin,'If-Match':`"${revision}"`,'Content-Type':'application/json'},data:body});}
try{
  const {page,context}=await signIn('manager');
  page.on('response',response=>{if(response.url().includes('/order-reviews/')&&response.url().endsWith('/decision'))decisions.push({status:response.status(),ifMatch:response.request().headers()['if-match'],body:response.request().postDataJSON()});});
  const nav=page.getByRole('navigation',{name:'الأقسام'});await nav.getByRole('link',{name:'مراجعة الطلبات'}).click();await expect(page).toHaveURL(origin+'/order-reviews');await expect(page.getByRole('heading',{name:'مراجعة الطلبات',exact:true})).toBeVisible();
  await expect(page.getByText('تبقى إجراءات الفاتورة والسداد والإنتاج متاحة وفق صلاحياتها المعتادة.',{exact:false})).toBeVisible();
  await page.getByRole('button',{name:'جديدة',exact:true}).click();
  const queue=page.locator('.order-reviews__item').filter({hasText:config.customerName});await expect(queue).toHaveCount(2);
  // Both new orders have the same synthetic name; identify the desired persisted ID
  // by its actual API number, then choose that rendered queue item.
  const detail=await (await context.request.get(origin+`/api/v1/order-reviews/${config.orderId}`)).json();
  await queue.filter({hasText:detail.order.number}).click();
  const note=page.locator('#review-note');await expect(note).toBeVisible();
  await page.getByRole('button',{name:'إحالة لمزيد من التحقيق',exact:true}).click();
  await expect(page.getByRole('alert').filter({hasText:'اكتب سبب إحالة الطلب'})).toBeVisible();assert.equal(decisions.length,0);
  await note.fill('  تحقيق المتصفح  ');const investigate=page.waitForResponse(r=>r.url().endsWith('/decision')&&r.request().method()==='POST');await page.getByRole('button',{name:'إحالة لمزيد من التحقيق',exact:true}).click();assert.equal((await investigate).status(),200);
  await expect(page.locator('.order-reviews__history li')).toHaveCount(1);await expect(page.locator('.order-reviews__history')).toContainText('تحقيق المتصفح');
  const accept=page.waitForResponse(r=>r.url().endsWith('/decision'));await page.getByRole('button',{name:'قبول السعر اليدوي',exact:true}).click();assert.equal((await accept).status(),200);await expect(page.locator('.order-reviews__history li')).toHaveCount(2);await expect(page.getByRole('button',{name:'قبول السعر اليدوي',exact:true})).toHaveCount(0);
  await note.fill('إعادة التحقيق');const reopen=page.waitForResponse(r=>r.url().endsWith('/decision'));await page.getByRole('button',{name:'إحالة لمزيد من التحقيق',exact:true}).click();assert.equal((await reopen).status(),200);await expect(page.locator('.order-reviews__history li')).toHaveCount(3);
  await expect(page.getByRole('button',{name:'إحالة لمزيد من التحقيق',exact:true})).toBeEnabled();
  // Competing real API action advances only the displayed review revision.
  holdReviewReads=true;
  const competing=await post(context,`/api/v1/order-reviews/${config.orderId}/decision`,{action:'ACCEPT',note:'قرار من تبويب آخر'},3);assert.equal(competing.status(),200);
  await note.fill('بعد تحديث التعارض');const stale=page.waitForResponse(r=>r.url().endsWith('/decision'));await page.getByRole('button',{name:'إحالة لمزيد من التحقيق',exact:true}).click();assert.equal((await stale).status(),409);
  await expect(page.getByRole('alert')).toContainText('حُدثت التفاصيل');await expect(page.locator('.order-reviews__history li')).toHaveCount(4);
  const retry=page.waitForResponse(r=>r.url().endsWith('/decision'));await page.getByRole('button',{name:'إحالة لمزيد من التحقيق',exact:true}).click();assert.equal((await retry).status(),200);await expect(page.locator('.order-reviews__history li')).toHaveCount(5);
  assert.deepEqual(decisions.map(r=>r.status),[200,200,200,409,200]);assert.deepEqual(decisions.map(r=>r.ifMatch),['"0"','"1"','"2"','"3"','"4"']);assert.equal(decisions[0].body.note,'تحقيق المتصفح');
  screenshot=resolve(config.root,'review-page.png');await page.screenshot({path:screenshot,fullPage:true});
  await page.goto(origin+'/orders/reviews');await expect(page).toHaveURL(origin+'/order-reviews');
  const employee=await signIn('creator');await expect(employee.page.getByRole('navigation',{name:'الأقسام'}).getByRole('link',{name:'مراجعة الطلبات'})).toHaveCount(0);await employee.page.goto(origin+'/order-reviews');await expect(employee.page.getByRole('heading',{name:'غير مصرح بالوصول'})).toBeVisible();assert.equal((await employee.context.request.get(origin+'/api/v1/order-reviews')).status(),403);
  const cash=await signIn('cashier');await cash.page.goto(origin+`/orders/${config.unacceptedOrderId}`);await expect(cash.page.getByRole('button',{name:'تسجيل الدفعة',exact:true})).toBeEnabled();await cash.page.locator('#order-payment-amount').fill('5.00');await cash.page.getByRole('button',{name:'تسجيل الدفعة',exact:true}).click();const payment=cash.page.waitForResponse(r=>r.url().endsWith('/payment')&&r.request().method()==='POST');await cash.page.getByRole('button',{name:'نعم، سجل الدفعة'}).click();assert.equal((await payment).status(),200);await expect(cash.page.locator('#order-payment-action')).toContainText('5.00');
  await employee.page.goto(origin+`/orders/${config.unacceptedOrderId}`);await expect(employee.page.getByRole('link',{name:'إنشاء مهمة من بنود هذا الطلب'})).toBeVisible();
  await writeFile(resolve(config.root,'browser-evidence.json'),JSON.stringify({instruction:22,state:'PASS',browser:'Chromium',actualService:true,freshFrontendBuild:true,decisionRequests:decisions,requiredReasonPreventedRequest:true,historyRows:5,staleDecisionRefetched:true,staleRevalidationLatencyControlled:true,ordinaryUserPageAndApiDenied:true,pendingReviewPaymentStatus:200,pendingReviewTaskLinkVisible:true,screenshot,productionTouched:false}));
  process.stdout.write('PASS rendered review page: reason, ACCEPT/INVESTIGATE, separate revision, stale refetch, immutable history display, protected route and unaccepted payment/task access.\n');
}finally{releaseReviewReads();for(const context of contexts)await context.close();await browser.close();await new Promise((done,reject)=>server.close(error=>error?reject(error):done()));}
