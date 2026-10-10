from pathlib import Path
import sys,json,hashlib,subprocess,zipfile
root=Path(sys.argv[1]).resolve(strict=True);assert root.parent==Path('C:/RowadBuildCache/disposable/renderer-resilience').resolve(strict=True)
assert root.name==(root/'ROWAD_RENDERER_RESILIENCE.marker').read_text(encoding='utf-8-sig').strip()
dest=root/'probe-inputs';dest.mkdir(exist_ok=False);classes=dest/'classes';classes.mkdir();compileInputs=root/'compile-inputs';compileInputs.mkdir()
candidate=Path('C:/RowadBuildCache/disposable/security-qualification/2b330272b98f404bb2a786e1dcae5232/candidate-image-context/backend/rowad-backend.jar')
sha=lambda p:hashlib.sha256(Path(p).read_bytes()).hexdigest();assert sha(candidate)=='35969f134df827d5b5a11bcebaaeb73dc1df35075327d8209be35db2ccd804b4'
with zipfile.ZipFile(candidate) as z:
    for name in z.namelist():
        if name.startswith(('BOOT-INF/classes/','BOOT-INF/lib/')) and not name.endswith('/'):
            p=compileInputs/Path(name.removeprefix('BOOT-INF/'));p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(z.read(name))
jdk=Path('C:/RowadBuildTools/temurin-21.0.12.1/jdk-21.0.12.1+1/bin');commands=[]
def run(name,args):
    c=subprocess.run(args,capture_output=True,timeout=120);log=root/(name+'.log');log.write_bytes(c.stdout+c.stderr);commands.append(dict(name=name,command=args,exitCode=c.returncode,log=str(log),logSha256=sha(log)));assert c.returncode==0
sources=[root/'source/tests/release'/n for n in ['RendererQualificationProbe.java','RendererFaultHelper.java','OfflineTlsRelay.java']]
run('compile-exact-bytecode-probes',[str(jdk/'javac.exe'),'--release','21','-encoding','UTF-8','-classpath',str(compileInputs/'classes')+';'+str(compileInputs/'lib/*'),'-d',str(classes),*[str(p) for p in sources]])
run('package-controlled-fault-helper',[str(jdk/'jar.exe'),'--create','--file',str(dest/'s71-fault.jar'),'--main-class','RendererFaultHelper','-C',str(classes),'RendererFaultHelper.class'])

priorRoot=Path('C:/RowadBuildCache/disposable/offline-documents/7b4d7ef665594576b27e037a9084bfa6')
priorSeal=Path('C:/Users/mbk73/OneDrive/Desktop/Accounting App/production-records/OFFLINE_DOCUMENTS_FINAL_SEAL.json')
assert sha(priorSeal)=='b9cdd5bbd7840819c6264fc0e30a68c8bd7309b4dd3460b4bdfff809d091ce36'
prior=json.loads(priorSeal.read_text());original=priorRoot/'renderer-trusted-I-00000002.html';item=next(e for e in prior['raw'] if Path(e['path'])==original);assert sha(original)==item['sha256']
trusted=root/'trusted-resilience-input.html';assert not trusted.exists();trusted.write_bytes(original.read_bytes());assert sha(trusted)==sha(original)
(root/'resilience-probe-html.json').write_text(json.dumps(dict(path=str(trusted),sha256=sha(trusted),originalPath=str(original),originalSha256=sha(original),priorSealSha256=sha(priorSeal),source='Actual authorized API-generated synthetic invoice snapshot from sealed instruction 70; process fixture independent of live API cases'),indent=2)+'\n',encoding='utf-8')

value=dict(instruction=71,state='PASS',backendJarSha256=sha(candidate),compilerSha256=sha(jdk/'javac.exe'),commands=commands,files=[dict(path=str(p),bytes=p.stat().st_size,sha256=sha(p)) for p in sources]+[dict(path=str(p),bytes=p.stat().st_size,sha256=sha(p)) for p in dest.rglob('*') if p.is_file()],productionClassesRecompiled=False)
(root/'probe-inputs.json').write_text(json.dumps(value,indent=2)+'\n',encoding='utf-8');print('PASS compiled test-only Java 21 probes against exact release classes; no application recompilation.')
