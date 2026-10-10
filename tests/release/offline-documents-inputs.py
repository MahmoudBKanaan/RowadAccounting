from pathlib import Path
import sys,json,hashlib,subprocess
root=Path(sys.argv[1]).resolve(strict=True)
assert root.parent==Path('C:/RowadBuildCache/disposable/offline-documents').resolve(strict=True)
assert root.name==(root/'ROWAD_OFFLINE_DOCUMENTS.marker').read_text(encoding='utf-8-sig').strip()
dest=root/'probe-inputs';dest.mkdir(exist_ok=False)
sources=[root/'source/tests/release/OfflineRequestCanary.java',root/'source/tests/release/OfflineTlsRelay.java']
jdk=Path('C:/RowadBuildTools/temurin-21.0.12.1/jdk-21.0.12.1+1/bin')
cmd=[str(jdk/'javac.exe'),'--release','21','-encoding','UTF-8','-d',str(dest),*[str(s) for s in sources]]
c=subprocess.run(cmd,capture_output=True,timeout=60);log=root/'compile-canary.log';log.write_bytes(c.stdout+c.stderr)
assert c.returncode==0
(dest/'private-sentinel.txt').write_text('OWNED_PRIVATE_RENDER_SENTINEL_70',encoding='utf-8')
def sha(p):return hashlib.sha256(Path(p).read_bytes()).hexdigest()
v=dict(instruction=70,command=cmd,exitCode=c.returncode,log=str(log),logSha256=sha(log),compilerSha256=sha(jdk/'javac.exe'),files=[dict(path=str(p),sha256=sha(p)) for p in [*sources,dest/'OfflineRequestCanary.class',dest/'OfflineTlsRelay.class',dest/'private-sentinel.txt']])
(root/'probe-inputs.json').write_text(json.dumps(v,indent=2)+'\n',encoding='utf-8')
print('Compiled isolated Java 21 request canary; no production code changed.')
