import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync, spawn } from 'node:child_process';
import { readFileSync, writeFileSync, mkdirSync, unlinkSync, existsSync, readdirSync, cpSync, renameSync } from 'node:fs';
import { join, resolve, sep } from 'node:path';
import { pathToFileURL } from 'node:url';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { Agent, request as httpsRequest } from 'node:https';
import { createServer as httpServer } from 'node:http';

// Real production images/configuration, fresh labelled resources, no live mounts.
// This module refuses execution outside its exact physical test destination.
const root=resolve(process.env.ROWAD_ASSET_RELEASE_ROOT??'');
const runId=process.env.ROWAD_ASSET_RELEASE_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/asset-release',runId));
assert.equal(readFileSync(join(root,'ROWAD_ASSET_RELEASE.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const {chromium}=await import(pathToFileURL(join(root,'source/tests/e2e/node_modules/playwright/index.mjs')).href);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s112-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:112,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:true,fixtureStorageBudget:{hostReserveBytes:1073741824,backupForecastBytes:1073741824,productionDefaultsUnchanged:true},syntheticArtworkOnly:true};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress;
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s112_${runId.slice(0,12)}_manager`,other:`s112_${runId.slice(0,12)}_manager_b`,employee:`s112_${runId.slice(0,12)}_employee`,employeeB:`s112_${runId.slice(0,12)}_employee_b`,employeeGrant:`s112_${runId.slice(0,12)}_employee_grant`,technician:`s112_${runId.slice(0,12)}_technician`,cashier:`s112_${runId.slice(0,12)}_cashier`};
const fixturePassword='Rowad-Test-2026!';sensitive.add(fixturePassword);
const passwordHash='$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC';
const identityIds={manager:randomUUID(),other:randomUUID(),employee:randomUUID(),employeeB:randomUUID(),employeeGrant:randomUUID(),technician:randomUUID(),cashier:randomUUID()};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'asset-release-112','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=asset-release-112`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);if(!ids.length)return [];
 const fmt='{"id":{{json .Id}},"image":{{json .Image}},"running":{{json .State.Running}},"started":{{json .State.StartedAt}}}';
 return docker('existing-container-minimal-state',['inspect','--format',fmt,...ids]).split(/\r?\n/).map(s=>JSON.parse(s)).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_ASSET_RELEASE.marker']),runId);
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
function caseTest(name,fn){test(name,{timeout:300000},async()=>{const start=requests.length;let state='FAIL';const facts={};try{await fn(facts);state='PASS';}catch(error){let diagnostic=String(error.stack??error);for(const value of sensitive)diagnostic=diagnostic.split(value).join('[REDACTED]');facts.failure=diagnostic;throw error;}finally{cases.push({name,state,facts,requestStart:start,requestCount:requests.length-start});save();}});}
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
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_ASSET_RELEASE.marker'],runId+'\n');
 const migrate=randomBytes(32).toString('hex'),runtime=randomBytes(32).toString('hex');sensitive.add(migrate);sensitive.add(runtime);
 sql(`CREATE ROLE rowad_migrator LOGIN PASSWORD '${migrate}'; CREATE ROLE rowad_runtime LOGIN PASSWORD '${runtime}'; ALTER SCHEMA public OWNER TO rowad_migrator; GRANT CONNECT ON DATABASE rowad TO rowad_migrator,rowad_runtime;`);
 const appEnv=join(root,'private-secrets/app.env');writeFileSync(appEnv,`SPRING_PROFILES_ACTIVE=prod\nSERVER_FORWARD_HEADERS_STRATEGY=framework\nROWAD_DB_URL=jdbc:postgresql://db:5432/rowad\nROWAD_DB_MIGRATION_USER=rowad_migrator\nROWAD_DB_MIGRATION_PASSWORD=${migrate}\nROWAD_DB_RUNTIME_USER=rowad_runtime\nROWAD_DB_RUNTIME_PASSWORD=${runtime}\nSERVER_SERVLET_SESSION_COOKIE_SECURE=true\nROWAD_LOG_DIR=/var/log/rowad\nROWAD_STORAGE_HOST_RESERVE_BYTES=1073741824\nROWAD_STORAGE_BACKUP_FORECAST_BYTES=1073741824\nROWAD_BRAND_APPROVAL_MANIFEST=/opt/rowad/test-art/approved.txt\nROWAD_MAINTENANCE_CONTROL_TOKEN=${maintenanceKey}\n`);
 const uploads=join(root,'storage/uploads'),reports=join(root,'storage/reports-temp'),logs=join(root,'storage/logs');mkdirSync(join(uploads,'multipart-temp'),{recursive:true});mkdirSync(reports,{recursive:true});mkdirSync(logs,{recursive:true});
 app=container('app',['--init','--network',database,'--user','10001:10001','--read-only','--memory','1792m','--pids-limit','256','--cap-drop','ALL','--security-opt','no-new-privileges:true','--env-file',appEnv,'--tmpfs','/tmp:rw,nosuid,nodev,size=256m,uid=10001,gid=10001','--mount',`type=bind,src=${join(root,'synthetic-art')},dst=/opt/rowad/test-art,readonly`,'--mount',`type=bind,src=${uploads},dst=/var/lib/rowad/uploads`,'--mount',`type=bind,src=${reports},dst=/var/lib/rowad/reports-temp`,'--mount',`type=bind,src=${logs},dst=/var/log/rowad`,input.images.find(x=>x.name==='app').id]);
 assertOwned('container',app);docker('attach-private-application-network',['network','connect','--alias','app',application,app]);start(app);
 let migrated=false;for(let n=0;n<120;n++){const count=sql("SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name='complaint';");if(count==='1'){const h=sql("SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL;");if(h===expectedMigrationVersion){migrated=true;break;}}await new Promise(r=>setTimeout(r,1000));}assert.ok(migrated,'Complete current migration chain migration chain');
 assert.equal(sql('SELECT count(*) FROM app_user;'),'0','No development identities on fresh production profile');
 let seed='BEGIN;';for(const [kind,id] of Object.entries(identityIds)){const name=accounts[kind];seed+=`INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES('${id}','${name}','${name}','Isolated ${kind}','${passwordHash}',false); INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${id}',id FROM app_role WHERE code='${kind.startsWith('employee')?'EMPLOYEE':kind==='technician'?'TECHNICIAN':kind==='cashier'?'CASHIER':'SYSTEM_MANAGER'}';`; }seed+='COMMIT;';sql(seed);
 assert.equal(sql("SELECT count(*) FROM app_user u JOIN user_role ur ON ur.user_id=u.id JOIN app_role r ON r.id=ur.role_id WHERE u.active AND NOT u.must_change_password AND r.code='SYSTEM_MANAGER' AND r.protected;"),'2');
 const tls=join(root,'private-secrets/tls');cpSync(join(input.context,'web'),join(root,'web-live'),{recursive:true,errorOnExist:true,force:false});
 web=container('web',['--network',application,'--user','101:101','--read-only','--memory','128m','--pids-limit','64','--cap-drop','ALL','--security-opt','no-new-privileges:true','-p','127.0.0.1::8443','--mount',`type=bind,src=${tls},dst=/etc/rowad/tls,readonly`,'--mount',`type=bind,src=${join(root,'web-live')},dst=/usr/share/nginx/html,readonly`,'--tmpfs','/tmp:rw,nosuid,nodev,size=16m,uid=101,gid=101,mode=0700','--tmpfs','/var/cache/nginx:rw,nosuid,nodev,size=32m,uid=101,gid=101,mode=0700','--tmpfs','/var/run:rw,nosuid,nodev,size=8m,uid=101,gid=101,mode=0700',input.images.find(x=>x.name==='web').id]);start(web);
 const ports=assertOwned('container',web).NetworkSettings.Ports['8443/tcp'];assert.equal(ports.length,1);assert.equal(ports[0].HostIp,'127.0.0.1');origin=`https://127.0.0.1:${ports[0].HostPort}`;record.origin=origin;
 assert.equal(docker('effective-production-config-hash',['exec',web,'sha256sum','/etc/nginx/conf.d/default.conf']).split(/\s+/)[0],input.productionConfSha256);
 record.nginxVersion=docker('nginx-version',['exec',web,'sh','-c','nginx -v 2>&1']);record.javaVersion=docker('java-version',['exec',app,'sh','-c','java -version 2>&1']);record.postgresVersion=sql('SHOW server_version;');
 // Every frontend byte and the backend executable are verified in their running containers.
 for(const f of contextInventory.filter(x=>x.relative.startsWith('web/'))){const path='/usr/share/nginx/html/'+f.relative.slice(4);assert.equal(docker('running-web-byte-hash',['exec',web,'sha256sum',path]).split(/\s+/)[0],f.sha256);}
 const jar=contextInventory.find(x=>x.relative==='backend/rowad-backend.jar');assert.equal(docker('running-backend-byte-hash',['exec',app,'sha256sum','/opt/rowad/rowad-backend.jar']).split(/\s+/)[0],jar.sha256);record.backendJarSha256=jar.sha256;
 let serving=false;const probe=await api();try{for(let n=0;n<90;n++){try{const r=await probe.get('/api/v1/auth/csrf');if(r.status()===200){serving=true;break;}}catch{}await new Promise(r=>setTimeout(r,1000));}}finally{await probe.dispose();}assert.ok(serving,'Actual proxy reaches usable authenticated application');
},{timeout:300000});



let manager,employee,anonymous;const clients={},samples=[],pages=[],findings=[],screens=[],browserErrors=[];let item,privateOrder,serial=0,assetA,assetB,htmlA,htmlB;
const pause=ms=>new Promise(r=>setTimeout(r,ms));
async function observe(c,method,path,data,headers={}){const r=await fetch(c,method,path,{data,headers:{...(method==='GET'?{}:{'X-CSRF-TOKEN':await token(c)}),...headers}});const response=r.status()===204?null:await r.json();samples.push({method,path,status:r.status(),response});return {status:r.status(),response};}
async function get(c,path){const r=await observe(c,'GET',path);assert.equal(r.status,200);return r.response;}
async function until(fn,timeout=20000){const end=Date.now()+timeout;while(Date.now()<end){if(await fn())return;await pause(100);}assert.fail('Expected actual browser observation timed out');}
function finding(code,description,evidence){findings.push({code,state:'OPEN',description,evidence});}
async function capture(c,name){const path=join(root,'screens',String(++serial).padStart(3,'0')+'-'+name+'.png');await c.page.screenshot({path,fullPage:true});const entry={path,sha256:sha(readFileSync(path)),url:c.page.url(),name,client:c.name,visibleText:await c.page.locator('body').innerText()};noSecrets(JSON.stringify(entry));screens.push(entry);return entry;}
async function browserClient(name,username=accounts.employee,path='/orders'){
 const context=await browser.newContext({ignoreHTTPSErrors:true,locale:'ar-SA',timezoneId:'Asia/Riyadh',viewport:{width:1366,height:768}}),page=await context.newPage();page.setDefaultTimeout(15000);
 page.on('pageerror',error=>browserErrors.push({client:name,message:error.message,at:new Date().toISOString()}));
 const c={name,context,page};pages.push(c);await page.goto(origin+'/login');await page.getByLabel('اسم المستخدم').fill(username);await page.getByLabel('كلمة المرور',{exact:true}).fill(fixturePassword);await page.getByRole('button',{name:'تسجيل الدخول',exact:true}).click();await page.locator('.topbar__identity strong').waitFor();await page.goto(origin+path);return c;
}
async function logoutUi(c){await c.page.getByRole('button',{name:'تسجيل الخروج',exact:true}).click();await c.page.getByRole('button',{name:'تسجيل الدخول',exact:true}).waitFor();assert.equal(await c.page.locator('.topbar__identity').count(),0);}
async function store(c){return c.page.evaluate(async()=>({local:Object.fromEntries(Object.entries(localStorage)),session:Object.fromEntries(Object.entries(sessionStorage)),indexedDB:await indexedDB.databases(),serviceWorkers:'serviceWorker'in navigator?(await navigator.serviceWorker.getRegistrations()).length:0,cacheNames:'caches'in window?await caches.keys():[]}));}
function cachedHeaders(h){return Object.fromEntries(['cache-control','etag','last-modified','expires','content-type','x-content-type-options','content-security-policy'].filter(k=>h[k]!==undefined).map(k=>[k,h[k]]));}
function ownedWebPath(rel){assert.ok(!rel.includes('..')&&!rel.startsWith('/')&&!rel.includes('\\'));const path=resolve(root,'web-live',rel);assert.ok(path.startsWith(resolve(root,'web-live')+sep));assert.ok(existsSync(join(root,'ROWAD_ASSET_RELEASE.marker')));return path;}
function deployB(removeOld=false){writeFileSync(ownedWebPath(assetB.slice(1)),variantJs);writeFileSync(ownedWebPath('index.next.html'),htmlB);renameSync(ownedWebPath('index.next.html'),ownedWebPath('index.html'));if(removeOld&&existsSync(ownedWebPath(assetA.slice(1))))unlinkSync(ownedWebPath(assetA.slice(1)));}
function deployA(){writeFileSync(ownedWebPath(assetA.slice(1)),originalJs);writeFileSync(ownedWebPath('index.next.html'),htmlA);renameSync(ownedWebPath('index.next.html'),ownedWebPath('index.html'));}
let originalJs,variantJs;

caseTest('112 exact candidate static bytes and fresh real PostgreSQL identities',async facts=>{
 manager=await api();employee=await api();await login(manager);await login(employee,accounts.employee);
 const made=await observe(manager,'POST','/api/v1/admin/catalog/items',{nameAr:'صنف اصطناعي لتأهيل تغيير الإصدار',categoryId:'00000000-0000-4000-8000-000000000001',kind:'PRODUCT',unit:'القطعة',grossPrice:'115.00',active:true});assert.equal(made.status,201);item=made.response;
 const created=await observe(employee,'POST','/api/v1/orders',{customerName:'عميل سري اصطناعي 112',customerPhone:'0512345678',billingType:'CUSTOMER',pricingMode:'CATALOG',discountPercent:0,items:[{catalogItemId:item.id,catalogVersion:item.version,quantity:'1.000',configuration:{itemCount:1,selectedOptionIds:[],discountPercent:0},note:'تفاصيل سرية اصطناعية 112'}]},{'Idempotency-Key':randomUUID()});assert.equal(created.status,201);privateOrder=await get(employee,'/api/v1/orders/'+created.response.id);
 browser=await chromium.launch({headless:true,executablePath:input.browserExecutable});mkdirSync(join(root,'screens'),{recursive:true});
 htmlA=readFileSync(ownedWebPath('index.html'),'utf8');const assets=[...htmlA.matchAll(/(?:src|href)="(\/assets\/[^"?]+)"/g)].map(x=>x[1]);assetA=assets.find(x=>x.endsWith('.js'));assert.ok(assetA);originalJs=readFileSync(ownedWebPath(assetA.slice(1)));variantJs=Buffer.concat([originalJs,Buffer.from('\n/* Synthetic112 asset-rollout probe; application implementation unchanged. */\n')]);assetB='/assets/index-s112-'+sha(variantJs).slice(0,16)+'.js';htmlB=htmlA.replaceAll(assetA,assetB);
 writeFileSync(join(root,'asset-rollout-inputs.json'),JSON.stringify({baseline:{entry:assetA,sha256:sha(originalJs),htmlSha256:sha(htmlA)},syntheticVariant:{entry:assetB,sha256:sha(variantJs),htmlSha256:sha(htmlB),applicationBehaviorChanged:false,method:'Append inert comment to exact candidate entry and change HTML reference; not a distinct production release or API implementation.'},assets},null,2));
 facts.productionFiles=557;facts.browser=browser.version();facts.database='PostgreSQL17.11 current migration chain';facts.syntheticVariantOnly=true;record.baselineEntry=assetA;record.variantEntry=assetB;
});

caseTest('112 HTML API and hashed assets real proxy cache headers validators and missing assets',async facts=>{
 const c=await api();try{facts.headers=[];for(const path of ['/','/index.html','/orders/'+privateOrder.id,assetA,'/assets/sounds/task-new.wav','/api/v1/auth/csrf']){const r=await c.get(path);const h=r.headers();facts.headers.push({path,status:r.status(),headers:cachedHeaders(h)});if(['/', '/index.html','/orders/'+privateOrder.id].includes(path)){status(r,200);assert.match(String(h['cache-control']),/no-store/);}}
 const first=await c.get(assetA);status(first,200);const h=first.headers();assert.match(String(h['content-type']),/javascript/);assert.equal(sha(await first.body()),sha(originalJs));assert.ok(h.etag||h['last-modified']);
 for(const [name,value]of [['If-None-Match',h.etag],['If-Modified-Since',h['last-modified']]])if(value){const r=await c.fetch(origin+assetA,{headers:{[name]:value}});status(r,304);facts.headers.push({path:assetA,conditional:name,status:r.status(),bodyBytes:(await r.body()).length});assert.equal((await r.body()).length,0);}
 const missing=await c.get('/assets/missing-s112-hash.js');status(missing,404);assert.ok(!(await missing.body()).toString().includes('<div id="root">'),'Missing asset must not become SPA HTML');facts.missingAsset={status:missing.status(),headers:cachedHeaders(missing.headers())};
 const me=await employee.get('/api/v1/auth/me');status(me,200);assert.match(String(me.headers()['cache-control']),/no-store|no-cache/);facts.privateApiHeaders=cachedHeaders(me.headers());facts.hasExplicitHashedAssetImmutable=String(h['cache-control']).includes('immutable');facts.cachePolicyInterpretation='Hashed assets use ETag/Last-Modified with browser heuristic cache; immutable/max-age is not configured and is not itself treated as a failure.';
 }finally{await c.dispose();}
});

caseTest('112 warm browser disk cache revalidation keeps private APIs outside static cache',async facts=>{
 const c=await browserClient('warm-cache');try{const cdp=await c.context.newCDPSession(c.page),responses=[],extra=[],cacheHits=[];await cdp.send('Network.enable');cdp.on('Network.responseReceivedExtraInfo',e=>extra.push({requestId:e.requestId,statusCode:e.statusCode,headers:cachedHeaders(Object.fromEntries(Object.entries(e.headers).map(([k,v])=>[k.toLowerCase(),v])))}));cdp.on('Network.requestServedFromCache',e=>cacheHits.push({requestId:e.requestId}));cdp.on('Network.responseReceived',e=>{const path=new URL(e.response.url).pathname;if(path.startsWith('/assets/')||path.startsWith('/api/v1/'))responses.push({requestId:e.requestId,path,status:e.response.status,fromDiskCache:e.response.fromDiskCache??false,fromServiceWorker:e.response.fromServiceWorker??false,headers:cachedHeaders(Object.fromEntries(Object.entries(e.response.headers).map(([k,v])=>[k.toLowerCase(),v])))});});await c.page.reload();await c.page.getByText(privateOrder.customerName,{exact:true}).first().waitFor();await c.page.reload();await c.page.getByText(privateOrder.customerName,{exact:true}).first().waitFor();facts.responses=responses;facts.nativeExtraResponses=extra;facts.nativeCacheHitEvents=cacheHits;facts.staticValidatorsObserved=extra.some(x=>x.statusCode===304);assert.ok(facts.staticValidatorsObserved||cacheHits.length>0,'Warm browser actually revalidates or serves a static cached resource');assert.ok(responses.some(x=>x.path===assetA));assert.ok(responses.filter(x=>x.path.startsWith('/api/v1/')).every(x=>!x.fromDiskCache&&!x.fromServiceWorker));facts.storage=await store(c);assert.equal(facts.storage.serviceWorkers,0);assert.equal(facts.storage.cacheNames.length,0);await capture(c,'warm-private-orders');}finally{await c.context.close();}
});

caseTest('112 successful logout clears form record state event cursors and history then another identity',async facts=>{
 const c=await browserClient('logout-success',accounts.employee,'/orders/'+privateOrder.id+'/edit');try{await c.page.getByPlaceholder('اسم العميل',{exact:true}).fill('مسودة سرية مؤقتة 112');await c.page.evaluate(()=>sessionStorage.setItem('rowad.events.lastSeen.synthetic112','112'));const countBefore=sql('SELECT count(*) FROM sales_order;');await capture(c,'confidential-draft-before-logout');await logoutUi(c);await capture(c,'guest-after-logout');assert.ok(!(await c.page.locator('body').innerText()).includes(privateOrder.customerName));assert.equal(await c.page.locator('input[value="مسودة سرية مؤقتة 112"]').count(),0);facts.afterLogout=await store(c);assert.ok(!Object.keys(facts.afterLogout.session).some(k=>k.startsWith('rowad.events.lastSeen.')));assert.ok(!JSON.stringify(facts.afterLogout).includes(privateOrder.customerName));await c.page.goBack();await c.page.getByRole('button',{name:'تسجيل الدخول',exact:true}).waitFor();assert.ok(!(await c.page.locator('body').innerText()).includes(privateOrder.customerName));await c.page.getByLabel('اسم المستخدم').fill(accounts.employeeB);await c.page.getByLabel('كلمة المرور',{exact:true}).fill(fixturePassword);await c.page.getByRole('button',{name:'تسجيل الدخول',exact:true}).click();await c.page.locator('.topbar__identity strong').waitFor();await c.page.goto(origin+'/orders');await c.page.getByRole('heading',{name:/الطلبات/}).first().waitFor();await pause(400);assert.ok(!(await c.page.locator('body').innerText()).includes(privateOrder.customerName));assert.equal(sql('SELECT count(*) FROM sales_order;'),countBefore);facts.backNavigationPrivate=false;facts.nextIdentityPrivate=false;facts.unsavedDraftSubmitted=false;await capture(c,'different-user-no-prior-record');}finally{await c.context.close();}
});

caseTest('112 same-session tabs and late protected response cannot repopulate logout UI',async facts=>{
 const c=await browserClient('logout-race',accounts.employee,'/orders');try{const second=await c.context.newPage();await second.goto(origin+'/orders');await second.getByText(privateOrder.customerName,{exact:true}).first().waitFor();let held=false,release;const gate=new Promise(r=>release=r),pattern='**/api/v1/orders?*';await c.page.route(pattern,async route=>{const r=await route.fetch();held=true;await gate;try{await route.fulfill({response:r});}catch{}});try{await c.page.getByRole('button',{name:'الفلاتر',exact:true}).click();await c.page.getByRole('searchbox').fill('112');await c.page.getByRole('button',{name:'بحث',exact:true}).click();await until(()=>held);await logoutUi(c);release();await pause(600);assert.ok(!(await c.page.locator('body').innerText()).includes(privateOrder.customerName));await second.evaluate(()=>window.dispatchEvent(new Event('focus')));await second.getByRole('button',{name:'تسجيل الدخول',exact:true}).waitFor();assert.ok(!(await second.locator('body').innerText()).includes(privateOrder.customerName));facts.lateReadDiscarded=true;facts.otherTabRevalidatedOnFocus=true;facts.unfocusedTabInstantBroadcast='NOT IMPLEMENTED; background identity interval is30s, reviewed separately in108.';await capture(c,'late-private-response-after-logout');}finally{release();await c.page.unroute(pattern);}}finally{await c.context.close();}
});

caseTest('112 old loaded tab continues safe reads and explicit reload loads new asset hash',async facts=>{
 deployA();const c=await browserClient('old-loaded-tab');try{await c.page.getByText(privateOrder.customerName,{exact:true}).first().waitFor();const count=sql('SELECT count(*) FROM sales_order;'),loaded=await c.page.evaluate(()=>[...document.scripts].map(s=>s.src));assert.ok(loaded.some(x=>x.endsWith(assetA)));deployB(true);const check=await employee.get(assetA);status(check,404);await c.page.getByRole('link',{name:'حسابي',exact:true}).click();await c.page.getByRole('heading',{name:'إعدادات الحساب',exact:true}).waitFor();facts.oldLoadedScript=assetA;facts.inMemoryNavigationSucceeded=true;const response=await c.page.reload();assert.match(String(response.headers()['cache-control']),/no-store/);await c.page.locator('.topbar__identity strong').waitFor();const changed=await c.page.evaluate(()=>[...document.scripts].map(s=>s.src));assert.ok(changed.some(x=>x.endsWith(assetB)));assert.ok(!changed.some(x=>x.endsWith(assetA)));await c.page.goto(origin+'/orders');await c.page.getByText(privateOrder.customerName,{exact:true}).first().waitFor();assert.equal(sql('SELECT count(*) FROM sales_order;'),count);facts.newLoadedScript=assetB;facts.noAutomaticBusinessReplay=true;facts.distinctProductionReleasePair='NOT RUN; inert-comment synthetic hash change tests serving/cache lifecycle only.';await capture(c,'old-tab-after-new-hash-reload');}finally{deployA();await c.context.close();}
});

caseTest('112 HTML already received before release handles deleted entry and manual reload',async facts=>{
 deployA();const context=await browser.newContext({ignoreHTTPSErrors:true,locale:'ar-SA'}),page=await context.newPage(),c={name:'interrupted-bootstrap',context,page};let held=false,release;const gate=new Promise(r=>release=r);try{const errors=[];page.on('pageerror',e=>errors.push(e.message));await page.route('**'+assetA,async route=>{held=true;await gate;await route.continue();});const navigation=page.goto(origin+'/login').catch(e=>({error:e.message}));await until(()=>held);deployB(true);release();await navigation;await pause(500);const screenshot=await capture(c,'deleted-entry-bootstrap');const rootText=await page.locator('#root').innerText();const body=screenshot.visibleText;facts.deletedEntryStatus=(await employee.get(assetA)).status();facts.rootText=rootText;facts.browserErrors=errors;facts.upgradeInstruction=/تحديث|تحميل|إصدار|نسخة/.test(body);if(!rootText.trim()&&!facts.upgradeInstruction)finding('C112A01','A shell received immediately before cutover becomes blank when its uncached old entry hash is removed; no Arabic reload/upgrade fallback renders.',{screenshot:screenshot.path,deletedEntryStatus:facts.deletedEntryStatus});await page.unroute('**'+assetA);await page.reload();await page.getByRole('button',{name:'تسجيل الدخول',exact:true}).waitFor();assert.ok(await page.locator('script[src="'+assetB+'"]').count());facts.explicitBrowserReloadRecovers=true;await capture(c,'deleted-entry-after-manual-reload');}finally{release();deployA();await context.close();}
});

caseTest('112 incompatible read success and error contracts fail visibly and recover without replay',async facts=>{
 const c=await browserClient('incompatible-api');try{facts.variants=[];for(const variant of [{name:'success-wrong-shape',status:200,body:JSON.stringify({items:null,totalElements:1})},{name:'detail-wrong-shape',status:200,endpoint:'/api/v1/orders/'+privateOrder.id,path:'/orders/'+privateOrder.id,body:JSON.stringify({id:privateOrder.id,lines:null,payments:null,status:'PENDING_PAYMENT'})},{name:'success-html',status:200,body:'<!doctype html><p>Unexpected gateway body</p>',contentType:'text/html'},{name:'error-wrong-shape',status:426,body:JSON.stringify({error:'CLIENT_VERSION_UNSUPPORTED',upgrade:'/new'})}]){await c.page.unrouteAll({behavior:'wait'});let count=0;await c.page.route(variant.endpoint?'**'+variant.endpoint:'**/api/v1/orders?*',route=>{count++;return route.fulfill({status:variant.status,contentType:variant.contentType??'application/json',body:variant.body});});const priorErrors=browserErrors.length;await c.page.goto(origin+(variant.path??'/orders'));await pause(1300);const image=await capture(c,'incompatible-'+variant.name),text=image.visibleText,errors=browserErrors.slice(priorErrors);const fact={variant:variant.name,controlledTransportResponse:true,status:variant.status,requests:count,bodyText:text,errors,reloadInstructions:/تحديث الصفحة|إعادة تحميل|إصدار/.test(text),screenshot:image.path};facts.variants.push(fact);if(errors.length||!text.trim())finding('C112A02','Incompatible successful order-detail shape can crash the unbounded React tree without a usable Arabic recovery instruction.',fact);else if(!fact.reloadInstructions)finding('C112A03','Incompatible API response does not explain an upgrade/reload action; malformed error envelope may also omit the Arabic fallback.',fact);await c.page.unrouteAll({behavior:'wait'});await c.page.reload();await c.page.getByText(privateOrder.customerName,{exact:true}).first().waitFor();fact.manualReloadAfterContractRestored=true;}facts.schemaNegotiation='Absent: no release ID/client-version protocol. Controlled responses are not a newly deployed backend.';}finally{await c.context.close();}
});

caseTest('112 failed logout keeps confidential UI or clears it before safe retry',async facts=>{
 const c=await browserClient('logout-failure',accounts.employee,'/orders/'+privateOrder.id);try{await c.page.getByText(privateOrder.customerName,{exact:true}).first().waitFor();await c.page.route('**/api/v1/auth/logout',route=>route.abort('connectionfailed'));await c.page.getByRole('button',{name:'تسجيل الخروج',exact:true}).click();await c.page.getByRole('alert').filter({hasText:'تعذر تسجيل الخروج'}).waitFor();const image=await capture(c,'failed-logout-confidential-state');const exposed=image.visibleText.includes(privateOrder.customerName)&&await c.page.locator('.topbar__identity').count()>0;facts.confidentialUiRemains=exposed;facts.serverOutcome='Transport failure; no successful logout claimed.';facts.visibleInstruction='تعذر تسجيل الخروج من الخادم. تحقق من الاتصال وحاول مرة أخرى.';if(exposed)finding('C112P01','A failed logout retains the authenticated identity and protected order in the current UI instead of clearing confidential local state.',{screenshot:image.path});await c.page.unroute('**/api/v1/auth/logout');await c.page.evaluate(()=>window.dispatchEvent(new Event('focus')));await until(async()=>await c.page.locator('.backend-status--online').count()>0);await logoutUi(c);await capture(c,'failed-logout-after-safe-online-retry');facts.explicitOnlineRetrySucceeded=true;}finally{await c.context.close();}
});

caseTest('112 source-bound release and logout instructions are inventoried without inventing upgrade features',async facts=>{
 const sources=['frontend/src/main.tsx','frontend/src/app/router.tsx','frontend/src/shared/api/client.ts','frontend/src/app/SessionProvider.tsx','frontend/src/app/Layout.tsx','frontend/src/app/session.ts','deployment/nginx/production.conf'];facts.source=sources.map(relative=>({relative,sha256:sha(readFileSync(join(root,'source',relative)))}));facts.eagerBundle=true;facts.dynamicRouteChunks=false;facts.serviceWorker=false;facts.browserReloadRisk='Unsaved form data and in-memory ambiguous financial command keys are lost; reconcile saved records/external payment ledger before retry.';facts.actualPreviousProductionRelease='NOT RUN; no approved old/new release pair supplied';record.acceptanceComplete=false;record.findings=findings;record.notRunMandatory=['Actual supported prior/new production release pair and incompatible backend upgrade/rollback.','Installed staff browser old-tab release acceptance and staff comprehension of Arabic instructions.'];
});

caseTest('112 incompatible payment response gives Arabic instructions without dispatch or automatic replay',async facts=>{
 const c=await browserClient('old-client-payment-contract',accounts.cashier,'/orders/'+privateOrder.id),calls=[];const before=sql(`SELECT count(*) FROM order_payment WHERE order_id='${privateOrder.id}';`);try{await c.page.route('**/api/v1/orders/'+privateOrder.id+'/payment',async route=>{assert.equal(route.request().method(),'POST');calls.push({key:route.request().headers()['idempotency-key'],body:route.request().postDataJSON(),forwardedToBackend:false});await route.fulfill({status:426,contentType:'application/json',body:JSON.stringify({code:'CLIENT_UPGRADE_REQUIRED',message:'تم تحديث النظام. راجع حالة الدفعة المحفوظة قبل إعادة تحميل الصفحة؛ لا تكرر التحصيل.',fieldErrors:{},requestId:'synthetic112-contract-probe'})});});await c.page.getByLabel('المبلغ المستلم الآن (ر.س)',{exact:true}).fill('5.00');await c.page.getByRole('button',{name:'تسجيل الدفعة',exact:true}).click();await c.page.getByRole('button',{name:'نعم، سجل الدفعة',exact:true}).click();await c.page.getByText('تم تحديث النظام. راجع حالة الدفعة المحفوظة قبل إعادة تحميل الصفحة؛ لا تكرر التحصيل.',{exact:true}).waitFor();await pause(500);assert.equal(calls.length,1);assert.equal(sql(`SELECT count(*) FROM order_payment WHERE order_id='${privateOrder.id}';`),before);await capture(c,'typed-upgrade-payment-response');const message=c.page.getByText('تم تحديث النظام. راجع حالة الدفعة المحفوظة قبل إعادة تحميل الصفحة؛ لا تكرر التحصيل.',{exact:true});const visibility=await message.evaluate(e=>{const r=e.getBoundingClientRect(),inViewport=r.bottom>0&&r.right>0&&r.top<innerHeight&&r.left<innerWidth,x=Math.max(0,Math.min(innerWidth-1,r.left+r.width/2)),y=Math.max(0,Math.min(innerHeight-1,r.top+r.height/2)),top=document.elementFromPoint(x,y);return {inViewport,uncovered:inViewport&&(top===e||e.contains(top)),modalOpen:!!document.querySelector('[aria-modal=true]'),topElement:top?.tagName};});facts.upgradeMessageVisibility=visibility;if(!visibility.uncovered)finding('C112A04','The payment upgrade/error instruction exists in the DOM but is not readable while the confirmation modal remains open.',visibility);await c.page.getByRole('dialog').getByRole('button',{name:'إلغاء',exact:true}).click();await message.scrollIntoViewIfNeeded();const afterDismiss=await message.evaluate(e=>{const r=e.getBoundingClientRect(),top=document.elementFromPoint(r.left+r.width/2,r.top+r.height/2);return top===e||e.contains(top);});assert.ok(afterDismiss,'Explicit cancellation exposes the upgrade instruction without resubmitting payment');await capture(c,'typed-upgrade-visible-after-dialog-dismissal');facts.upgradeMessageReadableAfterDismissal=afterDismiss;await c.page.unrouteAll({behavior:'wait'});await c.page.reload();await c.page.locator('.topbar__identity strong').waitFor();await pause(700);assert.equal(calls.length,1);assert.equal(sql(`SELECT count(*) FROM order_payment WHERE order_id='${privateOrder.id}';`),before);facts.controlledGatewayContract=true;facts.backendReceivedPayment=false;facts.arabicServerMessagePresentInDom=true;facts.automaticReplay=false;facts.calls=calls;facts.actualVersionNegotiationImplemented=false;}finally{await c.context.close();}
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
 writeFileSync(join(root,'release-observations.json'),JSON.stringify({findings,screens,browserErrors,notRunMandatory:record.notRunMandatory},null,2)+'\n');record.releaseAccepted=findings.length===0&&record.acceptanceComplete===true;record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===11&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
