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
const root=resolve(process.env.ROWAD_PAYMENT_COMMANDS_ROOT??'');
const runId=process.env.ROWAD_PAYMENT_COMMANDS_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/payment-commands',runId));
assert.equal(readFileSync(join(root,'ROWAD_PAYMENT_COMMANDS.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s57-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:57,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:true,fixtureStorageBudget:{hostReserveBytes:1073741824,backupForecastBytes:1073741824,productionDefaultsUnchanged:true},syntheticArtworkOnly:true};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress;
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s57_${runId.slice(0,12)}_manager`,other:`s57_${runId.slice(0,12)}_manager_b`,employee:`s57_${runId.slice(0,12)}_employee`};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'payment-commands-57','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=payment-commands-57`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);return ids.map(id=>{const o=inspect('container',id);return {id:o.Id,name:o.Name,image:o.Image,status:o.State.Status,running:o.State.Running,mounts:o.Mounts.map(m=>({type:m.Type,source:m.Source,destination:m.Destination})),ports:o.HostConfig.PortBindings};}).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_PAYMENT_COMMANDS.marker']),runId);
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
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_PAYMENT_COMMANDS.marker'],runId+'\n');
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


let manager,employee,anonymous;const clients={},samples=[],orders={},checks=[];
const category='00000000-0000-4000-8000-000000000001',match=d=>({'If-Match':JSON.stringify(String(d.version))});let item;
const cents=s=>BigInt(String(s).replace('.','')),money=n=>`${n/100n}.${String(n%100n).padStart(2,'0')}`,round=(n,d)=>(n+d/2n)/d;
async function observe(c,method,path,data,headers={},raw){
 const r=await fetch(c,method,path,{...(raw===undefined?{data}:{raw}),headers:{...(method==='GET'?{}:{'X-CSRF-TOKEN':await token(c)}),...headers}});
 const value={method,path,status:r.status(),response:r.status()===204?null:await r.json(),...(data===undefined?{}:{request:data}),...(raw===undefined?{}:{rawRequest:raw})};samples.push(value);return value;
}
async function get(c,path){const r=await observe(c,'GET',path);assert.equal(r.status,200,JSON.stringify(r));return r.response;}
function ledger(id){assert.match(id,/^[a-f0-9-]{36}$/);return JSON.parse(sql(`SELECT json_build_object('order',(SELECT to_jsonb(o) FROM sales_order o WHERE id='${id}'),'payments',coalesce((SELECT json_agg(p ORDER BY paid_at,id) FROM order_payment p WHERE order_id='${id}'),'[]'::json),'receipts',coalesce((SELECT json_agg(json_build_object('id',id,'payment_id',payment_id,'order_id',order_id,'number',number,'number_value',number_value,'snapshot_html_sha256',encode(sha256(convert_to(snapshot_html,'UTF8')),'hex'),'snapshot_json',snapshot_json) ORDER BY number_value) FROM receipt WHERE order_id='${id}'),'[]'::json),'refunds',coalesce((SELECT json_agg(r ORDER BY id) FROM order_refund r WHERE order_id='${id}'),'[]'::json),'paidEvents',(SELECT count(*) FROM domain_event WHERE entity_id='${id}' AND event_type='ORDER_PAID'));`));}
async function state(order,paid='0.00',expectedStatus='PENDING_PAYMENT',count=0,label='read'){
 const d=await get(employee,`/api/v1/orders/${order.id}`),l=ledger(order.id),remaining=money(cents(order.gross)-cents(paid));
 assert.equal(d.number,order.number);assert.equal(d.id,order.id);assert.equal(d.grossTotal,order.gross);assert.equal(d.paidTotal,paid);assert.equal(d.remainingBalance,remaining);assert.equal(d.status,expectedStatus);assert.equal(d.payments.length,count);assert.equal(l.order.number_value,Number(order.number));assert.equal(l.order.status,expectedStatus);assert.equal(l.payments.length,count);assert.equal(l.receipts.length,count);assert.equal(money(l.payments.reduce((n,p)=>n+cents(Number(p.gross_amount).toFixed(2)),0n)),paid);
 assert.equal(l.paidEvents,['PAID','REFUNDED'].includes(expectedStatus)?1:0);
 for(const p of l.payments){assert.equal(l.receipts.filter(r=>r.payment_id===p.id).length,1);assert.equal(p.confirmed_by,identityIds.manager);assert.equal(cents(Number(p.net_amount).toFixed(2))+cents(Number(p.vat_amount).toFixed(2)),cents(Number(p.gross_amount).toFixed(2)));}
 if(expectedStatus==='REFUNDED'){assert.equal(l.refunds.length,1);assert.equal(Number(l.refunds[0].gross_amount).toFixed(2),order.gross);assert.ok(l.payments.some(p=>p.id===l.refunds[0].payment_id));assert.equal(d.refund.grossAmount,order.gross);}else assert.equal(l.refunds.length,0);
 const facts={label,orderId:order.id,number:order.number,expectedStatus,expectedPaid:paid,expectedRemaining:remaining,paymentCount:count,detail:d,ledger:l};checks.push(facts);writeFileSync(join(root,'payment-state-checks.json'),JSON.stringify(checks,null,2)+'\n');return facts;
}
async function create(key,gross='115.00'){
 const body={customerName:'عميل اصطناعي لاختبار الدفعات',customerPhone:'0512345678',billingType:'CUSTOMER',pricingMode:'MANUAL',discountPercent:0,items:[{catalogItemId:item.id,catalogVersion:item.version,quantity:'1.000',unitPriceGross:gross}]};
 const r=await observe(employee,'POST','/api/v1/orders',body,{'Idempotency-Key':randomUUID()});assert.equal(r.status,201,JSON.stringify(r));const d=await get(employee,`/api/v1/orders/${r.response.id}`);const order={key,id:d.id,number:d.number,gross,net:d.netAmount,vat:d.vatAmount,payments:[]};orders[key]=order;await state(order);return order;
}
async function pay(order,amount,key=randomUUID()){
 const old=order.payments.reduce((n,p)=>n+cents(p.grossAmount),0n),received=amount===undefined?cents(order.gross)-old:cents(amount),full=old+received===cents(order.gross),netPaid=order.payments.reduce((n,p)=>n+cents(p.netAmount),0n),newNet=full?cents(order.net):round((old+received)*cents(order.net),cents(order.gross)),net=newNet-netPaid;
 const r=await observe(manager,'POST',`/api/v1/orders/${order.id}/payment`,amount===undefined?undefined:{amount},{'Idempotency-Key':key});assert.equal(r.status,200,JSON.stringify(r));const p=r.response;assert.equal(p.orderId,order.id);assert.equal(p.confirmedBy,identityIds.manager);assert.equal(p.grossAmount,money(received));assert.equal(p.netAmount,money(net));assert.equal(p.vatAmount,money(received-net));assert.equal(p.totalPaid,money(old+received));assert.equal(p.remainingBalance,money(cents(order.gross)-old-received));assert.equal(p.orderStatus,full?'PAID':'PARTIALLY_PAID');assert.ok(!order.payments.some(x=>x.id===p.id||x.receiptId===p.receiptId));assert.equal(p.orderVersion,order.payments.length+1);order.payments.push(p);await state(order,p.totalPaid,p.orderStatus,order.payments.length,amount===undefined?'omitted-body payment':`explicit payment ${amount}`);return {request:amount===undefined?undefined:{amount},key,response:p};
}
async function rejected(order,data,expectedCode,raw){
 const before=await state(order,money(order.payments.reduce((n,p)=>n+cents(p.grossAmount),0n)),order.status??(order.payments.length?(order.payments.reduce((n,p)=>n+cents(p.grossAmount),0n)===cents(order.gross)?'PAID':'PARTIALLY_PAID'):'PENDING_PAYMENT'),order.payments.length,'before invalid command');
 const r=await observe(manager,'POST',`/api/v1/orders/${order.id}/payment`,data,{'Idempotency-Key':randomUUID()},raw);
 // Capture the actual state even when a malformed request is wrongly accepted.
 const detail=await get(employee,`/api/v1/orders/${order.id}`),after=ledger(order.id);r.businessUnchanged=JSON.stringify(before.ledger)===JSON.stringify(after);r.observedDetail=detail;r.ledgerAfter=after;
 assert.ok([400,422,409].includes(r.status),JSON.stringify(r));if(expectedCode)assert.equal(r.response.error?.code??r.response.code,expectedCode,JSON.stringify(r));assert.equal(r.businessUnchanged,true,'Rejected command must preserve financial rows and order number');assert.equal(detail.number,order.number);assert.equal(detail.paidTotal,before.expectedPaid);assert.equal(detail.remainingBalance,before.expectedRemaining);assert.equal(detail.status,before.expectedStatus);checks.push({...before,label:'after rejected command',detail,ledger:after});writeFileSync(join(root,'payment-state-checks.json'),JSON.stringify(checks,null,2)+'\n');return r;
}
caseTest('fresh production PostgreSQL baseline permits two protected managers and real cashier API',async facts=>{
 manager=await api();employee=await api();anonymous=await api();await login(manager);await login(employee,accounts.employee);
 sql(`INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${identityIds.manager}',id FROM app_role WHERE code='CASHIER';`);await login(manager);
 const made=await observe(manager,'POST','/api/v1/admin/catalog/items',{nameAr:'صنف اصطناعي لتأهيل الدفعات',categoryId:category,kind:'PRODUCT',unit:'القطعة',grossPrice:'115.00',active:true});assert.equal(made.status,201,JSON.stringify(made));item=made.response;
 const company=await get(manager,'/api/v1/admin/company'),settings=await observe(manager,'PUT','/api/v1/admin/company',{legalName:'شركة اصطناعية لاختبارات الدفعات',commercialRegistration:'1010101010',vatRegistration:'310000000000003',address:'عنوان اصطناعي في الرياض للاختبار فقط',phone:'0511111111',email:'payment57@example.invalid',website:'https://payment57.example.invalid'},match(company));assert.equal(settings.status,200,JSON.stringify(settings));
 const current=await get(manager,'/api/v1/admin/company'),png=readFileSync(join(root,'synthetic-art/a.png')),r=await fetch(manager,'POST','/api/v1/admin/brand-assets?variant=FULL_COLOR&filename=payment-fixture.png',{raw:png,headers:{'X-CSRF-TOKEN':await token(manager),'Content-Type':'image/png',...match(current)}});status(r,201);facts.migrations=46;facts.managers=2;facts.productionUsersProvisioned=false;
});
caseTest('direct explicit full payment retains the original order number and full allocation',async facts=>{const o=await create('direct-full');facts.payment=await pay(o,'115.00');});
caseTest('omitted-body compatibility pays a fresh order in full',async facts=>{const o=await create('omitted-fresh');facts.payment=await pay(o);});
caseTest('omitted-body compatibility pays only the outstanding installment balance',async facts=>{const o=await create('omitted-remaining');facts.first=await pay(o,'30.00');facts.final=await pay(o);assert.equal(facts.final.response.grossAmount,'85.00');});
caseTest('small initial and several positive installments preserve balances after every command',async facts=>{const o=await create('several');for(const a of ['0.01','0.02','0.97','40.00','74.00'])await pay(o,a);facts.payments=o.payments;});
caseTest('cent rounding allocates cumulative net once and the last cent closes exact totals',async facts=>{const o=await create('rounding','0.04');for(let i=0;i<4;i++)await pay(o,'0.01');assert.deepEqual(o.payments.map(p=>p.netAmount),['0.01','0.01','0.00','0.01']);assert.deepEqual(o.payments.map(p=>p.vatAmount),['0.00','0.00','0.01','0.00']);facts.payments=o.payments;});
caseTest('empty amount objects and null amount fields are rejected without recording payment',async facts=>{const o=await create('empty-amount');facts.results=[];for(const body of [{},{amount:null}])facts.results.push(await rejected(o,body,'PAYMENT_AMOUNT_REQUIRED'));});
caseTest('zero negative and excessive canonical amounts cannot collect money',async facts=>{const o=await create('nonpositive');facts.results=[];for(const a of ['0.00','-0.00','-0.01','115.01','999999999999999999999999999999999999999999.00'])facts.results.push(await rejected(o,{amount:a},a.startsWith('-')&&a!=='-0.00'?'INVALID_MONEY':'PAYMENT_AMOUNT_EXCEEDS_BALANCE'));});
caseTest('malformed and over-precision money strings are rejected without rounding',async facts=>{const o=await create('malformed-strings');facts.results=[];for(const a of ['','1','1.0','1.001','0.009','01.00','+1.00',' 1.00','1.00 ','1,00','1e2','NaN','Infinity'])facts.results.push(await rejected(o,{amount:a},'INVALID_MONEY'));});
caseTest('malformed JSON shapes syntax booleans and numeric money are rejected',async facts=>{
 facts.results=[];const probes=[{amount:true},{amount:[]},{amount:{}},[],{amount:'1.00',unexpected:true},'{"amount":','{"amount":1.25}','{"amount":1.00}'];facts.defects=[];
 for(let i=0;i<probes.length;i++){const o=await create(`json-type-${i}`),probe=probes[i];try{facts.results.push(await rejected(o,typeof probe==='string'?undefined:probe,undefined,typeof probe==='string'?probe:undefined));}catch(e){facts.defects.push({probe,diagnostic:e.message,orderId:o.id});}}
 assert.equal(facts.defects.length,0,JSON.stringify(facts.defects));
});
caseTest('excessive and zero amounts are measured against the remaining partial balance',async facts=>{const o=await create('partial-invalid');await pay(o,'1.00');facts.results=[];for(const a of ['114.01','115.00','0.00'])facts.results.push(await rejected(o,{amount:a},'PAYMENT_AMOUNT_EXCEEDS_BALANCE'));await pay(o);});
caseTest('paid and installment-refunded orders retain four-state balances and reject further payment',async facts=>{const o=await create('refunded');await pay(o,'1.00');await pay(o,'30.00');await pay(o);await rejected(o,undefined,'PAYMENT_ORDER_STATE');const r=await observe(manager,'POST',`/api/v1/orders/${o.id}/refund`,{note:'استرداد اصطناعي لاختبار الدفعات'},{'Idempotency-Key':randomUUID()});assert.equal(r.status,200,JSON.stringify(r));assert.equal(r.response.grossAmount,'115.00');assert.equal(r.response.netAmount,o.net);assert.equal(r.response.vatAmount,o.vat);o.status='REFUNDED';await state(o,'115.00','REFUNDED',3,'full refund');await rejected(o,{amount:'0.01'},'PAYMENT_ORDER_STATE');await rejected(o,undefined,'PAYMENT_ORDER_STATE');facts.refund=r.response;facts.collectedAmountIsHistorical='115.00';facts.remainingAfterRefund='0.00';});
caseTest('keyed payment replay is immutable and conflicting amounts cannot duplicate receipts',async facts=>{const o=await create('replay'),first=await pay(o,'1.00');await pay(o,'14.00');const before=await state(o,'15.00','PARTIALLY_PAID',2),r=await observe(manager,'POST',`/api/v1/orders/${o.id}/payment`,first.request,{'Idempotency-Key':first.key});assert.equal(r.status,200,JSON.stringify(r));assert.deepEqual(r.response,first.response);assert.deepEqual(ledger(o.id),before.ledger);await state(o,'15.00','PARTIALLY_PAID',2,'historical command replay current detail');const conflict=await observe(manager,'POST',`/api/v1/orders/${o.id}/payment`,{amount:'2.00'},{'Idempotency-Key':first.key});assert.equal(conflict.status,409,JSON.stringify(conflict));assert.deepEqual(ledger(o.id),before.ledger);await state(o,'15.00','PARTIALLY_PAID',2,'key conflict');await pay(o);facts.originalResponse=r.response;facts.currentCollectedAtReplay='15.00';facts.reusedKeyDifferentAmount=conflict;});
caseTest('final payment receipt refund and order-number ledgers reconcile with source allocation',async facts=>{
 const rows=JSON.parse(sql("SELECT json_build_object('orders',(SELECT count(*) FROM sales_order),'uniqueNumbers',(SELECT count(DISTINCT number_value) FROM sales_order),'payments',(SELECT count(*) FROM order_payment),'receipts',(SELECT count(*) FROM receipt),'orphanPayments',(SELECT count(*) FROM order_payment p LEFT JOIN receipt r ON r.payment_id=p.id WHERE r.id IS NULL),'duplicateReceipts',(SELECT count(*) FROM (SELECT payment_id FROM receipt GROUP BY payment_id HAVING count(*)<>1) x),'refunds',(SELECT count(*) FROM order_refund));"));assert.equal(rows.orders,Object.keys(orders).length);assert.equal(rows.orders,rows.uniqueNumbers);assert.equal(rows.payments,rows.receipts);assert.equal(rows.orphanPayments,0);assert.equal(rows.duplicateReceipts,0);facts.ledger=rows;facts.allFourStatesObserved=[...new Set(checks.map(c=>c.expectedStatus))].sort();assert.deepEqual(facts.allFourStatesObserved,['PAID','PARTIALLY_PAID','PENDING_PAYMENT','REFUNDED']);facts.taxStylePreviewFiscalStatus='Neither cleared nor reported';writeFileSync(join(root,'payment-orders.json'),JSON.stringify(Object.values(orders),null,2)+'\n');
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
 record.ownedResourcesRemoved=stopped&&cleanupErrors.length===0;record.cleanupErrors=cleanupErrors;record.containerStatesBeforeRemoval=finalStates;writeFileSync(join(root,'payment-command-samples.json'),JSON.stringify(samples,null,2)+'\n');
 if(existing){const now=snapshot();record.existingResourcesUnchanged=JSON.stringify(existing)===JSON.stringify(now);writeFileSync(join(root,'existing-after.json'),JSON.stringify(now,null,2));}else record.existingResourcesUnchanged=false;
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===14&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
