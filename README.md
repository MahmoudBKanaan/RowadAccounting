# ROWAD — local accounting and production system

## Start an installed production app

Double-click [Start-Rowad-Production.cmd](Start-Rowad-Production.cmd). It starts
Docker when needed, loads missing verified offline images, checks the installed
production stack and starts its backup monitoring workers. It requires the
existing guarded production installation under `C:\RowadData`; see
[production launcher instructions](docs/production-launcher.md) for checks,
configuration, failure handling and exit codes.

## Start the local app

Double-click [Start-Rowad.cmd](Start-Rowad.cmd), or paste this exact command
into PowerShell:

```powershell
& 'C:\Users\mbk73\OneDrive\Desktop\Accounting App\rowad\Start-Rowad.ps1'
```

The quoted path and `&` are required because `Accounting App` contains a
space. The launcher starts Docker Desktop's Linux engine when needed, then the
local database, backend, and frontend, and checks `https://localhost:8443/`.
See [deployment/README.md](deployment/README.md) for development stack details.

This repository is the local source foundation for the Arabic, LAN-only ROWAD
application described in [docs/KNOWLEDGE_BASE.md](docs/KNOWLEDGE_BASE.md). It is
**not a production application yet**. The frontend is an Arabic RTL application
shell with local assets, but no business forms or live queries. The backend has a database-backed Spring Boot bootstrap and
11 Flyway migrations, but no business routes, staff authentication,
invoice issuance or backups. All non-health API paths are denied for now.

## Repository layout

- `docs/`: frozen KB, decisions, progress, evidence and source-to-code map.
- `frontend/`: React 19.3 + TypeScript 7 + Vite 8 source and exact npm lock.
- `backend/`: Java 21 + Spring Boot 4.1.1 Maven source and module packages.
- `deployment/`: isolated development Compose/HTTPS templates; no production Compose file yet.
- `tests/e2e/`: location for future independent-session browser tests.
- `release/`: offline release manifest template and packaging policy.
- `test-fixtures/`: disposable host-test scripts and sample intake status only.

The source-to-code mapping and implementation status are in
[docs/source-to-code-map.md](docs/source-to-code-map.md). The instruction-by-
instruction record is [docs/progress.txt](docs/progress.txt).
The generated [docs/openapi.yaml](docs/openapi.yaml) lists the KB endpoint
inventory as planned or blocked, not implemented. After editing the Java route
catalog or shared DTOs, run `pwsh -NoProfile -File
deployment/scripts/generate-openapi.ps1` and then the tests; the contract
suite fails if the committed artifact is stale.
Disposable development startup and shutdown commands are in
[deployment/README.md](deployment/README.md); they remain unverified on this
host until the Linux-container platform gate is cleared.

## Build locally on the prepared Windows build machine

The canonical release entry point is `deployment/scripts/package-release.ps1`.
It uses one tested source snapshot for the app JAR, standalone PDF renderer,
browser image, frontend, templates, fonts and sounds. See
[canonical packaging](docs/packaging.md) for the sole Dockerfile mapping,
stale-build guards and required offline image smoke tests.
[Offline image qualification](docs/offline-images.md) covers four archives,
the shared database initializer and the required `-ValidationDockerContext`
for import checks on a separate empty engine.

For the repeatable build-only bundle, run
`pwsh -NoProfile -File deployment/scripts/build.ps1` from the repository root.
It runs the local suites, packages the freshly tested backend and built frontend,
then writes checksummed artifacts to ignored `release/out/`. The generated
manifest explicitly says `BUILD_ONLY_NOT_APPROVED`; it is not a production
installer or a claim that the Docker/host gate passed. See `release/README.txt`.

Run the current local test harness from the repository root with
`pwsh -NoProfile -File deployment/scripts/test.ps1`. It uses the pinned cached
tools, prepares only the marked disposable PostgreSQL cluster under
`C:\RowadBuildCache\disposable`, executes backend/frontend/browser tests and
writes reports beneath ignored `tests/evidence/`. Run
`pwsh -NoProfile -File deployment/scripts/test.ps1 -InjectFrontendFailure` only
to confirm a failing child test causes a nonzero runner exit. This harness
does not claim real account authorization tests have passed; its four browser
actor labels are synthetic until the login flow exists.

The verified portable tools and protected dependency stores are documented in
[docs/toolchain-lock.txt](docs/toolchain-lock.txt). The guarded local and GitHub
CI suites are documented in [docs/ci.md](docs/ci.md). In PowerShell:

```powershell
$rowadJdk = 'C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1'
$rowadNode = 'C:\RowadBuildTools\node-v24.19.0\node-v24.19.0-win-x64'
$rowadNpm = "$rowadNode\npm.cmd"
$env:JAVA_HOME = $rowadJdk
$env:Path = "$rowadJdk\bin;$rowadNode;" + $env:Path

Push-Location backend
& .\mvnw.cmd -o '-Dmaven.repo.local=C:\RowadBuildCache\packages\maven-repository' test
& .\mvnw.cmd -o '-Dmaven.repo.local=C:\RowadBuildCache\packages\maven-repository' package
Pop-Location

Push-Location frontend
& $rowadNpm ci --offline --cache 'C:\RowadBuildCache\packages\npm-cache' --no-audit --no-fund
& $rowadNpm test
& $rowadNpm run typecheck
& $rowadNpm run build
& $rowadNpm run verify:bundle
Pop-Location
```

These commands use dependencies previously downloaded on the connected build
machine; they do not install anything during production startup. To update a
dependency, deliberately update its exact version, regenerate the lockfile on a
connected build machine, run the tests, and record the decision and artifact
digests. The Maven wrapper pins Maven 3.9.16 and verifies its distribution hash;
its distribution must be locally cached or staged on a connected build machine
before a WAN-disconnected build. No cloud repository or hosted CI is required.

The integration test runs only when `ROWAD_DB_URL` is set. It requires a disposable
PostgreSQL 17.11 database with a `rowad_migrator` database owner and a separate
`rowad_runtime` login. Supply `ROWAD_DB_URL`, `ROWAD_DB_MIGRATION_USER`,
`ROWAD_DB_MIGRATION_PASSWORD`, `ROWAD_DB_RUNTIME_USER` and
`ROWAD_DB_RUNTIME_PASSWORD` from protected local configuration; never commit
their values. `test` applies the Spring Session migration and checks runtime
DML privileges without DDL. A skipped integration test is **not** passing DB
evidence. The `dev` profile is the safe default and binds both app and management
ports to loopback; a future container release must activate `prod` explicitly.

The manual `package` command produces a local backend jar; `npm run build`
produces local static assets. The wrapper above now collects and hashes them
as a build-only artifact. It is not an approved offline deployment bundle:
production images, renderer, approved sounds/logo and release acceptance remain
open. This section intentionally does not claim a production package exists.

`frontend/dist/` and `backend/target/` are generated locally and ignored. The
React development server is for local development only, never the production
LAN endpoint. Vite proxies `/api` to loopback port 8080 only during development;
the later production bundle will be served by the single authenticated Nginx
HTTPS entry point. Do not run this scaffold against real financial records.

The approved updated logo variants have not been supplied. The shell uses text
only in place of a logo and never imports the older portfolio mark. Almarai
Regular/Bold and their SIL OFL license are bundled under `frontend/public/assets/fonts/`.

## Source and safety rules

- Commit reproducible source, exact dependency manifests/lockfiles, reviewed
  migrations when they are written, safe templates and test evidence.
- Never commit real `.env` credentials, certificates/private keys, uploads,
  customer artwork, database/backup files, dependency caches or build output.
- Keep actual host secrets in protected `C:\RowadData\secrets`, not this repo.
- Future module controllers must delegate commands to application services;
  authoritative `BigDecimal` money calculations and transaction boundaries
  belong there, never in controllers or generic repository-save routes.
- Keep the archived KB byte-for-byte unchanged; `.gitattributes` excludes it from
  Git text conversion.
- Production deployment remains blocked by the unresolved host/platform and other
  release gates in [docs/release-gate.txt](docs/release-gate.txt).

Before each commit, inspect `git status --short` and `git diff --cached --name-only`;
review staged content for passwords, private keys and customer data. The initial
source audit is recorded in `docs/evidence/02.01-source-tree-verification.txt`.
