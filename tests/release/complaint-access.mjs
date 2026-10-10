import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync, spawn } from 'node:child_process';
import { readFileSync, writeFileSync, mkdirSync, unlinkSync, existsSync, readdirSync, cpSync, statSync, rmdirSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { Agent, request as httpsRequest } from 'node:https';
import { createServer as httpServer } from 'node:http';

// Real production images/configuration, fresh labelled resources, no live mounts.
// This module refuses execution outside its exact physical test destination.
const root=resolve(process.env.ROWAD_COMPLAINT_ACCESS_ROOT??'');
const runId=process.env.ROWAD_COMPLAINT_ACCESS_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/complaint-access',runId));
assert.equal(readFileSync(join(root,'ROWAD_COMPLAINT_ACCESS.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const {chromium}=await import(pathToFileURL(join(root,'source/tests/e2e/node_modules/playwright/index.mjs')).href);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s91-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:91,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:true,fixtureStorageBudget:{hostReserveBytes:1073741824,backupForecastBytes:1073741824,productionDefaultsUnchanged:true},syntheticArtworkOnly:true};
let canary,renderNone,renderInternal;const renderChecks=[];let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let appArgs;let stopped=false,probeContainer,applicationNetwork,clientAddress,databaseNetwork;let dbName="rowad";
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s91_${runId.slice(0,12)}_manager`,other:`s91_${runId.slice(0,12)}_manager_b`,employee:`s91_${runId.slice(0,12)}_employee`};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'complaint-access-91','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=complaint-access-91`];
function container(name,args){if(name==='app')appArgs=args;return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function runtimeConfig(o){return {init:o.HostConfig.Init,readOnly:o.HostConfig.ReadonlyRootfs,user:o.Config.User,memoryBytes:o.HostConfig.Memory,pidsLimit:o.HostConfig.PidsLimit,capDrop:o.HostConfig.CapDrop,networkMode:o.HostConfig.NetworkMode};}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);return ids.map(id=>{const o=inspect('container',id);return {id:o.Id,name:o.Name,image:o.Image,status:o.State.Status,running:o.State.Running,mounts:o.Mounts.map(m=>({type:m.Type,source:m.Source,destination:m.Destination})),ports:o.HostConfig.PortBindings};}).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d',dbName],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_COMPLAINT_ACCESS.marker']),runId);
 return docker('owned-database-query',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d',dbName],query);
}
function fingerprint(){return sql("SELECT md5(coalesce(string_agg(id::text||password_hash||auth_version::text||active::text,',' ORDER BY id),'')) FROM app_user; SELECT count(*) FROM sales_order; SELECT count(*) FROM production_task; SELECT count(*) FROM order_payment; SELECT count(*) FROM order_refund; SELECT count(*) FROM complaint; SELECT count(*) FROM user_dashboard_preference; SELECT md5(row_to_json(m)::text) FROM maintenance_state m;");}
async function api(initial){
 const agent=new Agent({keepAlive:false,maxSockets:1,rejectUnauthorized:false});const jar=new Map((initial?.cookies??[]).map(c=>[c.name,c.value]));
 return {storageState:async()=>({cookies:[...jar].map(([name,value])=>({name,value,domain:'127.0.0.1',path:'/',expires:-1,httpOnly:true,secure:true,sameSite:'Lax'})),origins:[]}),dispose:async()=>agent.destroy(),fetch:async(url,options={})=>{
  const body=options.raw??(options.data===undefined?undefined:JSON.stringify(options.data));
  const headers={...(jar.size?{Cookie:[...jar].map(([k,v])=>`${k}=${v}`).join('; ')}:{}),...(body?{'Content-Type':'application/json','Content-Length':Buffer.byteLength(body)}:{}),...options.headers};
  for(const k of Object.keys(headers))if(headers[k]===undefined)delete headers[k];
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
 const application=applicationNetwork=remember('network',docker('application-network',['network','create','--internal',...labels,`${prefix}-application`]));
 const volume=remember('volume',docker('database-volume',['volume','create',...labels,`${prefix}-pgdata`]));
 const init=container('volume-init',['--network','none','--user','0:0','--read-only','--cap-drop','ALL','--cap-add','CHOWN','--security-opt','no-new-privileges:true','--mount',`type=volume,src=${volume},dst=/var/lib/postgresql/data`,'--entrypoint','chown',input.postgresImage,'999:999','/var/lib/postgresql/data']);start(init);assert.equal(docker('volume-init-wait',['wait',init]),'0');
 const password=randomBytes(32).toString('hex');sensitive.add(password);
 const dbEnv=join(root,'private-secrets/db.env');writeFileSync(dbEnv,`POSTGRES_PASSWORD=${password}\nPOSTGRES_DB=rowad\n`);
 db=container('db',['--init','--network',database,'--dns','127.0.0.1','--network-alias','db','--user','999:999','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges:true','--env-file',dbEnv,'--mount',`type=volume,src=${volume},dst=/var/lib/postgresql/data`,'--tmpfs','/tmp:rw,nosuid,nodev,size=64m','--tmpfs','/var/run/postgresql:rw,nosuid,nodev,size=16m,uid=999,gid=999,mode=0770',input.postgresImage,'postgres','-c','fsync=on','-c','synchronous_commit=on','-c','full_page_writes=on','-c','log_statement=none','-c','log_min_error_statement=panic','-c','log_parameter_max_length=0','-c','log_parameter_max_length_on_error=0']);start(db);
 let ready=false;for(let n=0;n<60;n++){const out=docker('database-readiness',['exec',db,'sh','-c','pg_isready -h 127.0.0.1 -U postgres -d rowad >/dev/null 2>&1; printf "%s" "$?"']);if(out==='0'){ready=true;break;}await new Promise(r=>setTimeout(r,1000));}assert.ok(ready,'Owned database ready');
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_COMPLAINT_ACCESS.marker'],runId+'\n');
 const migrate=randomBytes(32).toString('hex'),runtime=randomBytes(32).toString('hex');sensitive.add(migrate);sensitive.add(runtime);
 sql(`CREATE ROLE rowad_migrator LOGIN PASSWORD '${migrate}'; CREATE ROLE rowad_runtime LOGIN PASSWORD '${runtime}'; ALTER SCHEMA public OWNER TO rowad_migrator; GRANT CONNECT ON DATABASE rowad TO rowad_migrator,rowad_runtime;`);
 const appEnv=join(root,'private-secrets/app.env');writeFileSync(appEnv,`SPRING_PROFILES_ACTIVE=prod\nSERVER_FORWARD_HEADERS_STRATEGY=framework\nROWAD_DB_URL=jdbc:postgresql://db:5432/rowad\nROWAD_DB_MIGRATION_USER=rowad_migrator\nROWAD_DB_MIGRATION_PASSWORD=${migrate}\nROWAD_DB_RUNTIME_USER=rowad_runtime\nROWAD_DB_RUNTIME_PASSWORD=${runtime}\nSERVER_SERVLET_SESSION_COOKIE_SECURE=true\nROWAD_LOG_DIR=/var/log/rowad\nJAVA_TOOL_OPTIONS=-Xms128m -Xmx512m -Drowad.files.cleanup-initial-ms=86400000 -Drowad.files.cleanup-poll-ms=86400000\nROWAD_STORAGE_HOST_RESERVE_BYTES=1073741824\nROWAD_STORAGE_BACKUP_FORECAST_BYTES=1073741824\nROWAD_BRAND_APPROVAL_MANIFEST=/opt/rowad/test-art/approved.txt\nROWAD_MAINTENANCE_CONTROL_TOKEN=${maintenanceKey}\n`);
 const uploads=join(root,'storage/uploads'),reports=join(root,'storage/reports-temp'),logs=join(root,'storage/logs');mkdirSync(join(uploads,'multipart-temp'),{recursive:true});mkdirSync(reports,{recursive:true});mkdirSync(logs,{recursive:true});
 app=container('app',['--init','--network',database,'--dns','127.0.0.1','--user','10001:10001','--read-only','--memory','1792m','--pids-limit','256','--cap-drop','ALL','--security-opt','no-new-privileges:true','--mount',`type=bind,src=${join(root,'probe-inputs')},dst=/probe-inputs,readonly`,'--env-file',appEnv,'--tmpfs','/tmp:rw,nosuid,nodev,size=256m,uid=10001,gid=10001','--mount',`type=bind,src=${join(root,'synthetic-art')},dst=/opt/rowad/test-art,readonly`,'--mount',`type=bind,src=${uploads},dst=/var/lib/rowad/uploads`,'--mount',`type=bind,src=${reports},dst=/var/lib/rowad/reports-temp`,'--mount',`type=bind,src=${logs},dst=/var/log/rowad`,input.images.find(x=>x.name==='app').id]);
 assertOwned('container',app);docker('attach-private-application-network',['network','connect','--alias','app',application,app]);start(app);
 let migrated=false;for(let n=0;n<120;n++){const count=sql("SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name='complaint';");if(count==='1'){const h=sql("SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL;");if(h===expectedMigrationVersion){migrated=true;break;}}await new Promise(r=>setTimeout(r,1000));}assert.ok(migrated,'Complete current migration chain migration chain');
 assert.equal(sql('SELECT count(*) FROM app_user;'),'0','No development identities on fresh production profile');
 let seed='BEGIN;';for(const [kind,id] of Object.entries(identityIds)){const name=accounts[kind];seed+=`INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES('${id}','${name}','${name}','Isolated ${kind}','${passwordHash}',false); INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${id}',id FROM app_role WHERE code='${kind==='employee'?'EMPLOYEE':'SYSTEM_MANAGER'}';`; }seed+='COMMIT;';sql(seed);
 assert.equal(sql("SELECT count(*) FROM app_user u JOIN user_role ur ON ur.user_id=u.id JOIN app_role r ON r.id=ur.role_id WHERE u.active AND NOT u.must_change_password AND r.code='SYSTEM_MANAGER' AND r.protected;"),'2');
 const tls=join(root,'private-secrets/tls');
 web=container('web',['--init','--network',application,'--network-alias','web','--dns','127.0.0.1','--user','101:101','--read-only','--memory','128m','--pids-limit','64','--cap-drop','ALL','--security-opt','no-new-privileges:true','--mount',`type=bind,src=${tls},dst=/etc/rowad/tls,readonly`,'--tmpfs','/tmp:rw,nosuid,nodev,size=16m,uid=101,gid=101,mode=0700','--tmpfs','/var/cache/nginx:rw,nosuid,nodev,size=32m,uid=101,gid=101,mode=0700','--tmpfs','/var/run:rw,nosuid,nodev,size=8m,uid=101,gid=101,mode=0700',input.images.find(x=>x.name==='web').id]);start(web);
 const controller=remember('network',docker('controller-network',['network','create',...labels,`${prefix}-controller`]));
 const relay=container('fixed-tls-relay',['--network',controller,'--dns','127.0.0.1','--user','10001:10001','--read-only','--memory','128m','--pids-limit','128','--cap-drop','ALL','--security-opt','no-new-privileges:true','-p','127.0.0.1::8443','--mount',`type=bind,src=${join(root,'probe-inputs')},dst=/probe-inputs,readonly`,'--tmpfs','/tmp:rw,nosuid,nodev,size=32m,uid=10001,gid=10001','--entrypoint','java',input.images.find(x=>x.name==='app').id,'-Xms16m','-Xmx64m','-cp','/probe-inputs/classes','OfflineTlsRelay']);
 docker('connect-fixed-relay-to-private-proxy',['network','connect',application,relay]);start(relay);
 record.controllerRelay={containerId:relay,networkId:controller,fixedDestination:'web:8443',loopbackOnly:true,handlesDocuments:false,noHttpConnectSupport:true,fixturePdfNetworksUnchanged:true};
 const ports=assertOwned('container',relay).NetworkSettings.Ports['8443/tcp'];assert.equal(ports.length,1);assert.equal(ports[0].HostIp,'127.0.0.1');origin=`https://127.0.0.1:${ports[0].HostPort}`;record.origin=origin;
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
function persist(){for(const [name,value] of Object.entries({'complaint-access-orders':Object.values(orders),'complaint-access-identities':actors,'complaint-access-observations':observations,'complaint-access-documents':documents,'complaint-access-ui':selections,'complaint-access-historical':storedHistory,'complaint-access-command-samples':samples})){writeFileSync(join(root,name+'.json'),JSON.stringify(value,null,2)+'\n');}save();}
async function fixtureUser(kind,role){const username=`s91_${runId.slice(0,12)}_${kind}`,r=await fetch(manager,'POST','/api/v1/admin/users',{data:{username,displayName:'هوية اصطناعية للمطابقة '+kind,roleIds:[sql(`SELECT id FROM app_role WHERE code='${role}';`)]},headers:{'X-CSRF-TOKEN':await token(manager)}});status(r,201);const d=await r.json();sensitive.add(d.temporaryPassword);const c=await api();status(await fetch(c,'POST','/api/v1/auth/login',{data:{username,password:d.temporaryPassword},headers:{'X-CSRF-TOKEN':await token(c)}}),200);status(await fetch(c,'POST','/api/v1/auth/change-password',{data:{currentPassword:d.temporaryPassword,newPassword:fixturePassword},headers:{'X-CSRF-TOKEN':await token(c)}}),204);await c.dispose();clients[kind]=await api();await login(clients[kind],username);actors[kind]={...(await get(clients[kind],'/api/v1/auth/me')),username};return actors[kind];}


function financial(){return JSON.parse(sql(`SELECT json_build_object('orders',coalesce((SELECT json_agg(o ORDER BY id) FROM sales_order o),'[]'::json),'lines',coalesce((SELECT json_agg(l ORDER BY id) FROM order_line l),'[]'::json),'payments',coalesce((SELECT json_agg(p ORDER BY id) FROM order_payment p),'[]'::json),'refunds',coalesce((SELECT json_agg(r ORDER BY id) FROM order_refund r),'[]'::json),'receipts',coalesce((SELECT json_agg(to_jsonb(r)-'pdf_bytes'||jsonb_build_object('pdfSha256',encode(sha256(pdf_bytes),'hex')) ORDER BY id) FROM receipt r),'[]'::json),'invoices',coalesce((SELECT json_agg(to_jsonb(i)-'pdf_bytes'||jsonb_build_object('pdfSha256',encode(sha256(pdf_bytes),'hex')) ORDER BY id) FROM invoice i),'[]'::json),'jobs',coalesce((SELECT json_agg(json_build_object('id',j.id,'receipt_id',j.receipt_id,'invoice_id',j.invoice_id,'created_at',j.created_at) ORDER BY id) FROM document_job j),'[]'::json),'reviews',coalesce((SELECT json_agg(e ORDER BY id) FROM order_review_event e),'[]'::json),'commands',coalesce((SELECT json_agg(c ORDER BY operation,idempotency_key) FROM idempotency_record c WHERE operation IN ('payments.confirm','refunds.confirm','invoices.issue')),'[]'::json),'events',coalesce((SELECT json_agg(e ORDER BY event_id) FROM domain_event e),'[]'::json),'sequences',coalesce((SELECT json_agg(s ORDER BY sequencename) FROM pg_sequences s WHERE schemaname='public'),'[]'::json));`));}


const nativeSessions=[],raceEvidence=[],fixtures={};let designFile,bootstrap;
function taskState(){return JSON.parse(sql(`SELECT json_build_object('tasks',coalesce((SELECT json_agg(t ORDER BY id) FROM production_task t),'[]'::json),'links',coalesce((SELECT json_agg(t ORDER BY task_id,position) FROM task_order_line t),'[]'::json),'claims',coalesce((SELECT json_agg(t ORDER BY order_line_id) FROM task_order_line_claim t),'[]'::json),'attachments',coalesce((SELECT json_agg(t ORDER BY task_id,position) FROM task_attachment t),'[]'::json),'commands',coalesce((SELECT json_agg(c ORDER BY idempotency_key) FROM idempotency_record c WHERE operation='tasks.create'),'[]'::json));`));}
function ledger(){const v=financial();delete v.events;delete v.sequences;return v;}
async function readyAll(){for(const o of Object.values(orders))for(const p of o.payments){let s;for(let n=0;n<100;n++){s=await get(manager,`/api/v1/receipts/${p.receiptId}/render`);if(s.renderState==='READY')break;await pause(1000);}assert.equal(s.renderState,'READY');}}
async function upload(c,name){const b=readFileSync(join(root,'synthetic-art/a.png')),boundary='Complaint91'+randomBytes(12).toString('hex'),raw=Buffer.concat([Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="${name}.png"\r\nContent-Type: image/png\r\n\r\n`),b,Buffer.from(`\r\n--${boundary}--\r\n`)]);const r=await fetch(c,'POST','/api/v1/uploads',{raw,headers:{'X-CSRF-TOKEN':await token(c),'Content-Type':`multipart/form-data; boundary=${boundary}`}});status(r,201);return (await r.json()).uploadId;}
async function order(kind,client,amount){const r=await observe(client,'POST','/api/v1/orders',{customerName:'طلب سباق '+kind,customerPhone:'0512345678',billingType:'CUSTOMER',pricingMode:'MANUAL',discountPercent:0,items:Array.from({length:10},(_,n)=>({catalogItemId:item.id,catalogVersion:item.version,quantity:'1.000',unitPriceGross:'115.00',note:'بند '+(n+1)}))},{'Idempotency-Key':keyOf()});assert.equal(r.status,201,JSON.stringify(r));const d=await get(client,`/api/v1/orders/${r.response.id}`),o=orders[kind]={kind,id:d.id,lines:d.lines.map(l=>l.id),payments:[]};if(amount){const p=await observe(clients.cashierA,'POST',`/api/v1/orders/${o.id}/payment`,{amount},{'Idempotency-Key':keyOf()});assert.equal(p.status,200,JSON.stringify(p));o.payments.push(p.response);}return o;}
async function draft(o,index){return {title:'سباق بند '+index,orderId:o.id,orderLineIds:[o.lines[index]],deliveryHours:24,attachments:[{uploadId:await upload(employee,'race-'+keyOf()),kind:'DESIGN',position:1,orderLineId:o.lines[index]}]};}
function persistRaces(){writeFileSync(join(root,'complaint-access-races.json'),JSON.stringify(raceEvidence,null,2)+'\n');}
function invariant(line,winner){const s=taskState(),claims=s.claims.filter(c=>c.order_line_id===line),links=s.links.filter(l=>l.order_line_id===line);assert.equal(claims.length,1);assert.equal(links.length,1);assert.equal(claims[0].first_task_id,winner);assert.equal(links[0].task_id,winner);return {line,winner,claims,links,financialSha256:sha(JSON.stringify(ledger()))};}
async function session(name,role='rowad_runtime'){
 assert.match(name,/^[a-z0-9_-]+$/);assert.ok(['rowad_runtime','postgres'].includes(role));assertOwned('container',db);assert.equal(sql('SHOW data_directory;'),'/var/lib/postgresql/data');
 const appName='rowad91_'+runId.slice(0,12)+'_'+name,stem=join(root,'sql-'+name),entry={name:'native-sql-'+name,command:['docker.exe','exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U',role,'-d','rowad'],startedAtUtc:new Date().toISOString(),role,applicationName:appName,expectedExit:null,state:'RUNNING',inputPath:stem+'.sql',stdoutPath:stem+'.stdout.log',stderrPath:stem+'.stderr.log'};commands.push(entry);
 const child=spawn('docker.exe',entry.command.slice(1),{windowsHide:true,stdio:['pipe','pipe','pipe']});let out='',err='',inputText='',ended=false;child.stdin.on('error',()=>{});child.stdout.on('data',b=>{out+=b.toString('utf8');});child.stderr.on('data',b=>{err+=b.toString('utf8');});const done=new Promise((resolve,reject)=>{child.on('error',reject);child.on('close',code=>{ended=true;entry.exitCode=code;entry.completedAtUtc=new Date().toISOString();noSecrets(out+err);writeFileSync(entry.stdoutPath,out);writeFileSync(entry.stderrPath,err);entry.stdoutSha256=sha(out);entry.stderrSha256=sha(err);entry.inputSha256=sha(inputText);entry.sqlState=(err.match(/ERROR:\s+([0-9A-Z]{5}):/)??[])[1]??null;entry.state=code===entry.expectedExit?'PASS':'FAIL';save();resolve(entry);});});
 const s={entry,child,done,send:text=>{assert.ok(!ended,'SQL session still active');inputText+=text+'\n';writeFileSync(entry.inputPath,inputText);child.stdin.write(text+'\n');},expect:n=>entry.expectedExit=n,wait:async marker=>{for(let n=0;n<100;n++){if(out.includes(marker))return;if(ended)throw new Error(name+' terminated before '+marker+': '+err);await pause(50);}throw new Error(name+' did not reach '+marker);},finish:async expected=>{entry.expectedExit=expected;if(!ended)child.stdin.end();const e=await Promise.race([done,pause(15000).then(()=>{throw new Error(name+' native completion timeout');})]);assert.equal(e.exitCode,expected);assert.equal(e.state,'PASS');return e;},get ended(){return ended;}};
 nativeSessions.push(s);s.send(`\\set VERBOSITY verbose\nSET application_name='${appName}'; SELECT current_user||'|'||pg_backend_pid(); SELECT 'SESSION_READY';`);await s.wait('SESSION_READY');s.pid=Number((out.match(new RegExp(role+'\\|(\\d+)'))??[])[1]);assert.ok(s.pid>0);entry.backendPid=s.pid;save();return s;
}
async function sqlRun(name,text,expected=0,code){const s=await session(name);s.expect(expected);s.send(text);const e=await s.finish(expected);if(code)assert.equal(e.sqlState,code);return e;}
async function parent(name,owner=actors.ownerA.id){const id=randomUUID();await sqlRun('parent-'+name,`BEGIN; INSERT INTO production_task(id,number_value,created_by,title,status,delivery_hours,delivery_deadline_at) VALUES('${id}',nextval('task_number_seq'),'${owner}','Native parent ${name}','CREATED',24,current_timestamp+interval '24 hours'); INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) VALUES('${id}','${designFile}','${owner}','DESIGN',1); COMMIT;`);return id;}
async function blocked(pid,blocker){for(let n=0;n<35;n++){const raw=sql(`SELECT row_to_json(x) FROM (SELECT pid,state,wait_event_type,wait_event,pg_blocking_pids(pid) AS blockers FROM pg_stat_activity WHERE pid=${pid}) x;`);if(raw){const e=JSON.parse(raw);if(e.wait_event_type==='Lock'&&e.blockers.includes(blocker))return e;}await pause(100);}assert.fail('No actual lock wait observed for '+pid+' behind '+blocker);}
async function blockedApi(blocker){for(let n=0;n<35;n++){const raw=sql(`SELECT row_to_json(x) FROM (SELECT pid,state,wait_event_type,wait_event,pg_blocking_pids(pid) AS blockers FROM pg_stat_activity WHERE usename='rowad_runtime' AND state='active' AND pid<>${blocker} AND ${blocker}=ANY(pg_blocking_pids(pid))) x;`);if(raw){const e=JSON.parse(raw);if(e.wait_event_type==='Lock')return e;}await pause(100);}assert.fail('API did not reach its database lock wait');}
async function raceCase(facts,fn){await readyAll();const before=ledger();try{await fn();}finally{const after=ledger();facts.financialBeforeSha256=sha(JSON.stringify(before));facts.financialAfterSha256=sha(JSON.stringify(after));persistRaces();assert.deepEqual(after,before,'Task execution leaves the financial ledger unchanged');}}
async function closeAllGates(){for(const s of nativeSessions)if(!s.ended){try{s.expect(0);s.send('ROLLBACK;');await s.finish(0);}catch{sql(`SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE pid=${s.pid} AND application_name='${s.entry.applicationName}';`);await s.done;}}}
const heldRequests=[],createdComplaints=[],acceptedInputs=[],downloadChecks=[],rejectedInputs=[],textChecks=[],uiChecks=[];
let pngA,types,initialLedger;const countPool=[];
function businessState(){return {...taskState(),...JSON.parse(sql(`SELECT json_build_object('complaints',coalesce((SELECT json_agg(c ORDER BY id) FROM complaint c),'[]'::json),'complaintAttachments',coalesce((SELECT json_agg(a ORDER BY complaint_id,position) FROM complaint_attachment a),'[]'::json),'files',coalesce((SELECT json_agg(f ORDER BY id) FROM file_object f),'[]'::json),'uploads',coalesce((SELECT json_agg(u ORDER BY id) FROM temporary_upload u),'[]'::json),'cleanupJobs',coalesce((SELECT json_agg(j ORDER BY id) FROM file_cleanup_job j),'[]'::json));`))};}
function assertState(r,n,code){assert.equal(r.status,n,JSON.stringify(r));if(code)assert.equal(r.response.code,code,JSON.stringify(r));}
function arabic(r,n,code){assertState(r,n,code);assert.match(r.response.message,/[\u0600-\u06ff]/);assert.ok(!/SQLException|org\.springframework|java\.lang|stacktrace|password_hash/i.test(JSON.stringify(r.response)));assert.ok(typeof r.response.requestId==='string'&&r.response.requestId.length);return r;}
function uploadRow(id){return JSON.parse(sql(`SELECT row_to_json(u) FROM temporary_upload u WHERE id='${id}';`));}
function payload(overrides={}){return {anonymous:false,typeCode:'DESIGN',title:'شكوى عربية للاختبار',body:'تفاصيل شكوى دون اشتراط ملف تصميم',uploadIds:[],...overrides};}
async function send(c,data){return observe(c,'POST','/api/v1/complaints',data);}
async function madeComplaint(c,data){const r=await send(c,data);assertState(r,201);assert.deepEqual(Object.keys(r.response).sort(),['createdAt','id']);assert.match(r.response.id,/^[a-f0-9-]{36}$/);assert.ok(Number.isFinite(Date.parse(r.response.createdAt)));const d=await get(c,`/api/v1/complaints/${r.response.id}`);assert.equal(d.complaint.status,'PENDING');assert.equal(d.complaint.version,0);assert.equal(d.complaint.typeCode,data.typeCode);assert.equal(d.complaint.title,data.title.trim());assert.equal(d.body,data.body.trim());assert.equal(d.attachments.length,data.uploadIds.length);assert.equal(d.complaint.attachmentCount,data.uploadIds.length);assert.equal(d.complaint.anonymous,data.anonymous??false);assert.ok(!('submittedBy' in d.complaint));for(let i=0;i<data.uploadIds.length;i++){const original=acceptedInputs.find(u=>u.uploadId===data.uploadIds[i]);assert.ok(original);original.fileId=d.attachments[i].id;}createdComplaints.push({id:r.response.id,request:data,detail:d,creatorId:(await get(c,'/api/v1/auth/me')).id,source:'DIRECT_API'});persist91();return d;}
async function rejectedComplaint(c,data,n,code){const before=businessState(),r=arabic(await send(c,data),n,code);assert.equal(businessState().complaints.length,before.complaints.length);assert.deepEqual(businessState().complaintAttachments,before.complaintAttachments);textChecks.push({request:data,response:r.response,status:r.status});persist91();return r;}
async function stageFor(c,name,bytes=pngA,mime='application/octet-stream',expected=201){const boundary='Complaint91'+randomBytes(12).toString('hex'),raw=Buffer.concat([Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="${name}"\r\nContent-Type: ${mime}\r\n\r\n`),bytes,Buffer.from(`\r\n--${boundary}--\r\n`)]),r=await result(await fetch(c,'POST','/api/v1/uploads',{raw,headers:{'X-CSRF-TOKEN':await token(c),'Content-Type':`multipart/form-data; boundary=${boundary}`}}),'POST','/api/v1/uploads');
 if(expected!==201){arabic(r,expected,'UNSUPPORTED_DESIGN_FILE');rejectedInputs.push({name,bytes:bytes.length,sha256:sha(bytes),response:r.response,status:r.status});persist91();return r;}
 assertState(r,201);assert.equal(r.response.status,'STAGED');assert.equal(r.response.byteSize,bytes.length);const u=uploadRow(r.response.uploadId);assert.equal(u.state,'STAGED');assert.equal(u.sha256,sha(bytes));assert.equal(u.byte_size,bytes.length);assert.equal(u.file_id,null);acceptedInputs.push({uploadId:u.id,name,normalizedName:u.original_name,bytes:bytes.length,sha256:sha(bytes),uploaderId:u.uploader_id});persist91();return u.id;
}
async function downloaded(c,complaintId,attachment){const path=`/api/v1/complaints/${complaintId}/files/${attachment.id}`,r=await fetch(c,'GET',path),bytes=await r.body(),h=r.headers();assert.equal(r.status(),200);const original=acceptedInputs.find(u=>u.fileId===attachment.id);assert.ok(original,'Independently recorded original input');assert.equal(bytes.length,original.bytes);assert.equal(sha(bytes),original.sha256);assert.equal(h['content-type'],'application/octet-stream');assert.ok(h['content-disposition'].startsWith('attachment;'));assert.equal(Number(h['content-length']),bytes.length);assert.ok(h['cache-control'].includes('no-store'));const x={path,status:r.status(),bytes:bytes.length,sha256:sha(bytes),name:attachment.name};downloadChecks.push(x);persist91();return x;}

const model=[],queryChecks=[],boundaryChecks=[],browserChecks=[];
const names={};let fileA,fileB,reviewRole,reviewRows;
const reviewPath='/api/v1/complaints';
function esc91(v){return "'"+String(v).replaceAll("'","''")+"'";}
function expected91(filters={},owner){
 let rows=model.filter(c=>!owner||c.owner===owner);
 if(filters.status&&!['ALL',''].includes(filters.status))rows=rows.filter(c=>c.status===filters.status);
 if(filters.typeCode?.trim())rows=rows.filter(c=>c.typeCode===filters.typeCode);
 if(filters.anonymous!==undefined&&filters.anonymous!=='')rows=rows.filter(c=>c.anonymous===(String(filters.anonymous)==='true'));
 if(filters.search?.trim()){const s=filters.search.trim().toLowerCase();rows=rows.filter(c=>c.title.toLowerCase().includes(s)||c.body.toLowerCase().includes(s));}
 if(filters.from)rows=rows.filter(c=>Date.parse(c.createdAt)>=Date.parse(filters.from+'T00:00:00+03:00'));
 if(filters.to)rows=rows.filter(c=>Date.parse(c.createdAt)<Date.parse(filters.to+'T00:00:00+03:00')+86400000);
 return rows.sort((a,b)=>Date.parse(b.createdAt)-Date.parse(a.createdAt)||(a.id<b.id?1:a.id>b.id?-1:0));
}
async function page91(c,filters={},owner,{page=0,size=20,omit=false}={}){
 const q=new URLSearchParams(omit?{}:{page:String(page),size:String(size),...filters});
 const path=reviewPath+(owner?'/mine':'')+(q.size?'?'+q:'');const response=await fetch(c,'GET',path);status(response,200);assert.ok(response.headers()['cache-control'].includes('no-store'));const p=await response.json();
 const effective=owner?{status:filters.status}:filters.status?filters:{...filters,status:'PENDING'};
 const all=expected91(effective,owner),want=all.slice(page*size,(page+1)*size);
 assert.deepEqual(Object.keys(p).sort(),['items','page','size','totalElements']);assert.equal(p.page,page);assert.equal(p.size,size);assert.equal(p.totalElements,all.length);assert.deepEqual(p.items.map(i=>i.id),want.map(i=>i.id));
 for(let n=0;n<want.length;n++){const a=p.items[n],e=want[n];assert.equal(a.typeCode,e.typeCode);assert.equal(a.title,e.title);assert.equal(a.status,e.status);assert.equal(a.anonymous,e.anonymous);assert.equal(Date.parse(a.createdAt),Date.parse(e.createdAt));assert.equal(a.attachmentCount,e.files.length);assert.equal(a.creatorName,e.anonymous?null:names[e.owner]);assert.equal(a.version,e.status==='PENDING'?0:1);assert.equal(a.decisionReply,e.reply??null);assert.equal(a.decidedAt===null,e.status==='PENDING');assert.ok(!('submittedBy'in a)&&!('body'in a)&&!('passwordHash'in a));}
 queryChecks.push({path,page:p.page,size:p.size,total:p.totalElements,ids:p.items.map(i=>i.id),owner:owner??null});persist91();return p;
}
function persist91(){writeFileSync(join(root,'complaint-access-checks.json'),JSON.stringify({model,queryChecks,boundaryChecks,browserChecks},null,2)+'\n');persist();}
async function denial91(c,path,n,code){const r=arabic(await observe(c,'GET',path),n,code);boundaryChecks.push({path,status:r.status,code:r.response.code});persist91();return r;}
async function adopt91(c,change){const d=await madeComplaint(c,payload(change));const owner=(await get(c,'/api/v1/auth/me')).id;const row={id:d.complaint.id,owner,typeCode:d.complaint.typeCode,title:d.complaint.title,body:d.body,anonymous:d.complaint.anonymous,createdAt:d.complaint.createdAt,status:'PENDING',files:d.attachments,reply:null};model.push(row);persist91();return row;}
caseTest('fresh PostgreSQL current migration chain current candidate and two usable protected managers with empty lists',async facts=>{
 manager=await api();anonymous=await api();await login(manager);clients.secondManager=await api();await login(clients.secondManager,accounts.other);
 actors.manager=await get(manager,'/api/v1/auth/me');actors.secondManager=await get(clients.secondManager,'/api/v1/auth/me');
 for(const[k,r]of[['ownerA','EMPLOYEE'],['ownerB','TECHNICIAN'],['cashierA','CASHIER']])await fixtureUser(k,r);
 const roleBody={code:'REVIEW91_'+runId.slice(0,12).toUpperCase(),nameAr:'تفويض تجريبي للشكاوى',descriptionAr:'هوية اختبار معزولة',permissionKeys:['complaints.read']};arabic(await observe(manager,'POST','/api/v1/admin/roles',roleBody),409,'COMPLAINT_MANAGER_ONLY');assert.equal(sql(`SELECT count(*) FROM app_role WHERE code=${esc91(roleBody.code)};`),'0');const rr=await observe(manager,'POST','/api/v1/admin/roles',{...roleBody,permissionKeys:[]});assertState(rr,201);reviewRole=rr.response;sql(`INSERT INTO role_permission(id,role_id,permission_key) VALUES('${randomUUID()}','${reviewRole.id}','complaints.read');`);await fixtureUser('delegated',reviewRole.code);facts.customProtectedGrantRejectedByAdministration=true;facts.customGrantAdversarialFixture='isolated SQL insertion before user creation, not an allowed administration flow';
 for(const a of Object.values(actors))names[a.id]=a.displayName;
 assert.ok(actors.manager.protectedManager&&actors.secondManager.protectedManager);assert.ok(actors.manager.permissions.includes('complaints.read')&&actors.secondManager.permissions.includes('complaints.read'));assert.equal(actors.delegated.protectedManager,false);assert.ok(actors.delegated.permissions.includes('complaints.read'));
 employee=clients.ownerA;pngA=readFileSync(join(root,'synthetic-art/a.png'));initialLedger=ledger();types=await get(employee,reviewPath+'/types');assert.equal(types.length,10);
 await page91(manager,{},undefined,{omit:true});await page91(employee,{},actors.ownerA.id,{omit:true});facts.protectedManagers=2;facts.realPostgres=true;facts.sourceFiles=556;facts.newApplicationImplementation=false;
});
caseTest('independent mixed-owner state date type and anonymity fixture plus two actual manager decisions',async facts=>{
 const owners=[...Array(30).fill(actors.ownerA.id),...Array(10).fill(actors.ownerB.id),...Array(4).fill(actors.manager.id),...Array(2).fill(actors.secondManager.id)];
 const dates=['2026-08-11T20:59:59.999Z','2026-08-11T21:00:00.000Z','2026-08-12T20:59:59.999Z','2026-08-12T21:00:00.000Z','2026-08-12T09:00:00.000Z'];let seed='BEGIN;';
 for(let i=0;i<owners.length;i++){const state=i%4===0?'ACCEPTED':i%4===1?'REJECTED':'PENDING',row={id:randomUUID(),owner:owners[i],typeCode:types[i%10].code,title:`شكوى تحقق ${i}${i%7===0?' titleNeedle':''}${i===3?' literal%marker':''}`,body:`تفصيل عربي ${i}${i%9===0?' BODYneedle':''}${i===4?' literal_marker':''}${i===5?' slash\\marker':''}`,anonymous:i%2===0,createdAt:dates[i%dates.length],status:state,reply:state==='PENDING'?null:'رد اصطناعي محفوظ '+i,files:[]};model.push(row);seed+=`INSERT INTO complaint(id,submitted_by,type_code,title,body,anonymous,created_at,status,decision_reply,decided_by,decided_at,version) VALUES(${[row.id,row.owner,row.typeCode,row.title,row.body].map(esc91).join(',')},${row.anonymous},${esc91(row.createdAt)},${esc91(state)},${row.reply?esc91(row.reply):'NULL'},${row.reply?esc91(i%2?actors.secondManager.id:actors.manager.id):'NULL'},${row.reply?"'2026-08-13T06:00:00Z'":'NULL'},${row.reply?1:0});`;}
 sql(seed+'COMMIT;');
 const ua=await stageFor(employee,'مرفق صاحب الشكوى.png'),ub=await stageFor(clients.ownerB,'مرفق فني صاحب الشكوى.png');fileA=await adopt91(employee,{title:'شكوى ملف للمدير الأول',uploadIds:[ua]});fileB=await adopt91(clients.ownerB,{title:'شكوى ملف للمدير الثاني',anonymous:true,uploadIds:[ub]});
 for(const[row,c,state]of[[fileA,manager,'ACCEPTED'],[fileB,clients.secondManager,'REJECTED']]){row.reply='رد مدير مخول '+state;const r=await observe(c,'POST',`${reviewPath}/${row.id}/decision`,{status:state,reply:row.reply,version:0});assertState(r,200);row.status=state;assert.equal(r.response.complaint.version,1);}
 reviewRows=JSON.parse(sql('SELECT coalesce(json_agg(c ORDER BY id),\'[]\'::json) FROM complaint c;'));assert.equal(reviewRows.length,48);persist91();facts.fixtureRows=48;facts.directSeedRows=46;facts.apiCreatedRows=2;facts.realDecisionsByDifferentManagers=2;facts.dateBoundaryFixtures=dates;
});
caseTest('manager default PENDING page size20 deterministic pagination and explicit sizes1 to100',async facts=>{
 for(const c of[manager,clients.secondManager]){const p=await page91(c,{},undefined,{omit:true});assert.equal(p.items.length,20);assert.ok(p.totalElements>20);await page91(c,{},undefined,{page:1});await page91(c,{},undefined,{page:2});}
 for(const size of[1,7,20,100])for(const page of[0,1,9])await page91(manager,{status:'ALL'},undefined,{size,page});facts.defaultStatus='PENDING';facts.defaultSize=20;facts.sort='created_at DESC,id DESC';facts.totalIndependentOfPage=true;
});
caseTest('creator-own mine includes all states by default and cannot broaden ownership with forged filters',async facts=>{
 for(const[k,c]of[['ownerA',employee],['ownerB',clients.ownerB],['manager',manager],['secondManager',clients.secondManager],['cashierA',clients.cashierA],['delegated',clients.delegated]]){await page91(c,{},actors[k].id,{omit:true});for(const state of['ALL','PENDING','ACCEPTED','REJECTED'])await page91(c,{status:state},actors[k].id,{size:100});}
 await page91(employee,{},actors.ownerA.id,{page:1});await page91(employee,{},actors.ownerA.id,{page:2});
 const forged={status:'ALL',submittedBy:actors.ownerB.id,ownerId:actors.ownerB.id,scope:'ALL',typeCode:'UNKNOWN',search:'no match',anonymous:'true',from:'2099-01-01',to:'1900-01-01'};await page91(employee,forged,actors.ownerA.id);facts.mineDefaultAllStatuses=true;facts.unsupportedMineFiltersIgnored=true;facts.ownerCannotBeSelected=true;
});
caseTest('every supported status and all ten type filters have exact counts for both managers',async facts=>{
 for(const c of[manager,clients.secondManager]){for(const status of['ALL','PENDING','ACCEPTED','REJECTED',''])await page91(c,{status},undefined,{size:100});for(const t of types)await page91(c,{status:'ALL',typeCode:t.code},undefined,{size:100});}facts.statuses=['ALL','PENDING','ACCEPTED','REJECTED','empty HTTP parameter defaults PENDING'];facts.typeCodes=types.map(t=>t.code);
});
caseTest('anonymity filters counts creator masking and authorized details retain own access',async facts=>{
 for(const c of[manager,clients.secondManager])for(const anonymous of['true','false'])await page91(c,{status:'ALL',anonymous},undefined,{size:100});
 for(const row of[fileA,fileB,model[0],model[1]])for(const c of[manager,clients.secondManager,row.owner===actors.ownerA.id?employee:clients.ownerB]){const d=await get(c,`${reviewPath}/${row.id}`);assert.equal(d.body,row.body);assert.equal(d.complaint.creatorName,row.anonymous?null:names[row.owner]);assert.equal(d.complaint.attachmentCount,row.files.length);assert.ok(!JSON.stringify(d).includes('submittedBy'));}facts.anonymousIsDisplaySuppression=true;facts.serverIdentityRetained=true;
});
caseTest('title and body searches trim case-fold and treat percent underscore backslash as literals',async facts=>{
 const terms=['titleNeedle','TITLEneedle',' BODYneedle ','تفصيل عربي','literal%marker','literal_marker','slash\\marker','%','_','\\',"' OR 1=1 --",'لا توجد نتيجة',' '.repeat(4)];for(const search of terms)await page91(manager,{status:'ALL',search},undefined,{size:100});facts.terms=terms;facts.noWildcardExpansion=true;facts.titleAndBody=true;
});
caseTest('creation-date filters use inclusive Riyadh dates and exclusive next midnight',async facts=>{
 for(const filters of[{from:'2026-08-12',to:'2026-08-12'},{from:'2026-08-12'},{to:'2026-08-12'},{from:'2026-08-11',to:'2026-08-13'},{from:'2099-01-01',to:'2099-01-01'}])for(const c of[manager,clients.secondManager])await page91(c,{status:'ALL',...filters},undefined,{size:100});facts.localBoundary='21:00:00Z preceding UTC date';facts.nextMidnightExcluded=true;
});
caseTest('combined state type anonymity text and date filters count only the intersection',async facts=>{
 for(const row of[model[2],model[7],model[12],model[25]]){const date=new Date(Date.parse(row.createdAt)+10800000).toISOString().slice(0,10);await page91(manager,{status:row.status,typeCode:row.typeCode,anonymous:String(row.anonymous),search:row.title,from:date,to:date},undefined,{size:1});}
 await page91(manager,{status:'ALL',typeCode:'OTHER',anonymous:'true',search:'no-match'},undefined,{page:5,size:7});facts.emptyIntersectionAndOutOfRangePage=true;
});
caseTest('invalid page sizes offsets enums search dates booleans and malformed IDs fail in Arabic without writes',async facts=>{
 const before=sql('SELECT md5(string_agg(row_to_json(c)::text,\'\' ORDER BY id)) FROM complaint c;');
 for(const [q,n,code]of[['page=-1',422,'COMPLAINT_PAGE_INVALID'],['size=0',422,'COMPLAINT_PAGE_INVALID'],['size=101',422,'COMPLAINT_PAGE_INVALID'],['page=2147483647&size=2',422,'COMPLAINT_PAGE_INVALID'],['page=bad',400,'MALFORMED_REQUEST'],['status=UNKNOWN',422,'COMPLAINT_FILTER_INVALID'],['status=%20PENDING%20',422,'COMPLAINT_FILTER_INVALID'],['typeCode=design',422,'COMPLAINT_FILTER_INVALID'],['anonymous=unknown',400,'MALFORMED_REQUEST'],['from=2026-02-30',422,'COMPLAINT_FILTER_INVALID'],['from=2026-08-13&to=2026-08-12',422,'COMPLAINT_FILTER_INVALID'],['to=not-date',422,'COMPLAINT_FILTER_INVALID'],['search='+encodeURIComponent('س'.repeat(101)),422,'COMPLAINT_FILTER_INVALID'],['search='+encodeURIComponent('ع\u202e'),422,'COMPLAINT_FILTER_INVALID']])await denial91(manager,reviewPath+'?'+q,n,code);
 for(const q of['size=101','page=-1','page=2147483647&size=2'])await denial91(employee,reviewPath+'/mine?'+q,422,'COMPLAINT_PAGE_INVALID');await denial91(employee,reviewPath+'/mine?status=UNKNOWN',422,'COMPLAINT_FILTER_INVALID');await denial91(employee,reviewPath+'/not-a-uuid',400,'MALFORMED_REQUEST');assert.equal(sql('SELECT md5(string_agg(row_to_json(c)::text,\'\' ORDER BY id)) FROM complaint c;'),before);facts.invalidQueriesDidNotMutate=true;
});
caseTest('direct-ID detail copied file URLs cross-parent IDs and unauthenticated requests obey current scope',async facts=>{
 for(const c of[manager,clients.secondManager])for(const row of[fileA,fileB]){const d=await get(c,`${reviewPath}/${row.id}`);assert.equal(d.body,row.body);await downloaded(c,row.id,row.files[0]);}
 await downloaded(employee,fileA.id,fileA.files[0]);await downloaded(clients.ownerB,fileB.id,fileB.files[0]);
 for(const c of[employee,clients.ownerB,clients.cashierA,clients.delegated]){const actor=await get(c,'/api/v1/auth/me');const foreign=actor.id===fileA.owner?fileB:fileA;await denial91(c,reviewPath,403,'FORBIDDEN');await denial91(c,`${reviewPath}/${foreign.id}`,403,'FORBIDDEN');await denial91(c,`${reviewPath}/${foreign.id}/files/${foreign.files[0].id}`,404,'COMPLAINT_FILE_NOT_FOUND');}
 for(const c of[manager,employee]){await denial91(c,`${reviewPath}/${randomUUID()}`,404,'COMPLAINT_NOT_FOUND');await denial91(c,`${reviewPath}/${fileA.id}/files/${fileB.files[0].id}`,404,'COMPLAINT_FILE_NOT_FOUND');}
 for(const path of[reviewPath,reviewPath+'/mine',`${reviewPath}/${fileA.id}`,`${reviewPath}/${fileA.id}/files/${fileA.files[0].id}`])await denial91(anonymous,path,401,'UNAUTHENTICATED');facts.existingForeignDetail403=true;facts.missingDetail404=true;facts.foreignAndMismatchedFiles404=true;facts.downloadsHashVerified=true;
});
caseTest('explicit grant alone cannot review and protected membership without complaints.read cannot review',async facts=>{
 const before=sql('SELECT md5(string_agg(row_to_json(c)::text,\'\' ORDER BY id)) FROM complaint c;');let role=(await get(manager,'/api/v1/admin/roles')).find(r=>r.code==='SYSTEM_MANAGER');const original=[...role.permissionKeys];assert.ok(original.includes('complaints.read'));
 const edit=await observe(manager,'PUT','/api/v1/admin/roles/'+role.id,{nameAr:role.nameAr,descriptionAr:role.descriptionAr,permissionKeys:original.filter(p=>p!=='complaints.read')},match(role));assertState(edit,200);
 const stale=await observe(clients.secondManager,'GET',reviewPath);arabic(stale,401,'SESSION_REVOKED');await manager.dispose();manager=await api();await login(manager);await clients.secondManager.dispose();clients.secondManager=await api();await login(clients.secondManager,accounts.other);
 for(const c of[manager,clients.secondManager]){const me=await get(c,'/api/v1/auth/me');assert.ok(me.protectedManager&&!me.permissions.includes('complaints.read'));await denial91(c,reviewPath,403,'FORBIDDEN');await denial91(c,`${reviewPath}/${fileA.id}`,403,'FORBIDDEN');await denial91(c,`${reviewPath}/${fileA.id}/files/${fileA.files[0].id}`,404,'COMPLAINT_FILE_NOT_FOUND');await page91(c,{},me.id);arabic(await observe(c,'POST',`${reviewPath}/${fileA.id}/decision`,{status:'ACCEPTED',reply:'محاولة غير مخولة',version:1}),403,'FORBIDDEN');}
 arabic(await observe(clients.delegated,'POST',`${reviewPath}/${fileA.id}/decision`,{status:'ACCEPTED',reply:'تفويض دون عضوية محمية',version:1}),403,'FORBIDDEN');
 role=(await get(manager,'/api/v1/admin/roles')).find(r=>r.id===role.id);assertState(await observe(manager,'PUT','/api/v1/admin/roles/'+role.id,{nameAr:role.nameAr,descriptionAr:role.descriptionAr,permissionKeys:original},match(role)),200);await manager.dispose();manager=await api();await login(manager);await clients.secondManager.dispose();clients.secondManager=await api();await login(clients.secondManager,accounts.other);for(const c of[manager,clients.secondManager])await page91(c,{status:'ALL'},undefined,{size:100});assert.equal(sql('SELECT md5(string_agg(row_to_json(c)::text,\'\' ORDER BY id)) FROM complaint c;'),before);facts.membershipAndGrantBothRequired=true;facts.staleSessionRevoked=true;facts.twoManagersRestored=true;facts.noComplaintRowsChanged=true;
});
caseTest('actual Arabic pages default to pending20 allow both managers filter reset pagination and own-only nonmanagers',async facts=>{
 browser=await chromium.launch({headless:true,executablePath:input.browserExecutable});
 for(const[k,c]of[['manager',manager],['secondManager',clients.secondManager],['ownerA',employee],['delegated',clients.delegated]]){const ctx=await browser.newContext({ignoreHTTPSErrors:true,storageState:await c.storageState(),viewport:{width:1280,height:960}}),page=await ctx.newPage(),errors=[],external=[],seen=[];page.on('pageerror',e=>errors.push(e.message));page.on('request',r=>{const u=new URL(r.url());if(u.origin!==origin)external.push(u.origin);if(u.pathname===reviewPath||u.pathname===reviewPath+'/mine')seen.push(u.pathname+u.search);});await page.goto(origin+'/complaints');await page.getByRole('heading',{name:'الشكاوى',exact:true}).waitFor();const own=page.locator('[aria-labelledby="my-complaints-title"]');await own.getByText(/الصفحة 1 من/).waitFor();assert.equal(await own.locator('.complaints__list button').count(),Math.min(20,expected91({},actors[k].id).length));const incoming=page.locator('[aria-labelledby="complaints-list-title"]');
 if(k==='manager'||k==='secondManager'){await incoming.locator('.complaints__list button').first().waitFor();assert.equal(await incoming.locator('.complaints__list button').count(),20);await incoming.getByRole('button',{name:'التالي',exact:true}).click();await incoming.getByText('الصفحة 2 من 2',{exact:true}).waitFor();await incoming.getByRole('button',{name:'تصفية الشكاوى',exact:true}).click();const f=page.locator('#complaints-filters');await f.getByRole('combobox').nth(0).selectOption('ALL');await f.getByLabel('بحث في العنوان والنص',{exact:true}).fill('literal%marker');await f.getByRole('button',{name:'تطبيق الفلاتر',exact:true}).click();await incoming.getByText('1 شكوى مطابقة',{exact:true}).waitFor();await incoming.getByText('الصفحة 1 من 1',{exact:true}).waitFor();assert.equal(await incoming.locator('.complaints__list button').count(),1);await incoming.locator('.complaints__list button').first().click();await page.locator('.complaints__body').first().waitFor();await f.getByRole('button',{name:'إعادة الضبط',exact:true}).click();await incoming.getByText('الصفحة 1 من 2',{exact:true}).waitFor();assert.ok(seen.some(p=>p.includes('status=PENDING')&&p.includes('size=20')));}
 else{assert.equal(await incoming.count(),0);assert.ok(seen.every(p=>p.startsWith(reviewPath+'/mine')));}
 assert.deepEqual(errors,[]);assert.deepEqual(external,[]);const shot=join(root,'complaint-access-'+k+'.png');await page.screenshot({path:shot,fullPage:true});const fact={kind:k,seen,errors,external,screenshot:shot};browserChecks.push(fact);facts[k]=fact;await ctx.close();persist91();}
});
caseTest('independent database reference hashes provenance and unchanged ledger reconcile all48 complaints',async facts=>{
 const s=businessState();assert.equal(s.complaints.length,48);assert.equal(model.length,48);for(const row of model){const dbrow=s.complaints.find(c=>c.id===row.id);assert.equal(dbrow.submitted_by,row.owner);assert.equal(dbrow.title,row.title);assert.equal(dbrow.body,row.body);assert.equal(dbrow.status,row.status);assert.equal(dbrow.anonymous,row.anonymous);assert.equal(Date.parse(dbrow.created_at),Date.parse(row.createdAt));assert.equal(dbrow.decision_reply,row.reply);}
 for(const[row,actor]of[[fileA,actors.manager.id],[fileB,actors.secondManager.id]])assert.equal(s.complaints.find(c=>c.id===row.id).decided_by,actor);
 assert.equal(s.files.length,2);assert.equal(s.complaintAttachments.length,2);const originals=[];for(const f of s.files){const original=acceptedInputs.find(u=>u.fileId===f.id),path=join(root,'storage/uploads/final',f.storage_key,'blob');assert.ok(original);assert.equal(sha(readFileSync(path)),original.sha256);assert.equal(statSync(path).size,original.bytes);assert.equal(s.complaintAttachments.filter(a=>a.file_id===f.id).length,1);originals.push({fileId:f.id,path,bytes:original.bytes,sha256:original.sha256});}
 assert.equal(s.tasks.length,0);assert.equal(s.attachments.length,0);assert.deepEqual(ledger(),initialLedger);facts.complaintCount=48;facts.attachmentCount=2;facts.queryChecks=queryChecks.length;facts.boundaryChecks=boundaryChecks.length;facts.browserChecks=browserChecks.length;facts.originals=originals;facts.businessState=s;facts.noCommercialMutation=true;writeFileSync(join(root,'complaint-access-final-facts.json'),JSON.stringify(facts,null,2)+'\n');persist91();
});

after(async()=>{
 try{writeFileSync(join(root,'complaint-access-final-task-state.json'),JSON.stringify(businessState(),null,2)+'\n');writeFileSync(join(root,'complaint-access-final-ledger.json'),JSON.stringify(ledger(),null,2)+'\n');}catch(error){record.finalSnapshotError=String(error.message);}
 for(const q of heldRequests){q.req.destroy();await q.done;} await closeAllGates();const cleanupErrors=[],finalStates=[];if(browser)await browser.close();for(const c of [...new Set([manager,employee,anonymous,...Object.values(clients)])])if(c)await c.dispose();
 
 for(const resource of [...resources].reverse()){
  if(resource.removed)continue;
  try{const o=assertOwned(resource.kind,resource.id);if(resource.kind==='container'){
    finalStates.push({runtimeConfig:runtimeConfig(o),id:o.Id,name:o.Name,image:o.Image,exitCode:o.State.ExitCode,oomKilled:o.State.OOMKilled,status:o.State.Status,error:o.State.Error});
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
 record.ownedResourcesRemoved=stopped&&cleanupErrors.length===0;record.cleanupErrors=cleanupErrors;record.containerStatesBeforeRemoval=finalStates;writeFileSync(join(root,'complaint-access-command-samples.json'),JSON.stringify(samples,null,2)+'\n');
 if(existing){const now=snapshot();record.existingResourcesUnchanged=JSON.stringify(existing)===JSON.stringify(now);writeFileSync(join(root,'existing-after.json'),JSON.stringify(now,null,2));}else record.existingResourcesUnchanged=false;
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===14&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
