# ROWAD — local accounting and production system

This repository is the local source foundation for the Arabic, LAN-only ROWAD
application described in [docs/KNOWLEDGE_BASE.md](docs/KNOWLEDGE_BASE.md). It is
**not a production application yet**. The current frontend is a static Arabic
foundation screen; the backend is a Spring Boot context smoke test. No business
routes, database migrations, authentication, invoice issuance or backups have
been implemented by this scaffold.

## Repository layout

- `docs/`: frozen KB, decisions, progress, evidence and source-to-code map.
- `frontend/`: React 19.3 + TypeScript 7 + Vite 8 source and exact pnpm lock.
- `backend/`: Java 21 + Spring Boot 4.1.1 Maven source and module packages.
- `deployment/`: safe configuration templates; no production Compose file yet.
- `tests/e2e/`: location for future independent-session browser tests.
- `release/`: offline release manifest template and packaging policy.
- `test-fixtures/`: disposable host-test scripts and sample intake status only.

The source-to-code mapping and implementation status are in
[docs/source-to-code-map.md](docs/source-to-code-map.md). The instruction-by-
instruction record is [docs/progress.txt](docs/progress.txt).

## Build locally on the prepared Windows build machine

The verified portable tools and protected dependency stores are documented in
[docs/toolchain-lock.txt](docs/toolchain-lock.txt). In PowerShell:

```powershell
$rowadJdk = 'C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1'
$rowadMaven = 'C:\RowadBuildTools\maven-3.9.16\apache-maven-3.9.16\bin\mvn.cmd'
$rowadNode = 'C:\RowadBuildTools\node-v24.19.0\node-v24.19.0-win-x64'
$rowadPnpm = 'C:\RowadBuildTools\pnpm-11.19.0\pnpm.cmd'
$env:JAVA_HOME = $rowadJdk
$env:Path = "$rowadJdk\bin;$rowadNode;C:\RowadBuildTools\pnpm-11.19.0;" + $env:Path

Push-Location backend
& $rowadMaven -o '-Dmaven.repo.local=C:\RowadBuildCache\packages\maven-repository' test
& $rowadMaven -o '-Dmaven.repo.local=C:\RowadBuildCache\packages\maven-repository' package
Pop-Location

Push-Location frontend
& $rowadPnpm install --offline --frozen-lockfile --store-dir 'C:\RowadBuildCache\packages\pnpm-store'
& $rowadPnpm typecheck
& $rowadPnpm build
Pop-Location
```

These commands use dependencies previously downloaded on the connected build
machine; they do not install anything during production startup. To update a
dependency, deliberately update its exact version, regenerate the lockfile on a
connected build machine, run the tests, and record the decision and artifact
digests. No cloud repository or hosted CI is required.

The `package` command produces a local backend jar; `pnpm build` produces local
static assets. Neither is an approved offline deployment bundle. After the real
application, migrations and images exist, use the manifest/checksum process in
`release/` to package digest-pinned images and these built outputs for local
transfer. This section intentionally does not claim a production package exists.

`frontend/dist/` and `backend/target/` are generated locally and ignored. The
React development server is for local development only, never the production
LAN endpoint. Do not run this scaffold against real financial records.

## Source and safety rules

- Commit reproducible source, exact dependency manifests/lockfiles, reviewed
  migrations when they are written, safe templates and test evidence.
- Never commit real `.env` credentials, certificates/private keys, uploads,
  customer artwork, database/backup files, dependency caches or build output.
- Keep actual host secrets in protected `C:\RowadData\secrets`, not this repo.
- Keep the archived KB byte-for-byte unchanged; `.gitattributes` excludes it from
  Git text conversion.
- Production deployment remains blocked by the unresolved host/platform and other
  release gates in [docs/release-gate.txt](docs/release-gate.txt).

Before each commit, inspect `git status --short` and `git diff --cached --name-only`;
review staged content for passwords, private keys and customer data. The initial
source audit is recorded in `docs/evidence/02.01-source-tree-verification.txt`.
