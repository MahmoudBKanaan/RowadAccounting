# Continuous integration

The local CI entry point is `deployment/scripts/test.ps1`. On the prepared
Windows build machine it defaults to pinned local tools and offline dependency
caches. It uses only the marked disposable PostgreSQL cluster under
`C:\RowadBuildCache\disposable`, checks that the running server owns that exact
data directory, and fails if required integration tests were skipped. The full
run covers backend tests, frontend tests/typecheck/build/bundle validation, and
real HTTPS browser tests against disposable data.
The runner rejects a second invocation while that disposable cluster is in use.

Run the complete local suite with:

```powershell
pwsh -NoProfile -File deployment/scripts/test.ps1 -FreshDatabase
```

`.github/workflows/ci.yml` runs on `dev` pushes, pull requests targeting
`dev`, and manual dispatch. An Ubuntu source job checks the committed inventory,
PowerShell syntax and acceptance matrix. A Windows job runs recovery and release
guards. The full job uses the same local test runner on an ephemeral Windows runner with a
PostgreSQL 17.11 disposable cluster, Java 21, Node 24.19.0, and exact npm
lockfiles. `-ConnectedDependencies` permits dependency downloads only on the
GitHub runner; the local default remains offline. The workflow uploads only
the run summary. No production credentials or data are required.

This CI validates source and disposable behavior. It does not publish a
production release or replace the host-specific offline bundle, recovery,
operator, acceptance, and deployment gates in `docs/release-gate.txt`.
