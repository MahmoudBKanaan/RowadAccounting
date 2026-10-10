"""Isolated real TLS handshakes; no OS trust changes or validation bypass."""
import argparse
import json
import socket
import ssl
import threading
from pathlib import Path


def handshake(name, server_dir, ca_file, hostname, expected):
    server = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    server.minimum_version = ssl.TLSVersion.TLSv1_2
    server.load_cert_chain(str(server_dir / "fullchain.pem"), str(server_dir / "privkey.pem"))
    listener = socket.socket()
    listener.bind(("127.0.0.1", 0))
    listener.listen(1)
    listener.settimeout(10)
    port = listener.getsockname()[1]
    server_errors = []

    def serve():
        try:
            with listener:
                conn, _ = listener.accept()
                with conn:
                    conn.settimeout(10)
                    with server.wrap_socket(conn, server_side=True) as secure:
                        secure.sendall(b"rowad-tls-renewal-fixture")
        except (ssl.SSLError, ConnectionResetError):
            # A failed client validation terminates its test handshake.
            pass
        except Exception as error:
            server_errors.append(type(error).__name__)

    thread = threading.Thread(target=serve, daemon=True)
    thread.start()
    client = ssl.create_default_context(cafile=str(ca_file))
    assert client.check_hostname and client.verify_mode == ssl.CERT_REQUIRED
    accepted = False
    rejection = None
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=10) as conn:
            with client.wrap_socket(conn, server_hostname=hostname) as secure:
                accepted = secure.recv(100) == b"rowad-tls-renewal-fixture"
    except ssl.SSLCertVerificationError as error:
        rejection = error.verify_code
    finally:
        thread.join(12)
    if thread.is_alive() or server_errors or accepted != expected or (not expected and rejection is None):
        raise AssertionError(f"TLS case failed: {name}; accepted={accepted}; server={server_errors}")
    return {"name": name, "result": "PASS", "accepted": accepted, "verifyCode": rejection,
            "hostnameValidation": True, "certificateValidation": "CERT_REQUIRED"}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("root", type=Path)
    args = parser.parse_args()
    root = args.root
    old_ca = root / "original/public/rowad-local-ca.crt"
    new_ca = root / "rollover/public/rowad-local-ca.crt"
    cases = [
        handshake("original leaf with original CA", root / "original/server", old_ca, "192.168.1.3", True),
        handshake("renewed leaf with unchanged client CA", root / "candidate/server", old_ca, "192.168.1.3", True),
        handshake("renewed leaf rejected by wrong CA", root / "candidate/server", new_ca, "192.168.1.3", False),
        handshake("renewed leaf rejected for wrong access IP", root / "candidate/server", old_ca, "192.168.1.4", False),
        handshake("rollover leaf rejected before new CA trust", root / "rollover/server", old_ca, "192.168.1.3", False),
        handshake("rollover leaf accepted with new CA trust", root / "rollover/server", new_ca, "192.168.1.3", True),
    ]
    result = {"result": "PASS", "scope": "ISOLATED_LOOPBACK_TLS_CLIENTS", "cases": cases,
              "osTrustChanged": False, "browserTrustVerified": False}
    (root / "client-result.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    print(f"PASS {len(cases)} strict TLS client checks; installed-client/browser acceptance NOT RUN")


if __name__ == "__main__":
    main()
