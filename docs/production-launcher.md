# Production launcher

Double-click `Start-Rowad-Production.cmd` in the repository root. It selects
64-bit PowerShell 7, displays progress and keeps the result visible. Alternatively:

```powershell
& '.\Start-Rowad-Production.ps1'
& '.\Start-Rowad-Production.ps1' -CheckOnly -NoBrowser
& '.\Start-Rowad-Production.ps1' -ConfigPath 'C:\RowadData\config\setup.config.json' -NoBrowser
```

Run as the hosting/backup Windows account used during production installation.
The default configuration is `C:\RowadData\config\setup.config.json`. This is
the startup entry point for an existing guarded production installation, using
the project's reserved address `https://192.168.1.3/` and Spring `prod` profile.
First installation uses the existing approved offline release and its installed
`inventory\deployment\scripts\setup.ps1`; follow [install-ar.txt](install-ar.txt)
and [startup-ar.txt](startup-ar.txt) in the approved release.
The launcher requires the protected setup configuration, installation record,
production environment, credentials, certificates and existing `rowad_pgdata`
volume created by that procedure. It does not generate credentials or an empty
replacement accounting database. Build-only bundles cannot start production.

## Startup checks and recovery

The launcher validates the approved manifest checksum, every listed release
artifact, installation identity and protected configuration permissions before
starting dependencies. It locates Docker even when its CLI is absent from PATH,
starts Docker Desktop when needed and waits up to 180 seconds for Linux/amd64.
It verifies Compose and the existing production database volume. Missing local
images are loaded from the checksummed offline release archives and then checked
against their pinned identities. Images are never downloaded or rebuilt.

The installed, verified `start.ps1` starts PostgreSQL, the backend and the HTTPS
frontend in order and checks their health, schema version, successful migrations,
business readiness and maintenance state. The launcher additionally checks that
the backend runs `prod`, that HTTPS is trusted by Windows, and that the proxied
authentication API responds. It opens the app only after these checks pass.
Node, Maven and a host Java installation are not runtime dependencies: the
frontend, backend, database and rendering tools are packaged in the release.

Five existing backup scheduled tasks are checked against the verified release
and account. The disk measurement and backup command workers are started when
needed, and fresh protected status records are required within 30 seconds.
Completed worker failures generate warnings. Backup, retention and restore
tasks retain their registered schedules. Missing tasks must be configured with
the installed `Register-BackupSchedule.ps1` and its required qualification;
the launcher does not silently replace existing schedules. A worker heartbeat
does not qualify backup contents or prove a successful restore drill.

Startup refuses concurrent launchers, changed artifacts, mismatched images,
missing production data, active recovery and failed readiness checks. External
commands have time limits. Healthy services keep running if a later check fails;
the launcher does not delete volumes, reset accounting data, cancel recovery,
or repeatedly restart failing services. Retry after correcting the reported
condition. Docker's existing `unless-stopped` policies handle container process
restarts; this launcher is not a permanent health supervisor.

`-CheckOnly` checks installation files, Docker, local images, database volume,
scheduled tasks and recent worker status without starting Docker, loading
images, starting services or workers, or opening the browser. It does not
qualify runtime health, database contents or HTTPS.

## Results

| Exit | Meaning |
| --- | --- |
| 0 | Requested operation passed, including backup checks. |
| 1 | Startup/check failed; the app is not declared ready. |
| 2 | App startup passed (or static checks passed in check-only mode), with backup warnings requiring operator attention. |

Use `-DockerTimeoutSeconds 300` for a slow Docker startup or
`-StartupTimeoutSeconds 1200` for the guarded startup phase. Defaults are 180
and 900 seconds respectively; image loads have separate 300-second limits.
No launcher can recover automatically from every hardware, disk, certificate,
configuration or database failure. Failure messages identify the component to
review, without printing native command output or secret configuration.

Run the isolated regression suite with PowerShell 7:

```powershell
& '.\tests\release\production-launcher.Tests.ps1'
```

The suite exercises real subprocess quoting/output/timeouts and temporary
filesystem containment, plus simulated Docker, installed startup and scheduled
task failure paths. It does not start or qualify a production deployment.
