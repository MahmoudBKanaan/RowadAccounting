"""Generate a two-day loopback certificate only inside an owned test fixture."""
from pathlib import Path
import datetime, ipaddress, sys
from cryptography import x509
from cryptography.x509.oid import NameOID
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa

root = Path(sys.argv[1]).resolve(strict=True)
assert root.parent == Path('C:/RowadBuildCache/disposable/financial-action-boundaries').resolve(strict=True)
assert root.name == (root / 'ROWAD_FINANCIAL_ACTION_BOUNDARIES.marker').read_text(encoding='utf-8-sig').strip()
destination = root / 'private-secrets' / 'tls'
destination.mkdir(exist_ok=False)
key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, 'Rowad isolated proxy test')])
now = datetime.datetime.now(datetime.timezone.utc)
certificate = (x509.CertificateBuilder().subject_name(subject).issuer_name(subject)
    .public_key(key.public_key()).serial_number(x509.random_serial_number())
    .not_valid_before(now-datetime.timedelta(minutes=1)).not_valid_after(now+datetime.timedelta(days=2))
    .add_extension(x509.SubjectAlternativeName([x509.IPAddress(ipaddress.ip_address('127.0.0.1')),
        x509.DNSName('localhost')]), critical=False).sign(key, hashes.SHA256()))
(destination / 'fullchain.pem').write_bytes(certificate.public_bytes(serialization.Encoding.PEM))
(destination / 'privkey.pem').write_bytes(key.private_bytes(serialization.Encoding.PEM,
    serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
print('PASS generated isolated loopback certificate; no production TLS input used.')


# Synthetic fixture artwork, not production rights approval or customer artwork.
from PIL import Image
import hashlib
art=root/'synthetic-art';art.mkdir(exist_ok=False)
lines=[]
for name,color in [('a',(0,60,180)),('b',(190,30,120))]:
 p=art/(name+'.png');Image.new('RGB',(64,64),color).save(p)
 lines.append(hashlib.sha256(p.read_bytes()).hexdigest()+' FULL_COLOR')
(art/'approved.txt').write_text('\n'.join(lines)+'\n',encoding='utf-8')
print('PASS generated two test-only PNGs and exact-checksum isolated approval list.')
