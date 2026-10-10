import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync, spawn } from 'node:child_process';
import { readFileSync, writeFileSync, mkdirSync, unlinkSync, existsSync, readdirSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { Agent, request as httpsRequest } from 'node:https';
import { createServer as httpServer } from 'node:http';

// Real production images/configuration, fresh labelled resources, no live mounts.
// This module refuses execution outside its exact physical test destination.
const root=resolve(process.env.ROWAD_ORDER_CONFLICTS_ROOT??'');
const runId=process.env.ROWAD_ORDER_CONFLICTS_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/order-conflicts',runId));
assert.equal(readFileSync(join(root,'ROWAD_ORDER_CONFLICTS.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const {chromium}=await import(pathToFileURL(join(root,'source/tests/e2e/node_modules/playwright/index.mjs')).href);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s53-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:53,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:true,fixtureStorageBudget:{hostReserveBytes:1073741824,backupForecastBytes:1073741824,productionDefaultsUnchanged:true}};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress;
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s53_${runId.slice(0,12)}_manager`,other:`s53_${runId.slice(0,12)}_manager_b`,employee:`s53_${runId.slice(0,12)}_employee`};
const fixturePassword='Rowad-Test-2026!';sensitive.add(fixturePassword);
const passwordHash='$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC';
const identityIds={manager:randomUUID(),other:randomUUID(),employee:randomUUID()};
function save(){writeFileSync(join(root,'proxy-result.json'),JSON.stringify({...record,commands,requests,cases,passingCases:cases.filter(x=>x.state==='PASS').length,failingCases:cases.filter(x=>x.state==='FAIL').length},null,2)+'\n');}
function docker(name,args,stdin,expected=0){
 const entry={name,command:['docker.exe',...args],startedAtUtc:new Date().toISOString(),expectedExit:expected};commands.push(entry);
 const child=spawnSync('docker.exe',args,{encoding:'utf8',input:stdin,timeout:180000,windowsHide:true,maxBuffer:32*1024*1024,stdio:['pipe','pipe','pipe']});entry.exitCode=child.status;
 let out=child.stdout??'';if(name==='owned-container-log'||name.endsWith('-version'))out+=child.stderr??'';
 if(child.error||child.status!==expected){entry.state='FAIL';const diagnostic=(child.stdout??'')+(child.stderr??'');noSecrets(diagnostic);const path=join(root,`native-failure-${commands.length}.log`);writeFileSync(path,diagnostic);entry.diagnosticPath=path;entry.diagnosticSha256=sha(diagnostic);save();throw new Error(`Native Docker command failed: ${name}; exit ${child.status}`);}
 entry.completedAtUtc=new Date().toISOString();entry.state=entry.exitCode===expected?'PASS':'FAIL';save();assert.equal(entry.exitCode,expected,`Native exit: ${name}`);return out.trim();
}
function inspect(kind,id){return parseDocker(docker(`inspect-${kind}`,kind==='container'?['inspect',id]:[kind,'inspect',id]));}
function parseDocker(raw){const values=JSON.parse(raw);assert.equal(values.length,1);return values[0];}
function assertOwned(kind,id,expectedRun=runId){
 const o=inspect(kind,id);const labels=kind==='container'?o.Config.Labels:o.Labels;
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'order-conflicts-53','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=order-conflicts-53`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);return ids.map(id=>{const o=inspect('container',id);return {id:o.Id,name:o.Name,image:o.Image,status:o.State.Status,running:o.State.Running,mounts:o.Mounts.map(m=>({type:m.Type,source:m.Source,destination:m.Destination})),ports:o.HostConfig.PortBindings};}).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_ORDER_CONFLICTS.marker']),runId);
 return docker('owned-database-query',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],query);
}
function fingerprint(){return sql("SELECT md5(coalesce(string_agg(id::text||password_hash||auth_version::text||active::text,',' ORDER BY id),'')) FROM app_user; SELECT count(*) FROM sales_order; SELECT count(*) FROM production_task; SELECT count(*) FROM order_payment; SELECT count(*) FROM order_refund; SELECT count(*) FROM complaint; SELECT count(*) FROM user_dashboard_preference; SELECT md5(row_to_json(m)::text) FROM maintenance_state m;");}
async function api(){
 const agent=new Agent({keepAlive:false,maxSockets:1,rejectUnauthorized:false});const jar=new Map();
 return {dispose:async()=>agent.destroy(),fetch:async(url,options={})=>{
  const body=options.raw??(options.data===undefined?undefined:JSON.stringify(options.data));
  const headers={...(jar.size?{Cookie:[...jar].map(([k,v])=>`${k}=${v}`).join('; ')}:{}),...(body?{'Content-Type':'application/json','Content-Length':Buffer.byteLength(body)}:{}),...options.headers};
  return await new Promise((done,reject)=>{const req=httpsRequest(url,{method:options.method??'GET',...(options.rawPath?{path:options.rawPath}:{}),agent,headers},res=>{
   for(const line of res.headers['set-cookie']??[]){const pair=line.split(';',1)[0],idx=pair.indexOf('=');jar.set(pair.slice(0,idx),pair.slice(idx+1));if(pair.slice(idx+1))sensitive.add(pair.slice(idx+1));}
   const chunks=[];res.on('data',b=>chunks.push(b));res.on('error',reject);res.on('end',()=>{const bytes=Buffer.concat(chunks);done({status:()=>res.statusCode,headers:()=>res.headers,json:async()=>JSON.parse(bytes.toString()),body:async()=>bytes});});
  });req.setTimeout(30000,()=>req.destroy(new Error('Owned HTTPS request timed out')));req.on('error',reject);req.end(body);
 });},get:async function(path){return this.fetch(new URL(path,origin).href);}};
}
async function fetch(c,method,path,options={}){const response=await c.fetch(new URL(path,origin).href,{method,...options});requests.push({method,path:new URL(path,origin).pathname,status:response.status(),csrfSupplied:Boolean(options.headers?.['X-CSRF-TOKEN']),locationPresent:Boolean(response.headers().location)});return response;}
function status(r,n){assert.equal(r.status(),n,'Expected proxy HTTP status');}
async function token(c){const r=await fetch(c,'GET','/api/v1/auth/csrf');status(r,200);const b=await r.json();assert.equal(b.headerName,'X-CSRF-TOKEN');sensitive.add(b.token);return b.token;}
async function csrfError(r){status(r,403);assert.equal((await r.json()).error?.code??(await r.json()).code,'CSRF_INVALID');}
async function login(c,name=accounts.manager){const r=await fetch(c,'POST','/api/v1/auth/login',{data:{username:name,password:fixturePassword},headers:{'X-CSRF-TOKEN':await token(c),'Origin':origin}});status(r,200);assert.equal(r.headers().location,undefined);return r;}
async function cookie(c){const state=await c.storageState();const s=state.cookies.find(x=>x.name==='SESSION');assert.ok(s,'Session cookie present');sensitive.add(s.value);return s;}
async function listen(server,host='127.0.0.1'){await new Promise((done,reject)=>{server.once('error',reject);server.listen(0,host,done);});return server.address().port;}
async function close(server){if(server)await new Promise((done,reject)=>server.close(e=>e?reject(e):done()));}
function noSecrets(text){for(const value of sensitive)assert.ok(!text.includes(value),'Evidence excludes credential/session/CSRF values');}
function caseTest(name,fn){test(name,{timeout:300000},async()=>{const start=requests.length;let state='FAIL';const facts={};try{await fn(facts);state='PASS';}finally{cases.push({name,state,facts,requestStart:start,requestCount:requests.length-start});save();}});}
function throttle(){return JSON.parse(sql("SELECT coalesce(json_agg(t ORDER BY scope,subject_hash),'[]'::json) FROM (SELECT scope,subject_hash,failure_count,blocked_until > clock_timestamp() AS blocked FROM login_throttle) t;"));}
function resetThrottle(){sql('DELETE FROM login_throttle;');}
function socketPeer(){
 const tcp=docker('independent-nginx-socket-peer',['exec',web,'cat','/proc/net/tcp']);
 const peers=tcp.split(/\r?\n/).slice(1).map(s=>s.trim().split(/\s+/)).filter(a=>a[1]?.endsWith(':20FB')&&a[3]==='01').map(a=>a[2].split(':')[0]).map(h=>Buffer.from(h,'hex').reverse().join('.'));
 assert.equal(new Set(peers).size,1,'Unique actual Nginx TLS socket peer');clientAddress=peers[0];record.measuredNginxClientAddress=clientAddress;save();return clientAddress;
}
async function badLogin(c,name,headers={}){return fetch(c,'POST','/api/v1/auth/login',{headers:{'X-CSRF-TOKEN':await token(c),...headers},data:{username:name,password:'Incorrect-Fixture-Only-2026!'}});}
function curlProbe(id,base,path,{method='GET',headers={},data}={}){
 assertOwned('container',id);let config=`url = "${base}${path}"\nrequest = "${method}"\n`;
 for(const [k,v] of Object.entries(headers)){assert.match(k,/^[A-Za-z0-9-]+$/);assert.ok(!/[\r\n]/.test(v));config+=`header = ${JSON.stringify(k+': '+v)}\n`;}
 if(data!==undefined){config+='header = "Content-Type: application/json"\n';config+=`data = ${JSON.stringify(JSON.stringify(data))}\n`;}
 const value=docker('owned-maintenance-http-probe',['exec','-i',id,'curl','--silent','--show-error','--max-time','15','--output','/dev/null','--write-out','%{http_code}','--config','-'],config);
 assert.match(value,/^\d{3}$/);const code=Number(value);requests.push({method,path,status:code,channel:id===app?'container-loopback':'private-network',maintenanceKeySupplied:Boolean(headers['X-Rowad-Maintenance-Key'])});save();return code;
}
const loopbackSpoofs=[{'X-Real-IP':'127.0.0.1','X-Forwarded-For':'127.0.0.1'},{Forwarded:'for=127.0.0.1;host=localhost;proto=http'},{Forwarded:'for="[::1]";host=localhost;proto=http','X-Real-IP':'::1','X-Forwarded-For':'::1'}];

before(async()=>{
 existing=snapshot();writeFileSync(join(root,'existing-before.json'),JSON.stringify(existing,null,2));
 for(const kind of ['app','web']){
  const i=input.images.find(x=>x.name===kind);assert.ok(i);const o=parseDocker(docker(`inspect-${kind}-image`,['image','inspect',i.id]));assert.equal(o.Id,i.id);assert.equal(o.Os,'linux');assert.equal(o.Architecture,'amd64');
  assert.equal(o.Config.User,kind==='app'?'10001:10001':'101:101');
 }
 assert.equal(parseDocker(docker('inspect-postgres-image',['image','inspect',input.postgresImage])).Id,input.postgresImage);
 const contextInventory=parse(input.contextInventory);
 for(const f of contextInventory)assert.equal(sha(readFileSync(join(input.context,f.relative))),f.sha256,'Reviewed image context unchanged');
 assert.equal(sha(readFileSync(join(root,'source/deployment/nginx/production.conf'))),input.productionConfSha256);
 assert.equal(sha(readFileSync(join(input.context,'deployment/production.conf'))),input.productionConfSha256);
 record.images=input.images.filter(i=>['app','web'].includes(i.name)).map(i=>({name:i.name,id:i.id,archiveSha256:i.sha256}));record.postgresImage=input.postgresImage;
 record.productionConfSha256=input.productionConfSha256;
 const database=remember('network',docker('database-network',['network','create','--internal',...labels,`${prefix}-database`]));
 const application=applicationNetwork=remember('network',docker('application-network',['network','create',...labels,`${prefix}-application`]));
 const volume=remember('volume',docker('database-volume',['volume','create',...labels,`${prefix}-pgdata`]));
 const init=container('volume-init',['--network','none','--user','0:0','--read-only','--cap-drop','ALL','--cap-add','CHOWN','--security-opt','no-new-privileges:true','--mount',`type=volume,src=${volume},dst=/var/lib/postgresql/data`,'--entrypoint','chown',input.postgresImage,'999:999','/var/lib/postgresql/data']);start(init);assert.equal(docker('volume-init-wait',['wait',init]),'0');
 const password=randomBytes(32).toString('hex');sensitive.add(password);
 const dbEnv=join(root,'private-secrets/db.env');writeFileSync(dbEnv,`POSTGRES_PASSWORD=${password}\nPOSTGRES_DB=rowad\n`);
 db=container('db',['--network',database,'--network-alias','db','--user','999:999','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges:true','--env-file',dbEnv,'--mount',`type=volume,src=${volume},dst=/var/lib/postgresql/data`,'--tmpfs','/tmp:rw,nosuid,nodev,size=64m','--tmpfs','/var/run/postgresql:rw,nosuid,nodev,size=16m,uid=999,gid=999,mode=0770',input.postgresImage,'postgres','-c','fsync=on','-c','synchronous_commit=on','-c','full_page_writes=on','-c','log_statement=none','-c','log_min_error_statement=panic','-c','log_parameter_max_length=0','-c','log_parameter_max_length_on_error=0']);start(db);
 let ready=false;for(let n=0;n<60;n++){const out=docker('database-readiness',['exec',db,'sh','-c','pg_isready -h 127.0.0.1 -U postgres -d rowad >/dev/null 2>&1; printf "%s" "$?"']);if(out==='0'){ready=true;break;}await new Promise(r=>setTimeout(r,1000));}assert.ok(ready,'Owned database ready');
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_ORDER_CONFLICTS.marker'],runId+'\n');
 const migrate=randomBytes(32).toString('hex'),runtime=randomBytes(32).toString('hex');sensitive.add(migrate);sensitive.add(runtime);
 sql(`CREATE ROLE rowad_migrator LOGIN PASSWORD '${migrate}'; CREATE ROLE rowad_runtime LOGIN PASSWORD '${runtime}'; ALTER SCHEMA public OWNER TO rowad_migrator; GRANT CONNECT ON DATABASE rowad TO rowad_migrator,rowad_runtime;`);
 const appEnv=join(root,'private-secrets/app.env');writeFileSync(appEnv,`SPRING_PROFILES_ACTIVE=prod\nSERVER_FORWARD_HEADERS_STRATEGY=framework\nROWAD_DB_URL=jdbc:postgresql://db:5432/rowad\nROWAD_DB_MIGRATION_USER=rowad_migrator\nROWAD_DB_MIGRATION_PASSWORD=${migrate}\nROWAD_DB_RUNTIME_USER=rowad_runtime\nROWAD_DB_RUNTIME_PASSWORD=${runtime}\nSERVER_SERVLET_SESSION_COOKIE_SECURE=true\nROWAD_LOG_DIR=/var/log/rowad\nROWAD_STORAGE_HOST_RESERVE_BYTES=1073741824\nROWAD_STORAGE_BACKUP_FORECAST_BYTES=1073741824\nROWAD_MAINTENANCE_CONTROL_TOKEN=${maintenanceKey}\n`);
 const uploads=join(root,'storage/uploads'),reports=join(root,'storage/reports-temp'),logs=join(root,'storage/logs');mkdirSync(join(uploads,'multipart-temp'),{recursive:true});mkdirSync(reports,{recursive:true});mkdirSync(logs,{recursive:true});
 app=container('app',['--network',database,'--user','10001:10001','--read-only','--memory','1792m','--pids-limit','256','--cap-drop','ALL','--security-opt','no-new-privileges:true','--env-file',appEnv,'--tmpfs','/tmp:rw,nosuid,nodev,size=256m,uid=10001,gid=10001','--mount',`type=bind,src=${uploads},dst=/var/lib/rowad/uploads`,'--mount',`type=bind,src=${reports},dst=/var/lib/rowad/reports-temp`,'--mount',`type=bind,src=${logs},dst=/var/log/rowad`,input.images.find(x=>x.name==='app').id]);
 assertOwned('container',app);docker('attach-private-application-network',['network','connect','--alias','app',application,app]);start(app);
 let migrated=false;for(let n=0;n<120;n++){const count=sql("SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name='complaint';");if(count==='1'){const h=sql("SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL;");if(h===expectedMigrationVersion){migrated=true;break;}}await new Promise(r=>setTimeout(r,1000));}assert.ok(migrated,'Complete current migration chain migration chain');
 assert.equal(sql('SELECT count(*) FROM app_user;'),'0','No development identities on fresh production profile');
 let seed='BEGIN;';for(const [kind,id] of Object.entries(identityIds)){const name=accounts[kind];seed+=`INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES('${id}','${name}','${name}','Isolated ${kind}','${passwordHash}',false); INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${id}',id FROM app_role WHERE code='${kind==='employee'?'EMPLOYEE':'SYSTEM_MANAGER'}';`; }seed+='COMMIT;';sql(seed);
 assert.equal(sql("SELECT count(*) FROM app_user u JOIN user_role ur ON ur.user_id=u.id JOIN app_role r ON r.id=ur.role_id WHERE u.active AND NOT u.must_change_password AND r.code='SYSTEM_MANAGER' AND r.protected;"),'2');
 const tls=join(root,'private-secrets/tls');
 web=container('web',['--network',application,'--user','101:101','--read-only','--memory','128m','--pids-limit','64','--cap-drop','ALL','--security-opt','no-new-privileges:true','-p','127.0.0.1::8443','--mount',`type=bind,src=${tls},dst=/etc/rowad/tls,readonly`,'--tmpfs','/tmp:rw,nosuid,nodev,size=16m,uid=101,gid=101,mode=0700','--tmpfs','/var/cache/nginx:rw,nosuid,nodev,size=32m,uid=101,gid=101,mode=0700','--tmpfs','/var/run:rw,nosuid,nodev,size=8m,uid=101,gid=101,mode=0700',input.images.find(x=>x.name==='web').id]);start(web);
 const ports=assertOwned('container',web).NetworkSettings.Ports['8443/tcp'];assert.equal(ports.length,1);assert.equal(ports[0].HostIp,'127.0.0.1');origin=`https://127.0.0.1:${ports[0].HostPort}`;record.origin=origin;
 assert.equal(docker('effective-production-config-hash',['exec',web,'sha256sum','/etc/nginx/conf.d/default.conf']).split(/\s+/)[0],input.productionConfSha256);
 record.nginxVersion=docker('nginx-version',['exec',web,'sh','-c','nginx -v 2>&1']);record.javaVersion=docker('java-version',['exec',app,'sh','-c','java -version 2>&1']);record.postgresVersion=sql('SHOW server_version;');
 // Every frontend byte and the backend executable are verified in their running containers.
 for(const f of contextInventory.filter(x=>x.relative.startsWith('web/'))){const path='/usr/share/nginx/html/'+f.relative.slice(4);assert.equal(docker('running-web-byte-hash',['exec',web,'sha256sum',path]).split(/\s+/)[0],f.sha256);}
 const jar=contextInventory.find(x=>x.relative==='backend/rowad-backend.jar');assert.equal(docker('running-backend-byte-hash',['exec',app,'sha256sum','/opt/rowad/rowad-backend.jar']).split(/\s+/)[0],jar.sha256);record.backendJarSha256=jar.sha256;
 let serving=false;const probe=await api();try{for(let n=0;n<90;n++){try{const r=await probe.get('/api/v1/auth/csrf');if(r.status()===200){serving=true;break;}}catch{}await new Promise(r=>setTimeout(r,1000));}}finally{await probe.dispose();}assert.ok(serving,'Actual proxy reaches usable authenticated application');
},{timeout:300000});


let manager,employee,anonymous,peer;const clients={},samples=[];const itemId=randomUUID();
const ec=b=>b.error?.code??b.code;const message=b=>b.error?.message??b.message;
const pause=ms=>new Promise(r=>setTimeout(r,ms));
function draft(name='عميل الاختبار ٥٣',count=1){return {customerName:name,customerPhone:'0512345678',billingType:'CUSTOMER',pricingMode:'CATALOG',discountPercent:0,items:[{catalogItemId:itemId,catalogVersion:0,quantity:count+'.000',configuration:{itemCount:count,selectedOptionIds:[],discountPercent:0},note:'Original note'}]};}
function editBody(saved,name,count=1){const b=draft(name,count);b.items[0].savedLineId=saved.lines[0].id;b.items[0].refreshCatalog=false;delete b.items[0].catalogVersion;return b;}
const match=d=>({'If-Match':JSON.stringify(String(d.version))});
async function response(r,method,path,body){const result={method,path,status:r.status(),response:r.status()===204?null:await r.json(),...(body===undefined?{}:{request:body})};samples.push(result);return result;}
async function mutation(c,method,path,data,headers={}){return fetch(c,method,path,{data,headers:{'X-CSRF-TOKEN':await token(c),...headers}});}
async function observe(c,method,path,data,headers={}){return response(method==='GET'?await fetch(c,method,path):await mutation(c,method,path,data,headers),method,path,data);}
async function create(name='عميل الاختبار ٥٣',count=1){const r=await observe(employee,'POST','/api/v1/orders',draft(name,count),{'Idempotency-Key':randomUUID()});assert.equal(r.status,201,JSON.stringify(r));return detail(r.response.id);}
async function detail(id){const r=await observe(employee,'GET','/api/v1/orders/'+id);assert.equal(r.status,200);return r.response;}
async function edit(c,d,name,count=1,headers=match(d)){return observe(c,'PUT','/api/v1/orders/'+d.id,editBody(d,name,count),headers);}
async function payment(d,amount='1.00'){return observe(manager,'POST','/api/v1/orders/'+d.id+'/payment',{amount},{'Idempotency-Key':randomUUID()});}
function persisted(id){return JSON.parse(sql(`SELECT row_to_json(t) FROM (SELECT o.id,o.version,o.customer_name,o.status,o.gross_total,(SELECT count(*) FROM order_payment p WHERE p.order_id=o.id) payments,(SELECT count(*) FROM receipt r JOIN order_payment p ON p.id=r.payment_id WHERE p.order_id=o.id) receipts,(SELECT count(*) FROM task_order_line_claim c JOIN order_line l ON l.id=c.order_line_id WHERE l.order_id=o.id) claims,(SELECT count(*) FROM domain_event e WHERE e.entity_id=o.id AND e.event_type='ORDER_UPDATED') edit_events FROM sales_order o WHERE o.id='${id}') t;`));}
const png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVQIHWP4z8DwHwAFgAI/ScLttAAAAABJRU5ErkJggg==','base64');
async function taskBody(d,c=employee){const boundary='Rowad53'+randomBytes(12).toString('hex'),raw=Buffer.concat([Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="design.png"\r\nContent-Type: image/png\r\n\r\n`),png,Buffer.from(`\r\n--${boundary}--\r\n`)]);const r=await fetch(c,'POST','/api/v1/uploads',{raw,headers:{'X-CSRF-TOKEN':await token(c),'Content-Type':`multipart/form-data; boundary=${boundary}`}});assert.equal(r.status(),201);const uploadId=(await r.json()).uploadId;return {title:'مهمة اختبار تعارض ٥٣',description:'Synthetic conflict task',orderId:d.id,orderLineIds:[d.lines[0].id],deliveryHours:24,attachments:[{uploadId,kind:'DESIGN',position:1,orderLineId:d.lines[0].id}]};}
function command(c,method,path,data,headers={}){return {c,method,path,data,headers};}
function editCommand(c,d,name){return command(c,'PUT','/api/v1/orders/'+d.id,editBody(d,name),match(d));}
function payCommand(d,amount){return command(manager,'POST','/api/v1/orders/'+d.id+'/payment',{amount},{'Idempotency-Key':randomUUID()});}
function taskCommand(c,b){return command(c,'POST','/api/v1/tasks',b,{'Idempotency-Key':randomUUID()});}
// The held row exists only in this physically verified, unpublished test database.
// Both real API transactions must be observed waiting on PostgreSQL locks before release.
async function queued(id,operations,facts){
 sql('SELECT 1;');const tokens=await Promise.all(operations.map(o=>token(o.c)));assertOwned('container',db);
 const p=spawn('docker.exe',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],{stdio:['pipe','pipe','pipe']});let out='',err='';p.stdout.on('data',b=>out+=b.toString());p.stderr.on('data',b=>err+=b.toString());const completed=new Promise((resolve,reject)=>{p.on('error',reject);p.on('exit',code=>code===0?resolve():reject(new Error('Owned lock subprocess failed')));});let released=false;
 try{p.stdin.write(`BEGIN; SET LOCAL lock_timeout='30s'; SELECT id FROM sales_order WHERE id='${id}' FOR UPDATE;\n\\echo LOCK_READY\n`);for(let n=0;n<100&&!out.includes('LOCK_READY');n++)await pause(50);assert.ok(out.includes('LOCK_READY'),'Physical order lock acquired');
  const promises=[];const waits=[];
  for(let i=0;i<operations.length;i++){const o=operations[i];promises.push(fetch(o.c,o.method,o.path,{data:o.data,headers:{'X-CSRF-TOKEN':tokens[i],...o.headers}}).then(r=>response(r,o.method,o.path,o.data)));let count=0;for(let n=0;n<100;n++){await pause(75);count=Number(sql("SELECT count(*) FROM pg_stat_activity WHERE usename='rowad_runtime' AND wait_event_type='Lock' AND state='active';"));if(count>=i+1)break;}assert.ok(count>=i+1,'Each concurrent API transaction is demonstrably blocked on a database lock');waits.push(count);}
  p.stdin.end('COMMIT;\n');released=true;await completed;assert.equal(err.trim(),'');const results=await Promise.all(promises);facts.push({orderId:id,waitCounts:waits,subprocessExit:0,operations:results.map(r=>({method:r.method,path:r.path,status:r.status,code:ec(r.response)})),persisted:persisted(id)});return results;
 }finally{if(!released)p.stdin.end('ROLLBACK;\n');await completed;}
}
caseTest('isolated actual production API and browser identities',async facts=>{manager=await api();employee=await api();peer=await api();anonymous=await api();clients.peer=peer;await login(manager);await login(employee,accounts.employee);await login(peer,accounts.employee);sql(`INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${identityIds.manager}',id FROM app_role WHERE code='CASHIER'; INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES('${itemId}','صنف اختبار التعارض','00000000-0000-4000-8000-000000000001','PRODUCT','القطعة',115.00,true);`);await login(manager);browser=await chromium.launch({headless:true,executablePath:input.browserExecutable});const capacity=await observe(employee,'GET','/api/v1/uploads/capacity');assert.equal(capacity.status,200);assert.notEqual(capacity.response.level,'BLOCKED');facts.fixtureStorageBudget=record.fixtureStorageBudget;facts.measuredCapacity=capacity.response;facts.database=record.postgresVersion;facts.migrations=46;facts.managers=2;facts.browser=browser.version();facts.productionTouched=false;});
caseTest('stale version rejects customer and commercial overwrites without emitting another event',async facts=>{const old=await create(),win=await edit(peer,old,'تعديل المستخدم الآخر',2);assert.equal(win.status,200);const stale=await edit(employee,old,'نص قديم',3);assert.equal(stale.status,409);assert.match(message(stale.response),/[\u0600-\u06ff]/);const current=await detail(old.id);assert.equal(current.customerName,'تعديل المستخدم الآخر');assert.equal(current.grossTotal,'230.00');assert.equal(current.version,1);assert.equal(persisted(old.id).edit_events,1);facts.stale=stale;facts.current=current;});
caseTest('missing malformed stale preconditions and stale preview cannot commit',async facts=>{const d=await create();facts.responses=[];for(const [headers,status]of [[{},400],[{'If-Match':'bad'},400],[{'If-Match':'"999"'},409]]){const r=await edit(employee,d,'Rejected',2,headers);facts.responses.push(r);assert.equal(r.status,status);}assert.equal((await edit(peer,d,'Winner')).status,200);const b=editBody(d,'stale');const r=await observe(employee,'POST','/api/v1/orders/preview',{orderId:d.id,orderVersion:d.version,pricingMode:'CATALOG',discountPercent:0,items:b.items.map(({note,refreshCatalog,...l})=>l)});assert.equal(r.status,409);assert.equal(persisted(d.id).edit_events,1);facts.preview=r;});
caseTest('two edits truly overlap and exactly one version one event wins',async facts=>{facts.races=[];for(let n=0;n<6;n++){const d=await create();const r=await queued(d.id,[editCommand(employee,d,'First '+n),editCommand(peer,d,'Second '+n)],facts.races);assert.deepEqual(r.map(x=>x.status),[200,409]);const current=await detail(d.id);assert.equal(current.customerName,'First '+n);assert.equal(current.version,1);assert.equal(persisted(d.id).edit_events,1);}});
caseTest('payment queued first prevents stale edit for small and complete installments',async facts=>{facts.races=[];for(const amount of ['1.00','115.00','1.00','115.00']){const d=await create();const r=await queued(d.id,[payCommand(d,amount),editCommand(employee,d,'Forbidden overwrite')],facts.races);assert.deepEqual(r.map(x=>x.status),[200,409]);const current=await detail(d.id);assert.equal(current.customerName,d.customerName);assert.equal(current.status,amount==='1.00'?'PARTIALLY_PAID':'PAID');const row=persisted(d.id);assert.equal(row.payments,1);assert.equal(row.receipts,1);assert.equal(row.edit_events,0);}});
caseTest('edit queued first commits before valid payment with no lost update',async facts=>{facts.races=[];for(const amount of ['1.00','115.00','1.00','115.00']){const d=await create();const r=await queued(d.id,[editCommand(employee,d,'Committed before payment'),payCommand(d,amount)],facts.races);assert.deepEqual(r.map(x=>x.status),[200,200]);const current=await detail(d.id);assert.equal(current.customerName,'Committed before payment');assert.equal(current.status,amount==='1.00'?'PARTIALLY_PAID':'PAID');const row=persisted(d.id);assert.equal(row.payments,1);assert.equal(row.receipts,1);assert.equal(row.edit_events,1);}});
caseTest('funded task linking and stale edit overlap without commercial mutation',async facts=>{facts.races=[];for(const firstTask of [true,false]){const d=await create();assert.equal((await payment(d)).status,200);const b=await taskBody(d);const ops=firstTask?[taskCommand(employee,b),editCommand(peer,d,'Forbidden')]:[editCommand(peer,d,'Forbidden'),taskCommand(employee,b)];const r=await queued(d.id,ops,facts.races);assert.deepEqual(r.map(x=>x.status),firstTask?[201,409]:[409,201]);const current=await detail(d.id);assert.equal(current.customerName,d.customerName);assert.equal(persisted(d.id).claims,1);assert.equal(persisted(d.id).edit_events,0);facts.fundingPrerequisite='V43 requires a recorded installment; funded commercial edits are already locked.';}});
caseTest('payment and task link serialize before and after first installment',async facts=>{facts.races=[];for(const payFirst of [true,false]){const d=await create(),b=await taskBody(d);const r=await queued(d.id,payFirst?[payCommand(d,'1.00'),taskCommand(employee,b)]:[taskCommand(employee,b),payCommand(d,'1.00')],facts.races);assert.deepEqual(r.map(x=>x.status),payFirst?[200,201]:[409,200]);if(!payFirst){assert.equal((await observe(employee,'POST','/api/v1/tasks',b,{'Idempotency-Key':randomUUID()})).status,201);}const row=persisted(d.id);assert.equal(row.payments,1);assert.equal(row.claims,1);assert.equal(row.edit_events,0);}for(const editFirst of [true,false]){const d=await create(),b=await taskBody(d);const operations=editFirst?[editCommand(peer,d,'Triad committed edit'),payCommand(d,'1.00'),taskCommand(employee,b)]:[payCommand(d,'1.00'),taskCommand(employee,b),editCommand(peer,d,'Forbidden triad edit')];const r=await queued(d.id,operations,facts.races);assert.deepEqual(r.map(x=>x.status),editFirst?[200,200,201]:[200,201,409]);const row=persisted(d.id);assert.equal(row.payments,1);assert.equal(row.claims,1);assert.equal(row.edit_events,editFirst?1:0);assert.equal((await detail(d.id)).customerName,editFirst?'Triad committed edit':d.customerName);}});
caseTest('competing real tasks cannot double claim an order line',async facts=>{facts.races=[];for(let n=0;n<3;n++){const d=await create();assert.equal((await payment(d)).status,200);const one=await taskBody(d),two=await taskBody(d,peer);const r=await queued(d.id,[taskCommand(employee,one),taskCommand(peer,two)],facts.races);assert.deepEqual(r.map(x=>x.status),[201,409]);assert.equal(persisted(d.id).claims,1);assert.equal(ec(r[1].response),'TASK_ORDER_ITEM_UNAVAILABLE');}});
async function editor(d){const context=await browser.newContext({ignoreHTTPSErrors:true});const page=await context.newPage();await page.goto(origin);await page.getByLabel('اسم المستخدم').fill(accounts.employee);await page.getByLabel('كلمة المرور',{exact:true}).fill(fixturePassword);await page.getByRole('button',{name:'تسجيل الدخول',exact:true}).click();await page.locator('.topbar__identity strong').waitFor();await page.goto(origin+'/orders/'+d.id+'/edit');const field=page.getByLabel('اسم العميل',{exact:true});await field.waitFor();await page.getByRole('button',{name:'حفظ التعديلات',exact:true}).waitFor();await page.waitForFunction(()=>{const b=[...document.querySelectorAll('button')].find(b=>b.textContent==='حفظ التعديلات');return b&&!b.disabled;});return {context,page,field};}
caseTest('real Arabic stale conflict and explicit reload replace only acknowledged unsaved text',async facts=>{const d=await create('Browser original');const {context,page,field}=await editor(d);const held=[];let block=true;try{await page.route('**/api/v1/orders/'+d.id,async route=>{if(block&&route.request().method()==='GET')held.push(route);else await route.continue();});await field.fill('Browser unsaved draft');assert.equal((await edit(peer,d,'New state from another session')).status,200);const wait=page.waitForResponse(r=>r.request().method()==='PUT'&&r.url().endsWith('/orders/'+d.id));await page.getByRole('button',{name:'حفظ التعديلات',exact:true}).click();const r=await wait;assert.equal(r.status(),409);await page.getByRole('button',{name:'تحميل أحدث نسخة (سيُستبدل النص غير المحفوظ)',exact:true}).waitFor();facts.arabicAlert=await page.locator('.order-editor__error').textContent();assert.match(facts.arabicAlert,/حمّل النسخة الأحدث/);assert.equal(await field.inputValue(),'Browser unsaved draft');block=false;for(const route of held.splice(0))await route.continue();await page.getByRole('button',{name:'تحميل أحدث نسخة (سيُستبدل النص غير المحفوظ)',exact:true}).click();await page.waitForFunction(()=>document.querySelector('input[placeholder="اسم العميل"]')?.value==='New state from another session');assert.equal((await detail(d.id)).customerName,'New state from another session');await field.fill('Explicit new edit after reload');const saved=page.waitForResponse(r=>r.request().method()==='PUT'&&r.url().endsWith('/orders/'+d.id));await page.getByRole('button',{name:'حفظ التعديلات',exact:true}).click();assert.equal((await saved).status(),200);assert.equal((await detail(d.id)).customerName,'Explicit new edit after reload');facts.final=persisted(d.id);await page.screenshot({path:join(root,'arabic-conflict-reloaded.png'),fullPage:true});}finally{block=false;for(const route of held.splice(0))await route.abort();await context.close();}});
caseTest('live event refresh must not pair an old draft with another users new version',async facts=>{const d=await create('Browser original live');const {context,page,field}=await editor(d);try{await field.fill('Unsaved old browser text');const refreshed=page.waitForResponse(async r=>r.request().method()==='GET'&&r.url().endsWith('/orders/'+d.id)&&(await r.json()).version===1,{timeout:35000});assert.equal((await edit(peer,d,'Other session authoritative name',2)).status,200);const r=await refreshed;facts.backgroundRefresh={status:r.status(),version:(await r.json()).version};await pause(1000);facts.draftAfterRefresh=await field.inputValue();facts.beforeSave=persisted(d.id);const disabled=await page.getByRole('button',{name:'حفظ التعديلات',exact:true}).isDisabled();if(!disabled){const submitted=page.waitForResponse(r=>r.request().method()==='PUT'&&r.url().endsWith('/orders/'+d.id));await page.getByRole('button',{name:'حفظ التعديلات',exact:true}).click();const saved=await submitted;facts.submitted={status:saved.status(),ifMatch:saved.request().headers()['if-match'],body:saved.request().postDataJSON()};}facts.afterSave=persisted(d.id);facts.current=await detail(d.id);await page.screenshot({path:join(root,'live-refresh-conflict.png'),fullPage:true});assert.equal(facts.current.customerName,'Other session authoritative name','Background revalidation must not silently promote a stale draft to the newer version');assert.equal(facts.current.grossTotal,'230.00','Background revalidation must preserve the other session commercial edits');}finally{await context.close();}});
caseTest('browser reload exposes payment and linked task locks without overwriting',async facts=>{facts.states=[];for(const [amount,linked] of [['1.00',false],['115.00',false],['1.00',true]]){const d=await create('Lock browser original');const {context,page,field}=await editor(d);try{await field.fill('Uncommitted lock edit');assert.equal((await payment(d,amount)).status,200);if(linked){const b=await taskBody(d);assert.equal((await observe(employee,'POST','/api/v1/tasks',b,{'Idempotency-Key':randomUUID()})).status,201);}if(amount==='1.00'){const stale=page.waitForResponse(r=>r.request().method()==='PUT'&&r.url().endsWith('/orders/'+d.id));await page.getByRole('button',{name:'حفظ التعديلات',exact:true}).click();assert.equal((await stale).status(),409);await page.getByRole('button',{name:'تحميل أحدث نسخة (سيُستبدل النص غير المحفوظ)',exact:true}).click();}await page.waitForFunction(()=>document.querySelector('input[placeholder="اسم العميل"]')?.disabled===true,{},{timeout:35000});const text=await page.locator('.order-editor').textContent();assert.match(text,/[\u0600-\u06ff]/);assert.equal((await detail(d.id)).customerName,'Lock browser original');facts.states.push({amount,linked,refresh:amount==='1.00'?'explicit Arabic conflict/reload':'ORDER_PAID event',visibleLock:text,sql:persisted(d.id)});await page.screenshot({path:join(root,linked?'task-lock.png':amount==='1.00'?'partial-payment-lock.png':'payment-lock.png'),fullPage:true});}finally{await context.close();}}});

after(async()=>{
 const cleanupErrors=[],finalStates=[];if(browser)await browser.close();for(const c of [...new Set([manager,employee,anonymous,...Object.values(clients)])])if(c)await c.dispose();
 
 for(const resource of [...resources].reverse()){
  if(resource.removed)continue;
  try{const o=assertOwned(resource.kind,resource.id);if(resource.kind==='container'){
    finalStates.push({id:o.Id,name:o.Name,image:o.Image,exitCode:o.State.ExitCode,oomKilled:o.State.OOMKilled,status:o.State.Status,error:o.State.Error});
    // Logs exclude fixture credentials. They are retained only after a secret check.
    const raw=docker('owned-container-log',['logs',resource.id]);let sanitized=raw;try{noSecrets(raw);}catch{cleanupErrors.push('log-secret-exposure');for(const value of sensitive)sanitized=sanitized.split(value).join('[REDACTED]');}writeFileSync(join(root,`${o.Name.slice(1)}.log`),sanitized+'\n');docker('remove-owned-container',['rm','-f',resource.id]);
   }else docker('remove-owned-resource',[resource.kind,'rm',resource.id]);
  }catch{cleanupErrors.push(resource.kind+'-owned-removal');}
 }
 // A created network may still be referenced by an earlier container in reverse order;
 // resources were created before their users, so users are removed first.
 const rp=join(root,'private-secrets/restic-password');if(existsSync(rp))unlinkSync(rp);
 for(const name of ['db.env','app.env','probe.env']){const p=join(root,'private-secrets',name);if(existsSync(p))unlinkSync(p);}
 for(const name of ['privkey.pem','fullchain.pem']){const p=join(root,'private-secrets/tls',name);if(existsSync(p))unlinkSync(p);}
 record.syntheticCredentialAndTlsFilesRemoved=!['db.env','app.env','probe.env','tls/privkey.pem','tls/fullchain.pem'].some(n=>existsSync(join(root,'private-secrets',n)));
 try{const remaining=docker('remaining-owned-containers',['ps','-aq','--filter',`label=${label}=${runId}`]);assert.equal(remaining,'');for(const kind of ['network','volume'])assert.equal(docker(`remaining-owned-${kind}`,[kind,'ls','-q','--filter',`label=${label}=${runId}`]),'');stopped=true;}catch{cleanupErrors.push('remaining-owned-resources');}
 record.ownedResourcesRemoved=stopped&&cleanupErrors.length===0;record.cleanupErrors=cleanupErrors;record.containerStatesBeforeRemoval=finalStates;writeFileSync(join(root,'order-conflict-samples.json'),JSON.stringify(samples,null,2)+'\n');
 if(existing){const now=snapshot();record.existingResourcesUnchanged=JSON.stringify(existing)===JSON.stringify(now);writeFileSync(join(root,'existing-after.json'),JSON.stringify(now,null,2));}else record.existingResourcesUnchanged=false;
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===12&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
