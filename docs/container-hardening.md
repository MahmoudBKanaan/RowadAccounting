# Production container restrictions

Instruction 117 preserves the production Compose restrictions, checks the
rendered configuration and exercises the volume initializer on disposable Linux
storage. See [the final runtime record](evidence/117-container-hardening-final.json)
and [verification notes](evidence/117-container-hardening.txt).

| Role | UID:GID | Memory | PID limit | Writable tmpfs | Additional capabilities |
| --- | --- | --- | --- | --- | --- |
| Database | 999:999 | 768 MiB | 128 | `/tmp` 64 MiB; PostgreSQL socket directory 16 MiB | None |
| App | 10001:10001 | 1792 MiB | 256 | `/tmp` 256 MiB; separate bounded shared memory 256 MiB | None |
| Web | 101:101 | 128 MiB | 64 | `/tmp` 16 MiB; Nginx cache 32 MiB; run directory 8 MiB | None |
| Maintenance | 10002:10002 | 256 MiB | 64 | `/tmp` 64 MiB | None |
| Volume initializer | 0:0 | 64 MiB | 16 | None | CHOWN only |

Every role has a read-only root, drops ALL capabilities, and uses
`no-new-privileges`. Tmpfs mounts retain `nosuid,nodev`; app/web/maintenance
private temporary directories have explicit ownership and mode 0700. Docker
logs use `json-file`, `max-size=10m`, `max-file=3`. Long-running services use an
init process. Maintenance also has a 0.50 CPU ceiling and memory+swap limit equal
to its memory allowance. Existing optional CPU profiling overrides are unchanged.

The app has only the explicit upload, report, log and backup-command writable
binds. Policy, logo approval and backup-status mounts are read-only. Web receives
only the server TLS directory, read-only. Database storage uses the external
Linux volume with `nocopy`; only db receives its administrator password file.
App and db publish no host ports. Web exposes only `192.168.1.3:443`; the database
network remains internal. No service receives the Docker socket, host PID/IPC
namespace, devices, extra capabilities or the whole host secrets directory.
Maintenance mount sources reject cloud paths, comma delimiters and reparse
points, including linked ancestors of an otherwise nonexistent path.

## Initializer behavior

`db-volume-init` is a root exception for one short task. Its exact entrypoint is:

```text
chown 999:999 /var/lib/postgresql/data
```

It has no network, no secrets, no shell, no recursive option, no restart policy
that repeats the task, and only its named volume. Database startup waits for its
successful completion. The initializer changes the volume's top directory owner;
it does not repair descendants or silently normalize existing database files.
Unexpected child ownership needs a separately reviewed recovery procedure.
The one-shot task is safe to rerun; changing the top directory's ownership can
change that directory's metadata.

The actual test used the exact Compose service with only the external volume
name changed to a labeled UUID fixture. A fresh empty root became `999:999:755`.
A populated root was deliberately reset to `0:0:700`; the initializer repaired
it to `999:999:700`. Child files/directories had distinct owners, unusual modes,
a directory with mode 0000, a hard link and a dangling symlink. SHA-256 and
UID/GID/mode/size/mtime/ctime/inode/link-target snapshots remained identical after
the repair and another run. The actual initializer's inspected limits,
capabilities, root filesystem, network and mount matched the production recipe.

## Temporary backup and restore jobs

The maintenance runner now uses a shared restriction argument builder, including
explicit log rotation. Its `References` dry-run reports the same private database
network as its actual invocation.

The isolated backup database health check now creates its own labeled Linux
volume, initializes only that empty volume's root with CHOWN, and starts
PostgreSQL as 999:999 with a read-only root, dropped capabilities, bounded tmpfs,
memory/PIDs and rotated logs. It removes only the named, label-verified fixture
container and volume. Local trust authentication is confined to this isolated
network-none verification database. The real custom-archive smoke test passed
both restoration/fact comparison and rejection of intentionally wrong counts.

Manual restore's maintenance process now has bounded memory/PIDs, an init process
and log rotation. Isolated restore's empty-volume check, ownership initializer
and database also retain read-only roots and explicit limits/log rotation.
Their existing restore destinations, credentials and activation gates remain
controlled by the restore procedures. A live production restore was not run.

## Repeat the verification

Configuration check (Docker Compose CLI required; no engine startup or container):

```powershell
pwsh -NoProfile -File .\deployment\scripts\verify-container-hardening.ps1
```

Actual disposable tests (already-loaded pinned PostgreSQL image and Linux amd64
engine required; no image pull or host production mount):

```powershell
pwsh -NoProfile -File .\deployment\scripts\verify-container-hardening.ps1 `
  -RunDocker -EvidencePath 'C:\Verification\117-new-run.json'
```

Use a new evidence path with an existing parent directory. The verifier builds
a dummy Compose environment under the Windows temporary directory and reads no
production credentials. Runtime fixtures use UUID names and ownership labels;
cleanup checks those identities before removing anything. It never runs the
production db/app/web services or mounts `rowad_pgdata`. Success is reported only
after cleanup. No shared-store prune is performed.

The Linux probes verify numeric UIDs, zero effective/bounding capabilities,
NoNewPrivs=1, seccomp filter mode, read-only root/sample volume enforcement,
writable tmpfs with its declared size, and actual cgroup memory/PID limits.
Docker log rotation options are inspected; this is not a log-flood/rotation
turnover stress test.

App/web/maintenance UID probes use the pinned PostgreSQL image solely to exercise
OS policy. They do not test current app/browser/PDF binaries under load. A new
approved current-source release is still unavailable under item 115, and item
116's LAN/TLS/approval/bootstrap prerequisites still apply. Current workload
qualification, protected Windows bind access by actual container UIDs, and
resource sizing under agency load remain later acceptance work.

`tests/release/container-hardening.Tests.ps1` runs without Docker. It checks a
normalized dummy Compose fixture, 31 security regressions, canonical Dockerfile
users, the maintenance runner's generated arguments and unsafe mount paths. It
is included in Windows release-guard CI. The release packager additionally runs
the actual rendered-source configuration checker before packaging images, so
the fixture alone is not release approval. The helper, verifier and this guide
are mandatory release inventory files.
