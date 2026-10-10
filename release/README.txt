RELEASE SCOPE: local authenticated LAN orders, payment status, production tasks
and reporting. Retain external official accounting/invoicing. The tax-invoice-
style preview is internal and is not a cleared or reported fiscal document.
See docs/release-boundary.txt; no full accounting/fiscal replacement is included.

ROWAD BUILD OUTPUT AND DEVELOPMENT PACKAGING
============================================

From the repository root on the prepared Windows build machine:

    pwsh -NoProfile -File deployment/scripts/build.ps1

This uses the pinned Java 21/Maven wrapper/Node 24/npm toolchain and prepared
offline Maven/npm caches. It calls the guarded test.ps1 runner, which runs
`mvn clean test` against disposable PostgreSQL, then packages those freshly
tested classes offline. A failing test or package command exits nonzero
and does not publish a new bundle. No cloud CI or runtime Internet is needed.

Stable generated paths (ignored by Git):

    release/out/backend/rowad-backend.jar
    release/out/backend/rowad-renderer.jar
    release/out/deployment/app.Dockerfile and app.README.txt
    release/out/deployment/web.Dockerfile and production.conf
    release/out/deployment/maintenance.Dockerfile and maintenance-entrypoint.sh
    release/out/deployment/Invoke-MaintenanceTool.ps1
    release/out/maintenance/restic and restic.exe (restic 0.19.1)
    release/out/maintenance/windows-pg17-bin/ (PostgreSQL 17.11 tools)
    release/out/web/index.html and bundled assets
    release/out/evidence/summary.txt
    release/out/manifest.json

Detailed JUnit XML stays under ignored tests/evidence, not in the transferable
bundle, because test frameworks may include environment details in reports.
The manifest records the source commit AND whether the working tree was dirty,
the frozen KB hash, actual tool versions, resolved frontend/browser packages,
embedded backend JAR libraries, migration versions/hashes, development base
image references, required-asset gaps, and SHA-256/size for each copied file.
It contains no runtime passwords, keys, uploads or live data. `release/out` is
generated output, not a production installer. The build wrapper replaces only
a previously marked `release/out` after its new staging bundle is complete.
An interrupted or failed build can leave a marked, ignored `.build-staging-*`
directory for inspection; it is not a published release and is never read by
production. The operator may remove such a directory only after checking its
exact path and marker.

Local sound files exist; their actual approved bytes and audible client behavior
require qualification. Verify installed logo/company assets and final release
approval; do not infer missing assets solely from historical metadata. The Java renderer helper is bundled; the browser and its native
libraries are installed only in the connected image build.
The current backend JAR embeds its Java runtime dependencies in BOOT-INF/lib;
the frontend bundle includes its local fonts and assets. No feature that needs
an absent asset is called complete. Image archives are created separately by
`deployment/scripts/package-release.ps1` after this guarded build passes.

The maintenance context uses the PostgreSQL 17.11 base image digest from
production Compose and a checksum-verified Linux restic 0.19.1 executable.
Windows PostgreSQL 17.11 clients and restic 0.19.1 provide recovery tools
outside the app container. `build.ps1` verifies cached restic hashes and
records the tools in the artifact manifest. To add them once to an existing
build-only bundle, run `deployment/scripts/Stage-MaintenanceRelease.ps1`.
The tested Linux maintenance image was exported to the restricted build-only
local folder `C:\RowadApp\releases\18-07-maintenance-build-only` with an
archive checksum, loaded-image digest, Windows recovery tools and a checked
artifact manifest. This is a maintenance sub-bundle, not a production release
or a completed application image set.

SECTION 19 IMAGE EXPORT/IMPORT PREPARATION
---------------------------------------------------------
`deployment/scripts/package-release.ps1` builds and exports four Linux/amd64
images into an ignored versioned development bundle, records their archive
hashes, and includes separate source/lockfile/compiler handover ZIPs. Final
mode validates required scripts and approved assets. Production start/restore
and backup source now exist; source presence is not proof of a completed backup
or successful recovery. F01/F02 and final bundle qualification remain open. `deployment/scripts/setup.ps1` requires a final-format bundle
and an independently approved manifest SHA-256 in protected local config.
Keep a previous known-good bundle and coherent data backup; image archives do
not contain live volumes.
Do not pull images or install dependencies at production startup. A tested
disposable image/Compose rehearsal does not establish an approved production
installation or measured Windows-reboot availability.

Docker documentation checked 2026-09-22:
  https://docs.docker.com/reference/cli/docker/image/save/
  https://docs.docker.com/reference/cli/docker/image/load/

Never include a CA signing key, production .env, company/client data, database
volume, or backup repository in this build artifact directory. Release/restore
approval remains governed by docs/release-gate.txt and Section 19.
