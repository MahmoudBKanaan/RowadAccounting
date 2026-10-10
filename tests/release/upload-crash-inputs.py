from pathlib import Path
import sys,json,hashlib,subprocess
root=Path(sys.argv[1]).resolve(strict=True);assert root.parent==Path('C:/RowadBuildCache/disposable/upload-crash').resolve(strict=True)
assert root.name==(root/'ROWAD_UPLOAD_CRASH.marker').read_text(encoding='utf-8-sig').strip()
dest=root/'probe-inputs/classes';dest.mkdir(parents=True,exist_ok=False)
source=root/'source/tests/release/OfflineTlsRelay.java';jdk=Path('C:/RowadBuildTools/temurin-21.0.12.1/jdk-21.0.12.1+1/bin')
cmd=[str(jdk/'javac.exe'),'--release','21','-encoding','UTF-8','-d',str(dest),str(source)]
c=subprocess.run(cmd,capture_output=True,timeout=60);log=root/'compile-relay.log';log.write_bytes(c.stdout+c.stderr);assert c.returncode==0
sha=lambda p:hashlib.sha256(Path(p).read_bytes()).hexdigest()
out=dict(instruction=85,command=cmd,exitCode=c.returncode,log=str(log),logSha256=sha(log),compilerSha256=sha(jdk/'javac.exe'),files=[dict(path=str(p),sha256=sha(p)) for p in [source,*dest.glob('*.class')]],productionClassesRecompiled=False)
(root/'probe-inputs.json').write_text(json.dumps(out,indent=2)+'\n',encoding='utf-8');print('PASS test-only fixed TLS relay compiled; no application compilation.')

# Load original executable classes and dependencies from the reviewed candidate JAR.
# Only this standalone test probe is compiled; production classes are never rebuilt.
import zipfile
jar=Path('C:/RowadBuildCache/disposable/security-qualification/2b330272b98f404bb2a786e1dcae5232/candidate-image-context/backend/rowad-backend.jar')
assert sha(jar)=='35969f134df827d5b5a11bcebaaeb73dc1df35075327d8209be35db2ccd804b4'
classes=root/'probe-inputs/production-classes';libs=root/'probe-inputs/lib';classes.mkdir();libs.mkdir();original=[]
with zipfile.ZipFile(jar) as z:
    for n in z.namelist():
        if n.startswith('BOOT-INF/lib/') and n.endswith('.jar'):p=libs/Path(n).name
        elif n.startswith('BOOT-INF/classes/') and not n.endswith('/'):p=classes/n.removeprefix('BOOT-INF/classes/')
        else:continue
        p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(z.read(n));original.append(dict(path=str(p),sha256=sha(p),jarEntry=n))
probe=root/'source/tests/release/FilePolicyProbe.java';cmd=[str(jdk/'javac.exe'),'--release','21','-encoding','UTF-8','-cp',str(classes)+';'+str(libs/'*'),'-d',str(dest),str(probe)]
c=subprocess.run(cmd,capture_output=True,timeout=60);log=root/'compile-upload-crash.log';log.write_bytes(c.stdout+c.stderr);assert c.returncode==0
out.update(policyProbeCommand=cmd,policyProbeExitCode=c.returncode,policyProbeLog=str(log),policyProbeLogSha256=sha(log),originalJar=str(jar),originalJarSha256=sha(jar),originalJarEntries=original)
out['files'] += [dict(path=str(p),sha256=sha(p)) for p in [probe,*dest.glob('FilePolicyProbe*.class')]]
(root/'probe-inputs.json').write_text(json.dumps(out,indent=2)+'\n',encoding='utf-8');print('PASS policy probe compiled against original candidate classes; no production compilation')

probe=root/'source/tests/release/UploadRecoveryProbe.java';cmd=[str(jdk/'javac.exe'),'--release','21','-encoding','UTF-8','-cp',str(classes)+';'+str(libs/'*'),'-d',str(dest),str(probe)]
c=subprocess.run(cmd,capture_output=True,timeout=60);log=root/'compile-upload-crash.log';log.write_bytes(c.stdout+c.stderr);assert c.returncode==0
out.update(safetyProbeCommand=cmd,safetyProbeExitCode=c.returncode,safetyProbeLog=str(log),safetyProbeLogSha256=sha(log));out['files']+=[dict(path=str(p),sha256=sha(p)) for p in [probe,*dest.glob('UploadRecoveryProbe*.class')]]
(root/'probe-inputs.json').write_text(json.dumps(out,indent=2)+'\n',encoding='utf-8');print('PASS cancellation probe compiled against unchanged original candidate classes')

probe=root/'source/tests/release/UploadCrashDebugger.java';cmd=[str(jdk/'javac.exe'),'--add-modules','jdk.jdi','-encoding','UTF-8','-d',str(dest),str(probe)]
c=subprocess.run(cmd,capture_output=True,timeout=60);log=root/'compile-crash-debugger.log';log.write_bytes(c.stdout+c.stderr);assert c.returncode==0
out.update(debuggerCommand=cmd,debuggerExitCode=c.returncode,debuggerLog=str(log),debuggerLogSha256=sha(log),debuggerJava=str(jdk/'java.exe'),debuggerJavaSha256=sha(jdk/'java.exe'));out['files']+=[dict(path=str(p),sha256=sha(p)) for p in [probe,*dest.glob('UploadCrashDebugger*.class')]]
(root/'probe-inputs.json').write_text(json.dumps(out,indent=2)+'\n',encoding='utf-8');print('PASS test-only host JDI debugger compiled; original bytecode unchanged')

probe=root/'source/tests/release/UploadDebugRelay.java';cmd=[str(jdk/'javac.exe'),'--release','21','-encoding','UTF-8','-d',str(dest),str(probe)]
c=subprocess.run(cmd,capture_output=True,timeout=60);log=root/'compile-debug-relay.log';log.write_bytes(c.stdout+c.stderr);assert c.returncode==0
out.update(debugRelayCommand=cmd,debugRelayExitCode=c.returncode,debugRelayLog=str(log),debugRelayLogSha256=sha(log));out['files']+=[dict(path=str(p),sha256=sha(p)) for p in [probe,*dest.glob('UploadDebugRelay*.class')]]
(root/'probe-inputs.json').write_text(json.dumps(out,indent=2)+'\n',encoding='utf-8')
