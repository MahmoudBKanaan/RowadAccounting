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
and UTC instants. Instruction 152 additionally displays the validated full snapshot
ID and source cutoff to protected managers for matching recovery evidence. It
never returns the manifest path, raw file contents, host command output,
repository location, passwords or credentials.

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
the verified source cutoff is more than 26 hours old; this is escalation, not
the business tolerance. The owner selected 24 hours maximum data-loss exposure
and retained daily 03:00 Riyadh snapshots. The page warns at cutoff age 22 hours
and flags tolerance breach above 24 hours. It displays cutoff, snapshot ID and
cutoff age separately from completion. A completion-only legacy record has no
verified exposure age. See `backup-data-loss-alerts-152.txt`. A `RUNNING` attempt older
than six hours is displayed as stale, not as ongoing success. An absent or invalid file
is shown as unavailable, not healthy.

A completed independent full restore drill also publishes the measured
`lastRestoreTestDurationSeconds`, `lastRestoreTestCutoffUtc`,
`lastRestoreTestOperator`, `nextRestoreTestAtUtc`, and `nextRestoreTestOwner`
as one validated group. The next date must be after completion and within 35
days. The manager page shows these safe fields; it does not expose the
repository, secret record, host paths, or drill artifacts. The separately
displayed snapshot ID identifies the verified backup, not a claim of full drill
completion. A passed drill with a recorded next date in the past is flagged overdue.
A failed drill
does not retain a previous passing drill's measured details as its latest
result. A local staging rehearsal or `pg_restore --list` cannot publish PASSED.

Disk values come from the existing upload-admission capacity probe and show
its 80%/90% warning and reserve/block level. App/database/migration/maintenance
and clock status come from the existing sanitized in-process health summary.
None of these summaries replace inspecting protected host logs or doing a real
monthly restore drill.
Scheduled failures are read from the same read-only status directory's bounded
`scheduled-backup-last-run.json`. Only an allowlisted failure code/time is shown;
unknown, oversized, duplicate-key, linked or invalid input produces an unavailable
reason. Direct backup failure without recorded detail stays explicit unknown.
No raw exception or console output is returned. Common host run logging writes
the safe code before task failure returns, including unavailable Docker.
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

## Operational measurements (verification 166)

The protected operations response also exposes independent, read-only aggregates
from the implemented `document_job`, `report_job` and `login_throttle` stores.
Document and export cards show failed/retrying/queued/running counts, expired
RUNNING leases, and work due for at least five minutes. These are investigation
signals: maintenance can delay work, and a configured renderer is not a successful
render canary. The oldest active work and latest update to a job recording an
error are displayed without job identifiers, payloads, worker identities or raw
error messages. Each new aggregate query has a three-second statement timeout;
a failed query reports UNAVAILABLE and null counts independently of the others.

Login counters describe the existing fifteen-minute throttle buckets. Failure
totals use IP buckets only, so the same failure is not counted again from its
username bucket. Current IP and username blocks are separate counts. These are
not a complete login history, and contain no names, addresses or subject hashes.
No generic API-audit traffic or store is introduced.

`Measure-CertificateStatus.ps1` reads the existing production TLS utility's
public-certificate Status result and atomically publishes the bounded (768-byte)
`rowad-certificate-status.properties` beside the backup manifest. Use PowerShell
7 under the approved hosting identity with the protected `C:\RowadData\status`
directory already provisioned. It does not renew certificates, change trust,
or read private keys. The existing backup-disk task invokes this probe at logon
and every fifteen minutes; its failure does not suppress the disk probe.
The release includes this script and schedule registration requires it and
`Manage-ProductionTls.ps1`. Installation and schedule activation are separate
from source verification; an absent producer is visibly unavailable.

The certificate reader rejects missing, malformed, oversized, duplicate or
unexpected fields and measurements more than two minutes ahead. It marks a
measurement stale after one hour and recomputes validity from the current app
clock and recorded certificate dates. Server renewal warns at thirty days;
CA rollover warns at ninety days. Expired or not-yet-valid certificates cannot
show healthy. This measures LOCAL CERTIFICATE FILES ONLY; the served endpoint's
certificate and each client's trust still require separate verification.

The page polls its protected read every five seconds. A failed refresh clears
the cached status cards and action controls. A successful response older than
fifteen seconds, or one more than two minutes ahead of the browser clock, is
not displayed as a current status. A one-second page timer also expires cached
observations while a refresh is pending. Job/login measurements use the same
fifteen-second maximum age. This does not change business-event behavior or the
documented fifteen-second non-final-payment fallback polling.

An unavailable/stale host observation cannot make disk or clock indicators
green, including a cached PASSED clock flag. A backup without a verified cutoff
and measured age is not healthy; the existing twenty-two/twenty-four/twenty-six
hour warning, tolerated-loss and overdue boundaries remain. A recovery PASSED
flag without measured drill details and a future next-drill date is not green.
The disk figures remain the implemented upload-admission and repository probes;
verification 165's partition coverage and reserve-policy gaps remain open.

## Queue maintenance and expiry (verification 167)

The same protected response now includes `maintenance`: file-cleanup and event-
delivery backlogs, retry counts, expired delivery leases, work five minutes past
its due time, and counts of expired temporary uploads, report inputs/artifacts,
completed replay envelopes, anomalous expired IN_PROGRESS envelopes and delivery
events. Each new query has a three-second timeout and independent unavailable
state with null counters. These fifteen-second observations expire with the
page; zero backlog is a measured count, not proof that a worker is running.

Database maintenance is a read-only observation of global autovacuum enablement,
maximum database transaction-ID age, configured freeze age, estimated dead rows,
table count, tables without observed vacuum, latest observed vacuum/analyze and
statistics-reset time. Null historical observations remain unknown. An enabled
global autovacuum setting does not prove every table has been maintained or that
no table-specific override exists. No VACUUM, ANALYZE or statistics reset is
performed by this view. Investigate persistent backlog, missing maintenance
history, disabled autovacuum or transaction-age growth in the protected host.

`IdempotencyExpiryWorker` removes at most 500 expired COMPLETED replay envelopes
per hourly pass, starting after five minutes. It locks with SKIP LOCKED and
honors the shared maintenance barrier. It never removes IN_PROGRESS records,
which remain visible for investigation. The existing minimum retention is
twenty-four hours; expiry ends replay protection once the envelope is purged.
Do not assume an old key will still replay after its retention window: reconcile
an ambiguous financial command against its permanent business records first.
Payment/refund records, retained invoice/receipt snapshots/PDFs and review
provenance are separate permanent stores and are not TTL cleanup targets.

Existing upload expiry is twenty-four hours; cleanup is bounded to 128 uploads
and 128 queued file jobs per pass. Active staging streams and task/complaint
references are protected. Report dataset lifetime is twenty-four hours from
snapshot creation; READY artifacts expire twenty-four hours after completion.
Live running report leases prevent input disposal, and old orphan sweeps use
exact report filenames with reference checks. Delivery `domain_event` retention
is seven days in 500-row batches, with cascading dispatch cleanup and a durable
replay watermark. It is an operational delivery store, not a generic API audit
archive or permanent financial/review provenance. The existing hourly cleanup
cadences can leave expired rows between passes or during maintenance.

Production Compose services and backup/restore helper containers use json-file
logs with 10m size and three retained files. The existing app file logger uses
10 MB and two archives. Native run `events.jsonl` now rotates at 10 MiB with two
archives and refuses single events over 8 KiB. On a new production host script
run, diagnostics-only finalized run directories are retained for thirty days
and up to 200 eligible completed runs. The newest twenty-four hours, RUNNING or
unknown/malformed directories, and directories containing anything besides the
known diagnostic filenames are preserved. Cleanup is flat and never recurses
into recovery artifacts or permanent data. This is conservative retention, not
a hard quota for all host files; preserved/unknown directories require operator
review. No existing production log or run was pruned during verification.

## When the application cannot open (verification 168)

Use PowerShell 7 under the authorized Neo Windows hosting identity to inspect
`C:\RowadData\status\*-last-run.json` and the matching protected
`C:\RowadData\runs\<operation>-<runId>\status.json` and event files. These reads
need no app login, database or web response. Preserve per-run history: a newer
last-run success does not erase an earlier failure. Inspect state, step, exit,
failureCode and the recorded observation times; missing, stale or malformed
records and unexpected RUNNING status are uncertainty, never healthy evidence.

The scoped 168 exercise passed 12 checks and failed 6. Startup currently reports
only to console; failed disk probes and early restore refusals can leave no
failure record, killed restore workers can remain RUNNING, and generic restore
failures lack a distinguishing cause. On this PC Task Scheduler Operational
history is disabled and no installed ROWAD tasks were found. Harness captures
do not repair those native visibility gaps. Installed outage acceptance remains
open; do not depend on the broken page or expose unauthenticated diagnostics.
Exact read-only steps, boundaries and evidence are in
`docs/host-incident-visibility-168.txt`.

## Browser verification acceptance (171)

Every declared browser case remains required. The current review found 69 cases
and 59 skip guards. Across captured-build runs and corrected fixture follow-ups,
68 cases passed; the restored-copy case did not run because no approved snapshot
or installed verified restore exists. Missing prerequisites keep acceptance open.
The runner now rejects empty, failed or skipped JUnit results and Playwright
forbids focused `.only` tests. Filtered passing runs cover only their selection.
Concurrent backend/deployment edits require qualification of the final sealed
release. See `docs/browser-conditional-verification-171.txt` for the inventory,
fixture corrections, retained failed attempts and protected raw evidence.


## Release freeze preparation (185)

`C:\RowadApp\releases` now exists with protected hosting ACLs and contains no
release. The owner confirmed no approved candidate. The pending plan at
`C:\RowadData\config\production-preparation\release-freeze-185.pending.json`
keeps candidate/hash/copy unset and procedural cutover admission closed. This is
not an installed runtime interlock, a frozen candidate or activation approval.
Existing recovery materials were preserved. Follow `docs/release-freeze-185.txt`
when a verified, independently hash-approved offline candidate becomes available.
The latest launch decision is `docs/launch-decision-185.json`: STOP_LAUNCH.

## Host provisioning (186)

Protected host directories and pending setup/backup configuration are reconciled
to Neo. Production TLS is issued, its public CA is exported to production-ca-client,
and Neo CurrentUser trust passes an actual Windows chain check. The local CA
password escrow is protected on C:\RowadRecovery; it is not independent recovery
media. Existing app/database/restic credentials were preserved by metadata checks.
No credential authentication or served/client HTTPS acceptance is claimed.

The actual approved LAN interface is still Public. Firewall validation refused
this non-elevated session; effective rules could not be read. Run the prepared
`C:\RowadHostSetup-186\Complete-HostNetworkAndTrust.ps1 -Apply` in an administrator
PowerShell 7 window under Neo to perform guarded network/firewall/machine trust
completion. Inspect its protected result; conflicts stop application. Separate
LAN client checks remain necessary. This helper does not install or start ROWAD.

Twenty-three preparation checks passed; installation remains blocked by candidate,
data-classification and bootstrap-account requirements. Pending configuration is
not active. Follow `docs/host-provisioning-186.txt`; latest launch decision is
`docs/launch-decision-186.json`: STOP_LAUNCH. Prior source-bound evidence remains
historical; no mandatory release gate was closed by this preparation.

## Setup preflight (187)

Both actual `setup.ps1 -PreflightOnly` diagnostic attempts failed with native
exit 1: `Missing setup config field: bundlePath`. Protected native setup runs and
console captures identify the failure without the web UI. The owner-selected
display name, System Administrator, is saved in a new pending configuration at
`C:\RowadData\config\setup-preflight-187\setup.pending.json`. The original item
186 draft is preserved. Neither draft is approved; bundle path/hash remain null.

No approved bundle exists, so the qualifying command from that bundle could not
be run. The requested email/setup validator mismatch, Public LAN and pending
data classification also remain unresolved. Later native guards were not reached.
No disposable flags or reduced guardrails were used. Review
`docs/setup-preflight-187.txt`; latest decision is `docs/launch-decision-187.json`:
STOP_LAUNCH. Do not install until exact approved-input preflight actually passes.

## Fresh installation admission (188)

Setup apply was not invoked: the exact approved bundle/configuration and passed
preflight do not exist, and actual data classification remains pending. The
approved read-only first-install guard refused classification. A missing volume
does not establish a fresh install. Existing/unknown sources remain preserved
for provenance review and separately verified upgrade/recovery when required.

Latest Docker Linux engine API is unavailable; current storage is UNVERIFIED,
never an empty substitute. No engine start/restart or Docker mutation occurred.
Restore host engine availability through its approved startup procedure before
fresh inventory, without treating successful startup as installation approval.
Actual current LAN index is 17, Public. Read `docs/fresh-install-admission-188.txt`
and its protected assessment. Native failed setup status remains unchanged.
Latest decision: `docs/launch-decision-188.json`, STOP_LAUNCH. No roles, schema,
bootstrap or blank live database was created.

## Firewall package-filter correction (item 186 follow-up)

The owner's elevated helper run exposed a checker bug: Windows app-package
constraints were omitted, so twenty package-scoped rules looked unrestricted.
The corrected readers preserve Package and the policy still rejects genuine
broad and Docker/ROWAD/Java/Node rules. All 46 policy regressions pass; read-only
host COM metadata reproduces 20 original false flags and zero corrected flags.
No Windows rules were disabled/deleted or changed. The corrected protected helper
uses a separately recorded source-pin reconciliation and now captures protected
review records before policy refusal. Rerun the same helper -Apply in elevated
Neo PowerShell 7. Actual elevated application and LAN/client acceptance remain
pending; no installation or launch approval follows from this correction. See
`docs/firewall-package-filter-correction.txt` and its protected evidence receipt.

## Post-install business configuration (189)

There is no verified installed manager/live target on which to change credentials
or apply business data. The exact bootstrap/handoff files are absent; no cleanup
was performed or claimed. Company/catalog/staff approvals remain missing, and
source operations authorization does not independently enforce the owner's sole
named backup/restore account. Final live permissions and synthetic/test-data
absence are unverified. Do not run fixture suites or delete unknown/financial rows
in live data to make these checks pass. Follow `docs/post-install-configuration-189.txt`
after verified installation and approved inputs. Latest decision:
`docs/launch-decision-189.json`, STOP_LAUNCH. No business/credential mutation occurred.

Instruction 190 — DIRECT SHORTCUT CREATION BLOCKED (2026-10-08)
No installed release, installation marker or canonical protected setup.json.
Older workspace production shortcut preserved outside Desktop/Startup, exact bytes
and metadata retained; underlying wrappers/unrelated links unchanged. Guarded
Neo PowerShell7 direct-shortcut provisioning helper prepared at C:\RowadHostSetup-190;
actual -Apply refused missing installation without creating links. Successful
installed shortcut publication and live startup NOT RUN. No dev launcher, bypass,
autologon, engine start, setup or live dataset changes. Startup means Neo sign-in;
Docker must already be ready or operator must retry via Desktop. See production-
shortcuts-190.txt/.json and PRODUCTION_SHORTCUTS_190_* records. STOP_LAUNCH,
0/10 release gates closed; latest decision docs/launch-decision-190.json.

Instruction 191 — INITIAL COMPLETE BACKUP BLOCKED (2026-10-08)
No installed release/canonical backup-run.json/repository, unavailable engine,
zero actual ROWAD scheduled tasks. SnapshotOnce NOT RUN, full snapshot ID null.
Credential files protected/openable; authentication unverified and local restic
recovery record absent. Actual host HTTPS ConnectionRefused; Neo on-disk public
TLS chain valid, machine CA absent; second LAN/offline/boot/session acceptance
NOT RUN. No extra copy approved/configured; owner same-PC boundary retained.
No synthetic live transactions. Empty/sparse source uses SNAPSHOT_RECOVERY;
representative release qualification remains separate. Monthly source task passes
backup-run.json to a drill requiring restore-drill.json: reconcile in reviewed
candidate, never bypass installation/qualification guards. Native backup status,
secret metadata/ACL and protected inputs unchanged. See initial-complete-backup-
191.txt/.json and INITIAL_BACKUP_191_* records. Latest launch-decision-191.json:
STOP_LAUNCH; no mandatory gate closed and no backup/restore/task/live-data writes.

Instruction 192 — STAFF OPENING AND HUMAN SIGN-OFF BLOCKED (2026-10-08)
0/10 mandatory gates closed; exact candidate/install/initial backup/schedule absent.
No approver signatures received or invented; unsigned blocked approval draft and
first-real-event reconciliation/manual heightened-monitoring plan prepared only.
Designated single recovery account remains systemadmin@rowad.com; human custodian,
contact and availability acknowledgement pending. No second account imposed.
Access-gate directory empty is not open/closed service proof; no gate/firewall/
account/container change. No real orders/installments/tasks observed, no fake
transactions or DB writes, no recurring monitor activated or continuous watching
claimed. Staff access NOT OPENED. Preserve later real work on any recovery decision;
do not silently roll back to a pre-opening backup. See live-opening-192.txt/.json
and release-approval-pending-192.json. Latest launch-decision-192.json STOP_LAUNCH.
