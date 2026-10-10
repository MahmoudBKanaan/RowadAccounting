# Manifest-bound offline release directory

Instruction 120 uses the canonical `deployment/scripts/package-release.ps1`.
Complete runtime packaging remains:

```powershell
pwsh -NoProfile -File deployment/scripts/package-release.ps1 `
  -Mode Final -ReleaseId final-<unique-id> -ValidationDockerContext <empty-engine>
```

It requires a clean tested source, the locked compiler/dependency prerequisites,
current application/renderer/frontend build, all four images, the shared database
initializer and clean-engine import/runtime evidence. Final-format packaging is
still pending independent approval, as before. A directory checksum never grants
production approval.

The current source cannot qualify for final packaging: the frozen knowledge-base
guard needs reconciliation and the working tree is uncommitted. A fresh host
check found the previously missing tool/cache paths present; their presence does
not clear the source/build/approval gates. Prepare the available handover without
substituting historical runtime images:

```powershell
pwsh -NoProfile -File deployment/scripts/package-release.ps1 `
  -Mode Preparation -ReleaseId prep-120-<unique-id>
```

This runs nine release guard suites, freezes the source snapshot and publishes
only after all guards and directory verification pass. The manifest says
`PREPARATION_ONLY_NOT_INSTALLABLE`, lists missing final requirements, declares no
images and records that full application build tests did not run. Installation
and production configuration approval reject that status. Preparation cannot
reuse an old build or developer image cache. An interrupted or failed preparation
leaves only an unpublished staging directory; existing releases are never replaced.

## Contents and identity

`inventory/` contains the current production scripts and their recovery/runtime
helpers, all migrations and seed sources, production configuration templates,
operator guides, canonical recipes, local assets and release guard tests/fixtures.
Development host helpers and the obsolete staging packager are excluded from
the operator inventory; the exact source handover retains source history context
through its commit identity and complete working snapshot.

`handover/source-and-lockfiles.zip` contains the exact non-ignored source snapshot,
including lockfiles and uncommitted source changes. Every ZIP member's size and
hash is checked against the manifest's source inventory. The source commit,
dirty/clean state, snapshot digest and individual file hashes are recorded. A
dirty preparation is allowed; a dirty final runtime release remains prohibited.

`evidence/release-guards.json` records only allowlisted test names, exit states,
script hashes and the same source snapshot digest. Raw test output is discarded.
It explicitly limits its scope to release guards. Earlier sanitized evidence in
`inventory/docs/evidence/` retains its original dates and limitations; it is not
relabelled as acceptance of this release. Full runtime packages separately retain
the build, browser/PDF, web assets and clean-engine image-import evidence.

`checksums.sha256` covers every payload file except itself and `manifest.json`.
The manifest hashes that checksum file and every payload file, and verification
rejects missing, extra, changed or duplicate paths. Record the manifest's SHA-256
outside the immutable directory to avoid a self-referential checksum. An approved
manifest hash must come through an independent approval channel for a final
release; the packager's printed hash is only an integrity receipt.

Templates are source-controlled candidates with byte-bound identities. Their
manifest declaration is `SOURCE_CONTROLLED_REQUIRES_RELEASE_APPROVAL`; no new
business or security approval is invented. Reconcile and fill them only in
protected host storage after the final release is approved.

## Privacy and verification

The packager reads repository source and generated tested output only. It does
not copy `C:\RowadData`, database volumes, backup repositories or customer uploads.
Runtime/private/customer-data paths, filled environment files, private-key
material and literal production-format app credentials are rejected. Source
archive bytes are checked independently during verification. Never copy actual
credentials, TLS private keys, database dumps, uploads or customer files into
this directory, even after publication. Recovery binaries and offline compiler
caches belong only in a fully built release and are explicitly missing from a
preparation directory.

Verify with the trusted repository copy of the packager:

```powershell
pwsh -NoProfile -File deployment/scripts/package-release.ps1 `
  -VerifyOnly -BundlePath '.\release\prep-120-<unique-id>'
```

The included `inventory/deployment/scripts/package-release.ps1` also supports
offline integrity verification after transfer. Validate its outer manifest
against an independently retained hash first. Exit 0 means the directory's
declared integrity contract passed; read its status before installation. Do not
patch a published preparation into a final release. Rebuild from the tested
source through the same canonical entry point when prerequisites are available.

Regression suite: `tests/release/release-directory.Tests.ps1`. It checks required
script/migration/template/recovery closure, recomputed outer hashes on changed
inventory, checksum omissions, extra files, evidence binding, private material,
and rejection of preparation as a production release.
