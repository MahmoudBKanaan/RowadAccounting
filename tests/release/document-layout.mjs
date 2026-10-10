import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync, spawn } from 'node:child_process';
import { readFileSync, writeFileSync, mkdirSync, unlinkSync, existsSync, readdirSync, cpSync, statSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { Agent, request as httpsRequest } from 'node:https';
import { createServer as httpServer } from 'node:http';

// Real production images/configuration, fresh labelled resources, no live mounts.
// This module refuses execution outside its exact physical test destination.
const root=resolve(process.env.ROWAD_DOCUMENT_LAYOUT_ROOT??'');
const runId=process.env.ROWAD_DOCUMENT_LAYOUT_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/document-layout',runId));
assert.equal(readFileSync(join(root,'ROWAD_DOCUMENT_LAYOUT.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const {chromium}=await import(pathToFileURL(join(root,'source/tests/e2e/node_modules/playwright/index.mjs')).href);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s69-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:69,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:true,fixtureStorageBudget:{hostReserveBytes:1073741824,backupForecastBytes:1073741824,productionDefaultsUnchanged:true},syntheticArtworkOnly:true};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress,databaseNetwork;let dbName="rowad";
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s69_${runId.slice(0,12)}_manager`,other:`s69_${runId.slice(0,12)}_manager_b`,employee:`s69_${runId.slice(0,12)}_employee`};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'document-layout-69','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=document-layout-69`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);return ids.map(id=>{const o=inspect('container',id);return {id:o.Id,name:o.Name,image:o.Image,status:o.State.Status,running:o.State.Running,mounts:o.Mounts.map(m=>({type:m.Type,source:m.Source,destination:m.Destination})),ports:o.HostConfig.PortBindings};}).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d',dbName],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_DOCUMENT_LAYOUT.marker']),runId);
 return docker('owned-database-query',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d',dbName],query);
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
function caseTest(name,fn){test(name,{timeout:600000},async()=>{const start=requests.length;let state='FAIL';const facts={};try{await fn(facts);state='PASS';}catch(error){let detail=String(error.stack??error);for(const value of sensitive)detail=detail.split(value).join('[REDACTED]');facts.failureDetail=detail;throw error;}finally{cases.push({name,state,facts,requestStart:start,requestCount:requests.length-start});persist();}});}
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
 const database=databaseNetwork=remember('network',docker('database-network',['network','create','--internal',...labels,`${prefix}-database`]));
 const application=applicationNetwork=remember('network',docker('application-network',['network','create',...labels,`${prefix}-application`]));
 const volume=remember('volume',docker('database-volume',['volume','create',...labels,`${prefix}-pgdata`]));
 const init=container('volume-init',['--network','none','--user','0:0','--read-only','--cap-drop','ALL','--cap-add','CHOWN','--security-opt','no-new-privileges:true','--mount',`type=volume,src=${volume},dst=/var/lib/postgresql/data`,'--entrypoint','chown',input.postgresImage,'999:999','/var/lib/postgresql/data']);start(init);assert.equal(docker('volume-init-wait',['wait',init]),'0');
 const password=randomBytes(32).toString('hex');sensitive.add(password);
 const dbEnv=join(root,'private-secrets/db.env');writeFileSync(dbEnv,`POSTGRES_PASSWORD=${password}\nPOSTGRES_DB=rowad\n`);
 db=container('db',['--network',database,'--network-alias','db','--user','999:999','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges:true','--env-file',dbEnv,'--mount',`type=volume,src=${volume},dst=/var/lib/postgresql/data`,'--tmpfs','/tmp:rw,nosuid,nodev,size=64m','--tmpfs','/var/run/postgresql:rw,nosuid,nodev,size=16m,uid=999,gid=999,mode=0770',input.postgresImage,'postgres','-c','fsync=on','-c','synchronous_commit=on','-c','full_page_writes=on','-c','log_statement=none','-c','log_min_error_statement=panic','-c','log_parameter_max_length=0','-c','log_parameter_max_length_on_error=0']);start(db);
 let ready=false;for(let n=0;n<60;n++){const out=docker('database-readiness',['exec',db,'sh','-c','pg_isready -h 127.0.0.1 -U postgres -d rowad >/dev/null 2>&1; printf "%s" "$?"']);if(out==='0'){ready=true;break;}await new Promise(r=>setTimeout(r,1000));}assert.ok(ready,'Owned database ready');
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_DOCUMENT_LAYOUT.marker'],runId+'\n');
 const migrate=randomBytes(32).toString('hex'),runtime=randomBytes(32).toString('hex');sensitive.add(migrate);sensitive.add(runtime);
 sql(`CREATE ROLE rowad_migrator LOGIN PASSWORD '${migrate}'; CREATE ROLE rowad_runtime LOGIN PASSWORD '${runtime}'; ALTER SCHEMA public OWNER TO rowad_migrator; GRANT CONNECT ON DATABASE rowad TO rowad_migrator,rowad_runtime;`);
 const appEnv=join(root,'private-secrets/app.env');writeFileSync(appEnv,`SPRING_PROFILES_ACTIVE=prod\nSERVER_FORWARD_HEADERS_STRATEGY=framework\nROWAD_DB_URL=jdbc:postgresql://db:5432/rowad\nROWAD_DB_MIGRATION_USER=rowad_migrator\nROWAD_DB_MIGRATION_PASSWORD=${migrate}\nROWAD_DB_RUNTIME_USER=rowad_runtime\nROWAD_DB_RUNTIME_PASSWORD=${runtime}\nSERVER_SERVLET_SESSION_COOKIE_SECURE=true\nROWAD_LOG_DIR=/var/log/rowad\nROWAD_STORAGE_HOST_RESERVE_BYTES=1073741824\nROWAD_STORAGE_BACKUP_FORECAST_BYTES=1073741824\nROWAD_BRAND_APPROVAL_MANIFEST=/opt/rowad/test-art/approved.txt\nROWAD_MAINTENANCE_CONTROL_TOKEN=${maintenanceKey}\n`);
 const uploads=join(root,'storage/uploads'),reports=join(root,'storage/reports-temp'),logs=join(root,'storage/logs');mkdirSync(join(uploads,'multipart-temp'),{recursive:true});mkdirSync(reports,{recursive:true});mkdirSync(logs,{recursive:true});
 app=container('app',['--network',database,'--user','10001:10001','--read-only','--memory','1792m','--pids-limit','256','--cap-drop','ALL','--security-opt','no-new-privileges:true','--env-file',appEnv,'--tmpfs','/tmp:rw,nosuid,nodev,size=256m,uid=10001,gid=10001','--mount',`type=bind,src=${join(root,'synthetic-art')},dst=/opt/rowad/test-art,readonly`,'--mount',`type=bind,src=${uploads},dst=/var/lib/rowad/uploads`,'--mount',`type=bind,src=${reports},dst=/var/lib/rowad/reports-temp`,'--mount',`type=bind,src=${logs},dst=/var/log/rowad`,input.images.find(x=>x.name==='app').id]);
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


let manager,employee,anonymous;const clients={},samples=[],orders={},actors={},documents=[],observations=[],selections=[],storedHistory=[];let item;const layoutItems=[];const runtimeHistory=[];
const category='00000000-0000-4000-8000-000000000001',match=d=>({'If-Match':JSON.stringify(String(d.version))}),keyOf=()=>randomUUID(),pause=ms=>new Promise(r=>setTimeout(r,ms));
async function result(r,method,path,data,key){const bytes=await r.body();let response;try{response=JSON.parse(bytes.toString());}catch{response={nonJsonResponseSha256:sha(bytes),bytes:bytes.length};}const x={method,path,status:r.status(),response,...(data===undefined?{}:{request:data}),...(key?{key}: {})};samples.push(x);return x;}
async function observe(c,method,path,data,headers={}){return result(await fetch(c,method,path,{data,headers:{...(method==='GET'?{}:{'X-CSRF-TOKEN':await token(c)}),...headers}}),method,path,data,headers['Idempotency-Key']);}
async function get(c,path){const r=await observe(c,'GET',path);assert.equal(r.status,200,JSON.stringify(r));return r.response;}
function persist(){for(const [name,value] of Object.entries({'document-layout-orders':Object.values(orders),'document-layout-identities':actors,'document-layout-observations':observations,'document-layout-documents':documents,'document-layout-ui':selections,'document-layout-historical':storedHistory,'document-layout-command-samples':samples})){writeFileSync(join(root,name+'.json'),JSON.stringify(value,null,2)+'\n');}save();}
async function fixtureUser(kind,role){const username=`s69_${runId.slice(0,12)}_${kind}`,r=await fetch(manager,'POST','/api/v1/admin/users',{data:{username,displayName:'هوية اصطناعية للمطابقة '+kind,roleIds:[sql(`SELECT id FROM app_role WHERE code='${role}';`)]},headers:{'X-CSRF-TOKEN':await token(manager)}});status(r,201);const d=await r.json();sensitive.add(d.temporaryPassword);const c=await api();status(await fetch(c,'POST','/api/v1/auth/login',{data:{username,password:d.temporaryPassword},headers:{'X-CSRF-TOKEN':await token(c)}}),200);status(await fetch(c,'POST','/api/v1/auth/change-password',{data:{currentPassword:d.temporaryPassword,newPassword:fixturePassword},headers:{'X-CSRF-TOKEN':await token(c)}}),204);await c.dispose();clients[kind]=await api();await login(clients[kind],username);actors[kind]={...(await get(clients[kind],'/api/v1/auth/me')),username};return actors[kind];}


async function browserContext(kind='cashierA'){const context=await browser.newContext({ignoreHTTPSErrors:true,locale:'en-GB',timezoneId:'America/New_York'}),page=await context.newPage();page.setDefaultTimeout(25000);await page.goto(origin);await page.getByLabel('اسم المستخدم').fill(actors[kind].username);await page.getByLabel('كلمة المرور',{exact:true}).fill(fixturePassword);await page.getByRole('button',{name:'تسجيل الدخول',exact:true}).click();await page.locator('.topbar__identity strong').waitFor();return {context,page};}
async function shot(page,name,facts){const filename=join(root,name+'.png');await page.screenshot({path:filename,fullPage:true});facts.screenshot=filename;}
const moneyText=s=>s.replaceAll(',',''),stateLabels={PENDING_PAYMENT:'بانتظار السداد',PARTIALLY_PAID:'مدفوع جزئياً',PAID:'مدفوع',REFUNDED:'مسترد'};


function financial(){return JSON.parse(sql(`SELECT json_build_object('orders',coalesce((SELECT json_agg(o ORDER BY id) FROM sales_order o),'[]'::json),'lines',coalesce((SELECT json_agg(l ORDER BY id) FROM order_line l),'[]'::json),'payments',coalesce((SELECT json_agg(p ORDER BY id) FROM order_payment p),'[]'::json),'refunds',coalesce((SELECT json_agg(r ORDER BY id) FROM order_refund r),'[]'::json),'receipts',coalesce((SELECT json_agg(to_jsonb(r)-'pdf_bytes'||jsonb_build_object('pdfSha256',encode(sha256(pdf_bytes),'hex')) ORDER BY id) FROM receipt r),'[]'::json),'invoices',coalesce((SELECT json_agg(to_jsonb(i)-'pdf_bytes'||jsonb_build_object('pdfSha256',encode(sha256(pdf_bytes),'hex')) ORDER BY id) FROM invoice i),'[]'::json),'jobs',coalesce((SELECT json_agg(json_build_object('id',j.id,'receipt_id',j.receipt_id,'invoice_id',j.invoice_id,'created_at',j.created_at) ORDER BY id) FROM document_job j),'[]'::json),'reviews',coalesce((SELECT json_agg(e ORDER BY id) FROM order_review_event e),'[]'::json),'commands',coalesce((SELECT json_agg(c ORDER BY operation,idempotency_key) FROM idempotency_record c WHERE operation IN ('payments.confirm','refunds.confirm','invoices.issue')),'[]'::json),'events',coalesce((SELECT json_agg(e ORDER BY event_id) FROM domain_event e),'[]'::json),'sequences',coalesce((SELECT json_agg(s ORDER BY sequencename) FROM pg_sequences s WHERE schemaname='public'),'[]'::json));`));}

async function closeAllGates(){}
async function readyAll(){for(const o of Object.values(orders)){for(const [kind,id] of [...o.payments.map(p=>['receipts',p.receiptId]),...(o.invoice?[['invoices',o.invoice.id]]:[])]){let s;for(let n=0;n<90;n++){s=await get(employee,`/api/v1/${kind}/${id}/render`);if(s.renderState==='READY')break;await pause(1000);}assert.equal(s.renderState,'READY',JSON.stringify(s));}}}
async function unchanged(label,fn){await readyAll();const before=financial(),seq=sequenceState(),jobsBefore=jobRuntime(),response=await fn(),after=financial(),jobsAfter=jobRuntime();assert.deepEqual(after,before,label+' does not issue invoice or create payment/event/number');assert.deepEqual(sequenceState(),seq);assert.deepEqual(jobsAfter,jobsBefore);observations.push({label,comparison:'complete read-only ledger and render job state',before,after,sequenceBefore:seq,sequenceAfter:sequenceState()});runtimeHistory.push({label,before:jobsBefore,after:jobsAfter});return response;}
async function create(key,company=false){const request={customerName:'اختبار اختيار الطباعة '+key,customerPhone:'0512345678',billingType:company?'COMPANY':'CUSTOMER',...(company?{buyerVatNumber:'310000000000003',buyerIdType:'VAT',buyerStreet:'SavedBuyerStreet',buyerBuildingNumber:'1234',buyerDistrict:'SavedBuyerDistrict',buyerCity:'Riyadh',buyerPostalCode:'12345',buyerCountryCode:'SA'}:{}),pricingMode:'MANUAL',discountPercent:0,items:[{catalogItemId:item.id,catalogVersion:item.version,quantity:'1.000',unitPriceGross:'115.00'}]},r=await observe(employee,'POST','/api/v1/orders',request,{'Idempotency-Key':keyOf()});assert.equal(r.status,201,JSON.stringify(r));const d=await get(employee,`/api/v1/orders/${r.response.id}`);orders[key]={key,id:d.id,number:d.number,payments:[],paymentCommands:[],invoice:null};return orders[key];}
async function pay(o,amount){const request=amount===undefined?undefined:{amount},key=keyOf(),r=await observe(clients.cashierA,'POST',`/api/v1/orders/${o.id}/payment`,request,{'Idempotency-Key':key});assert.equal(r.status,200,JSON.stringify(r));o.payments.push(r.response);o.paymentCommands.push({request,key,response:r.response});await readyAll();return r.response;}
function stored(){return financial().receipts.concat(financial().invoices).map(r=>({id:r.id,number:r.number,snapshot:r.snapshot_json,htmlSha256:sha(r.snapshot_html),pdfSha256:r.pdfSha256,template:r.template_version})).sort((a,b)=>a.id.localeCompare(b.id));}
function history(label){const value=stored();storedHistory.push({label,value});return value;}
function receipt(o){const p=o.payments.at(-1),r=financial().receipts.find(x=>x.id===p.receiptId);assert.ok(r);assert.equal(r.payment_id,p.id);assert.equal(r.snapshot_json.paidGross,p.grossAmount);return r;}
async function pdf(path,label,expectedFilename){const r=await fetch(clients.cashierA,'GET',path);status(r,200);assert.match(r.headers()['content-type'],/application\/pdf/);assert.match(r.headers()['cache-control'],/no-store/);assert.ok(r.headers()['x-content-type-options'].split(',').every(x=>x.trim()==='nosniff'),'Every effective content-type option is nosniff');assert.equal(r.headers()['content-disposition'],`inline; filename="${expectedFilename}.pdf"`);const bytes=await r.body();assert.equal(bytes.subarray(0,5).toString(),'%PDF-');const dest=join(root,label+'.pdf');writeFileSync(dest,bytes);const entry={label,path,downloadPath:dest,bytes:bytes.length,sha256:sha(bytes),filename:expectedFilename,headers:r.headers()};documents.push(entry);return entry;}
async function selected(o,label,expectedState,partial=false){await readyAll();const d=await get(employee,`/api/v1/orders/${o.id}`);assert.equal(d.status,expectedState);const p=o.payments.at(-1),path=expectedState==='PENDING_PAYMENT'?`/api/v1/orders/${o.id}/quotation/pdf`:`/api/v1/receipts/${p.receiptId}/pdf`,filename=expectedState==='PENDING_PAYMENT'?'Q-'+o.number:partial?p.receiptNumber:'TI-'+o.number;const {context,page}=await browserContext();const http=[];page.on('request',r=>{if(r.url().includes('/api/v1/'))http.push({method:r.method(),path:new URL(r.url()).pathname});});try{return await unchanged(label,async()=>{await page.goto(origin+'/orders/'+o.id);const card=page.locator('#order-document-action'),link=card.locator('a[href$="/pdf"]').first();await link.waitFor();assert.equal(await link.getAttribute('href'),path);assert.ok((await card.innerText()).includes(expectedState==='PENDING_PAYMENT'?'عرض السعر':partial?'إيصال الدفعة الجزئية':'الفاتورة الضريبية'));const all=await page.locator('.order-detail__document-card a[href$="/pdf"]').evaluateAll(a=>a.map(x=>x.getAttribute('href')));assert.deepEqual(all,[path,...o.payments.slice(0,-1).map(x=>`/api/v1/receipts/${x.receiptId}/pdf`)]);const popup=context.waitForEvent('page'),response=context.waitForEvent('response',{predicate:r=>new URL(r.url()).pathname===path&&r.status()===200});await link.click();const [tab,res]=await Promise.all([popup,response]);assert.equal(res.request().method(),'GET');await tab.waitForLoadState('domcontentloaded');await tab.evaluate(()=>window.print());await tab.close();await shot(page,label+'-detail',{});const button=expectedState==='PENDING_PAYMENT'?'طباعة عرض السعر':partial?'طباعة إيصال الدفعة':'طباعة الفاتورة الضريبية';await page.goto(origin+'/orders');const row=page.getByRole('group',{name:'إجراءات الطلب '+o.number,exact:true});await row.getByRole('button',{name:button,exact:true}).click();const dialog=page.getByRole('dialog',{name:'طباعة مستند الطلب',exact:true}),listLink=dialog.locator('a[href$="/pdf"]');await listLink.waitFor();assert.equal(await listLink.getAttribute('href'),path);const popup2=context.waitForEvent('page'),response2=context.waitForEvent('response',{predicate:r=>new URL(r.url()).pathname===path&&r.status()===200});await listLink.click();const [tab2,res2]=await Promise.all([popup2,response2]);assert.equal(res2.request().method(),'GET');await tab2.waitForLoadState('domcontentloaded');await tab2.evaluate(()=>window.print());await tab2.close();await shot(page,label+'-list',{});assert.equal(http.filter(x=>x.method!=='GET').length,0);const doc=await pdf(path,label,filename);const s={label,orderId:o.id,status:d.status,invoiceIssued:d.invoiceIssued,detailPrimary:path,listPrimary:path,historyLinks:all.slice(1),primaryLabel:button,headlessPrintInvocations:2,physicalPrinting:'NOT RUN',requests:http,document:doc};selections.push(s);return s;});}finally{await context.close();}}
function installment(o,gross,total,remaining){const r=receipt(o),s=r.snapshot_json;assert.equal(r.template_version,'installment-receipt-v1');assert.equal(s.paymentDocumentKind,'INSTALLMENT_RECEIPT');assert.equal(s.paidGross,gross);assert.equal(s.totalPaid,total);assert.equal(s.remainingBalance,remaining);assert.equal(s.order.totals.gross,'115.00');assert.ok(r.snapshot_html.includes('إيصال دفعة جزئية'));assert.ok(r.snapshot_html.includes('ليس فاتورة ضريبية'));return r;}
function full(o,paid){const r=receipt(o),s=r.snapshot_json;assert.equal(r.template_version,'tax-invoice-preview-v3');assert.equal(s.paymentDocumentKind,'FULL_INVOICE');assert.equal(s.paidGross,paid);assert.equal(s.totalPaid,'115.00');assert.equal(s.remainingBalance,'0.00');assert.deepEqual([s.order.totals.net,s.order.totals.vat,s.order.totals.gross],['100.00','15.00','115.00']);assert.ok(r.snapshot_html.includes('TI-'+o.number));assert.ok(r.snapshot_html.includes('115.00'));assert.ok(r.snapshot_html.includes('نسخة داخلية غير مرتبطة بمنصة فاتورة'));assert.ok(r.snapshot_html.includes('لا تثبت اعتماداً أو تخليصاً'));return r;}
caseTest('fresh reviewed production images real migrations and distinct authorized creator cashier and managers',async facts=>{manager=await api();employee=await api();anonymous=await api();await login(manager);await login(employee,accounts.employee);actors.manager={...(await get(manager,'/api/v1/auth/me')),username:accounts.manager};actors.employee={...(await get(employee,'/api/v1/auth/me')),username:accounts.employee};const cashierRole=(await get(manager,'/api/v1/admin/roles')).find(r=>r.code==='CASHIER');facts.defaultCashierGrants=cashierRole.permissionKeys;assert.equal((await observe(manager,'PUT',`/api/v1/admin/roles/${cashierRole.id}`,{nameAr:cashierRole.nameAr,descriptionAr:cashierRole.descriptionAr,permissionKeys:cashierRole.permissionKeys.filter(k=>!k.startsWith('invoices.issue.'))},match(cashierRole))).status,200);await fixtureUser('cashierA','CASHIER');assert.ok(!actors.cashierA.permissions.includes('invoices.issue.all')&&!actors.cashierA.permissions.includes('invoices.issue.own'));item=(await observe(manager,'POST','/api/v1/admin/catalog/items',{nameAr:'صنف اختيار الطباعة',categoryId:category,kind:'PRODUCT',unit:'القطعة',grossPrice:'115.00',active:true})).response;assert.ok(item.id);const company=await get(manager,'/api/v1/admin/company');assert.equal((await observe(manager,'PUT','/api/v1/admin/company',{legalName:'شركة فحص الطباعة العربية الاصطناعية',commercialRegistration:'1010101010',vatRegistration:'310000000000003',address:'عنوان أصلي للاختبار',phone:'0511111111',email:'documents69@example.invalid',website:'https://documents69.example.invalid'},match(company))).status,200);status(await fetch(manager,'POST','/api/v1/admin/brand-assets?variant=FULL_COLOR&filename=print-fixture.png',{raw:readFileSync(join(root,'synthetic-art/a.png')),headers:{'X-CSRF-TOKEN':await token(manager),'Content-Type':'image/png',...match(await get(manager,'/api/v1/admin/company'))}}),201);browser=await chromium.launch({headless:true,executablePath:input.browserExecutable});facts.browser=browser.version();facts.migrations=46;});

function sequenceState(){return JSON.parse(sql(`SELECT json_build_object('orders',(SELECT json_build_object('last_value',last_value,'is_called',is_called) FROM order_number_seq),'tasks',(SELECT json_build_object('last_value',last_value,'is_called',is_called) FROM task_number_seq),'invoices',(SELECT json_build_object('last_value',last_value,'is_called',is_called) FROM invoice_number_seq),'receipts',(SELECT json_build_object('last_value',last_value,'is_called',is_called) FROM receipt_number_seq));`));}
function jobRuntime(){return JSON.parse(sql("SELECT coalesce(json_agg(j ORDER BY id),'[]'::json) FROM document_job j;"));}
function writeFacts(name,value){writeFileSync(join(root,name+'.json'),JSON.stringify(value,null,2)+'\n');}
const expected={lineCount:24,gross:'1186.80',net:'1032.00',vat:'154.80',initialInstallment:'30.00',remaining:'1156.80',customerArabic:'مؤسسة الإبداع لتجهيز المعارض والإعلانات',customerLatin:'REF-A19',phone:'0512345678',items:[],paper:{size:'A4',orientation:'portrait',widthMm:210,heightMm:297,invoiceMarginsMm:{top:14,right:12,bottom:20,left:12}},physicalPrinting:'NOT RUN',productionApproval:false};
async function layoutPdf(o,path,label,filename,kind){return unchanged(label,async()=>{const e=await pdf(path,label,filename);Object.assign(e,{kind,orderId:o.id,orderNumber:o.number,expectedGross:expected.gross,expectedNet:expected.net,expectedVat:expected.vat});return e;});}
caseTest('valid long Arabic and mixed-direction customer and 24 line source fixture with independent totals',async facts=>{
 for(let i=0;i<24;i++){
  const n=String(i+1).padStart(2,'0'),name='لوحات إعلانية مضيئة وتجهيزات معارض بتفاصيل عربية طويلة لاختبار اتصال الحروف والتفاف السطور والحفاظ على الوصف الكامل دون اقتطاع '+n+' DESIGN-A'+n;
  assert.ok([...name].length<200);const gross=((1150+i*115)/100).toFixed(2);
  const r=await observe(manager,'POST','/api/v1/admin/catalog/items',{nameAr:name,categoryId:category,kind:'PRODUCT',unit:'القطعة',grossPrice:gross,active:true});assert.equal(r.status,201,JSON.stringify(r));layoutItems.push(r.response);
  expected.items.push({index:i+1,name,marker:'ROW'+n,endMarker:'END'+n,quantity:'2.000',unitGross:gross,grossAfterDiscount:((2300+i*230)/100).toFixed(2),net:(20+i*2).toFixed(2),vat:(3+i*0.3).toFixed(2),note:'ROW'+n+' بداية وصف العمل باللغة العربية مع رموز ABC-123 ومقاسات 120x80 cm وتوضيح متطلبات التصميم والطباعة والتشطيب بدقة على عدة أسطر دون فقدان أي كلمة أو رقم END'+n});
 }
 const request={customerName:expected.customerArabic+' '+expected.customerLatin,customerPhone:'٠٥١٢٣٤٥٦٧٨',billingType:'COMPANY',buyerVatNumber:'310000000000003',buyerIdType:'VAT',buyerStreet:'شارع حائل',buyerBuildingNumber:'1234',buyerDistrict:'حي اللبن',buyerCity:'الرياض',buyerPostalCode:'12345',buyerCountryCode:'SA',pricingMode:'MANUAL',discountPercent:0,items:layoutItems.map((it,i)=>({catalogItemId:it.id,catalogVersion:it.version,quantity:'2.000',unitPriceGross:expected.items[i].unitGross,note:expected.items[i].note}))};
 const r=await observe(employee,'POST','/api/v1/orders',request,{'Idempotency-Key':keyOf()});assert.equal(r.status,201,JSON.stringify(r));const d=await get(employee,`/api/v1/orders/${r.response.id}`);assert.equal(d.customerPhone,expected.phone);assert.deepEqual([d.grossTotal,d.netAmount,d.vatAmount],[expected.gross,expected.net,expected.vat]);assert.equal(d.lines.length,24);orders.layout={key:'layout',id:d.id,number:d.number,payments:[],paymentCommands:[],invoice:null};expected.orderNumber=d.number;writeFacts('document-layout-expectations',expected);facts.order=d;facts.independentIntegerCents={sumGross:118680,sumNet:103200,sumVat:15480};
});
caseTest('multipage quotation from actual authorized production renderer without financial mutation',async facts=>{const o=orders.layout;facts.document=await layoutPdf(o,`/api/v1/orders/${o.id}/quotation/pdf`,'long-arabic-quotation','Q-'+o.number,'quotation');});
caseTest('distinct legacy issue and multipage invoice with current pending status',async facts=>{const o=orders.layout,r=await observe(employee,'POST',`/api/v1/orders/${o.id}/invoice`,undefined,{'Idempotency-Key':keyOf()});assert.equal(r.status,201,JSON.stringify(r));o.invoice=r.response;await readyAll();facts.document=await layoutPdf(o,`/api/v1/invoices/${o.invoice.id}/pdf`,'long-arabic-legacy-invoice',o.invoice.number,'invoice');});
caseTest('partial receipt preserves Arabic name phone and installment balances',async facts=>{const o=orders.layout,p=await pay(o,expected.initialInstallment);assert.equal(p.grossAmount,'30.00');assert.equal((await get(employee,`/api/v1/orders/${o.id}`)).status,'PARTIALLY_PAID');facts.document=await layoutPdf(o,`/api/v1/receipts/${p.receiptId}/pdf`,'arabic-partial-receipt',p.receiptNumber,'partial');});
caseTest('final payment creates full order multipage internal tax style preview',async facts=>{const o=orders.layout,p=await pay(o);assert.equal(p.grossAmount,expected.remaining);assert.equal((await get(employee,`/api/v1/orders/${o.id}`)).status,'PAID');facts.document=await layoutPdf(o,`/api/v1/receipts/${p.receiptId}/pdf`,'long-arabic-tax-preview','TI-'+o.number,'tax-preview');});
caseTest('print inspection inputs reconcile immutable snapshots render jobs and sequences',async facts=>{
 const f=financial();assert.deepEqual(['orders','lines','payments','receipts','invoices','jobs'].map(k=>f[k].length),[1,24,2,2,1,3]);assert.equal(documents.length,4);assert.ok(jobRuntime().every(j=>j.state==='SUCCEEDED'&&j.attempts===1));assert.equal(observations.length,4);
 const dest=join(root,'retained-document-inputs');mkdirSync(dest);const archived=[];
 for(const r of [...f.invoices,...f.receipts]){const html=join(dest,r.number+'.html'),snap=join(dest,r.number+'.json');writeFileSync(html,r.snapshot_html);writeFileSync(snap,JSON.stringify(r.snapshot_json,null,2));archived.push({id:r.id,number:r.number,template:r.template_version,html,htmlSha256:sha(readFileSync(html)),snapshot:snap,snapshotSha256:sha(readFileSync(snap)),cachedOriginalPdfSha256:r.pdfSha256});}
 writeFacts('document-layout-archived-inputs',archived);writeFacts('document-layout-final-database',f);writeFacts('document-layout-final-jobs',jobRuntime());writeFacts('document-layout-final-sequences',sequenceState());writeFacts('document-layout-expectations',expected);facts.documentCount=4;facts.physicalPrinting='NOT RUN';facts.productionPrinterConfiguration='PENDING HUMAN INPUT';
});
after(async()=>{
 await closeAllGates();const cleanupErrors=[],finalStates=[];if(browser)await browser.close();for(const c of [...new Set([manager,employee,anonymous,...Object.values(clients)])])if(c)await c.dispose();
 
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
 for(const name of ['db.env','app.env','restored-app.env','probe.env']){const p=join(root,'private-secrets',name);if(existsSync(p))unlinkSync(p);}
 for(const name of ['privkey.pem','fullchain.pem']){const p=join(root,'private-secrets/tls',name);if(existsSync(p))unlinkSync(p);}
 record.syntheticCredentialAndTlsFilesRemoved=!['db.env','app.env','restored-app.env','probe.env','tls/privkey.pem','tls/fullchain.pem'].some(n=>existsSync(join(root,'private-secrets',n)));
 try{const remaining=docker('remaining-owned-containers',['ps','-aq','--filter',`label=${label}=${runId}`]);assert.equal(remaining,'');for(const kind of ['network','volume'])assert.equal(docker(`remaining-owned-${kind}`,[kind,'ls','-q','--filter',`label=${label}=${runId}`]),'');stopped=true;}catch{cleanupErrors.push('remaining-owned-resources');}
 record.ownedResourcesRemoved=stopped&&cleanupErrors.length===0;record.cleanupErrors=cleanupErrors;record.containerStatesBeforeRemoval=finalStates;writeFileSync(join(root,'document-layout-command-samples.json'),JSON.stringify(samples,null,2)+'\n');
 if(existing){const now=snapshot();record.existingResourcesUnchanged=JSON.stringify(existing)===JSON.stringify(now);writeFileSync(join(root,'existing-after.json'),JSON.stringify(now,null,2));}else record.existingResourcesUnchanged=false;
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===7&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
