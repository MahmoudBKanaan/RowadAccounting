from pathlib import Path
import sys,json,hashlib,subprocess
root=Path(sys.argv[1]).resolve(strict=True);assert root.parent==Path('C:/RowadBuildCache/disposable/complaint-state-recovery').resolve(strict=True)
assert root.name==(root/'ROWAD_COMPLAINT_STATE_RECOVERY.marker').read_text(encoding='utf-8-sig').strip()
dest=root/'probe-inputs/classes';dest.mkdir(parents=True,exist_ok=False)
source=root/'source/tests/release/OfflineTlsRelay.java';jdk=Path('C:/RowadBuildTools/temurin-21.0.12.1/jdk-21.0.12.1+1/bin')
cmd=[str(jdk/'javac.exe'),'--release','21','-encoding','UTF-8','-d',str(dest),str(source)]
c=subprocess.run(cmd,capture_output=True,timeout=60);log=root/'compile-relay.log';log.write_bytes(c.stdout+c.stderr);assert c.returncode==0
sha=lambda p:hashlib.sha256(Path(p).read_bytes()).hexdigest()
out=dict(instruction=95,command=cmd,exitCode=c.returncode,log=str(log),logSha256=sha(log),compilerSha256=sha(jdk/'javac.exe'),files=[dict(path=str(p),sha256=sha(p)) for p in [source,*dest.glob('*.class')]],productionClassesRecompiled=False)
(root/'probe-inputs.json').write_text(json.dumps(out,indent=2)+'\n',encoding='utf-8');print('PASS test-only fixed TLS relay compiled; no application compilation.')
