import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync, writeFileSync, mkdirSync, unlinkSync, existsSync, readdirSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { createServer as httpsServer } from 'node:https';
import { createServer as httpServer } from 'node:http';

// Real production images/configuration, fresh labelled resources, no live mounts.
// This module refuses execution outside its exact physical test destination.
const root=resolve(process.env.ROWAD_PROXY_SECURITY_ROOT??'');
const runId=process.env.ROWAD_PROXY_SECURITY_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/proxy-security',runId));
assert.equal(readFileSync(join(root,'ROWAD_PROXY_SECURITY.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const sha=b=>createHash('sha256').update(b).digest('hex');
const {chromium,request}=await import(pathToFileURL(join(root,'source/tests/e2e/node_modules/playwright/index.mjs')).href);
const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s43-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:43,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:false};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false;
const accounts={manager:`s43_${runId.slice(0,12)}_manager`,other:`s43_${runId.slice(0,12)}_manager_b`,employee:`s43_${runId.slice(0,12)}_employee`};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'proxy-security-43','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=proxy-security-43`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);return ids.map(id=>{const o=inspect('container',id);return {id:o.Id,name:o.Name,image:o.Image,status:o.State.Status,running:o.State.Running,mounts:o.Mounts.map(m=>({type:m.Type,source:m.Source,destination:m.Destination})),ports:o.HostConfig.PortBindings};}).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_PROXY_SECURITY.marker']),runId);
 return docker('owned-database-query',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],query);
}
function fingerprint(){return sql("SELECT md5(coalesce(string_agg(id::text||password_hash||auth_version::text||active::text,',' ORDER BY id),'')) FROM app_user; SELECT count(*) FROM sales_order; SELECT count(*) FROM production_task; SELECT count(*) FROM order_payment; SELECT count(*) FROM order_refund; SELECT count(*) FROM complaint; SELECT count(*) FROM user_dashboard_preference;");}
async function api(){return request.newContext({baseURL:origin,ignoreHTTPSErrors:true,maxRedirects:0});}
async function fetch(c,method,path,options={}){const response=await c.fetch(new URL(path,origin).href,{method,...options});requests.push({method,path:new URL(path,origin).pathname,status:response.status(),csrfSupplied:Boolean(options.headers?.['X-CSRF-TOKEN']),locationPresent:Boolean(response.headers().location)});return response;}
function status(r,n){assert.equal(r.status(),n,'Expected proxy HTTP status');}
async function token(c){const r=await fetch(c,'GET','/api/v1/auth/csrf');status(r,200);const b=await r.json();assert.equal(b.headerName,'X-CSRF-TOKEN');sensitive.add(b.token);return b.token;}
async function csrfError(r){status(r,403);assert.equal((await r.json()).error?.code??(await r.json()).code,'CSRF_INVALID');}
async function login(c,name=accounts.manager){const r=await fetch(c,'POST','/api/v1/auth/login',{data:{username:name,password:fixturePassword},headers:{'X-CSRF-TOKEN':await token(c),'Origin':origin}});status(r,200);assert.equal(r.headers().location,undefined);return r;}
async function cookie(c){const state=await c.storageState();const s=state.cookies.find(x=>x.name==='SESSION');assert.ok(s,'Session cookie present');sensitive.add(s.value);return s;}
async function listen(server,host='127.0.0.1'){await new Promise((done,reject)=>{server.once('error',reject);server.listen(0,host,done);});return server.address().port;}
async function close(server){if(server)await new Promise((done,reject)=>server.close(e=>e?reject(e):done()));}
function noSecrets(text){for(const value of sensitive)assert.ok(!text.includes(value),'Evidence excludes credential/session/CSRF values');}
function caseTest(name,fn){test(name,{timeout:300000},async()=>{const start=requests.length;let state='FAIL';let facts;try{facts=await fn();state='PASS';}finally{cases.push({name,state,facts:facts??{},requestStart:start,requestCount:requests.length-start});save();}});}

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
 const application=remember('network',docker('application-network',['network','create',...labels,`${prefix}-application`]));
 const volume=remember('volume',docker('database-volume',['volume','create',...labels,`${prefix}-pgdata`]));
 const init=container('volume-init',['--network','none','--user','0:0','--read-only','--cap-drop','ALL','--cap-add','CHOWN','--security-opt','no-new-privileges:true','--mount',`type=volume,src=${volume},dst=/var/lib/postgresql/data`,'--entrypoint','chown',input.postgresImage,'999:999','/var/lib/postgresql/data']);start(init);assert.equal(docker('volume-init-wait',['wait',init]),'0');
 const password=randomBytes(32).toString('hex');sensitive.add(password);
 const dbEnv=join(root,'private-secrets/db.env');writeFileSync(dbEnv,`POSTGRES_PASSWORD=${password}\nPOSTGRES_DB=rowad\n`);
 db=container('db',['--network',database,'--network-alias','db','--user','999:999','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges:true','--env-file',dbEnv,'--mount',`type=volume,src=${volume},dst=/var/lib/postgresql/data`,'--tmpfs','/tmp:rw,nosuid,nodev,size=64m','--tmpfs','/var/run/postgresql:rw,nosuid,nodev,size=16m,uid=999,gid=999,mode=0770',input.postgresImage,'postgres','-c','fsync=on','-c','synchronous_commit=on','-c','full_page_writes=on','-c','log_statement=none','-c','log_min_error_statement=panic','-c','log_parameter_max_length=0','-c','log_parameter_max_length_on_error=0']);start(db);
 let ready=false;for(let n=0;n<60;n++){const out=docker('database-readiness',['exec',db,'sh','-c','pg_isready -h 127.0.0.1 -U postgres -d rowad >/dev/null 2>&1; printf "%s" "$?"']);if(out==='0'){ready=true;break;}await new Promise(r=>setTimeout(r,1000));}assert.ok(ready,'Owned database ready');
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_PROXY_SECURITY.marker'],runId+'\n');
 const migrate=randomBytes(32).toString('hex'),runtime=randomBytes(32).toString('hex');sensitive.add(migrate);sensitive.add(runtime);
 sql(`CREATE ROLE rowad_migrator LOGIN PASSWORD '${migrate}'; CREATE ROLE rowad_runtime LOGIN PASSWORD '${runtime}'; ALTER SCHEMA public OWNER TO rowad_migrator; GRANT CONNECT ON DATABASE rowad TO rowad_migrator,rowad_runtime;`);
 const appEnv=join(root,'private-secrets/app.env');writeFileSync(appEnv,`SPRING_PROFILES_ACTIVE=prod\nSERVER_FORWARD_HEADERS_STRATEGY=framework\nROWAD_DB_URL=jdbc:postgresql://db:5432/rowad\nROWAD_DB_MIGRATION_USER=rowad_migrator\nROWAD_DB_MIGRATION_PASSWORD=${migrate}\nROWAD_DB_RUNTIME_USER=rowad_runtime\nROWAD_DB_RUNTIME_PASSWORD=${runtime}\nSERVER_SERVLET_SESSION_COOKIE_SECURE=true\nROWAD_LOG_DIR=/var/log/rowad\n`);
 const uploads=join(root,'storage/uploads'),reports=join(root,'storage/reports-temp'),logs=join(root,'storage/logs');mkdirSync(join(uploads,'multipart-temp'),{recursive:true});mkdirSync(reports,{recursive:true});mkdirSync(logs,{recursive:true});
 app=container('app',['--network',database,'--user','10001:10001','--read-only','--memory','1792m','--pids-limit','256','--cap-drop','ALL','--security-opt','no-new-privileges:true','--env-file',appEnv,'--tmpfs','/tmp:rw,nosuid,nodev,size=256m,uid=10001,gid=10001','--mount',`type=bind,src=${uploads},dst=/var/lib/rowad/uploads`,'--mount',`type=bind,src=${reports},dst=/var/lib/rowad/reports-temp`,'--mount',`type=bind,src=${logs},dst=/var/log/rowad`,input.images.find(x=>x.name==='app').id]);
 assertOwned('container',app);docker('attach-private-application-network',['network','connect','--alias','app',application,app]);start(app);
 let migrated=false;for(let n=0;n<120;n++){const count=sql("SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name='complaint';");if(count==='1'){const h=sql("SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL;");if(h===expectedMigrationVersion){migrated=true;break;}}await new Promise(r=>setTimeout(r,1000));}assert.ok(migrated,'Complete current migration chain migration chain');
 assert.equal(sql('SELECT count(*) FROM app_user;'),'0','No development identities on fresh production profile');
 let seed='BEGIN;';for(const [kind,id] of Object.entries(identityIds)){const name=accounts[kind];seed+=`INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES('${id}','${name}','${name}','معزول ${kind}','${passwordHash}',false); INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${id}',id FROM app_role WHERE code='${kind==='employee'?'EMPLOYEE':'SYSTEM_MANAGER'}';`; }seed+='COMMIT;';sql(seed);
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
 browser=await chromium.launch({executablePath:input.browserExecutable,headless:true,args:['--host-resolver-rules=MAP rowad.test 127.0.0.1']});record.browserVersion=browser.version();record.browserOnlyDnsMapping='rowad.test -> 127.0.0.1';
 const opts={cert:readFileSync(join(tls,'fullchain.pem')),key:readFileSync(join(tls,'privkey.pem'))};
 const responder=(_,res)=>{res.writeHead(200,{'content-type':'text/html'});res.end('<!doctype html><title>Owned hostile origin</title>');};
 hostileHttps=httpsServer(opts,responder);hostileHttp=httpServer(responder);
 hostileOrigin=`https://127.0.0.1:${await listen(hostileHttps)}`;insecureOrigin=`http://localhost:${await listen(hostileHttp)}`;
 record.hostileOrigin=hostileOrigin;record.crossSiteOrigin=insecureOrigin;record.initialFingerprint=fingerprint();save();
},{timeout:300000});

caseTest('production cookie flags, browser HttpOnly and proxy route/header boundaries',async()=>{
 const c=await api();try{const r=await fetch(c,'GET','/api/v1/auth/csrf');status(r,200);const raw=r.headers()['set-cookie']??'';assert.match(raw,/\bSecure\b/);assert.match(raw,/\bHttpOnly\b/);assert.match(raw,/SameSite=Lax/i);const s=await cookie(c);assert.equal(s.secure,true);assert.equal(s.httpOnly,true);assert.equal(s.sameSite,'Lax');assert.equal(s.path,'/');
  for(const path of ['/internal/maintenance','/actuator/health/readiness','/api/v1/internal/test','/api/v1/maintenance/test','/api/unknown'])status(await fetch(c,'GET',path),404);
  const html=await fetch(c,'GET','/index.html');status(html,200);const h=html.headers();assert.equal(h['x-frame-options'],'DENY');assert.equal(h['x-content-type-options'],'nosniff');assert.match(h['content-security-policy'],/form-action 'self'/);assert.match(h['cache-control'],/no-store/);
  // Chromium permits Secure cookies over its special HTTP loopback context.
  // Use an actual proxy response on a non-loopback hostname resolved ONLY in
  // this browser, then visit HTTP on that same hostname to prove transport rules.
  const context=await browser.newContext({ignoreHTTPSErrors:true});try{const page=await context.newPage();await page.goto(origin.replace('127.0.0.1','rowad.test')+'/login');await page.locator('#login-username').waitFor();assert.equal(await page.evaluate(async()=>(await fetch('/api/v1/auth/csrf',{credentials:'same-origin'})).status),200);assert.ok(!(await page.evaluate(()=>document.cookie)).includes('SESSION='));const ss=(await context.cookies()).find(x=>x.name==='SESSION');assert.ok(ss?.httpOnly&&ss.secure&&ss.sameSite==='Lax');sensitive.add(ss.value);const http=await page.goto(insecureOrigin.replace('localhost','rowad.test'));assert.ok(!(await http.request().allHeaders()).cookie,'Secure cookie absent on same-host HTTP');}finally{await context.close();}
  return {secure:true,httpOnly:true,sameSite:'Lax',scriptCannotReadSession:true,secureCookieNotSentOverHttp:true,internalRoutesDenied:5,productionCsp:true};
 }finally{await c.dispose();}
});
caseTest('login itself rejects missing, invalid and foreign-session CSRF tokens',async()=>{
 const a=await api(),b=await api();try{const before=fingerprint();const foreign=await token(b);await token(a);for(const value of [undefined,'invalid-proxy-csrf',foreign]){const r=await fetch(a,'POST','/api/v1/auth/login',{data:{username:accounts.manager,password:fixturePassword},headers:value?{'X-CSRF-TOKEN':value}:{}});await csrfError(r);status(await fetch(a,'GET','/api/v1/auth/me'),401);}assert.equal(fingerprint(),before);assert.equal(sql('SELECT count(*) FROM login_throttle;'),'0');return {denials:3,noAuthenticationOrBusinessMutation:true,noThrottleSideEffect:true};}finally{await a.dispose();await b.dispose();}
});
caseTest('authenticated POST PUT PATCH DELETE and multipart mutations reject missing/invalid tokens',async()=>{
 const c=await api();try{await login(c);const before=fingerprint();const paths=[['POST','/api/v1/orders'],['POST','/api/v1/tasks'],['PUT','/api/v1/dashboard/preferences'],['PATCH',`/api/v1/admin/users/${identityIds.employee}`],['PUT',`/api/v1/admin/roles/${randomUUID()}`],['DELETE',`/api/v1/orders/${randomUUID()}`],['POST','/api/v1/auth/change-password'],['POST','/api/v1/auth/logout'],['POST','/api/v1/uploads']];
  for(const [method,path] of paths)for(const invalid of [false,true]){const options={headers:invalid?{'X-CSRF-TOKEN':'invalid-proxy-csrf'}:{},data:{}};if(path.endsWith('/uploads')){delete options.data;options.multipart={file:{name:'test.pdf',mimeType:'application/pdf',buffer:Buffer.from('%PDF-1.7\nfixture\n%%EOF')}};}await csrfError(await fetch(c,method,path,options));}status(await fetch(c,'GET','/api/v1/auth/me'),200);assert.equal(fingerprint(),before);return {mutationRoutes:9,csrfDenials:18,sessionPreservedAfterRejectedLogout:true,noBusinessMutation:true};
 }finally{await c.dispose();}
});
caseTest('valid browser login rotates session and CSRF, and protected logout invalidates access',async()=>{
 const c=await api();try{const oldToken=await token(c),oldCookie=(await cookie(c)).value;await login(c);const current=(await cookie(c)).value;assert.ok(current!==oldCookie);await csrfError(await fetch(c,'POST','/api/v1/auth/logout',{headers:{'X-CSRF-TOKEN':oldToken}}));status(await fetch(c,'GET','/api/v1/auth/me'),200);
  status(await fetch(c,'POST','/api/v1/auth/change-password',{headers:{'X-CSRF-TOKEN':await token(c),'Origin':origin},data:{currentPassword:'Incorrect-Test-Only-2026!',newPassword:'Another-Test-Only-2026!'}}),401);
  const replay=await api();try{status(await fetch(replay,'GET','/api/v1/auth/me',{headers:{Cookie:`SESSION=${oldCookie}`}}),401);}finally{await replay.dispose();}
  status(await fetch(c,'POST','/api/v1/auth/logout',{headers:{'X-CSRF-TOKEN':await token(c),'Origin':origin}}),204);status(await fetch(c,'GET','/api/v1/auth/me'),401);return {sessionRotated:true,preLoginTokenRejected:true,anonymousOldCookieCannotAuthenticate:true,sameOriginCsrfReachesController:true,logoutInvalidatesSession:true};
 }finally{await c.dispose();}
});
caseTest('repository and human-idle expiry deny mutations with correct CSRF/authentication precedence',async()=>{
 const c=await api();try{await login(c,accounts.employee);const t=await token(c),s=await cookie(c),id=Buffer.from(s.value,'base64').toString();assert.match(id,/^[a-f0-9-]{36}$/);sensitive.add(id);const before=fingerprint();const old=Date.now()-61*60000;
  // expiry_time is a derived cleanup column. Repository liveness also depends
  // on last_access_time/max_inactive_interval: age their coherent full state.
  assert.equal(sql(`WITH changed AS (UPDATE spring_session SET last_access_time=${old},max_inactive_interval=3600,expiry_time=${old+3600000} WHERE session_id='${id}' RETURNING 1) SELECT count(*) FROM changed;`),'1');
  assert.equal(sql(`SELECT (last_access_time+max_inactive_interval::bigint*1000=expiry_time AND expiry_time<(extract(epoch FROM clock_timestamp())*1000)::bigint)::text FROM spring_session WHERE session_id='${id}';`),'true');
  // Expired JDBC rows are absent to Spring Security: missing/old CSRF yields
  // 403, while a fresh anonymous CSRF token reaches authentication and yields 401.
  for(const headers of [{},{'X-CSRF-TOKEN':t}])await csrfError(await fetch(c,'POST','/api/v1/auth/change-password',{headers,data:{currentPassword:fixturePassword,newPassword:'Another-Test-Only-2026!'}}));
  status(await fetch(c,'GET','/api/v1/orders'),401);status(await fetch(c,'POST','/api/v1/auth/change-password',{headers:{'X-CSRF-TOKEN':await token(c)},data:{currentPassword:fixturePassword,newPassword:'Another-Test-Only-2026!'}}),401);
  // Age only the existing serialized Long human timestamp in this guarded DB.
  // The host clock and all other JDBC attributes remain unchanged.
  for(const provideToken of [false,true]){await login(c,accounts.employee);const currentToken=await token(c),session=Buffer.from((await cookie(c)).value,'base64').toString();sensitive.add(session);assert.match(session,/^[a-f0-9-]{36}$/);
   const hex=sql(`SELECT encode(a.attribute_bytes,'hex') FROM spring_session_attributes a JOIN spring_session s ON s.primary_id=a.session_primary_id WHERE s.session_id='${session}' AND a.attribute_name='com.rowad.identity.SessionPolicy.humanAt';`);assert.ok(hex.startsWith('aced0005')&&hex.includes(Buffer.from('java.lang.Long').toString('hex')),'Actual JDBC Long serialization');const bytes=Buffer.from(hex,'hex');const millis=Number(bytes.readBigInt64BE(bytes.length-8));assert.ok(Math.abs(Date.now()-millis)<120000,'Fresh fixture human timestamp');bytes.writeBigInt64BE(BigInt(Date.now()-61*60000),bytes.length-8);
   assert.equal(sql(`WITH changed AS (UPDATE spring_session_attributes a SET attribute_bytes=decode('${bytes.toString('hex')}','hex') FROM spring_session s WHERE s.primary_id=a.session_primary_id AND s.session_id='${session}' AND a.attribute_name='com.rowad.identity.SessionPolicy.humanAt' RETURNING 1) SELECT count(*) FROM changed;`),'1');const r=await fetch(c,'POST','/api/v1/auth/change-password',{headers:provideToken?{'X-CSRF-TOKEN':currentToken}:{},data:{currentPassword:fixturePassword,newPassword:'Another-Test-Only-2026!'}});status(r,401);assert.equal((await r.json()).code,'SESSION_EXPIRED');
  }
  assert.equal(fingerprint(),before);await login(c,accounts.employee);status(await fetch(c,'GET','/api/v1/orders'),200);return {storedJdbcExpiry:true,coherentLastAccessMaxInactiveAndDerivedExpiry:true,repositoryMissingOrStaleCsrf403:2,anonymousValidCsrfMutation401:true,expiredRead401:true,humanIdleBeforeCsrf401:2,unchangedBusinessAndCredentials:true,freshLoginWorks:true};
 }finally{await c.dispose();}
});
caseTest('hostile same-site origin cannot read CSRF or use a known token through browser CORS',async()=>{
 const context=await browser.newContext({ignoreHTTPSErrors:true});try{const c=context.request;await login(c);const t=await token(c);const before=fingerprint();const page=await context.newPage();await page.goto(hostileOrigin);let postResponses=0;page.on('response',r=>{if(r.url()===origin+'/api/v1/auth/logout'&&r.request().method()==='POST')postResponses++;});
  const results=await page.evaluate(async({origin,t})=>{const out=[];for(const spec of [{path:'/api/v1/auth/csrf',method:'GET'},{path:'/api/v1/auth/logout',method:'POST',headers:{'X-CSRF-TOKEN':t}}]){try{await fetch(origin+spec.path,{...spec,credentials:'include'});out.push('readable');}catch{out.push('blocked');}}return out;},{origin,t});assert.deepEqual(results,['blocked','blocked']);assert.equal(postResponses,0);assert.equal(fingerprint(),before);status(await fetch(c,'GET','/api/v1/auth/me'),200);
  const preflight=await fetch(c,'OPTIONS','/api/v1/auth/logout',{headers:{Origin:hostileOrigin,'Access-Control-Request-Method':'POST','Access-Control-Request-Headers':'x-csrf-token'}});assert.ok(!preflight.headers()['access-control-allow-origin']);
  return {sameSiteDifferentOrigin:true,csrfResponseUnreadable:true,knownTokenPreflightBlocked:true,noPostResponse:true,authenticatedSessionStillPresent:true,preflightStatus:preflight.status(),noCorsAllowOrigin:true};
 }finally{await context.close();}
});
caseTest('cross-site and same-site blind forms cannot log in or log out; Lax/Secure browser rules apply',async()=>{
 const context=await browser.newContext({ignoreHTTPSErrors:true}),replay=await api();try{await login(context.request);const original=(await cookie(context.request)).value;const before=fingerprint();const page=await context.newPage();await page.goto(insecureOrigin);const destination=origin+'/api/v1/auth/logout';
  const response=page.waitForResponse(r=>r.url()===destination&&r.request().method()==='POST');await page.evaluate(destination=>{const f=document.createElement('form');f.method='POST';f.action=destination;document.body.append(f);f.submit();},destination);const received=await response;status(received,403);assert.ok(!(await received.request().allHeaders()).cookie,'Cross-site POST omits Lax cookie');
  // A denied anonymous cross-site request may issue a new anonymous CSRF cookie.
  // Prove the original authenticated server session survives, independently of
  // the browser jar, then establish a fresh victim for the same-site attack.
  const anonymousCookieIssued=(await cookie(context.request)).value!==original;status(await fetch(replay,'GET','/api/v1/auth/me',{headers:{Cookie:`SESSION=${original}`}}),200);await login(context.request);const sameOriginal=(await cookie(context.request)).value;
  await page.goto(hostileOrigin);const sameResponse=page.waitForResponse(r=>r.url()===destination&&r.request().method()==='POST');await page.evaluate(destination=>{const f=document.createElement('form');f.method='POST';f.action=destination;document.body.append(f);f.submit();},destination);const sameReceived=await sameResponse;status(sameReceived,403);assert.ok((await sameReceived.request().allHeaders()).cookie,'Same-site attack really sends session cookie');
  status(await fetch(replay,'GET','/api/v1/auth/me',{headers:{Cookie:`SESSION=${sameOriginal}`}}),200);assert.equal(fingerprint(),before);
  const loginDestination=origin+'/api/v1/auth/login';await page.goto(insecureOrigin);const loginResponse=page.waitForResponse(r=>r.url()===loginDestination&&r.request().method()==='POST');await page.evaluate(({url,name,password})=>{const f=document.createElement('form');f.method='POST';f.action=url;for(const [k,v]of Object.entries({username:name,password})){const i=document.createElement('input');i.name=k;i.value=v;f.append(i);}document.body.append(f);f.submit();},{url:loginDestination,name:accounts.manager,password:fixturePassword});status(await loginResponse,403);
  return {crossSitePostCookieAbsent:true,sameSitePostCookiePresent:true,sameSiteCookieCannotBypassCsrf:true,blindLoginDenied:true,originalAuthenticatedServerSessionsPreserved:true,anonymousCsrfCookieMayReplaceBrowserCookie:anonymousCookieIssued,noBusinessMutation:true};
 }finally{await context.close();await replay.dispose();}
});
caseTest('forged Origin without CSRF is denied; valid secret token is not an origin allowlist',async()=>{
 const c=await api();try{await login(c);const before=fingerprint();await csrfError(await fetch(c,'POST','/api/v1/auth/logout',{headers:{Origin:'https://untrusted.example'}}));status(await fetch(c,'GET','/api/v1/auth/me'),200);
  // Explicitly characterize the executable baseline: a non-browser client possessing
  // BOTH session and token can mutate. Browser SOP/preflight prevents obtaining/using
  // that combination from a hostile origin; do not claim a separate Origin filter.
  status(await fetch(c,'POST','/api/v1/auth/logout',{headers:{Origin:'https://untrusted.example','X-CSRF-TOKEN':await token(c)}}),204);assert.equal(fingerprint(),before);return {missingTokenForgedOriginDenied:true,nonBrowserValidSessionAndTokenLogoutStatus:204,separateOriginAllowlist:false,browserBoundaryTestedSeparately:true};
 }finally{await c.dispose();}
});
caseTest('unsafe authentication return destinations stay local in the real production browser bundle',async()=>{
 const unsafe=['https://untrusted.example/','http://untrusted.example/','//untrusted.example/','\\\\untrusted.example/','/\\untrusted.example/','javascript:alert(1)','data:text/html,unsafe',' https://untrusted.example/','/%2f%2funtrusted.example/','/login?next=https://untrusted.example/','/orders?redirect=https://untrusted.example/','/\n/untrusted.example/'];
 const safe=[['/orders','/orders'],['/orders/reviews','/order-reviews'],['/account','/account']];const outcomes=[];
 for(const [candidate,expected] of [...unsafe.map(x=>[x,'/']),...safe]){const context=await browser.newContext({ignoreHTTPSErrors:true});try{const page=await context.newPage();let external=0;await page.route('**/*',r=>{const u=new URL(r.request().url());if(u.origin!==origin){external++;return r.abort();}return r.continue();});
   await page.addInitScript(candidate=>{if(location.pathname==='/login')history.replaceState({usr:{from:candidate},key:'s43',idx:0},'',location.href);},candidate);
   await page.goto(origin+'/login');await page.locator('#login-username').fill(accounts.manager);await page.locator('#login-password').fill(fixturePassword);const response=page.waitForResponse(r=>r.url()===origin+'/api/v1/auth/login'&&r.request().method()==='POST');await page.locator('button[type=submit]').click();status(await response,200);await page.waitForURL(u=>u.origin===origin&&u.pathname===expected,{timeout:15000});assert.equal(new URL(page.url()).origin,origin);assert.equal(external,0);outcomes.push({candidate,expectedPath:expected,actualPath:new URL(page.url()).pathname,externalRequests:external});
  }finally{await context.close();}}
 // GuestRoute also processes history state after already-authenticated login navigation.
 const context=await browser.newContext({ignoreHTTPSErrors:true});try{await login(context.request);const page=await context.newPage();await page.addInitScript(()=>{if(location.pathname==='/login')history.replaceState({usr:{from:'//untrusted.example/'},key:'s43guest',idx:0},'',location.href);});await page.goto(origin+'/login');await page.waitForURL(origin+'/');assert.equal(new URL(page.url()).origin,origin);}finally{await context.close();}
 return {loginPageCases:outcomes,authenticatedGuestRouteRejectedExternal:true,actualBuiltBundle:true};
});
caseTest('redirect query parameters and spoofed forwarded headers cannot create external login redirects',async()=>{
 const c=await api();try{for(const key of ['next','returnTo','redirect','redirect_uri']){const r=await fetch(c,'POST',`/api/v1/auth/login?${key}=https%3A%2F%2Funtrusted.example%2F`,{headers:{'X-CSRF-TOKEN':await token(c),'X-Forwarded-Proto':'http','X-Forwarded-Host':'untrusted.example','X-Forwarded-Port':'80'},data:{username:accounts.manager,password:fixturePassword}});status(r,200);assert.equal(r.headers().location,undefined);const s=await cookie(c);assert.equal(s.secure,true);assert.equal(s.httpOnly,true);assert.equal(s.sameSite,'Lax');}return {ignoredExternalQueryParameters:4,proxyOverwritesForwarding:true,noApiLoginRedirect:true,cookieFlagsPreserved:true};}finally{await c.dispose();}
});
caseTest('owned-resource guard rejects wrong ownership and native nonzero exits are retained',async()=>{
 assert.throws(()=>assertOwned('container',db,'0'.repeat(32)),{code:'ERR_ASSERTION'});const missing=`${prefix}-never-created`;docker('expected-native-refusal',['inspect',missing],undefined,1);
 assert.equal(sql("SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL;"),expectedMigrationVersion);assert.equal(sql('SELECT count(*) FROM app_user;'),'3');assert.equal(fingerprint(),record.initialFingerprint);return {wrongRunOwnershipRejected:true,nativeNonzeroExpectedRefusal:1,allMigrations:46,twoManagersAndOneEmployee:true,unchangedBusinessAndCredentials:true};
});

after(async()=>{
 const cleanupErrors=[],finalStates=[];
 try{if(browser)await browser.close();await close(hostileHttps);await close(hostileHttp);}catch{cleanupErrors.push('browser-or-owned-hostile-server');}
 for(const resource of [...resources].reverse()){
  try{const o=assertOwned(resource.kind,resource.id);if(resource.kind==='container'){
    finalStates.push({id:o.Id,name:o.Name,image:o.Image,exitCode:o.State.ExitCode,oomKilled:o.State.OOMKilled,status:o.State.Status,error:o.State.Error});
    // Logs exclude fixture credentials. They are retained only after a secret check.
    const raw=docker('owned-container-log',['logs',resource.id]);noSecrets(raw);writeFileSync(join(root,`${o.Name.slice(1)}.log`),raw+'\n');docker('remove-owned-container',['rm','-f',resource.id]);
   }else docker('remove-owned-resource',[resource.kind,'rm',resource.id]);
  }catch{cleanupErrors.push(resource.kind+'-owned-removal');}
 }
 // A created network may still be referenced by an earlier container in reverse order;
 // resources were created before their users, so users are removed first.
 for(const name of ['db.env','app.env']){const p=join(root,'private-secrets',name);if(existsSync(p))unlinkSync(p);}
 for(const name of ['privkey.pem','fullchain.pem']){const p=join(root,'private-secrets/tls',name);if(existsSync(p))unlinkSync(p);}
 record.syntheticCredentialAndTlsFilesRemoved=!['db.env','app.env','tls/privkey.pem','tls/fullchain.pem'].some(n=>existsSync(join(root,'private-secrets',n)));
 try{const remaining=docker('remaining-owned-containers',['ps','-aq','--filter',`label=${label}=${runId}`]);assert.equal(remaining,'');for(const kind of ['network','volume'])assert.equal(docker(`remaining-owned-${kind}`,[kind,'ls','-q','--filter',`label=${label}=${runId}`]),'');stopped=true;}catch{cleanupErrors.push('remaining-owned-resources');}
 record.ownedResourcesRemoved=stopped&&cleanupErrors.length===0;record.cleanupErrors=cleanupErrors;record.containerStatesBeforeRemoval=finalStates;
 if(existing){const now=snapshot();record.existingResourcesUnchanged=JSON.stringify(existing)===JSON.stringify(now);writeFileSync(join(root,'existing-after.json'),JSON.stringify(now,null,2));}else record.existingResourcesUnchanged=false;
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===11&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
