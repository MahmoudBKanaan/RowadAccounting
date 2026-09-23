# Isolated full restore drill (21.05)

`deployment/scripts/restore-drill.ps1` is the only full-drill entry point. It
requires a published successful restic snapshot in the protected host status,
a separate `rowad-restore-*` app and database that are healthy, and the
independent `C:\RowadData\status\verified-restore.json` record from the
preceding restore stages. A `pg_restore --list` result is not that record.

Copy `restore-drill.config.example.json` to protected
`C:\RowadData\config\restore-drill.json` and fill in the isolated container
IDs, loopback HTTPS origin and the SHA-256 of an agreed benign PDF design.
The verified-restore record must identify the same snapshot and cutoff as
`C:\RowadData\status\rowad-backup-status.properties`, the matching release,
schema version, sequence reconciliation, operator, Docker-available time,
restored file/document hash counts and sample IDs/hashes. Its example file
here documents the required fields; copying the example is not verification.
The record also names the next monthly drill owner and UTC date; a passing
result publishes measured seconds and recovered cutoff in protected host
status for the manager view. The final offline bundle carries this runner,
its test fixture, pinned dependencies and Node executable.

After those checks, the runner adds four disposable role accounts and one
catalog item to the isolated copy only. The seed refuses collisions and never
changes a restored account. The browser suite signs in as every role, checks
Arabic/RTL and bundled font rendering, exercises order/invoice/payment/
receipt/refund and task/file workflows, checks old document/file bytes, and
exports all eight reports. It saves protected screenshots, PDF/ZIP artifacts,
hashes and a workflow JSON record. The runner measures from recorded Docker
availability through the completed workflow and publishes PASSED only within
the two-hour target. Failed/incomplete work stays FAILED or NOT_PERFORMED.

The audio check activates and tests sound with a user gesture. Browser/device
audibility still needs an operator listening on the test PC; screenshots and
`aria-pressed` alone cannot prove speaker output. Saved PDF files likewise
need an Arabic visual/text inspection before a final release signoff.

This folder currently contains the runner contract and a negative preflight
result. No completed snapshot, matching offline bundle, or verified restored
instance exists on this host, so the full business drill has not run.
