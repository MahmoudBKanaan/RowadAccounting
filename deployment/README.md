# Deployment boundary

Protected host preparation and current readiness are documented in
[production configuration](../docs/production-configuration.md). The initializer
preserves existing credentials on rerun and saves incomplete inputs in a protected
preparation directory; it does not activate an installation.

The [container hardening checks](../docs/container-hardening.md) verify nonroot
users, filesystem/capability restrictions and resource/log bounds. The exact
volume initializer is tested against disposable existing-file fixtures.

This folder contains an isolated, disposable development Compose definition,
a production Compose template and safe environment templates. No production
container is started here, and no unverified host setting is silently applied.

## Production Compose template (18.03)

The canonical release entry point is `scripts/package-release.ps1`, which
builds and tests one source snapshot before packaging its runtime images.
See [canonical packaging](../docs/packaging.md). `backend/Dockerfile` and
`web.Dockerfile` are the only app/web recipes; their historical duplicates
have been removed.

The production web image recipe is `web.Dockerfile`. Build its static `web/`
input first with the pinned offline Node/npm lockfile workflow; the tested
release builder copies `web/`, `deployment/web.Dockerfile` and
`deployment/production.conf` into `release/out`. Build from that context with
the pinned Nginx digest. This image is a local web artifact, not approval of
the still-missing production app image, host TLS, backup or LAN gates.

`compose.yaml` defines `db`, `app`, `web` and the one-shot `db-volume-init`.
Database files use the
pre-created external Linux volume `rowad_pgdata`; app and database publish no
host ports. Only web binds HTTPS to `ROWAD_HOST_IP:ROWAD_HTTPS_PORT`. The
database network is Docker-internal. App waits for database health, runs its
packaged Flyway migrations, and becomes healthy only when the readiness group
reports DB and migration success. Web waits for app health.

Copy `templates/production.env.example` into protected host storage and fill
the approved reserved LAN address and release-manifest app/web digests. The
template deliberately leaves those values blank. The protected `app.env`
holds migration/runtime DB passwords; the database admin password is a
separate protected file. Pre-create the host directories and config files,
including the read-only-to-app status directory used by the limited backup
manifest described in `docs/operator-operations-status.md`,
provision the database/roles and external volume, and load/checksum-verify the
approved images before starting this stack. The app image must contain the
backend, Playwright dependencies and health probe's Bash; the web image must
contain the built frontend and production TLS/proxy configuration, listening
on 8443 and reading `/etc/rowad/tls`. These image digests and the LAN address
remain release inputs, not values inferred by Compose.

For TLS/firewall provisioning (18.05), use the exact chosen IP 192.168.1.3
only after the network operator confirms its permanent, conflict-free
allocation on the controlled 192.168.1.0/24 LAN and verifies that the router
does not forward TCP 443 from WAN. The guarded local scripts are
`scripts/New-ProductionTls.ps1` and `scripts/Set-ProductionFirewall.ps1`.
The certificate script prompts for a CA recovery password, writes the encrypted
CA PFX only to protected `C:\RowadData\secrets\pki-ca`, and writes server
material only to the web-mounted `tls-server` directory. Escrow the password
separately. Package `nginx/production.conf` into the approved web image, then
test its syntax and the served certificate after the Linux engine and pinned
image are available. The Arabic client trust/check record is
`docs/client-trust-ar.txt`. Neither script establishes a router reservation or
tests another PC by itself.

With a filled **protected** env file, render before any start:

```powershell
docker compose --env-file 'C:\RowadData\secrets\production.env' -f 'deployment\compose.yaml' config --no-env-resolution --quiet
```

Rendering does not establish container startup or LAN reachability; those remain
live host acceptance checks. Never use `down --volumes` or recreate `rowad_pgdata`
as part of a routine deployment.

The base file sets app/db/web memory limits of 1792/768/128 MiB and DB
`max_connections=40`, `shared_buffers=128MB`, `work_mem=2MB` and durability on.
The app pool maximum is 10. `compose.cpu-trial.yaml` is an optional override
for 0.45/0.20/0.05 CPU trials; do not include it in normal startup until the
PDF, backup, ten-client and host design-work matrix in
`docs/resource-test-plan.txt` passes. The future one-shot maintenance runner
must enforce an approximately 256 MiB starting memory budget.

## Offline maintenance tools (18.07)

`maintenance.Dockerfile` packages PostgreSQL 17.11 dump/restore clients from
the same digest-pinned base as db with the checksum-verified restic 0.19.1
Linux executable. Build from `release/out` after the base image is locally
loaded, with `--network none` for build commands. The tested maintenance image
archive and checksum are in the restricted local build-only folder
`C:\RowadApp\releases\18-07-maintenance-build-only`; its post-load digest is
in that folder's manifest. Windows PostgreSQL 17.11 client binaries and
restic.exe are there as well, independent of the app container. See
`release/README.txt` for bundle status.

Only the Windows host operator or Task Scheduler runs
`scripts/Invoke-MaintenanceTool.ps1`; the app has no Docker socket mount or LAN
maintenance API. Dump gets the private database network, writable staging and
the backup DB password file. Backup gets read-only staging/uploads/config,
writable repository and only the restic password file. Check gets only the
repository/password; restore gets a read-only repository and writable staging.
The run uses a read-only root, non-root UID, dropped capabilities, no new
privileges, 256 MiB memory and a 0.50 CPU starting ceiling. The full Section 19
backup script must acquire the host mutex and maintenance lease before calling
dump/backup, and verify a successful generation before retention or release.
The runner requires an exact approved repository path recorded in the
protected `C:\RowadData\config\backup-repository-path.txt` and matching the
local Windows Desktop Known Folder plus `نسخ_رواد_الاحتياطية`. No Desktop
repository path is chosen while the Known Folder is OneDrive. The runner is
also copied into the offline maintenance sub-bundle.
The guarded one-time `scripts/backup.ps1 -ConfigPath <protected-config>
-InitializeRepository` mode creates that path record only after local restic
init/check and a separately protected recovery-secret copy. See
`docs/backup-repository-ar.txt`; it does not enable daily backup.
The manager backup page obtains partition capacity from a separate protected
host measurement of that exact repository location. The approved schedule
refreshes `rowad-backup-disk.properties` every 15 minutes; the page shows the
partition's actual total/free space and new-backup headroom after reserve and
shared-partition staging allowance. Without a fresh measurement, capacity is
marked unavailable rather than inferred from the app upload volume.

## Report export files

The app uses `ROWAD_REPORT_TEMP_ROOT` for protected, temporary report PDFs and
ZIPs. Production Compose mounts `C:\RowadData\reports-temp` at that path in the
app container; it is not a web static directory. The report worker also needs
`ROWAD_RENDERER_JAR` to point to the packaged local PDF renderer. Jobs keep a
bounded captured dataset for retries, expose progress to the original requester
while that user still has `reports.export`, and reject downloads 24 hours after
render completion. Hourly cleanup clears expired job references and removes
only old report-owned artifact names; it pauses during backup maintenance.
Invoice and receipt PDF storage is independent and permanent.

## Disposable development stack (02.04)

For this workspace, double-click `Start-Rowad.cmd`, or run
`Start-Rowad.ps1` with PowerShell 7 from the repository root. The launcher checks/starts Docker
Desktop's Linux engine, creates disposable dev credentials and a localhost
certificate only on a genuinely fresh dev setup, rebuilds changed local
backend and frontend sources from the pinned caches, starts stopped `rowad-dev`
containers using pinned images, downloads missing images when needed, verifies
HTTPS and the proxied backend,
and opens `https://localhost:8443/` by default. `-NoBrowser` performs the same checks
without opening a tab. It never starts production. An explicit disposable LAN
option is described below. When backend source changes, the launcher builds the JAR, stages a
verified copy outside OneDrive, restarts the app and web containers, and checks
their health. Build or startup failures are written to
`C:\RowadBuildCache\disposable\rowad-dev-runtime\last-startup-error.txt`.
Launcher progress is saved in `last-startup-transcript.txt`, and native build
and Compose output is saved in `last-startup-output.txt` in the same directory.
Browser trust of the self-signed dev
certificate is a separate, explicit user action.

The launcher also starts a local development backup worker. The manager's
Backup button saves a consistent `rowad-dev` database dump and finalized upload
archive under `C:\RowadBuildCache\disposable\rowad-dev-backup\snapshots`, then
restores the database into a temporary network-isolated container before
publishing success. The Restore Verification button verifies the latest
published snapshot in isolation. The development-only Live Restore button
requires the sole System Manager account and a typed confirmation. It stops
the web entry point and app, saves a protected pre-restore copy, verifies and
stages the published snapshot, replaces the database and finalized upload set,
and reopens the web entry point only after the restored app is healthy. On
failure it attempts to recover the prior database and files; if recovery is
not confirmed, the web entry point stays closed. The pre-restore database and
files remain under the disposable backup root. The selected development
System Manager login is `admin@test.com`; restoring an older snapshot removes
the protected role from other accounts and revokes restored sessions. These are
unencrypted, local **test-data** copies, not scheduled production backups or a
production recovery point. The worker heartbeat and error log are in the same
disposable directory. Run the launcher after a host reboot to restart the
worker. The standalone manual Compose commands below require the launcher to
initialize its backup directories, token and worker first.

When starting it from a PowerShell prompt with the full path, use the call
operator and quote the path because `Accounting App` contains a space:

```powershell
& 'C:\Users\mbk73\OneDrive\Desktop\Accounting App\rowad\Start-Rowad.ps1'
```

Typing the unquoted path stops at `Accounting` before the script can run. The
`Start-Rowad.cmd` file in the repository root can also be double-clicked; it
passes its own quoted path to PowerShell and keeps the result visible.

The following manual commands remain available for preparing or inspecting
the same disposable stack. Use PowerShell 7 and a verified Linux/amd64 Docker
engine. The source checkout below is the current workspace; change only that
path if working from another checkout.

```powershell
Set-Location 'C:\Users\mbk73\OneDrive\Desktop\Accounting App\rowad'
New-Item -ItemType Directory -Path 'C:\RowadBuildCache\disposable' -Force | Out-Null
Copy-Item 'deployment\templates\dev.env.example' 'C:\RowadBuildCache\disposable\rowad-dev.env'
```

Edit the copied `rowad-dev.env`: replace **all three** password placeholders
with different random dev-only passwords and keep
`ROWAD_DEV_CERT_DIR=C:/RowadBuildCache/disposable/rowad-dev-certs`. Do not put
real business credentials or production passwords in this file. The env file
and certificate key stay outside OneDrive/source control. Generate the
disposable certificate (PowerShell 7) once:

```powershell
& 'deployment\scripts\New-DevCertificate.ps1' -OutputDirectory 'C:\RowadBuildCache\disposable\rowad-dev-certs'
```

The default certificate is self-signed, valid for 30 days, and only covers `localhost`
and `127.0.0.1`. Trust it only in a dedicated development browser profile
before testing authenticated Secure cookies. Do not import this key into the
production CA or use it on the LAN. The app's Compose environment keeps
`Secure=true`; HTTPS is the only dev web port. Never weaken the production
cookie policy to accommodate an HTTP URL.

### Explicit disposable LAN access at 192.168.1.3:8443

For controlled LAN testing only, add `ROWAD_DEV_LAN_IP=192.168.1.3` to the
protected `C:\RowadBuildCache\disposable\rowad-dev.env`, then run
`Start-Rowad.ps1`. The launcher checks that this address is assigned to a
Private `192.168.1.0/24` interface, creates a separate `lan.crt`/`lan.key`
certificate with `192.168.1.3` in its IP SAN, and loads
`compose.lan-dev.yaml`. The web container then binds to both
`127.0.0.1:8443` and `192.168.1.3:8443`; backend and PostgreSQL remain
unpublished. The startup check verifies the HTTPS page and proxied login API
at the IP URL. Use the launcher for subsequent restarts so the LAN override
is included. This is the disposable `rowad-dev` database, not a production
release; use test data only.

An administrator must run `deployment/scripts/Set-DevLanFirewall.ps1` once
in an elevated PowerShell session. It permits inbound TCP 8443 only on
`192.168.1.3`, only from `192.168.1.0/24`, and only for the Private profile.
Keep the router from forwarding this port from WAN. Each client browser must
trust a copy of `C:\RowadBuildCache\disposable\rowad-dev-certs\lan.crt`
after checking its SHA-256 fingerprint with the host operator. Never copy
`lan.key` to a client or into OneDrive. The certificate expires after 30 days;
renew it deliberately and redistribute the new public certificate.

From another LAN client, visit `https://192.168.1.3:8443/` and verify a
trusted certificate, the login page, and a successful login. A request made
on the host itself confirms the binding and certificate but cannot prove that
another client can traverse the host firewall and Wi-Fi network.

Build both artifacts using the previously approved, resolved toolchain, then
validate and start the fixed project. The backend jar and frontend `dist` are
local generated outputs, not committed files. The exact image digests in
`compose.dev.yaml` must be present in the offline cache when disconnected.

```powershell
$rowadJdk = 'C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1'
$rowadNode = 'C:\RowadBuildTools\node-v24.19.0\node-v24.19.0-win-x64'
$rowadNpm = "$rowadNode\npm.cmd"
$env:JAVA_HOME = $rowadJdk
$env:Path = "$rowadJdk\bin;$rowadNode;" + $env:Path
Push-Location backend
& .\mvnw.cmd -o '-Dmaven.repo.local=C:\RowadBuildCache\packages\maven-repository' -DskipTests package
Pop-Location
Push-Location frontend
& $rowadNpm ci --offline --cache 'C:\RowadBuildCache\packages\npm-cache' --no-audit --no-fund
& $rowadNpm run build
Pop-Location
docker compose --env-file 'C:\RowadBuildCache\disposable\rowad-dev.env' -f 'deployment\compose.dev.yaml' -p rowad-dev config --quiet
docker compose --env-file 'C:\RowadBuildCache\disposable\rowad-dev.env' -f 'deployment\compose.dev.yaml' -p rowad-dev up -d --wait
docker compose --env-file 'C:\RowadBuildCache\disposable\rowad-dev.env' -f 'deployment\compose.dev.yaml' -p rowad-dev ps
curl.exe --cacert 'C:\RowadBuildCache\disposable\rowad-dev-certs\localhost.crt' -i 'https://localhost:8443/'
curl.exe --cacert 'C:\RowadBuildCache\disposable\rowad-dev-certs\localhost.crt' -i 'https://localhost:8443/api/v1/orders'
```

Expected once all services exist: the first request returns the Arabic React
shell; the second is proxied to the current deny-all backend and returns 403,
not the SPA HTML. The app healthcheck asks its private readiness endpoint,
which includes PostgreSQL and migration state. Inspect `ps` for healthy
`db`/`app`, running `web`, and the app log for completed Flyway migration before claiming the
web/app/db path. This is still a scaffold; a 403 does not mean business APIs
or authentication have been implemented. No host diagnostic port is published.

Shut down this exact development project without deleting its data:

```powershell
docker compose --env-file 'C:\RowadBuildCache\disposable\rowad-dev.env' -f 'deployment\compose.dev.yaml' -p rowad-dev down
```

The project is `rowad-dev`; the only named volumes are
`rowad-dev_pgdata` and `rowad-dev_uploads`, and the private network is
`rowad-dev_private`. `down` omits `--volumes` and preserves the disposable
volumes. No service mounts `rowad_pgdata` or `C:\RowadData`, and no production
Compose file is loaded. Do not use `down --volumes` as a routine shutdown or
copy this file into a production deployment. Development uploads live only in
the `rowad-dev_uploads` Linux volume; never put real client designs there.

Production design rules from the KB:

- One authenticated HTTPS web entry on the reserved private LAN address.
- No PostgreSQL, backend, diagnostic or Docker-management port published to LAN.
- Digest-pinned Linux/amd64 images delivered in an offline release bundle.
- Real secrets remain outside this repository under protected host storage.
- The external `rowad_pgdata` Linux Docker volume is never a disposable test
  target and is not represented by a Windows Desktop bind mount.

See `docs/network-plan.txt`, `docs/host-check.txt` and `docs/release-gate.txt`
before any host-specific deployment.

Maintenance control (04.05) is a separate host-operator channel at
`/internal/maintenance` on the **app container's loopback**, authenticated
with `X-Rowad-Maintenance-Key` from protected local configuration. An empty
or shorter-than-32-character `ROWAD_MAINTENANCE_CONTROL_TOKEN` disables it.
The dev Nginx proxy explicitly returns 404 for `/internal/`; production
proxy/firewall rules must likewise omit it, and no app port may be published
to the LAN. The host-only `scripts/Invoke-LocalMaintenanceControl.ps1` calls
it through `docker exec` and container loopback. The key is expanded from
the app's protected environment only inside the container, never passed as a
host command-line argument. Guarded `scripts/backup.ps1` owns the lease token
and heartbeat but currently permits only a disposable probe; it refuses
production backup until dump/restic orchestration is complete. Neither script
uses the public HTTPS entry or mounts a Docker socket in app.

The host sequence is `POST /prepare` (store returned lease token),
`POST /quiesce` (wait for local work to drain), periodic `POST /heartbeat`,
optional `POST /phase` to `SNAPSHOTTING` then `VERIFYING`, and `POST /release`
only after confirming the backup reader stopped. If the heartbeat expires,
normal release/renewal fails and writes stay blocked. An operator must verify
the reader has stopped, then use `POST /recover` with an explicit safe reason
code. The later 20.03 host probe does not install a production backup job.

The authenticated `GET /internal/maintenance/summary` supplies a sanitized
local operations summary (database, migrations, maintenance, clock warning,
and explicitly unconfigured backup/restore status). The app's health probes
remain on the loopback-only management port; neither is a LAN diagnostics
route. Production app logs use `ROWAD_LOG_DIR` on a protected local volume
with 10 MB rotation and three archives. The future production Compose must
also set local rotation for Nginx/PostgreSQL and must not send telemetry out.

## Production-shape rehearsal (18.08)

`deployment/scripts/Initialize-ProductionShape.ps1` prepares a marked,
disposable workspace under `C:\RowadBuildCache\disposable\18-08-production-shape`.
It derives a separate Compose project from `compose.yaml`, uses the external
`rowad_shape_pgdata` volume, binds HTTPS to `127.0.0.1:18443`, and creates
test-only credentials and a 30-day localhost certificate outside the repo.
Create that named volume explicitly before `docker compose up`. Do not point
this rehearsal at `rowad_pgdata` or `C:\RowadData`.

Build app and web images from the current packaged JARs and web assets, then
run the script and use its `.env` and `compose.yaml` with `docker compose up -d
--no-build`. The production app Dockerfile places the backend JAR after the
Playwright dependency layer, so refreshing application code does not reinstall
Chromium. `tests/e2e/production-shape.spec.mjs` exercises real HTTPS login,
order/payment, PDF, upload and task flows. Its second test reads the same IDs
after `docker compose up -d --no-build --force-recreate`; no volume deletion is
part of the rehearsal. Evidence is under `tests/evidence/production-shape/`.

A new external PostgreSQL volume is root owned. The one-shot, network-isolated
`db-volume-init` service changes ownership of the volume root to UID 999 before
the nonroot database service starts. It has only `CAP_CHOWN`, a 64 MiB limit,
and no host port. The three long-running services remain db, app and web.

Instruction 115: see docs/offline-images.md for four immutable image archives,
the shared database initializer and mandatory independent clean-engine import
verification. Packaging requires -ValidationDockerContext <disposable-context>.

Instruction 119: see [protected production Compose validation](../docs/production-compose-validation.md)
for the read-only final configuration gate and secret-safe evidence. Missing
mounts, digests, approval, production inputs or supported platforms fail with exit
code 2. The current host remains rejected while its final prerequisites are pending.

Instruction 120: [manifest-bound offline directories](../docs/release-directory.md)
include complete script/recovery dependencies, migrations, candidate templates,
source identity, checksums and evidence. Preparation mode explicitly remains
non-installable until the canonical current-source build and approval gates pass.
