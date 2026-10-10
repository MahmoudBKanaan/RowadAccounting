# Canonical application packaging — instruction 114

Instruction 120 adds the [manifest-bound directory contract](release-directory.md),
complete production/recovery helper inventory, checksums and explicit template
approval metadata. The same entry point can prepare a clearly non-installable
source handover with `-Mode Preparation` while build prerequisites are missing.

Run this one release entry point from the repository root on the prepared
Windows build machine with a working Linux/amd64 Docker engine:

```powershell
pwsh -NoProfile -File deployment/scripts/package-release.ps1 -ReleaseId dev-<unique-id> -ValidationDockerContext rowad-clean-validation
```

It calls `build.ps1`, which calls the guarded `test.ps1` suite against a marked
disposable PostgreSQL cluster. The full suite clean-tests the backend, packages
those classes, builds and verifies the frontend, and runs the browser tests
against the paired backend/renderer JARs. Failed tests prevent publication.
`build.ps1` alone produces a **build-only** context; it does not produce an
approved offline release or claim that image tests passed. `-Mode Final`
retains the existing clean-source and independent approval requirements.

| Image | Only source recipe | Staged recipe in the tested context |
| --- | --- | --- |
| Application and isolated PDF renderer | `backend/Dockerfile` | `deployment/app.Dockerfile` |
| Static frontend and HTTPS proxy | `deployment/web.Dockerfile` | `deployment/web.Dockerfile` |
| Backup/restore tools | `deployment/maintenance.Dockerfile` | `deployment/maintenance.Dockerfile` |

`Packaging-Contract.ps1` declares this mapping once for both build scripts.
The obsolete `deployment/app/Dockerfile` and `deployment/nginx/Dockerfile`
have been removed. Development Compose remains a separate disposable workflow;
it is not an alternate production packaging path. Do not build production
images directly from a checkout, an arbitrary `target`/`dist`, or old output.

## Same tested inputs

Before testing, the builder fingerprints all present tracked and non-ignored
source files, including uncommitted files, recipes, Maven/npm lockfiles, tests,
templates, fonts and sounds. Generated outputs and dependency caches are
excluded through Git's ignore rules. Source additions, deletions and byte
changes invalidate the build. All generated release directories are excluded,
including release IDs that do not start with `dev-`. The manifest stores the
exact source inventory, its digest, commit and clean/dirty state. Final mode
still requires clean source.

The builder compares every versioned document resource against its actual
entry in the application JAR. Both document fonts and their license, retained
template CSS, invoice/receipt CSS and report assets must be present. The renderer
must be a standalone JAR with the expected main class, the same Playwright
version as the application, and identical compiled renderer/policy classes.
Every public frontend asset must match its built counterpart; both fonts,
the font license and all three notification sounds are mandatory.

The packager verifies all context hashes and source identity. It then copies
`release/out` to a private staging context and builds all images from that copy.
The staged `.dockerignore` admits runtime inputs only. Source handover and
inventory come from the same fingerprinted source; every ZIP entry is checked
against the tested-source inventory. Source identity is checked again before
publication. `-UseExistingBuild` is permitted only when these checks pass;
old build-only manifests without this contract require a fresh guarded build.
Historical development bundles can still have their file hashes verified;
they cannot be reused as canonical tested builds or accepted as final packages.

## Browser and runtime verification

The app image includes the paired application/renderer JARs. Its build installs
the Playwright driver, matching Chromium headless-shell binary and Linux native
dependencies using the version bundled in that renderer. The browser is part
of the exported app image, not a separate runtime download. Templates/fonts
remain embedded in the app JAR; frontend fonts, sounds and other assets remain
in the exported web image.

After exporting and loading all archives into a separate empty engine, packaging
runs a disposable container from the app image's immutable inspected ID as UID
10001, with networking disabled,
read-only root, dropped capabilities and bounded temporary storage. It checks both JAR hashes, records
the browser binary hash and produces a real PDF containing Arabic text with
the packaged Almarai font through the standalone renderer. A separate
network-disabled web container verifies every frontend file and proxy
configuration hash. Neither test uses business data, databases or credentials.
Failure prevents publishing the package. Disposable probe names are unique;
cleanup also handles daemon-side containers left after a CLI timeout. An image
identity change between verification and export prevents publication.

`images/app-verification.json` and `images/web-verification.json` bind these
results to the exported image IDs, source snapshot and build manifest. The
outer manifest hashes the verification records and all archives. `-VerifyOnly`
checks these relationships, the nested runtime manifest and the source ZIP.
This smoke test proves packaged browser execution and asset presence; it does
not replace Arabic print-layout, physical printer, host/LAN, performance or
disaster-recovery qualification.

See [offline-images.md](offline-images.md) for the separate reference, manifest
and config digests, archive hashes and clean-engine import proof for all four
archives plus the shared database initializer.

Production startup only loads these verified offline images. It never runs
Maven, npm, Docker builds or browser/dependency downloads.

## Local verification

```powershell
pwsh -NoProfile -File tests/release/packaging-contract.Tests.ps1
pwsh -NoProfile -File tests/release/package-release.Tests.ps1
```

The contract suite uses disposable source repositories and synthetic ZIP/JAR
fixtures to check source changes, stale build reuse, resource mismatch,
missing fonts/sounds, renderer isolation and runtime-test failure handling.
Actual image and PDF smoke results exist only after the canonical packager
runs successfully with the complete pinned toolchain and Linux Docker engine.
