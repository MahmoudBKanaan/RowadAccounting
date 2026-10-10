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
const root=resolve(process.env.ROWAD_PRICING_PATHS_ROOT??'');
const runId=process.env.ROWAD_PRICING_PATHS_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/pricing-paths',runId));
assert.equal(readFileSync(join(root,'ROWAD_PRICING_PATHS.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s50-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:50,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:false};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress;
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s50_${runId.slice(0,12)}_manager`,other:`s50_${runId.slice(0,12)}_manager_b`,employee:`s50_${runId.slice(0,12)}_employee`};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'pricing-paths-50','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=pricing-paths-50`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);return ids.map(id=>{const o=inspect('container',id);return {id:o.Id,name:o.Name,image:o.Image,status:o.State.Status,running:o.State.Running,mounts:o.Mounts.map(m=>({type:m.Type,source:m.Source,destination:m.Destination})),ports:o.HostConfig.PortBindings};}).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_PRICING_PATHS.marker']),runId);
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
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_PRICING_PATHS.marker'],runId+'\n');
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
const items={},samples=[],persisted=[];
const cents=value=>{assert.match(value,/^\d+\.\d{2}$/);return BigInt(value.replace('.',''));};
const money=value=>`${value/100n}.${String(value%100n).padStart(2,'0')}`;
const rounded=(numerator,denominator)=>(numerator+denominator/2n)/denominator;
const net=gross=>rounded(gross*100n,115n);
const errorCode=value=>value.error?.code??value.code;
const businessState=()=>sql("SELECT md5(coalesce(string_agg(row_to_json(o)::text,',' ORDER BY id),'')) FROM sales_order o; SELECT md5(coalesce(string_agg(row_to_json(l)::text,',' ORDER BY id),'')) FROM order_line l; SELECT count(*) FROM order_payment; SELECT count(*) FROM invoice; SELECT last_value,is_called FROM order_number_seq;");
async function mutation(c,method,path,data,extra={}){return fetch(c,method,path,{data,headers:{'X-CSRF-TOKEN':await token(c),...extra}});}
const legacy=(item,manual=null,quantity='1.000')=>({catalogItemId:item.id,catalogVersion:item.version,quantity,...(manual===null?{}:{unitPriceGross:manual})});
const configured=(item,lineDiscount=0,manual=null,extra={},quantity='1.000')=>({catalogItemId:item.id,catalogVersion:item.version,quantity,configuration:{itemCount:1,selectedOptionIds:[],discountPercent:lineDiscount,...(manual===null?{}:{manualUnitGross:manual}),...extra}});
const draft=(mode,discount,lines)=>({pricingMode:mode,discountPercent:discount,items:lines});
const creation=body=>({customerName:'Isolated pricing qualification',customerPhone:'0512345678',...body});
async function preview(body,expected=200){const r=await mutation(employee,'POST','/api/v1/orders/preview',body);status(r,expected);const value=await r.json();samples.push({request:body,status:r.status(),response:value});return value;}
function checkTotals(response,expectedBefore,discounts){
 const lineBefore=response.lines.map(line=>cents(line.grossBeforeDiscount));assert.equal(lineBefore.reduce((a,b)=>a+b,0n),expectedBefore);
 assert.deepEqual(response.lines.map(line=>line.discountAmount),discounts.map(money));
 let totalGross=0n,totalNet=0n,totalVat=0n;
 for(let index=0;index<response.lines.length;index++){
  const line=response.lines[index],gross=lineBefore[index]-discounts[index],expectedNet=net(gross);assert.equal(line.grossAfterDiscount,money(gross));assert.equal(line.netAmount,money(expectedNet));assert.equal(line.vatAmount,money(gross-expectedNet));totalGross+=gross;totalNet+=expectedNet;totalVat+=gross-expectedNet;
 }
 assert.equal(response.totalBeforeDiscount,money(expectedBefore));assert.equal(response.discountAmount,money(discounts.reduce((a,b)=>a+b,0n)));assert.equal(response.grossTotal,money(totalGross));assert.equal(response.netAmount,money(totalNet));assert.equal(response.vatAmount,money(totalVat));
}
function financialProjection(response){return Object.fromEntries(['pricingMode','discountPercent','totalBeforeDiscount','discountAmount','netAmount','vatAmount','grossTotal','manualReviewRequired'].map(key=>[key,response[key]]));}
function lineProjection(line){return Object.fromEntries(['catalogItemId','catalogUnitGross','appliedUnitGross','quantity','grossBeforeDiscount','discountAmount','netAmount','vatAmount','grossAfterDiscount','itemCount','lengthCm','widthCm','lineDiscountPercent','manualPriceUsed','selectedOptionLabels'].map(key=>[key,line[key]]));}
async function detail(id){const r=await fetch(employee,'GET','/api/v1/orders/'+id);status(r,200);return r.json();}

caseTest('fresh real PostgreSQL candidate fixtures have no development data or production pricing edits',async facts=>{
 assert.equal(sql('SELECT count(*) FROM sales_order;'),'0');assert.equal(sql('SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL;'),expectedMigrationVersion);
 for(const [key,price,unit] of [['hundred','100.00','القطعة'],['standard','115.00','القطعة'],['tiny','0.10','القطعة'],['area','70.00','المتر المربع'],['linear','50.00','المتر الطولي']]){
  const id=randomUUID();sql(`INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES('${id}','Isolated pricing ${key}','00000000-0000-4000-8000-000000000001','PRODUCT','${unit}',${price},true);`);items[key]={id,version:0,price,unit};
 }
 const addUnit=randomUUID(),addItem=randomUUID();sql(`INSERT INTO catalog_option(id,catalog_item_id,position,label_ar,price_rule,price_value) VALUES('${addUnit}','${items.area.id}',1,'Isolated unit add','UNIT_ADD',15.00),('${addItem}','${items.area.id}',2,'Isolated item add','ITEM_ADD',2.50);`);items.area.optionIds=[addUnit,addItem];
 manager=await api();employee=await api();anonymous=await api();await login(manager);await login(employee,accounts.employee);
 Object.assign(facts,{freshSchemaVersions:46,syntheticItems:5,syntheticOptions:2,approvedProductionCommercialValues:'NOT USED',developmentSeedUsersOnStartup:0});
});
caseTest('legacy whole-order MANUAL accepts only zero general discount and requires manual unit values',async facts=>{
 const before=businessState(),valid=draft('MANUAL',0,[legacy(items.standard,'95.00','2.000')]);const response=await preview(valid);checkTotals(response,19000n,[0n]);assert.equal(response.grossTotal,'190.00');assert.equal(response.netAmount,'165.22');assert.equal(response.vatAmount,'24.78');assert.ok(response.manualReviewRequired);assert.ok(response.lines[0].manualPriceUsed);
 for(const discount of [5,10]){
  const bad=draft('MANUAL',discount,valid.items);assert.equal(errorCode(await preview(bad,422)),'PRICING_DISCOUNT_INVALID');const saved=await mutation(employee,'POST','/api/v1/orders',creation(bad),{'Idempotency-Key':randomUUID()});status(saved,422);assert.equal(errorCode(await saved.json()),'PRICING_DISCOUNT_INVALID');
 }
 assert.equal(errorCode(await preview(draft('MANUAL',0,[legacy(items.standard)]),422)),'MANUAL_PRICE_REQUIRED');assert.equal(businessState(),before);
 Object.assign(facts,{manualGeneralDiscount:0,rejectedGeneralDiscounts:[5,10],previewAndCreateChecked:true,requiredManualUnitPrice:true,noOrderOrSequenceMutation:true,acceptedGross:'190.00'});
});
caseTest('legacy unconfigured CATALOG accepts 0/5/10, uses catalog prices and preserves whole-order allocation',async facts=>{
 const before=businessState();for(const discount of [0,5,10]){const r=await preview(draft('CATALOG',discount,[legacy(items.standard,null,'2.000')]));checkTotals(r,23000n,[23000n*BigInt(discount)/100n]);assert.equal(r.lines[0].appliedUnitGross,'115.00');assert.equal(r.manualReviewRequired,false);}
 assert.equal(errorCode(await preview(draft('CATALOG',0,[legacy(items.standard,'90.00')]),422)),'CATALOG_PRICE_OVERRIDE');
 const r=await preview(draft('CATALOG',5,Array.from({length:3},()=>legacy(items.tiny))));checkTotals(r,30n,[1n,1n,0n]);assert.equal(r.grossTotal,'0.28');assert.equal(r.discountAmount,'0.02');assert.equal(businessState(),before);
 Object.assign(facts,{acceptedGeneralDiscounts:[0,5,10],catalogUnitOverrideRejected:true,legacyThreeTenCentLinesDiscount:'0.02',legacyFinalGross:'0.28',allocationPositionTieBreak:[1,1,0],noOrderOrSequenceMutation:true});
});
caseTest('discount input whitelist rejects other values through both pricing paths and configured lines',async facts=>{
 const before=businessState(),results=[],violations=[];facts.probes=results;
 async function probe(body,label){const r=await mutation(employee,'POST','/api/v1/orders/preview',body);const response=await r.json();results.push({label,request:body,status:r.status(),response});if(![400,422].includes(r.status()))violations.push({label,status:r.status(),normalizedGeneral:response.discountPercent,normalizedLine:response.lines?.[0]?.lineDiscountPercent});}
 for(const mode of ['MANUAL','CATALOG'])for(const value of [-1,1,7,20,25,100,5.5,10.5,'5',true,null])await probe(draft(mode,value,[legacy(items.hundred,mode==='MANUAL'?'80.00':null)]),`${mode} general ${JSON.stringify(value)}`);
 for(const value of [-1,1,7,20,25,100,5.5,10.5,'5',true])await probe(draft('CATALOG',0,[configured(items.hundred,value)]),`configured line ${JSON.stringify(value)}`);
 const omitted=configured(items.hundred);delete omitted.configuration.discountPercent;const defaulted=await preview(draft('CATALOG',5,[omitted]));checkTotals(defaulted,10000n,[500n]);assert.equal(defaulted.lines[0].lineDiscountPercent,0);
 const nullable=await preview(draft('CATALOG',5,[configured(items.hundred,null)]));checkTotals(nullable,10000n,[500n]);assert.equal(nullable.lines[0].lineDiscountPercent,0);
 assert.equal(businessState(),before);facts.invalidAcceptances=violations;facts.omittedOrNullLineDefaultsToZero=true;facts.noOrderOrSequenceMutation=true;assert.deepEqual(violations,[],'Only 0/5/10 may enter pricing; scalar/fractional coercion must not turn another value into an allowed discount');
});
caseTest('all nine configured line/general combinations use max once without adding or compounding',async facts=>{
 const before=businessState(),matrix=[];for(const general of [0,5,10])for(const line of [0,5,10]){const r=await preview(draft('CATALOG',general,[configured(items.hundred,line)]));const effective=Math.max(general,line);checkTotals(r,10000n,[100n*BigInt(effective)]);assert.equal(r.discountPercent,general);assert.equal(r.lines[0].lineDiscountPercent,line);assert.equal(r.lines[0].manualPriceUsed,false);matrix.push({general,line,effective,gross:r.grossTotal,discount:r.discountAmount});}
 assert.equal(matrix.find(row=>row.general===5&&row.line===10).gross,'90.00');assert.equal(matrix.find(row=>row.general===10&&row.line===10).gross,'90.00');assert.equal(businessState(),before);
 Object.assign(facts,{matrix,combinations:9,notAddedOrCompounded:true,noOrderOrSequenceMutation:true});
});
caseTest('configured CATALOG manual units receive general discounts but reject any nonzero line discount',async facts=>{
 const before=businessState(),manual=[];for(const general of [0,5,10]){const r=await preview(draft('CATALOG',general,[configured(items.hundred,0,'80.00')]));checkTotals(r,8000n,[80n*BigInt(general)]);assert.equal(r.pricingMode,'CATALOG');assert.ok(r.manualReviewRequired);assert.ok(r.lines[0].manualPriceUsed);assert.equal(r.lines[0].catalogUnitGross,'100.00');assert.equal(r.lines[0].appliedUnitGross,'80.00');manual.push({general,gross:r.grossTotal,discount:r.discountAmount});
  for(const line of [5,10])assert.equal(errorCode(await preview(draft('CATALOG',general,[configured(items.hundred,line,'80.00')]),422)),'MANUAL_DISCOUNT_INVALID');}
 const mixed=draft('CATALOG',5,[configured(items.hundred,10),configured(items.hundred,0),configured(items.hundred,0,'80.00')]);const r=await preview(mixed);checkTotals(r,28000n,[1000n,500n,400n]);assert.equal(r.grossTotal,'261.00');assert.equal(r.discountAmount,'19.00');
 assert.equal(errorCode(await preview(draft('MANUAL',0,[configured(items.hundred,0,'80.00')]),422)),'CONFIGURED_ORDER_INVALID');
 assert.equal(errorCode(await preview(draft('CATALOG',0,[configured(items.hundred),legacy(items.standard)]),422)),'CONFIGURED_ORDER_INVALID');
 const wrong=configured(items.hundred);wrong.unitPriceGross='80.00';assert.equal(errorCode(await preview(draft('CATALOG',0,[wrong]),422)),'CONFIGURED_ORDER_INVALID');assert.equal(businessState(),before);
 Object.assign(facts,{manualGeneralRates:manual,prohibitedLineRates:[5,10],manualLineGeneralDiscountsPreserved:true,mixedBefore:'280.00',mixedDiscount:'19.00',mixedGross:'261.00',wholeOrderManualConfiguredBodyRejected:true,mixedConfiguredAndLegacyBodyRejected:true});
});
caseTest('configured dimensions, add-ons, manual overrides and cent rounding retain their path-specific rules',async facts=>{
 const before=businessState(),area={itemCount:2,lengthCm:'125.000',widthCm:'200.000',selectedOptionIds:items.area.optionIds};const catalog=await preview(draft('CATALOG',5,[configured(items.area,10,null,area,'5.000')]));checkTotals(catalog,43000n,[4300n]);assert.equal(catalog.lines[0].appliedUnitGross,'85.00');assert.equal(catalog.grossTotal,'387.00');
 const manual=await preview(draft('CATALOG',10,[configured(items.area,0,'81.23',area,'5.000')]));checkTotals(manual,40615n,[4062n]);assert.equal(manual.grossTotal,'365.53');assert.equal(manual.lines[0].appliedUnitGross,'81.23');assert.ok(manual.lines[0].selectedOptionLabels.includes('Isolated item add'));
 const tiny=await preview(draft('CATALOG',5,Array.from({length:3},()=>configured(items.tiny))));checkTotals(tiny,30n,[1n,1n,1n]);assert.equal(tiny.discountAmount,'0.03');assert.equal(tiny.grossTotal,'0.27');
 const fractional=await preview(draft('CATALOG',5,[configured(items.linear,0,null,{itemCount:3,lengthCm:'33.333'},'1.000')]));checkTotals(fractional,5000n,[250n]);assert.equal(fractional.lines[0].quantity,'1.000');assert.equal(businessState(),before);
 Object.assign(facts,{areaConfiguredQuantity:'5.000',catalogWithAddonsBefore:'430.00',catalogEffectiveMax10Gross:'387.00',manualNoAddonBefore:'406.15',manualGeneral10Discount:'40.62',manualGross:'365.53',configuredThreeTenCentLinesDiscount:'0.03',configuredFinalGross:'0.27',legacyRoundingDifferenceIntentional:true,roundedLinearQuantity:'1.000',noOrderOrSequenceMutation:true});
});
caseTest('preview, create, database snapshots and eligible update preserve both paths and reject invalid changes',async facts=>{
 const bodies=[draft('MANUAL',0,[legacy(items.standard,'95.00','2.000')]),draft('CATALOG',5,Array.from({length:3},()=>legacy(items.tiny))),draft('CATALOG',5,[configured(items.hundred,10),configured(items.hundred,0),configured(items.hundred,0,'80.00')]),draft('CATALOG',5,Array.from({length:3},()=>configured(items.tiny)))];
 for(const body of bodies){const expected=await preview(body);const r=await mutation(employee,'POST','/api/v1/orders',creation(body),{'Idempotency-Key':randomUUID()});status(r,201);const id=(await r.json()).id;const saved=await detail(id);assert.deepEqual(financialProjection(saved),financialProjection(expected));assert.deepEqual(saved.lines.map(lineProjection),expected.lines.map(lineProjection));assert.equal(saved.status,'PENDING_PAYMENT');persisted.push({id,request:body,preview:expected,saved});
  const db=JSON.parse(sql(`SELECT json_build_object('mode',pricing_mode,'general',discount_pct,'before',total_before_discount::text,'discount',discount_amount::text,'net',net_amount::text,'vat',vat_amount::text,'gross',gross_total::text,'review',manual_review_required) FROM sales_order WHERE id='${id}';`));assert.deepEqual(db,{mode:saved.pricingMode,general:saved.discountPercent,before:saved.totalBeforeDiscount,discount:saved.discountAmount,net:saved.netAmount,vat:saved.vatAmount,gross:saved.grossTotal,review:saved.manualReviewRequired});
 }
 const mixed=persisted[2],old=mixed.saved;const savedLines=mixed.request.items.map((line,index)=>{const value={...line,savedLineId:old.lines[index].id,refreshCatalog:false};delete value.catalogVersion;return value;});const changed=draft('CATALOG',10,savedLines);const previewChange=await preview({...changed,orderId:old.id,orderVersion:old.version});checkTotals(previewChange,28000n,[1000n,1000n,800n]);assert.equal(previewChange.grossTotal,'252.00');
 const update=await mutation(employee,'PUT','/api/v1/orders/'+old.id,creation(changed),{'If-Match':JSON.stringify(String(old.version))});status(update,200);const updated=await detail(old.id);assert.deepEqual(financialProjection(updated),financialProjection(previewChange));assert.deepEqual(updated.lines.map(lineProjection),previewChange.lines.map(lineProjection));assert.equal(updated.version,old.version+1);
 const before=businessState(),invalid=[draft('CATALOG',7,savedLines),draft('CATALOG',5,savedLines.map((line,index)=>index===2?{...line,configuration:{...line.configuration,discountPercent:5}}:line))];
 for(const bad of invalid){const r=await mutation(employee,'PUT','/api/v1/orders/'+old.id,creation(bad),{'If-Match':JSON.stringify(String(updated.version))});status(r,422);}
 const whole=persisted[0];const badLegacy={...whole.request,discountPercent:5,items:whole.request.items.map((line,index)=>{const value={...line,savedLineId:whole.saved.lines[index].id,refreshCatalog:false};delete value.catalogVersion;return value;})};const rejected=await mutation(employee,'PUT','/api/v1/orders/'+whole.id,creation(badLegacy),{'If-Match':JSON.stringify(String(whole.saved.version))});status(rejected,422);assert.equal(errorCode(await rejected.json()),'PRICING_DISCOUNT_INVALID');assert.equal(businessState(),before);
 writeFileSync(join(root,'persisted-pricing-samples.json'),JSON.stringify({orders:persisted,updatedMixed:updated},null,2)+'\n');Object.assign(facts,{savedOrders:4,previewMatchesCreateAndStoredTotals:true,eligibleGeneralDiscountUpdateGross:'252.00',configuredManualLineAfterGeneral10:'72.00',manualReviewMetadataPreserved:true,paymentOrTaskDispatch:'NOT RUN in instruction 50',rejectedInvalidUpdates:3,noInvalidUpdateMutation:true});
});

caseTest('fractional discount values must fail preview, creation and eligible updates instead of being persisted as integers',async facts=>{
 const probes=[],violations=[];facts.probes=probes;
 const variants=[
  {name:'legacy whole MANUAL general 0.9',bad:draft('MANUAL',0.9,[legacy(items.hundred,'80.00')]),good:draft('MANUAL',0,[legacy(items.hundred,'80.00')])},
  {name:'legacy CATALOG general 5.9',bad:draft('CATALOG',5.9,[legacy(items.hundred)]),good:draft('CATALOG',0,[legacy(items.hundred)])},
  {name:'configured line 5.9',bad:draft('CATALOG',0,[configured(items.hundred,5.9)]),good:draft('CATALOG',0,[configured(items.hundred,0)])},
  {name:'configured manual nonzero line 0.9',bad:draft('CATALOG',5,[configured(items.hundred,0.9,'80.00')]),good:draft('CATALOG',5,[configured(items.hundred,0,'80.00')])},
 ];
 async function observe(r,label,request,id){const response=await r.json();const entry={label,status:r.status(),request,response};probes.push(entry);if(![400,422].includes(r.status())){
   if(id)entry.persisted=await detail(id);else if(r.status()===201)entry.persisted=await detail(response.id);
   const value=entry.persisted??response;entry.normalizedGeneral=value.discountPercent;entry.normalizedLine=value.lines?.[0]?.lineDiscountPercent;entry.savedGross=value.grossTotal;violations.push(entry);
  }}
 for(const variant of variants){
  await observe(await mutation(employee,'POST','/api/v1/orders/preview',variant.bad),'preview '+variant.name,variant.bad);
  await observe(await mutation(employee,'POST','/api/v1/orders',creation(variant.bad),{'Idempotency-Key':randomUUID()}),'create '+variant.name,creation(variant.bad));
  const valid=await mutation(employee,'POST','/api/v1/orders',creation(variant.good),{'Idempotency-Key':randomUUID()});status(valid,201);const id=(await valid.json()).id;const saved=await detail(id);
  const body={...variant.bad,items:variant.bad.items.map((line,index)=>{const value={...line,savedLineId:saved.lines[index].id,refreshCatalog:false};delete value.catalogVersion;return value;})};
  await observe(await mutation(employee,'PUT','/api/v1/orders/'+id,creation(body),{'If-Match':JSON.stringify(String(saved.version))}),'update '+variant.name,creation(body),id);
 }
 facts.invalidAcceptances=violations;facts.allBusinessRecordsSynthetic=true;writeFileSync(join(root,'fractional-discount-persistence.json'),JSON.stringify(facts,null,2)+'\n');
 assert.deepEqual(violations,[],'Preview, create and update must not accept fractions outside 0/5/10 or bypass zero-only MANUAL/line-discount rules');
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
 record.ownedResourcesRemoved=stopped&&cleanupErrors.length===0;record.cleanupErrors=cleanupErrors;record.containerStatesBeforeRemoval=finalStates;writeFileSync(join(root,'pricing-preview-samples.json'),JSON.stringify(samples,null,2)+'\n');
 if(existing){const now=snapshot();record.existingResourcesUnchanged=JSON.stringify(existing)===JSON.stringify(now);writeFileSync(join(root,'existing-after.json'),JSON.stringify(now,null,2));}else record.existingResourcesUnchanged=false;
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===9&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
