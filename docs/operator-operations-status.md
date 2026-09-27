# Operations status input contract

The authenticated operations page requires protected system-manager membership
and `operations.read` (owner decision 00.03). Its two manager actions queue a
new backup or an isolated restore verification for the approved Windows host
worker. They cannot execute an arbitrary command or replace live data. The
general actuator/health endpoint remains separate from LAN clients.

Set `ROWAD_BACKUP_STATUS_MANIFEST` to an absolute, host-protected local file
named `rowad-backup-status.properties`. Do not place this file in the source
repository, restic repository, web static root or a client share. Permit the
backup account to publish it and the application account to read it; deny
ordinary LAN/client accounts. The application reads at most 2,048 bytes, refuses
symbolic links, duplicate or unknown keys, and returns only parsed state enums
and UTC instants. It never returns the manifest path, file contents, host command
output, restic IDs, repository location, passwords or credentials.

The production Compose file mounts only the dedicated host status **directory**
read-only at `/var/lib/rowad/status` and sets the app's manifest path there.
Mounting the directory (not the individual file) lets the app see an atomic
host-side replacement. Create `ROWAD_HOST_STATUS_ROOT` with restricted ACLs
before startup; an absent status file is a visible unavailable state.

The host backup procedure publishes only these
fields, using a temporary sibling file and an atomic replace after validation:

```properties
schemaVersion=1
backupState=SUCCEEDED
lastAttemptAtUtc=2026-09-23T00:00:00Z
lastSuccessfulAtUtc=2026-09-23T00:00:00Z
restoreTestState=NOT_PERFORMED
```

Allowed `backupState` values are `NEVER`, `RUNNING`, `FAILED`, `SUCCEEDED`.
Allowed `restoreTestState` values are `NOT_PERFORMED`, `PASSED`, `FAILED`.
For a performed restore test, include `lastRestoreTestAtUtc`. For a running,
failed or successful backup attempt, include `lastAttemptAtUtc`. A successful
backup must include its actual `lastSuccessfulAtUtc`. A later failed/running
attempt must preserve the previous successful time. A schedule being installed
or a command merely starting is never a successful backup. The page warns when
the last actual success is more than 26 hours old. A `RUNNING` attempt older
than six hours is displayed as stale, not as ongoing success. An absent or invalid file
is shown as unavailable, not healthy.

A completed independent full restore drill also publishes the measured
`lastRestoreTestDurationSeconds`, `lastRestoreTestCutoffUtc`,
`lastRestoreTestOperator`, `nextRestoreTestAtUtc`, and `nextRestoreTestOwner`
as one validated group. The next date must be after completion and within 35
days. The manager page shows these safe fields; it does not expose the snapshot
ID, repository, secret record, host paths, or drill artifacts. A failed drill
does not retain a previous passing drill's measured details as its latest
result. A local staging rehearsal or `pg_restore --list` cannot publish PASSED.

Disk values come from the existing upload-admission capacity probe and show
its 80%/90% warning and reserve/block level. App/database/migration/maintenance
and clock status come from the existing sanitized in-process health summary.
None of these summaries replace inspecting protected host logs or doing a real
monthly restore drill.
The app writes only a bounded fixed-action request to its dedicated
`backup-commands` bind mount. A scheduled host worker publishes a heartbeat
every minute, consumes one request, and writes a sanitized result to the
read-only status mount. The actions are `BACKUP` and `RESTORE_VERIFY`; a second
request is rejected while one is queued or running. A backup becomes the
published current snapshot only after restic succeeds, repository checking,
an isolated complete file restore, recovery-manifest hash checks, and a temporary
network-isolated PostgreSQL restore with schema and core count checks. The
previous published snapshot survives a failed attempt. Retention preserves at
least the latest two production snapshots. Restore verification reads the
published snapshot into an isolated host directory and checks its contents and
restored database facts;
it does not stop the live app or activate recovered data. A full database/app
restore drill remains a separate monthly qualification.
If PostgreSQL is too unavailable to recheck the current session and grants,
the protected page cannot authenticate a reader; use protected host logs for
that outage rather than exposing an unauthenticated diagnostics route.
