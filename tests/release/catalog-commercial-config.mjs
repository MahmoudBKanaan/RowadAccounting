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
const root=resolve(process.env.ROWAD_CATALOG_COMMERCIAL_ROOT??'');
const runId=process.env.ROWAD_CATALOG_COMMERCIAL_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/catalog-commercial-config',runId));
assert.equal(readFileSync(join(root,'ROWAD_CATALOG_COMMERCIAL.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s49-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:49,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:false};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress;
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s49_${runId.slice(0,12)}_manager`,other:`s49_${runId.slice(0,12)}_manager_b`,employee:`s49_${runId.slice(0,12)}_employee`};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'catalog-commercial-config-49','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=catalog-commercial-config-49`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);return ids.map(id=>{const o=inspect('container',id);return {id:o.Id,name:o.Name,image:o.Image,status:o.State.Status,running:o.State.Running,mounts:o.Mounts.map(m=>({type:m.Type,source:m.Source,destination:m.Destination})),ports:o.HostConfig.PortBindings};}).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_CATALOG_COMMERCIAL.marker']),runId);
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
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_CATALOG_COMMERCIAL.marker'],runId+'\n');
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


let manager,employee,anonymous,baseline,savedOrder;
const previewSamples=[];
const inventory=()=>JSON.parse(sql(readFileSync(join(root,'source/tests/release/catalog-commercial-export.sql'),'utf8')));
const writeJson=(name,data)=>writeFileSync(join(root,name),JSON.stringify(data,null,2)+'\n');
const optionsFor=item=>baseline.options.filter(o=>o.catalogItemId===item.id);
const byCode=code=>baseline.items.find(i=>i.sourceCode===code);
const cents=value=>{assert.match(value,/^\d+\.\d{2}$/);return BigInt(value.replace('.',''));};
const money=value=>`${value/100n}.${String(value%100n).padStart(2,'0')}`;
const config=(item,extra={})=>({itemCount:2,...(item.unit==='المتر المربع'?{lengthCm:'150.000',widthCm:'200.000'}:item.unit==='المتر الطولي'?{lengthCm:'150.000'}:{}),selectedOptionIds:[],discountPercent:0,...extra});
const quantity=item=>item.unit==='المتر المربع'?'6.000':item.unit==='المتر الطولي'?'3.000':'2.000';
const selection=(item,extra={},qty=quantity(item))=>({catalogItemId:item.id,catalogVersion:item.version,quantity:qty,configuration:config(item,extra)});
async function mutation(c,method,path,data,extra={}){return fetch(c,method,path,{data,headers:{'X-CSRF-TOKEN':await token(c),...extra}});}
async function preview(item,extra={},qty=quantity(item),expected=200){const r=await mutation(employee,'POST','/api/v1/orders/preview',{pricingMode:'CATALOG',discountPercent:0,items:[selection(item,extra,qty)]});status(r,expected);return r.json();}
const inputFor=(item,changes={})=>({nameAr:item.nameAr,categoryId:item.categoryId,kind:item.kind,unit:item.unit,grossPrice:item.grossPrice,active:item.active,...changes});
const errorCode=b=>b.error?.code??b.code;
async function list(c,statusValue,size=100){const rows=[];let count;for(let page=0;;page++){const r=await fetch(c,'GET',`/api/v1/catalog/items?status=${statusValue}&size=${size}&page=${page}`);status(r,200);const b=await r.json();count??=b.totalElements;assert.equal(b.totalElements,count);rows.push(...b.items);if(rows.length===count)break;assert.ok(b.items.length>0&&page<100);}return rows;}

caseTest('fresh current migration chain inventory distinguishes historical starters, workbook rows and later options',async facts=>{
 baseline=inventory();assert.equal(baseline.history.length,46);assert.ok(baseline.history.every(h=>h.success));assert.equal(baseline.serverVersionNum,170011);
 assert.equal(baseline.items.length,88);const starters=baseline.items.filter(i=>i.id.startsWith('00000000-0000-4000-8400-'));assert.equal(starters.length,30);assert.ok(starters.every(i=>!i.active&&i.grossPrice===null&&i.sourceCode===null));
 const workbook=baseline.items.filter(i=>i.sourceCode);assert.deepEqual(workbook.map(i=>i.sourceCode).sort(),Array.from({length:58},(_,n)=>'AA'+String(n+1).padStart(2,'0')));assert.ok(workbook.every(i=>i.active&&Number(i.grossPrice)>0));
 assert.equal(byCode('AA37').version,1);assert.equal(byCode('AA37').grossPrice,'600.00');assert.equal(optionsFor(byCode('AA54')).length,0,'Unpriced AA54 size labels were deliberately omitted');
 writeJson('catalog-fresh-baseline.json',baseline);Object.assign(facts,{items:88,historicalInactiveUnpriced:30,activePricedWorkbook:58,options:baseline.options.length,categories:baseline.categories.length,acrylicVersion:1,actualProductionDatabase:'NOT RUN'});
 manager=await api();employee=await api();anonymous=await api();await login(manager);await login(employee,accounts.employee);
});
caseTest('authorized paginated API preserves exact values and separates selectable/all/inactive rows',async facts=>{
 const all=await list(manager,'all',17),active=await list(employee,'active',13),inactive=await list(manager,'inactive',11);assert.equal(all.length,88);assert.equal(active.length,58);assert.equal(inactive.length,30);
 for(const item of all){const row=baseline.items.find(i=>i.id===item.id);assert.ok(row);for(const field of ['nameAr','categoryId','kind','unit','grossPrice','active','version','sourceCode','descriptionAr','materialAr','deliveryHours','warrantyAr'])assert.deepEqual(item[field],row[field],field);
  assert.deepEqual(item.options,optionsFor(row).map(({id,labelAr,priceRule,priceValue,groupKey})=>({id,labelAr,priceRule,priceValue,groupKey})));}
 for(const filter of ['all','inactive'])status(await fetch(employee,'GET','/api/v1/catalog/items?status='+filter),403);
 status(await fetch(anonymous,'GET','/api/v1/catalog/items'),401);status(await fetch(manager,'GET','/api/v1/catalog/items?status=unknown'),422);
 const alias=await fetch(manager,'GET','/api/v1/catalog/items?includeInactive=true&size=100');status(alias,200);assert.equal((await alias.json()).totalElements,88);
 writeJson('catalog-api-baseline.json',{all,active,inactive});Object.assign(facts,{all:88,active:58,inactive:30,fullPaginationChecked:true,optionsComparedByStableIds:true});
});
caseTest('every AA01-AA58 configured preview applies its exact unit and VAT-inclusive base',async facts=>{
 for(const item of baseline.items.filter(i=>i.sourceCode).sort((a,b)=>a.sourceCode.localeCompare(b.sourceCode))){const response=await preview(item);const multiplier=item.unit==='المتر المربع'?6n:item.unit==='المتر الطولي'?3n:2n;const expected=cents(item.grossPrice)*multiplier;
  assert.equal(response.grossTotal,money(expected));assert.equal(response.lines[0].unit,item.unit);assert.equal(response.lines[0].quantity,quantity(item));assert.equal(response.lines[0].catalogUnitGross,item.grossPrice);assert.equal(cents(response.netAmount)+cents(response.vatAmount),expected);
  previewSamples.push({sourceCode:item.sourceCode,id:item.id,unit:item.unit,input:selection(item),response});}
 writeJson('catalog-preview-samples.json',previewSamples);const area=byCode('AA01');assert.equal(errorCode(await preview(area,{widthCm:null},quantity(area),422)),'DIMENSIONS_INVALID');assert.equal(errorCode(await preview(area,{},'2.000',422)),'QUANTITY_MISMATCH');
 Object.assign(facts,{pricedWorkbookPreviews:58,centTotalsAndTaxReconciled:true,exactUnitText:true,invalidDimensionsAndQuantityRejected:true});
});
caseTest('option rules, acrylic multipliers and exclusive/foreign/too-many selections use current prices',async facts=>{
 const samples=[];for(const rule of ['UNIT_ADD','ITEM_ADD','UNIT_REPLACE','PERCENT']){
  const option=baseline.options.find(o=>o.priceRule===rule);assert.ok(option,rule);const item=baseline.items.find(i=>i.id===option.catalogItemId);const response=await preview(item,{selectedOptionIds:[option.id]});const base=cents(item.grossPrice),value=cents(option.priceValue),multiplier=BigInt(Number(quantity(item)));
  const unit=rule==='UNIT_REPLACE'?value:rule==='UNIT_ADD'?base+value:rule==='PERCENT'?(base*(10000n+value)+5000n)/10000n:base;const gross=unit*multiplier+(rule==='ITEM_ADD'?value*2n:0n);
  assert.equal(response.lines[0].appliedUnitGross,money(unit));assert.equal(response.grossTotal,money(gross));samples.push({rule,sourceCode:item.sourceCode,option,response});}
 const acrylic=byCode('AA37'),thickness=optionsFor(acrylic).filter(o=>o.groupKey==='ACRYLIC_THICKNESS');assert.equal(thickness.length,3);
 for(const [percent,unit] of [['100.00','1200.00'],['170.00','1620.00'],['200.00','1800.00']]){const option=thickness.find(o=>o.priceValue===percent);assert.ok(option);const r=await preview(acrylic,{selectedOptionIds:[option.id]});assert.equal(r.lines[0].appliedUnitGross,unit);samples.push({sourceCode:'AA37',option,response:r});}
 assert.equal(errorCode(await preview(acrylic,{selectedOptionIds:thickness.slice(0,2).map(o=>o.id)},quantity(acrylic),422)),'OPTION_GROUP_INVALID');
 const own=optionsFor(acrylic),logo=own.find(o=>o.priceRule==='PERCENT'&&!o.groupKey),lighting=own.find(o=>o.priceRule==='UNIT_ADD');const combined=await preview(acrylic,{selectedOptionIds:[logo.id,thickness[0].id,lighting.id]});assert.equal(combined.lines[0].appliedUnitGross,'1950.00');
 assert.equal(errorCode(await preview(byCode('AA01'),{selectedOptionIds:[thickness[0].id]},quantity(byCode('AA01')),422)),'OPTION_INVALID');
 assert.equal(errorCode(await preview(acrylic,{selectedOptionIds:own.slice(0,4).map(o=>o.id)},quantity(acrylic),422)),'OPTION_INVALID');
 const manual=await preview(acrylic,{selectedOptionIds:[lighting.id],manualUnitGross:'81.23'});assert.equal(manual.grossTotal,money(8123n*BigInt(Number(quantity(acrylic)))));assert.ok(manual.manualReviewRequired);
 writeJson('catalog-option-samples.json',{samples,combined,manual});Object.assign(facts,{rules:4,acrylicThicknessMultipliers:['2','2.7','3'],combinedUnitGross:'1950.00',exclusiveAndForeignAndTooManyRejected:true,manualOverrideZerosAddons:true});
});
caseTest('administration changes versions and commercial values without rewriting saved order snapshots',async facts=>{
 const item=byCode('AA01');const create=await mutation(employee,'POST','/api/v1/orders',{customerName:'Isolated commercial sample',customerPhone:'0512345678',pricingMode:'CATALOG',discountPercent:0,items:[selection(item)]},{'Idempotency-Key':randomUUID()});status(create,201);savedOrder=(await create.json()).id;
 const before=await fetch(employee,'GET','/api/v1/orders/'+savedOrder);status(before,200);const saved=await before.json();writeJson('catalog-saved-order-before.json',saved);
 const update=inputFor(item,{nameAr:item.nameAr+' qualification only',unit:'متر مربع',grossPrice:'81.00'});const changed=await mutation(manager,'PUT','/api/v1/admin/catalog/items/'+item.id,update,{'If-Match':JSON.stringify(String(item.version))});status(changed,200);const current=await changed.json();assert.equal(current.version,item.version+1);
 status(await mutation(manager,'PUT','/api/v1/admin/catalog/items/'+item.id,update,{'If-Match':JSON.stringify(String(item.version))}),409);
 assert.equal(errorCode(await preview(item,{},quantity(item),409)),'CATALOG_PRICE_CHANGED');const fresh=await preview(current);assert.equal(fresh.grossTotal,'162.00');assert.equal(fresh.lines[0].quantity,'2.000','Similar historical spelling follows count formula');
 const after=await fetch(employee,'GET','/api/v1/orders/'+savedOrder);status(after,200);assert.deepEqual(await after.json(),saved);writeJson('catalog-saved-order-after.json',saved);
 const starter=baseline.items.find(i=>i.id==='00000000-0000-4000-8400-000000000001');status(await mutation(manager,'PUT','/api/v1/admin/catalog/items/'+starter.id,inputFor(starter,{active:true}),{'If-Match':JSON.stringify(String(starter.version))}),422);
 const activated=await mutation(manager,'PUT','/api/v1/admin/catalog/items/'+starter.id,inputFor(starter,{grossPrice:'71.00',active:true}),{'If-Match':JSON.stringify(String(starter.version))});status(activated,200);const p=await preview(await activated.json());assert.equal(p.grossTotal,'142.00','Historical meter wording stays count-based');
 status(await mutation(employee,'PUT','/api/v1/admin/catalog/items/'+item.id,update,{'If-Match':JSON.stringify(String(current.version))}),403);
 Object.assign(facts,{versionIncrement:true,staleSelectionAndWriteRejected:true,savedOrderSnapshotsUnchanged:true,historicalUnitDifferentFormula:true,activationRequiresPrice:true,allEditsSynthetic:true});
});
caseTest('inactive items and inactive categories cannot be selected; historical DELETE and workbook DELETE differ',async facts=>{
 const p=baseline.items.find(i=>i.id==='00000000-0000-4000-8400-000000000002');assert.equal(errorCode(await preview(p,{},quantity(p),409)),'CATALOG_ITEM_UNAVAILABLE');
 status(await mutation(manager,'DELETE','/api/v1/admin/catalog/items/'+p.id,undefined,{'If-Match':JSON.stringify(String(p.version))}),204);assert.equal(sql(`SELECT count(*) FROM catalog_item WHERE id='${p.id}' AND NOT active;`),'1');
 const unused=byCode('AA58');status(await mutation(manager,'DELETE','/api/v1/admin/catalog/items/'+unused.id,undefined,{'If-Match':JSON.stringify(String(unused.version))}),204);assert.equal(sql(`SELECT count(*) FROM catalog_item WHERE id='${unused.id}';`),'0','Unused workbook rows are not covered by historical starter alias guard');
 const item=byCode('AA02');sql(`UPDATE catalog_category SET active=false,version=version+1 WHERE id='${item.categoryId}';`);const active=await list(employee,'active');assert.ok(!active.some(i=>i.categoryId===item.categoryId));const all=await list(manager,'all');assert.ok(all.find(i=>i.id===item.id).active);assert.equal(errorCode(await preview(item,{},quantity(item),409)),'CATALOG_ITEM_UNAVAILABLE');
 const edited=inventory();writeJson('catalog-edited-fixture.json',edited);Object.assign(facts,{historicalStarterRetiredNotDeleted:true,unreferencedWorkbookHardDeleted:true,inactiveCategoryExcludesActiveItem:true,categoryEditSyntheticSqlOnly:true,actualCurrentDatabase:'NOT RUN'});
});
caseTest('read-only exports reconcile synthetic edits by stable IDs without approving business values',async facts=>{
 const exe=input.python,script=join(root,'source/deployment/scripts/reconcile-commercial-catalog.py');const outputs=[];
 for(const [name,current] of [['baseline-only',null],['synthetic-edits','catalog-edited-fixture.json']]){
  const out=join(root,'reconciliation-'+name+'.json');const args=[script,'--baseline',join(root,'catalog-fresh-baseline.json'),'--output',out,...(current?['--current',join(root,current),'--source-label','SYNTHETIC DISPOSABLE EDITS; NOT PRODUCTION']:[])];
  const child=spawnSync(exe,args,{encoding:'utf8',timeout:30000,windowsHide:true});noSecrets(child.stdout+child.stderr);writeFileSync(join(root,'reconciliation-'+name+'.log'),child.stdout+child.stderr);assert.equal(child.status,0);const value=parse(out);assert.equal(value.commercialApproval,'PENDING');assert.equal(value.launchApproved,false);outputs.push(value);
 }
 assert.equal(outputs[0].currentDatabase,'NOT RUN');assert.equal(outputs[0].changes,null);assert.ok(outputs[1].changes.some(c=>c.section==='items'&&c.action==='CHANGED'&&c.fields.unit&&c.fields.grossPrice));assert.ok(outputs[1].changes.some(c=>c.section==='items'&&c.action==='REMOVED'));assert.ok(outputs[1].changes.some(c=>c.section==='categories'&&c.fields?.active));
 Object.assign(facts,{syntheticChangedAndRemovedAndCategoryEditsDetected:true,pendingApprovalPreserved:true,liveExport:'NOT RUN'});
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
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===7&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
