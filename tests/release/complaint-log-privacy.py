"""Exercise the actual Nginx runtime with synthetic complaint content only."""
import argparse,datetime,hashlib,ipaddress,json,pathlib,ssl,subprocess,time,urllib.request,urllib.error,uuid
from cryptography import x509
from cryptography.x509.oid import NameOID
from cryptography.hazmat.primitives import hashes,serialization
from cryptography.hazmat.primitives.asymmetric import rsa
p=argparse.ArgumentParser();p.add_argument('--config',required=True);p.add_argument('--image',required=True);p.add_argument('--result',required=True);p.add_argument('--expect-leak',action='store_true');p.add_argument('--embedded-config',action='store_true');a=p.parse_args()
rid=uuid.uuid4().hex;parent=pathlib.Path('C:/RowadBuildCache/disposable/complaint-log-privacy');root=parent/rid
assert not root.exists();root.mkdir(parents=True);(root/'ROWAD_COMPLAINT_LOG_PRIVACY.marker').write_text(rid)
def sha(path):
    with pathlib.Path(path).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def save(path,obj):pathlib.Path(path).write_text(json.dumps(obj,indent=2)+'\n',encoding='utf-8')
commands=[];owned=[];observations=[];before=None;result=dict(instruction=96,runId=rid,fixtureRoot=str(root),state='RUNNING',commands=commands,observations=observations,productionTouched=False)
def run(name,args,expected=0):
    c=dict(name=name,command=['docker.exe']+args,startedAtUtc=datetime.datetime.now(datetime.timezone.utc).isoformat(),expectedExit=expected);commands.append(c)
    q=subprocess.run(c['command'],capture_output=True,timeout=45);out=root/(str(len(commands))+'-'+name+'.stdout.log');err=root/(str(len(commands))+'-'+name+'.stderr.log');out.write_bytes(q.stdout);err.write_bytes(q.stderr)
    c.update(exitCode=q.returncode,stdoutPath=str(out),stdoutSha256=sha(out),stderrPath=str(err),stderrSha256=sha(err));save(root/'progress.json',result);assert q.returncode==expected,(name,q.returncode);return q.stdout.decode('utf-8').strip()
def inspect(cid):
    fmt='{"Id":{{json .Id}},"Name":{{json .Name}},"Image":{{json .Image}},"State":{"Running":{{json .State.Running}}},"Config":{"Labels":{{json .Config.Labels}}},"NetworkSettings":{"Ports":{{json .NetworkSettings.Ports}}}}'
    obj=json.loads(run('inspect-owned',['inspect','--format',fmt,cid]));assert obj['Config']['Labels'].get('com.rowad.test.run')==rid;return obj
def snapshot():
    ids=run('existing-ids',['ps','-aq']).split()
    fmt='{"id":{{json .Id}},"image":{{json .Image}},"running":{{json .State.Running}},"started":{{json .State.StartedAt}}}'
    return sorted([json.loads(line) for line in run('existing-state',['inspect','--format',fmt,*ids]).splitlines()],key=lambda x:x['id']) if ids else []
config=root/'production.conf';config.write_bytes(pathlib.Path(a.config).read_bytes());result['configurationSha256']=sha(config);result['image']=a.image;result['configurationMode']='EMBEDDED_CANDIDATE_IMAGE' if a.embedded_config else 'SOURCE_CONFIG_MOUNTED_ON_PINNED_RUNTIME'
key=rsa.generate_private_key(public_exponent=65537,key_size=2048);name=x509.Name([x509.NameAttribute(NameOID.COMMON_NAME,'Synthetic complaint log probe')]);now=datetime.datetime.now(datetime.timezone.utc)
cert=x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key()).serial_number(x509.random_serial_number()).not_valid_before(now-datetime.timedelta(minutes=1)).not_valid_after(now+datetime.timedelta(days=1)).add_extension(x509.SubjectAlternativeName([x509.IPAddress(ipaddress.ip_address('127.0.0.1'))]),critical=False).sign(key,hashes.SHA256())
tls=root/'private-tls';tls.mkdir();(tls/'fullchain.pem').write_bytes(cert.public_bytes(serialization.Encoding.PEM));(tls/'privkey.pem').write_bytes(key.private_bytes(serialization.Encoding.PEM,serialization.PrivateFormat.PKCS8,serialization.NoEncryption()))
failure=None
try:
    before=snapshot();save(root/'existing-before.json',before)
    labels=['--label','com.rowad.test.run='+rid,'--label','com.rowad.test.scope=complaint-log-privacy-96']
    network=run('create-network',['network','create',*labels,'rowad-test96-'+rid]);owned.append(('network',network))
    config_mount=[] if a.embedded_config else ['--mount',f'type=bind,src={config},dst=/etc/nginx/conf.d/default.conf,readonly']
    cid=run('create-proxy',['create','--pull=never','--name','rowad-test96-'+rid,*labels,'--network',network,'--dns','127.0.0.1','--add-host','app:127.0.0.1','--user','101:101','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges:true','-p','127.0.0.1::8443','--mount',f'type=bind,src={tls},dst=/etc/rowad/tls,readonly',*config_mount,'--tmpfs','/tmp:rw,uid=101,gid=101,size=16m','--tmpfs','/var/cache/nginx:rw,uid=101,gid=101,size=32m','--tmpfs','/var/run:rw,uid=101,gid=101,size=8m',a.image]);owned.append(('container',cid));inspect(cid);run('start',['start',cid]);run('nginx-syntax',['exec',cid,'nginx','-t'])
    assert run('running-config-sha',['exec',cid,'sha256sum','/etc/nginx/conf.d/default.conf']).split()[0]==result['configurationSha256']
    ports=inspect(cid)['NetworkSettings']['Ports']['8443/tcp'];assert len(ports)==1 and ports[0]['HostIp']=='127.0.0.1';origin='https://127.0.0.1:'+ports[0]['HostPort']
    markers=['C96_SEARCH_'+rid,'C96_PATH_'+rid,'C96_TITLE_'+rid,'C96_BODY_'+rid,'C96_REPLY_'+rid,'C96_FILENAME_'+rid]
    probes=[('search','GET','/api/v1/complaints?search='+markers[0],None),('path','GET','/api/v1/complaints/'+markers[1],None),('create','POST','/api/v1/complaints',dict(title=markers[2],body=markers[3])),('decision','POST','/api/v1/complaints/'+str(uuid.uuid4())+'/decision',dict(reply=markers[4]))]
    ctx=ssl._create_unverified_context()
    for label,method,path,body in probes:
        request=urllib.request.Request(origin+path,data=json.dumps(body).encode() if body else None,method=method,headers={'Content-Type':'application/json','Content-Disposition':'attachment; filename="'+markers[5]+'.png"'})
        for attempt in range(30):
            try:
                try:
                    with urllib.request.urlopen(request,context=ctx,timeout=5) as response:status=response.status;data=response.read()
                except urllib.error.HTTPError as e:status=e.code;data=e.read()
                break
            except urllib.error.URLError:
                assert inspect(cid)['State']['Running'];time.sleep(.2)
        else:raise AssertionError('Proxy did not serve')
        assert status==502;assert not any(m.encode() in data for m in markers);observations.append(dict(case=label,status=status,responseSha256=hashlib.sha256(data).hexdigest(),responseContainsCanary=False))
    time.sleep(.3);logs=run('proxy-logs',['logs',cid]);logfile=root/'combined-proxy.log'
    # docker logs sends Nginx error output to stderr; inspect both streams.
    c=commands[-1];logs=pathlib.Path(c['stdoutPath']).read_text(encoding='utf-8')+'\n'+pathlib.Path(c['stderrPath']).read_text(encoding='utf-8');logfile.write_text(logs,encoding='utf-8')
    found=[m for m in markers if m in logs];result.update(leakedCanaries=found,logSha256=sha(logfile),expectedHistoricalLeak=a.expect_leak)
    if a.expect_leak:assert markers[0] in found and markers[1] in found;result['state']='REPRODUCED_C96_L01_RAW_PROXY_REQUEST_LOG'
    else:
        assert not found,found
        safe=[s for s in logs.splitlines() if 'event=http_response ' in s];assert len(safe)==4 and all('status=502 ' in s for s in safe)
        result.update(state='PASS_COMPLAINT_PROXY_LOG_PRIVACY',safeResponseObservations=len(safe))
except BaseException as e:failure=e;result['state']='FAIL';result['failureType']=type(e).__name__
finally:
    cleanup=[]
    for kind,cid in reversed(owned):
        try:
            if kind=='container':inspect(cid);run('remove-owned',['rm','-f',cid])
            else:
                obj=json.loads(run('inspect-network',['network','inspect',cid]))[0];assert obj['Labels'].get('com.rowad.test.run')==rid;run('remove-network',['network','rm',cid])
        except BaseException as e:cleanup.append(type(e).__name__)
    for f in tls.iterdir():
        assert f.resolve().is_relative_to(root.resolve()) and f.is_file() and not f.is_symlink();f.unlink()
    after=snapshot();save(root/'existing-after.json',after)
    result.update(existingContainersUnchanged=before==after,existingContainerCount=len(before or []),ownedResourcesRemoved=not cleanup,cleanupErrors=cleanup,syntheticTlsRemoved=not any(tls.iterdir()),configurationUnchanged=sha(a.config)==result['configurationSha256'])
    save(root/'result.json',result);save(a.result,result)
    assert before==after and not cleanup and result['configurationUnchanged']
if failure:raise failure
print(json.dumps({k:v for k,v in result.items() if k not in ['commands','observations']},indent=2))
