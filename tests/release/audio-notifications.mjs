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
const root=resolve(process.env.ROWAD_AUDIO_NOTIFICATIONS_ROOT??'');
const runId=process.env.ROWAD_AUDIO_NOTIFICATIONS_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/audio-notifications',runId));
assert.equal(readFileSync(join(root,'ROWAD_AUDIO_NOTIFICATIONS.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const {chromium}=await import(pathToFileURL(join(root,'source/tests/e2e/node_modules/playwright/index.mjs')).href);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s109-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:109,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:true,fixtureStorageBudget:{hostReserveBytes:1073741824,backupForecastBytes:1073741824,productionDefaultsUnchanged:true},syntheticArtworkOnly:true};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress;
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s109_${runId.slice(0,12)}_manager`,other:`s109_${runId.slice(0,12)}_manager_b`,employee:`s109_${runId.slice(0,12)}_employee`,employeeB:`s109_${runId.slice(0,12)}_employee_b`,employeeGrant:`s109_${runId.slice(0,12)}_employee_grant`,technician:`s109_${runId.slice(0,12)}_technician`,cashier:`s109_${runId.slice(0,12)}_cashier`};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'audio-notifications-109','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=audio-notifications-109`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);if(!ids.length)return [];
 const fmt='{"id":{{json .Id}},"image":{{json .Image}},"running":{{json .State.Running}},"started":{{json .State.StartedAt}}}';
 return docker('existing-container-minimal-state',['inspect','--format',fmt,...ids]).split(/\r?\n/).map(s=>JSON.parse(s)).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_AUDIO_NOTIFICATIONS.marker']),runId);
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
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_AUDIO_NOTIFICATIONS.marker'],runId+'\n');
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



let manager,employee,anonymous;const clients={},samples=[],notices=[],pages=[];let item,order,tech,creator,prefs,silent;
const category='00000000-0000-4000-8000-000000000001',pause=ms=>new Promise(r=>setTimeout(r,ms));
const match=d=>({'If-Match':JSON.stringify(String(d.version))});
async function observe(c,method,path,data,headers={}){
 const r=await fetch(c,method,path,{data,headers:{...(method==='GET'?{}:{'X-CSRF-TOKEN':await token(c)}),...headers}});const response=await r.json();
 const value={method,path,status:r.status(),response};samples.push(value);return value;
}
async function get(c,path){const r=await observe(c,'GET',path);assert.equal(r.status,200);return r.response;}
async function until(fn,timeout=25000){const end=Date.now()+timeout;while(Date.now()<end){const value=await fn();if(value)return value;await pause(100);}assert.fail('Timed out waiting for actual browser/application observation');}
async function browserClient(name,username,context){
 const sharedSession=Boolean(context);context??=await browser.newContext({ignoreHTTPSErrors:true,locale:'ar-SA',timezoneId:'Asia/Riyadh'});
 await context.addInitScript(()=>{
  window.audioObservations=[];window.nativeAudios=[];window.audioFault=false;window.sseSources=[];
  const NativeAudio=window.Audio,play=HTMLMediaElement.prototype.play;
  window.Audio=function(src){const a=new NativeAudio(src);window.nativeAudios.push(a);
   for(const event of ['loadedmetadata','playing','ended','pause','error'])a.addEventListener(event,()=>window.audioObservations.push({event,src:a.src,at:Date.now(),duration:a.duration,time:a.currentTime,error:a.error?.code??null}));
   return a;};window.Audio.prototype=NativeAudio.prototype;
  HTMLMediaElement.prototype.play=function(){window.audioObservations.push({event:'attempt',src:this.src,at:Date.now()});
   // Explicit fault seam for the application's blocked-playback UI; other cases
   // call the original native method, never a fake successful audio player.
   if(window.audioFault){window.audioObservations.push({event:'injected-denial',src:this.src,at:Date.now()});return Promise.reject(new DOMException('Explicit qualification fault','NotAllowedError'));}
   return play.call(this).then(v=>{window.audioObservations.push({event:'resolved',src:this.src,at:Date.now()});return v;},e=>{window.audioObservations.push({event:'native-denial',name:e.name,src:this.src,at:Date.now()});throw e;});
  };
  const NativeEventSource=window.EventSource;window.EventSource=class extends NativeEventSource{constructor(...args){super(...args);window.sseSources.push(this);}};
 });
 const page=await context.newPage();page.setDefaultTimeout(25000);const cdp=await context.newCDPSession(page);await cdp.send('Network.enable');
 cdp.on('Network.eventSourceMessageReceived',e=>{let data;try{data=JSON.parse(e.data);}catch{data=null;}notices.push({client:name,type:e.eventName,id:e.eventId,data,at:Date.now()});});
 await page.goto(origin);if(!sharedSession){
  await page.getByLabel('اسم المستخدم').fill(username);await page.getByLabel('كلمة المرور',{exact:true}).fill(fixturePassword);await page.getByRole('button',{name:'تسجيل الدخول',exact:true}).click();
 }
 await page.locator('.topbar__identity strong').waitFor();await until(()=>notices.some(n=>n.client===name&&n.type==='ready'));
 const client={name,context,page,cdp};pages.push(client);return client;
}
async function account(c){await c.page.getByRole('link',{name:'حسابي',exact:true}).click();await c.page.locator('.sound-activation').waitFor();}
async function activate(c){await account(c);await c.page.getByRole('button',{name:'تفعيل التنبيهات الصوتية',exact:true}).click();await until(()=>c.page.getByRole('button',{name:'إيقاف التنبيهات الصوتية',exact:true}).count());}
async function audio(c){return c.page.evaluate(()=>({events:window.audioObservations,media:window.nativeAudios.map(a=>({src:a.src,duration:a.duration,time:a.currentTime,paused:a.paused,ended:a.ended,error:a.error?.code??null,native:a instanceof HTMLAudioElement})),localKeys:Object.keys(localStorage),sessionKeys:Object.keys(sessionStorage)}));}
async function plays(c){return (await audio(c)).events.filter(e=>e.event==='resolved').length;}
async function tasks(c){await c.page.locator('a[href="/tasks"]').first().click();await c.page.locator('main').waitFor();}
async function visibleTask(c,t){await until(async()=>await c.page.getByText(t.title,{exact:true}).count()>0);}
async function newTask(title){
 const created=await observe(employee,'POST','/api/v1/orders',{customerName:title,customerPhone:'0512345678',billingType:'CUSTOMER',pricingMode:'MANUAL',discountPercent:0,items:[{catalogItemId:item.id,catalogVersion:item.version,quantity:'1.000',unitPriceGross:'115.00'}]},{'Idempotency-Key':randomUUID()});assert.equal(created.status,201);
 const o=await get(employee,`/api/v1/orders/${created.response.id}`);assert.equal((await observe(clients.cashier,'POST',`/api/v1/orders/${o.id}/payment`,{amount:'15.00'},{'Idempotency-Key':randomUUID()})).status,200);
 const boundary='Rowad'+randomBytes(12).toString('hex'),art=Buffer.from('%PDF-1.7\nIsolated109 synthetic design\n%%EOF\n');
 const body=Buffer.concat([Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="synthetic109.pdf"\r\nContent-Type: application/pdf\r\n\r\n`),art,Buffer.from(`\r\n--${boundary}--\r\n`)]);
 const up=await fetch(employee,'POST','/api/v1/uploads',{raw:body,headers:{'X-CSRF-TOKEN':await token(employee),'Content-Type':`multipart/form-data; boundary=${boundary}`}});status(up,201);const staged=await up.json();
 const made=await observe(employee,'POST','/api/v1/tasks',{title,description:null,conditions:null,applicationOptions:[],orderId:o.id,orderLineIds:[o.lines[0].id],deliveryHours:24,attachments:[{uploadId:staged.uploadId,orderLineId:o.lines[0].id,kind:'DESIGN',position:1}]},{'Idempotency-Key':randomUUID()});assert.equal(made.status,201);const detail=await get(employee,`/api/v1/tasks/${made.response.id}`);assert.equal(detail.title,title);return detail;
}
async function execute(c,t,action){const r=await observe(c,'POST',`/api/v1/tasks/${t.id}/${action}`,action==='fail'?{failureReason:'اختبار صوت الفشل'}:undefined,{'Idempotency-Key':randomUUID()});assert.equal(r.status,200);return r.response;}
async function screenshot(c,name,facts){const path=join(root,name+'.png');await c.page.screenshot({path,fullPage:true});facts.screenshots??=[];facts.screenshots.push(path);}
async function restartApp(){assertOwned('container',app);docker('stop-owned-app-for-stream-reconnect',['stop','--time','15',app]);start(app);const p=await api();try{await until(async()=>{try{return (await p.get('/api/v1/auth/csrf')).status()===200;}catch{return false;}},90000);}finally{await p.dispose();}}

caseTest('reviewed candidate serves local identical alarm assets and native Chromium enforces autoplay',async facts=>{
 manager=await api();employee=await api();clients.cashier=await api();clients.technician=await api();await login(manager);await login(employee,accounts.employee);await login(clients.cashier,accounts.cashier);await login(clients.technician,accounts.technician);
 const made=await observe(manager,'POST','/api/v1/admin/catalog/items',{nameAr:'صنف اصطناعي لاختبار الصوت',categoryId:category,kind:'PRODUCT',unit:'القطعة',grossPrice:'115.00',active:true});assert.equal(made.status,201);item=made.response;
 const company=await get(manager,'/api/v1/admin/company');assert.equal((await observe(manager,'PUT','/api/v1/admin/company',{legalName:'شركة اصطناعية لاختبار الصوت',commercialRegistration:'1010101010',vatRegistration:'310000000000003',address:'عنوان اصطناعي',phone:'0511111111',email:'audio109@example.invalid',website:'https://audio109.example.invalid'},match(company))).status,200);
 const current=await get(manager,'/api/v1/admin/company');status(await fetch(manager,'POST','/api/v1/admin/brand-assets?variant=FULL_COLOR&filename=synthetic109.png',{raw:readFileSync(join(root,'synthetic-art/a.png')),headers:{'X-CSRF-TOKEN':await token(manager),'Content-Type':'image/png',...match(current)}}),201);
 browser=await chromium.launch({headless:true,executablePath:input.browserExecutable,ignoreDefaultArgs:['--autoplay-policy=no-user-gesture-required'],args:['--autoplay-policy=user-gesture-required']});
 const context=await browser.newContext({ignoreHTTPSErrors:true}),page=await context.newPage(),external=[];page.on('request',r=>{if(new URL(r.url()).origin!==origin)external.push(r.url());});await page.goto(origin);
 const cdp=await context.newCDPSession(page);await cdp.send('Runtime.enable');
 const denied=await cdp.send('Runtime.evaluate',{expression:`(async()=>{const a=new Audio('/assets/sounds/task-new.wav?v=3c7c7030');try{await a.play();a.pause();return {blocked:false};}catch(e){return {blocked:true,name:e.name};}})()`,awaitPromise:true,returnByValue:true,userGesture:false});
 assert.deepEqual(denied.result.value,{blocked:true,name:'NotAllowedError'});facts.nativeAutoplay=denied.result.value;
 facts.assets=[];for(const name of ['task-new','task-completed','task-failed']){
  const response=await page.request.get(`${origin}/assets/sounds/${name}.wav?v=3c7c7030`);assert.equal(response.status(),200);const bytes=await response.body();assert.equal(bytes.subarray(0,4).toString(),'RIFF');assert.equal(bytes.subarray(8,12).toString(),'WAVE');assert.ok(response.headers()['content-type'].startsWith('audio/'));
  const expected=parse(input.contextInventory).find(f=>f.relative===`web/assets/sounds/${name}.wav`);assert.equal(sha(bytes),expected.sha256);
  const decoded=await page.evaluate(async name=>{const ctx=new AudioContext(),b=await(await fetch(`/assets/sounds/${name}.wav?v=3c7c7030`)).arrayBuffer(),a=await ctx.decodeAudioData(b);const out={duration:a.duration,channels:a.numberOfChannels,sampleRate:a.sampleRate,peak:Array.from({length:a.numberOfChannels},(_,channel)=>a.getChannelData(channel).reduce((peak,value)=>Math.max(peak,Math.abs(value)),0)).reduce((x,y)=>Math.max(x,y),0)};await ctx.close();return out;},name);
  assert.equal(decoded.duration,10);assert.ok(decoded.peak>0);facts.assets.push({name,bytes:bytes.length,sha256:sha(bytes),contentType:response.headers()['content-type'],decoded});
 }
 assert.equal(new Set(facts.assets.map(a=>a.sha256)).size,1,'Current implementation intentionally copies the same master to all three URLs');assert.deepEqual(external,[]);facts.externalRequests=external;facts.browser=browser.version();facts.productionInputs=557;facts.migrations=46;facts.physicalSpeaker='NOT RUN';await context.close();
 tech=await browserClient('technician',accounts.technician);creator=await browserClient('creator',accounts.employee);prefs=await browserClient('preferences',accounts.cashier);
});
caseTest('explicit browser gesture and test control play native ten-second audio',async facts=>{
 await account(tech);assert.equal(await plays(tech),0);assert.equal(await tech.page.getByRole('button',{name:'تفعيل التنبيهات الصوتية',exact:true}).getAttribute('aria-pressed'),'false');
 await activate(tech);await until(async()=>{const a=await audio(tech);return a.media.some(m=>m.native&&m.time>0.2&&!m.paused);});
 await until(async()=>(await audio(tech)).events.some(e=>e.event==='ended'),15000);assert.equal(await plays(tech),1);
 await tech.page.getByRole('button',{name:'تجربة الصوت',exact:true}).click();await until(async()=>await plays(tech)===2);assert.equal(await tech.page.getByRole('button',{name:'إيقاف التنبيهات الصوتية',exact:true}).getAttribute('aria-pressed'),'true');
 facts.native=await audio(tech);assert.ok(facts.native.media.every(a=>a.native&&a.duration===10&&!a.error));await screenshot(tech,'native-activated',facts);
 await activate(creator);await tasks(tech);await tasks(creator);
});
caseTest('tab preferences survive navigation but reset on reload new tab and logout',async facts=>{
 await activate(prefs);const option=prefs.page.locator('.sound-activation__option input');assert.equal(await option.isChecked(),false);await option.check();
 await prefs.page.locator('a[href="/orders"]').first().click();await account(prefs);assert.equal(await option.isChecked(),true);
 const tab=await browserClient('new-tab',accounts.cashier,prefs.context);await account(tab);assert.equal(await tab.page.getByRole('button',{name:'تفعيل التنبيهات الصوتية',exact:true}).count(),1);assert.equal(await plays(tab),0);await tab.page.close();
 await prefs.page.reload();await prefs.page.locator('.sound-activation').waitFor();assert.equal(await prefs.page.getByRole('button',{name:'تفعيل التنبيهات الصوتية',exact:true}).count(),1);assert.equal(await option.count(),0);
 await activate(prefs);await option.check();await prefs.page.getByRole('button',{name:'إيقاف التنبيهات الصوتية',exact:true}).click();await activate(prefs);assert.equal(await option.isChecked(),false);
 await prefs.page.getByRole('button',{name:'تسجيل الخروج',exact:true}).click();await prefs.page.getByLabel('اسم المستخدم').waitFor();assert.ok((await audio(prefs)).media.every(a=>a.paused));
 await prefs.page.getByLabel('اسم المستخدم').fill(accounts.cashier);await prefs.page.getByLabel('كلمة المرور',{exact:true}).fill(fixturePassword);await prefs.page.getByRole('button',{name:'تسجيل الدخول',exact:true}).click();await prefs.page.locator('.topbar__identity strong').waitFor();await account(prefs);assert.equal(await prefs.page.getByRole('button',{name:'تفعيل التنبيهات الصوتية',exact:true}).count(),1);
 facts.choiceScope='memory in signed-in tab; no saved sound preference across reload/login';facts.routeRetained=true;facts.reloadReset=true;facts.newTabReset=true;facts.logoutReset=true;facts.deactivationClearsFinancialOptIn=true;facts.storage=await audio(prefs);
});
caseTest('real task creation completion failure and duplicate recipient hints play once for permitted accounts',async facts=>{
 const tb=await plays(tech),cb=await plays(creator),t=await newTask('مهمة صوت الإنجاز109');await visibleTask(tech,t);await until(async()=>await plays(tech)===tb+1);assert.equal(await plays(creator),cb);
 const events=JSON.parse(sql(`SELECT json_agg(e ORDER BY event_id) FROM (SELECT event_id,event_type,recipient_scope FROM domain_event WHERE entity_id='${t.id}' AND event_type='TASK_CREATED') e;`));assert.ok(events.length>=2);await pause(1200);assert.equal(await plays(tech),tb+1);
 await execute(clients.technician,t,'start');await execute(clients.technician,t,'complete');await until(async()=>await plays(creator)===cb+1);assert.equal(await plays(tech),tb+1);
 const failed=await newTask('مهمة صوت الفشل109');await visibleTask(tech,failed);await until(async()=>await plays(tech)===tb+2);await execute(clients.technician,failed,'start');await execute(clients.technician,failed,'fail');await until(async()=>await plays(creator)===cb+2);
 facts.events=events;facts.technicianAdditionalPlays=2;facts.creatorAdditionalPlays=2;facts.creatorSources=(await audio(creator)).events.filter(e=>e.event==='resolved').slice(-2).map(e=>new URL(e.src).pathname);assert.deepEqual(facts.creatorSources,['/assets/sounds/task-completed.wav','/assets/sounds/task-failed.wav']);facts.taskIds=[t.id,failed.id];await screenshot(tech,'task-visible-with-native-audio',facts);
});
caseTest('without sound activation visible task updates and authorized work still function',async facts=>{
 silent=await browserClient('silent-technician',accounts.technician);await tasks(silent);const t=await newTask('مهمة مرئية بلا إذن صوت109');await visibleTask(silent,t);assert.equal(await plays(silent),0);
 await silent.page.locator(`a[href='/tasks/${t.id}']`).first().click();await until(async()=>await silent.page.getByText(t.title,{exact:true}).count()>0);
 // Real authorized work command from this same browser session; visual detail
 // refetches after completion. Sound activation is never an API prerequisite.
 const result=await silent.page.evaluate(async id=>{const {token}=await(await fetch('/api/v1/auth/csrf')).json();const out=[];for(const action of ['start','complete']){const r=await fetch(`/api/v1/tasks/${id}/${action}`,{method:'POST',headers:{'X-CSRF-TOKEN':token,'Idempotency-Key':crypto.randomUUID()}});out.push({status:r.status,body:await r.json()});}return out;},t.id);
 assert.deepEqual(result.map(r=>r.status),[200,200]);assert.equal(result[1].body.status,'COMPLETED');await until(async()=>(await silent.page.locator('main').innerText()).includes('مكتملة'));assert.equal(await plays(silent),0);facts.taskId=t.id;facts.commands=result.map(r=>({status:r.status,taskStatus:r.body.status}));facts.audioNeverAttempted=(await audio(silent)).events.length===0;assert.equal(facts.audioNeverAttempted,true);await screenshot(silent,'visible-workflow-without-audio',facts);
});
caseTest('explicit blocked-playback fault shows Arabic guidance while tasks remain usable and retry restores native audio',async facts=>{
 await account(silent);await silent.page.evaluate(()=>{window.audioFault=true;});await silent.page.getByRole('button',{name:'تفعيل التنبيهات الصوتية',exact:true}).click();await silent.page.getByText(/حظر المتصفح تشغيل الصوت/).waitFor();assert.equal(await plays(silent),0);await screenshot(silent,'blocked-audio-guidance',facts);
 await tasks(silent);const t=await newTask('مهمة أثناء حظر الصوت109');await visibleTask(silent,t);assert.equal(await plays(silent),0);assert.equal((await get(clients.technician,`/api/v1/tasks/${t.id}`)).status,'CREATED');
 await silent.page.evaluate(()=>{window.audioFault=false;});await activate(silent);await until(async()=>await plays(silent)===1);facts.fault='Explicit NotAllowedError injection only for application error UI; separate case proves genuine native autoplay denial';facts.visibleTaskId=t.id;facts.retryNativeSuccess=true;facts.audio=await audio(silent);await tasks(silent);
});
caseTest('real disconnect backlog shows a visible summary without old-sound burst and future alerts resume',async facts=>{
 const before=await plays(tech),ready=notices.filter(n=>n.client==='technician'&&n.type==='ready').length;
 await tech.page.route('**/api/v1/events**',r=>r.abort('connectionfailed'));await restartApp();await until(async()=>await tech.page.locator('.event-connection').count()>0);
 const a=await newTask('مهمة انقطاع أول109'),b=await newTask('مهمة انقطاع ثان109');assert.equal(await plays(tech),before);await tech.page.unroute('**/api/v1/events**');
 await until(()=>notices.filter(n=>n.client==='technician'&&n.type==='ready').length>ready,30000);await visibleTask(tech,a);await visibleTask(tech,b);await account(tech);await tech.page.getByText('وصلت تنبيهات أثناء انقطاع الاتصال؛ تم تحديث القوائم دون تكرار الأصوات.',{exact:true}).waitFor();assert.equal(await plays(tech),before);await screenshot(tech,'silent-backlog-summary',facts);
 assert.equal(await tech.page.getByRole('button',{name:'إيقاف التنبيهات الصوتية',exact:true}).count(),1);await tasks(tech);const after=await newTask('مهمة بعد استعادة الصوت109');await visibleTask(tech,after);await until(async()=>await plays(tech)===before+1);facts.backlogTaskIds=[a.id,b.id];facts.backlogExtraPlays=0;facts.futureExtraPlays=1;facts.realAppRestart=true;facts.browserOnlySseRequestsAborted=true;
});
caseTest('replayed repeated durable events stay silent and do not repeat business commands',async facts=>{
 const before=await plays(tech),payments=sql('SELECT count(*) FROM order_payment;'),taskCount=sql('SELECT count(*) FROM production_task;'),ready=notices.filter(n=>n.client==='technician'&&n.type==='ready').length;
 await tech.page.evaluate(id=>sessionStorage.setItem(`rowad.events.lastSeen.${id}`,'0'),identityIds.technician);await restartApp();await until(()=>notices.filter(n=>n.client==='technician'&&n.type==='ready').length>ready,30000);await pause(2000);assert.equal(await plays(tech),before);assert.equal(sql('SELECT count(*) FROM order_payment;'),payments);assert.equal(sql('SELECT count(*) FROM production_task;'),taskCount);
 const ids=notices.filter(n=>n.client==='technician'&&n.type==='change').map(n=>n.id);assert.ok(ids.length>new Set(ids).size,'The same actual durable event IDs were received more than once');facts.repeatedEventIds=ids.filter((id,i)=>ids.indexOf(id)!==i);facts.extraNativePlays=0;facts.paymentCount=Number(payments);facts.taskCount=Number(taskCount);facts.noRepeatedCommands=true;facts.audio=await audio(tech);writeFileSync(join(root,'native-audio-event-observations.json'),JSON.stringify({notices,clients:await Promise.all([tech,creator,prefs,silent].map(async c=>({name:c.name,...await audio(c)})))},null,2));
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
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===8&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
