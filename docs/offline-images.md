# Offline service images — instruction 115

The canonical packager produces exactly four Linux/amd64 archives:

| Archive | Runtime role |
| --- | --- |
| `images/db.tar` | PostgreSQL and Compose's `db-volume-init` |
| `images/app.tar` | Production backend, isolated renderer and installed browser |
| `images/web.tar` | Frontend assets and HTTPS proxy |
| `images/maintenance.tar` | PostgreSQL dump/restore clients and restic |

The initializer uses the **same immutable PostgreSQL reference** as `db` in
`deployment/compose.yaml`. `offlineImages.initializer` records its exact
Compose reference, shared archive and expected image ID. A fifth tar is
unnecessary; import verification resolves and executes all five roles.

## Build and export

Use PowerShell 7.3 or newer, the prepared pinned toolchain/caches and a connected
Linux/amd64 builder. Supply a Docker context pointing at a separate disposable
Linux/amd64 engine with an empty image store and no containers or volumes:

```powershell
pwsh -NoProfile -File deployment/scripts/package-release.ps1 `
  -ReleaseId dev-<unique-id> -ValidationDockerContext rowad-clean-validation
```

The guarded test/source contract in [packaging.md](packaging.md) remains
mandatory. The three canonical Dockerfiles build from the private tested
context with digest-pinned bases and `--pull`. PostgreSQL is explicitly pulled
by its approved digest; an existing developer tag is never accepted as that
source. Build-time dependency downloads are permitted on the connected builder.
The offline deployment only loads archives.

The export retains the complete importable tagged OCI root. Do not replace
this with `save --platform`, a filesystem `export`, or a tar copied from an
unverified cache. The verifier checks every archived SHA-256 blob, descriptor
sizes, the complete target-platform manifest/config/layer chain, platform,
Docker import metadata and the archive's SHA-256 and byte count. Other
platforms in an upstream index need not be present; the Linux/amd64 chain must
be self-contained. Duplicate/unsafe members, missing target layers, altered
bytes and absent import references stop packaging.

Each image record stores these **separate** identities:

| Field | Meaning |
| --- | --- |
| `referenceDigest` / `pinnedReference` | Importable root descriptor and repository reference used at runtime |
| `manifestDigest` | Resolved Linux/amd64 image manifest |
| `configDigest` | Content digest of that image's configuration |
| `imageId` | Actual identity returned by Docker inspect on the builder |
| `archiveSha256` / `archiveBytes` | Exact exported tar bytes |

An image ID is never substituted for a reference digest. Production setup
derives the app/web environment references from `pinnedReference`.

## Import qualification

Different context names are insufficient: the validator compares daemon IDs
and rejects a builder alias. It refuses a nonempty validation engine and never
prunes shared images or volumes. Prepare a new disposable engine for each run;
the validator leaves imported images there for inspection.

All four archives are checked before the first import. The validation engine
then receives only those archives. Every pinned reference must resolve to its
recorded image ID and Linux/amd64 platform. Disposable containers are created
with `--pull never`, networking disabled, read-only roots, dropped capabilities
and no business-data mounts. Container identities and successful executable
exit statuses are checked for Java, nginx, PostgreSQL, maintenance tools and
the initializer's `chown`. Containers and their anonymous test volumes are
removed using unique probe names, including after a failed probe.

The app's real Arabic PDF/browser check and all web asset checks run on this
same engine **after import**. A failure prevents publication. The release
contains `images/import-verification.json`, binding all four archive records,
five loaded identities, engine IDs, initial empty-store counts, tested source
snapshot and build-manifest hash. The outer manifest hashes this evidence.
`-VerifyOnly`, setup, update preflight and the production launcher validate
the new proof when declared; new final packages require it. Existing installation
approval remains tied to its independently approved manifest hash. Startup,
update and recovery also continue checking actual loaded pinned-reference IDs.

These checks qualify image transport, executables and packaged assets. Full
Compose/business readiness, real backup restoration and sudden-power-loss
qualification retain their separate release gates.

## Inspect or re-import an existing bundle

Evidence is written to a new file outside the immutable release directory:

```powershell
pwsh -NoProfile -File deployment/scripts/verify-offline-images.ps1 `
  -BundlePath C:\path\to\release -InspectOnly `
  -EvidencePath C:\evidence\archive-inspection.json

pwsh -NoProfile -File deployment/scripts/verify-offline-images.ps1 `
  -BundlePath C:\path\to\release -ValidationDockerContext rowad-clean-validation `
  -EvidencePath C:\evidence\fresh-import.json
```

Inspection alone is marked `ARCHIVES_INSPECTED_NOT_IMPORTED`. Legacy development
bundles require explicit `-AllowHistoricalDevelopment`; their evidence is
marked `HISTORICAL_DEVELOPMENT_ARCHIVES_ONLY_NOT_A_CURRENT_RELEASE`. This never
upgrades them to current tested builds or approved production packages.

Run `tests/release/offline-images.Tests.ps1` for real synthetic OCI archive
corruption checks and simulated Docker import/proof regressions. Real release
qualification requires the packager's successful clean-engine checks.

References: [Docker save](https://docs.docker.com/reference/cli/docker/image/save/),
[Docker load](https://docs.docker.com/reference/cli/docker/image/load/),
[OCI image layout](https://github.com/opencontainers/image-spec/blob/main/image-layout.md).
