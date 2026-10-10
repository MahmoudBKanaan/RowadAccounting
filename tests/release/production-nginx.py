"""Instruction 135: real pinned Nginx, unchanged config, synthetic private upstream.

This deliberately fails when an identity spoof reaches the upstream. It is not
an application, PDF-renderer, browser, or installed-LAN acceptance substitute.
"""
import datetime
import hashlib
import http.client
import http.server
import ipaddress
import json
import os
from pathlib import Path
import shutil
import socket
import ssl
import struct
import subprocess
import sys
import time
from urllib.parse import urlsplit

NGINX = 'nginx:1.28.0-alpine@sha256:30f1c0d78e0ad60901648be663a710bdadf19e4c10ac6782c235200619158284'
UPSTREAM = 'python@sha256:2d9aefe2fef018a7eb2c13064c89c71929800fd2e5dccdbf52ea5da5bb8d929a'
LABEL = 'com.rowad.qualification.production-nginx'
PDF = b'%PDF-1.4\n1 0 obj<</Type/Catalog>>endobj\n%%EOF\n'


class Upstream(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def log_message(self, *_):
        pass

    def body_length(self):
        total = 0
        if self.headers.get('Transfer-Encoding', '').lower() == 'chunked':
            while True:
                size = int(self.rfile.readline().strip().split(b';')[0], 16)
                if not size:
                    self.rfile.readline()
                    break
                total += len(self.rfile.read(size))
                self.rfile.read(2)
        else:
            left = int(self.headers.get('Content-Length', 0))
            while left:
                data = self.rfile.read(min(left, 65536))
                if not data:
                    break
                total += len(data)
                left -= len(data)
                if self.path == '/api/v1/uploads?stream=1':
                    Path('/tmp/first-byte.json').write_text(json.dumps({'bytes': total}))
        return total

    def respond(self, status, body, headers=None):
        self.send_response(status)
        self.send_header('Content-Length', str(len(body)))
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.end_headers()
        if self.command != 'HEAD':
            self.wfile.write(body)
            self.wfile.flush()

    def do_POST(self):
        self.handle_request()

    def do_HEAD(self):
        self.handle_request()

    def do_GET(self):
        self.handle_request()

    def handle_request(self):
        length = self.body_length()
        route = urlsplit(self.path).path
        if route == '/api/v1/events' and 'echo=1' not in self.path:
            self.send_response(200)
            self.send_header('Content-Type', 'text/event-stream')
            self.send_header('Cache-Control', 'no-store')
            self.send_header('Connection', 'close')
            self.end_headers()
            try:
                self.wfile.write(b'id: 1\nevent: ready\ndata: fixture\n\n')
                self.wfile.flush()
                time.sleep(20)
                self.wfile.write(b': heartbeat\n\n')
                self.wfile.flush()
                time.sleep(2)
                self.wfile.write(b'id: 2\ndata: fixture-complete\n\n')
                self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError):
                pass
            self.close_connection = True
        elif route == '/api/v1/fixture.pdf':
            self.respond(200, PDF, {'Content-Type': 'application/pdf',
                                   'Content-Disposition': 'inline; filename="fixture.pdf"',
                                   'Cache-Control': 'no-store'})
        elif route == '/api/v1/fixture-error':
            self.respond(503, b'fixture unavailable', {'Content-Type': 'text/plain'})
        else:
            self.respond(200, json.dumps({'method': self.command, 'path': self.path,
                         'bodyBytes': length, 'headers': dict(self.headers)}).encode(),
                         {'Content-Type': 'application/json'})


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def no_links(path):
    for part in [path, *path.parents]:
        if part.is_symlink() or (part.exists() and getattr(part.stat(), 'st_file_attributes', 0) & 0x400):
            raise RuntimeError('Linked fixture/input refused')


def qualification_passes(record):
    return ('infrastructureError' not in record and len(record['cases']) == 19
            and all(c['state'] == 'PASS' for c in record['cases'])
            and not record['findings'] and not record['cleanupErrors']
            and record['existingResourcesUnchanged'] and record['syntheticTlsFilesRemoved'])


def harness_guards():
    baseline = dict(cases=[{'state': 'PASS'} for _ in range(19)], findings=[],
                    cleanupErrors=[], existingResourcesUnchanged=True, syntheticTlsFilesRemoved=True)
    assert qualification_passes(baseline)
    for changes in ({'infrastructureError': ''}, {'infrastructureError': 'failure'},
                    {'cases': []}, {'cases': [{'state': 'FAIL'}]*19}, {'findings': ['open']},
                    {'cleanupErrors': ['failed']}, {'existingResourcesUnchanged': False},
                    {'syntheticTlsFilesRemoved': False}):
        assert not qualification_passes({**baseline, **changes}), 'Incomplete evidence accepted'
    return 9


def run(repo, root):
    from cryptography import x509
    from cryptography.x509.oid import NameOID
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import rsa

    repo, root = Path(repo).resolve(strict=True), Path(root).resolve(strict=True)
    expected_parent = Path('C:/RowadBuildCache/disposable/production-nginx').resolve(strict=True)
    assert root.parent == expected_parent and len(root.name) == 32
    assert (root / 'ROWAD_PRODUCTION_NGINX.marker').read_text().strip() == root.name
    for path in (repo, root, root / 'private-secrets'):
        no_links(path)
    docker_exe = r'C:\Program Files\Docker\Docker\resources\bin\docker.exe'
    record = dict(schemaVersion=1, instruction=135, state='RUNNING', fixtureRoot=str(root),
                  runId=root.name, scope='EXACT_NGINX_SYNTHETIC_UPSTREAM_EXISTING_DIST',
                  productionTouched=False, launchApproved=False, configurationAdapted=False,
                  installedApplication='NOT_RUN', installedLanClient='NOT_RUN',
                  realPdfRenderer='NOT_RUN', browserExecution='NOT_RUN',
                  frontendBuildProvenance='EXISTING_DIST_NOT_RELEASE_QUALIFIED',
                  harnessGuardCases=harness_guards(), cases=[], commands=[], findings=[])
    resources = []
    snapshot_before = None

    def require(condition, message):
        if not condition:
            raise AssertionError(message)

    def save():
        (root / 'result.json').write_text(json.dumps(record, indent=2), encoding='utf-8')

    def docker(*args):
        result = subprocess.run([docker_exe, *args], capture_output=True, text=True, timeout=120)
        record['commands'].append({'args': list(args), 'exitCode': result.returncode})
        if result.returncode:
            raise RuntimeError('Docker command failed: ' + ' '.join(args[:3]) + ': ' + result.stderr[-1200:])
        return result.stdout.strip()

    def snapshot():
        # Selected metadata only, never container environment or complete inspect.
        return {kind: sorted(docker(*args).splitlines()) for kind, args in (
            ('containers', ('ps', '-aq')), ('networks', ('network', 'ls', '-q')),
            ('volumes', ('volume', 'ls', '-q')))}

    def own(kind, name, *args):
        docker(*args)
        resources.append((kind, name))
        return name

    def case(name, fn):
        started = time.monotonic()
        try:
            facts = fn() or {}
            record['cases'].append(dict(name=name, state='PASS', facts=facts,
                                        durationSeconds=round(time.monotonic()-started, 3)))
            print('PASS ' + name, flush=True)
        except Exception as exc:
            record['cases'].append(dict(name=name, state='FAIL', error=str(exc),
                                        durationSeconds=round(time.monotonic()-started, 3)))
            print('FAIL ' + name + ': ' + str(exc), flush=True)
        save()

    try:
        config = repo / 'deployment/nginx/production.conf'
        assets = repo / 'frontend/dist'
        files = [config, Path(__file__), repo / 'tests/release/production-nginx.Tests.ps1',
                 repo / 'deployment/web.Dockerfile', repo / 'deployment/compose.yaml',
                 repo / 'backend/src/main/java/com/rowad/identity/LoginThrottle.java']
        files += sorted(p for p in assets.rglob('*') if p.is_file())
        for path in files:
            no_links(path)
        inputs = [{'path': p.relative_to(repo).as_posix(), 'sha256': sha(p)} for p in files]
        record['sourceInputs'] = inputs
        shutil.copyfile(config, root / 'production.conf')
        shutil.copytree(assets, root / 'web')
        shutil.copyfile(__file__, root / 'upstream.py')
        private = root / 'private-secrets'
        key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, 'Isolated production Nginx contract fixture')])
        now = datetime.datetime.now(datetime.timezone.utc)
        cert = (x509.CertificateBuilder().subject_name(subject).issuer_name(subject)
                .public_key(key.public_key()).serial_number(x509.random_serial_number())
                .not_valid_before(now-datetime.timedelta(minutes=1))
                .not_valid_after(now+datetime.timedelta(days=2))
                .add_extension(x509.SubjectAlternativeName([x509.DNSName('localhost'),
                     x509.IPAddress(ipaddress.ip_address('127.0.0.1'))]), critical=False)
                .sign(key, hashes.SHA256()))
        (private / 'fullchain.pem').write_bytes(cert.public_bytes(serialization.Encoding.PEM))
        (private / 'privkey.pem').write_bytes(key.private_bytes(serialization.Encoding.PEM,
            serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
        record['images'] = []
        for ref in (NGINX, UPSTREAM):
            info = json.loads(docker('image', 'inspect', ref, '--format', '{{json .}}'))
            record['images'].append({'reference': ref, 'id': info['Id'], 'repoDigests': info['RepoDigests']})
        snapshot_before = snapshot()
        prefix = 'rowad-nginx-' + root.name
        # Production's application network is a bridge; only its database network
        # is internal. Docker suppresses published ports on an internal-only net.
        network = own('network', prefix, 'network', 'create', '--label', LABEL+'='+root.name, prefix)
        upstream = own('container', prefix+'-app', 'create', '--pull=never', '--label', LABEL+'='+root.name,
            '--network', network, '--network-alias', 'app', '--user', '101:101', '--read-only',
            '--cap-drop', 'ALL', '--security-opt', 'no-new-privileges:true', '--memory', '128m',
            '--pids-limit', '64', '--tmpfs', '/tmp:rw,nosuid,nodev,size=8m,uid=101,gid=101,mode=0700',
            '--mount', f'type=bind,src={root / "upstream.py"},dst=/fixture.py,readonly',
            '--name', prefix+'-app', UPSTREAM, 'python', '-u', '/fixture.py', '--upstream')
        docker('start', upstream)
        web = own('container', prefix+'-web', 'create', '--pull=never', '--label', LABEL+'='+root.name,
            '--network', network, '--user', '101:101', '--read-only', '--cap-drop', 'ALL',
            '--security-opt', 'no-new-privileges:true', '--memory', '128m', '--pids-limit', '64',
            '--publish', '127.0.0.1::8443', '--entrypoint', 'nginx',
            '--mount', f'type=bind,src={root / "production.conf"},dst=/etc/nginx/conf.d/default.conf,readonly',
            '--mount', f'type=bind,src={root / "web"},dst=/usr/share/nginx/html,readonly',
            '--mount', f'type=bind,src={private},dst=/etc/rowad/tls,readonly',
            '--tmpfs', '/tmp:rw,nosuid,nodev,size=16m,uid=101,gid=101,mode=0700',
            '--tmpfs', '/var/cache/nginx:rw,nosuid,nodev,size=32m,uid=101,gid=101,mode=0700',
            '--tmpfs', '/var/run:rw,nosuid,nodev,size=8m,uid=101,gid=101,mode=0700',
            '--name', prefix+'-web', NGINX, '-g', 'daemon off;')
        docker('start', web)
        bindings = json.loads(docker('inspect', web, '--format', '{{json .NetworkSettings.Ports}}'))
        record['observedPortBindings'] = bindings
        binding = bindings['8443/tcp']
        require(binding and len(binding) == 1 and binding[0]['HostIp'] == '127.0.0.1',
                'Fixture HTTPS mapping not active on loopback: '+repr(bindings))
        port = int(binding[0]['HostPort'])
        record['loopbackEndpoint'] = f'https://127.0.0.1:{port}'
        context = ssl.create_default_context(cafile=str(private / 'fullchain.pem'))
        assert context.check_hostname and context.verify_mode == ssl.CERT_REQUIRED

        def connection(ctx=context):
            return http.client.HTTPSConnection('127.0.0.1', port, context=ctx, timeout=35)

        def request(method, path, body=None, headers=None, chunked=False):
            conn = connection()
            try:
                conn.request(method, path, body=body, headers=headers or {}, encode_chunked=chunked)
                response = conn.getresponse()
                data = response.read()
                return response.status, {k.lower(): v for k, v in response.getheaders()}, data
            finally:
                conn.close()

        for attempt in range(40):
            try:
                if request('GET', '/')[0] == 200:
                    break
            except (OSError, http.client.HTTPException):
                pass
            time.sleep(.25)
        else:
            raise RuntimeError('Isolated Nginx did not become ready')

        def headers_ok(headers):
            for k, v in {'x-content-type-options': 'nosniff', 'x-frame-options': 'DENY',
                         'referrer-policy': 'no-referrer',
                         'permissions-policy': 'camera=(), microphone=(), geolocation=()'}.items():
                require(headers.get(k) == v, 'Missing/changed security header: '+k)

        def config_check():
            digest = docker('exec', web, 'sha256sum', '/etc/nginx/conf.d/default.conf').split()[0]
            require(digest == sha(config), 'Running configuration differs from exact production source')
            result = subprocess.run([docker_exe, 'exec', web, 'nginx', '-T'], capture_output=True, text=True)
            require(result.returncode == 0, 'nginx -T failed')
            (root / 'effective-nginx.txt').write_text(result.stdout + result.stderr)
            version = subprocess.run([docker_exe, 'exec', web, 'nginx', '-v'], capture_output=True, text=True)
            require(version.returncode == 0, 'Nginx version check failed')
            record['nginxVersion'] = (version.stdout + version.stderr).strip()
            return {'sourceSha256': digest, 'syntaxExitCode': result.returncode, 'configurationAdapted': False}
        case('exact production config hash and native nginx syntax', config_check)

        def tls_negative():
            try:
                request_context = ssl.create_default_context()
                conn = connection(request_context)
                try:
                    conn.request('GET', '/')
                finally:
                    conn.close()
            except ssl.SSLCertVerificationError:
                pass
            else:
                raise AssertionError('Untrusted fixture certificate accepted')
            try:
                with socket.create_connection(('127.0.0.1', port), timeout=5) as sock:
                    context.wrap_socket(sock, server_hostname='wrong.invalid')
            except ssl.SSLCertVerificationError:
                return {'untrustedCertificateRejected': True, 'wrongHostnameRejected': True}
            raise AssertionError('Wrong TLS hostname accepted')
        case('strict TLS rejects untrusted CA and incorrect hostname', tls_negative)

        def routing():
            observations = []
            for method in ('GET', 'POST'):
                status, headers, data = request(method, '/api/v1/fixture?query=preserved', b'fixture' if method == 'POST' else None)
                body = json.loads(data)
                require(status == 200 and body['path'] == '/api/v1/fixture?query=preserved' and body['method'] == method, 'API path/method/query changed or SPA returned')
                require('access-control-allow-origin' not in headers, 'Unexpected CORS grant')
                headers_ok(headers)
                observations.append({'method': method, 'status': status, 'path': body['path']})
            for path in ('/api', '/api/unknown', '/api/v1/internal', '/api/v1/diagnostics', '/internal/maintenance', '/actuator/health'):
                status, headers, _ = request('GET', path)
                require(status == 404, 'Private/unversioned route not denied: '+path)
                headers_ok(headers)
            return {'api': observations, 'deniedPaths': 6}
        case('same-origin API method/query routing and private route denials', routing)

        def html():
            for path in ('/', '/index.html', '/orders/fixture-deep-link'):
                status, headers, data = request('GET', path)
                require(status == 200 and data == (assets / 'index.html').read_bytes(), 'SPA fallback/index bytes differ')
                headers_ok(headers)
                require('no-store' in headers.get('cache-control', ''), 'HTML may be stale cached')
                require("connect-src 'self'" in headers.get('content-security-policy', ''), 'Missing same-origin CSP')
            return {'paths': 3, 'htmlSha256': sha(assets / 'index.html')}
        case('root and deep links preserve HTML bytes CSP and no-store', html)

        def static_assets():
            rows = []
            mime_gaps = []
            types = {'.js': ('javascript',), '.css': ('text/css',), '.ttf': ('font/ttf', 'application/x-font-ttf'),
                     '.wav': ('audio/wav',), '.png': ('image/png',), '.svg': ('image/svg+xml',)}
            for p in sorted((assets / 'assets').rglob('*')):
                if not p.is_file() or p.suffix not in types:
                    continue
                path = '/' + p.relative_to(assets).as_posix()
                status, headers, data = request('GET', path)
                require(status == 200 and hashlib.sha256(data).hexdigest() == sha(p), 'Static byte mismatch: '+path)
                if not any(t in headers.get('content-type', '') for t in types[p.suffix]):
                    mime_gaps.append({'path': path, 'observedContentType': headers.get('content-type'),
                                      'expectedContentTypes': types[p.suffix]})
                headers_ok(headers)
                if p.suffix == '.wav':
                    require('no-store' in headers.get('cache-control', ''), 'Sound no-store missing')
                rows.append({'path': path, 'sha256': sha(p), 'contentType': headers.get('content-type')})
            require(set(types) <= {Path(r['path']).suffix for r in rows}, 'Missing JS/CSS/font/sound/logo fixture coverage')
            for path in ('/assets/missing.js', '/assets/sounds/missing.wav'):
                status, headers, _ = request('GET', path)
                require(status == 404, 'Missing asset incorrectly receives SPA HTML')
                headers_ok(headers)
            record['staticAssetObservations'] = rows
            if mime_gaps:
                record['findings'].append({'id': 'C135-R02', 'state': 'REVIEW_REQUIRED',
                    'summary': 'Local TTF files are served as generic octet-stream rather than a font MIME type',
                    'observations': mime_gaps, 'browserFontFailureProven': False,
                    'browserFontVerification': 'NOT_RUN'})
            require(not mime_gaps, 'Asset MIME gaps require review: '+json.dumps(mime_gaps))
            return {'assets': rows, 'missingAssetDenials': 2, 'releaseProvenanceVerified': False}
        case('existing JS CSS fonts logos and sounds exact bytes MIME and missing-file behavior', static_assets)

        def body_boundary(path, limit):
            status, headers, data = request('POST', path, b'x' * limit, {'Content-Type': 'application/octet-stream'})
            require(status == 200 and json.loads(data)['bodyBytes'] == limit, 'Exact limit was not forwarded')
            headers_ok(headers)
            conn = connection()
            try:
                conn.putrequest('POST', path)
                conn.putheader('Content-Length', str(limit+1))
                conn.endheaders()
                response = conn.getresponse()
                response.read()
                require(response.status == 413, 'Over-limit headers did not yield 413')
                headers_ok({k.lower(): v for k, v in response.getheaders()})
            finally:
                conn.close()
            return {'acceptedBytes': limit, 'rejectedContentLength': limit+1, 'rejectedStatus': 413}
        case('general API exact 2000000-byte and over-limit boundary', lambda: body_boundary('/api/v1/fixture', 2000000))
        case('exact upload route 21000000-byte and over-limit boundary', lambda: body_boundary('/api/v1/uploads', 21000000))
        case('upload trailing slash retains smaller general limit', lambda: body_boundary('/api/v1/uploads/', 2000000))

        def chunked():
            observations = []
            for size, expected in ((2000000, 200), (2000001, 413)):
                chunks = (b'x' * min(16384, size-start) for start in range(0, size, 16384))
                status, headers, data = request('POST', '/api/v1/fixture', chunks, {'Content-Type': 'application/octet-stream'}, True)
                require(status == expected, 'Chunked request bypassed or tightened byte limit')
                if status == 200:
                    require(json.loads(data)['bodyBytes'] == size, 'Chunked body altered')
                headers_ok(headers)
                observations.append({'bytes': size, 'status': status})
            return {'observations': observations}
        case('chunked API body cannot bypass general byte limit', chunked)

        def pdf():
            status, headers, data = request('GET', '/api/v1/fixture.pdf')
            require(status == 200 and data == PDF, 'PDF upstream bytes altered')
            require(headers.get('content-type') == 'application/pdf' and 'inline;' in headers.get('content-disposition', ''), 'PDF response headers changed')
            require(headers.get('cache-control') == 'no-store', 'PDF cache policy changed')
            headers_ok(headers)
            return {'sha256': hashlib.sha256(data).hexdigest(), 'syntheticPdfOnly': True, 'realRenderer': 'NOT_RUN'}
        case('synthetic PDF binary content type disposition and cache preservation', pdf)

        def errors():
            status, headers, data = request('GET', '/api/v1/fixture-error')
            require(status == 503 and data == b'fixture unavailable', 'Upstream error was replaced with SPA')
            headers_ok(headers)
            require('nginx/' not in headers.get('server', ''), 'Nginx version disclosed')
            return {'upstreamStatus': status}
        case('upstream errors preserve status and security headers', errors)

        def stream():
            conn = connection()
            try:
                started = time.monotonic()
                conn.request('GET', '/api/v1/events', headers={'Accept': 'text/event-stream', 'Accept-Encoding': 'gzip'})
                response = conn.getresponse()
                headers = {k.lower(): v for k, v in response.getheaders()}
                require(response.status == 200 and headers.get('content-type') == 'text/event-stream', 'SSE MIME/status wrong')
                require(headers.get('x-accel-buffering') == 'no' and not headers.get('content-encoding'), 'SSE buffering/compression enabled')
                headers_ok(headers)
                frames, times = [], []
                for _ in range(3):
                    frame = b''
                    while not frame.endswith(b'\n\n'):
                        line = response.readline()
                        require(bool(line), 'SSE prematurely closed')
                        frame += line
                    frames.append(frame.decode())
                    times.append(round(time.monotonic()-started, 3))
                require(times[0] < 3 and 18 <= times[1] < 23 and times[2]-times[1] >= 1, 'SSE frames buffered or heartbeat timing changed')
                require('heartbeat' in frames[1] and 'fixture-complete' in frames[2], 'SSE frames altered')
                return {'frameArrivalSeconds': times, 'fixtureHeartbeatSeconds': 20, 'frames': frames, 'realEventReplay': 'NOT_RUN'}
            finally:
                conn.close()
        case('SSE immediate frame 20-second heartbeat and subsequent frame stream separately', stream)

        for route in ('/api/v1/fixture', '/api/v1/uploads', '/api/v1/events?echo=1'):
            def forwarding(route=route):
                conn = connection()
                try:
                    spoof = {'X-Real-IP': '203.0.113.199', 'X-Forwarded-For': '203.0.113.199',
                             'X-Forwarded-Host': 'evil.invalid', 'X-Forwarded-Proto': 'http',
                             'X-Forwarded-Port': '81'}
                    conn.request('GET', route, headers=spoof)
                    response = conn.getresponse()
                    require(response.status == 200, 'Header echo upstream not reached')
                    received = {k.lower(): v for k, v in json.loads(response.read())['headers'].items()}
                    tcp = docker('exec', web, 'cat', '/proc/net/tcp')
                    peers = []
                    for line in tcp.splitlines()[1:]:
                        fields = line.split()
                        if fields[1].endswith(':20FB') and fields[3] == '01':
                            peers.append(socket.inet_ntoa(struct.pack('<I', int(fields[2].split(':')[0], 16))))
                    require(len(peers) == 1, 'Independent active Nginx socket peer ambiguous')
                    peer = peers[0]
                    for key in ('x-real-ip', 'x-forwarded-for'):
                        require(received[key] == peer, 'Attacker address survived '+key)
                    require(received['x-forwarded-proto'] == 'https' and received['x-forwarded-port'] == '443', 'Scheme/production port spoof survived')
                    require(received['x-forwarded-host'] == f'127.0.0.1:{port}', 'Forwarded host spoof survived')
                    return {'path': route, 'actualNginxSocketPeer': peer, 'headers': received}
                finally:
                    conn.close()
            case('overwrites spoofed X forwarding headers at '+route, forwarding)

            def standard_forwarded(route=route):
                attack = 'for=203.0.113.199;host=evil.invalid;proto=http'
                status, _, data = request('GET', route, headers={'Forwarded': attack})
                received = {k.lower(): v for k, v in json.loads(data)['headers'].items()}
                require(status == 200, 'Forwarded echo failed')
                if received.get('forwarded') == attack:
                    record['findings'].append({'id': 'C135-R01', 'path': route, 'state': 'OPEN',
                         'summary': 'Attacker standard Forwarded header reaches upstream unchanged',
                         'receivedForwarded': attack, 'historicalFinding': 'C46-R01',
                         'actualApplicationThrottleRetest': 'NOT_RUN'})
                require(received.get('forwarded') != attack, 'Standard Forwarded spoof survived unchanged; C135-R01 remains launch-blocking')
            case('rejects attacker standard Forwarded at '+route, standard_forwarded)

        case('all selected source and asset bytes unchanged', lambda: require(
            all(sha(repo / p['path']) == p['sha256'] for p in inputs), 'Source inputs changed during test'))
    except Exception as exc:
        record['infrastructureError'] = type(exc).__name__ + ': ' + str(exc)
        print('ERROR ' + record['infrastructureError'], flush=True)
    finally:
        errors = []
        for kind, name in reversed(resources):
            try:
                if kind == 'container':
                    owned_label = docker('inspect', name, '--format', '{{index .Config.Labels "'+LABEL+'"}}')
                    require(owned_label == root.name, 'Refuse removing unowned container')
                    # Safe fixture logs contain no credentials or private key bytes.
                    log = subprocess.run([docker_exe, 'logs', name], capture_output=True, text=True)
                    (root / (name+'-container.log')).write_text(log.stdout+log.stderr)
                    docker('rm', '-f', name)
                else:
                    owned_label = docker('network', 'inspect', name, '--format', '{{index .Labels "'+LABEL+'"}}')
                    if owned_label != root.name:
                        raise RuntimeError('Refuse removing unowned network')
                    docker('network', 'rm', name)
            except Exception as exc:
                errors.append(str(exc))
        private = root / 'private-secrets'
        for name in ('privkey.pem', 'fullchain.pem'):
            path = private / name
            no_links(path)
            path.unlink(missing_ok=True)
        record['syntheticTlsFilesRemoved'] = not any(private.iterdir())
        record['cleanupErrors'] = errors
        record['ownedResourcesRemoved'] = not errors
        record['existingResourcesUnchanged'] = snapshot_before is not None and snapshot() == snapshot_before
        record['passingCases'] = sum(c['state'] == 'PASS' for c in record['cases'])
        record['failingCases'] = sum(c['state'] == 'FAIL' for c in record['cases'])
        record['state'] = ('PASS_SCOPED_NGINX_CONTRACT' if qualification_passes(record) else 'FAIL_OR_OPEN_FINDING')
        record['completedAtUtc'] = datetime.datetime.now(datetime.timezone.utc).isoformat()
        save()
    return 0 if record['state'] == 'PASS_SCOPED_NGINX_CONTRACT' else 1


if __name__ == '__main__':
    if sys.argv[1:] == ['--upstream']:
        http.server.ThreadingHTTPServer(('0.0.0.0', 8080), Upstream).serve_forever()
    elif sys.argv[1:] == ['--self-test']:
        print('PASS '+str(harness_guards())+' qualification-result guards')
    elif len(sys.argv) == 4 and sys.argv[1] == '--run':
        sys.exit(run(sys.argv[2], sys.argv[3]))
    else:
        raise SystemExit('Use --run <repository> <owned-fixture> or --upstream')
