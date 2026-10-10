from pathlib import Path
import json,hashlib,zipfile,subprocess,sys
root=Path(sys.argv[1]).resolve();build=json.loads(Path(sys.argv[2]).read_text(encoding='utf-8-sig'))
assert root.parent==Path(r'C:\RowadBuildCache\disposable\document-views')
assert root.name==(root/'ROWAD_DOCUMENT_VIEWS.marker').read_text(encoding='utf-8-sig').strip()
jar=Path(build['sourceCopy'])/'backend/target/rowad-backend-0.0.1-SNAPSHOT.jar'
def sha(p):
 with Path(p).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
assert sha(jar)=='35969f134df827d5b5a11bcebaaeb73dc1df35075327d8209be35db2ccd804b4'
tools=root/'tools/legacy-probe';classes=tools/'classes';libs=tools/'libs';classes.mkdir(parents=True,exist_ok=False);libs.mkdir()
with zipfile.ZipFile(jar) as z:
 for name in z.namelist():
  if name.endswith('/'):continue
  if name.startswith('BOOT-INF/classes/'):out=classes/name[len('BOOT-INF/classes/'):]
  elif name.startswith('BOOT-INF/lib/'):out=libs/Path(name).name
  else:continue
  assert out.resolve().is_relative_to(tools.resolve());out.parent.mkdir(parents=True,exist_ok=True);out.write_bytes(z.read(name))
jdk=Path(r'C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1\bin')
source=root/'source/tests/release/LegacyReceiptFixture.java';cp=str(classes)+';'+str(libs/'*')
commands=[]
for command in [[str(jdk/'java.exe'),'-version'],[str(jdk/'javac.exe'),'--release','21','-encoding','UTF-8','-cp',cp,'-d',str(classes),str(source)]]:
 r=subprocess.run(command,capture_output=True,text=True,encoding='utf-8',timeout=90)
 log=tools/('version.log' if len(commands)==0 else 'compile.log');log.write_text(r.stdout+r.stderr,encoding='utf-8')
 commands.append({'command':command,'exitCode':r.returncode,'log':str(log),'logSha256':sha(log)});assert r.returncode==0,r.stderr
assert '21.0.12' in Path(commands[0]['log']).read_text()
files=[{'path':str(p),'bytes':p.stat().st_size,'sha256':sha(p)} for p in sorted(tools.rglob('*')) if p.is_file()]
facts={'instruction':68,'state':'PASS_EXACT_JAR_PROBE','java':str(jdk/'java.exe'),'javac':str(jdk/'javac.exe'),'javaSha256':sha(jdk/'java.exe'),'javacSha256':sha(jdk/'javac.exe'),'backendJar':str(jar),'backendJarSha256':sha(jar),'classPath':cp,'sourceSha256':sha(source),'commands':commands,'files':files}
(root/'legacy-probe-inputs.json').write_text(json.dumps(facts,indent=2)+'\n',encoding='utf-8')
print('PASS exact reviewed JAR classes and Java 21 historical fixture compiler')
