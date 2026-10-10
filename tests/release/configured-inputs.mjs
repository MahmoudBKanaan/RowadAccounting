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
const root=resolve(process.env.ROWAD_CONFIGURED_INPUTS_ROOT??'');
const runId=process.env.ROWAD_CONFIGURED_INPUTS_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/configured-inputs',runId));
assert.equal(readFileSync(join(root,'ROWAD_CONFIGURED_INPUTS.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s51-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:51,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:false};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress;
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s51_${runId.slice(0,12)}_manager`,other:`s51_${runId.slice(0,12)}_manager_b`,employee:`s51_${runId.slice(0,12)}_employee`};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'configured-inputs-51','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=configured-inputs-51`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);return ids.map(id=>{const o=inspect('container',id);return {id:o.Id,name:o.Name,image:o.Image,status:o.State.Status,running:o.State.Running,mounts:o.Mounts.map(m=>({type:m.Type,source:m.Source,destination:m.Destination})),ports:o.HostConfig.PortBindings};}).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_CONFIGURED_INPUTS.marker']),runId);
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
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_CONFIGURED_INPUTS.marker'],runId+'\n');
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
const items={},samples=[];
const AA37='6f4b6fab-f246-5f73-a147-fc842d0e03fa';
const thickness=['f6ba57f7-b134-4b24-a2ec-0b2b3da67006','f6ba57f7-b134-4b24-a2ec-0b2b3da67008','f6ba57f7-b134-4b24-a2ec-0b2b3da67010'];
const logo='a24328cf-1f42-55ae-bdf6-d6009f97c392',lighting='38bc0aa8-a433-58a5-9640-b70acd311258';
const cents=text=>BigInt(String(text).replace('.',''));
const money=n=>`${n/100n}.${String(n%100n).padStart(2,'0')}`;
const rounded=(n,d)=>(n+d/2n)/d;
const qstr=n=>`${n/1000n}.${String(n%1000n).padStart(3,'0')}`;
const milli=text=>BigInt(text.replace('.',''));
const errorCode=b=>b.error?.code??b.code;
// Independent fixed-point oracle: inputs are thousandths of a centimetre,
// quantity is thousandths of the declared unit, money is cents. No production code imports.
const linear=(length,count)=>qstr(rounded(milli(length)*BigInt(count),100n));
const area=(length,width,count)=>qstr(rounded(milli(length)*milli(width)*BigInt(count),10000000n));
function expected(unit,quantity,count=1,addon=0n,lineDiscount=0,general=0){
 const before=rounded(unit*milli(quantity),1000n)+addon*BigInt(count);
 const discount=rounded(before*BigInt(Math.max(lineDiscount,general)),100n),gross=before-discount,net=rounded(gross*100n,115n);
 return {appliedUnitGross:money(unit),quantity,grossBeforeDiscount:money(before),discountAmount:money(discount),grossAfterDiscount:money(gross),netAmount:money(net),vatAmount:money(gross-net)};
}
function check(response,oracle){for(const [key,value] of Object.entries(oracle))assert.equal(response.lines[0][key],value,key);for(const [total,line] of [['totalBeforeDiscount','grossBeforeDiscount'],['discountAmount','discountAmount'],['grossTotal','grossAfterDiscount'],['netAmount','netAmount'],['vatAmount','vatAmount']])assert.equal(response[total],oracle[line],total);}
const businessState=()=>sql("SELECT md5(coalesce(string_agg(row_to_json(o)::text,',' ORDER BY id),'')) FROM sales_order o; SELECT md5(coalesce(string_agg(row_to_json(l)::text,',' ORDER BY id),'')) FROM order_line l; SELECT count(*) FROM order_payment; SELECT count(*) FROM invoice; SELECT last_value,is_called FROM order_number_seq;");
async function mutation(c,method,path,data,extra={}){return fetch(c,method,path,{data,headers:{'X-CSRF-TOKEN':await token(c),...extra}});}
const configured=(item,count=1,quantity='1.000',extra={})=>({catalogItemId:item.id,catalogVersion:item.version,quantity,configuration:{itemCount:count,selectedOptionIds:[],discountPercent:0,...extra}});
const draft=(lines,general=0)=>({pricingMode:'CATALOG',discountPercent:general,items:lines});
const creation=body=>({customerName:'Isolated configured qualification',customerPhone:'0512345678',...body});
async function observe(body,{method='POST',path='/api/v1/orders/preview',headers={}}={}){const r=await mutation(employee,method,path,body,headers),response=await r.json();const entry={method,path,request:body,status:r.status(),response};samples.push(entry);return entry;}
async function preview(body){const p=await observe(body);assert.equal(p.status,200,JSON.stringify(p.response));return p.response;}
async function reject(body,codes=null,accepted=[400,422]){const p=await observe(body);assert.ok(accepted.includes(p.status),JSON.stringify(p));if(codes)assert.ok(codes.includes(errorCode(p.response)),JSON.stringify(p));return {status:p.status,code:errorCode(p.response)};}
async function detail(id){const r=await fetch(employee,'GET','/api/v1/orders/'+id);status(r,200);return r.json();}
function project(line){return Object.fromEntries(['catalogItemId','catalogUnitGross','appliedUnitGross','quantity','grossBeforeDiscount','discountAmount','netAmount','vatAmount','grossAfterDiscount','itemCount','lengthCm','widthCm','lineDiscountPercent','manualPriceUsed','selectedOptionLabels'].map(k=>[k,line[k]]));}
function savedBody(body,saved){return {...body,items:body.items.map((line,i)=>{const value={...line,savedLineId:saved.lines[i].id,refreshCatalog:false};delete value.catalogVersion;return value;})};}

caseTest('fresh full migrations retain real AA37 versions units prices and grouped thickness options',async facts=>{
 assert.equal(sql('SELECT count(*) FROM sales_order;'),'0');assert.equal(sql('SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL;'),expectedMigrationVersion);
 manager=await api();employee=await api();anonymous=await api();await login(manager);await login(employee,accounts.employee);
 const catalog=await fetch(manager,'GET','/api/v1/catalog/items?status=all&size=100');status(catalog,200);const all=(await catalog.json()).items;assert.equal(all.length,88);const acrylic=all.find(i=>i.id===AA37);assert.equal(acrylic.sourceCode,'AA37');assert.equal(acrylic.unit,'المتر الطولي');assert.equal(acrylic.grossPrice,'600.00');assert.equal(acrylic.version,1);
 items.acrylic={id:AA37,version:1};facts.acrylic=acrylic;
 const options=JSON.parse(sql(`SELECT json_agg(o ORDER BY position) FROM (SELECT id,position,price_rule,price_value,group_key FROM catalog_option WHERE catalog_item_id='${AA37}') o;`));assert.equal(options.length,5);assert.deepEqual(options.slice(2).map(o=>o.id),thickness);assert.deepEqual(options.slice(2).map(o=>Number(o.price_value)),[100,170,200]);assert.ok(options.slice(2).every(o=>o.group_key==='ACRYLIC_THICKNESS'));facts.acrylicOptions=options;
 for(const [key,price,unit] of [['count','100.00','القطعة'],['tiny','0.01','القطعة'],['area','70.00','المتر المربع'],['linear','50.00','المتر الطولي'],['historical','5.00','متر مربع'],['precision','0.01','القطعة'],['boundary','1000000.00','القطعة'],['stale','12.00','القطعة']]){
  const id=randomUUID();sql(`INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES('${id}','Isolated configured ${key}','00000000-0000-4000-8000-000000000001','PRODUCT','${unit}',${price},true);`);items[key]={id,version:0,price,unit};
 }
 for(const [item,definitions] of [['area',[['replace','UNIT_REPLACE','80.00'],['percent','PERCENT','25.00'],['add','UNIT_ADD','15.00'],['item','ITEM_ADD','2.50']]],['precision',[['double','PERCENT','50.00'],['again','PERCENT','50.00'],['add','UNIT_ADD','0.01']]],['boundary',[['over','UNIT_ADD','0.01'],['negative','UNIT_REPLACE','-1.00'],['zero','UNIT_REPLACE','0.00']]]]){
  items[item].options={};for(const [i,[key,rule,value]] of definitions.entries()){const id=randomUUID();sql(`INSERT INTO catalog_option(id,catalog_item_id,position,label_ar,price_rule,price_value) VALUES('${id}','${items[item].id}',${i+1},'Isolated ${item} ${key}','${rule}',${value});`);items[item].options[key]=id;}
 }
 Object.assign(facts,{freshSchemaVersions:46,syntheticItems:8,syntheticOptions:10,productionCommercialApproval:'PENDING; no values applied',managerCount:2,productionSourceUnchanged:true});
});
caseTest('independent integer linear and area examples validate centimetres rounding and submitted equality',async facts=>{
 const before=businessState(),examples=[];
 for(const [item,count,length,width,hand] of [[items.count,3,null,null,'3.000'],[items.linear,3,'125.000',null,'3.750'],[items.linear,3,'33.333',null,'1.000'],[items.linear,1,'0.050',null,'0.001'],[items.area,2,'125.000','200.000','5.000'],[items.area,2,'12.345','67.890','0.168'],[items.area,1,'1.000','5.000','0.001'],[items.historical,3,null,null,'3.000'],[items.tiny,100000,null,null,'100000.000'],[items.linear,100,'100000.000',null,'100000.000']]){
  const quantity=length===null?qstr(BigInt(count)*1000n):width===null?linear(length,count):area(length,width,count);assert.equal(quantity,hand,'Hand calculated quantity');
  const extras={...(length?{lengthCm:length}:{}),...(width?{widthCm:width}:{} )};const body=draft([configured(item,count,quantity,extras)]),r=await preview(body),oracle=expected(cents(item.price),quantity,count);check(r,oracle);assert.equal(r.lines[0].itemCount,count);examples.push({unit:item.unit,count,lengthCm:length,widthCm:width,quantity,oracle});
  await reject({...body,items:[{...body.items[0],quantity:qstr(milli(quantity)===100000000n?milli(quantity)-1n:milli(quantity)+1n)}]},['QUANTITY_MISMATCH']);
 }
 for(const line of [configured(items.linear,1,'0.001',{lengthCm:'0.049'}),configured(items.area,1,'0.001',{lengthCm:'1.000',widthCm:'4.999'}),configured(items.linear,101,'100000.000',{lengthCm:'100000.000'}),configured(items.area,2,'100000.000',{lengthCm:'100000.000',widthCm:'1000.000'})])await reject(draft([line]),['QUANTITY_MISMATCH']);
 assert.equal(businessState(),before);facts.examples=examples;facts.mismatchAndRoundedZeroOrOverflowRejected=true;facts.previewDoesNotAllocateNumbers=true;
});
caseTest('item count is an integer in range and fractions must not silently truncate',async facts=>{
 const before=businessState();facts.probes=[];const violations=[];
 for(const count of [null,0,-1,-0.9,100001,2147483648,'1',true,{},[],1.1,1.9,2.9,100000.9]){
  const normalized=typeof count==='number'?Math.trunc(count):1;const quantity=qstr(BigInt(Math.max(1,Math.min(100000,normalized)))*1000n);const p=await observe(draft([configured(items.tiny,count,quantity)]));facts.probes.push(p);if(![400,422].includes(p.status))violations.push({supplied:count,status:p.status,normalized:p.response.lines?.[0]?.itemCount,gross:p.response.grossTotal});
 }
 const missing=configured(items.count);delete missing.configuration.itemCount;await reject(draft([missing]),['ITEM_COUNT_INVALID']);assert.equal(businessState(),before);facts.invalidAcceptances=violations;assert.deepEqual(violations,[],'Noninteger count input must not become a valid integer count');
});
caseTest('dimension and quantity wire formats reject negative zero oversized malformed and incompatible combinations',async facts=>{
 const before=businessState(),rejections=[];
 for(const value of [null,'0.000','-1.000','100000.001','125','125.00','125.0000','01.000','1e2',' 1.000','NaN',125,true,{},[]])for(const field of ['lengthCm','quantity']){
  const line=configured(items.linear,1,'1.250',{lengthCm:'125.000'});if(field==='quantity')line.quantity=value;else line.configuration.lengthCm=value;rejections.push({field,value,...await reject(draft([line]))});
 }
 for(const line of [configured(items.linear),configured(items.linear,1,'1.000',{lengthCm:'100.000',widthCm:'1.000'}),configured(items.area,1,'1.000',{lengthCm:'100.000'}),configured(items.area,1,'1.000',{widthCm:'100.000'}),configured(items.count,1,'1.000',{lengthCm:'100.000'}),configured(items.historical,1,'1.000',{lengthCm:'100.000',widthCm:'100.000'})])rejections.push(await reject(draft([line]),['DIMENSIONS_INVALID']));
 const omitted=configured(items.count);delete omitted.configuration.lengthCm;delete omitted.configuration.widthCm;check(await preview(draft([omitted])),expected(10000n,'1.000'));assert.equal(businessState(),before);facts.rejections=rejections;facts.exactUnitNamesPreserved=true;
});
caseTest('option references enforce ownership uniqueness three maximum and thickness group exclusivity',async facts=>{
 const before=businessState(),rejections=[];const line=(ids,extra={})=>configured(items.acrylic,1,'1.000',{lengthCm:'100.000',selectedOptionIds:ids,...extra});
 for(const ids of [[items.area.options.add],[randomUUID()],[logo,logo],[logo,lighting,thickness[0],thickness[1]],['not-a-uuid'],[null],[''],[false]])rejections.push({ids,...await reject(draft([line(ids)]))});
 for(const ids of [[thickness[0],thickness[1]],[thickness[1],thickness[2]],[thickness[0],thickness[2]]])rejections.push({ids,...await reject(draft([line(ids)]),['OPTION_GROUP_INVALID'])});
 await reject(draft([line([thickness[0],thickness[1]],{manualUnitGross:'1.00'})]),['OPTION_GROUP_INVALID']);
 for(const ids of [[],null])check(await preview(draft([line(ids)])),expected(60000n,'1.000'));const missing=line([]);delete missing.configuration.selectedOptionIds;check(await preview(draft([missing])),expected(60000n,'1.000'));
 assert.equal(businessState(),before);facts.rejections=rejections;facts.nullOrOmittedListEmpty=true;facts.manualOverrideCannotBypassOptionValidity=true;
});
caseTest('replacement percentages unit additions and per-item additions precede discount and VAT',async facts=>{
 const before=businessState(),a=items.area.options,p=items.precision.options,examples=[];
 // 80 replacement x 1.25 + 15 = 115; 5 square metres = 575; 25% line is unsupported,
 // so use permitted 10% general: 575 - 57.50 = 517.50. Input ordering is irrelevant.
 for(const ids of [[a.add,a.percent,a.replace],[a.replace,a.add,a.percent]]){const r=await preview(draft([configured(items.area,2,'5.000',{lengthCm:'125.000',widthCm:'200.000',selectedOptionIds:ids})],10));const oracle=expected(11500n,'5.000',2,0n,0,10);assert.equal(oracle.grossAfterDiscount,'517.50');check(r,oracle);examples.push({selected:ids,oracle,labels:r.lines[0].selectedOptionLabels});}
 // Per-item add-on: (70 x 1.25 + 15) x 5 + 2.50 x 2 = 517.50, then max(5,10).
 const mixed=await preview(draft([configured(items.area,2,'5.000',{lengthCm:'125.000',widthCm:'200.000',selectedOptionIds:[a.item,a.add,a.percent],discountPercent:5})],10));const mixedOracle=expected(10250n,'5.000',2,250n,5,10);assert.equal(mixedOracle.grossBeforeDiscount,'517.50');assert.equal(mixedOracle.grossAfterDiscount,'465.75');check(mixed,mixedOracle);examples.push({oracle:mixedOracle});
 // Each 50% step rounds: 0.01 -> 0.02 -> 0.03, then +0.01 = 0.04.
 const tiny=await preview(draft([configured(items.precision,1,'1.000',{selectedOptionIds:[p.add,p.again,p.double]})]));check(tiny,expected(4n,'1.000'));assert.equal(tiny.lines[0].appliedUnitGross,'0.04');
 const manual=await preview(draft([configured(items.area,2,'5.000',{lengthCm:'125.000',widthCm:'200.000',selectedOptionIds:[a.item,a.add,a.percent],manualUnitGross:'81.23'})],10));const manualOracle=expected(8123n,'5.000',2,0n,0,10);check(manual,manualOracle);assert.equal(manualOracle.grossAfterDiscount,'365.53');assert.ok(manual.lines[0].manualPriceUsed);assert.ok(manual.lines[0].selectedOptionLabels.includes('Isolated area item'));
 assert.equal(businessState(),before);Object.assign(facts,{examples,perPercentCentRounding:'0.01 -> 0.02 -> 0.03; UNIT_ADD -> 0.04',manualAddonRemoved:true,manualOracle,perItemAddonUsesCount:true});
});
caseTest('AA37 thickness 6 8 and 10 mm apply independently calculated 2 2.7 and 3 multipliers',async facts=>{
 const before=businessState(),matrix=[];
 for(const [i,multiplier,unit,combined] of [[0,'2',120000n,195000n],[1,'2.7',162000n,258000n],[2,'3',180000n,285000n]]){
  const r=await preview(draft([configured(items.acrylic,2,'2.500',{lengthCm:'125.000',selectedOptionIds:[thickness[i]]})]));check(r,expected(unit,'2.500',2));assert.equal(r.lines[0].catalogUnitGross,'600.00');
  const joint=await preview(draft([configured(items.acrylic,2,'2.500',{lengthCm:'125.000',selectedOptionIds:[lighting,thickness[i],logo],discountPercent:5})],10));const oracle=expected(combined,'2.500',2,0n,5,10);check(joint,oracle);matrix.push({mm:[6,8,10][i],multiplier,appliedUnit:money(unit),gross:r.grossTotal,combinedUnit:money(combined),combinedOracle:oracle});
 }
 assert.equal(matrix[0].gross,'3000.00');assert.equal(matrix[1].gross,'4050.00');assert.equal(matrix[2].gross,'4500.00');assert.equal(businessState(),before);facts.matrix=matrix;facts.freshV41Version=1;facts.productionCommercialApproval='PENDING';
});
caseTest('stale versions retired items deleted options and unsupported configurations fail selection',async facts=>{
 const before=businessState();facts.rejections=[];
 const stale=configured(items.acrylic,1,'1.000',{lengthCm:'100.000'});stale.catalogVersion=0;facts.rejections.push(await reject(draft([stale]),['CATALOG_PRICE_CHANGED'],[409]));
 for(const value of [null,-1]){const line=configured(items.stale);line.catalogVersion=value;facts.rejections.push(await reject(draft([line])));}
 const old=configured(items.stale);sql(`UPDATE catalog_item SET gross_price=13.00,version=version+1 WHERE id='${items.stale.id}';`);facts.rejections.push(await reject(draft([old]),['CATALOG_PRICE_CHANGED'],[409]));items.stale.version=1;check(await preview(draft([configured(items.stale)])),expected(1300n,'1.000'));
 sql(`UPDATE catalog_item SET active=false,version=version+1 WHERE id='${items.stale.id}';`);items.stale.version=2;facts.rejections.push(await reject(draft([configured(items.stale)]),['CATALOG_ITEM_UNAVAILABLE'],[409]));
 const option=randomUUID();sql(`INSERT INTO catalog_option(id,catalog_item_id,position,label_ar,price_rule,price_value) VALUES('${option}','${items.count.id}',1,'Temporary option','UNIT_ADD',1.00);`);const optionLine=configured(items.count,1,'1.000',{selectedOptionIds:[option]});check(await preview(draft([optionLine])),expected(10100n,'1.000'));sql(`DELETE FROM catalog_option WHERE id='${option}';`);facts.rejections.push(await reject(draft([optionLine]),['OPTION_INVALID']));
 const mixed=draft([configured(items.count),{catalogItemId:items.count.id,catalogVersion:0,quantity:'1.000'}]);facts.rejections.push(await reject(mixed,['CONFIGURED_ORDER_INVALID']));const manual=draft([configured(items.count)]);manual.pricingMode='MANUAL';facts.rejections.push(await reject(manual,['CONFIGURED_ORDER_INVALID']));const override=configured(items.count);override.unitPriceGross='5.00';facts.rejections.push(await reject(draft([override]),['CONFIGURED_ORDER_INVALID']));
 assert.equal(businessState(),before);facts.allCatalogWritesDisposable=true;
});
caseTest('quantity unit line and order upper bounds reject oversize and nonpositive calculations',async facts=>{
 const before=businessState(),b=items.boundary.options;
 check(await preview(draft([configured(items.boundary,100,'100.000')])),expected(100000000n,'100.000',100));
 for(const line of [configured(items.boundary,101,'101.000'),configured(items.boundary,1,'1.000',{selectedOptionIds:[b.over]}),configured(items.boundary,1,'1.000',{selectedOptionIds:[b.negative]}),configured(items.boundary,1,'1.000',{selectedOptionIds:[b.zero]}),configured(items.count,1,'1.000',{manualUnitGross:'1000000.01'}),configured(items.count,1,'1.000',{manualUnitGross:'0.00'})])await reject(draft([line]),['PRICING_UNIT_INVALID','PRICING_LINE_INVALID']);
 await reject(draft([configured(items.boundary,100,'100.000'),configured(items.tiny)]),['PRICING_TOTAL_LIMIT']);
 await reject(draft([configured(items.area,1,'0.001',{lengthCm:'1.000',widthCm:'5.000',manualUnitGross:'0.01'})]),['PRICING_LINE_INVALID']);
 for(const value of ['-1.00','1.001','1','01.00',1,true])await reject(draft([configured(items.count,1,'1.000',{manualUnitGross:value})]));
 assert.equal(businessState(),before);Object.assign(facts,{maximumQuantity:'100000.000',maximumUnitGross:'1000000.00',maximumLineAndOrderGross:'100000000.00',boundaryAccepted:true,oversizedAndRoundedZeroGrossRejected:true});
});
caseTest('valid configured preview create and update retain measured and option snapshots with SQL totals',async facts=>{
 const examples=[draft([configured(items.acrylic,2,'2.500',{lengthCm:'125.000',selectedOptionIds:[thickness[1],logo,lighting]})],5),draft([configured(items.area,2,'5.000',{lengthCm:'125.000',widthCm:'200.000',selectedOptionIds:[items.area.options.item,items.area.options.add]})],10),draft([configured(items.linear,3,'1.000',{lengthCm:'33.333'})]),draft([configured(items.count,3,'3.000')])];facts.saved=[];
 for(const body of examples){const calculated=await preview(body),created=await observe(creation(body),{path:'/api/v1/orders',headers:{'Idempotency-Key':randomUUID()}});assert.equal(created.status,201,JSON.stringify(created.response));const id=created.response.id,saved=await detail(id);assert.deepEqual(project(saved.lines[0]),project(calculated.lines[0]));assert.equal(saved.grossTotal,calculated.grossTotal);assert.equal(saved.status,'PENDING_PAYMENT');
  const row=JSON.parse(sql(`SELECT row_to_json(t) FROM (SELECT gross_total::text,net_amount::text,vat_amount::text FROM sales_order WHERE id='${id}') t;`));assert.equal(row.gross_total,saved.grossTotal);assert.equal(cents(row.net_amount)+cents(row.vat_amount),cents(row.gross_total));
  const next=savedBody(body,saved);next.discountPercent=10;const update=await observe(creation(next),{method:'PUT',path:'/api/v1/orders/'+id,headers:{'If-Match':JSON.stringify(String(saved.version))}});assert.equal(update.status,200,JSON.stringify(update.response));const updated=await detail(id),expectedPreview=await preview({...next,orderId:id,orderVersion:updated.version});assert.deepEqual(project(updated.lines[0]),project(expectedPreview.lines[0]));assert.equal(updated.grossTotal,expectedPreview.grossTotal);
  const before=businessState(),bad=savedBody(body,updated);bad.items[0].quantity='99999.999';const rejected=await observe(creation(bad),{method:'PUT',path:'/api/v1/orders/'+id,headers:{'If-Match':JSON.stringify(String(updated.version))}});assert.equal(rejected.status,422);assert.equal(errorCode(rejected.response),'QUANTITY_MISMATCH');assert.equal(businessState(),before);facts.saved.push({id,gross:saved.grossTotal,updatedGross:updated.grossTotal,sql:row,count:saved.lines[0].itemCount,dimensions:[saved.lines[0].lengthCm,saved.lines[0].widthCm],labels:saved.lines[0].selectedOptionLabels});
 }
 facts.invalidUpdateDidNotMutateFinancialState=true;facts.allRecordsSynthetic=true;
});
caseTest('fractional counts must be rejected by preview create and update rather than saved as smaller integers',async facts=>{
 const variants=[{name:'count',item:items.count,count:1.9,quantity:'1.000',extra:{}},{name:'linear',item:items.linear,count:2.9,quantity:'2.500',extra:{lengthCm:'125.000'}},{name:'area',item:items.area,count:2.9,quantity:'5.000',extra:{lengthCm:'125.000',widthCm:'200.000'}}];facts.probes=[];const violations=[];
 async function probe(body,options,label,id=null){const p=await observe(body,options),result={...p,label};facts.probes.push(result);if(![400,422].includes(p.status)){let saved;if(p.status===201)saved=await detail(p.response.id);else if(id&&p.status===200)saved=await detail(id);if(saved){result.persisted={orderId:saved.id,count:saved.lines[0].itemCount,quantity:saved.lines[0].quantity,gross:saved.grossTotal};result.sql=JSON.parse(sql(`SELECT row_to_json(t) FROM (SELECT item_count,quantity::text,gross_after_discount::text FROM order_line WHERE order_id='${saved.id}') t;`));}violations.push({label,status:p.status,normalizedCount:saved?.lines[0]?.itemCount??p.response.lines?.[0]?.itemCount,persisted:result.persisted??null});}}
 for(const v of variants){const bad=draft([configured(v.item,v.count,v.quantity,v.extra)]),good=draft([configured(v.item,Math.trunc(v.count),v.quantity,v.extra)]);await probe(bad,{},'preview '+v.name);await probe(creation(bad),{path:'/api/v1/orders',headers:{'Idempotency-Key':randomUUID()}},'create '+v.name);const created=await observe(creation(good),{path:'/api/v1/orders',headers:{'Idempotency-Key':randomUUID()}});assert.equal(created.status,201);const saved=await detail(created.response.id);await probe(creation(savedBody(bad,saved)),{method:'PUT',path:'/api/v1/orders/'+saved.id,headers:{'If-Match':JSON.stringify(String(saved.version))}},'update '+v.name,saved.id);}
 facts.invalidAcceptances=violations;facts.allRecordsSynthetic=true;writeFileSync(join(root,'fractional-count-persistence.json'),JSON.stringify(facts,null,2)+'\n');assert.deepEqual(violations,[],'Fractional item counts cannot be accepted or persisted through any configured command');
});
caseTest('strict configured shape line limits unknown fields and unsupported combinations are rejected',async facts=>{
 const before=businessState();facts.probes=[];const violations=[];
 async function malformed(body,options={},label='invalid shape'){const p=await observe(body,options);facts.probes.push({...p,label});if(![400,422].includes(p.status))violations.push({label,status:p.status,code:errorCode(p.response)});}
 for(const [label,body] of [['zero lines',draft([])],['101 lines',draft(Array.from({length:101},()=>configured(items.tiny)))],['null line preview',draft([null])],['unknown lengthM',draft([configured(items.count,1,'1.000',{lengthM:'1.000'})])],['unknown config unit',draft([configured(items.count,1,'1.000',{unit:'المتر المربع'})])],['option list scalar',draft([configured(items.count,1,'1.000',{selectedOptionIds:logo})])],['submitted total',{...draft([configured(items.count)]),grossTotal:'1.00'}]])await malformed(body,{},label);
 await malformed(creation(draft([null])),{path:'/api/v1/orders',headers:{'Idempotency-Key':randomUUID()}},'null line create');
 const id=sql('SELECT id FROM sales_order ORDER BY created_at,id LIMIT 1;');assert.match(id,/^[a-f0-9-]{36}$/);const saved=await detail(id);
 await malformed(creation(draft([null])),{method:'PUT',path:'/api/v1/orders/'+id,headers:{'If-Match':JSON.stringify(String(saved.version))}},'null line update');
 const line=configured(items.area,2,'5.000',{lengthCm:'125.000',widthCm:'200.000',discountPercent:5,manualUnitGross:'1.00'});await reject(draft([line]),['MANUAL_DISCOUNT_INVALID']);
 assert.equal(businessState(),before);facts.noRejectedTransactionOrSequenceMutation=true;facts.malformedInputViolations=violations;assert.deepEqual(violations,[],'Invalid and unsupported request shapes must receive input errors rather than a server failure');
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
 record.ownedResourcesRemoved=stopped&&cleanupErrors.length===0;record.cleanupErrors=cleanupErrors;record.containerStatesBeforeRemoval=finalStates;writeFileSync(join(root,'configured-input-samples.json'),JSON.stringify(samples,null,2)+'\n');
 if(existing){const now=snapshot();record.existingResourcesUnchanged=JSON.stringify(existing)===JSON.stringify(now);writeFileSync(join(root,'existing-after.json'),JSON.stringify(now,null,2));}else record.existingResourcesUnchanged=false;
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===12&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
