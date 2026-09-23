import { request } from "@playwright/test";
import { randomUUID } from "node:crypto";
import { mkdir, writeFile } from "node:fs/promises";
import { performance } from "node:perf_hooks";

const origin = "https://127.0.0.1:55445";
const sessions = [];
const pause = ms => new Promise(resolve => setTimeout(resolve,ms));
async function login(username) {
  const context = await request.newContext({ ignoreHTTPSErrors: true });
  const { token } = await (await context.get(origin + "/api/v1/auth/csrf")).json();
  const response = await context.post(origin + "/api/v1/auth/login", {
    headers: { "X-CSRF-TOKEN": token },
    data: { username, password: "Rowad-Test-2026!" } });
  if (response.status() !== 200) throw new Error(`Login ${username}: ${response.status()}`);
  const csrf = (await (await context.get(origin + "/api/v1/auth/csrf")).json()).token;
  const session = { context, csrf, username };
  sessions.push(session);
  return session;
}
async function post(session,path,data) {
  const response = await session.context.post(origin+path, {
    headers: { "X-CSRF-TOKEN":session.csrf,"Idempotency-Key":randomUUID() }, data });
  const body = response.headers()["content-type"]?.includes("json") ? await response.json() : await response.text();
  if (response.status() >= 400) throw new Error(`${path}: ${response.status()} ${JSON.stringify(body)}`);
  return body;
}
try {
  const employee = await login("load22_employee_1");
  const manager = await login("load22_manager");
  const started = performance.now();
  const order = await post(employee,"/api/v1/orders",{
    customerName:`عميل قياس الفاتورة ${randomUUID().slice(0,8)}`,
    customerPhone:"0512345678",pricingMode:"CATALOG",discountPercent:0,
    items:[{catalogItemId:"00000000-0000-4000-8800-000000000001",
      catalogVersion:0,quantity:"1.000"}] });
  const invoice = await post(employee,`/api/v1/orders/${order.id}/invoice`,{});
  let pdfStatus = null, pdfBytes = 0;
  for (let attempt=0;attempt<100;attempt++) {
    const response = await employee.context.get(origin+`/api/v1/invoices/${invoice.id}/pdf`);
    pdfStatus = response.status();
    if (pdfStatus === 200) { pdfBytes=(await response.body()).length; break; }
    await pause(250);
  }
  const invoiceElapsedMs = Math.round(performance.now()-started);
  if (process.env.ROWAD_LOAD_INVOICE_ONLY) {
    const result={origin,invoice:{orderId:order.id,invoiceId:invoice.id,pdfStatus,
      pdfBytes,elapsedMs:invoiceElapsedMs,underTenSeconds:pdfStatus===200 && invoiceElapsedMs<10000}};
    const dir=new URL("../evidence/performance/",import.meta.url);
    await mkdir(dir,{recursive:true});
    await writeFile(new URL("invoice-quiet-run.json",dir),JSON.stringify(result,null,2)+"\n");
    process.stdout.write(JSON.stringify(result)+"\n");
    if (!result.invoice.underTenSeconds) process.exitCode=1;
  } else {
  const filters = {dateBasis:"creation",from:"2026-06-01",to:"2026-09-23"};
  const jobs = [];
  if (process.env.ROWAD_LOAD_EXISTING_ORDER_JOB) {
    jobs.push({id:process.env.ROWAD_LOAD_EXISTING_ORDER_JOB,rowCount:null});
  } else {
    jobs.push(await post(manager,"/api/v1/report-jobs",{type:"order-register",filters}));
  }
  let taskJob;
  for (let attempt=0;attempt<40;attempt++) {
    try {
      taskJob=await post(manager,"/api/v1/report-jobs",{type:"task-overview",filters});
      break;
    } catch (error) {
      if (!String(error).includes("429") || attempt===39) throw error;
      await pause(500);
    }
  }
  jobs.push(taskJob);
  const jobStarted = performance.now();
  const histories = jobs.map(() => []);
  const terminal = new Set(["READY","FAILED","EXPIRED","CANCELLED"]);
  for (let attempt=0;attempt<240;attempt++) {
    const current = await Promise.all(jobs.map(job => manager.context.get(
      origin+`/api/v1/report-jobs/${job.id}`).then(response=>response.json())));
    current.forEach((job,index)=>histories[index].push({atMs:Math.round(performance.now()-jobStarted),state:job.state,
      progress:job.progress}));
    if (current.every(job=>terminal.has(job.state))) break;
    await pause(1000);
  }
  const final = await Promise.all(jobs.map(job=>manager.context.get(
    origin+`/api/v1/report-jobs/${job.id}`).then(response=>response.json())));
  const result = {origin,invoice:{orderId:order.id,invoiceId:invoice.id,pdfStatus,
      pdfBytes,elapsedMs:invoiceElapsedMs,underTenSeconds:pdfStatus===200 && invoiceElapsedMs<10000},
    jobs: jobs.map((job,index)=>({type:job.type??["order-register","task-overview"][index],
      id:job.id,rowCount:job.rowCount,finalState:final[index].state,
      history:histories[index]}))};
  const dir = new URL("../evidence/performance/",import.meta.url);
  await mkdir(dir,{recursive:true});
  await writeFile(new URL("renderer-run.json",dir),JSON.stringify(result,null,2)+"\n");
  process.stdout.write(JSON.stringify({invoice:result.invoice,
    jobs:result.jobs.map(j=>({type:j.type,rowCount:j.rowCount,finalState:j.finalState,
      elapsedMs:j.history.at(-1)?.atMs}))})+"\n");
  if (!result.invoice.underTenSeconds || result.jobs.some(j=>j.finalState!=="READY")) process.exitCode=1;
  }
} finally {
  await Promise.all(sessions.map(s=>s.context.dispose()));
}
