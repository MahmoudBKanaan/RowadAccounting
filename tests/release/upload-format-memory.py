from pathlib import Path
import sys,json,hashlib,subprocess,datetime
root=Path(sys.argv[1]).resolve(strict=True);source=Path(sys.argv[2]).resolve(strict=True)
assert root.parent==Path('C:/RowadBuildCache/disposable/upload-format-memory').resolve(strict=True)
read=lambda p:json.loads(Path(p).read_text(encoding='utf-8-sig'))
facts=read(root/'inputs.json');fixture=read(source/'fixture-inputs.json');main=read(source/'result.json');run=root.name
assert main['result']=='PASS' and main['source']['unchanged'] and main['source']['productionInputCount']==555
image=next(x['id'] for x in fixture['images'] if x['name']=='app');commands=[];cases=[]
def call(name,args,allowed=[0]):
    entry=dict(name=name,command=['docker.exe',*args],startedAtUtc=datetime.datetime.now(datetime.timezone.utc).isoformat())
    c=subprocess.run(entry['command'],capture_output=True,timeout=180);out=root/(name+'.stdout.log');err=root/(name+'.stderr.log');out.write_bytes(c.stdout);err.write_bytes(c.stderr)
    entry.update(exitCode=c.returncode,stdout=str(out),stderr=str(err),stdoutSha256=hashlib.sha256(c.stdout).hexdigest(),stderrSha256=hashlib.sha256(c.stderr).hexdigest(),allowedExitCodes=allowed);commands.append(entry)
    assert c.returncode in allowed,(name,c.returncode)
    return c.stdout.decode('utf-8-sig').strip(),c.returncode
before,_=call('existing-containers-before',['ps','-aq']);inspection,_=call('inspect-original-image',['image','inspect',image]);assert json.loads(inspection)[0]['Id']==image
try:
    for fmt in ['idml','aepx']:
        for size,heap in [(1_000_000,16),(20_000_000,16),(20_000_000,256)]:
            f=next(x for x in facts['fixtures'] if x['format']==fmt and x['bytes']==size)
            name=f'{fmt}-{size}-{heap}';args=['run','--rm','--pull=never','--platform','linux/amd64','--name','rowad-s83-format-'+run[:12]+'-'+name,'--label','com.rowad.test.run='+run,'--label','com.rowad.test.scope=upload-format-memory-83','--network','none','--dns','127.0.0.1','--user','10001:10001','--read-only','--memory','512m','--pids-limit','64','--cap-drop','ALL','--security-opt','no-new-privileges:true','--tmpfs','/tmp:rw,nosuid,nodev,size=128m,uid=10001,gid=10001','--mount','type=bind,src='+str(root)+',dst=/format,readonly','--mount','type=bind,src='+facts['originalClassesRoot']+',dst=/original,readonly','--entrypoint','java',image,f'-Xms{heap}m',f'-Xmx{heap}m','-XX:+UseSerialGC','-cp','/format/classes:/original/production-classes:/original/lib/*','UploadFormatMemoryProbe','/format/fixtures/'+f['name']]
            raw,code=call(name,args,[0,1]);v=json.loads(raw);assert v['bytes']==size and v['originalCandidateClasses'] and v['probeScratchRemoved'];assert code==(0 if v['state']=='PASS' else 1)
            if code==0:assert v['sha256']==f['sha256']
            cases.append(dict(name=name,state=v['state'],fixture=f,nativeExit=code,probe=v,contract='Original format validation should not require input-sized live heap allocations. Larger-heap success is a validity/control observation, not proof of bounded memory.'))
finally:
    owned,_=call('remaining-owned-containers',['ps','-aq','--filter','label=com.rowad.test.run='+run]);assert not owned
    after,_=call('existing-containers-after',['ps','-aq']);assert set(before.splitlines())==set(after.splitlines())
out=dict(instruction=83,result='PASS' if all(x['state']=='PASS' for x in cases) else 'FAIL',fixtureRoot=str(root),runId=run,originalImage=image,cases=cases,passingCases=sum(x['state']=='PASS' for x in cases),failingCases=sum(x['state']=='FAIL' for x in cases),commands=commands,ownedResourcesRemoved=True,existingResourcesUnchanged=True,applicationChanged=False,productionTouched=False,productionHeapUnchanged=True,declaredProductionHeapBytes=536870912,qualificationHeapIsArtificial=True)
(root/'result.json').write_text(json.dumps(out,indent=2)+'\n',encoding='utf-8')
print(json.dumps(out,indent=2));sys.exit(0 if out['result']=='PASS' else 1)
