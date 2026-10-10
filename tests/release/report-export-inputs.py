from pathlib import Path
import hashlib,json,subprocess,sys
root=Path(sys.argv[1]).resolve(strict=True)
assert root.parent==Path('C:/RowadBuildCache/disposable/report-export').resolve(strict=True)
assert root.name==(root/'ROWAD_REPORT_EXPORT.marker').read_text(encoding='utf-8-sig').strip()
classes=root/'probe-inputs/classes';classes.mkdir(parents=True,exist_ok=False)
source=root/'source/tests/release/ReportProcessControl.java'
javac='C:/RowadBuildTools/temurin-21.0.12.1/jdk-21.0.12.1+1/bin/javac.exe'
args=[javac,'--release','21','-encoding','UTF-8','-d',str(classes),str(source)]
r=subprocess.run(args,capture_output=True,timeout=120);log=root/'compile-report-control.log';log.write_bytes(r.stdout+r.stderr)
sha=lambda p:hashlib.sha256(Path(p).read_bytes()).hexdigest()
(root/'report-process-inputs.json').write_text(json.dumps({'command':args,'nativeExit':r.returncode,'log':str(log),'logSha256':sha(log),'sourceSha256':sha(source),'classSha256':sha(classes/'ReportProcessControl.class') if r.returncode==0 else None,'productionClassesRecompiled':False},indent=2)+'\n',encoding='utf-8')
assert r.returncode==0
print('PASS compiled test-only container process controller.')
