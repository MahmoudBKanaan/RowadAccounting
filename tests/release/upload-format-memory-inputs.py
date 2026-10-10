from pathlib import Path
import sys,json,hashlib,zipfile,subprocess
root=Path(sys.argv[1]).resolve(strict=True);source=Path(sys.argv[2]).resolve(strict=True)
assert root.parent==Path('C:/RowadBuildCache/disposable/upload-format-memory').resolve(strict=True)
read=lambda p:json.loads(Path(p).read_text(encoding='utf-8-sig'))
compiled=read(source/'probe-inputs.json')
def sha(p):
    with Path(p).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
assert sha(compiled['originalJar'])==compiled['originalJarSha256']=='35969f134df827d5b5a11bcebaaeb73dc1df35075327d8209be35db2ccd804b4'
for e in compiled['originalJarEntries']:assert sha(e['path'])==e['sha256']
fixtures=root/'fixtures';fixtures.mkdir();entries=[]
for size in [1_000_000,20_000_000]:
    path=fixtures/f'metadata-{size}.idml'
    with zipfile.ZipFile(path,'w',compression=zipfile.ZIP_STORED,allowZip64=False) as z:
        for i in range((size-22)//65600):
            info=zipfile.ZipInfo(f'part-{i:04}.xml');info.comment=b' '*65500;z.writestr(info,b'')
        z.fp.flush()
        remaining=size-path.stat().st_size-sum(46+len(x.filename)+len(x.comment) for x in z.filelist)-22
        assert 0<=remaining<=65535;z.comment=b' '*remaining
    assert path.stat().st_size==size
    with zipfile.ZipFile(path) as z:assert len(z.infolist())<10000 and z.testzip() is None
    entries.append(dict(path=str(path),name=path.name,bytes=size,sha256=sha(path),format='idml',zipEntries=len(z.infolist()),zipPayloadBytes=0))
    path=fixtures/f'attribute-{size}.aepx';prefix=b'<project meta="';suffix=b'"></project>'
    with path.open('wb') as f:
        f.write(prefix);left=size-len(prefix)-len(suffix)
        while left:n=min(left,65536);f.write(b' '*n);left-=n
        f.write(suffix)
    assert path.stat().st_size==size
    entries.append(dict(path=str(path),name=path.name,bytes=size,sha256=sha(path),format='aepx',externalReferences=False,activeContent=False))
dest=root/'classes';dest.mkdir();jdk=Path('C:/RowadBuildTools/temurin-21.0.12.1/jdk-21.0.12.1+1/bin')
probe=root/'source/UploadFormatMemoryProbe.java';cmd=[str(jdk/'javac.exe'),'--release','21','-encoding','UTF-8','-cp',str(source/'probe-inputs/production-classes')+';'+str(source/'probe-inputs/lib/*'),'-d',str(dest),str(probe)]
c=subprocess.run(cmd,capture_output=True,timeout=60);log=root/'compile.log';log.write_bytes(c.stdout+c.stderr)
out=dict(instruction=83,command=cmd,exitCode=c.returncode,log=str(log),logSha256=sha(log),compilerSha256=sha(jdk/'javac.exe'),fixtures=entries,originalJar=compiled['originalJar'],originalJarSha256=compiled['originalJarSha256'],originalJarEntries=compiled['originalJarEntries'],originalClassesRoot=str(source/'probe-inputs'),productionClassesRecompiled=False)
(root/'inputs.json').write_text(json.dumps(out,indent=2)+'\n',encoding='utf-8');assert c.returncode==0
print('PASS inert exact-size native-format fixtures and original-class memory probe compiled')
