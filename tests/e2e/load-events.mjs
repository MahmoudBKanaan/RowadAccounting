import { request } from "@playwright/test";
import { randomUUID } from "node:crypto";
import { request as httpsRequest } from "node:https";
import { mkdir, writeFile } from "node:fs/promises";

const origin="https://127.0.0.1:55445";
const contexts=[];
const pending=new Map();
const notices=[];
async function login(username) {
  const context=await request.newContext({ignoreHTTPSErrors:true});
  contexts.push(context);
  const {token}=await (await context.get(origin+"/api/v1/auth/csrf")).json();
  const response=await context.post(origin+"/api/v1/auth/login",{
    headers:{"X-CSRF-TOKEN":token},data:{username,password:"Rowad-Test-2026!"}});
  if(response.status()!==200) throw new Error(`Login ${username}: ${response.status()}`);
  return {context,csrf:(await (await context.get(origin+"/api/v1/auth/csrf")).json()).token,
    cookie:(await context.storageState()).cookies.map(c=>`${c.name}=${c.value}`).join("; ")};
}
let stream;
try {
  const manager=await login("load22_manager");
  const employee=await login("load22_employee_1");
  let ready;
  const readyPromise=new Promise(resolve=>{ready=resolve});
  let buffer="";
  stream=httpsRequest(origin+"/api/v1/events",{
    method:"GET",rejectUnauthorized:false,
    headers:{Cookie:manager.cookie,Accept:"text/event-stream"}},response=>{
    if(response.statusCode!==200) throw new Error(`SSE ${response.statusCode}`);
    response.setEncoding("utf8");
    response.on("data",chunk=>{
      buffer+=chunk.replace(/\r\n/g,"\n");
      for (;;) {
        const end=buffer.indexOf("\n\n");
        if(end<0) break;
        const frame=buffer.slice(0,end);
        buffer=buffer.slice(end+2);
        const type=frame.match(/^event:\s*(.+)$/m)?.[1];
        const data=frame.match(/^data:\s*(.+)$/m)?.[1];
        if(type==="ready") ready();
        if(type==="change" && data) {
          const notice={...JSON.parse(data),observedAt:Date.now()};
          notices.push(notice);
          const signal=pending.get(notice.entityId);
          if(signal) {pending.delete(notice.entityId);signal(notice)}
        }
      }
    });
  });
  stream.on("error",error=>{throw error});
  stream.end();
  await Promise.race([readyPromise,new Promise((_,reject)=>setTimeout(()=>reject(new Error("SSE ready timeout")),10000))]);
  const samples=[];
  for(let n=0;n<20;n++) {
    const began=Date.now();
    const response=await employee.context.post(origin+"/api/v1/orders",{
      headers:{"X-CSRF-TOKEN":employee.csrf,"Idempotency-Key":randomUUID()},
      data:{customerName:`عميل زمن حدث ${n} ${randomUUID().slice(0,6)}`,
        customerPhone:"0512345678",pricingMode:"CATALOG",discountPercent:0,
        items:[{catalogItemId:"00000000-0000-4000-8800-000000000001",
          catalogVersion:0,quantity:"1.000"}]}});
    if(response.status()!==201) throw new Error(`Create ${n}: ${response.status()} ${await response.text()}`);
    const order=await response.json();
    const responseAt=Date.now();
    const found=notices.find(notice=>notice.entityId===order.id) ??
      await Promise.race([new Promise(resolve=>pending.set(order.id,resolve)),
      new Promise((_,reject)=>setTimeout(()=>reject(new Error(`Event timeout ${order.id}`)),10000))]);
    samples.push({orderId:order.id,elapsedMs:found.observedAt-began,
      mutationMs:responseAt-began,
      responseToVisibleMs:Math.max(0,found.observedAt-responseAt)});
  }
  const sorted=samples.map(s=>s.elapsedMs).sort((a,b)=>a-b);
  const visibility=samples.map(s=>s.responseToVisibleMs).sort((a,b)=>a-b);
  const result={origin,count:samples.length,p50Ms:sorted[9],p95Ms:sorted[18],
    maxMs:sorted[19],responseToVisibleP95Ms:visibility[18],
    responseToVisibleMaxMs:visibility[19],targetMs:2000,
    pass:visibility[19]<2000,samples};
  const dir=new URL("../evidence/performance/",import.meta.url);
  await mkdir(dir,{recursive:true});
  await writeFile(new URL("event-run.json",dir),JSON.stringify(result,null,2)+"\n");
  process.stdout.write(JSON.stringify({count:result.count,p95Ms:result.p95Ms,
    maxMs:result.maxMs,pass:result.pass})+"\n");
  if(!result.pass) process.exitCode=1;
} finally {
  stream?.destroy();
  await Promise.all(contexts.map(c=>c.dispose()));
}
