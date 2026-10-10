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
const root=resolve(process.env.ROWAD_SSE_TRANSPORT_ROOT??'');
const runId=process.env.ROWAD_SSE_TRANSPORT_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/sse-transport',runId));
assert.equal(readFileSync(join(root,'ROWAD_SSE_TRANSPORT.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const {chromium}=await import(pathToFileURL(join(root,'source/tests/e2e/node_modules/playwright/index.mjs')).href);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s107-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:107,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:true,fixtureStorageBudget:{hostReserveBytes:1073741824,backupForecastBytes:1073741824,productionDefaultsUnchanged:true},syntheticArtworkOnly:true};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress;
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s107_${runId.slice(0,12)}_manager`,other:`s107_${runId.slice(0,12)}_manager_b`,employee:`s107_${runId.slice(0,12)}_employee`,cashier:`s107_${runId.slice(0,12)}_cashier`};
const fixturePassword='Rowad-Test-2026!';sensitive.add(fixturePassword);
const passwordHash='$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC';
const identityIds={manager:randomUUID(),other:randomUUID(),employee:randomUUID(),cashier:randomUUID()};
function save(){writeFileSync(join(root,'proxy-result.json'),JSON.stringify({...record,commands,requests,cases,passingCases:cases.filter(x=>x.state==='PASS').length,failingCases:cases.filter(x=>x.state==='FAIL').length},null,2)+'\n');}
function docker(name,args,stdin,expected=0){
 const entry={name,command:['docker.exe',...args],startedAtUtc:new Date().toISOString(),expectedExit:expected};commands.push(entry);
 const child=spawnSync('docker.exe',args,{encoding:'utf8',input:stdin,timeout:180000,windowsHide:true,maxBuffer:32*1024*1024,stdio:['pipe','pipe','pipe']});entry.exitCode=child.status;
 let out=child.stdout??'';if(name==='owned-container-log'||name.endsWith('-version'))out+=child.stderr??'';
 if(child.error||child.status!==expected){entry.state='FAIL';const diagnostic=(child.stdout??'')+(child.stderr??'');noSecrets(diagnostic);const path=join(root,`native-failure-${commands.length}.log`);writeFileSync(path,diagnostic);entry.diagnosticPath=path;entry.diagnosticSha256=sha(diagnostic);save();throw new Error(`Native Docker command failed: ${name}; exit ${child.status}`);}
 entry.completedAtUtc=new Date().toISOString();entry.state=entry.exitCode===expected?'PASS':'FAIL';save();assert.equal(entry.exitCode,expected,`Native exit: ${name}`);return out.trim();
}
function inspect(kind,id){if(kind!=='container')return parseDocker(docker(`inspect-${kind}`,[kind,'inspect',id]));
 const fmt='{"Id":{{json .Id}},"Name":{{json .Name}},"Image":{{json .Image}},"State":{{json .State}},"Config":{"Labels":{{json .Config.Labels}}},"HostConfig":{"PortBindings":{{json .HostConfig.PortBindings}}},"NetworkSettings":{"Ports":{{json .NetworkSettings.Ports}}}}';
 return JSON.parse(docker('inspect-owned-container',['inspect','--format',fmt,id]));}
function parseDocker(raw){const values=JSON.parse(raw);assert.equal(values.length,1);return values[0];}
function assertOwned(kind,id,expectedRun=runId){
 const o=inspect(kind,id);const labels=kind==='container'?o.Config.Labels:o.Labels;
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'sse-transport-107','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=sse-transport-107`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);if(!ids.length)return [];
 const fmt='{"id":{{json .Id}},"image":{{json .Image}},"running":{{json .State.Running}},"started":{{json .State.StartedAt}}}';
 return docker('existing-container-minimal-state',['inspect','--format',fmt,...ids]).split(/\r?\n/).map(s=>JSON.parse(s)).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_SSE_TRANSPORT.marker']),runId);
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
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_SSE_TRANSPORT.marker'],runId+'\n');
 const migrate=randomBytes(32).toString('hex'),runtime=randomBytes(32).toString('hex');sensitive.add(migrate);sensitive.add(runtime);
 sql(`CREATE ROLE rowad_migrator LOGIN PASSWORD '${migrate}'; CREATE ROLE rowad_runtime LOGIN PASSWORD '${runtime}'; ALTER SCHEMA public OWNER TO rowad_migrator; GRANT CONNECT ON DATABASE rowad TO rowad_migrator,rowad_runtime;`);
 const appEnv=join(root,'private-secrets/app.env');writeFileSync(appEnv,`SPRING_PROFILES_ACTIVE=prod\nSERVER_FORWARD_HEADERS_STRATEGY=framework\nROWAD_DB_URL=jdbc:postgresql://db:5432/rowad\nROWAD_DB_MIGRATION_USER=rowad_migrator\nROWAD_DB_MIGRATION_PASSWORD=${migrate}\nROWAD_DB_RUNTIME_USER=rowad_runtime\nROWAD_DB_RUNTIME_PASSWORD=${runtime}\nSERVER_SERVLET_SESSION_COOKIE_SECURE=true\nROWAD_LOG_DIR=/var/log/rowad\nROWAD_STORAGE_HOST_RESERVE_BYTES=1073741824\nROWAD_STORAGE_BACKUP_FORECAST_BYTES=1073741824\nROWAD_BRAND_APPROVAL_MANIFEST=/opt/rowad/test-art/approved.txt\nROWAD_MAINTENANCE_CONTROL_TOKEN=${maintenanceKey}\n`);
 const uploads=join(root,'storage/uploads'),reports=join(root,'storage/reports-temp'),logs=join(root,'storage/logs');mkdirSync(join(uploads,'multipart-temp'),{recursive:true});mkdirSync(reports,{recursive:true});mkdirSync(logs,{recursive:true});
 app=container('app',['--init','--network',database,'--user','10001:10001','--read-only','--memory','1792m','--pids-limit','256','--cap-drop','ALL','--security-opt','no-new-privileges:true','--env-file',appEnv,'--tmpfs','/tmp:rw,nosuid,nodev,size=256m,uid=10001,gid=10001','--mount',`type=bind,src=${join(root,'synthetic-art')},dst=/opt/rowad/test-art,readonly`,'--mount',`type=bind,src=${uploads},dst=/var/lib/rowad/uploads`,'--mount',`type=bind,src=${reports},dst=/var/lib/rowad/reports-temp`,'--mount',`type=bind,src=${logs},dst=/var/log/rowad`,input.images.find(x=>x.name==='app').id]);
 assertOwned('container',app);docker('attach-private-application-network',['network','connect','--alias','app',application,app]);start(app);
 let migrated=false;for(let n=0;n<120;n++){const count=sql("SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name='complaint';");if(count==='1'){const h=sql("SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL;");if(h===expectedMigrationVersion){migrated=true;break;}}await new Promise(r=>setTimeout(r,1000));}assert.ok(migrated,'Complete current migration chain migration chain');
 assert.equal(sql('SELECT count(*) FROM app_user;'),'0','No development identities on fresh production profile');
 let seed='BEGIN;';for(const [kind,id] of Object.entries(identityIds)){const name=accounts[kind];seed+=`INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES('${id}','${name}','${name}','Isolated ${kind}','${passwordHash}',false); INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${id}',id FROM app_role WHERE code='${kind==='employee'?'EMPLOYEE':kind==='cashier'?'CASHIER':'SYSTEM_MANAGER'}';`; }seed+='COMMIT;';sql(seed);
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



let manager,employee,anonymous;const clients={},samples=[],traffic=[],notices=[];let item,order,clientA,clientB,clientC,chooser;
const category='00000000-0000-4000-8000-000000000001',pause=ms=>new Promise(r=>setTimeout(r,ms));
const match=d=>({'If-Match':JSON.stringify(String(d.version))});
async function observe(c,method,path,data,headers={}){
 const r=await fetch(c,method,path,{data,headers:{...(method==='GET'?{}:{'X-CSRF-TOKEN':await token(c)}),...headers}});const response=await r.json();
 const value={method,path,status:r.status(),response};samples.push(value);return value;
}
async function get(c,path){const r=await observe(c,'GET',path);assert.equal(r.status,200);return r.response;}
async function until(fn,timeout=25000){const end=Date.now()+timeout;while(Date.now()<end){const value=await fn();if(value)return value;await pause(100);}assert.fail('Timed out waiting for an observed production response');}
function persist(){writeFileSync(join(root,'freshness-http.json'),JSON.stringify(traffic,null,2)+'\n');writeFileSync(join(root,'freshness-sse.json'),JSON.stringify(notices,null,2)+'\n');save();}
function events(){assert.match(order.id,/^[a-f0-9-]{36}$/);return JSON.parse(sql(`SELECT coalesce(json_agg(e ORDER BY event_id),'[]'::json) FROM (SELECT event_id,event_type,entity_id,entity_version,owner_user_id,recipient_scope FROM domain_event WHERE entity_id='${order.id}') e;`));}
async function browserClient(name,username){
 const context=await browser.newContext({ignoreHTTPSErrors:true,locale:'ar-SA',timezoneId:'Asia/Riyadh'}),page=await context.newPage();page.setDefaultTimeout(25000);
 await context.addInitScript(() => {
 window.sseAudioCalls=[];
 window.Audio=class { constructor(src){this.src=src;this.preload='';this.currentTime=0;} pause(){} async play(){window.sseAudioCalls.push(this.src);} };
});
 const cdp=await context.newCDPSession(page);
 page.on('request',r=>{const u=new URL(r.url());if(u.pathname==='/api/v1/events')streamRequests.push({client:name,at:Date.now(),query:u.search});});await cdp.send('Network.enable');
 cdp.on('Network.eventSourceMessageReceived',event=>{let data;try{data=JSON.parse(event.data);}catch{data={text:event.data};}notices.push({client:name,observedAtMs:Date.now(),type:event.eventName,lastEventId:event.eventId,data});persist();});
 page.on('response',async response=>{try{const url=new URL(response.url());if(url.pathname==='/api/v1/orders'||url.pathname===`/api/v1/orders/${order.id}`||url.pathname===`/api/v1/orders/${order.id}/payment`){
 const entry={client:name,observedAtMs:Date.now(),method:response.request().method(),path:url.pathname,query:url.search,status:response.status(),data:await response.json()};
 if(entry.method==='POST'){entry.body=response.request().postDataJSON();entry.idempotencyKey=response.request().headers()['idempotency-key'];}
 traffic.push(entry);persist();}}catch{}});
 await page.goto(origin);await page.getByLabel('اسم المستخدم').fill(username);await page.getByLabel('كلمة المرور',{exact:true}).fill(fixturePassword);await page.getByRole('button',{name:'تسجيل الدخول',exact:true}).click();await page.locator('.topbar__identity strong').waitFor();
 await until(()=>notices.find(e=>e.client===name&&e.type==='ready'));
 return {context,page,cdp};
}
function tracking(){return traffic.filter(r=>r.client==='observer'&&r.method==='GET'&&r.path==='/api/v1/orders'&&r.query.includes('PARTIALLY_PAID'));}
async function balance(page,paid,remaining){
 const section=page.locator('#order-payment-action');await until(async()=>{
 const data=await section.locator('.order-payment__summary .formatted-amount bdi').allTextContents();
 return data.length===3&&data[1].replaceAll(',','').trim()===paid&&data[2].replaceAll(',','').trim()===remaining;
 });return await section.innerText();
}
async function card(paid,remaining){await until(async()=>{
 const card=clientB.page.locator('.payment-tracking__card');if(await card.count()!==1)return false;
 const amounts=await card.locator('.payment-tracking__amounts .formatted-amount bdi').allTextContents();
 return amounts.length===3&&amounts[1].replaceAll(',','').trim()===paid&&amounts[2].replaceAll(',','').trim()===remaining;
 });}
async function baselinePoll(){
 const count=tracking().length;await clientB.page.getByRole('button',{name:'تحديث القائمة',exact:true}).click();
 const result=await until(()=>tracking().slice(count).find(r=>r.status===200));await pause(150);return result;
}
async function submit(amount, client=clientA){
 const start=Date.now(),count=traffic.length;await client.page.getByLabel('المبلغ المستلم الآن (ر.س)',{exact:true}).fill(amount);
 await client.page.getByRole('button',{name:'تسجيل الدفعة',exact:true}).click();await client.page.getByRole('button',{name:'نعم، سجل الدفعة',exact:true}).click();
 const response=await until(()=>traffic.slice(count).find(r=>r.client===(client===clientA?'initiator':'observer')&&r.method==='POST'&&r.path.endsWith('/payment')));
 assert.equal(response.status,200);assert.equal(response.data.orderId,order.id);return {start,response};
}
async function partial(amount,paid,remaining,oldPaid,facts){
 const baseline=await baselinePoll(),before=events(),noticeStart=notices.length,fetchStart=tracking().length;
 assert.equal(await clientB.page.evaluate(()=>document.visibilityState),'visible');
 const sent=await submit(amount);assert.equal(sent.response.data.orderStatus,'PARTIALLY_PAID');assert.equal(sent.response.data.totalPaid,paid);assert.equal(sent.response.data.remainingBalance,remaining);
 facts.initiatingResponse={status:sent.response.status,...sent.response.data};facts.initiatingUi=await balance(clientA.page,paid,remaining);
 // Stable connected streams, no synthetic event/timer/route mock and real wall clock.
 await pause(2400);assert.deepEqual(events(),before,'No domain event at all for a non-final installment');
 assert.equal(notices.slice(noticeStart).filter(e=>e.data?.entityId===order.id).length,0);
 assert.equal(tracking().length,fetchStart,'No remote refetch after a partial-payment event: none exists');
 if(oldPaid===null)assert.equal(await clientB.page.locator('.payment-tracking__card').count(),0);else await card(oldPaid,oldPaid==='15.00'?'100.00':'90.00');
 facts.observerStillStaleAfterMs=Date.now()-sent.response.observedAtMs;
 const next=await until(()=>tracking().slice(fetchStart).find(r=>r.data.items?.some(o=>o.id===order.id&&o.paidTotal===paid)),22000);
 await card(paid,remaining);const interval=next.observedAtMs-baseline.observedAtMs;
 assert.ok(interval>=14000&&interval<=20000,'Real foreground polling interval near configured15seconds, with explicit scheduling/HTTP tolerance');
 assert.deepEqual(events(),before);assert.equal(notices.slice(noticeStart).filter(e=>e.type==='ready').length,0,'No reconnect-triggered reconciliation masquerades as polling');
 assert.equal(notices.slice(noticeStart).filter(e=>e.data?.entityId===order.id).length,0);
 facts.poll={baselineAtMs:baseline.observedAtMs,responseAtMs:next.observedAtMs,intervalMs:interval,afterPaymentMs:next.observedAtMs-sent.response.observedAtMs,request:next.query,paidTotal:paid,remainingBalance:remaining};
 facts.domainEventsBefore=before;facts.domainEventsAfter=events();
 const filename=join(root,`observer-paid-${paid}.png`);await clientB.page.screenshot({path:filename,fullPage:true});facts.screenshot=filename;persist();
}


const sessions=()=>[['cashier',clientA],['designer',clientC],['manager',clientB]];
const streamRequests=[];let paidEventId,refundEventId;
async function details(client,paid,remaining){await until(async()=>{const values=await client.page.locator('.order-detail__facts > div').filter({has:client.page.locator('dt',{hasText:/^(المدفوع|المتبقي)$/})}).locator('.formatted-amount bdi').allTextContents();return values.length===2&&values[0]===paid&&values[1]===remaining;});}
async function restartApp(){assertOwned('container',app);docker('stop-owned-app-for-real-stream-reconnect',['stop','--time','15',app]);start(app);const probe=await api();try{await until(async()=>{try{return (await probe.get('/api/v1/auth/csrf')).status()===200;}catch{return false;}},90000);}finally{await probe.dispose();}}
async function startProbe(client){
 await client.page.evaluate(()=>{
  window.sseWire?.abort.abort();const abort=new AbortController();const state=window.sseWire={abort,started:Date.now(),chunks:[],ended:false};
  void(async()=>{try{const r=await fetch('/api/v1/events',{signal:abort.signal});state.status=r.status;state.headers=Object.fromEntries(r.headers);const reader=r.body.getReader();let bytes=0;while(true){const n=await reader.read();if(n.done){state.ended=true;state.endedAt=Date.now();break;}const text=new TextDecoder().decode(n.value);bytes+=n.value.length;if(bytes>1048576)throw Error('Probe capture bound');state.chunks.push({at:Date.now(),text});}}catch(e){state.error=e.name;state.ended=true;state.endedAt=Date.now();}})();
 });
 await until(()=>client.page.evaluate(()=>window.sseWire.chunks.some(c=>c.text.includes('event:ready'))));
}
async function probe(client){return client.page.evaluate(()=>{const {abort,...data}=window.sseWire;return data;});}
async function readReplay(client,path,headers={},expectedId=null){return client.page.evaluate(async({path,headers,expectedId})=>{
 const abort=new AbortController(),timer=setTimeout(()=>abort.abort(),2500);const result={path,status:null,headers:{},body:''};
 try{const r=await fetch(path,{headers,signal:abort.signal});result.status=r.status;result.headers=Object.fromEntries(r.headers);if(r.status!==200){result.body=await r.text();return result;}const reader=r.body.getReader();while(true){const n=await reader.read();if(n.done)break;result.body+=new TextDecoder().decode(n.value);if(expectedId!==null&&result.body.includes(`"eventId":${expectedId}`))break;}}catch(e){result.endedBy=e.name;}finally{clearTimeout(timer);abort.abort();}return result;
 },{path,headers,expectedId});}
function changes(body){return body.split(/\r?\n\r?\n/).filter(b=>b.includes('event:change')).map(b=>JSON.parse(b.split(/\r?\n/).filter(l=>l.startsWith('data:')).map(l=>l.slice(5)).join('\n')));}
async function cursor(client,value){await client.page.evaluate(({id,value})=>sessionStorage.setItem(`rowad.events.lastSeen.${id}`,String(value)),{id:identityIds[client===clientA?'cashier':client===clientC?'employee':'manager'],value});}
async function currentCursor(client){return client.page.evaluate(id=>sessionStorage.getItem(`rowad.events.lastSeen.${id}`),identityIds[client===clientA?'cashier':client===clientC?'employee':'manager']);}
async function sounds(client){return client.page.evaluate(()=>window.sseAudioCalls.length);}
async function capture(client,name,facts){const path=join(root,name+'.png');await client.page.screenshot({path,fullPage:true});facts.screenshots??=[];facts.screenshots.push(path);}

caseTest('fresh candidate independent cashier designer and protected manager browsers use current grants',async facts=>{
 manager=await api();employee=await api();clients.cashier=await api();await login(manager);await login(employee,accounts.employee);await login(clients.cashier,accounts.cashier);clients.other=await api();await login(clients.other,accounts.other);
 const cashier=await get(clients.cashier,'/api/v1/auth/me');assert.ok(cashier.permissions.includes('payments.confirm'));assert.ok(cashier.permissions.includes('orders.read.all'));assert.equal(cashier.protectedManager,false);
 const made=await observe(manager,'POST','/api/v1/admin/catalog/items',{nameAr:'صنف اصطناعي للتحقق من حداثة السداد',categoryId:category,kind:'PRODUCT',unit:'القطعة',grossPrice:'115.00',active:true});assert.equal(made.status,201);item=made.response;
 const company=await get(manager,'/api/v1/admin/company');assert.equal((await observe(manager,'PUT','/api/v1/admin/company',{legalName:'شركة اصطناعية لاختبار حداثة السداد',commercialRegistration:'1010101010',vatRegistration:'310000000000003',address:'عنوان اصطناعي للاختبار فقط',phone:'0511111111',email:'freshness105@example.invalid',website:'https://freshness105.example.invalid'},match(company))).status,200);
 const current=await get(manager,'/api/v1/admin/company');status(await fetch(manager,'POST','/api/v1/admin/brand-assets?variant=FULL_COLOR&filename=freshness-fixture.png',{raw:readFileSync(join(root,'synthetic-art/a.png')),headers:{'X-CSRF-TOKEN':await token(manager),'Content-Type':'image/png',...match(current)}}),201);
 const created=await observe(employee,'POST','/api/v1/orders',{customerName:'عميل اصطناعي لاختبار حداثة الدفعات',customerPhone:'0512345678',billingType:'CUSTOMER',pricingMode:'MANUAL',discountPercent:0,items:[{catalogItemId:item.id,catalogVersion:item.version,quantity:'1.000',unitPriceGross:'115.00'}]},{'Idempotency-Key':randomUUID()});assert.equal(created.status,201);order=created.response;assert.equal(order.grossTotal,'115.00');assert.equal(order.status,'PENDING_PAYMENT');

 browser=await chromium.launch({headless:true,executablePath:input.browserExecutable});clientA=await browserClient('cashier',accounts.cashier);clientB=await browserClient('manager',accounts.manager);clientC=await browserClient('designer',accounts.employee);
 for(const [name,client]of sessions()){
  await client.page.getByRole('link',{name:'حسابي',exact:true}).click();await client.page.getByRole('button',{name:'تفعيل التنبيهات الصوتية',exact:true}).click();
  if(name!=='designer')await client.page.getByRole('checkbox',{name:'صوت لتغيّر السداد أو الاسترداد في الطلب المفتوح فقط'}).check();
  await client.page.locator('a[href="/orders"]').first().click();await client.page.locator(`a[href='/orders/${order.id}']`).first().click();await details(client,'0.00','115.00');
 }
 const creator=await get(employee,'/api/v1/auth/me'),boss=await get(manager,'/api/v1/auth/me');assert.ok(creator.permissions.includes('orders.read.own'));assert.ok(!creator.permissions.includes('orders.read.all'));assert.ok(boss.protectedManager);assert.ok(!boss.permissions.includes('payments.confirm'));
 facts.sessions={cashier:{id:identityIds.cashier,protectedManager:false},designer:{id:identityIds.employee,implementedRole:'EMPLOYEE',scope:'own'},manager:{id:identityIds.manager,protectedManager:true,scope:'all'}};facts.browser=browser.version();facts.migrations=46;facts.syntheticAudioSpyNotSpeakerTest=true;
});
caseTest('unbuffered HTTPS streams expose exact headers and flush ready frames immediately',async facts=>{
 const config=docker('effective-nginx-sse-config',['exec',web,'nginx','-T']);writeFileSync(join(root,'effective-nginx.txt'),config);assert.match(config,/proxy_buffering off/);assert.match(config,/proxy_read_timeout 90s/);assert.match(config,/proxy_send_timeout 90s/);assert.match(config,/proxy_connect_timeout 5s/);
 facts.probes=[];for(const[name,client]of sessions()){await startProbe(client);const p=await probe(client);assert.equal(p.status,200);assert.match(p.headers['content-type'],/^text\/event-stream/);assert.match(p.headers['cache-control'],/no-store/);assert.equal(p.headers['x-accel-buffering'],'no');assert.ok(!p.headers['content-encoding']);assert.ok(p.chunks[0].at-p.started<2000);facts.probes.push({client:name,...p});}
});
caseTest('normal ORDER_PAID SSE updates all three permitted browsers with hint-only data and no duplicate command',async facts=>{
 const start=notices.length;const sent=await observe(clients.cashier,'POST',`/api/v1/orders/${order.id}/payment`,undefined,{'Idempotency-Key':randomUUID()});const ack=Date.now();assert.equal(sent.status,200);
 facts.delivery=[];for(const[name,client]of sessions()){const e=await until(()=>notices.slice(start).find(e=>e.client===name&&e.type==='change'&&e.data?.type==='ORDER_PAID'&&e.data.entityId===order.id));assert.deepEqual(Object.keys(e.data).sort(),['entityId','entityVersion','eventId','type']);await details(client,'115.00','0.00');facts.delivery.push({client:name,afterAcknowledgementMs:e.observedAtMs-ack,notice:e.data});}
 await until(async()=>await sounds(clientA)===2&&await sounds(clientB)===2);assert.equal(await sounds(clientC),1);paidEventId=facts.delivery[0].notice.eventId;assert.ok(facts.delivery.every(e=>e.afterAcknowledgementMs<2000),'Normal emitted-event delivery target under2seconds');assert.equal(sql(`SELECT count(*) FROM order_payment WHERE order_id='${order.id}'`),'1');facts.noCommercialAmountsInHint=true;facts.payment=sent.response;facts.sounds={cashier:await sounds(clientA),designer:await sounds(clientC),manager:await sounds(clientB)};
});
caseTest('real twenty-second heartbeat comments keep all three unbuffered streams open beyond ninety seconds',async facts=>{
 const started=(await probe(clientA)).started;await until(()=>Date.now()-started>=95000,100000);facts.streams=[];
 for(const[name,client]of sessions()){const p=await probe(client),beats=p.chunks.filter(c=>c.text.includes(':heartbeat'));assert.equal(p.ended,false);assert.ok(beats.length>=4);const intervals=beats.slice(1).map((b,i)=>b.at-beats[i].at);assert.ok(intervals.every(ms=>ms>=18000&&ms<=25000));assert.ok(p.chunks.map(c=>c.text).join('').includes('event:change'));facts.streams.push({client:name,openForMs:Date.now()-p.started,heartbeatCount:beats.length,intervalsMs:intervals,chunks:p.chunks});}
 facts.healthyStreamOutlivesReadTimeout=true;
});
caseTest('Last-Event-ID and after replay exactly scoped retained hints while invalid cursors reject safely',async facts=>{
 facts.replays=[];for(const[name,client]of sessions()){
  for(const mode of ['header','query','header-precedence']){const path=mode==='query'?`/api/v1/events?after=${paidEventId-1}`:mode==='header-precedence'?'/api/v1/events?after=invalid':'/api/v1/events';const r=await readReplay(client,path,mode==='query'?{}:{'Last-Event-ID':String(paidEventId-1)},paidEventId);assert.equal(r.status,200);const c=changes(r.body);assert.equal(c.length,1);assert.equal(c[0].eventId,paidEventId);assert.equal(c[0].entityId,order.id);assert.deepEqual(Object.keys(c[0]).sort(),['entityId','entityVersion','eventId','type']);facts.replays.push({client:name,mode,...r});}
  const none=await readReplay(client,`/api/v1/events?after=${paidEventId}`);assert.equal(changes(none.body).length,0);
 }
 facts.invalid=[];for(const bad of ['-1','bad','9223372036854775808',String(paidEventId+1000000)]){const r=await readReplay(clientA,`/api/v1/events?after=${bad}`);assert.equal(r.status,400);assert.equal(JSON.parse(r.body).code,'EVENT_CURSOR_INVALID');facts.invalid.push(r);}
});
caseTest('real upstream reconnect replays deliberately older cursors without duplicate sounds or business records',async facts=>{
 const initialSounds=await Promise.all(sessions().map(([,c])=>sounds(c)));for(const[,client]of sessions())await cursor(client,paidEventId-1);const start=notices.length;await restartApp();
 facts.replayed=[];for(const[name,client]of sessions()){const ready=await until(()=>notices.slice(start).find(e=>e.client===name&&e.type==='ready'),45000);const e=await until(()=>notices.slice(start).find(e=>e.client===name&&e.type==='change'&&e.data.eventId===paidEventId));assert.ok(e.data.eventId<=ready.data.highWater);await details(client,'115.00','0.00');assert.equal(Number(await currentCursor(client)),paidEventId);facts.replayed.push({client:name,ready:ready.data,notice:e.data});}
 assert.deepEqual(await Promise.all(sessions().map(([,c])=>sounds(c))),initialSounds);assert.equal(sql(`SELECT count(*) FROM order_payment WHERE order_id='${order.id}'`),'1');assert.equal(sql(`SELECT count(*) FROM receipt WHERE order_id='${order.id}'`),'1');facts.duplicateReplaySoundSuppressed=true;facts.atLeastOnceHintsNotExactlyOnceTransport=true;facts.requests=streamRequests;
});
caseTest('repeated stream failures fall back to scoped background reads and reconcile a missed refund',async facts=>{
 const starts={};for(const[name,client]of sessions()){await client.page.route('**/api/v1/events*',r=>r.abort('failed'));await client.page.reload();await details(client,'115.00','0.00');await until(async()=>await client.page.locator('.event-connection').innerText().then(t=>t.includes('١٥ ثانية')),25000);starts[name]=traffic.length;}
 const noticeStart=notices.length,at=Date.now();const refund=await observe(manager,'POST',`/api/v1/orders/${order.id}/refund`,{note:'استرداد اصطناعي للتحقق من البث الاحتياطي'},{'Idempotency-Key':randomUUID()});assert.equal(refund.status,200);
 facts.reads=[];for(const[name,client]of sessions()){await until(async()=>await client.page.locator('.order-detail__hero-meta').innerText().then(t=>t.includes('مسترد')),22000);await details(client,'115.00','0.00');const reads=traffic.slice(starts[name]).filter(r=>r.client===name&&r.method==='GET');assert.ok(reads.length);facts.reads.push({client:name,afterRefundMs:Date.now()-at,reads});assert.equal(await sounds(client),0);}
 assert.equal(notices.slice(noticeStart).filter(e=>e.type==='change').length,0);refundEventId=Number(sql(`SELECT event_id FROM domain_event WHERE entity_id='${order.id}' AND event_type='ORDER_REFUNDED'`));facts.refundEventId=refundEventId;facts.noMutationReplayFromPolling=true;
});
caseTest('SSE recovery replays the missed refund then stops fallback detail polling in every session',async facts=>{
 const start=notices.length;for(const[,client]of sessions())await client.page.unroute('**/api/v1/events*');
 for(const[name,client]of sessions()){await until(()=>notices.slice(start).find(e=>e.client===name&&e.type==='ready'),30000);await until(()=>notices.slice(start).find(e=>e.client===name&&e.type==='change'&&e.data.eventId===refundEventId));assert.equal(await sounds(client),0);}
 await pause(2000);const before=traffic.length;await pause(16500);assert.equal(traffic.slice(before).filter(r=>r.method==='GET'&&r.path===`/api/v1/orders/${order.id}`).length,0);facts.noFallbackReadsForMs=16500;facts.cursor=await Promise.all(sessions().map(async([name,c])=>({client:name,cursor:await currentCursor(c)})));await capture(clientA,'cashier-after-replay',facts);await capture(clientC,'designer-after-replay',facts);await capture(clientB,'manager-after-replay',facts);
});
caseTest('real silent upstream reaches the ninety-second proxy read timeout and all browser sessions recover',async facts=>{
 for(const[,client]of sessions())await startProbe(client);await until(async()=>(await probe(clientA)).chunks.some(c=>c.text.includes(':heartbeat')),25000);
 const before=await Promise.all(sessions().map(async([name,c])=>({client:name,...await probe(c)})));assertOwned('container',app);docker('pause-only-owned-upstream',['pause',app]);record.ownedAppPaused=true;save();
 try{await until(async()=>(await Promise.all(sessions().map(([,c])=>probe(c)))).every(p=>p.ended),110000);facts.timeouts=[];for(let i=0;i<sessions().length;i++){const[name,c]=sessions()[i],p=await probe(c),last=p.chunks.at(-1).at,elapsed=p.endedAt-last;assert.ok(elapsed>=85000&&elapsed<=105000);facts.timeouts.push({client:name,elapsedSinceLastBytesMs:elapsed,probe:p});}}finally{assertOwned('container',app);docker('unpause-only-owned-upstream',['unpause',app]);record.ownedAppPaused=false;save();}
 const start=notices.length;for(const[name,c]of sessions()){await until(()=>notices.slice(start).find(e=>e.client===name&&e.type==='ready'),45000);await details(c,'115.00','0.00');}facts.appOnlyFaultInjection=true;facts.connectAndSendTimeouts='CONFIGURATION_VERIFIED; separate blocked connect/slow-reader paths NOT RUN';
});
caseTest('retention-expired cursors trigger real replay-gap reconciliation and subsequent normal live delivery',async facts=>{
 const high=Number(sql('SELECT max(event_id) FROM domain_event'));assert.ok(high>=refundEventId);facts.retentionFaultInjection={scope:'owned synthetic PostgreSQL only',deletedThrough:high,actualSevenDayScheduledRetention:'NOT RUN in this browser test'};
 sql(`BEGIN;DELETE FROM domain_event WHERE event_id<=${high};UPDATE event_retention_state SET deleted_through_event_id=GREATEST(deleted_through_event_id,${high}),updated_at=clock_timestamp() WHERE singleton_id=1;COMMIT;`);
 const start=notices.length;for(const[,c]of sessions()){await cursor(c,0);await c.page.reload();}
 facts.gaps=[];for(const[name,c]of sessions()){const gap=await until(()=>notices.slice(start).find(e=>e.client===name&&e.type==='replay-gap'));assert.equal(gap.data.reason,'RETENTION_EXPIRED');assert.equal(gap.data.resumeAfter,high);await until(async()=>Number(await currentCursor(c))>=high);await details(c,'115.00','0.00');facts.gaps.push({client:name,gap:gap.data,cursor:await currentCursor(c)});}
 const made=await observe(employee,'POST','/api/v1/orders',{customerName:'عميل اصطناعي بعد فجوة البث',customerPhone:'0512345678',billingType:'CUSTOMER',pricingMode:'MANUAL',discountPercent:0,items:[{catalogItemId:item.id,catalogVersion:item.version,quantity:'1.000',unitPriceGross:'115.00'}]},{'Idempotency-Key':randomUUID()});assert.equal(made.status,201);order=made.response;
 for(const[,c]of sessions()){await c.page.goto(origin+`/orders/${order.id}`);await details(c,'0.00','115.00');}await pause(1000);const liveStart=notices.length;const payment=await observe(clients.cashier,'POST',`/api/v1/orders/${order.id}/payment`,undefined,{'Idempotency-Key':randomUUID()});assert.equal(payment.status,200);
 for(const[name,c]of sessions()){const e=await until(()=>notices.slice(liveStart).find(e=>e.client===name&&e.type==='change'&&e.data.entityId===order.id&&e.data.type==='ORDER_PAID'));assert.ok(e.data.eventId>high);await details(c,'115.00','0.00');}assert.equal(sql('SELECT count(*) FROM order_payment'),'2');assert.equal(sql('SELECT count(*) FROM order_refund'),'1');facts.postGapLiveOrder=order.id;facts.noLostOrDuplicatedFinancialRecords=true;persist();
});
after(async()=>{
 const cleanupErrors=[],finalStates=[];if(record.ownedAppPaused){assertOwned('container',app);docker('cleanup-unpause-owned-app',['unpause',app]);record.ownedAppPaused=false;}if(browser)await browser.close();for(const c of [...new Set([manager,employee,anonymous,...Object.values(clients)])])if(c)await c.dispose();
 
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
 record.ownedResourcesRemoved=stopped&&cleanupErrors.length===0;record.cleanupErrors=cleanupErrors;record.containerStatesBeforeRemoval=finalStates;writeFileSync(join(root,'freshness-command-samples.json'),JSON.stringify(samples,null,2)+'\n');
 if(existing){const now=snapshot();record.existingResourcesUnchanged=JSON.stringify(existing)===JSON.stringify(now);writeFileSync(join(root,'existing-after.json'),JSON.stringify(now,null,2));}else record.existingResourcesUnchanged=false;
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===10&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
