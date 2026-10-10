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
const root=resolve(process.env.ROWAD_COMMERCIAL_SNAPSHOTS_ROOT??'');
const runId=process.env.ROWAD_COMMERCIAL_SNAPSHOTS_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/commercial-snapshots',runId));
assert.equal(readFileSync(join(root,'ROWAD_COMMERCIAL_SNAPSHOTS.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s54-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:54,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:true,fixtureStorageBudget:{hostReserveBytes:1073741824,backupForecastBytes:1073741824,productionDefaultsUnchanged:true},syntheticArtworkOnly:true};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress;
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s54_${runId.slice(0,12)}_manager`,other:`s54_${runId.slice(0,12)}_manager_b`,employee:`s54_${runId.slice(0,12)}_employee`};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'commercial-snapshots-54','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=commercial-snapshots-54`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);return ids.map(id=>{const o=inspect('container',id);return {id:o.Id,name:o.Name,image:o.Image,status:o.State.Status,running:o.State.Running,mounts:o.Mounts.map(m=>({type:m.Type,source:m.Source,destination:m.Destination})),ports:o.HostConfig.PortBindings};}).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_COMMERCIAL_SNAPSHOTS.marker']),runId);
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
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_COMMERCIAL_SNAPSHOTS.marker'],runId+'\n');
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


let manager,employee,anonymous,technician;const clients={},samples=[],orders={},documents=[],tasks=[];let item,companyA,companyB,logoA,logoB;
const category='00000000-0000-4000-8000-000000000001';
const pause=ms=>new Promise(r=>setTimeout(r,ms));
const match=d=>({'If-Match':JSON.stringify(String(d.version))});
async function mutation(c,method,path,data,headers={}){return fetch(c,method,path,{data,headers:{'X-CSRF-TOKEN':await token(c),...headers}});}
async function observe(c,method,path,data,headers={}){const r=method==='GET'?await fetch(c,method,path):await mutation(c,method,path,data,headers),v={method,path,status:r.status(),response:r.status()===204?null:await r.json(),...(data===undefined?{}:{request:data})};samples.push(v);return v;}
async function get(c,path){const r=await observe(c,'GET',path);assert.equal(r.status,200,JSON.stringify(r));return r.response;}
async function detail(id){return get(employee,'/api/v1/orders/'+id);}
function draft(name,company=false){return {customerName:name,customerPhone:'0512345678',billingType:company?'COMPANY':'CUSTOMER',...(company?{buyerIdType:'VAT',buyerVatNumber:'310000000000003',buyerStreet:'SavedBuyerStreet',buyerBuildingNumber:'1234',buyerDistrict:'SavedBuyerDistrict',buyerCity:'Riyadh',buyerPostalCode:'12345',buyerCountryCode:'SA'}:{}),pricingMode:'CATALOG',discountPercent:0,items:[{catalogItemId:item.id,catalogVersion:item.version,quantity:'1.000',configuration:{itemCount:1,selectedOptionIds:[],discountPercent:0},note:'SavedLineNote'}]};}
async function create(name,company=false,body=draft(name,company)){const r=await observe(employee,'POST','/api/v1/orders',body,{'Idempotency-Key':randomUUID()});assert.equal(r.status,201,JSON.stringify(r));return detail(r.response.id);}
function savedEdit(d,name=d.customerName){const b=draft(name,d.billingType==='COMPANY');b.items[0].savedLineId=d.lines[0].id;b.items[0].refreshCatalog=false;delete b.items[0].catalogVersion;return b;}
async function pay(id,amount){const r=await observe(manager,'POST','/api/v1/orders/'+id+'/payment',{amount},{'Idempotency-Key':randomUUID()});assert.equal(r.status,200,JSON.stringify(r));return r.response;}
function commercial(id){return JSON.parse(sql(`SELECT jsonb_build_object('order',to_jsonb(o)-ARRAY['status','version','updated_at','invoice_id','review_status','review_version','review_note','reviewed_by','reviewed_at'],'lines',(SELECT jsonb_agg(to_jsonb(l) ORDER BY position) FROM order_line l WHERE l.order_id=o.id)) FROM sales_order o WHERE id='${id}';`));}
function financial(id){return JSON.parse(sql(`SELECT jsonb_build_object('payments',(SELECT coalesce(jsonb_agg(to_jsonb(p) ORDER BY paid_at,id),'[]'::jsonb) FROM order_payment p WHERE p.order_id='${id}'),'refunds',(SELECT coalesce(jsonb_agg(to_jsonb(r) ORDER BY id),'[]'::jsonb) FROM order_refund r WHERE r.order_id='${id}'));`));}
function taskStable(id){return JSON.parse(sql(`SELECT jsonb_build_object('task',to_jsonb(t)-ARRAY['status','version','updated_at','started_at','ended_at','assigned_technician_id','failure_reason'],'links',(SELECT jsonb_agg(to_jsonb(l) ORDER BY order_line_id) FROM task_order_line l WHERE l.task_id=t.id),'options',(SELECT coalesce(jsonb_agg(to_jsonb(a) ORDER BY option_code),'[]'::jsonb) FROM task_application_option a WHERE a.task_id=t.id),'lineOptions',(SELECT coalesce(jsonb_agg(to_jsonb(a) ORDER BY option_code),'[]'::jsonb) FROM task_line_application_option a WHERE a.task_id=t.id),'files',(SELECT jsonb_agg(to_jsonb(a) ORDER BY position) FROM task_attachment a WHERE a.task_id=t.id)) FROM production_task t WHERE id='${id}';`));}
async function companySettings(label){const old=await get(manager,'/api/v1/admin/company'),body={legalName:'Company'+label,commercialRegistration:label==='A'?'1010101010':label==='B'?'2020202020':'3030303030',vatRegistration:label==='A'?'310000000000003':label==='B'?'320000000000003':'330000000000003',address:'CompanyAddress'+label,phone:label==='A'?'0511111111':label==='B'?'0522222222':'0533333333',email:`company${label.toLowerCase()}@example.invalid`,website:`https://company${label.toLowerCase()}.example.invalid`};const r=await observe(manager,'PUT','/api/v1/admin/company',body,match(old));assert.equal(r.status,200,JSON.stringify(r));return r.response;}
async function logo(name){const old=await get(manager,'/api/v1/admin/company'),bytes=readFileSync(join(root,'synthetic-art',name+'.png')),path='/api/v1/admin/brand-assets?variant=FULL_COLOR&filename='+name+'.png',r=await fetch(manager,'POST',path,{raw:bytes,headers:{'X-CSRF-TOKEN':await token(manager),'Content-Type':'image/png',...match(old)}});status(r,201);const result=await r.json();assert.equal(result.checksumSha256,sha(bytes));samples.push({method:'POST',path,status:r.status(),response:result,syntheticInputSha256:sha(bytes)});return result;}
function docRow(table,id){assert.ok(['invoice','receipt'].includes(table));return JSON.parse(sql(`SELECT (to_jsonb(d)-'pdf_bytes')||jsonb_build_object('actualPdfSha256',encode(sha256(pdf_bytes),'hex'),'pdfBase64',replace(encode(pdf_bytes,'base64'),E'\\n','')) FROM ${table} d WHERE id='${id}';`));}
function pdfFacts(bytes,name){const path=join(root,name+'.pdf');writeFileSync(path,bytes);const args=[join(root,'source/tests/release/commercial-snapshots-pdf.py'),root,path],entry={name:'independent-pdf-inspection',command:[input.python,...args],startedAtUtc:new Date().toISOString()};(record.nativeCommands??=[]).push(entry);const child=spawnSync(input.python,args,{encoding:'utf8',windowsHide:true,timeout:60000,maxBuffer:16*1024*1024});entry.exitCode=child.status;entry.completedAtUtc=new Date().toISOString();assert.equal(child.status,0,child.stderr);const facts=JSON.parse(child.stdout);assert.equal(facts.sha256,sha(bytes));entry.outputPath=path.replace(/\.pdf$/,'.pdf-facts.json');entry.outputSha256=sha(readFileSync(entry.outputPath));save();return facts;}
async function readyDocument(table,id){for(let n=0;n<120;n++){const r=await get(employee,`/api/v1/${table==='invoice'?'invoices':'receipts'}/${id}/render`);if(r.renderState==='READY')break;if(n===119)assert.fail(JSON.stringify(r));await pause(1000);}const row=docRow(table,id);assert.equal(row.render_state,'READY');assert.equal(row.pdf_sha256,row.actualPdfSha256);const original=pdfFacts(Buffer.from(row.pdfBase64,'base64'),`${table}-${id}-original`);writeFileSync(join(root,`${table}-${id}-snapshot.json`),JSON.stringify(row,null,2)+'\n');const d={table,id,row,original};documents.push(d);return d;}
async function receiptFor(orderId,index=0){const ids=JSON.parse(sql(`SELECT json_agg(id ORDER BY issued_at,id) FROM receipt WHERE order_id='${orderId}';`));return readyDocument('receipt',ids[index]);}
async function download(d,suffix){const path=`/api/v1/${d.table==='invoice'?'invoices':'receipts'}/${d.id}/pdf`,r=await fetch(employee,'GET',path);status(r,200);assert.match(r.headers()['content-type'],/^application\/pdf/);const facts=pdfFacts(await r.body(),`${d.table}-${d.id}-${suffix}`);assert.equal(facts.textSha256,d.original.textSha256,'Printed copy retains original text independently of current payment overlay');return facts;}
function unchangedDocs(){for(const d of documents)assert.deepEqual(docRow(d.table,d.id),d.row,'Stored issue-time JSON/HTML/logo/identity/READY PDF immutable');}
async function makeTask(d,state){const png=readFileSync(join(root,'synthetic-art/a.png')),boundary='Rowad54'+randomBytes(12).toString('hex'),raw=Buffer.concat([Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="saved-design.png"\r\nContent-Type: image/png\r\n\r\n`),png,Buffer.from(`\r\n--${boundary}--\r\n`)]),r=await fetch(employee,'POST','/api/v1/uploads',{raw,headers:{'X-CSRF-TOKEN':await token(employee),'Content-Type':`multipart/form-data; boundary=${boundary}`}});status(r,201);const uploadId=(await r.json()).uploadId;
 const body={title:'SavedTask'+state,description:'SavedTaskDescription'+state,conditions:'SavedTaskConditions'+state,orderId:d.id,orderLineIds:[d.lines[0].id],deliveryHours:24,applicationOptions:[],lineOptions:[{orderLineId:d.lines[0].id,optionCodes:['CLEAR_ACRYLIC']}],attachments:[{uploadId,kind:'DESIGN',position:1,orderLineId:d.lines[0].id}]};const created=await observe(employee,'POST','/api/v1/tasks',body,{'Idempotency-Key':randomUUID()});assert.equal(created.status,201,JSON.stringify(created));const id=created.response.id;
 if(state!=='CREATED'){const started=await observe(technician,'POST',`/api/v1/tasks/${id}/start`,undefined,{'Idempotency-Key':randomUUID()});assert.equal(started.status,200,JSON.stringify(started));}
 if(['COMPLETED','FAILED'].includes(state)){const done=await observe(technician,'POST',`/api/v1/tasks/${id}/${state==='FAILED'?'fail':'complete'}`,state==='FAILED'?{failureReason:'SavedFailureReason'}:undefined,{'Idempotency-Key':randomUUID()});assert.equal(done.status,200,JSON.stringify(done));}
 const view=await get(employee,'/api/v1/tasks/'+id);assert.equal(view.status,state);return {id,orderId:d.id,state,body,before:taskStable(id),view};
}
function rejectedSql(name,query,expectedState='23514',validationRole='rowad_runtime'){
 // Read-only query runs through the same exact-owned-container/physical-marker guard first.
 assert.ok(['rowad_runtime','postgres'].includes(validationRole));assert.equal(sql('SELECT 1;'),'1');const stdin=`\\set VERBOSITY verbose\nBEGIN; SET LOCAL ROLE ${validationRole}; ${query}; ROLLBACK;`,entry={name:'immutable-negative-'+name,validationRole,command:['docker.exe','exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],sql:stdin,startedAtUtc:new Date().toISOString()};commands.push(entry);
 const child=spawnSync('docker.exe',entry.command.slice(1),{input:stdin,encoding:'utf8',windowsHide:true,timeout:30000,maxBuffer:1024*1024});entry.exitCode=child.status;entry.expectedExit=3;entry.completedAtUtc=new Date().toISOString();const raw=(child.stdout??'')+(child.stderr??'');noSecrets(raw);const path=join(root,'immutable-negative-'+name+'.log');writeFileSync(path,raw);entry.outputPath=path;entry.outputSha256=sha(raw);entry.sqlState=raw.match(/ERROR:\s+([0-9A-Z]{5}):/)?.[1];entry.state=child.status===3&&entry.sqlState===expectedState?'PASS':'FAIL';save();assert.equal(child.status,3,raw);assert.equal(entry.sqlState,expectedState,raw);return {name,exitCode:child.status,sqlState:entry.sqlState,log:path};
}

caseTest('fresh full production images schema synthetic users catalog and checksum approved artwork',async facts=>{
 manager=await api();employee=await api();anonymous=await api();await login(manager);await login(employee,accounts.employee);
 const techId=randomUUID();accounts.technician=`s54_${runId.slice(0,12)}_tech`;sql(`INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES('${techId}','${accounts.technician}','${accounts.technician}','SavedTechnician','${passwordHash}',false); INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${techId}',id FROM app_role WHERE code='TECHNICIAN'; INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${identityIds.manager}',id FROM app_role WHERE code='CASHIER';`);
 await login(manager);technician=clients.technician=await api();await login(technician,accounts.technician);
 const r=await observe(manager,'POST','/api/v1/admin/catalog/items',{nameAr:'SavedCatalogItem',categoryId:category,kind:'PRODUCT',unit:'القطعة',grossPrice:'115.00',active:true});assert.equal(r.status,201,JSON.stringify(r));item=r.response;companyA=await companySettings('A');logoA=await logo('a');companyA=await get(manager,'/api/v1/admin/company');
 facts.capacity=await get(employee,'/api/v1/uploads/capacity');assert.notEqual(facts.capacity.level,'BLOCKED');facts.database=record.postgresVersion;facts.migrations=46;facts.managers=2;facts.fixtureStorageBudget=record.fixtureStorageBudget;facts.company=companyA;facts.item=item;facts.logo=logoA;facts.syntheticArtworkApprovalNotProductionRightsApproval=true;
});
caseTest('saved unpaid customer and structured company orders capture amounts names units and configuration',async facts=>{
 for(const [key,company] of [['pending',false],['issued',true],['partial',true],['paid',false],['started',false],['failed',true],['created',false]]){const d=await create('SavedBuyer'+key,company);orders[key]={id:d.id,before:commercial(d.id),detail:d};assert.equal(d.grossTotal,'115.00');assert.equal(d.netAmount,'100.00');assert.equal(d.vatAmount,'15.00');assert.equal(d.lines[0].nameAr,'SavedCatalogItem');}
 const all=await get(manager,'/api/v1/catalog/items?status=all&size=100'),aa37=all.items.find(i=>i.sourceCode==='AA37');assert.ok(aa37);const body=draft('SavedDimensionBuyer');body.items=[{catalogItemId:aa37.id,catalogVersion:aa37.version,quantity:'1.500',configuration:{itemCount:2,lengthCm:'75.000',selectedOptionIds:[aa37.options.find(o=>o.groupKey==='ACRYLIC_THICKNESS'&&o.priceValue==='170.00').id],discountPercent:5},note:'SavedDimensionsNote'}];const d=await create('',false,body);orders.dimensions={id:d.id,before:commercial(d.id),detail:d};assert.equal(d.lines[0].itemCount,2);assert.equal(d.lines[0].quantity,'1.500');assert.equal(d.lines[0].appliedUnitGross,'1620.00');assert.equal(d.grossTotal,'2308.50');facts.saved=Object.fromEntries(Object.entries(orders).map(([k,v])=>[k,v.before]));
});
caseTest('real worker renders an issued company buyer invoice with immutable company logo actor and line content',async facts=>{
 const r=await observe(employee,'POST','/api/v1/orders/'+orders.issued.id+'/invoice',undefined,{'Idempotency-Key':randomUUID()});assert.equal(r.status,201,JSON.stringify(r));const d=await readyDocument('invoice',r.response.id);orders.issued.document=d;
 assert.equal(d.row.snapshot_json.company.legalName,'CompanyA');assert.equal(d.row.snapshot_json.company.logoAssetId,logoA.id);assert.equal(d.row.snapshot_json.assets.logoSha256,logoA.checksumSha256);assert.equal(d.row.snapshot_json.order.buyer.name,'SavedBuyerissued');assert.equal(d.row.snapshot_json.order.buyer.vatNumber,'310000000000003');assert.match(d.row.snapshot_json.order.buyer.address,/SavedBuyerStreet/);assert.equal(d.row.snapshot_json.order.lines[0].nameAr,'SavedCatalogItem');assert.ok(/\bCompanyA\b/.test(d.original.text));assert.ok(d.original.text.includes('SavedBuyerissued'));assert.ok(d.original.text.includes('SavedCatalogItem'));d.beforeCopy=await download(d,'pending-copy');facts.snapshot=d.row.snapshot_json;facts.pdf=d.original;facts.copy=d.beforeCopy;
});
caseTest('recorded installments completed payments and actual started completed failed and draft tasks retain saved descriptions',async facts=>{
 for(const key of ['partial','paid','started','failed','created']){await pay(orders[key].id,key==='partial'?'1.00':'115.00');const d=await receiptFor(orders[key].id);orders[key].document=d;orders[key].financial=financial(orders[key].id);assert.equal(d.row.snapshot_json.company.legalName,'CompanyA');assert.equal(d.row.snapshot_json.order.buyer.name,'SavedBuyer'+key);assert.equal(d.row.snapshot_json.order.lines[0].nameAr,'SavedCatalogItem');assert.ok(/\bCompanyA\b/.test(d.original.text));}
 assert.equal(orders.partial.document.row.template_version,'installment-receipt-v1');assert.equal(orders.paid.document.row.template_version,'tax-invoice-preview-v3');
 for(const [key,state] of [['partial','COMPLETED'],['started','IN_PROGRESS'],['failed','FAILED'],['created','CREATED']])tasks.push(await makeTask(orders[key].detail,state));
 facts.documents=documents.map(d=>({table:d.table,id:d.id,template:d.row.template_version,pdfSha256:d.original.sha256}));facts.tasks=tasks.map(t=>({id:t.id,state:t.state,snapshot:t.before}));facts.payments=Object.fromEntries(['partial','paid'].map(k=>[k,orders[k].financial]));
});
caseTest('later live catalog changes and option definitions affect new orders without rewriting saved specifications',async facts=>{
 const body={nameAr:'ChangedCatalogItem',categoryId:category,kind:'PRODUCT',unit:'قطعة',grossPrice:'230.00',active:true},r=await observe(manager,'PUT','/api/v1/admin/catalog/items/'+item.id,body,match(item));assert.equal(r.status,200,JSON.stringify(r));item=r.response;
 // The baseline exposes no option/category administration API. Change synthetic fixture
 // definitions as PostgreSQL administrator, never saved rows, to exercise live lookup isolation.
 sql(`UPDATE catalog_category SET name_ar='ChangedCategoryDefinition',version=version+1 WHERE id='${category}'; UPDATE application_option SET name_ar='ChangedApplicationLabel',version=version+1 WHERE code='CLEAR_ACRYLIC'; UPDATE catalog_option SET label_ar='ChangedThicknessLabel' WHERE id='f6ba57f7-b134-4b24-a2ec-0b2b3da67008';`);
 const newOrder=await create('NewBuyerAfterCatalog');assert.equal(newOrder.lines[0].nameAr,'ChangedCatalogItem');assert.equal(newOrder.lines[0].unit,'قطعة');assert.equal(newOrder.grossTotal,'230.00');facts.currentCatalog=item;facts.newOrder=newOrder;facts.definitionChangesOnlyInOwnedSyntheticDatabase=true;
});
caseTest('later company and selected logo changes use the existing administration flow and preserve old retained assets',async facts=>{
 companyB=await companySettings('B');logoB=await logo('b');companyB=await get(manager,'/api/v1/admin/company');assert.notEqual(logoA.id,logoB.id);assert.notEqual(logoA.checksumSha256,logoB.checksumSha256);const r=await fetch(manager,'GET','/api/v1/admin/brand-assets/'+logoB.id);status(r,200);assert.equal(sha(await r.body()),logoB.checksumSha256);
 const old=JSON.parse(sql(`SELECT json_build_object('id',id,'sha256',checksum_sha256,'actualSha256',encode(sha256(image_data),'hex'),'version',asset_version) FROM brand_asset WHERE id='${logoA.id}';`));assert.equal(old.sha256,logoA.checksumSha256);assert.equal(old.actualSha256,logoA.checksumSha256);facts.currentCompany=companyB;facts.oldRetainedAsset=old;unchangedDocs();
});
caseTest('all historical order customer company buyer money dimensions and selected labels remain unchanged',async facts=>{
 facts.unchanged=[];for(const [key,o] of Object.entries(orders)){assert.deepEqual(commercial(o.id),o.before,key+' persisted commercial snapshot');const d=await detail(o.id);assert.equal(d.customerName,o.detail.customerName);assert.equal(d.customerPhone,o.detail.customerPhone);assert.deepEqual(d.lines.map(({taskId,taskDisplayNumber,taskStatus,...line})=>line),o.detail.lines.map(({taskId,taskDisplayNumber,taskStatus,...line})=>line));assert.equal(d.grossTotal,o.detail.grossTotal);assert.equal(d.netAmount,o.detail.netAmount);assert.equal(d.vatAmount,o.detail.vatAmount);for(const field of ['billingType','buyerVatNumber','buyerAddress','buyerIdType','buyerIdNumber','buyerStreet','buyerBuildingNumber','buyerDistrict','buyerCity','buyerPostalCode','buyerCountryCode'])assert.equal(d[field],o.detail[field],key+' '+field);facts.unchanged.push({key,id:o.id,status:d.status,grossTotal:d.grossTotal});}
 facts.dimensionSnapshot=orders.dimensions.before;facts.savedPendingNotAutomaticallyRepriced=true;
});
caseTest('issued documents retain JSON HTML font and logo identities and actual original PDF bytes across settings changes',async facts=>{
 unchangedDocs();facts.documents=[];for(const d of documents){const copy=await download(d,'after-settings-copy');assert.ok(/\bCompanyA\b/.test(copy.text));assert.ok(!/\bCompanyB\b/.test(copy.text));if(d.original.text.includes('SavedCatalogItem'))assert.ok(copy.text.includes('SavedCatalogItem'));assert.ok(!copy.text.includes('ChangedCatalogItem'));assert.equal(d.row.snapshot_json.order.lines[0].nameAr,'SavedCatalogItem');facts.documents.push({id:d.id,originalSha256:d.original.sha256,textSha256:copy.textSha256,copySha256:copy.sha256,storedSnapshotStable:true});}
 const d=orders.issued.document;assert.equal((await observe(employee,'POST',`/api/v1/invoices/${d.id}/render-retry`)).status,409);unchangedDocs();facts.readyDocumentCannotBeReplacedByRetry=true;
});
caseTest('later installments capture then current company while completed payment and full refund aggregates remain historical',async facts=>{
 const old=orders.partial.document;await pay(orders.partial.id,'114.00');const final=await receiptFor(orders.partial.id,1);orders.partial.finalDocument=final;assert.equal(final.row.snapshot_json.company.legalName,'CompanyB');assert.equal(final.row.snapshot_json.company.logoAssetId,logoB.id);assert.equal(final.row.snapshot_json.assets.logoSha256,logoB.checksumSha256);assert.equal(final.row.snapshot_json.order.buyer.name,'SavedBuyerpartial');assert.equal(final.row.snapshot_json.order.lines[0].nameAr,'SavedCatalogItem');assert.equal(final.row.snapshot_json.paidGross,'114.00');assert.equal(final.row.snapshot_json.totalPaid,'115.00');assert.equal(final.row.snapshot_json.remainingBalance,'0.00');assert.deepEqual(docRow('receipt',old.id),old.row);
 const invoiceOrder=orders.issued;await pay(invoiceOrder.id,'115.00');const issuedReceipt=await receiptFor(invoiceOrder.id);assert.equal(issuedReceipt.row.invoice_id,invoiceOrder.document.id);assert.equal(issuedReceipt.row.snapshot_json.company.legalName,'CompanyB');assert.deepEqual(docRow('invoice',invoiceOrder.document.id),invoiceOrder.document.row);
 const paidCopy=await download(invoiceOrder.document,'paid-copy');assert.notDeepEqual(paidCopy.imageSha256,invoiceOrder.document.beforeCopy.imageSha256,'Current-status overlay changes independently of immutable document');
 const beforeRefund=financial(orders.partial.id),r=await observe(manager,'POST','/api/v1/orders/'+orders.partial.id+'/refund',{note:'SavedRefundNote'},{'Idempotency-Key':randomUUID()});assert.equal(r.status,200,JSON.stringify(r));const after=financial(orders.partial.id);assert.deepEqual(after.payments,beforeRefund.payments);assert.equal(after.refunds.length,1);assert.equal(after.refunds[0].gross_amount,115);assert.equal(after.refunds[0].net_amount,100);assert.equal(after.refunds[0].vat_amount,15);assert.equal(after.refunds[0].note,'SavedRefundNote');orders.partial.refunded=after;
 const current=await companySettings('C');unchangedDocs();assert.deepEqual(financial(orders.partial.id),after);for(const key of ['paid','started','failed','created'])assert.deepEqual(financial(orders[key].id),orders[key].financial);const finalCopy=await download(final,'refunded-copy');assert.ok(/\bCompanyB\b/.test(finalCopy.text));assert.ok(!/\bCompanyC\b/.test(finalCopy.text));assert.ok(!finalCopy.text.includes('ChangedCatalogItem'));facts.financial=after;facts.newReceiptSnapshot=final.row.snapshot_json;facts.newReceiptPdf=final.original;facts.currentCompany=current;facts.livePaymentOverlaySeparate=true;
});
caseTest('linked saved task descriptions conditions claims labels files and closed outcomes survive catalog and company changes',async facts=>{
 facts.tasks=[];for(const t of tasks){assert.deepEqual(taskStable(t.id),t.before);const d=await get(employee,'/api/v1/tasks/'+t.id);for(const key of ['title','description','conditions','deliveryHours','deliveryDeadlineAt','status','startedAt','endedAt','failureReason','assignedTechnicianId','orderId','orderNumber'])assert.equal(d[key],t.view[key],key);assert.deepEqual(d.items,t.view.items);assert.deepEqual(d.lineOptions,t.view.lineOptions);assert.deepEqual(d.attachments,t.view.attachments);
  if(t.state!=='CREATED'){const r=await observe(employee,'PUT','/api/v1/tasks/'+t.id,{...t.body,title:'ForbiddenChangedTask'},match(d));assert.equal(r.status,409,JSON.stringify(r));assert.deepEqual(taskStable(t.id),t.before);}
  assert.equal(d.items[0].nameAr,'SavedCatalogItem');assert.ok(d.lineOptions.every(o=>o.label!=='ChangedApplicationLabel'));facts.tasks.push({id:t.id,state:d.status,description:d.description,conditions:d.conditions,labels:d.lineOptions,items:d.items});}
 facts.explicitCreatorEditsOfUnstartedDraftNotAssertedImmutable=true;
});
caseTest('runtime SQL guards reject document buyer line payment refund asset and completed task rewrites',async facts=>{
 const invoice=orders.issued.document,receipt=orders.partial.document,refund=orders.partial.refunded.refunds[0],payment=orders.paid.financial.payments[0],closed=tasks.find(t=>t.state==='COMPLETED');facts.probes=[];
 for(const [name,q,expectedState] of [
 ['invoice-json',`UPDATE invoice SET snapshot_json=jsonb_set(snapshot_json,'{company,legalName}','"ForbiddenCompany"') WHERE id='${invoice.id}'`,'42501'],
 ['invoice-html',`UPDATE invoice SET snapshot_html='Forbidden' WHERE id='${invoice.id}'`,'42501'],
 ['invoice-identity',`UPDATE invoice SET issued_at=issued_at+interval '1 second' WHERE id='${invoice.id}'`,'42501'],
 ['invoice-logo',`UPDATE invoice SET logo_asset_id='${logoB.id}',logo_version=${logoB.version} WHERE id='${invoice.id}'`,'42501'],
 ['invoice-ready-cache',`UPDATE invoice SET render_state='FAILED',pdf_bytes=NULL,pdf_sha256=NULL,rendered_at=NULL WHERE id='${invoice.id}'`],
 ['invoice-delete',`DELETE FROM invoice WHERE id='${invoice.id}'`,'42501'],
 ['receipt-json',`UPDATE receipt SET snapshot_json=jsonb_set(snapshot_json,'{order,buyer,name}','"ForbiddenBuyer"') WHERE id='${receipt.id}'`,'42501'],
 ['receipt-html',`UPDATE receipt SET snapshot_html='Forbidden' WHERE id='${receipt.id}'`,'42501'],
 ['receipt-payment-link',`UPDATE receipt SET payment_id='${payment.id}' WHERE id='${receipt.id}'`,'42501'],
 ['receipt-delete',`DELETE FROM receipt WHERE id='${receipt.id}'`,'42501'],
 ['payment-update',`UPDATE order_payment SET paid_at=paid_at+interval '1 second' WHERE id='${payment.id}'`,'42501'],
 ['payment-delete',`DELETE FROM order_payment WHERE id='${payment.id}'`,'42501'],
 ['refund-update',`UPDATE order_refund SET note='ForbiddenRefund' WHERE id='${refund.id}'`,'42501'],
 ['refund-delete',`DELETE FROM order_refund WHERE id='${refund.id}'`,'42501'],
 ['issued-buyer',`UPDATE sales_order SET buyer_street='ForbiddenStreet',version=version+1 WHERE id='${orders.issued.id}'`],
 ['paid-customer',`UPDATE sales_order SET customer_name='ForbiddenBuyer',version=version+1 WHERE id='${orders.paid.id}'`],
 ['partial-commercial',`UPDATE sales_order SET discount_pct=5,version=version+1 WHERE id='${orders.started.id}'`],
 ['locked-line-name',`UPDATE order_line SET name_snapshot='ForbiddenLine' WHERE id='${orders.issued.detail.lines[0].id}'`],
 ['closed-task-content',`UPDATE production_task SET description='ForbiddenDescription',version=version+1 WHERE id='${closed.id}'`],
 ['closed-task-label',`UPDATE task_line_application_option SET label_snapshot='ForbiddenLabel' WHERE task_id='${closed.id}'`],
 ['retained-logo',`UPDATE brand_asset SET filename='forbidden.png' WHERE id='${logoA.id}'`,'42501']
 ]){facts.probes.push(rejectedSql(name+'-runtime',q,expectedState));facts.probes.push(rejectedSql(name+'-administrator',q,'23514','postgres'));}
 unchangedDocs();for(const o of Object.values(orders))assert.deepEqual(commercial(o.id),o.before);assert.deepEqual(financial(orders.partial.id),orders.partial.refunded);for(const t of tasks)assert.deepEqual(taskStable(t.id),t.before);facts.rejectedWritesAllRolledBack=true;
});
caseTest('application restart preserves historical reads while fresh quotations use current company and explicit pending refresh remains eligible',async facts=>{
 const id=app;assertOwned('container',id);docker('restart-owned-application',['restart',id]);for(let n=0;n<120;n++){const r=await fetch(manager,'GET','/api/v1/auth/csrf');if(r.status()===200)break;if(n===119)assert.fail('Restarted app did not become ready');await pause(1000);}
 await login(manager);await login(employee,accounts.employee);unchangedDocs();for(const o of Object.values(orders))assert.deepEqual(commercial(o.id),o.before);for(const t of tasks)assert.deepEqual(taskStable(t.id),t.before);facts.downloads=[];for(const d of documents){const copy=await download(d,'after-restart-copy');facts.downloads.push({id:d.id,storedSha256:d.original.sha256,copyTextSha256:copy.textSha256});}
 const path='/api/v1/orders/'+orders.pending.id+'/quotation/pdf',r=await fetch(employee,'GET',path);status(r,200);const quote=pdfFacts(await r.body(),'pending-current-quotation');assert.ok(/\bCompanyC\b/.test(quote.text));assert.ok(quote.text.includes('SavedCatalogItem'));assert.ok(!quote.text.includes('ChangedCatalogItem'));assert.ok(!/\bCompanyA\b/.test(quote.text));const d=await detail(orders.pending.id),body=savedEdit(d,'ExplicitUpdatedPendingBuyer');body.items[0].refreshCatalog=true;body.items[0].catalogVersion=item.version;const edited=await observe(employee,'PUT','/api/v1/orders/'+d.id,body,match(d));assert.equal(edited.status,200,JSON.stringify(edited));const refreshed=await detail(d.id);assert.equal(refreshed.lines[0].nameAr,'ChangedCatalogItem');assert.equal(refreshed.grossTotal,'230.00');assert.equal(refreshed.customerName,'ExplicitUpdatedPendingBuyer');for(const o of Object.values(orders).filter(o=>o.id!==d.id))assert.deepEqual(commercial(o.id),o.before);unchangedDocs();facts.currentQuotation=quote;facts.explicitEligibleDraftRefresh=refreshed;facts.invoiceAndPreviewNotFiscalClearedOrReported=true;
});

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
 record.ownedResourcesRemoved=stopped&&cleanupErrors.length===0;record.cleanupErrors=cleanupErrors;record.containerStatesBeforeRemoval=finalStates;writeFileSync(join(root,'commercial-snapshot-samples.json'),JSON.stringify(samples,null,2)+'\n');
 if(existing){const now=snapshot();record.existingResourcesUnchanged=JSON.stringify(existing)===JSON.stringify(now);writeFileSync(join(root,'existing-after.json'),JSON.stringify(now,null,2));}else record.existingResourcesUnchanged=false;
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===12&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
