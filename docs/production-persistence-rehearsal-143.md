# Persistence rehearsal — instruction 143

Status: **BLOCKED / NOT RUN**, observed on 2026-10-08. This instruction remains open.

The current local Docker engine is available, but has no containers. Exact lookup
of `rowad_pgdata` returns no volume and its inspection returns `no such volume`.
`C:\RowadData\config\installation.json`, `setup.json`, and the installed
`config\release\compose.yaml`, `production.env` and `manifest.json` are absent.
The uploads parent exists, but `uploads\final` is absent. The existing production
configuration identity guard refuses this incomplete installation.

There is no verified production database/application in which to save an order,
installment/receipt, linked task or complaint-only attachment. No IDs, amounts or
baseline hashes were obtained. Containers were not recreated and Windows was not
rebooted. No production volume, substitute database or initial installation was
created. A reboot without a saved, verified baseline cannot establish persistence.

The pinned PostgreSQL image is now locally available; the earlier missing-image
observation is historical. That image alone does not provide a production release,
installation identity, application or database. The absent volume must trigger
independent installation/recovery review under instructions 138–139, rather than
automatic initialization. Partial host directories do not establish a fresh host.

## Evidence retained

Workspace-root `production-records/PRODUCTION_PERSISTENCE_REHEARSAL_143.json`
contains timestamped native Docker command arguments, exit codes and selected
metadata; required-path existence; Windows last boot time; source hashes; the
actual existing guard refusal; and explicit NOT_RUN stages with null baseline
IDs/amounts/hashes. It contains no credential values or environment dumps.

The accompanying `INSTRUCTION_143_PERSISTENCE_PREFLIGHT.ps1` repeats only these
read-only prerequisite checks into a fresh evidence file. It never creates a
volume, starts an installation, writes business records, replaces containers or
reboots Windows. Its output must not be presented as a successful rehearsal.

## Required installed-host rehearsal

Run only after the existing installation is recovered and independently verified,
or a reviewed guarded first installation has completed. Retain the evidence in
protected `C:\RowadData\runs\persistence-143\<run-id>` and preserve a reviewed
copy separately. Do not put credentials or session cookies in the evidence.

1. Establish the baseline on the approved release. Verify the protected host
   paths, local Docker endpoint and installation identity using the existing
   guards. Record installation UUID, project `rowad`, Docker daemon ID, external
   volume name/driver/scope/creation time/mountpoint/ownership label, PostgreSQL
   system identifier, `rowad` database OID, schema version and data directory.
   Record marker/release/configuration hashes, app/web/db image IDs, container
   IDs, effective mounts, Windows boot time and all three effective durability
   settings (`fsync`, `synchronous_commit`, `full_page_writes` must be on).
2. Through the normal authenticated application, save a uniquely labeled known
   order and a positive partial installment. Record actual committed order,
   line, payment/installment and receipt IDs/numbers, currency, decimal amounts,
   net/tax/gross totals, paid amount, remaining amount and relevant states. Use
   the actual approved catalog/pricing; do not insert financial rows by SQL.
   Wait for the immutable receipt original to become ready, then record its
   stored byte count/SHA-256 and the downloaded original's byte count/SHA-256.
3. Create a task linked to that same order and selected order lines. Finalize
   a known supported attachment through the normal upload/binding flow. Record
   task/order/line links, task state, upload/file/storage IDs and original input
   byte count/SHA-256. Independently hash the finalized host `blob` and download;
   both must match the input. Record their exact protected storage path.
4. Create a complaint with a separate known supported attachment, without a task
   link. Record complaint/file/storage IDs and input, finalized host `blob` and
   download byte counts/SHA-256. Verify the file has the expected complaint
   reference and **zero task-attachment references**. A file also attached to a
   task does not exercise complaint-only persistence.
5. Persist and flush the complete baseline before disruption. Confirm every
   operation committed and every original is available; record timestamps.
   Suspend unrelated writers/cleanup that could alter the test records. Retain
   a verified recovery point and needed diagnostic logs before replacement.
6. During serialized maintenance, reverify the existing identity and recreate
   the approved db/app/web containers from the installed release configuration,
   explicitly selecting project `rowad`, with no build/pull or volume deletion.
   Preserve `rowad_pgdata` and all protected host binds. Do not run setup,
   `down -v`, volume prune, restore/reseed or switch to development Compose.
   Record old/new IDs: actual replacement requires changed container IDs.
   Use the guarded installed startup path and recheck effective mounts/identity.
7. Before reboot, independently read the same IDs, amounts, states and links and
   rehash every stored/downloaded original. Compare the entire identity and
   release baseline; container IDs may change, storage/database identity must
   remain stable. A missing file, new database or regenerated receipt is failure.
8. Save and flush replacement evidence and a protected continuation record with
   exact run ID, baseline path/hash and next stage. Reboot Windows normally in
   the maintenance window, then resume this same run under the hosting account.
   Record a later Windows `LastBootUpTime` to prove a real OS reboot; Docker or
   application restart alone is insufficient. Verify the approved startup path.
9. Repeat all identity, durability, business/link and stored/download byte checks
   after reboot. Preserve original baseline and both comparison results. Confirm
   the complaint file remains complaint-only and the installment/receipt exists
   once with unchanged amounts. Mark PASS only when both comparisons and actual
   replacement/reboot evidence pass. Any unavailable stage remains NOT_RUN.

Previous mocked identity checks, disposable recovery tests, storage inventory and
Compose configuration checks cannot substitute for these installed-host results.
Do not regenerate or overwrite a mismatching stored original to make a comparison
pass. Production launch remains unapproved while this acceptance is incomplete.
