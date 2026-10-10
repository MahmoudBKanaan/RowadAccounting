"""Generate a two-day loopback certificate only inside an owned test fixture."""
from pathlib import Path
import datetime, ipaddress, sys
from cryptography import x509
from cryptography.x509.oid import NameOID
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa

root = Path(sys.argv[1]).resolve(strict=True)
assert root.parent == Path('C:/RowadBuildCache/disposable/catalog-commercial-config').resolve(strict=True)
assert root.name == (root / 'ROWAD_CATALOG_COMMERCIAL.marker').read_text(encoding='utf-8-sig').strip()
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

