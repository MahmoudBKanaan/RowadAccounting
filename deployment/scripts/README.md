# Windows operator scripts location

Task attachments now expire 25 elapsed days after upload. Production cleanup
starts after 10 seconds and repeats every minute on its own scheduler; download
and thumbnail access stop at expiry. V48 retains attachment metadata after byte
deletion, and backup/restore enumeration excludes successfully purged blobs.
Storage failures retry durably; complaint evidence and existing backup retention
keep their own policies. See `docs/task-file-retention-20261010.txt` for migration,
recovery, testing and activation details. Source implementation does not establish
that this policy is active on an installed production host.

Instruction 148: an actual snapshot requires `backup.ps1 -SnapshotOnce` with the
protected run configuration; ConfigPath alone performs preflight. Current actual
attempt exited 1 on the absent installed release and published no success. Snapshot
health now verifies dump-stage metadata and reset SQL hashes; success requires its
boolean archiveMetadataVerified proof after independent isolated database validation.
See `docs/production-snapshot-execution-148.txt` and SNAPSHOT_EXECUTION_148_* evidence.

Instruction 147: use the complete `backup.ps1 -SnapshotOnce` capture path for
database, referenced finalized task/complaint blobs and protected recovery config
under one maintenance lease. Repository initialization config is included when
present. Neo's protected capture plan is `C:\RowadData\config\backup-snapshot-plan-147.json`;
installed release/repository/run configuration are still pending. See
`docs/production-coherent-snapshot-147.txt` for current fixture evidence and limits.

Instruction 145: operator selected Windows account DESKTOP-SLO5H96\Neo.
`Resolve-ProductionBackupPath.ps1 -ExpectedWindowsIdentity 'DESKTOP-SLO5H96\Neo'
-OutputDirectory <new-protected-directory>` resolves the loaded profile and
writes five matching drafts. Current drafts: `C:\RowadData\config\backup-path-plan-145`.
Setup validates the exact Desktop/Arabic child and leaves repository creation
to `Initialize-BackupRepository.ps1`; the initializer requires repositoryPath
explicitly. Complete remaining release/credential/restore prerequisites first.
See `docs/production-backup-path-reconciliation.txt`. No repository or schedules
were created by path resolution.

Instruction 144: see `docs/storage-safety-procedures-144.md` before container
replacement or storage maintenance. Normal launch never includes reset/purge,
prune, teardown or volume deletion. `tests/release/storage-safety.Tests.ps1`
tests lifecycle/deletion boundaries only on exact owned disposable copies;
it is not a production startup or recovery command. External does not mean
protected against explicit volume deletion, Docker-data loss or host-disk loss.

Instruction 142: `Get-ProductionStorageLayout.ps1 -ResultPath <new-json>` reads
current-user sync roots, Docker/WSL disk-file metadata, volume/partition/disk
mapping, backup-path selection and boot dependencies. It neither relocates nor
initializes storage. Central guards reject synchronized/live linked paths and
unqualified Docker disk locations; capacity uses Windows volume identities.
Use `docs/production-storage-layout-142.md` for this host's actual mapping and
the distinction between capacity, separate disks and independent recovery.

Instruction 141: guarded first install retains the validated startup settings
in protected `C:\RowadData\config\setup.json`; use that canonical file for
`start.ps1 -ConfigPath C:\RowadData\config\setup.json`. Normal start checks the
existing full host layout, files/ACLs and bind mappings before container startup.
It refuses missing, linked, redirected or unexpectedly writable/read-only paths.
First install provisions `uploads\final`, `uploads\staging`, multipart scratch
and `backup-commands`; both multipart settings stay inside the uploads mount.
Recovery sets now include hashed canonical setup bytes. Existing conflicting
configuration is never overwritten to make a start pass. See
`docs/production-host-persistence.md` for required recovery bytes, transient
exports, queues/status reconciliation and the separate log-retention boundary.

`New-DevCertificate.ps1` creates only a disposable, 30-day localhost certificate
outside the synced source tree. `dev-app-health.sh` is the private container
health probe used by the 02.04 development stack.

`New-ProductionTls.ps1` is the local CA/server issuance command for the chosen
192.168.1.3 endpoint. It requires explicit confirmation of the permanent,
conflict-free address, protected local directories, and an interactive CA PFX
recovery password. It refuses existing output. Its public CA and fingerprint
record go under `C:\RowadData\config\pki-public`; only the leaf chain and key
go under `C:\RowadData\secrets\tls-server`. The encrypted CA PFX remains in
`C:\RowadData\secrets\pki-ca` and must be separately backed up and protected.
`Export-OperatingPcCertificate.ps1` verifies the public CA against the issuance
record and copies only the public certificate to `operating-pc-certificate` in
the project for approved client PCs. Re-run it after any CA rotation.
The optional `-CaPassword` parameter supports automated disposable validation;
production operators should let the script prompt and escrow the password
outside the host. `Set-ProductionFirewall.ps1` requires an elevated shell and
explicit verification of the real LAN/router. It creates only a Private TCP
443 rule for local IP 192.168.1.3 and remote subnet 192.168.1.0/24.

`Initialize-ProductionHostFiles.ps1` provisions the protected local upload,
temp, config, log and status paths plus distinct generated app, database admin,
backup database and backup repository credentials. Run once from the approved
provisioning account. It prints no secret values and refuses to overwrite any
existing output. It asserts that path ACLs contain only SYSTEM, Administrators
and that provisioner. Grant only the needed rights to named hosting/backup
accounts after those identities are created and verify them before startup.

`Invoke-MaintenanceTool.ps1` is a host-only, short-lived Docker invocation
for the separate maintenance image. It accepts only version, dump/list,
backup, repository check and restore operations. It requires an already loaded
digest-pinned image, never pulls, mounts only the paths each operation needs,
uses no Docker socket inside the container, and caps memory at 256 MiB and CPU
at 0.50 as an initial trial. `-DryRun` reports the mount count and isolation
flags without starting Docker. It is a tool invocation layer, not the full
Section 19 quiesce/scheduling/retention/restore orchestration.

`test.ps1` is the offline local test runner. It starts only the marked
`C:\RowadBuildCache\disposable\02-05-postgres` cluster on loopback port 55435,
executes backend, frontend and browser suites, writes ignored reports under
`tests/evidence/`, then stops the cluster if it started it. Its database guard
checks the actual PostgreSQL data directory before roles/migrations. Pass
`-InjectFrontendFailure` to verify nonzero failure propagation; that run must
fail and is not acceptance evidence for the frontend.
Pass `-FreshDatabase` only when a clean migration proof is needed: after the
cluster path, marker, server data directory and database owner checks, it
recreates **only** `rowad_test_0205`. It destroys that disposable database's
test records; it never targets a production database or `rowad_pgdata`.

`build.ps1` invokes that guarded runner, packages the freshly clean-tested
backend classes and frontend bundle, and publishes a build-only artifact set
under ignored `release/out/` with manifest/checksums. An injected test failure
(`-InjectTestFailure`) propagates a nonzero exit and leaves the prior output
unchanged. See `release/README.txt`; no Docker image export occurs here.

Current instruction 145 account/path selection: the owner selected the existing
local Windows account `DESKTOP-SLO5H96\Neo`. Its actual Known Folder is
`C:\Users\Neo\Desktop`; the canonical repository is
`C:\Users\Neo\Desktop\نسخ_رواد_الاحتياطية`. Use
`Resolve-ProductionBackupPath.ps1 -ExpectedWindowsIdentity 'DESKTOP-SLO5H96\Neo'
-OutputDirectory <fresh-protected-draft-directory>` from that account to produce
matching setup/initializer/run/restore configuration drafts. Review all remaining
placeholders before installing. The resolver never initializes or approves a
repository or registers tasks. See `docs/production-backup-path-reconciliation.txt`.

`backup.ps1 -ConfigPath <protected-local-config> -InitializeRepository` now
performs only one-time guarded restic repository setup. It resolves the actual
Windows Desktop Known Folder for the invoking approved host/backup account,
rejects cloud/reparse/nonlocal storage, checks the pinned local restic binary,
uses the pre-existing protected 48-byte password file, writes a separate
protected recovery secret record outside container mounts, runs `restic check`,
and refuses reinitialization. See `docs/backup-repository-ar.txt` and the
config template. Earlier OneDrive observations belong to historical verification;
the current Neo Desktop was measured locally under instruction 145. No real
production repository is initialized yet. The initializer now requires the
explicit canonical `repositoryPath`; regenerate older configurations without it.

`backup.ps1 -ConfigPath C:\RowadData\config\backup-run.json -PreflightOnly`
performs the guarded 20.02 host preflight. Copy the separate
`deployment/templates/backup-run.config.example.json` into that protected
location and fill the approved Windows identity and local Desktop repository.
The named `Global\RowadBackupRestore` mutex is shared with repository setup
and the barrier probe; future restore/prune scripts must use
`Enter-RowadMaintenanceMutex` from `common.ps1` for their whole operation.
Preflight checks the protected credentials, repository approval, healthy
single app/database Compose services, PostgreSQL readiness, idle application
maintenance lease, and distinct staging/repository growth plus untouched disk
reserve. A `RUNNING` restore/prune/retention host record also blocks the run
pending recovery review. Every admitted attempt has a protected run directory
and unique protected staging directory. The atomic host status manifest records
the attempt while preserving `lastSuccessfulAtUtc`; its separate last-good
snapshot record is never changed by preflight. A preflight-only result remains
`FAILED` in the manager's backup status because no recoverable generation was
created. The protected run record says `PREFLIGHT_SUCCEEDED`. Normal invocation
with the run config continues past preflight only to the explicit unfinished
dump/restic gate and therefore exits failed. Neither mode is a backup or a
scheduled job yet. Protected run logs and the status manifest remain on the
Windows host when the app is down. The marked `-DisposablePreflightProbe`
exists only for `tests/release/backup-preflight.Tests.ps1`.

`backup.ps1` also owns the host mutex, container-local authenticated lease,
30-second heartbeat, drain and snapshot-ready checks. `-DumpOnly -ConfigPath
C:\RowadData\config\backup-run.json` now creates a PostgreSQL 17 custom-format
dump directly in protected staging under that lease. The pinned maintenance
image checks its exit, `pg_restore --list`, nonempty archive objects, and
matching client/server major; `Backup-DumpStage.ps1` checks the header,
schema version and hashes and writes a recovery metadata manifest. Dump-only
retains the previous successful-backup timestamp but marks the current backup
attempt failed/incomplete because restic and restore testing have not occurred.
Normal production backup remains disabled until the later snapshot/recovery
stages are implemented. The separate file-copy mode is `-DisposableBarrierProbe`, requiring the isolated
`rowad-barrier-test` app container and exact marked files under
`C:\RowadBuildCache\disposable\20-03-barrier-probe`. That mode copies one test
file under the barrier, verifies its checksum, then releases after its reader
has stopped. It is **not a backup** and must not be scheduled. The companion
`Invoke-LocalMaintenanceControl.ps1` sends fixed operations over container
loopback with the secret expanded only inside the app container. The canonical
release app image (`backend/Dockerfile`) asserts that curl is bundled.

`backup.ps1 -RecoverySetOnly -ConfigPath C:\RowadData\config\backup-run.json`
extends the held dump stage with the 20.05 recovery inventory. Set
`releaseBundlePath` in the protected run config to the matching, approved
local offline release bundle. The maintenance image exports finalized
task-attachment references and DB facts while writes are blocked. The host
builder checks every referenced `uploads/final/<storage-key>/blob` byte count
and SHA-256, reconciles attachment counts, verifies the installed release and
all offline bundle artifacts/images, and stages the exact required protected
config/TLS/credential set. Invoice/receipt PDF bytes and approved brand assets
remain in the database dump. It writes a recovery manifest, source cutoff,
hashes, migration/image identity, and a LF-only restic include list. The
maintenance `Backup` command reads that exact list; it no longer snapshots
whole uploads/config directories, so temporary uploads, report artifacts,
logs and caches are excluded. The included restore SQL clears stale transient
rows and resets interrupted document jobs on a separately restored database.
This capture-only mode removes its owned staging secret copies after the
reader stops and marks the host backup attempt incomplete. It produces no
restic snapshot and must be rerun for a completed backup.

`backup.ps1 -SnapshotOnce -ConfigPath C:\RowadData\config\backup-run.json`
performs a fresh dump/recovery-set capture and then snapshots the manifest's
exact file list while the write lease is held. It checks the restic exit and
completed snapshot ID, lists that snapshot, compares every file path to
the verified include list, checks the repository and restores the complete
candidate into an isolated directory for manifest/hash verification. It also
loads the restored PostgreSQL archive into a temporary network-isolated database
and compares migration/core counts and independent task/complaint file identities
with the recovery manifest. Archive metadata/reset SQL hashes also pass, and
publication requires the resulting boolean archiveMetadataVerified proof. Only
after safe reader shutdown, lease release and temporary-secret cleanup does it
atomically publish the snapshot ID, source
cutoff and `SNAPSHOT_SANITY_CHECKED` level in the protected status file. A
failed attempt retains the prior successful generation and runs no retention.
This candidate check is separate from the full database/app restore drill.

`Process-BackupCommand.ps1` is the fixed-action host worker registered every
minute by `Register-BackupSchedule.ps1`. It reads one bounded request from
`C:\RowadData\backup-commands`, runs `backup.ps1 -SnapshotOnce` or
`Verify-BackupSnapshot.ps1`, and writes only state/action/request ID/time to the
app-readable status directory. The latter restores the latest published
snapshot into an isolated protected directory and verifies its manifest,
file hashes, and restored database facts while the live app and database remain
in place. Failed or
interrupted requests never rerun automatically; inspect the protected run
record and request file before operator recovery. The page disables commands
when the worker heartbeat is older than five minutes. Retention keeps at
least the latest two production snapshots after a verified replacement.

An interrupted lease is recorded in protected `C:\RowadData\status\backup-active-lease.json`
and the exact run directory. Every maintenance container started by a backup has
the run ID as a Docker label. Normal release confirms the matching app lease
owner and no running labeled reader. The app's durable five-minute heartbeat
expiry never clears its write block. After a crash, inspect with
`Recover-InterruptedBackup.ps1`; once the original host process has ended, no
labeled reader is running, Docker/app status is available, and the matching
lease has expired, run `Recover-InterruptedBackup.ps1 -Recover` locally. It uses
the authenticated container-local recovery route, marks the interrupted run
failed, and keeps its staging evidence and previous successful snapshot record.
If any check is uncertain, writes remain blocked. This procedure does not
enable the unfinished production backup pipeline.

`restore.ps1` currently implements only the 21.04 number reconciliation gate,
not database/file restoration. It accepts a separate `rowad-restore-*` DB
container with no running app writer and enters blocked `RECOVERY` mode. Its
`-VerifySequences` action records the restored and optional stopped surviving
database high-water marks. `-ApplySequenceDecision` additionally requires a
protected exact-snapshot allocation record at
`C:\RowadData\recovery-decisions\<snapshot-id>.json` (template in
`deployment/templates/recovery-allocation.example.json`). It advances all
four fixed `NO CYCLE` sequences to at least every known allocation and the
operator's reserved ceiling, verifies the result, and never opens creation.
`Restore-Host.ps1 -Prepare` is the manual missing-volume continuation: it uses
the guarded stage, rebuilds a separate labeled DB from the dump, compares
counts, PDF/file hashes and migration level, applies the protected exact-snapshot
number reservation, and leaves RECOVERY write blocked. `-Activate` requires a
matching independent full-drill qualification, exact manager cutoff
acknowledgment and an absent `rowad_pgdata`; it restores the original dump into
a new production volume, copies only missing referenced files, rechecks data
and calls the approved startup gate. An existing production volume is never
overwritten. Both phases report steps and write protected host run status.
This path has not been exercised with a real production snapshot or operator.

`restore-drill.ps1 -ConfigPath C:\RowadData\config\restore-drill.json` uses
two explicit qualification scopes. `SNAPSHOT_RECOVERY` validates the actual selected
restore, including zero files/documents/business records, using manifest-bound
counts, independent file/invariant checks, HTTPS readiness and unchanged business
fingerprints. It creates no workflow accounts or business transactions and needs
no sample PDFs/files/design upload or Playwright dependencies. `REPRESENTATIVE`
retains the rich-data workflow path with existing file/invoice/receipt samples,
benign design input and isolated test accounts. Omitted scope defaults to
REPRESENTATIVE. Use the current templates and actual stage-selection hash.

Schema-2 scoped results have separate markers: restore-snapshot-qualified.json
versus restore-drill-qualified.json. Snapshot-only success cannot qualify a
representative release. Activation requires release-bound representative evidence
plus exact-snapshot recovery proof; these can use different source datasets.
Scheduling requires current representative qualification for the installed bundle.
Existing publication, repository, release, isolated-container, operator/date/time
and destructive-target guards remain. See docs/recovery-drill-scopes-review.txt
for the four restored fixtures, 28 checks and qualification limits. Full guarded
wrapper/browser/package/installed-host execution remains NOT RUN.

`Measure-BackupDisk.ps1 -ConfigPath C:\RowadData\config\backup-run.json`
measures the Windows partition that contains the approved local Desktop backup
repository. Its protected status file reports the partition letter, actual
total capacity and free space, and space available for a new backup after the
configured untouched reserve and any staging allowance on that same partition.
The manager's backup card reads this file through the application's read-only
status mount. `Register-BackupSchedule.ps1` measures once when registering and
adds a task that refreshes it every 15 minutes and at account logon. An absent,
invalid or measurement older than one hour is shown as unavailable or stale;
the application's upload-volume figures are separate. The measurement does not
create a backup or guarantee enough space for a future backup of unknown size.

`setup.ps1 -ConfigPath <protected-local-config>` is the guarded first-run
installer. Copy `deployment/templates/setup.config.example.json` to a protected
local, non-cloud path and replace every placeholder with approved host values.
Record the final bundle's manifest SHA-256 independently in
`approvedManifestSha256`; the installer rejects a substituted manifest even
when its internal file checksums are self-consistent.
The script verifies a final-format offline manifest and every artifact checksum
before it loads images or creates the external production volume. Use
`-PreflightOnly` for the same validation without installation changes. It
requires the separately provisioned `C:\RowadData` credentials and local CA
certificate, the actual reserved `192.168.1.3/24` private interface, and a
local non-cloud Windows Desktop backup directory. It never provisions a CA or
trusts a certificate on clients. The default 245 GiB free-space gate follows
the KB seven-day envelope in `docs/storage-budget.txt`; it can be raised but
not lowered by local config.

On a genuinely empty installation, setup copies the verified production Compose
file, imports pinned Linux/amd64 archives, creates `rowad_pgdata`, starts the
database, creates the migration/runtime roles and database, starts the app to
apply its packaged Flyway migrations/seeds, and creates the first manager through
the protected one-time bootstrap command. The initial credential is written
only to `C:\RowadData\secrets\manager-initial.txt`. Protect and hand it to the
approved manager, then remove it after password change. A matching repeated
invocation verifies and exits without changing data or secrets. An existing
volume without the successful installation record, or a different release,
stops for manual recovery or the explicit upgrade path.

Setup holds the shared host maintenance mutex before recording/checking state
and through initialization. First-install checks include stopped production
containers (Compose labels and standard production names), production networks,
the existing volume, installed/incomplete release files, restore state,
bootstrap output and surviving business/status files. Docker inspection failure
stops setup. The checks run during preflight and again immediately before the
only first-install volume creation helper. A unique `rowad.first-install` label
must match after creation; a raced or uninspectable volume is preserved for
recovery review, without database initialization or automatic cleanup.

`start.ps1 -ConfigPath <protected-local-config>` starts only the installed,
manifest-matched local images without pulling or building. It checks Docker
Linux/amd64 first, validates the protected Compose/certificate/database volume,
waits for DB health and app migration/business readiness, and preserves an
active maintenance lease. It requires the fixed external volume declaration and matching db/initializer
mounts, and refuses a missing existing volume before any Compose startup. It
never calls the first-install creation helper or creates an empty substitute.
It reports Arabic actionable failures with nonzero
exit. The marked `-DisposableShapeProbe` is test-only. Production login,
Docker-engine startup and LAN/reboot recovery still require an operator drill;
this wrapper does not enable pre-login recovery. Full `backup.ps1` and
`restore.ps1` remain required before final release packaging.

The protected `config/installation.json` now records identity version 1:
installation UUID bound to the volume label, fixed project `rowad`, Docker daemon
ID, external `rowad_pgdata` metadata, PostgreSQL system identifier, logical
database OID/name/data directory, and hashes of the installed Compose,
production.env, manifest and resolved configuration. Startup pins the Compose
project explicitly. It checks storage and reads `pg_controldata` with the
existing external volume mounted read-only before starting PostgreSQL, then
checks the local database identity/schema before starting the app. Container
IDs may change; installation, volume and database identities must match.

Production backup/control, repository setup, retention and update preparation
use the same identity guard. Archive-only recovery verifies the marker and
release configuration without requiring a missing live volume. Recovery sets
carry the source installation identity and are refused across installations.
Only acknowledged, independently verified recovery can rebind changed physical
storage; it keeps the installation UUID and archives the prior marker before
releasing the write barrier. Normal start and update never refresh identity.
Update activation remains blocked pending its separate release qualification.

A legacy marker or volume without a recorded identity/label stops for independent
installation/recovery review. Do not delete the marker, initialize storage,
or generate a baseline from whatever database is currently running. See
`docs/production-installation-identity.txt` for verification scope and limits.

The guarded 21.02 continuation is `restore.ps1 -RestoreRuntime -ConfigPath
C:\RowadData\config\backup-run.json -SnapshotId <exact-64-hex> -Destination
<same-21.01-staged-child> -ConfirmSnapshotId <same-id>
-ConfirmDestination <same-child>`. It accepts only the write-blocked staged
restore marker, matching offline images and a new labeled database volume.
It does not start app/web, migrate, reopen writes or perform a cutover. Its
isolated results still need independent restore verification and number-
sequence reconciliation. Do not invoke it on an unstaged/live path.

`common.ps1` is dot-sourced by setup and backup for protected, app-independent
run records. Each invocation receives an exact `C:\RowadData\runs\<operation>-<id>`
directory with JSON-lines step events and a final/active `status.json`; an
atomic `C:\RowadData\status\<operation>-last-run.json` points to its latest
state. These records contain only operation, run ID, state, safe step code,
exit code and UTC times—never command arguments, stdout/stderr or credentials.
The files are not the operations page's backup-success manifest: a failed or
probe-only backup cannot publish a successful recovery point. Host setup
provisions `runs` alongside `status` with restricted local ACLs.
Run approved operator commands with PowerShell 7 as `pwsh -NoProfile -File ...`
under the authorized host account and its configured script policy; the
scripts validate the Windows/x64 runtime and do not invoke a blanket
execution-policy bypass or Windows auto-logon.

Instruction 149: `scheduled-backup.ps1` records protected scheduler-cycle
status before Docker probes and uses `Backup-SchedulePolicy.ps1` for the latest
03:00 Riyadh due point, including pre-03:00 missed-run catch-up. Installation
guards still prevent production task activation on this host. See
`../../docs/production-backup-schedule-149.txt` for real probe evidence, retry
settings, the Neo interactive-session limit and pending transition tests.

Instruction 150: `Retention-Safety.ps1` checks the complete dry-run plan and
the two latest available production IDs before/after prune, with repository
checks and separate retention status. Scheduled retention requires a new
verified publication in the current cycle. Defaults remain 14 daily, 8 weekly,
12 monthly plus keep-last 2; operator confirmation and actual production
execution are tracked in `../../docs/production-retention-150.txt`.

Operator scripts must call `Assert-RowadLastExit` after any direct native
invocation, or use `Invoke-RowadExternal` for a process whose stdout/stderr
should be drained without logging. For binary stdout, name a direct output
file under an explicitly approved protected staging root; otherwise use the
tool's own output-file option (as `pg_dump --file` does). Do not use a text
pipeline/transcript for dump or archive bytes. Cleanup, when needed, uses
`Remove-RowadOwnedRunDirectory` only with its exact run object. The binary
helper requires a `.partial` filename; the caller validates and promotes the
file only after a successful tool exit. Scripts do not
change Windows execution policy or arrange auto-logon. The disposable
`test-fixtures/script-logging-19.04/verify.ps1` verifies nonzero exit,
no false success, output redaction and byte-exact binary handling.


Instruction 17 source verification uses
`tests/release/protected-manager-safeguards.Tests.ps1` on a new marked native
PostgreSQL cluster at the fixed disposable test URL. It runs real HTTPS and
lock-observed API races alongside existing database-backed administration tests.
Current result: 27 PASS/3 FAIL, exit 1 (temporary credential expiry F03).
See `docs/protected-manager-safeguards-review.txt`; this is not host qualification.
Multiple manager accounts remain supported; no migration or assignment ceiling
was introduced. Existing production/operator/recovery scripts are unchanged.
