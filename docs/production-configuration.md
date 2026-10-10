# Protected production configuration

Instruction 116 prepares host files and verifies their consistency. Preparation
does not start the application, initialize a database, issue certificates or
approve a release. The current host is `PREPARED_NOT_READY`; see
[the recorded verification](evidence/116-production-configuration.json).

Run from PowerShell 7.3 or later under the designated hosting identity:

```powershell
pwsh -NoProfile -File .\deployment\scripts\Initialize-ProductionHostFiles.ps1 `
  -ReservationRecordPath 'C:\Users\Neo\Desktop\Accounting App\production-records\PRODUCTION_LAN_ADDRESS_TARGET.json'
```

The protected `C:\RowadData` root must already exist. Its ACL and every managed
directory must grant FullControl only to the hosting identity, SYSTEM and
Administrators, with directory inheritance disabled. Files receive a restricted
DACL before secret bytes are written and are flushed before atomic replacement.
Local non-cloud paths are required; junctions and other reparse points are
rejected. The script refuses preparation over an active installation marker,
active release/configuration or existing `rowad_pgdata` volume. Docker must be
available for the read-only volume check. Use verification for an existing host;
this preparer is not a database recovery or credential rotation tool.

## Files prepared

| Protected location under `C:\RowadData` | Purpose |
| --- | --- |
| `secrets\app.env` | Three generated secrets plus explicit nonsecret production settings from `runtime.env.example` |
| `secrets\postgres-admin-password.txt` | PostgreSQL administrator password |
| `secrets\backup-db-password.txt` | Dedicated `rowad_backup` password |
| `secrets\backup-repository-password.txt` | Future encrypted backup repository password |
| `config\upload-policy.properties` | Reconciled extension policy; opaque ZIP disabled initially |
| `config\approved-logos.txt` | Approval manifest template; the initial comments approve no artwork |
| `config\production-preparation\runtime.env` | Nonsecret Linux container settings |
| `config\production-preparation\production.env` | Windows bind paths, candidate IP/port and approved image fields |
| `config\production-preparation\setup.pending.json` | Setup draft with missing approval/manager fields represented as null |
| `config\production-preparation\configuration-status.json` | Verification details with no secret values or secret hashes |

Six independent 384-bit hexadecimal secrets are generated using the OS CSPRNG.
Reruns preserve them. Existing three-secret `app.env` files can be reconciled
without rotation. Duplicate keys, unexpected settings, development overrides,
malformed/reused secrets or broad ACLs stop preparation. Existing upload/logo
files are preserved. Credentials remain local and are never printed, copied from
development accounts or included in a release archive.

The canonical application database is **`rowad`**, admin database **`postgres`**,
external volume **`rowad_pgdata`**, and roles **`rowad_migrator`**, **`rowad_runtime`**
and **`rowad_backup`**. Verification checks these against Compose and setup source.
This does not authenticate against an initialized production database.

Windows upload/report/log/status/command directories are created under
`C:\RowadData`. Container paths remain `/var/lib/rowad/...`, `/etc/rowad/...` and
`/var/log/rowad`. Multipart staging is inside `uploads\multipart-temp`. Compose
mounts status read-only to the app and backup commands read/write. Scratch files
verify operator writes and are removed. No worker success/status manifests or
maintenance commands are fabricated. Existing unrelated status records remain.
Actual Linux container UID access still requires deployment qualification.

## Limits and pending prerequisites

The upload limit is **20,000,000 bytes per file** and **21,000,000 bytes per
request**, checked against backend configuration, Java policy and Nginx. The
starter list contains 49 permitted extensions; executable/script extensions
remain denied. Any agency-specific expansion needs its own review.

Storage retains the existing baseline: 50,000,000,000 bytes host reserve,
21,474,836,480 bytes backup forecast, 10,737,418,240 bytes database budget and
1,048,576 bytes database admission forecast. The host must have a fixed local
NTFS disk with at least 245 GiB free. These values are explicit initial settings;
agency workload forecasts and Docker-mounted capacity measurements remain
unqualified. The planned repository is the actual local Windows Desktop plus
`نسخ_رواد_الاحتياطية`; preparation does not initialize that repository or tasks.

`192.168.1.3:443` is a candidate bound address, not proof of reservation. The
checker requires one Private IPv4 interface with `/24`, plus a supplied record
confirming exclusive allocation to this host's MAC and conflict resolution. Reading
that record does not independently audit the router. The current interface is
Public and the reservation record explicitly remains unresolved. No adapter,
router or firewall settings are changed by preparation.

Production TLS is currently absent. When supplied, verification checks protected
server-only files, matching certificate/key, IP SAN, server-auth chain to the
specified public CA, validity/renewal margins and issuance fingerprints against
certificate DER bytes. It does not establish client trust or verify the served
certificate; those need a running approved deployment. CA issuance remains
dependent on verified address allocation.

No independently approved current final bundle or production manager identity
was provided. The draft leaves those fields null and app/web image references
blank. Compose rendering with this draft correctly fails at its required image
gate. Historical development archives do not fill that gap. When approval is
available, supply `-ApprovedBundlePath` and `-ApprovedManifestSha256` together;
the hash must come from independent approval. Supply `-ManagerUsername` and
`-ManagerDisplayName` together for the chosen production manager. The preparer
verifies the final bundle, immutable identities and loaded images rather than
substituting tags or a developer cache.

## Verify and complete later

```powershell
pwsh -NoProfile -File .\deployment\scripts\Initialize-ProductionHostFiles.ps1 `
  -VerifyOnly -RequireReady `
  -ReservationRecordPath 'C:\Users\Neo\Desktop\Accounting App\production-records\PRODUCTION_LAN_ADDRESS_TARGET.json'
```

`-VerifyOnly` prints a nonsecret report and writes no files. `-RequireReady`
returns exit code 2 while any configuration prerequisite is pending. A normal
preparation returns 0 after successfully saving its pending status; that exit
code alone is not production readiness. All configuration checks passing yields
`CONFIGURATION_READY_FOR_GUARDED_SETUP`, not end-to-end operational acceptance.

After all inputs are verified, use the approved installation runbook and its
protected active setup configuration. `setup.pending.json` is deliberately not
activated automatically. The guarded installer performs its own preflight;
database authentication, container access, TLS reachability, real backup/restore
and startup recovery require their later acceptance checks.

The Windows regression suite is
`tests/release/production-configuration.Tests.ps1`. It uses disposable NTFS
folders and real disposable certificate/key pairs, never production credentials
or a production database.
