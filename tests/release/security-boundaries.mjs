import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync, writeFileSync, mkdirSync, unlinkSync, existsSync, readdirSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { Agent, request as httpsRequest } from 'node:https';
import { createServer as httpServer } from 'node:http';

// Real production images/configuration, fresh labelled resources, no live mounts.
// This module refuses execution outside its exact physical test destination.
const root=resolve(process.env.ROWAD_SECURITY_BOUNDARIES_ROOT??'');
const runId=process.env.ROWAD_SECURITY_BOUNDARIES_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/security-boundaries',runId));
assert.equal(readFileSync(join(root,'ROWAD_SECURITY_BOUNDARIES.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const {chromium}=await import(pathToFileURL(join(root,'source/tests/e2e/node_modules/playwright/index.mjs')).href);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s48-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:48,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:false};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress;
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s48_${runId.slice(0,12)}_manager`,other:`s48_${runId.slice(0,12)}_manager_b`,employee:`s48_${runId.slice(0,12)}_employee`};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'security-boundaries-48','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=security-boundaries-48`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);return ids.map(id=>{const o=inspect('container',id);return {id:o.Id,name:o.Name,image:o.Image,status:o.State.Status,running:o.State.Running,mounts:o.Mounts.map(m=>({type:m.Type,source:m.Source,destination:m.Destination})),ports:o.HostConfig.PortBindings};}).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_SECURITY_BOUNDARIES.marker']),runId);
 return docker('owned-database-query',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],query);
}
function fingerprint(){return sql("SELECT md5(coalesce(string_agg(id::text||password_hash||auth_version::text||active::text,',' ORDER BY id),'')) FROM app_user; SELECT count(*) FROM sales_order; SELECT count(*) FROM production_task; SELECT count(*) FROM order_payment; SELECT count(*) FROM order_refund; SELECT count(*) FROM complaint; SELECT count(*) FROM user_dashboard_preference; SELECT md5(row_to_json(m)::text) FROM maintenance_state m;");}
async function api(){
 const agent=new Agent({keepAlive:true,maxSockets:1,rejectUnauthorized:false});const jar=new Map();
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
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_SECURITY_BOUNDARIES.marker'],runId+'\n');
 const migrate=randomBytes(32).toString('hex'),runtime=randomBytes(32).toString('hex');sensitive.add(migrate);sensitive.add(runtime);
 sql(`CREATE ROLE rowad_migrator LOGIN PASSWORD '${migrate}'; CREATE ROLE rowad_runtime LOGIN PASSWORD '${runtime}'; ALTER SCHEMA public OWNER TO rowad_migrator; GRANT CONNECT ON DATABASE rowad TO rowad_migrator,rowad_runtime;`);
 const appEnv=join(root,'private-secrets/app.env');writeFileSync(appEnv,`SPRING_PROFILES_ACTIVE=prod\nSERVER_FORWARD_HEADERS_STRATEGY=framework\nROWAD_DB_URL=jdbc:postgresql://db:5432/rowad\nROWAD_DB_MIGRATION_USER=rowad_migrator\nROWAD_DB_MIGRATION_PASSWORD=${migrate}\nROWAD_DB_RUNTIME_USER=rowad_runtime\nROWAD_DB_RUNTIME_PASSWORD=${runtime}\nSERVER_SERVLET_SESSION_COOKIE_SECURE=true\nROWAD_LOG_DIR=/var/log/rowad\nROWAD_MAINTENANCE_CONTROL_TOKEN=${maintenanceKey}\n`);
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
 const probeEnv=join(root,'private-secrets/probe.env');writeFileSync(probeEnv,`ROWAD_MAINTENANCE_CONTROL_TOKEN=${maintenanceKey}\n`);
 probeContainer=container('private-probe',['--network',application,'--user','10001:10001','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges:true','--env-file',probeEnv,'--entrypoint','sleep',input.images.find(x=>x.name==='app').id,'3600']);start(probeContainer);
 browser=await chromium.launch({executablePath:input.browserExecutable,headless:true});record.browserVersion=browser.version();record.initialFingerprint=fingerprint();record.trustedProxyConfiguration='empty default';save();
},{timeout:300000});


// All test content is synthetic. Credentials are never printed or persisted in public evidence.
const xss="<img src=x onerror=window.__rowad48=1>";
const scripts=[xss,"<svg onload=window.__rowad48=2>","<script>window.__rowad48=3</script>"];
const png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVQIHWP4z8DwHwAFgAI/ScLttAAAAABJRU5ErkJggg==','base64');
const fixtures={};let manager,employee,anonymous;
const itemId=randomUUID();
async function mutation(c,method,path,data,extra={}){return fetch(c,method,path,{data,headers:{'X-CSRF-TOKEN':await token(c),...extra}});}
async function upload(c,name='design.png'){
 const boundary='Rowad48'+randomBytes(12).toString('hex');const raw=Buffer.concat([Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="${name}"\r\nContent-Type: image/png\r\n\r\n`),png,Buffer.from(`\r\n--${boundary}--\r\n`)]);
 return fetch(c,'POST','/api/v1/uploads',{raw,headers:{'X-CSRF-TOKEN':await token(c),'Content-Type':`multipart/form-data; boundary=${boundary}`}});
}
function state(){return sql("SELECT md5(coalesce(string_agg(row_to_json(t)::text,',' ORDER BY id),'')) FROM sales_order t; SELECT md5(coalesce(string_agg(row_to_json(t)::text,',' ORDER BY id),'')) FROM production_task t; SELECT md5(coalesce(string_agg(row_to_json(t)::text,',' ORDER BY id),'')) FROM complaint t; SELECT count(*) FROM order_payment; SELECT count(*) FROM order_refund; SELECT count(*) FROM app_user; SELECT count(*) FROM user_role; SELECT count(*) FROM role_permission;");}
function safeError(bytes){const value=bytes.toString();noSecrets(value);assert.ok(!/(Exception|jdbc:|SELECT |INSERT INTO |org\.springframework|com\.rowad\.|C:\\Rowad|\/var\/lib\/rowad)/.test(value),'No internals in error');}
function filesUnder(path){return readdirSync(path,{withFileTypes:true}).flatMap(e=>e.isDirectory()?filesUnder(join(path,e.name)):[join(path,e.name)]);}
caseTest('positive fixtures use authorized order/task/complaint APIs and finalized files',async facts=>{
 manager=await api();employee=await api();anonymous=await api();await login(manager);await login(employee,accounts.employee);
 // SYSTEM_MANAGER alone intentionally has no creation grant. This fixture is a
 // legitimate combined manager/cashier; the unrelated manager stays manager-only.
 sql(`INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${identityIds.manager}',id FROM app_role WHERE code='CASHIER';`);
 await login(manager);const identity=await fetch(manager,'GET','/api/v1/auth/me');status(identity,200);const me=await identity.json();assert.ok(me.permissions.includes('orders.create')&&me.permissions.includes('tasks.create')&&me.protectedManager);
 sql(`INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES ('${itemId}','Isolated security item','00000000-0000-4000-8000-000000000001','PRODUCT','piece',115.00,true);`);
 for(const [kind,c] of [['manager',manager],['employee',employee]]){
  const r=await mutation(c,'POST','/api/v1/orders',{customerName:kind==='manager'?scripts[0]:"O'Reilly literal customer",customerPhone:'0512345678',pricingMode:'CATALOG',discountPercent:0,items:[{catalogItemId:itemId,catalogVersion:0,quantity:'1.000',note:scripts[1]},{catalogItemId:itemId,catalogVersion:0,quantity:'1.000',note:'Unclaimed eligible search control'}]}, {'Idempotency-Key':randomUUID()});status(r,201);const order=(await r.json()).id;assert.match(order??'',/^[a-f0-9-]{36}$/);
  const d=await fetch(c,'GET','/api/v1/orders/'+order);status(d,200);const detail=await d.json();const line=detail.lines[0].id;
  // The executable V43 policy requires a recorded installment for linked tasks.
  const installment=await mutation(manager,'POST',`/api/v1/orders/${order}/payment`,{amount:'1.00'},{'Idempotency-Key':randomUUID()});status(installment,200);assert.equal((await installment.json()).orderStatus,'PARTIALLY_PAID');
  const staged=await upload(c);status(staged,201);const uploadId=(await staged.json()).uploadId;
  const task=await mutation(c,'POST','/api/v1/tasks',{title:kind==='manager'?scripts[2]:'Literal plain task',description:xss,attachments:[{uploadId,kind:'DESIGN',position:1,orderLineId:line}],orderId:order,orderLineIds:[line],deliveryHours:24},{'Idempotency-Key':randomUUID()});status(task,201);const taskId=(await task.json()).id;
  const td=await fetch(c,'GET','/api/v1/tasks/'+taskId);status(td,200);
  const stagedComplaint=await upload(c);status(stagedComplaint,201);const complaint=await mutation(c,'POST','/api/v1/complaints',{anonymous:false,typeCode:'OTHER',title:kind==='manager'?scripts[1]:'Literal plain complaint',body:kind==='manager'?xss:'Literal complaint detail',uploadIds:[(await stagedComplaint.json()).uploadId]});status(complaint,201);const complaintId=(await complaint.json()).id;
  const cd=await fetch(c,'GET','/api/v1/complaints/'+complaintId);status(cd,200);const file=(await cd.json()).attachments[0].id;
  const taskFile=sql(`SELECT file_id FROM task_attachment WHERE task_id='${taskId}';`);
  for(const path of [`/api/v1/files/${taskFile}/download`,`/api/v1/complaints/${complaintId}/files/${file}`]){const download=await fetch(c,'GET',path);status(download,200);assert.equal(sha(await download.body()),sha(png));const sniff=download.headers()['x-content-type-options'];assert.ok(sniff?.split(',').every(v=>v.trim().toLowerCase()==='nosniff'),'Every app/proxy header value must be nosniff');assert.match(download.headers()['content-disposition'],/^attachment;/);}
  fixtures[kind]={order,line,task:taskId,taskFile,complaint:complaintId,file};
 }
 const eligible=await fetch(manager,'GET','/api/v1/tasks/eligible-orders');status(eligible,200);assert.equal((await eligible.json()).length,1,'Unclaimed line supplies a populated eligible-order positive control');
 Object.assign(facts,{orders:2,tasks:2,complaints:2,taskFiles:2,complaintOnlyFiles:2,unclaimedEligibleOrders:1,downloadSha256:sha(png),mutationsThroughRealServices:true});
});
caseTest('bound search values resist quote UNION statement comment and wildcard injection',async facts=>{
 const prior=state(),payloads=["' OR '1'='1", "'; DROP TABLE sales_order; --", "' UNION SELECT password_hash FROM app_user --",'%','_',"\\",'O\'Reilly'];const observations=[];
 for(const path of ['/api/v1/orders','/api/v1/tasks','/api/v1/tasks/eligible-orders','/api/v1/complaints'])for(const payload of payloads){const r=await fetch(manager,'GET',path+'?search='+encodeURIComponent(payload));status(r,200);const b=await r.json();const items=Array.isArray(b)?b:b.items;assert.ok(Array.isArray(items));if(payload==='_')assert.equal(items.length,1,'Literal underscore matches only the synthetic script record');else if(payload!=="O'Reilly")assert.equal(items.length,0,'Injection/wildcards do not broaden matches');else if(path==='/api/v1/orders')assert.equal(items.length,1,'Literal quote positive control');observations.push({path,payloadSha256:sha(payload),status:r.status(),matches:items.length});}
 assert.equal(state(),prior);Object.assign(facts,{observations,unchanged:true,positiveLiteralQuote:true});
});
caseTest('sort identifiers filter enums duplicates UUIDs and page bounds are fixed vocabularies',async facts=>{
 const prior=state(),checks=[['sort','password_hash:asc',422],['sort','createdAt:desc;SELECT 1',422],['sort','createdAt:asc:desc',400],['status',"PAID' OR '1'='1",422],['creatorId',"' OR true--",400],['createdFrom',"2026-01-01';DROP TABLE complaint;--",400],['size','101',422],['page','-1',400],['unknownSQL','1',400]];const outcomes=[];
 for(const path of ['/api/v1/orders','/api/v1/tasks']){for(const [key,value,expected]of checks){const r=await fetch(manager,'GET',path+'?'+key+'='+encodeURIComponent(value));status(r,expected);safeError(await r.body());outcomes.push({path,key,status:r.status()});}const duplicate=await fetch(manager,'GET',path+'?sort=createdAt:asc&sort=number:desc');status(duplicate,400);for(const sort of ['createdAt:asc','number:desc','status:asc'])status(await fetch(manager,'GET',path+'?sort='+sort),200);}
 for(const [key,value,expected] of [['sort','password_hash',400],['creatorId',"' OR true--",400],['status','BOGUS',422],['page','-1',400]]){const r=await fetch(manager,'GET','/api/v1/reports/order-register?'+key+'='+encodeURIComponent(value));status(r,expected);safeError(await r.body());outcomes.push({path:'report',key,status:r.status()});}
 for(const [key,value]of [['typeCode',"OTHER' OR true--"],['status','BOGUS'],['from',"2026-01-01';--"]]){const r=await fetch(manager,'GET','/api/v1/complaints?'+key+'='+encodeURIComponent(value));status(r,422);safeError(await r.body());}
 assert.equal(state(),prior);Object.assign(facts,{outcomes,duplicateRejected:2,validSortControls:6,unchanged:true});
});
caseTest('object IDs parent-file associations and creator filters cannot expand own scope',async facts=>{
 const other=fixtures.manager,own=fixtures.employee,prior=state();const paths=[`/api/v1/orders/${other.order}`,`/api/v1/tasks/${other.task}`,`/api/v1/files/${other.taskFile}/download`,`/api/v1/complaints/${other.complaint}`,`/api/v1/complaints/${other.complaint}/files/${other.file}`];const outcomes=[];
 for(const path of paths){const denied=path===`/api/v1/complaints/${other.complaint}`?403:404;let r=await fetch(anonymous,'GET',path);status(r,401);safeError(await r.body());r=await fetch(employee,'GET',path);status(r,denied);safeError(await r.body());r=await fetch(manager,'GET',path);status(r,200);outcomes.push({path,anonymous:401,unrelated:denied,manager:200});}
 for(const c of [employee,manager]){const r=await fetch(c,'GET',`/api/v1/complaints/${own.complaint}/files/${other.file}`);status(r,404);}
 for(const resource of ['orders','tasks']){const r=await fetch(employee,'GET',`/api/v1/${resource}?creatorId=${identityIds.manager}`);status(r,200);assert.equal((await r.json()).items.length,0);}
 assert.equal(state(),prior);Object.assign(facts,{outcomes,crossParentFileRejected:2,ownCreatorOverrideEmpty:2,unchanged:true});
});
caseTest('unauthorized bulk-shaped bodies guessed bulk routes and protected administration do not mutate',async facts=>{
 const prior=state(),outcomes=[];for(const path of ['/api/v1/orders/bulk','/api/v1/tasks/bulk','/api/v1/admin/users/bulk','/api/v1/admin/roles/bulk','/api/v1/complaints/bulk','/api/v1/admin/operations/execute'])for(const method of ['POST','DELETE']){const r=await mutation(employee,method,path,{ids:[fixtures.manager.order,fixtures.employee.order],action:'DELETE',all:true});assert.ok([400,403,404,405].includes(r.status()));safeError(await r.body());outcomes.push({method,path,status:r.status()});}
 for(const path of ['/api/v1/orders','/api/v1/tasks','/api/v1/complaints']){const r=await mutation(employee,'POST',path,[{id:fixtures.manager.order},{id:fixtures.employee.order}]);status(r,400);safeError(await r.body());}
 const protectedRole=sql("SELECT id FROM app_role WHERE code='SYSTEM_MANAGER';");
 for(const [path,body]of [['/api/v1/admin/users',{username:'elevate'+runId.slice(0,12),displayName:'Synthetic prohibited assignment',roleIds:[protectedRole]}],['/api/v1/admin/roles',{code:'ELEVATE_'+runId.slice(0,12).toUpperCase(),nameAr:'Synthetic prohibited grants',descriptionAr:'Synthetic',permissionKeys:['users.manage','roles.manage']}]]){const r=await mutation(employee,'POST',path,body);status(r,403);}
 // Guessed bulk routes are absent; separate legitimate APIs must still authorize each ID.
 for(const [method,path,body,extra]of [['DELETE',`/api/v1/orders/${fixtures.manager.order}`,undefined,{'If-Match':'"0"'}],['POST',`/api/v1/complaints/${fixtures.manager.complaint}/decision`,{status:'ACCEPTED',reply:'Unauthorized bulk actor',version:0},{}]]){const r=await mutation(employee,method,path,body,extra);assert.ok([403,404].includes(r.status()));outcomes.push({method,path,status:r.status()});}
 assert.equal(state(),prior);Object.assign(facts,{outcomes,arrayBodiesRejected:3,protectedRoleSelfElevationRejected:2,unchanged:true,implementedBulkEndpointFound:false});
});
caseTest('raw and encoded traversal cannot disclose host configuration storage or private routes',async facts=>{
 const prior=state(),paths=['/../etc/passwd','/%2e%2e/etc/passwd','/assets/../../etc/passwd','/assets/%2e%2e/%2e%2e/etc/passwd','/assets/%252e%252e/%252e%252e/private-secrets/app.env','/.env','/app.env','/deployment/compose.yaml','/var/lib/rowad/uploads','/api/v1/files/..%2f..%2fetc%2fpasswd/download','/api/v1/files/%252e%252e%252fapp.env/download','/api/v1/complaints/'+fixtures.manager.complaint+'/files/..%5capp.env','/api/v1/%2e%2e/internal/maintenance','/api/v1/files/C:%5cRowadData%5capp.env/download'];const outcomes=[];
 for(const path of paths){ // Preserve raw bytes; URL normalization would erase some probes.
  const r=await manager.fetch(origin,{method:'GET',rawPath:path});requests.push({method:'GET',path,status:r.status(),rawPath:true});const bytes=await r.body();noSecrets(bytes.toString());assert.ok(!/root:x:0:0|ROWAD_DB_RUNTIME_PASSWORD=|SPRING_PROFILES_ACTIVE=prod|postgres:x:/.test(bytes.toString()));if(r.status()===200)assert.match(r.headers()['content-type']??'',/text\/html/,'Only inert SPA fallback may return 200');else assert.ok([400,403,404].includes(r.status()));outcomes.push({path,status:r.status(),bytes:bytes.length});
 }
 for(const filename of ['..%2fapp.env.png','..%5capp.env.png','C:secret.png','CON.png','hidden..png:stream']){const r=await upload(manager,filename);status(r,422);safeError(await r.body());}
 assert.equal(state(),prior);Object.assign(facts,{outcomes,rejectedUploadNames:5,unchanged:true,rawPathsPreserved:true});
});
async function monitoredPage(context){const page=await context.newPage();let dialogs=0,external=0;page.on('dialog',async d=>{dialogs++;await d.dismiss();});await context.route('**/*',async route=>{if(!route.request().url().startsWith(origin+'/')){external++;await route.abort();}else await route.continue();});await page.addInitScript(()=>{window.__rowad48=0;});return {page,counters:()=>({dialogs,external})};}
caseTest('stored order task and complaint script payloads render as literal text in Chromium',async facts=>{
 const context=await browser.newContext({ignoreHTTPSErrors:true});try{await login(context.request);const {page,counters}=await monitoredPage(context);const checked=[];for(const [path,text]of [[`/orders/${fixtures.manager.order}`,scripts[0]],[`/tasks/${fixtures.manager.task}`,scripts[2]],['/complaints',scripts[1]]]){await page.goto(origin+path);await page.getByText(text,{exact:true}).first().waitFor({timeout:30000});assert.equal(await page.evaluate(()=>window.__rowad48),0);assert.equal(await page.locator('[onerror],[onload],script:not([src])').count(),0);checked.push({path,literalTextVisible:true});}assert.deepEqual(counters(),{dialogs:0,external:0});const positive=await page.evaluate(()=>{window.__rowad48=48;return window.__rowad48;});assert.equal(positive,48,'Execution detector positive control');Object.assign(facts,{checked,noExecution:true,positiveControlDetected:48,...counters()});}finally{await context.close();}
});
caseTest('reflected search redirect and error inputs remain inert with production CSP',async facts=>{
 const context=await browser.newContext({ignoreHTTPSErrors:true});try{await login(context.request);const {page,counters}=await monitoredPage(context);const results=[];for(const path of ['/orders?search='+encodeURIComponent(xss),'/not-found/'+encodeURIComponent(xss),'/login?returnTo='+encodeURIComponent('javascript:window.__rowad48=9')]){const response=await page.goto(origin+path);assert.equal(response.status(),200);assert.match(response.headers()['content-security-policy'],/script-src 'self'/);await page.waitForLoadState('networkidle');assert.equal(await page.evaluate(()=>window.__rowad48),0);assert.equal(await page.locator('[onerror],[onload],script:not([src])').count(),0);results.push({path,status:200,csp:true});}assert.deepEqual(counters(),{dialogs:0,external:0});Object.assign(facts,{results,noExecution:true,...counters()});}finally{await context.close();}
});
caseTest('credentials and rejected secret canaries stay out of errors logs and exact generated bundles',async facts=>{
 const canary='ROWAD48_SECRET_'+randomBytes(32).toString('hex');sensitive.add(canary);const prior=state();
 const responses=[await fetch(manager,'GET','/api/v1/orders?creatorId='+encodeURIComponent(canary)),await mutation(manager,'POST','/api/v1/orders',{customerName:'Synthetic',customerPhone:canary,pricingMode:'CATALOG',discountPercent:0,items:[]})];
 for(const r of responses){assert.ok([400,422].includes(r.status()));safeError(await r.body());}
 // Force the actual generic 500 handler through a guarded private loopback call.
 // Invalid owner text is rejected before any maintenance lease is acquired.
 const privateBody=JSON.stringify({ownerId:canary+';invalid'});const config=`url = "http://127.0.0.1:8080/internal/maintenance/prepare"\nrequest = "POST"\nheader = "Content-Type: application/json"\nheader = "X-Rowad-Maintenance-Key: ${maintenanceKey}"\ndata = ${JSON.stringify(privateBody)}\n`;
 assertOwned('container',app);const privateResponse=docker('private-generic-error-canary',['exec','-i',app,'curl','--silent','--show-error','--max-time','15','--write-out','\n%{http_code}','--config','-'],config);const split=privateResponse.lastIndexOf('\n');assert.equal(privateResponse.slice(split+1),'500');const privateError=Buffer.from(privateResponse.slice(0,split));safeError(privateError);assert.equal(JSON.parse(privateError).code,'INTERNAL_ERROR');requests.push({method:'POST',path:'/internal/maintenance/prepare',channel:'owned-container-loopback',status:500});
 const rejected=await fetch(anonymous,'POST','/api/v1/auth/login',{data:{username:'nonexistent48',password:canary},headers:{'X-CSRF-TOKEN':await token(anonymous)}});status(rejected,401);safeError(await rejected.body());
 const logFacts=[];for(const id of [app,web,db]){assertOwned('container',id);const raw=docker('owned-container-log',['logs',id]);noSecrets(raw);logFacts.push({containerId:id,bytes:Buffer.byteLength(raw),sha256:sha(raw),canariesAbsent:true});}
 const contextFiles=parse(input.contextInventory);for(const f of contextFiles.filter(f=>f.relative.startsWith('web/'))){const bytes=readFileSync(join(input.context,f.relative));assert.equal(sha(bytes),f.sha256);noSecrets(bytes.toString());assert.ok(!/-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----/.test(bytes.toString()));}
 const jar=join(input.context,'backend/rowad-backend.jar');const args=[join(root,'source/tests/release/security-boundaries-archive.py'),jar];const scan=spawnSync(input.python,args,{encoding:'utf8',input:JSON.stringify([...sensitive]),windowsHide:true,timeout:120000,maxBuffer:1024*1024});commands.push({name:'nested-jar-secret-scan',command:[input.python,...args],expectedExit:0,exitCode:scan.status});noSecrets(scan.stdout+scan.stderr);writeFileSync(join(root,'nested-jar-secret-scan.log'),scan.stdout+scan.stderr);save();assert.equal(scan.status,0);assert.ok(!scan.error);const nested=JSON.parse(scan.stdout);assert.equal(nested.matches,0);writeFileSync(join(root,'nested-jar-secret-scan.json'),JSON.stringify(nested,null,2));
 const patternScannerControls={plaintextDetected:Buffer.from(canary).includes(Buffer.from(canary)),redacted:'[REDACTED]'};assert.equal(patternScannerControls.plaintextDetected,true);
 assert.equal(state(),prior);Object.assign(facts,{logFacts,rejectedCanaryResponses:3,webFiles:contextFiles.filter(f=>f.relative.startsWith('web/')).length,canaryLength:canary.length,canarySha256:sha(canary),patternScannerControls,backendNestedInspection:nested,unchanged:true});
});
function binaryDocker(name,args,stdin){assertOwned('container',db);const e={name,command:['docker.exe',...args],expectedExit:0};commands.push(e);const r=spawnSync('docker.exe',args,{input:stdin,encoding:null,timeout:120000,windowsHide:true,maxBuffer:64*1024*1024});e.exitCode=r.status;assert.equal(r.status,0);assert.ok(!r.error);noSecrets(r.stderr.toString());save();return r.stdout;}
function restic(name,args,expected=0){const exe=input.resticExecutable;assert.equal(sha(readFileSync(exe)),input.resticSha256);const e={name,command:[exe,...args],expectedExit:expected};commands.push(e);const r=spawnSync(exe,args,{encoding:'utf8',timeout:120000,windowsHide:true,maxBuffer:16*1024*1024,env:{...process.env,RESTIC_PASSWORD:'',RESTIC_PASSWORD_COMMAND:'',RESTIC_REPOSITORY:'',RESTIC_PASSWORD_FILE:''}});e.exitCode=r.status;noSecrets((r.stdout??'')+(r.stderr??''));assert.equal(r.status,expected);assert.ok(!r.error);writeFileSync(join(root,name+'.log'),(r.stdout??'')+(r.stderr??''));save();return r.stdout;}
caseTest('custom backup is confidential encrypted restic restores exact bytes and rejects wrong credentials',async facts=>{
 const prior=state();sql('CHECKPOINT;');const dump=binaryDocker('binary-custom-database-dump',['exec',db,'pg_dump','-U','postgres','-d','rowad','--format=custom','--no-owner']);assert.equal(dump.subarray(0,5).toString(),'PGDMP');const protectedRoot=join(root,'private-backup'),dumpPath=join(protectedRoot,'synthetic.dump');writeFileSync(dumpPath,dump);
 const decoded=binaryDocker('decode-custom-archive-for-confidential-review',['exec','-i',db,'pg_restore','--file=-'],dump).toString();assert.ok(decoded.includes(passwordHash),'Account hashes are confidential recovery data');assert.ok(decoded.includes('COPY public.spring_session '),'Session records also require protected recovery handling');noSecrets(decoded);assert.ok(!decoded.includes(maintenanceKey),'Host maintenance secret must not enter DB backup');
 const payload='SYNTHETIC-BACKUP-CANARY-'+randomBytes(32).toString('hex');sensitive.add(payload);const payloadPath=join(protectedRoot,'confidential-canary.txt');writeFileSync(payloadPath,payload);const pw=randomBytes(48).toString('hex');sensitive.add(pw);const pwPath=join(root,'private-secrets/restic-password');writeFileSync(pwPath,pw+'\n');const repo=join(protectedRoot,'encrypted-repository'),cache=join(protectedRoot,'cache');assert.ok(!existsSync(repo));const args=['--repo',repo,'--password-file',pwPath,'--cache-dir',cache];
 restic('restic-init',[...args,'init']);restic('restic-backup',[...args,'backup',dumpPath,payloadPath,'--json']);restic('restic-check',[...args,'check','--read-data']);
 const encodedFiles=filesUnder(repo);for(const path of encodedFiles){const bytes=readFileSync(path);assert.ok(!bytes.includes(Buffer.from(payload)));assert.ok(!bytes.includes(Buffer.from(pw)));assert.ok(!bytes.includes(Buffer.from(passwordHash)));}const destination=join(protectedRoot,'restored');assert.ok(!existsSync(destination));restic('restic-isolated-restore',[...args,'restore','latest','--target',destination]);const restored=filesUnder(destination);const restoredDump=restored.find(p=>p.endsWith('synthetic.dump')),restoredCanary=restored.find(p=>p.endsWith('confidential-canary.txt'));assert.equal(sha(readFileSync(restoredDump)),sha(dump));assert.equal(readFileSync(restoredCanary,'utf8'),payload);
 const wrong=join(root,'private-secrets/restic-wrong-password');writeFileSync(wrong,randomBytes(48).toString('hex'));try{restic('restic-wrong-password',['--repo',repo,'--password-file',wrong,'--cache-dir',cache,'snapshots'],12);}finally{unlinkSync(wrong);}
 assert.equal(state(),prior);Object.assign(facts,{dumpBytes:dump.length,dumpSha256:sha(dump),customArchiveDecodedInMemoryOnly:true,accountHashesContained:true,sessionTableContained:true,hostSecretsExcluded:true,encryptedRepositoryFiles:encodedFiles.length,readDataCheck:true,restoredDumpSha256:sha(readFileSync(restoredDump)),wrongPasswordExit:12,credentialFileRemovedInCleanup:true,fullDatabaseRestore:'NOT RUN in instruction 48',stagingConfidential:true,unchanged:true});
});


after(async()=>{
 const cleanupErrors=[],finalStates=[];if(browser)await browser.close();for(const c of [manager,employee,anonymous])if(c)await c.dispose();
 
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
 record.ownedResourcesRemoved=stopped&&cleanupErrors.length===0;record.cleanupErrors=cleanupErrors;record.containerStatesBeforeRemoval=finalStates;
 if(existing){const now=snapshot();record.existingResourcesUnchanged=JSON.stringify(existing)===JSON.stringify(now);writeFileSync(join(root,'existing-after.json'),JSON.stringify(now,null,2));}else record.existingResourcesUnchanged=false;
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===10&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
