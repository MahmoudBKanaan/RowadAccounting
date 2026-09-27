# Certificate for Rowad operating PCs

Copy `rowad-local-ca.crt` from this folder to each approved Windows PC that will
open the production app at `https://192.168.1.3/`. This is the **public local CA
certificate**. It contains no password or private key. Do not copy the server key
or `rowad-local-ca.pfx` to a client PC.

Before installing, compare the certificate's SHA-256 fingerprint with `caSha256`
in the host's protected `C:\RowadData\config\pki-public\issuance.json` through a
separate trusted channel. On the client PC, this PowerShell command displays the
fingerprint:

```powershell
$cert = Get-PfxCertificate -FilePath '.\rowad-local-ca.crt'
[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($cert.RawData))
```

After the fingerprint matches, an administrator can install the certificate in
an elevated PowerShell window:

```powershell
Import-Certificate -FilePath '.\rowad-local-ca.crt' -CertStoreLocation Cert:\LocalMachine\Root
```

Then open `https://192.168.1.3/` and check that the browser shows no certificate
warning. The production web service must be running with its issued LAN server
certificate; installing the CA alone does not start or expose the app on the LAN.
The current `https://localhost:8443/` development app uses a different certificate
and cannot be accessed from other PCs.

To refresh this public copy after a CA rotation, run
`deployment/scripts/Export-OperatingPcCertificate.ps1` on the host. Never add
private keys or a CA recovery password to this folder.
