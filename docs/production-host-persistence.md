# Production host persistence — instruction 141

Configured in the preparation source `production-work/rowad` on 2026-10-08.
Installed-host acceptance remains pending. No production directory, credential,
certificate, database, volume, scheduler or Windows account was provisioned here.

Production uses the protected local fixed NTFS root `C:\RowadData`, outside
the source checkout and cloud synchronization. Setup and normal start now
validate the complete app/web bind layout, access modes, required files,
directory ACLs and absence of links through their ancestors. Missing sources
cause refusal; Compose must not create empty replacement directories. Startup
does not repair an installation by creating storage. PostgreSQL remains on the
same external `rowad_pgdata` volume with all three durability settings enabled.

| Bytes and purpose | Protected location and container access | Recovery treatment |
| --- | --- | --- |
| Finalized task and complaint attachments | `C:\RowadData\uploads\final\<storage UUID>\blob`; app reads/writes through `/var/lib/rowad/uploads` | Required exact bytes for every durable DB reference, with size/SHA-256 and task/complaint link inventory. Cannot reconstruct from filenames, thumbnails or the DB alone. |
| Staged uploads and multipart spool | `C:\RowadData\uploads\staging` and `uploads\multipart-temp`; same host-backed filesystem as final files | Incomplete/unattached work is transient. A user may need to upload again. Never treat a referenced finalized blob as transient, or remove staging while a writer/finalization is active. |
| Exported report PDF/ZIP and partial render output | `C:\RowadData\reports-temp` → `/var/lib/rowad/reports-temp`, app writable | Regenerable from retained business data and matching report/template code. A new export may differ after data changes; preserve an independently relied-on historical export separately if its exact bytes matter. |
| Approved installation/startup configuration | `C:\RowadData\config\setup.json` | Newly retained canonical configuration, included with hashes in encrypted recovery sets. A matching save is idempotent; a conflicting existing file is refused. |
| Installation marker and selected release configuration | `config\installation.json`, `config\release\compose.yaml`, `manifest.json`, `production.env` | Required known identity and approved configuration. Preserve UUID/project/database/volume/release bindings under instruction 139; do not replace them with observed values to enroll an unknown database. |
| Host file policy and asset approval | `config\upload-policy.properties` and `approved-logos.txt`; individual read-only app mounts | Required approved bytes; included in recovery sets. Application cannot read the entire config or secrets directory. |
| DB and application credentials/control token | `secrets\app.env`, `postgres-admin-password.txt`, `backup-db-password.txt`, `backup-repository-password.txt` | Required protected secrets; included in encrypted recovery configuration. App receives only its environment; DB receives only its separate admin secret. Never publish secret values in logs/evidence. |
| Server TLS identity | `secrets\tls-server\fullchain.pem`, `privkey.pem` → read-only `/etc/rowad/tls` in web | Required existing chain/key for identity continuity; included in encrypted recovery sets. Web cannot read the CA signing key. |
| Local CA identity and issuance record | `config\pki-public\rowad-local-ca.crt`, `issuance.json`; `secrets\pki-ca\rowad-local-ca.pfx` | Required recoverable CA/issuance bytes, including encrypted PFX, already included in recovery sets. Escrow the CA PFX password separately. Public client-install copies are reproducible from the retained public CA; creating a new CA changes trust. |
| Backup location/run configuration | `config\backup-repository-path.txt`, `backup-run.json` | Required approved configuration; included in recovery sets. The actual local Desktop Known Folder repository and an independent password recovery record must remain available. A repository copy containing its own password cannot unlock itself. |
| Published health/status and recovery safety records | `C:\RowadData\status`; app reads `/var/lib/rowad/status` read-only | Persist across container replacement. Preserve incident and recovery acknowledgement records; derive fresh health from current state after recovery. Do not replay old “healthy/succeeded” records or erase active restore/maintenance markers to permit startup. |
| Host command queue and results | `C:\RowadData\backup-commands` → app-writable `/var/lib/rowad/backup-commands`; command-status publication lives in `status` | Persist across application replacement for the existing host dispatcher/reconciliation protocol. Snapshot restoration must not replay stale commands automatically. Reconcile DB command IDs/results and reauthorize work when rebuilding a host. |
| Application operational logs | `C:\RowadData\logs\app.log`, `app.1.log`, `app.2.log` → `/var/log/rowad` | Host-persistent, bounded at 10 MB per file. Historical events cannot be regenerated; preserve needed incident evidence separately before rotation. These logs are excluded from the business recovery set. |
| Host workflow records/logs | `C:\RowadData\runs` and `status` | Host-persistent operation-specific output/status. Retain required incident/recovery evidence; do not treat an old success receipt as current acceptance. They are excluded from the business recovery set. |
| Backup staging | `C:\RowadData\backup-staging` | An in-progress dump/staged configuration is sensitive and may be the only incomplete attempt. Delete only through the existing ownership/lease-aware cleanup after checking snapshot success and retention. It is not a replacement for a verified repository snapshot. |
| Matching offline release and assets | `C:\RowadApp\releases\<release-id>` / recorded approved bundle | Retain the exact validated release, image archives, renderer, templates, fonts and asset approvals needed to restore offline. Recovery records bind its manifest/images; a different rebuild is not an equivalent recovery artifact. |

App mounts for uploads, reports, command queue and logs are writable. Its
status/policy/approval mounts and web TLS mount are read-only. All are declared
binds with `create_host_path: false`; container roots stay read-only. Multipart
staging and servlet spooling now both have explicit paths inside the uploads
mount, including `ROWAD_MULTIPART_TEMP_ROOT`. `/tmp`, Nginx cache/run directories
and PostgreSQL socket/tmp directories remain bounded tmpfs scratch. None holds
required finalized business bytes.

## What a complete business recovery set must recover

The existing coordinated dump/recovery workflow captures the database,
immutable invoice/receipt PDF bytes already stored in the database, all
referenced finalized task/complaint blobs, typed file references and hashes,
protected configuration/secrets/certificates, and exact offline-release identity.
Instruction 141 adds canonical `config/setup.json` to that protected inventory.
Both the recovery manifest and include list must bind its bytes. An old snapshot
without it does not prove recoverability of this startup configuration; recover
an independently retained approved copy and review it rather than silently
inventing values. Keep the independent repository-password and CA-password
recovery records outside the sole host/repository failure boundary.

The existing restore normalization removes report jobs, temporary upload and
cleanup metadata and browser sessions, and resets interrupted document jobs
under a fresh blocked RECOVERY lease. Reports can be requested again. On-demand
quotation/tax previews and renderer scratch can be regenerated from business
records and the matching release. Previously issued immutable document bytes
must come from the database backup, not be recreated as a replacement original.
Finalized unreferenced or apparently old files are not bulk-delete candidates:
only the existing DB-aware cleanup can decide whether an orphan is disposable.

The business recovery set deliberately excludes logs, status/command queues,
multipart/staging files and report exports. Local persistence of those paths
does not imply backup coverage. Historical logs and manual operational records
are not regenerable; separately retain incident/legal/operating evidence that
must survive total host loss. Retained safety markers must be reconciled through
the existing interrupted-operation/recovery procedures, never restored as
permission to resume old work automatically. OS firewall, task scheduler,
Windows account/ACL and client trust installations require reviewed recreation
and verification from the retained deployment tools and operating records.

Docker's rotated `json-file` streams for PostgreSQL/web/container diagnostics
remain Docker-managed. They are bounded diagnostics, not the host-backed
application/workflow log archive, and may disappear when a container is removed.
Export any needed diagnostic history into the protected host log/evidence area
before removal and retain it separately if required for an incident. Continuous
host archival of every Docker stream is not configured by this change.

## Provisioning and recovery boundaries

`Initialize-ProductionHostFiles.ps1` now includes protected `backup-commands`,
`uploads\final` and `uploads\staging` provisioning and rejects linked ancestors.
It retains its existing credential non-overwrite rules. Guarded first install
creates the remaining layout, persists approved setup values and verifies
storage before importing images or creating the production volume. Preflight
does not save canonical setup. Normal start verifies existing paths and files
before starting containers; it never creates missing durable directories.

The permitted ACL principals remain the current approved provisioning/hosting
identity, SYSTEM and Administrators, as used by the existing host tooling.
Changing the operating identity or grants needs the existing reviewed account
configuration. Non-root Linux container writes/read-only TLS/status access on
Windows bind mounts still need installed-host proof; Windows ACL fixtures alone
cannot establish that compatibility.

Recover protected configuration from the verified isolated restore staging
area under an operator's reviewed recovery procedure. `Restore-Host.ps1` does
not blindly overwrite current live host configuration or replay status/queues.
The retained bundle's recorded paths may need reviewed relocation on a new
host. Full loss-of-host bootstrap/activation remains subject to the existing
identity, snapshot, manager-cutoff and recovery acceptance gates.

## Verification and remaining work

59 focused checks pass using native Compose rendering, real production helpers
and protected temporary files. They cover every required bind, changed access,
missing/redirected storage, auto-created directories, tmpfs/nested shadowing,
environment/secret redirection, missing TLS key, linked roots, setup conflict
refusal and real recovery staging of setup bytes. Broad-ACL fault injection
uses a simulated DACL because this runner lacks SeSecurityPrivilege to install
that fixture DACL; the other fixture ACL checks read real Windows ACLs.

Exact tests, source hashes and native inventory probes are recorded in
`production-records/PRODUCTION_HOST_PERSISTENCE_VERIFICATION.json`. Copies of
the prior source are under `provenance/instruction-141-before`. Live upload,
restart/replacement persistence, actual backup/restore and hosting-account
access tests remain separate acceptance work. Production launch is not approved.
