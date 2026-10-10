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
const root=resolve(process.env.ROWAD_AGENCY_JOBS_ROOT??'');
const runId=process.env.ROWAD_AGENCY_JOBS_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/agency-jobs',runId));
assert.equal(readFileSync(join(root,'ROWAD_AGENCY_JOBS.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s56-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:56,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:true,fixtureStorageBudget:{hostReserveBytes:1073741824,backupForecastBytes:1073741824,productionDefaultsUnchanged:true},syntheticArtworkOnly:true};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress;
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s56_${runId.slice(0,12)}_manager`,other:`s56_${runId.slice(0,12)}_manager_b`,employee:`s56_${runId.slice(0,12)}_employee`};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'agency-jobs-56','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=agency-jobs-56`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);return ids.map(id=>{const o=inspect('container',id);return {id:o.Id,name:o.Name,image:o.Image,status:o.State.Status,running:o.State.Running,mounts:o.Mounts.map(m=>({type:m.Type,source:m.Source,destination:m.Destination})),ports:o.HostConfig.PortBindings};}).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_AGENCY_JOBS.marker']),runId);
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
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_AGENCY_JOBS.marker'],runId+'\n');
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


let manager,employee,anonymous,technician;const clients={},samples=[],jobs={},documents=[];let catalog,countItem,serviceItem,longQuote;
const category='00000000-0000-4000-8000-000000000001',pause=ms=>new Promise(r=>setTimeout(r,ms)),match=d=>({'If-Match':JSON.stringify(String(d.version))});
const longArabic=(length,tail)=>{const phrase='هذا نموذج اصطناعي لوكالة إعلان يوضح المقاس واللون والتشطيب ومراجعة التفاصيل قبل الإنتاج والتسليم ';let prefix=phrase.repeat(Math.ceil(length/phrase.length)+1).slice(0,length-tail.length);if(prefix.endsWith(' '))prefix=prefix.slice(0,-1)+'ع';const value=prefix+tail;assert.equal([...value].length,length);return value;};
const texts={name:longArabic(200,'نهايةاسمالمشتري'),note:longArabic(500,'نهايةتعليماتالبند'),title:longArabic(200,'نهايةعنوانالمهمة'),description:longArabic(5000,'نهايةوصفالمهمة'),conditions:longArabic(2000,'نهايةشروطالمهمة')};
async function mutation(c,method,path,data,headers={}){return fetch(c,method,path,{data,headers:{'X-CSRF-TOKEN':await token(c),...headers}});}
async function observe(c,method,path,data,headers={}){const r=method==='GET'?await fetch(c,method,path):await mutation(c,method,path,data,headers);const value={method,path,status:r.status(),response:r.status()===204?null:await r.json(),...(data===undefined?{}:{request:data})};samples.push(value);return value;}
async function get(c,path){const r=await observe(c,'GET',path);assert.equal(r.status,200,JSON.stringify(r));return r.response;}
const cents=s=>BigInt(s.replace('.','')),milli=s=>BigInt(s.replace('.','')),money=n=>`${n/100n}.${String(n%100n).padStart(2,'0')}`,round=(n,d)=>(n+d/2n)/d;
function oracle(unit,quantity,count=1,addon=0n,lineDiscount=0,general=0){const before=round(unit*milli(quantity),1000n)+addon*BigInt(count),discount=round(before*BigInt(Math.max(lineDiscount,general)),100n),gross=before-discount,net=round(gross*100n,115n);return {appliedUnitGross:money(unit),quantity,grossBeforeDiscount:money(before),discountAmount:money(discount),grossAfterDiscount:money(gross),netAmount:money(net),vatAmount:money(gross-net)};}
function checkTotals(response,expected){assert.equal(response.lines.length,expected.length);for(let i=0;i<expected.length;i++)for(const [k,v] of Object.entries(expected[i]))assert.equal(response.lines[i][k],v,`line ${i+1} ${k}`);for(const [total,line] of [['totalBeforeDiscount','grossBeforeDiscount'],['discountAmount','discountAmount'],['grossTotal','grossAfterDiscount'],['netAmount','netAmount'],['vatAmount','vatAmount']])assert.equal(response[total],money(expected.reduce((sum,l)=>sum+cents(l[line]),0n)),total);}
function sku(code,unit,price){const item=catalog.items.find(i=>i.sourceCode===code);assert.ok(item,code);assert.equal(item.unit,unit);assert.equal(item.grossPrice,price);return item;}
function configured(item,count=1,quantity='1.000',extra={}){return {catalogItemId:item.id,catalogVersion:item.version,quantity,note:'بيانات اصطناعية لوكالة إعلان',configuration:{itemCount:count,selectedOptionIds:[],discountPercent:0,...extra}};}
function buyer(type='CUSTOMER',id='VAT',long=false){return {customerName:long?texts.name:'عميل اصطناعي لوكالة إعلان',customerPhone:long?'٠٥١٢٣٤٥٦٧٨':'0512345678',billingType:type,...(type==='COMPANY'?{buyerIdType:id,...(id==='VAT'?{buyerVatNumber:'310000000000003'}:{buyerIdNumber:'1010101010'}),buyerStreet:long?longArabic(200,'نهايةالشارع'):'شارع الإبداع',buyerBuildingNumber:'1234',buyerDistrict:long?longArabic(100,'نهايةالحي'):'حي التعاون',buyerCity:long?longArabic(100,'نهايةالمدينة'):'الرياض',buyerPostalCode:'12345',buyerCountryCode:'SA'}:{})};}
async function runJob(key,body,inputs,hand){const expected=inputs.map(i=>oracle(BigInt(i.unitCents),i.quantity,i.count,i.addonCents?BigInt(i.addonCents):0n,i.lineDiscount??0,body.discountPercent));const previewBody={pricingMode:body.pricingMode,discountPercent:body.discountPercent,items:body.items.map(({note,...selection})=>selection)};const p=await observe(employee,'POST','/api/v1/orders/preview',previewBody);assert.equal(p.status,200,JSON.stringify(p));checkTotals(p.response,expected);assert.equal(p.response.grossTotal,hand);
 const made=await observe(employee,'POST','/api/v1/orders',body,{'Idempotency-Key':randomUUID()});assert.equal(made.status,201,JSON.stringify(made));const detail=await get(employee,'/api/v1/orders/'+made.response.id);checkTotals(detail,expected);assert.equal(detail.customerName,body.customerName);assert.equal(detail.customerPhone,'0512345678');assert.equal(detail.billingType,body.billingType);for(let i=0;i<body.items.length;i++)assert.equal(detail.lines[i].note,body.items[i].note??null);
 const savedBody={...body,items:body.items.map((line,i)=>{const next={...line,savedLineId:detail.lines[i].id,refreshCatalog:false};delete next.catalogVersion;return next;})};const edit=await observe(employee,'PUT','/api/v1/orders/'+detail.id,savedBody,match(detail));assert.equal(edit.status,200,JSON.stringify(edit));const saved=await get(employee,'/api/v1/orders/'+detail.id);checkTotals(saved,expected);assert.equal(saved.customerName,body.customerName);assert.deepEqual(saved.lines.map(l=>l.note),body.items.map(l=>l.note??null));
 const entry={key,body,inputs,expected,handGross:hand,id:detail.id,preview:p.response,detail:saved};jobs[key]=entry;writeFileSync(join(root,'agency-job-scenarios.json'),JSON.stringify(Object.values(jobs),null,2)+'\n');return entry;}
function pdfFacts(bytes,name){const path=join(root,name+'.pdf');writeFileSync(path,bytes);const args=[join(root,'source/tests/release/agency-jobs-pdf.py'),root,path],entry={name:'independent-pdf-inspection',command:[input.python,...args],startedAtUtc:new Date().toISOString()};(record.nativeCommands??=[]).push(entry);const child=spawnSync(input.python,args,{encoding:'utf8',windowsHide:true,timeout:60000,maxBuffer:16*1024*1024});entry.exitCode=child.status;entry.completedAtUtc=new Date().toISOString();assert.equal(child.status,0,child.stderr);const facts=JSON.parse(child.stdout);assert.equal(facts.sha256,sha(bytes));entry.outputPath=path.replace(/\.pdf$/,'.pdf-facts.json');entry.outputSha256=sha(readFileSync(entry.outputPath));save();return facts;}
async function readyDocument(table,id){for(let n=0;n<120;n++){const r=await get(employee,`/api/v1/${table==='invoice'?'invoices':'receipts'}/${id}/render`);if(r.renderState==='READY')break;if(n===119)assert.fail(JSON.stringify(r));await pause(1000);}const row=JSON.parse(sql(`SELECT (to_jsonb(d)-'pdf_bytes')||jsonb_build_object('actualPdfSha256',encode(sha256(pdf_bytes),'hex'),'pdfBase64',replace(encode(pdf_bytes,'base64'),E'\\n','')) FROM ${table} d WHERE id='${id}';`));assert.equal(row.render_state,'READY');assert.equal(row.pdf_sha256,row.actualPdfSha256);const original=pdfFacts(Buffer.from(row.pdfBase64,'base64'),`${table}-${id}-original`);writeFileSync(join(root,`${table}-${id}-snapshot.json`),JSON.stringify(row,null,2)+'\n');const d={table,id,row,original};documents.push(d);return d;}
async function pay(id,amount){const r=await observe(manager,'POST',`/api/v1/orders/${id}/payment`,{amount},{'Idempotency-Key':randomUUID()});assert.equal(r.status,200,JSON.stringify(r));return r.response;}
async function upload(lineId,position){const bytes=readFileSync(join(root,'synthetic-art/a.png')),boundary='Agency56'+randomBytes(12).toString('hex'),raw=Buffer.concat([Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="agency-design.png"\r\nContent-Type: image/png\r\n\r\n`),bytes,Buffer.from(`\r\n--${boundary}--\r\n`)]);const r=await fetch(employee,'POST','/api/v1/uploads',{raw,headers:{'X-CSRF-TOKEN':await token(employee),'Content-Type':`multipart/form-data; boundary=${boundary}`}});status(r,201);return {uploadId:(await r.json()).uploadId,kind:'DESIGN',position,orderLineId:lineId};}
caseTest('fresh production baseline and real seeded priced options plus two protected managers',async facts=>{
 manager=await api();employee=await api();anonymous=await api();await login(manager);await login(employee,accounts.employee);
 const tech=randomUUID();accounts.technician=`s56_${runId.slice(0,12)}_tech`;sql(`INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES('${tech}','${accounts.technician}','${accounts.technician}','فني اصطناعي','${passwordHash}',false); INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${tech}',id FROM app_role WHERE code='TECHNICIAN'; INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${identityIds.manager}',id FROM app_role WHERE code='CASHIER';`);await login(manager);technician=clients.technician=await api();await login(technician,accounts.technician);
 catalog=await get(manager,'/api/v1/catalog/items?status=all&size=100');assert.equal(catalog.items.length,88);
 for(const [key,kind,price] of [['count','PRODUCT','100.00'],['service','SERVICE','50.00']]){const r=await observe(manager,'POST','/api/v1/admin/catalog/items',{nameAr:key==='count'?'صنف اصطناعي لاختبار الخصومات':'خدمة تصميم اصطناعية لاختبار السعر اليدوي',categoryId:category,kind,unit:'القطعة',grossPrice:price,active:true});assert.equal(r.status,201,JSON.stringify(r));if(key==='count')countItem=r.response;else serviceItem=r.response;}
 const company=await get(manager,'/api/v1/admin/company'),settings=await observe(manager,'PUT','/api/v1/admin/company',{legalName:'وكالة الإعلان الاصطناعية للاختبارات',commercialRegistration:'1010101010',vatRegistration:'310000000000003',address:'عنوان اصطناعي في الرياض للاختبار فقط',phone:'0511111111',email:'agency56@example.invalid',website:'https://agency56.example.invalid'},match(company));assert.equal(settings.status,200,JSON.stringify(settings));
 const current=await get(manager,'/api/v1/admin/company'),png=readFileSync(join(root,'synthetic-art/a.png')),r=await fetch(manager,'POST','/api/v1/admin/brand-assets?variant=FULL_COLOR&filename=agency-fixture.png',{raw:png,headers:{'X-CSRF-TOKEN':await token(manager),'Content-Type':'image/png',...match(current)}});status(r,201);assert.equal((await r.json()).checksumSha256,sha(png));facts.catalogCount=88;facts.syntheticItemsOnly=2;facts.migrations=46;facts.managers=2;facts.company=settings.response;facts.storageBudget=record.fixtureStorageBudget;facts.productionPricingApproval='PENDING; nothing applied';
});
caseTest('simple catalog and legacy whole-order manual agency jobs retain authoritative amounts',async facts=>{
 const shirts=sku('AA04','القطعة','35.00'),design=sku('AA58','القطعة','50.00');
 const a=await runJob('simple-catalog',{...buyer(),pricingMode:'CATALOG',discountPercent:5,items:[{catalogItemId:shirts.id,catalogVersion:shirts.version,quantity:'2.000',note:'طباعة شعار على قميصين'}]},[{unitCents:'3500',quantity:'2.000',count:2}],'66.50');
 const b=await runJob('legacy-manual',{...buyer(),pricingMode:'MANUAL',discountPercent:0,items:[{catalogItemId:design.id,catalogVersion:design.version,quantity:'2.000',unitPriceGross:'80.00',note:'خدمة تصميم يدوية مستقلة'}]},[{unitCents:'8000',quantity:'2.000',count:2}],'160.00');assert.equal(a.detail.manualReviewRequired,false);assert.equal(b.detail.manualReviewRequired,true);facts.jobs=[a,b];
});
caseTest('configured source agency job mixes square metres linear metres and priced count options',async facts=>{
 const sticker=sku('AA01','المتر المربع','70.00'),steel=sku('AA34','المتر الطولي','750.00'),award=sku('AA43','القطعة','140.00');
 const cut=sticker.options.find(o=>o.labelAr==='مع قص'),logo=steel.options.find(o=>o.labelAr==='هل الحرف البارز شعار'),size=award.options.find(o=>o.labelAr==='مقاس وسط');assert.equal(cut.priceRule,'UNIT_ADD');assert.equal(cut.priceValue,'25.00');assert.equal(logo.priceRule,'PERCENT');assert.equal(logo.priceValue,'50.00');assert.equal(size.priceRule,'UNIT_REPLACE');assert.equal(size.priceValue,'160.00');
 const body={...buyer('COMPANY'),pricingMode:'CATALOG',discountPercent:0,items:[configured(sticker,2,'12.000',{lengthCm:'200.000',widthCm:'300.000',selectedOptionIds:[cut.id],discountPercent:5}),configured(steel,3,'4.500',{lengthCm:'150.000',selectedOptionIds:[logo.id],discountPercent:10}),configured(award,2,'2.000',{selectedOptionIds:[size.id]})]};
 const job=await runJob('source-dimensional-options',body,[{unitCents:'9500',quantity:'12.000',count:2,lineDiscount:5},{unitCents:'112500',quantity:'4.500',count:3,lineDiscount:10},{unitCents:'16000',quantity:'2.000',count:2}],'5959.25');assert.deepEqual(job.detail.lines.map(l=>l.selectedOptionLabels),['مع قص','هل الحرف البارز شعار','مقاس وسط']);facts.job=job;
});
caseTest('AA37 acrylic thickness and centimetre counts use the larger discount once',async facts=>{
 const acrylic=sku('AA37','المتر الطولي','600.00'),thick=acrylic.options.find(o=>o.groupKey==='ACRYLIC_THICKNESS'&&o.priceValue==='170.00');assert.ok(thick);assert.equal(thick.priceRule,'PERCENT');const body={...buyer(),pricingMode:'CATALOG',discountPercent:5,items:[configured(acrylic,2,'1.500',{lengthCm:'75.000',selectedOptionIds:[thick.id],discountPercent:10})]};const job=await runJob('acrylic-thickness',body,[{unitCents:'162000',quantity:'1.500',count:2,lineDiscount:10}],'2187.00');assert.equal(job.detail.lines[0].lengthCm,75);assert.equal(job.detail.lines[0].itemCount,2);assert.equal(job.detail.lines[0].discountAmount,'243.00');facts.job=job;
});
caseTest('configured line manual overrides remain catalog jobs and receive their general discount',async facts=>{
 const design=sku('AA58','القطعة','50.00'),body={...buyer(),pricingMode:'CATALOG',discountPercent:10,items:[configured(design,2,'2.000',{manualUnitGross:'80.00'})]};const job=await runJob('configured-manual',body,[{unitCents:'8000',quantity:'2.000',count:2}],'144.00');assert.equal(job.detail.pricingMode,'CATALOG');assert.equal(job.detail.manualReviewRequired,true);assert.equal(job.detail.lines[0].manualPriceUsed,true);assert.equal(job.detail.lines[0].lineDiscountPercent,0);assert.equal(job.detail.discountAmount,'16.00');facts.job=job;
});
caseTest('source 261 SAR regression is previewed persisted edited and read without stacked discounts',async facts=>{
 const body={...buyer('COMPANY','VAT',true),pricingMode:'CATALOG',discountPercent:5,items:[configured(countItem,1,'1.000',{discountPercent:10}),configured(countItem),configured(serviceItem,1,'1.000',{manualUnitGross:'80.00'})].map(l=>({...l,note:texts.note}))};const job=await runJob('source-261',body,[{unitCents:'10000',quantity:'1.000',count:1,lineDiscount:10},{unitCents:'10000',quantity:'1.000',count:1},{unitCents:'8000',quantity:'1.000',count:1}],'261.00');assert.equal(job.detail.totalBeforeDiscount,'280.00');assert.equal(job.detail.discountAmount,'19.00');assert.deepEqual(job.detail.lines.map(l=>l.grossAfterDiscount),['90.00','95.00','76.00']);assert.equal(job.detail.manualReviewRequired,true);assert.equal(job.detail.customerName.length,200);assert.ok(job.detail.buyerAddress.length<=500);assert.equal(job.detail.buyerStreet.length,200);assert.equal(job.detail.buyerDistrict.length,100);assert.equal(job.detail.buyerCity.length,100);facts.job=job;facts.sourceFormula='max(line,general) once: 90 + 95 + 76 = 261';
});
caseTest('count based company VAT and CRN buyers preserve Arabic notes and structured identity',async facts=>{
 const award=sku('AA43','القطعة','140.00'),size=award.options.find(o=>o.labelAr==='مقاس وسط');
 const a=await runJob('company-vat',{...buyer('COMPANY'),pricingMode:'CATALOG',discountPercent:5,items:[configured(award,2,'2.000',{selectedOptionIds:[size.id]})]},[{unitCents:'16000',quantity:'2.000',count:2}],'304.00');
 const b=await runJob('company-crn',{...buyer('COMPANY','CRN'),customerName:'شركة اصطناعية بتعريف سجل تجاري',pricingMode:'CATALOG',discountPercent:10,items:[{...configured(serviceItem,4,'4.000',{discountPercent:5}),note:texts.note}]},[{unitCents:'5000',quantity:'4.000',count:4,lineDiscount:5}],'180.00');assert.equal(a.detail.buyerIdType,'VAT');assert.equal(a.detail.buyerVatNumber,'310000000000003');assert.equal(b.detail.buyerIdType,'CRN');assert.equal(b.detail.buyerIdNumber,'1010101010');assert.equal(b.detail.buyerVatNumber,null);facts.jobs=[a,b];
});
caseTest('actual quotation and issued preview preserve long Arabic buyers and line text',async facts=>{
 const job=jobs['source-261'],r=await fetch(employee,'GET',`/api/v1/orders/${job.id}/quotation/pdf`);status(r,200);assert.match(r.headers()['content-type'],/^application\/pdf/);longQuote=pdfFacts(await r.body(),'long-arabic-quotation');assert.ok(longQuote.arabicCodePoints>100);assert.ok(longQuote.bytes>5000);const invoice=await observe(employee,'POST',`/api/v1/orders/${job.id}/invoice`,undefined,{'Idempotency-Key':randomUUID()});assert.equal(invoice.status,201,JSON.stringify(invoice));const doc=await readyDocument('invoice',invoice.response.id);assert.equal(doc.row.snapshot_json.order.buyer.name,texts.name);assert.deepEqual(doc.row.snapshot_json.order.lines.map(l=>l.note),[texts.note+'؛ خصم البند: 10٪',texts.note,texts.note+'؛ سعر يدوي — مراجعة المدير']);assert.ok(doc.row.snapshot_html.includes(texts.name));assert.ok(doc.row.snapshot_html.includes(texts.note));assert.ok(doc.original.arabicCodePoints>100);assert.equal(doc.row.snapshot_json.order.totals.gross,'261.00');job.invoice=doc.id;facts.quotation=longQuote;facts.invoice={id:doc.id,template:doc.row.template_version,pdf:doc.original};facts.taxStylePreviewNotFiscalClearedOrReported=true;
});
caseTest('representative production job carries long Arabic task text linked designs and two installments',async facts=>{
 const job=jobs['source-261'];await pay(job.id,'1.00');let detail=await get(employee,'/api/v1/orders/'+job.id);assert.equal(detail.status,'PARTIALLY_PAID');assert.equal(detail.manualReviewRequired,true);const attachments=[];for(let i=0;i<detail.lines.length;i++)attachments.push(await upload(detail.lines[i].id,i+1));const body={title:texts.title,description:texts.description,conditions:texts.conditions,orderId:job.id,orderLineIds:detail.lines.map(l=>l.id),deliveryHours:24,attachments};const made=await observe(employee,'POST','/api/v1/tasks',body,{'Idempotency-Key':randomUUID()});assert.equal(made.status,201,JSON.stringify(made));const id=made.response.id;
 for(const action of ['start','complete']){const r=await observe(technician,'POST',`/api/v1/tasks/${id}/${action}`,undefined,{'Idempotency-Key':randomUUID()});assert.equal(r.status,200,JSON.stringify(r));}
 const task=await get(employee,'/api/v1/tasks/'+id);assert.equal(task.status,'COMPLETED');assert.equal(task.title,texts.title);assert.equal(task.description,texts.description);assert.equal(task.conditions,texts.conditions);assert.equal(task.attachments.length,3);await pay(job.id,'260.00');detail=await get(employee,'/api/v1/orders/'+job.id);assert.equal(detail.status,'PAID');checkTotals(detail,job.expected);assert.equal(detail.customerName,texts.name);assert.deepEqual(detail.lines.map(l=>l.note),[texts.note,texts.note,texts.note]);assert.equal(sql(`SELECT count(*) FROM order_review_event WHERE order_id='${job.id}' AND action='ACCEPT';`),'0');job.taskId=id;job.finalDetail=detail;
 const receipts=JSON.parse(sql(`SELECT json_agg(id ORDER BY issued_at,id) FROM receipt WHERE order_id='${job.id}';`));assert.equal(receipts.length,2);for(const receipt of receipts)await readyDocument('receipt',receipt);facts.task=task;facts.finalOrder=detail;facts.installments=['1.00','260.00'];facts.noReviewApprovalPrerequisite=true;
});
caseTest('saved agency jobs invoices receipts tasks and review flags reconcile against independent totals',async facts=>{
 assert.equal(Object.keys(jobs).length,8);facts.jobs=[];for(const job of Object.values(jobs)){const current=await get(employee,'/api/v1/orders/'+job.id);checkTotals(current,job.expected);assert.equal(current.customerName,job.body.customerName);assert.deepEqual(current.lines.map(l=>l.note),job.body.items.map(l=>l.note??null));facts.jobs.push({key:job.key,id:job.id,grossTotal:current.grossTotal,status:current.status,billingType:current.billingType,manualReviewRequired:current.manualReviewRequired});}
 const financial=JSON.parse(sql(`SELECT json_build_object('orders',(SELECT count(*) FROM sales_order),'tasks',(SELECT count(*) FROM production_task),'completedTasks',(SELECT count(*) FROM production_task WHERE status='COMPLETED'),'claims',(SELECT count(*) FROM task_order_line_claim),'attachments',(SELECT count(*) FROM task_attachment),'payments',(SELECT count(*) FROM order_payment),'receipts',(SELECT count(*) FROM receipt),'invoices',(SELECT count(*) FROM invoice),'paidGross',(SELECT sum(gross_amount) FROM order_payment),'paidNet',(SELECT sum(net_amount) FROM order_payment),'paidVat',(SELECT sum(vat_amount) FROM order_payment),'receiptGross',(SELECT sum(p.gross_amount) FROM receipt r JOIN order_payment p ON p.id=r.payment_id),'reviewAccepts',(SELECT count(*) FROM order_review_event WHERE action='ACCEPT'))::text;`));assert.equal(financial.orders,8);assert.equal(financial.tasks,1);assert.equal(financial.completedTasks,1);assert.equal(financial.claims,3);assert.equal(financial.attachments,3);assert.equal(financial.payments,2);assert.equal(financial.receipts,2);assert.equal(financial.invoices,1);assert.equal(financial.paidGross,261);assert.equal(financial.paidNet,Number(jobs['source-261'].detail.netAmount));assert.equal(financial.paidVat,Number(jobs['source-261'].detail.vatAmount));assert.equal(financial.receiptGross,261);assert.equal(financial.reviewAccepts,0);const report=await get(manager,'/api/v1/reports/order-register?size=100');assert.equal(Number(report.totals.orderCount),8);assert.equal(Number(report.totals.gross),9261.75);assert.equal(Number(report.totals.paidTotal),261);facts.report=report;facts.financial=financial;facts.longTextLengths=Object.fromEntries(Object.entries(texts).map(([k,v])=>[k,[...v].length]));facts.longQuote=longQuote;
 writeFileSync(join(root,'agency-job-scenarios.json'),JSON.stringify(Object.values(jobs),null,2)+'\n');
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
 record.ownedResourcesRemoved=stopped&&cleanupErrors.length===0;record.cleanupErrors=cleanupErrors;record.containerStatesBeforeRemoval=finalStates;writeFileSync(join(root,'agency-job-samples.json'),JSON.stringify(samples,null,2)+'\n');
 if(existing){const now=snapshot();record.existingResourcesUnchanged=JSON.stringify(existing)===JSON.stringify(now);writeFileSync(join(root,'existing-after.json'),JSON.stringify(now,null,2));}else record.existingResourcesUnchanged=false;
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===10&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
