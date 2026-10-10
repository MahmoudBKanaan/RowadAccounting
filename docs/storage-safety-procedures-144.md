# Storage safety procedures — instruction 144

Published in the production preparation source on 2026-10-08. These procedures
preserve the installed project `rowad`, external volume `rowad_pgdata` mounted at
`/var/lib/postgresql/data`, installation identity and protected host paths.
Production launch remains unapproved; the installed business/reboot rehearsal in
[instruction 143](production-persistence-rehearsal-143.md) remains blocked.

## What an operation removes

| Operation | Database volume | Container writable layer | Protected host files |
| --- | --- | --- | --- |
| Stop/start an existing container | Retained | Retained | Retained |
| Remove and recreate a container without deleting volumes | Retained, provided the same verified volume is mounted | Old layer is lost | Retained, provided the same verified binds are mounted |
| Ordinary Compose teardown | Named/external volumes retained | Removed containers lose their layers | Retained |
| Compose teardown with volume deletion | Compose-managed and anonymous storage may be deleted; declared external volumes are excluded | Removed | Bind source bytes are outside this operation |
| Explicit deletion of an unused external volume | That volume's data is deleted; external is not a deletion lock | Independent | Host bind bytes are outside this operation |
| Docker Desktop data purge, factory reset, data VHDX deletion, WSL distribution removal or destructive reinstall | Docker-managed storage can be lost | Can be lost | Separate Windows bind files might survive, but do not constitute a complete database recovery set |
| Physical host-disk loss | Lost when Docker storage resides on that disk | Lost on that disk | Also lost if stored on the same disk |

Docker distinguishes container storage from volume storage and excludes declared
external volumes from Compose teardown, including its volume-removal option.
Explicit external-volume deletion is a separate operation. See
[Docker volume lifecycle](https://docs.docker.com/engine/storage/volumes/) and
[Compose teardown semantics](https://docs.docker.com/reference/cli/docker/compose/down/).
The tested teardown option is deliberately excluded from ordinary launch.

An unused volume can still contain the only business database. “Unused” means no
container currently references it, not that it is disposable. Prune behavior
depends on the subcommand/options/version; never use a global prune as a Rowad
startup repair or routine space fix. Review the exact
[Docker prune documentation](https://docs.docker.com/reference/cli/docker/system/prune/)
only within a separate reviewed maintenance operation.

## Ordinary launch and restart

1. Use the installed approved release's `deployment/scripts/start.ps1` with
   protected `C:\RowadData\config\setup.json`, under the hosting account.
   `Start-Rowad.cmd` and `Start-Rowad.ps1` in the source tree start development;
   do not use them as production shortcuts. Closing their window does not delete
   the database.
2. Let the existing guards verify installation UUID, Docker endpoint/daemon,
   project, release hashes, database identity, external volume and protected
   paths before startup. Preserve the three enabled durability settings.
3. If startup refuses missing or mismatching storage, stop and investigate the
   recorded engine, volume, marker, disk and release configuration. Do not run
   setup, create an empty volume, rewrite identity hashes, switch Compose files,
   or restore/reseed automatically to silence the failure.
4. Keep reset/purge/prune, volume deletion, filesystem deletion and teardown
   commands out of ordinary launch shortcuts and startup tasks. Never append
   cleanup to a shortcut as a retry branch. The reviewed development launcher
   removes its two disposable error/output logs and an obsolete development JAR
   during a checked build replacement; these are not business storage and do not
   authorize wider cleanup.

## Planned container replacement

1. Establish the exact installed identity and a usable recovery point before the
   maintenance window. Retain needed Docker diagnostic logs before removal; their
   container-managed history can disappear. Quiesce writers through the approved
   maintenance workflow and serialize against backup/recovery/update operations.
2. Record the existing app/web/db container IDs, image IDs and effective mounts,
   volume identity, database system identifier/OID, marker and release hashes.
   Stop the application writers before orderly PostgreSQL shutdown.
3. Replace only the intended installed containers using the same approved release
   and explicit project. Preserve all volumes and protected bind sources. Use no
   build/pull, first-install initialization, volume deletion or destructive reset.
   An external volume declaration does not protect against an administrator's
   separate deletion command.
4. Resume via guarded installed startup. Verify the expected new container IDs,
   unchanged storage/database/release identity, effective mounts, durability and
   recorded business/file hashes. Do not declare success based solely on a healthy
   container. Instruction 143 specifies the separate application/reboot proof.

## Missing storage, Docker data damage or host loss

Close business access and preserve the surviving evidence. Check the known local
engine and actual physical disk mapping before concluding that bytes were deleted:
an incorrect context, release or project can expose a different empty installation.
Do not create or enroll that installation as a repair.

Use the verified coordinated recovery set and matching offline release in isolated
restore staging; validate database, receipt originals, task **and complaint-only**
files, file references/hashes, configuration and secrets before reviewed activation.
Use the existing guarded recovery procedure and identity rebind rules. Do not copy
a running PostgreSQL data directory/VHDX and assume it is a consistent backup.
Docker's [Desktop backup guidance](https://docs.docker.com/desktop/settings-and-maintenance/backup-and-restore/)
does not replace the application's coordinated recovery-set verification.

The current Docker data VHDX, uploads and planned local backup share C:'s Lexar
SSD. D: is a distinct Kingston SSD but also holds the EFI system partition; it
is not a configured independent backup. Different letters/partitions do not prove
independent failure protection. Keep a verified separately retained recovery copy,
matching release and independent password recovery records outside the sole host
failure boundary. Actual backup placement and restore acceptance remain pending;
see [the physical storage map](production-storage-layout-142.md).

## Disposable verification

Run `tests/release/storage-safety.Tests.ps1 -ResultPath <fresh-absolute-json>` using
PowerShell 7. This is a test entry point, never a production launcher.

The test uses a fresh protected `C:\RowadBuildCache\disposable\rowad-safety-144-<UUID>`
fixture, a locally present immutable Alpine image ID, no network, a unique Compose
project, a labeled external volume and a labeled Compose-managed volume. It copies
one known random original to disposable volumes and a container layer, retaining
the host source. This is a storage-lifecycle test; it does not run the accounting
application or claim PostgreSQL/business/reboot acceptance.

The native checks compare SHA-256 and external volume identity after actual
container removal/recreation and ordinary teardown. They demonstrate loss of
writable-layer-only bytes, managed-volume loss under destructive teardown, empty
managed-volume recreation, preservation of external bytes under that same teardown,
and refusal to start after explicit deletion of the disposable external volume.
The launch-source audit rejects injected destructive command examples.

Deletion targets are internally generated exact names and ownership labels; the
guard rejects `rowad_pgdata` and foreign names before any deletion lookup. Cleanup
uses only exact owned resources. No global prune, Docker purge/reset, VHDX/WSL
deletion, host reboot or physical disk destruction is executed. The fixture host
original and command/evidence record are retained. Destructive whole-engine/disk
experiments require a separate disposable machine, not this Docker installation.

Executed result: **28 checks PASS**, including actual native Docker operations
and byte comparisons. The fixture original is 65,537 bytes; its SHA-256 is
`97a60e726540e9f1bc6aaaeab79962003ec5559da5a93c17c90c1d9529f38354`.
All exact owned test containers/volumes were removed; the protected host fixture
and original are retained. The mandatory release registry now includes
`storage-safety`; its existing 48 evidence-validator checks also pass.

The current Desktop `Start-Rowad-Production - Shortcut.lnk` was read without
launching or changing it. It points to the separate working checkout's
`C:\Users\Neo\Desktop\Accounting App\rowad\Start-Rowad-Production.cmd`, with
empty arguments. That wrapper, its PowerShell entry point, `Production-Launcher.ps1`,
the checkout's guarded `start.ps1` and its two development wrappers were also
audited: no destructive storage operation was found. This production wrapper
selects the verified installed bundle's start script; its existence does not
establish a complete installation or qualify that bundle. It defaults to
`C:\RowadData\config\setup.config.json`, while the preparation source retains
canonical `setup.json`; reconcile the approved shortcut/configuration at installation
handover. This instruction changes neither wrapper nor shortcut. The audit is
limited to these named current-user/source entries, not other users or all future
installed bundles.

Native results/commands/source hashes are retained in workspace-root
`production-records/STORAGE_SAFETY_DISPOSABLE_TESTS_144_VERIFIED.json`;
`INSTRUCTION_144_DESKTOP_SHORTCUT_AUDIT.json` records the additional six scripts
and shortcut target/hash. `PRODUCTION_STORAGE_SAFETY_144.json` seals the evidence
hashes and limitations. The earlier `STORAGE_SAFETY_DISPOSABLE_TESTS_144.json`
records an initial overstrict audit rejection of the legitimate obsolete JAR
cleanup, before any test volume was created; it is retained as history, not a PASS.
A disposable PASS does not close instruction 143 or approve production launch.
Prior source copies are retained in `provenance/instruction-144-before`.
