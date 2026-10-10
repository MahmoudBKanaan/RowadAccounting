from pathlib import Path
import sys,json,hashlib,subprocess
root=Path(sys.argv[1]).resolve(strict=True);assert root.parent==Path('C:/RowadBuildCache/disposable/complaint-submission').resolve(strict=True)
assert root.name==(root/'ROWAD_COMPLAINT_SUBMISSION.marker').read_text(encoding='utf-8-sig').strip()
dest=root/'probe-inputs/classes';dest.mkdir(parents=True,exist_ok=False)
source=root/'source/tests/release/OfflineTlsRelay.java';jdk=Path('C:/RowadBuildTools/temurin-21.0.12.1/jdk-21.0.12.1+1/bin')
cmd=[str(jdk/'javac.exe'),'--release','21','-encoding','UTF-8','-d',str(dest),str(source)]
c=subprocess.run(cmd,capture_output=True,timeout=60);log=root/'compile-relay.log';log.write_bytes(c.stdout+c.stderr);assert c.returncode==0
sha=lambda p:hashlib.sha256(Path(p).read_bytes()).hexdigest()
out=dict(instruction=89,command=cmd,exitCode=c.returncode,log=str(log),logSha256=sha(log),compilerSha256=sha(jdk/'javac.exe'),files=[dict(path=str(p),sha256=sha(p)) for p in [source,*dest.glob('*.class')]],productionClassesRecompiled=False)
(root/'probe-inputs.json').write_text(json.dumps(out,indent=2)+'\n',encoding='utf-8');print('PASS test-only fixed TLS relay compiled; no application compilation.')

import zipfile
fixtures=root/'complaint-format-fixtures';fixtures.mkdir(exist_ok=False)
policy=root/'source/backend/src/main/resources/upload-policy.properties'
values=dict(line.split('=',1) for line in policy.read_text(encoding='utf-8').splitlines() if line and not line.startswith('#'))
allowed=values['allowed-extensions'].split(',');assert values['linked-asset-zip-enabled']=='false'
zip_path=fixtures/'safe-package.bin'
with zipfile.ZipFile(zip_path,'w',compression=zipfile.ZIP_STORED) as z:z.writestr('design.xml','<design/>')
zip_bytes=zip_path.read_bytes()
def data(ext):
    if ext in ['idml','xd','mogrt']:return zip_bytes
    if ext in ['aepx','sesx','xfl']:return b'<project><item/></project>'
    if ext=='svg':return b'<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10"><rect width="10" height="10"/></svg>'
    if ext=='pdf':return b'%PDF-1.7\n% inert synthetic complaint fixture\n%%EOF\n'
    if ext in ['eps','epsf']:return b'%!PS-Adobe-3.0 EPSF-3.0\n%%EOF\n'
    if ext in ['psd','psb']:return b'8BPS\x00'+bytes([1 if ext=='psd' else 2])+b'\x00'*20
    if ext in ['jpg','jpeg']:return b'\xff\xd8\xff\xe0'+b'\x00'*16
    if ext=='png':
        from PIL import Image
        import io
        b=io.BytesIO();Image.new('RGB',(64,64),(0,60,180)).save(b,format='PNG');return b.getvalue()
    if ext=='gif':return b'GIF89a'+b'\x00'*16
    if ext=='bmp':return b'BM'+b'\x00'*20
    if ext=='webp':return b'RIFF\x00\x00\x00\x00WEBP'+b'\x00'*8
    if ext in ['tif','tiff','dng','nef','arw','cr2']:return b'II\x2a\x00'+b'\x00'*12
    if ext in ['heic','heif','cr3','mp4','mov']:return b'\x00\x00\x00\x18ftypisom'+b'\x00'*12
    if ext in ['avi','wav']:return b'RIFF\x00\x00\x00\x00'+(b'AVI ' if ext=='avi' else b'WAVE')+b'\x00'*8
    if ext in ['aif','aiff']:return b'FORM\x00\x00\x00\x00AIFF'+b'\x00'*8
    if ext=='mxf':return b'\x06\x0e\x2b\x34'+b'\x00'*12
    if ext=='mp3':return b'ID3'+b'\x00'*16
    return b'ROWAD89 INERT OPAQUE STRUCTURAL FIXTURE\n'
entries=[]
for ext in allowed:
    p=fixtures/('sample.'+ext);p.write_bytes(data(ext));entries.append(dict(extension=ext,path=str(p),bytes=p.stat().st_size,sha256=sha(p),structuralOnly=ext!='png'))
out.update(formatFixtures=entries,uploadPolicy=dict(path=str(policy),sha256=sha(policy),allowedExtensions=allowed,deniedExtensions=values['denied-extensions'].split(','),linkedAssetZipEnabled=False))
(root/'probe-inputs.json').write_text(json.dumps(out,indent=2)+'\n',encoding='utf-8')
print('PASS inert fixtures for every configured extension; no customer input or content execution')
