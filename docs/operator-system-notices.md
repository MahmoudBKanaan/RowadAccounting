# Workstation storage, clock and readiness notices

`GET /api/v1/system/notices` requires a current authenticated session. It is
read-only and no-store. It returns only maintenance, storage-level, clock-code
and host-check state enums plus a fixed Arabic storage message. The protected
`/admin/operations` page retains the more detailed, manager-only measurements.
Neither route exposes a disk path, host command, backup repository, credential
or control action.

The application always checks its mounted upload filesystem, PostgreSQL size
against the configured database budget, and upload/backup reserve before
accepting a *new* upload. Warnings start at 80% and 90% for either measured
filesystem or the database budget. Insufficient reserve or an unavailable
measurement blocks new uploads; no old attachment, document, payment or task
is deleted or rewritten. An unconfigured host manifest does not falsely claim
to measure a separate backup disk: it uses the actual upload mount and labels
the broader host check `NOT_CONFIGURED` on the manager page.

To provide the additional host/backup-volume measurement, set
`ROWAD_HOST_STATUS_MANIFEST` to an absolute, ACL-protected file named exactly
`rowad-host-status.properties`. Keep it outside the repository, web root and
client shares. Grant only the host operator process write access and the app
account read access. The existing production status-directory read-only mount
at `/var/lib/rowad/status` may contain this file. A host-side operator check
publishes the following five fields as UTF-8 text, with no comments or secrets:

```properties
schemaVersion=1
checkedAtUtc=2026-09-23T00:00:00Z
diskTotalBytes=1000000000000
diskUsableBytes=400000000000
clockState=PASSED
```

`diskTotalBytes` and `diskUsableBytes` must be actual values for the chosen
host/backup volume, not a schedule or forecast. Allowed `clockState` values
are `NOT_CHECKED`, `PASSED`, `DRIFT` and `BACKWARDS`. A `PASSED` result means
an operator compared the server clock with a trusted *local* reference and
checked monotonic progress; merely writing the current host time is not a
clock check. Do not add an Internet time dependency. Publish by writing a
temporary sibling and atomically replacing the file only after the entire
check succeeds. This task provides the read-only consumer and contract, not a
host scheduler or producer. Until that producer is configured, the UI says
`NOT_CONFIGURED`/not checked instead of claiming success.

The reader rejects an absent, nonregular, linked, oversized, malformed or
unknown-key file. Checks older than 26 hours are stale; timestamps more than
two minutes in the future are invalid. When a configured file is stale or
unavailable, new uploads fail closed and the manager page shows the host
check problem. The app also detects local backwards wall-time/monotonic jumps
and app/database clock skew. A later `PASSED` operator check can clear the
workstation warning, while the historical observation remains visible to
managers. Clock notices never alter financial or task timestamps.

## Backup repository partition

The backup card uses a separate protected host measurement of the partition
containing the approved local Desktop restic repository. The host operator's
`Measure-BackupDisk.ps1` reads the actual Windows `DriveInfo.TotalSize` and
`AvailableFreeSpace` for that repository partition, then subtracts the
configured untouched reserve and, when staging shares the partition, the
staging allowance to report space available for a new backup. It writes a
bounded `rowad-backup-disk.properties` file in `C:\RowadData\status`; only
the partition letter, measurements and time reach the manager API. The
repository path and configuration remain on the host. Registration of the
approved backup schedule measures once and then repeats every 15 minutes.
If a measurement is absent, invalid or over one hour old, the page shows
unavailable or stale instead of reusing the upload filesystem's capacity.

Workstations distinguish a confirmed server maintenance response (read-only),
a server dependency failure (temporarily degraded), and an actual connection
loss (offline). PDF-render and backup failures remain separate from a
successful business commit; staff should inspect the saved order/receipt
before retrying an uncertain command. Protected local logs contain bounded
error class/frame evidence; UI responses contain only actionable summaries.
