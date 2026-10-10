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
const root=resolve(process.env.ROWAD_ORDER_CUSTOMER_SCOPE_ROOT??'');
const runId=process.env.ROWAD_ORDER_CUSTOMER_SCOPE_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/order-customer-scope',runId));
assert.equal(readFileSync(join(root,'ROWAD_ORDER_CUSTOMER_SCOPE.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s52-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:52,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:false};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress;
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s52_${runId.slice(0,12)}_manager`,other:`s52_${runId.slice(0,12)}_manager_b`,employee:`s52_${runId.slice(0,12)}_employee`};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'order-customer-scope-52','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=order-customer-scope-52`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);return ids.map(id=>{const o=inspect('container',id);return {id:o.Id,name:o.Name,image:o.Image,status:o.State.Status,running:o.State.Running,mounts:o.Mounts.map(m=>({type:m.Type,source:m.Source,destination:m.Destination})),ports:o.HostConfig.PortBindings};}).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_ORDER_CUSTOMER_SCOPE.marker']),runId);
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
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_ORDER_CUSTOMER_SCOPE.marker'],runId+'\n');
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
},{timeout:300000});


let manager,employee,anonymous;
const clients={},principals={},samples=[],fixtures={},owned={};let item,alternate,anchor;
const ec=b=>b.error?.code??b.code;
const body=(extra={})=>({customerName:'Customer Q52',customerPhone:'0512345678',billingType:'CUSTOMER',pricingMode:'CATALOG',discountPercent:0,items:[{catalogItemId:item.id,catalogVersion:0,quantity:'1.000',configuration:{itemCount:1,selectedOptionIds:[],discountPercent:0}}],...extra});
const company=(extra={})=>body({customerName:'  شركة الاختبار القانونية  ',billingType:'COMPANY',buyerIdType:'VAT',buyerVatNumber:'310000000000003',buyerStreet:'  شارع الاختبار  ',buyerBuildingNumber:'1234',buyerDistrict:'  حي الاختبار  ',buyerCity:'  الرياض  ',buyerPostalCode:'12345',buyerCountryCode:'SA',...extra});
const businessState=()=>sql("SELECT md5(coalesce(string_agg(row_to_json(o)::text,',' ORDER BY id),'')) FROM sales_order o; SELECT md5(coalesce(string_agg(row_to_json(l)::text,',' ORDER BY id),'')) FROM order_line l; SELECT count(*) FROM order_payment; SELECT count(*) FROM invoice; SELECT count(*) FROM receipt; SELECT count(*) FROM order_refund; SELECT last_value,is_called FROM order_number_seq;");
async function mutation(c,method,path,data,extra={}){return fetch(c,method,path,{data,headers:{'X-CSRF-TOKEN':await token(c),...extra}});}
async function observe(c,method,path,data,extra={}){const r=method==='GET'?await fetch(c,method,path):await mutation(c,method,path,data,extra);const response=r.status()===204?null:await r.json();const result={method,path,status:r.status(),response,...(data===undefined?{}:{request:data})};samples.push(result);return result;}
async function create(c,draft){const p=await observe(c,'POST','/api/v1/orders',draft,{'Idempotency-Key':randomUUID()});assert.equal(p.status,201,JSON.stringify(p));return p.response;}
async function detail(c,id){const p=await observe(c,'GET','/api/v1/orders/'+id);assert.equal(p.status,200,JSON.stringify(p));return p.response;}
async function list(c,filters={}){const p=await observe(c,'GET','/api/v1/orders?'+new URLSearchParams(filters));assert.equal(p.status,200,JSON.stringify(p));assert.ok(Array.isArray(p.response.items));return p.response;}
function updateBody(draft,saved){return {...draft,items:draft.items.map((line,i)=>{const value={...line,savedLineId:saved.lines[i].id,refreshCatalog:false};delete value.catalogVersion;return value;})};}
const match=saved=>({'If-Match':JSON.stringify(String(saved.version))});
async function update(c,saved,draft){return observe(c,'PUT','/api/v1/orders/'+saved.id,updateBody(draft,saved),match(saved));}
async function invalidBoth(draft,label,probes,strict=true){
 const c=await observe(employee,'POST','/api/v1/orders',draft,{'Idempotency-Key':randomUUID()}),u=await update(employee,anchor,draft);
 const probe={label,request:draft,createStatus:c.status,createCode:ec(c.response),updateStatus:u.status,updateCode:ec(u.response)};probes.push(probe);
 if(c.status===201){const saved=await detail(employee,c.response.id);probe.persistedCreate={id:saved.id,customerName:saved.customerName,customerPhone:saved.customerPhone};probe.sqlCreate=JSON.parse(sql(`SELECT row_to_json(t) FROM (SELECT customer_name,customer_phone FROM sales_order WHERE id='${saved.id}') t;`));}
 if(u.status===200){anchor=await detail(employee,anchor.id);probe.persistedUpdate={id:anchor.id,customerName:anchor.customerName,customerPhone:anchor.customerPhone};probe.sqlUpdate=JSON.parse(sql(`SELECT row_to_json(t) FROM (SELECT customer_name,customer_phone FROM sales_order WHERE id='${anchor.id}') t;`));}
 if(strict){assert.ok([400,422].includes(c.status),JSON.stringify(c));assert.ok([400,422].includes(u.status),JSON.stringify(u));}
}
async function pay(id,amount){const p=await observe(clients.cashier,'POST','/api/v1/orders/'+id+'/payment',{amount},{'Idempotency-Key':randomUUID()});assert.equal(p.status,200,JSON.stringify(p));return p.response;}
function hint(detail,action){return detail.availableActions.find(a=>a.name===action)?.permitted;}
const millis=s=>Date.parse(s);

caseTest('fresh full production schema and explicit synthetic role fixtures preserve three usable managers',async facts=>{
 assert.equal(sql('SELECT count(*) FROM sales_order;'),'0');assert.equal(sql('SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL;'),expectedMigrationVersion);
 item={id:randomUUID(),price:'115.00'};alternate={id:randomUUID(),price:'23.00'};
 sql(`INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES('${item.id}','Q52 main item','00000000-0000-4000-8000-000000000001','PRODUCT','القطعة',115.00,true),('${alternate.id}','Q52 alternate item','00000000-0000-4000-8000-000000000001','PRODUCT','القطعة',23.00,true);`);
 const custom={own:['orders.create','orders.read.own','orders.update.own','orders.delete.own'],all:['orders.create','orders.read.all','orders.update.own','orders.delete.own'],read:['orders.read.all'],report:['reports.read','reports.export'],none:[]};
 const roleIds={};let seed='BEGIN;';for(const [key,grants] of Object.entries(custom)){const id=roleIds[key]=randomUUID();seed+=`INSERT INTO app_role(id,code,name_ar) VALUES('${id}','Q52_${runId.slice(0,8).toUpperCase()}_${key.toUpperCase()}','Synthetic ${key}');`;for(const grant of grants)seed+=`INSERT INTO role_permission(id,role_id,permission_key) VALUES('${randomUUID()}','${id}','${grant}');`;}
 const definitions=[['employeeB',['EMPLOYEE'],'OWN',true],['designer',['EMPLOYEE'],'OWN',true],['cashier',['CASHIER'],'ALL',true],['technician',['TECHNICIAN'],'NONE',false],['combined',['EMPLOYEE','CASHIER'],'ALL',true],['managerEmployee',['SYSTEM_MANAGER','EMPLOYEE'],'ALL',true],['customOwn',['own'],'OWN',true],['customAll',['all'],'ALL',true],['customRead',['read'],'ALL',false],['reports',['report'],'NONE',false],['techRead',['TECHNICIAN','read'],'ALL',false],['noGrant',['none'],'NONE',false],['inactive',['EMPLOYEE'],'INACTIVE',false]];
 principals.manager={id:identityIds.manager,scope:'ALL',create:false,roles:['SYSTEM_MANAGER']};principals.other={id:identityIds.other,scope:'ALL',create:false,roles:['SYSTEM_MANAGER']};principals.employee={id:identityIds.employee,scope:'OWN',create:true,roles:['EMPLOYEE']};
 for(const [key,roles,read,canCreate] of definitions){const id=randomUUID(),name=`s52_${runId.slice(0,12)}_${key.toLowerCase()}`;accounts[key]=name;principals[key]={id,scope:read,create:canCreate,roles};seed+=`INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password,active) VALUES('${id}','${name}','${name}','Synthetic ${key}','${passwordHash}',false,${key==='inactive'?'false':'true'});`;for(const role of roles)seed+=roleIds[role]?`INSERT INTO user_role(id,user_id,role_id) VALUES('${randomUUID()}','${id}','${roleIds[role]}');`:`INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${id}',id FROM app_role WHERE code='${role}';`;}
 seed+='COMMIT;';sql(seed);assert.equal(sql("SELECT count(*) FROM app_user u JOIN user_role ur ON ur.user_id=u.id JOIN app_role r ON r.id=ur.role_id WHERE u.active AND NOT u.must_change_password AND r.code='SYSTEM_MANAGER' AND r.protected;"),'3');
 for(const [key,p] of Object.entries(principals)){const c=clients[key]=await api();if(p.scope!=='INACTIVE')await login(c,accounts[key]);}
 manager=clients.manager;employee=clients.employee;anonymous=await api();anchor=await detail(employee,(await create(employee,body({customerName:'Q52 anchor'}))).id);
 facts.principals=principals;facts.syntheticUsers=16;facts.usableManagers=3;facts.schemaVersions=Number(expectedMigrationVersion);facts.productionUsersProvisioned=0;facts.freshCatalogItems=2;
});
caseTest('create and update require customer name and mobile including unicode and size boundaries',async facts=>{
 const before=businessState();facts.probes=[];
 for(const field of ['customerName','customerPhone'])for(const value of [undefined,null,'',' ','\t\n',123,true,{},[]]){const d=body();if(value===undefined)delete d[field];else d[field]=value;await invalidBoth(d,field+' '+JSON.stringify(value),facts.probes,false);}
 for(const value of ['x'.repeat(201),'😀'.repeat(201)])await invalidBoth(body({customerName:value}),'oversized name',facts.probes,false);
 for(const value of ['0612345678','051234567','05123456789','+966512345678','966512345678',' 0512345678','0512345678 ','０５１２３４５６７８','05A2345678','05 1234567'])await invalidBoth(body({customerPhone:value}),'invalid phone '+value,facts.probes,false);
 facts.invalidAcceptances=facts.probes.filter(p=>![400,422].includes(p.createStatus)||![400,422].includes(p.updateStatus));facts.invalidRequestsDidNotMutateBusinessState=businessState()===before;for(const name of ['x'.repeat(200),'😀'.repeat(200),'  اسم عميل عربي  ']){const created=await create(employee,body({customerName:name})),saved=await detail(employee,created.id);assert.equal(saved.customerName,name.trim());assert.equal(saved.customerPhone,'0512345678');const next=await update(employee,saved,body({customerName:'  Updated '+name.trim().slice(0,20)+'  '}));assert.equal(next.status,200);}
 facts.nameLimitCodePoints=200;facts.invalidRequestsDoNotMutateOrdersOrSequence=facts.invalidRequestsDidNotMutateBusinessState;assert.deepEqual(facts.invalidAcceptances,[],'Customer name/mobile JSON inputs must be required, correctly typed and within bounds');assert.ok(facts.invalidRequestsDidNotMutateBusinessState,'Invalid requests do not allocate or change business data');
});
caseTest('Arabic Persian and mixed mobile digits normalize consistently on create update SQL search and exact filters',async facts=>{
 facts.examples=[];for(const value of ['٠٥١٢٣٤٥٦٧٨','۰۵۱۲۳۴۵۶۷۸','0۵١2۳٤5۶٧8']){const created=await create(employee,body({customerName:'Q52 mobile normalization',customerPhone:value})),saved=await detail(employee,created.id);assert.equal(created.customerPhone,'0512345678');assert.equal(saved.customerPhone,'0512345678');assert.equal(sql(`SELECT customer_phone FROM sales_order WHERE id='${saved.id}';`),'0512345678');const updated=await update(employee,saved,body({customerName:'Updated digit record',customerPhone:'٠٥٩٨٧٦٥٤٣٢'}));assert.equal(updated.status,200);const current=await detail(employee,saved.id);assert.equal(current.customerPhone,'0598765432');assert.equal(sql(`SELECT customer_phone FROM sales_order WHERE id='${saved.id}';`),'0598765432');for(const filter of [{customerPhone:'٠٥٩٨٧٦٥٤٣٢'},{customerPhone:'۰۵۹۸۷۶۵۴۳۲'},{search:'٠٥٩٨٧٦٥٤٣٢'}])assert.ok((await list(employee,filter)).items.some(i=>i.id===saved.id));facts.examples.push({input:value,normalizedCreate:saved.customerPhone,normalizedUpdate:current.customerPhone});}
});
caseTest('explicit CUSTOMER clears company fields while absent billing type preserves legacy buyer metadata',async facts=>{
 const extra={buyerVatNumber:'  legacy-vat  ',buyerAddress:'  legacy address  ',buyerIdType:'INVALID',buyerIdNumber:'foreign',buyerStreet:'road',buyerBuildingNumber:'0000',buyerDistrict:'district',buyerCity:'city',buyerPostalCode:'00000',buyerCountryCode:'XX'};
 const modern=await detail(employee,(await create(employee,body(extra))).id);assert.equal(modern.billingType,'CUSTOMER');for(const key of Object.keys(extra))assert.equal(modern[key],null,key);
 const old=body(extra);delete old.billingType;const legacy=await detail(employee,(await create(employee,old)).id);assert.equal(legacy.billingType,'CUSTOMER');assert.equal(legacy.buyerVatNumber,'legacy-vat');assert.equal(legacy.buyerAddress,'legacy address');for(const key of Object.keys(extra).filter(k=>!['buyerVatNumber','buyerAddress'].includes(k)))assert.equal(legacy[key],null);
 const updated=await update(employee,legacy,body(extra));assert.equal(updated.status,200);const cleared=await detail(employee,legacy.id);assert.equal(cleared.buyerVatNumber,null);assert.equal(cleared.buyerAddress,null);
 facts.explicitCustomerClearsCompanyMetadata=true;facts.legacyNullOrOmittedBillingType='CUSTOMER with trimmed legacy VAT/address only';fixtures.customer=modern.id;
});
caseTest('COMPANY VAT inferred identifier and all supported alternate identifiers capture structured buyer data',async facts=>{
 facts.examples=[];
 for(const idType of ['VAT',null,'TIN','CRN','MOM','MLS','700','SAG','NAT','GCC','IQA','PAS','OTH']){const draft=company({buyerIdType:idType,...(idType!==null&&idType!=='VAT'?{buyerIdNumber:'Ab123456',buyerVatNumber:'ignored'}:{buyerIdNumber:'discarded'})}),created=await create(employee,draft),saved=await detail(employee,created.id),vat=idType===null||idType==='VAT';assert.equal(saved.billingType,'COMPANY');assert.equal(saved.customerName,'شركة الاختبار القانونية');assert.equal(saved.buyerIdType,vat?'VAT':idType);assert.equal(saved.buyerVatNumber,vat?'310000000000003':null);assert.equal(saved.buyerIdNumber,vat?null:'Ab123456');assert.equal(saved.buyerStreet,'شارع الاختبار');assert.equal(saved.buyerAddress,'شارع الاختبار، مبنى 1234، حي الاختبار، الرياض، 12345، السعودية');
  const changed=await update(employee,saved,company({buyerIdType:'CRN',buyerIdNumber:'Test987',buyerVatNumber:'discarded',buyerCountryCode:null}));assert.equal(changed.status,200);const current=await detail(employee,saved.id);assert.equal(current.buyerIdType,'CRN');assert.equal(current.buyerIdNumber,'Test987');assert.equal(current.buyerCountryCode,'SA');assert.equal(current.buyerVatNumber,null);facts.examples.push({suppliedIdType:idType,storedIdType:saved.buyerIdType,normalizedBuyer:current});}
});
caseTest('COMPANY missing or invalid buyer identity address numbers country and bounds reject on create and update',async facts=>{
 const before=businessState();facts.probes=[];
 for(const key of ['customerName','customerPhone','buyerVatNumber','buyerStreet','buyerBuildingNumber','buyerDistrict','buyerCity','buyerPostalCode'])for(const value of [null,'',' '])await invalidBoth(company({[key]:value}),key+' required '+JSON.stringify(value),facts.probes);
 for(const patch of [{billingType:'company'},{billingType:'UNKNOWN'},{buyerIdType:'vat'},{buyerIdType:'BAD'},{buyerVatNumber:'210000000000003'},{buyerVatNumber:'310000000000002'},{buyerVatNumber:'31000000000003'},{buyerVatNumber:'٣١٠٠٠٠٠٠٠٠٠٠٠٠٣'},{buyerVatNumber:'31000000000000A'},{buyerIdType:'CRN',buyerIdNumber:null},{buyerIdType:'CRN',buyerIdNumber:'ab-12'},{buyerIdType:'CRN',buyerIdNumber:'abc 12'},{buyerIdType:'CRN',buyerIdNumber:'سجل123'},{buyerIdType:'CRN',buyerIdNumber:'x'.repeat(31)},{buyerBuildingNumber:'123'},{buyerBuildingNumber:'12345'},{buyerBuildingNumber:'١٢٣٤'},{buyerPostalCode:'1234'},{buyerPostalCode:'123456'},{buyerPostalCode:'١٢٣٤٥'},{buyerCountryCode:'US'},{buyerCountryCode:'sa'},{buyerStreet:'x'.repeat(201)},{buyerDistrict:'x'.repeat(101)},{buyerCity:'x'.repeat(101)},{buyerAddress:'x'.repeat(501)}])await invalidBoth(company(patch),JSON.stringify(patch),facts.probes);
 assert.equal(businessState(),before);facts.noInvalidTransactionOrSequenceMutation=true;facts.mobileNormalizationDoesNotExtendToVATOrAddressNumbers=true;
});
caseTest('historical nullable customer and incomplete legacy company records remain readable without relaxing write rules',async facts=>{
 const created=await create(employee,body({customerName:'Q52 historical nullable'}));fixtures.historical=created.id;sql(`UPDATE sales_order SET customer_name=NULL,customer_phone=NULL,buyer_vat_number='legacy-vat',buyer_address=NULL,billing_type='COMPANY',buyer_id_type=NULL,buyer_id_number=NULL,buyer_street=NULL,buyer_building_number=NULL,buyer_district=NULL,buyer_city=NULL,buyer_postal_code=NULL,buyer_country_code=NULL WHERE id='${created.id}';`);
 const saved=await detail(employee,created.id);assert.equal(saved.customerName,null);assert.equal(saved.customerPhone,null);assert.equal(saved.billingType,'COMPANY');assert.equal(saved.buyerVatNumber,'legacy-vat');const listed=await list(employee,{creatorId:identityIds.employee,size:100});const row=listed.items.find(o=>o.id===saved.id);assert.ok(row);assert.equal(row.customerName,null);assert.equal(row.customerPhone,null);
 const rejected=await update(employee,saved,body({customerName:null,customerPhone:null}));assert.equal(rejected.status,422);const repaired=await update(employee,saved,company({customerName:'Historical corrected'}));assert.equal(repaired.status,200);const current=await detail(employee,saved.id);assert.equal(current.customerName,'Historical corrected');assert.equal(current.buyerIdType,'VAT');facts.historicalBefore={id:saved.id,customerName:saved.customerName,customerPhone:saved.customerPhone,billingType:saved.billingType,buyerVatNumber:saved.buyerVatNumber};facts.strictRequiredWriteValidationRetained=true;facts.historicalFixtureNotRealCustomerData=true;
});
caseTest('role matrix qualifies create list filter detail and own-only update/delete hints through direct APIs',async facts=>{
 facts.matrix=[];for(const [key,p] of Object.entries(principals)){if(p.scope==='INACTIVE')continue;if(p.create){owned[key]=(await create(clients[key],body({customerName:'Q52 role '+key}))).id;}else{const denied=await observe(clients[key],'POST','/api/v1/orders',body(),{'Idempotency-Key':randomUUID()});assert.equal(denied.status,403,key+' create');}}
 // Legitimate historical ownership after a role change does not confer mutation grants.
 for(const key of ['manager','other','customRead','techRead','reports','noGrant','technician']){
  const assignment=randomUUID();sql(`INSERT INTO user_role(id,user_id,role_id) SELECT '${assignment}','${principals[key].id}',id FROM app_role WHERE code='EMPLOYEE';`);
  await clients[key].dispose();clients[key]=await api();await login(clients[key],accounts[key]);const created=await create(clients[key],body({customerName:'Q52 historical owner '+key}));
  sql(`DELETE FROM user_role WHERE id='${assignment}';`);await clients[key].dispose();clients[key]=await api();await login(clients[key],accounts[key]);if(key==='manager')manager=clients[key];
  owned[key]=created.id;const c=clients[key],before=businessState();if(principals[key].scope!=='NONE'){const saved=await detail(c,created.id);assert.equal(hint(saved,'UPDATE'),false);assert.equal(hint(saved,'DELETE'),false);}const r=await observe(c,'DELETE','/api/v1/orders/'+created.id,undefined,{'If-Match':'"0"'});assert.equal(r.status,403,key+' historical own delete');assert.equal(businessState(),before);}
 const all=await list(manager,{size:100});assert.ok(all.totalElements<100);const ids=all.items.map(o=>o.id);
 for(const [key,p] of Object.entries(principals)){if(p.scope==='INACTIVE')continue;const c=clients[key],canRead=p.scope!=='NONE',r=await observe(c,'GET','/api/v1/orders?size=100');assert.equal(r.status,canRead?200:403,key+' list');let ownCount=0;
  if(canRead){const expected=p.scope==='ALL'?ids:all.items.filter(o=>o.createdBy===p.id).map(o=>o.id);assert.deepEqual(r.response.items.map(o=>o.id).sort(),expected.slice().sort(),key+' own/all rows');assert.equal(r.response.totalElements,expected.length,key+' count');ownCount=expected.length;const filter=await list(c,{creatorId:identityIds.employee,size:100});assert.ok(filter.items.every(o=>o.createdBy===identityIds.employee));assert.equal(filter.totalElements,p.scope==='OWN'&&p.id!==identityIds.employee?0:all.items.filter(o=>o.createdBy===identityIds.employee).length);
   for(const id of [owned.employee,owned.cashier]){const d=await observe(c,'GET','/api/v1/orders/'+id);const visible=p.scope==='ALL'||all.items.find(o=>o.id===id).createdBy===p.id;assert.equal(d.status,visible?200:404,key+' detail scope');if(visible){const mine=d.response.createdBy===p.id;assert.equal(hint(d.response,'UPDATE'),mine&&p.create);assert.equal(hint(d.response,'DELETE'),mine&&p.create);}}
  }else for(const path of ['/api/v1/orders?creatorId='+identityIds.employee,'/api/v1/orders/'+owned.employee])assert.equal((await observe(c,'GET',path)).status,403,key+' unavailable read');
  const cross=key==='employee'?await detail(clients.cashier,owned.cashier):await detail(employee,owned.employee);{const before=businessState(),d=await observe(c,'DELETE','/api/v1/orders/'+cross.id,undefined,match(cross));assert.equal(d.status,403,key+' cross-owner delete');const u=await update(c,cross,body());assert.equal(u.status,403,key+' cross-owner update');assert.equal(businessState(),before);}
  facts.matrix.push({principal:key,roles:p.roles,readScope:p.scope,create:p.create,visibleRows:ownCount,crossOwnerMutation:'DENIED',protectedManager:p.roles.includes('SYSTEM_MANAGER')});
 }
 facts.principalsQualified=15;facts.managerMembershipDoesNotGiveCreateOrEdit=true;facts.customAndCombinedGrantsChecked=true;
});
caseTest('lists apply phone creator item status issue date and literal search filters within current read scope',async facts=>{
 const base=await list(manager,{size:100}),empRows=base.items.filter(o=>o.createdBy===identityIds.employee);facts.filters=[];
 const alternateBody=body({customerName:'Q52 literal %_ search',customerPhone:'0577777777'});alternateBody.items[0].catalogItemId=alternate.id;const alternateId=(await create(clients.employeeB,alternateBody)).id;fixtures.alternate=alternateId;
 for(const [label,filter,expected] of [['creator',{creatorId:identityIds.employee},empRows.map(o=>o.id)],['item',{itemId:alternate.id},[alternateId]],['phone',{customerPhone:'٠٥٧٧٧٧٧٧٧٧'},[alternateId]],['literal wildcard',{search:'%_'},[alternateId]],['number',{search:(await detail(clients.employeeB,alternateId)).number},[alternateId]]]){const found=await list(manager,{...filter,size:100});assert.deepEqual(found.items.map(o=>o.id).sort(),expected.slice().sort(),label);facts.filters.push({label,filter,matched:found.totalElements});}
 const row=await detail(clients.employeeB,alternateId),start=new Date(millis(row.createdAt)-1).toISOString(),end=row.createdAt;const exclusive=await list(manager,{createdFrom:start,createdTo:end,size:100});assert.ok(!exclusive.items.some(o=>o.id===alternateId),'createdTo is exclusive');const inclusive=await list(manager,{createdFrom:row.createdAt,createdTo:new Date(millis(row.createdAt)+1).toISOString(),size:100});assert.ok(inclusive.items.some(o=>o.id===alternateId),'createdFrom inclusive');
 for(const filter of [{itemId:alternate.id},{creatorId:principals.employeeB.id},{customerPhone:'0577777777'},{search:'%_'}])assert.equal((await list(employee,filter)).totalElements,0,'foreign filters cannot widen OWN scope');
 for(const statusFilter of ['PENDING_PAYMENT','PARTIALLY_PAID','PAID','REFUNDED']){const rows=await list(manager,{status:statusFilter,size:100});assert.ok(rows.items.every(o=>o.status===statusFilter));}
 assert.equal((await list(manager,{issueState:'ISSUED'})).totalElements,0);assert.equal((await list(manager,{issueState:'UNISSUED',size:100})).totalElements,(await list(manager,{size:100})).totalElements);facts.createdRange='inclusive from / exclusive to';facts.literalWildcardEscaping=true;
});
caseTest('pagination defaults maxima empty pages supported sort orders and tie breakers remain stable for each readable role',async facts=>{
 const all=await list(manager,{size:100,sort:'number:asc'});facts.principals=[];
 for(const [key,p] of Object.entries(principals)){if(!['ALL','OWN'].includes(p.scope))continue;const c=clients[key],expected=(p.scope==='ALL'?all.items:all.items.filter(i=>i.createdBy===p.id)).map(i=>i.id),paged=[];
  for(let page=0;page<=Math.ceil(expected.length/7);page++){const r=await list(c,{page,size:7,sort:'number:asc'});assert.equal(r.page,page);assert.equal(r.size,7);assert.equal(r.totalElements,expected.length);paged.push(...r.items.map(i=>i.id));}assert.deepEqual(paged,expected,key+' pages');assert.equal(new Set(paged).size,paged.length);const def=await list(c);assert.equal(def.page,0);assert.equal(def.size,25);const far=await list(c,{page:999,size:100});assert.equal(far.items.length,0);assert.equal(far.totalElements,expected.length);for(const sort of ['createdAt:asc','createdAt:desc','number:desc','status:asc','status:desc']){const r=await list(c,{size:100,sort});assert.deepEqual(r.items.map(i=>i.id).sort(),expected.slice().sort());}facts.principals.push({key,total:expected.length,defaultSize:def.size,noDuplicates:true});
 }
 const ties=await list(manager,{size:100,sort:'status:asc'});for(let i=1;i<ties.items.length;i++)if(ties.items[i].status===ties.items[i-1].status)assert.ok(ties.items[i-1].id<ties.items[i].id,'UUID tie breaker ASC');facts.sortTieBreaker='id in same direction';
});
caseTest('malformed duplicate unsafe unsupported oversized filters reject without widening data access',async facts=>{
 const before=businessState();facts.rejections=[];
 const queries=['unknown=1','page=-1','page=1.5','page=1000000000','size=0','size=101','size=abc','sort=grossTotal:asc','sort=createdAt;DROP:asc','sort=number:bad','sort=number','sort=number:asc:desc','status=UNKNOWN','customerPhone=bad','creatorId=bad','itemId=bad','createdFrom=bad','createdFrom=2026-01-02T00:00:00Z&createdTo=2026-01-01T00:00:00Z','createdFrom=2026-01-01T00:00:00Z&createdTo=2026-01-01T00:00:00Z','issueState=INVALID','page=0&page=1','status=PAID&status=REFUNDED','search='+encodeURIComponent('x'.repeat(201))];
 for(const key of ['employee','cashier','manager','customOwn','customAll','customRead','techRead','combined','designer','managerEmployee'])for(const query of queries){const r=await observe(clients[key],'GET','/api/v1/orders?'+query);assert.ok([400,422].includes(r.status),JSON.stringify(r));facts.rejections.push({principal:key,query,status:r.status,code:ec(r.response)});}
 assert.equal(businessState(),before);facts.businessStatePreserved=true;
});
caseTest('each creator role may delete its eligible draft while read-only and foreign-owner roles cannot',async facts=>{
 facts.rows=[];for(const [key,p] of Object.entries(principals)){if(!p.create)continue;const c=clients[key],created=await create(c,body({customerName:'Q52 delete '+key})),saved=await detail(c,created.id),beforeSequence=sql('SELECT last_value,is_called FROM order_number_seq;');assert.equal(hint(saved,'DELETE'),true);const deleted=await observe(c,'DELETE','/api/v1/orders/'+saved.id,undefined,match(saved));assert.equal(deleted.status,204);assert.equal((await observe(c,'GET','/api/v1/orders/'+saved.id)).status,404);assert.equal(sql(`SELECT count(*) FROM sales_order WHERE id='${saved.id}'; SELECT count(*) FROM order_line WHERE order_id='${saved.id}';`),'0\n0');assert.equal(sql('SELECT last_value,is_called FROM order_number_seq;'),beforeSequence);facts.rows.push({principal:key,deleteStatus:204,numberNotRecycled:true});}
 const ownedId=owned.employee,current=await detail(employee,ownedId),before=businessState();for(const headers of [{},{'If-Match':'"999999"'},{'If-Match':'bad'}]){const r=await observe(employee,'DELETE','/api/v1/orders/'+ownedId,undefined,headers);assert.ok([400,409,428].includes(r.status));}assert.equal(businessState(),before);facts.requiredVersionAndStaleDeleteGuards=true;
});
caseTest('payment invoice refund permanent task claim and price review history make drafts ineligible for deletion',async facts=>{
 facts.states=[];
 for(const kind of ['partial','paid','refunded','issued','claim','review']){let draft=body({customerName:'Q52 lock '+kind});if(kind==='review')draft.items[0].configuration.manualUnitGross='80.00';const created=await create(employee,draft),id=created.id;
  if(['partial','paid','refunded'].includes(kind))await pay(id,kind==='partial'?'1.00':'115.00');
  if(kind==='refunded'){const r=await observe(manager,'POST','/api/v1/orders/'+id+'/refund',{note:'Synthetic full refund'},{'Idempotency-Key':randomUUID()});assert.equal(r.status,200,JSON.stringify(r));}
  if(kind==='issued'){const r=await observe(employee,'POST','/api/v1/orders/'+id+'/invoice',undefined,{'Idempotency-Key':randomUUID()});assert.equal(r.status,201,JSON.stringify(r));}
  if(kind==='claim'){const saved=await detail(employee,id);sql(`INSERT INTO task_order_line_claim(order_line_id,first_task_id) VALUES('${saved.lines[0].id}','${randomUUID()}');`);}
  if(kind==='review'){const r=await observe(manager,'GET','/api/v1/order-reviews/'+id);assert.equal(r.status,200);const decision=await observe(manager,'POST','/api/v1/order-reviews/'+id+'/decision',{action:'ACCEPT',note:null},{'If-Match':JSON.stringify(String(r.response.order.reviewVersion))});assert.equal(decision.status,200,JSON.stringify(decision));}
  const saved=await detail(employee,id);assert.equal(hint(saved,'DELETE'),false);const before=businessState(),r=await observe(employee,'DELETE','/api/v1/orders/'+id,undefined,match(saved));assert.equal(r.status,409,JSON.stringify(r));assert.equal(businessState(),before);facts.states.push({kind,id,status:saved.status,invoiceIssued:saved.invoiceIssued,deleteStatus:r.status});
 }
 for(const statusFilter of ['PENDING_PAYMENT','PARTIALLY_PAID','PAID','REFUNDED']){const r=await list(manager,{status:statusFilter,size:100});assert.ok(r.items.some(i=>i.status===statusFilter));assert.ok(r.items.every(i=>i.status===statusFilter));}assert.ok((await list(manager,{issueState:'ISSUED',size:100})).items.every(i=>i.invoiceIssued));facts.taskClaimFixture='durable tombstone; no current task or fake attachment required';facts.localInvoiceIsNotReportedOrClearedFiscalDocument=true;
});
caseTest('backend totals are authoritative and anonymous inactive or ungranted clients cannot read or mutate orders',async facts=>{
 const before=businessState();facts.tampered=[];
 for(const patch of [{grossTotal:'0.01'},{netAmount:'0.01'},{vatAmount:'0.00'},{totalBeforeDiscount:'0.01'},{discountAmount:'114.99'},{status:'PAID'},{createdBy:identityIds.manager},{number:'00000000'}])await invalidBoth(body(patch),Object.keys(patch)[0],facts.tampered);
 const withLine=body();withLine.items[0].grossAfterDiscount='0.01';await invalidBoth(withLine,'line amount',facts.tampered);assert.equal(businessState(),before);
 const preview=await observe(employee,'POST','/api/v1/orders/preview',{pricingMode:'CATALOG',discountPercent:10,items:body().items});assert.equal(preview.status,200);assert.equal(preview.response.totalBeforeDiscount,'115.00');assert.equal(preview.response.discountAmount,'11.50');assert.equal(preview.response.grossTotal,'103.50');assert.equal(preview.response.netAmount,'90.00');assert.equal(preview.response.vatAmount,'13.50');const created=await create(employee,body({discountPercent:10})),saved=await detail(employee,created.id);assert.equal(saved.grossTotal,'103.50');const updated=await update(employee,saved,body({discountPercent:5}));assert.equal(updated.status,200);const current=await detail(employee,saved.id);assert.equal(current.grossTotal,'109.25');assert.equal(current.netAmount,'95.00');assert.equal(current.vatAmount,'14.25');
 const inactiveLogin=await mutation(clients.inactive,'POST','/api/v1/auth/login',{username:accounts.inactive,password:fixturePassword});assert.equal(inactiveLogin.status(),401);facts.inactiveLogin=401;const untrustedBefore=businessState();
 for(const c of [anonymous,clients.inactive]){for(const path of ['/api/v1/orders','/api/v1/orders/'+anchor.id])assert.equal((await observe(c,'GET',path)).status,401);for(const [method,path,data,headers] of [['POST','/api/v1/orders',body(),{'Idempotency-Key':randomUUID()}],['PUT','/api/v1/orders/'+anchor.id,updateBody(body(),anchor),match(anchor)],['DELETE','/api/v1/orders/'+anchor.id,undefined,match(anchor)]])assert.equal((await observe(c,method,path,data,headers)).status,401);}
 assert.equal(businessState(),untrustedBefore);facts.authoritativeExample={before:'115.00',general10:{net:'90.00',vat:'13.50',gross:'103.50'},general5:{net:'95.00',vat:'14.25',gross:'109.25'}};facts.productionUsersProvisioned=0;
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
 record.ownedResourcesRemoved=stopped&&cleanupErrors.length===0;record.cleanupErrors=cleanupErrors;record.containerStatesBeforeRemoval=finalStates;writeFileSync(join(root,'order-customer-samples.json'),JSON.stringify(samples,null,2)+'\n');
 if(existing){const now=snapshot();record.existingResourcesUnchanged=JSON.stringify(existing)===JSON.stringify(now);writeFileSync(join(root,'existing-after.json'),JSON.stringify(now,null,2));}else record.existingResourcesUnchanged=false;
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===14&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
