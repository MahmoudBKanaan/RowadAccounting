# Local storage and physical failure domains — instruction 142

Configured and inventoried on 2026-10-08 for the current Windows host
DESKTOP-SLO5H96 and user Neo. This is the October host, not the September
machine described in historical storage evidence. No data, VHDX, partition,
Desktop folder, boot configuration or synchronization setting was moved.

## Actual locations

| Location | Windows backing | Failure protection established |
| --- | --- | --- |
| Docker data disk candidate: `C:\Users\Neo\AppData\Local\Docker\wsl\disk\docker_data.vhdx` | C: NTFS; Disk 1, Lexar SSD NS100 1TB, SATA | Shares the uploads, Windows and planned backup disk. Observed file/layout, not independent attestation of a deployed PostgreSQL mount. |
| Docker WSL distribution: `C:\Users\Neo\AppData\Local\Docker\wsl\main\ext4.vhdx` | Same C: volume and Disk 1 | This is the registered docker-desktop distribution disk, not a second independent data disk. |
| Live host files and finalized uploads: `C:\RowadData`, `C:\RowadData\uploads` | Same C: volume and Disk 1 | Protected local paths outside the detected sync root; directories alone do not establish a live installation. |
| Backup staging: `C:\RowadData\backup-staging` | Same C: volume and Disk 1 | Working space, not an independent backup. |
| Current Desktop: `C:\Users\Neo\Desktop` | Same C: volume and Disk 1 | The actual current Desktop is local. The older host's OneDrive Desktop finding does not apply to this user's present Desktop. |
| Planned repository: `C:\Users\Neo\Desktop\نسخ_رواد_الاحتياطية` | Same C: volume and Disk 1 | No protected repository-path/run record or initialized repository was found. This is the initializer's planned path, not an activated backup. It would not survive loss of Disk 1. |
| Offline release parent: `C:\RowadApp` | Same C: volume and Disk 1 | Planned release parent; no installed release is implied. Retain exact offline recovery artifacts separately. |
| D: NTFS, about 447 GiB | Disk 0, KINGSTON SA400S37480G, SATA | A distinct OS-reported SSD, not a second partition of Disk 1. It is not selected or initialized as the repository. It also holds the EFI System partition used by this Windows installation. |
| E: UDF optical/media volume | CD-ROM/media | Not writable data/backup capacity. |

Windows reports C: at about 953 GiB and D: at about 447 GiB. Fresh exact free
bytes, volume GUIDs, partition access paths and disk mappings are in the JSON
inventory. Free space and VHDX lengths change; do not use this document as a
current capacity measurement. VHDX file length is not guest filesystem usage.
The inventory queries did not report non-primordial Storage Spaces pools or
virtual disks. OS provider topology/health is not a controller audit, SSD wear
test or guarantee against failure.

Disk 1 has `IsBoot=true` for Windows C:, while Disk 0 has `IsSystem=true` and
the 100 MiB EFI System partition. Losing/removing the Kingston may therefore
prevent this Windows installation from booting even if C: survives. No boot
repair, disk removal or relocation is authorized by this inventory.

The current detected OneDrive account root is `C:\Users\Neo\OneDrive`.
The selected host paths, current Desktop and observed Docker disk files lie
outside it. Docker uses the local `desktop-linux` context, the Desktop Linux
named pipe, and a Linux `/var/lib/docker` root; that Linux path is inside the
VM storage and is not a separate physical Windows disk.

## Configuration and refusal rules

The shared guard now checks configured OneDrive environment/account roots,
Windows SyncRootManager registrations, Dropbox path metadata and an optional
protected inventory of additional roots. It compares canonical path boundaries
case-insensitively, so a renamed synchronization root such as “Private Documents”
is still refused. It rejects UNC/relative paths, common sync-provider names,
linked ancestors and offline/recall cloud placeholders. Missing descendants
cannot conceal a linked parent. The same guard is used by live host-file
validation, provisioning, setup, backup preflight and repository initialization.

Setup and normal startup also check the observed Docker VHDX paths, including
selected disk-location settings and Docker's registered WSL roots. Missing or
ambiguous data-disk candidates cause refusal. A boot-only ext4.vhdx does not
qualify the data disk. A remote context or DOCKER_HOST override is refused:
local VHDX evidence cannot qualify a different engine's storage. These checks
read metadata and do not start/stop WSL or move/copy a live disk image.

Additional clients can synchronize arbitrary folders without Windows
registration. Review all clients under the actual approved hosting/backup
account; this inventory cannot prove absence of every unregistered sync job.
For reviewed custom roots, use the template
`deployment/templates/synchronization-roots.example.json` as a worksheet and
retain the completed protected `C:\RowadData\config\synchronization-roots.json`.
The file is optional and was not created here. When present, its exact bytes
are added to the encrypted protected recovery inventory. Preserve it with the
other approved host configuration; do not remove an exclusion to make startup
pass. Rerun discovery when the operating account or sync-client setup changes.

## Capacity versus disk failure

Setup now resolves host data, bundle and backup paths to actual Windows volume
identities. The existing approved capacity envelope still requires a shared
Windows volume; it does not certify independent backup protection and does not
silently select D:. A changed backup layout needs its reviewed capacity and
recovery policy, not a drive-letter substitution.

Backup preflight likewise uses actual containing-volume identity and measured
free bytes. Staging and repository growth on one volume are summed with one
untouched reserve. Separate partitions have separately measured free space and
reserves even when they share one physical disk. Capacity passing on two
partitions does not imply protection from that disk's failure.

The classifier distinguishes:

- Same volume: shared free-space budget and shared disk failure.
- Different volumes on one reported disk: separate free-space budgets, shared disk failure.
- Distinct direct disks reported by Windows: different disk-device failure exposure, shared host/power/controller/site risks.
- Unknown/virtual/pooled backing: no claim of independent physical protection.

Every upload/Docker-to-planned-repository comparison on this host is the first
case. A backup on C: is still useful for some logical recovery scenarios, but
it is not protection from C:'s SSD loss. No independently retained off-host or
offline copy is evidenced. D: provides a distinct observed device but retains
the boot dependency and shared-host risks described above; it is not a complete
disaster-recovery solution by itself. No new repository or retention job was
created as part of this instruction.

## Reproduction and verification

Run the read-only collector from the reviewed source using a fresh output file:

```powershell
pwsh -NoProfile -File deployment/scripts/Get-ProductionStorageLayout.ps1 -ResultPath <absolute-new-output.json>
```

`-BackupPath <absolute-path>` inventories an explicit candidate without selecting,
creating or moving a repository. Without it, the collector uses an existing
protected repository/run record or labels the current-Desktop default as planned.
It maps nonexistent planned paths through their actual existing ancestor and
records their absence. Query failures are marked UNVERIFIED, never “no disks”.
Collection is scoped to the current user; it does not enumerate other users'
sync clients or start their WSL distributions. No serials, credentials, proxy
values or private configuration contents are published.

35 focused storage/sync checks pass, including real Windows volume/partition
queries, renamed-root discovery, link refusal, physical-domain classification,
the actual backup capacity block and Docker endpoint/data-file refusal cases.
The existing host-persistence test also verifies that a present additional-root
policy is copied and hashed by the real recovery staging loop. Storage-layout
is mandatory in the complete release test registry. Installed backup/restore,
dedicated-account execution and disk-loss/boot recovery acceptance remain pending.

Raw inventory: `production-records/PRODUCTION_STORAGE_LAYOUT_142_VERIFIED.json`.
Source/test assessment: `production-records/PRODUCTION_STORAGE_LAYOUT_142_ASSESSMENT.json`.
Prior source copies: `provenance/instruction-142-before`. Earlier blockers remain
open and production launch remains unapproved.

Primary documentation checked 2026-10-08:
[Windows Get-Volume path mapping](https://learn.microsoft.com/en-us/powershell/module/storage/get-volume),
[Docker Desktop WSL storage](https://docs.docker.com/desktop/features/wsl/),
[Docker Desktop data recovery](https://docs.docker.com/desktop/settings-and-maintenance/backup-and-restore/).
