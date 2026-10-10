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
const root=resolve(process.env.ROWAD_TRUSTED_PROXY_ROOT??'');
const runId=process.env.ROWAD_TRUSTED_PROXY_RUN_ID;
assert.match(runId??'',/^[a-f0-9]{32}$/);
assert.equal(root,resolve('C:/RowadBuildCache/disposable/trusted-proxy',runId));
assert.equal(readFileSync(join(root,'ROWAD_TRUSTED_PROXY.marker'),'utf8').trim(),runId);
const parse=p=>JSON.parse(readFileSync(p,'utf8').replace(/^\uFEFF/,''));
const input=parse(join(root,'fixture-inputs.json'));
const expectedMigrationVersion=String(input.expectedMigrationVersion);
assert.match(expectedMigrationVersion,/^[1-9][0-9]*$/);
assert.equal(input.root,root);assert.equal(input.runId,runId);
const sha=b=>createHash('sha256').update(b).digest('hex');

const label='com.rowad.test.run',scope='com.rowad.test.scope';
const prefix=`rowad-s46-${runId.slice(0,12)}`;
const resources=[],commands=[],requests=[],cases=[],sensitive=new Set();
const record={instruction:46,runId,result:'RUNNING',productionTouched:false,installedProxy:'NOT RUN',configurationAdapted:false};
let db,app,web,browser,origin,hostileHttps,hostileHttp,hostileOrigin,insecureOrigin,existing;
let stopped=false,probeContainer,applicationNetwork,clientAddress;
const maintenanceKey=randomBytes(32).toString("hex");sensitive.add(maintenanceKey);
const accounts={manager:`s46_${runId.slice(0,12)}_manager`,other:`s46_${runId.slice(0,12)}_manager_b`,employee:`s46_${runId.slice(0,12)}_employee`};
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
 assert.equal(labels?.[label],expectedRun,'Owned run label');assert.equal(labels?.[scope],'trusted-proxy-46','Owned scope label');
 if(kind==='container'||kind==='network')assert.equal(o.Id,id,'Exact Docker resource identity');else assert.equal(o.Name,id,'Exact named volume identity');
 return o;
}
function remember(kind,id){resources.push({kind,id});assertOwned(kind,id);save();return id;}
const labels=['--label',`${label}=${runId}`,'--label',`${scope}=trusted-proxy-46`];
function container(name,args){return remember('container',docker(name,['create','--pull=never','--platform','linux/amd64','--name',`${prefix}-${name}`,...labels,...args]));}
function start(id){assertOwned('container',id);docker('start-owned-container',['start',id]);}
function snapshot(){const ids=docker('existing-container-list',['ps','-aq']).split(/\r?\n/).filter(Boolean);return ids.map(id=>{const o=inspect('container',id);return {id:o.Id,name:o.Name,image:o.Image,status:o.State.Status,running:o.State.Running,mounts:o.Mounts.map(m=>({type:m.Type,source:m.Source,destination:m.Destination})),ports:o.HostConfig.PortBindings};}).sort((a,b)=>a.id.localeCompare(b.id));}
function sql(query){
 const o=assertOwned('container',db);assert.equal(o.Image,input.postgresImage);
 assert.equal(o.HostConfig.PortBindings&&Object.keys(o.HostConfig.PortBindings).length||0,0,'Database ports unpublished');
 assert.equal(docker('physical-database-identity',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],"SHOW data_directory;"),'/var/lib/postgresql/data');
 assert.equal(docker('database-marker',['exec',db,'cat','/var/lib/postgresql/data/ROWAD_TRUSTED_PROXY.marker']),runId);
 return docker('owned-database-query',['exec','-i',db,'psql','-X','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','rowad'],query);
}
function fingerprint(){return sql("SELECT md5(coalesce(string_agg(id::text||password_hash||auth_version::text||active::text,',' ORDER BY id),'')) FROM app_user; SELECT count(*) FROM sales_order; SELECT count(*) FROM production_task; SELECT count(*) FROM order_payment; SELECT count(*) FROM order_refund; SELECT count(*) FROM complaint; SELECT count(*) FROM user_dashboard_preference; SELECT md5(row_to_json(m)::text) FROM maintenance_state m;");}
async function api(){
 const agent=new Agent({keepAlive:true,maxSockets:1,rejectUnauthorized:false});const jar=new Map();
 return {dispose:async()=>agent.destroy(),fetch:async(url,options={})=>{
  const body=options.data===undefined?undefined:JSON.stringify(options.data);
  const headers={...(jar.size?{Cookie:[...jar].map(([k,v])=>`${k}=${v}`).join('; ')}:{}),...(body?{'Content-Type':'application/json','Content-Length':Buffer.byteLength(body)}:{}),...options.headers};
  return await new Promise((done,reject)=>{const req=httpsRequest(url,{method:options.method??'GET',agent,headers},res=>{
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
 docker('write-database-marker',['exec','-i',db,'sh','-c','cat > /var/lib/postgresql/data/ROWAD_TRUSTED_PROXY.marker'],runId+'\n');
 const migrate=randomBytes(32).toString('hex'),runtime=randomBytes(32).toString('hex');sensitive.add(migrate);sensitive.add(runtime);
 sql(`CREATE ROLE rowad_migrator LOGIN PASSWORD '${migrate}'; CREATE ROLE rowad_runtime LOGIN PASSWORD '${runtime}'; ALTER SCHEMA public OWNER TO rowad_migrator; GRANT CONNECT ON DATABASE rowad TO rowad_migrator,rowad_runtime;`);
 const appEnv=join(root,'private-secrets/app.env');writeFileSync(appEnv,`SPRING_PROFILES_ACTIVE=prod\nSERVER_FORWARD_HEADERS_STRATEGY=framework\nROWAD_DB_URL=jdbc:postgresql://db:5432/rowad\nROWAD_DB_MIGRATION_USER=rowad_migrator\nROWAD_DB_MIGRATION_PASSWORD=${migrate}\nROWAD_DB_RUNTIME_USER=rowad_runtime\nROWAD_DB_RUNTIME_PASSWORD=${runtime}\nSERVER_SERVLET_SESSION_COOKIE_SECURE=true\nROWAD_LOG_DIR=/var/log/rowad\nROWAD_MAINTENANCE_CONTROL_TOKEN=${maintenanceKey}\n`);
 const uploads=join(root,'storage/uploads'),reports=join(root,'storage/reports-temp'),logs=join(root,'storage/logs');mkdirSync(join(uploads,'multipart-temp'),{recursive:true});mkdirSync(reports,{recursive:true});mkdirSync(logs,{recursive:true});
 app=container('app',['--network',database,'--user','10001:10001','--read-only','--memory','1792m','--pids-limit','256','--cap-drop','ALL','--security-opt','no-new-privileges:true','--env-file',appEnv,'--tmpfs','/tmp:rw,nosuid,nodev,size=256m,uid=10001,gid=10001','--mount',`type=bind,src=${uploads},dst=/var/lib/rowad/uploads`,'--mount',`type=bind,src=${reports},dst=/var/lib/rowad/reports-temp`,'--mount',`type=bind,src=${logs},dst=/var/log/rowad`,input.images.find(x=>x.name==='app').id]);
 assertOwned('container',app);docker('attach-private-application-network',['network','connect','--alias','app',application,app]);start(app);
 let migrated=false;for(let n=0;n<120;n++){const count=sql("SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name='complaint';");if(count==='1'){const h=sql("SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL;");if(h===expectedMigrationVersion){migrated=true;break;}}await new Promise(r=>setTimeout(r,1000));}assert.ok(migrated,'Complete current migration chain migration chain');
 assert.equal(sql('SELECT count(*) FROM app_user;'),'0','No development identities on fresh production profile');
 let seed='BEGIN;';for(const [kind,id] of Object.entries(identityIds)){const name=accounts[kind];seed+=`INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES('${id}','${name}','${name}','Ù…Ø¹Ø²ÙˆÙ„ ${kind}','${passwordHash}',false); INSERT INTO user_role(id,user_id,role_id) SELECT '${randomUUID()}','${id}',id FROM app_role WHERE code='${kind==='employee'?'EMPLOYEE':'SYSTEM_MANAGER'}';`; }seed+='COMMIT;';sql(seed);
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
 const probeEnv=join(root,'private-secrets/probe.env');writeFileSync(probeEnv,`ROWAD_MAINTENANCE_CONTROL_TOKEN=${maintenanceKey}\n`);
 probeContainer=container('private-probe',['--network',application,'--user','10001:10001','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges:true','--env-file',probeEnv,'--entrypoint','sleep',input.images.find(x=>x.name==='app').id,'3600']);start(probeContainer);
 record.initialFingerprint=fingerprint();record.trustedProxyConfiguration='empty default';save();
},{timeout:300000});

caseTest('independent socket peer equals persisted login-throttle IP metadata',async facts=>{
 resetThrottle();const c=await api();try{status(await badLogin(c,'s46_baseline'),401);const peer=socketPeer(),rows=throttle();Object.assign(facts,{peer,expectedIpHash:sha(peer.toLowerCase()),rows});assert.equal(rows.length,2);assert.deepEqual(rows.filter(r=>r.scope==='IP').map(r=>r.subject_hash),[sha(peer.toLowerCase())]);assert.equal(rows.find(r=>r.scope==='IP').failure_count,1);}finally{await c.dispose();}
});
caseTest('Nginx overwrites spoofed X-Real-IP and X-Forwarded headers',async facts=>{
 resetThrottle();const c=await api();try{const attempts=[{'X-Real-IP':'198.51.100.41','X-Forwarded-For':'198.51.100.42'}, {'X-Real-IP':'127.0.0.1','X-Forwarded-For':'127.0.0.1, 198.51.100.43','X-Forwarded-Host':'localhost','X-Forwarded-Proto':'http','X-Forwarded-Port':'80'}, {'X-Real-IP':'::1','X-Forwarded-For':'::1'}];for(let n=0;n<attempts.length;n++)status(await badLogin(c,`s46_xheaders_${n}`,attempts[n]),401);const peer=socketPeer(),rows=throttle();Object.assign(facts,{peer,headersTested:attempts,rows});assert.deepEqual(rows.filter(r=>r.scope==='IP').map(r=>[r.subject_hash,r.failure_count]),[[sha(peer.toLowerCase()),3]]);}finally{await c.dispose();}
});
caseTest('standard Forwarded cannot falsify persistent client-IP metadata',async facts=>{
 resetThrottle();const c=await api();try{const supplied='198.51.100.77';const response=await badLogin(c,'s46_forwarded_metadata',{Forwarded:`for=${supplied};proto=https`});const peer=socketPeer(),rows=throttle();Object.assign(facts,{actualStatus:response.status(),peer,supplied,expectedIpHash:sha(peer.toLowerCase()),spoofIpHash:sha(supplied),rows});status(response,401);assert.deepEqual(rows.filter(r=>r.scope==='IP').map(r=>r.subject_hash),[sha(peer.toLowerCase())],'Persisted IP must describe actual client rather than attacker Forwarded');}finally{await c.dispose();}
});
caseTest('quoted IPv6 and Forwarded chains cannot falsify client-IP metadata',async facts=>{
 resetThrottle();const c=await api();try{const inputs=['for="[2001:db8::46]:443";proto=https','for=198.51.100.46, for=127.0.0.1'];const responses=[];for(let n=0;n<inputs.length;n++)responses.push((await badLogin(c,`s46_chain_${n}`,{Forwarded:inputs[n]})).status());const peer=socketPeer(),rows=throttle();Object.assign(facts,{inputs,responses,peer,rows});assert.deepEqual(responses,[401,401]);assert.deepEqual(rows.filter(r=>r.scope==='IP').map(r=>[r.subject_hash,r.failure_count]),[[sha(peer.toLowerCase()),2]]);}finally{await c.dispose();}
});
caseTest('actual client-IP limit blocks the thirty-first distinct username',async facts=>{
 resetThrottle();const c=await api();try{const statuses=[];for(let n=0;n<31;n++)statuses.push((await badLogin(c,`s46_ip_${n}`)).status());const peer=socketPeer(),rows=throttle();Object.assign(facts,{peer,statuses,rows});assert.deepEqual(statuses,[...Array(30).fill(401),429]);const ip=rows.find(r=>r.scope==='IP');assert.equal(ip.subject_hash,sha(peer.toLowerCase()));assert.equal(ip.failure_count,30);assert.equal(ip.blocked,true);}finally{await c.dispose();}
});
caseTest('rotating Forwarded addresses cannot bypass the independent client-IP limit',async facts=>{
 resetThrottle();const c=await api();try{const statuses=[];for(let n=0;n<31;n++)statuses.push((await badLogin(c,`s46_rotate_${n}`,{Forwarded:`for=198.51.100.${n+1}`})).status());const peer=socketPeer(),rows=throttle();Object.assign(facts,{peer,statuses,rows,ipBuckets:rows.filter(r=>r.scope==='IP').length});assert.deepEqual(statuses,[...Array(30).fill(401),429],'Thirty-first attempt from one actual client must be limited');assert.equal(rows.filter(r=>r.scope==='IP').length,1);}finally{await c.dispose();}
});
caseTest('username limit still blocks after five attempts despite spoofed address rotation',async facts=>{
 resetThrottle();const c=await api();try{const statuses=[];for(let n=0;n<6;n++)statuses.push((await badLogin(c,accounts.manager,{Forwarded:`for=203.0.113.${n+1}`})).status());Object.assign(facts,{statuses,rows:throttle(),validExistingManagerUsername:true});assert.deepEqual(statuses,[401,401,401,401,401,429]);}finally{await c.dispose();}
});
caseTest('production proxy hides maintenance reads and every mutation despite loopback spoof and valid key',async facts=>{
 const c=await api();try{const prior=fingerprint(),observations=[];for(const spoof of loopbackSpoofs)for(const [method,path,data] of [['GET','/internal/maintenance'],['GET','/internal/maintenance/summary'],['POST','/internal/maintenance/prepare',{ownerId:'s46-isolated'}],['POST','/internal/maintenance/quiesce',{token:randomUUID()}],['POST','/internal/maintenance/heartbeat',{token:randomUUID()}],['POST','/internal/maintenance/phase',{token:randomUUID(),phase:'BACKUP'}],['POST','/internal/maintenance/release',{token:randomUUID(),confirmedNoBackupReader:true}],['POST','/internal/maintenance/recover',{confirmedNoBackupReader:true,reason:'isolated-test'}]]){const r=await fetch(c,method,path,{headers:{...spoof,'X-Rowad-Maintenance-Key':maintenanceKey},data});observations.push({method,path,status:r.status()});}Object.assign(facts,{observations,syntheticValidKey:true,unchanged:fingerprint()===prior});assert.ok(observations.every(r=>r.status===404));assert.equal(fingerprint(),prior);}finally{await c.dispose();}
});
caseTest('private-network direct requests cannot expand loopback-only maintenance access',async facts=>{
 const prior=fingerprint(),observations=[];for(const spoof of [{},...loopbackSpoofs])for(const [method,path,data] of [['GET','/internal/maintenance'],['GET','/internal/maintenance/summary'],['POST','/internal/maintenance/prepare',{ownerId:'s46-isolated'}]]){const code=curlProbe(probeContainer,'http://app:8080',path,{method,data,headers:{...spoof,'X-Rowad-Maintenance-Key':maintenanceKey}});observations.push({method,path,status:code,spoof});}Object.assign(facts,{observations,syntheticValidKey:true,unchanged:fingerprint()===prior});assert.ok(observations.every(r=>r.status===403));assert.equal(fingerprint(),prior);
});
caseTest('true app-container loopback requires the maintenance key and remains read-only in this test',async facts=>{
 const prior=fingerprint(),observations=[];for(const path of ['/internal/maintenance','/internal/maintenance/summary'])for(const key of [undefined,'Incorrect-Synthetic-Maintenance-Key-Only',maintenanceKey]){const actual=curlProbe(app,'http://127.0.0.1:8080',path,{headers:key?{'X-Rowad-Maintenance-Key':key}:{}});observations.push({path,keyKind:key===maintenanceKey?'valid':key?'wrong':'missing',status:actual});}Object.assign(facts,{observations,unchanged:fingerprint()===prior});assert.deepEqual(observations.map(r=>r.status),[403,403,200,403,403,200]);assert.equal(fingerprint(),prior);
});
caseTest('explicit isolated Nginx trusted-peer configuration preserves the actual client address',async facts=>{
 resetThrottle();const old=assertOwned('container',app),net=assertOwned('network',applicationNetwork),webState=assertOwned('container',web);const oldAddress=old.NetworkSettings.Networks[net.Name].IPAddress,proxyAddress=webState.NetworkSettings.Networks[net.Name].IPAddress;
 const args=commands.find(e=>e.name==='app').command;const originalArgs=args.slice(args.indexOf('--network'));
 docker('stop-owned-default-app',['stop','--time','20',app]);const logs=docker('owned-container-log',['logs',app]);noSecrets(logs);writeFileSync(join(root,'default-app-before-trusted-restart.log'),logs+'\n');const final=assertOwned('container',app);record.defaultAppBeforeRemoval={id:final.Id,exitCode:final.State.ExitCode,status:final.State.Status};docker('remove-owned-default-app',['rm',app]);resources.find(r=>r.kind==='container'&&r.id===app).removed=true;
 const envPath=join(root,'private-secrets/app.env');writeFileSync(envPath,readFileSync(envPath,'utf8')+`ROWAD_TRUSTED_PROXY_ADDRESSES=${proxyAddress}\n`);
 app=container('trusted-app',originalArgs);assertOwned('container',app);docker('attach-trusted-app-at-same-private-address',['network','connect','--ip',oldAddress,'--alias','app',applicationNetwork,app]);start(app);
 const jar=parse(input.contextInventory).find(f=>f.relative==='backend/rowad-backend.jar');assert.equal(docker('trusted-app-executable-hash',['exec',app,'sha256sum','/opt/rowad/rowad-backend.jar']).split(/\s+/)[0],jar.sha256);
 const c=await api();try{let ready=false;for(let n=0;n<90;n++){try{const r=await fetch(c,'GET','/api/v1/auth/csrf');if(r.status()===200){ready=true;break;}}catch{}await new Promise(r=>setTimeout(r,1000));}assert.ok(ready);status(await badLogin(c,'s46_trusted_normal'),401);const peer=socketPeer(),rows=throttle();record.trustedProxyConfiguration=proxyAddress;Object.assign(facts,{trustedPeer:proxyAddress,peer,applicationPrivateAddressRetained:true,rows});assert.deepEqual(rows.filter(r=>r.scope==='IP').map(r=>r.subject_hash),[sha(peer.toLowerCase())]);}finally{await c.dispose();}
});
caseTest('explicit trusted-peer allowlist does not trust attacker-supplied Forwarded',async facts=>{
 resetThrottle();const c=await api();try{const spoof='203.0.113.146';status(await badLogin(c,'s46_trusted_spoof',{Forwarded:`for=${spoof}`}),401);const peer=socketPeer(),rows=throttle();Object.assign(facts,{configuredTrustedPeer:record.trustedProxyConfiguration,peer,spoof,rows});assert.deepEqual(rows.filter(r=>r.scope==='IP').map(r=>r.subject_hash),[sha(peer.toLowerCase())]);}finally{await c.dispose();}
});
caseTest('explicit trusted-peer allowlist cannot be bypassed by rotated standard Forwarded',async facts=>{
 resetThrottle();const c=await api();try{const statuses=[];for(let n=0;n<31;n++)statuses.push((await badLogin(c,`s46_trusted_rotate_${n}`,{Forwarded:`for=203.0.113.${n+1}`})).status());Object.assign(facts,{configuredTrustedPeer:record.trustedProxyConfiguration,statuses,rows:throttle()});assert.deepEqual(statuses,[...Array(30).fill(401),429]);}finally{await c.dispose();}
});

after(async()=>{
 const cleanupErrors=[],finalStates=[];
 
 for(const resource of [...resources].reverse()){
  if(resource.removed)continue;
  try{const o=assertOwned(resource.kind,resource.id);if(resource.kind==='container'){
    finalStates.push({id:o.Id,name:o.Name,image:o.Image,exitCode:o.State.ExitCode,oomKilled:o.State.OOMKilled,status:o.State.Status,error:o.State.Error});
    // Logs exclude fixture credentials. They are retained only after a secret check.
    const raw=docker('owned-container-log',['logs',resource.id]);noSecrets(raw);writeFileSync(join(root,`${o.Name.slice(1)}.log`),raw+'\n');docker('remove-owned-container',['rm','-f',resource.id]);
   }else docker('remove-owned-resource',[resource.kind,'rm',resource.id]);
  }catch{cleanupErrors.push(resource.kind+'-owned-removal');}
 }
 // A created network may still be referenced by an earlier container in reverse order;
 // resources were created before their users, so users are removed first.
 for(const name of ['db.env','app.env','probe.env']){const p=join(root,'private-secrets',name);if(existsSync(p))unlinkSync(p);}
 for(const name of ['privkey.pem','fullchain.pem']){const p=join(root,'private-secrets/tls',name);if(existsSync(p))unlinkSync(p);}
 record.syntheticCredentialAndTlsFilesRemoved=!['db.env','app.env','probe.env','tls/privkey.pem','tls/fullchain.pem'].some(n=>existsSync(join(root,'private-secrets',n)));
 try{const remaining=docker('remaining-owned-containers',['ps','-aq','--filter',`label=${label}=${runId}`]);assert.equal(remaining,'');for(const kind of ['network','volume'])assert.equal(docker(`remaining-owned-${kind}`,[kind,'ls','-q','--filter',`label=${label}=${runId}`]),'');stopped=true;}catch{cleanupErrors.push('remaining-owned-resources');}
 record.ownedResourcesRemoved=stopped&&cleanupErrors.length===0;record.cleanupErrors=cleanupErrors;record.containerStatesBeforeRemoval=finalStates;
 if(existing){const now=snapshot();record.existingResourcesUnchanged=JSON.stringify(existing)===JSON.stringify(now);writeFileSync(join(root,'existing-after.json'),JSON.stringify(now,null,2));}else record.existingResourcesUnchanged=false;
 record.result=record.ownedResourcesRemoved&&record.existingResourcesUnchanged&&cases.length===13&&cases.every(x=>x.state==='PASS')?'PASS':'FAIL';save();
 // JUnit/spec reporters may hold buffers; canonical case evidence is checked here,
 // and the parent independently checks all reporter output after native completion.
 noSecrets(readFileSync(join(root,'proxy-result.json'),'utf8'));
 writeFileSync(join(root,'evidence-secret-digests.json'),JSON.stringify([...sensitive].map(value=>({length:Buffer.byteLength(value),sha256:sha(value)})),null,2));
 assert.ok(record.ownedResourcesRemoved,'All and only owned containers/networks/volume removed');assert.ok(record.existingResourcesUnchanged,'Existing Docker resources unchanged');assert.ok(record.syntheticCredentialAndTlsFilesRemoved,'Synthetic protected inputs removed');
},{timeout:300000});
