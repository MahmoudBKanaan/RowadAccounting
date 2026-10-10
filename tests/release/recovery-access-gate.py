"""Exercise the actual production nginx configuration in owned containers."""
from pathlib import Path
import datetime, hashlib, http.client, json, ssl, subprocess, sys, time, uuid
from cryptography import x509
from cryptography.x509.oid import NameOID
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa

repo = Path(__file__).resolve().parents[2]
run_id = uuid.uuid4().hex
root = Path('C:/RowadBuildCache/disposable/security-reliability') / run_id
root.mkdir(parents=True, exist_ok=False)
(root/'ROWAD_SECURITY_RELIABILITY.marker').write_text(run_id)
gate = root/'gate'; gate.mkdir()
tls = root/'tls'; tls.mkdir()
key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, 'disposable-recovery-gate')])
now = datetime.datetime.now(datetime.timezone.utc)
cert = (x509.CertificateBuilder().subject_name(subject).issuer_name(subject)
        .public_key(key.public_key()).serial_number(x509.random_serial_number())
        .not_valid_before(now-datetime.timedelta(minutes=1)).not_valid_after(now+datetime.timedelta(days=1))
        .sign(key, hashes.SHA256()))
(tls/'fullchain.pem').write_bytes(cert.public_bytes(serialization.Encoding.PEM))
(tls/'privkey.pem').write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
(root/'reflect.py').write_text('''from http.server import HTTPServer, BaseHTTPRequestHandler
import json
class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200); self.end_headers()
        self.wfile.write(json.dumps(dict(self.headers)).encode())
    def log_message(self,*args): pass
HTTPServer(('0.0.0.0',8080), Handler).serve_forever()
''')
config = repo/'deployment/nginx/production.conf'
network = 'rowad-reliability-'+run_id
owned = []
results = []
completed = False
def docker(*args, **kwargs):
    return subprocess.run(['docker',*args], check=True, capture_output=True, text=True, timeout=60, **kwargs).stdout.strip()
def check(name, condition):
    results.append(dict(name=name,passed=bool(condition)))
    if not condition: raise AssertionError(name)
def request(path, headers=None):
    connection = http.client.HTTPSConnection('127.0.0.1',18446,context=ssl._create_unverified_context(),timeout=3)
    try:
        connection.request('GET',path,headers=headers or {})
        response=connection.getresponse()
        return response.status,response.read().decode()
    finally: connection.close()
try:
    docker('network','create','--label',f'rowad.reliability={run_id}',network)
    app = docker('run','-d','--pull','never','--network',network,'--network-alias','app',
                 '--label',f'rowad.reliability={run_id}','--read-only','--user','10001:10001',
                 '--mount',f'type=bind,src={root},dst=/fixture,readonly',
                 'python:3.13-alpine','python','/fixture/reflect.py')
    owned.append(app)
    web = docker('run','-d','--pull','never','--network',network,'--label',f'rowad.reliability={run_id}',
                 '--user','101:101','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges',
                 '-p','127.0.0.1:18446:8443','--tmpfs','/var/run:uid=101,gid=101',
                 '--tmpfs','/var/cache/nginx:uid=101,gid=101','--tmpfs','/tmp:uid=101,gid=101',
                 '--mount',f'type=bind,src={config},dst=/etc/nginx/conf.d/default.conf,readonly',
                 '--mount',f'type=bind,src={tls},dst=/etc/rowad/tls,readonly',
                 '--mount',f'type=bind,src={gate},dst=/etc/rowad/access-gate,readonly',
                 '--entrypoint','nginx',
                 'nginx@sha256:30f1c0d78e0ad60901648be663a710bdadf19e4c10ac6782c235200619158284',
                 '-g','daemon off;')
    owned.append(web)
    deadline=time.monotonic()+20
    while True:
        try:
            if request('/healthz')[0]==200: break
        except (OSError,http.client.HTTPException): pass
        if time.monotonic()>deadline: raise AssertionError('nginx did not become ready')
        time.sleep(.1)
    check('normal HTTPS root responds',request('/')[0]==200)
    deadline=time.monotonic()+20
    while request('/api/v1/probe')[0]!=200:
        if time.monotonic()>deadline: raise AssertionError('reflection fixture did not become ready')
        time.sleep(.1)
    status,body=request('/api/v1/probe',{'Forwarded':'for=203.0.113.77;proto=http;host=attacker.invalid',
        'X-Real-IP':'203.0.113.77','X-Forwarded-For':'203.0.113.77','X-Forwarded-Prefix':'/attacker'})
    headers={k.lower():v for k,v in json.loads(body).items()}
    check('nginx strips standard Forwarded',status==200 and 'forwarded' not in headers)
    check('nginx strips forwarded prefix','x-forwarded-prefix' not in headers)
    check('nginx overwrites client forwarding addresses',headers['x-real-ip']!='203.0.113.77' and headers['x-forwarded-for']==headers['x-real-ip'])
    check('nginx establishes HTTPS forwarding',headers['x-forwarded-proto']=='https' and headers['x-forwarded-port']=='443')
    (gate/'access.closed').write_text('CLOSED_PENDING_ACCEPTANCE')
    for path in ['/','/index.html','/api/v1/probe','/api/v1/events','/api/v1/uploads']:
        check('closed recovery gate denies '+path,request(path)[0]==503)
    check('liveness remains available during recovery',request('/healthz')[0]==200)
    docker('restart',web)
    deadline=time.monotonic()+10
    while True:
        try:
            if request('/healthz')[0]==200: break
        except (OSError,http.client.HTTPException): pass
        if time.monotonic()>deadline: raise AssertionError('nginx restart timed out')
        time.sleep(.1)
    check('access gate survives web restart',request('/api/v1/probe')[0]==503)
    (gate/'access.closed').unlink()
    check('explicit acceptance opens HTTPS without nginx reload',request('/api/v1/probe')[0]==200)
    completed=True
finally:
    for container in reversed(owned):
        label=docker('inspect','--format','{{index .Config.Labels "rowad.reliability"}}',container)
        if label!=run_id: raise AssertionError('refuse unowned container cleanup')
        logs=subprocess.run(['docker','logs',container],capture_output=True,text=True,timeout=10)
        (root/(container[:12]+'.log')).write_text(logs.stdout+logs.stderr)
        docker('rm','-f','-v',container)
    docker('network','rm',network)
    record=dict(state='PASS' if completed else 'FAIL',checks=results,root=str(root),productionTouched=False,
                configurationSha256=hashlib.sha256(config.read_bytes()).hexdigest())
    (root/'result.json').write_text(json.dumps(record,indent=2))
    if len(sys.argv)>1: Path(sys.argv[1]).write_text(json.dumps(record,indent=2))
print(f'{len(results)} production nginx regressions passed; evidence: {root}')
