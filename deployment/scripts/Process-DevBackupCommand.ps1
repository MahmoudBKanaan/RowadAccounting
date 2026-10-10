[CmdletBinding()]
param([switch] $Watch, [switch] $Once)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

# This worker is for the rowad-dev Compose project only. Its snapshots are local
# disposable development copies, never production recovery points.
$root = 'C:\RowadBuildCache\disposable\rowad-dev-backup'
$commands = Join-Path $root 'commands'
$status = Join-Path $root 'status'
$snapshots = Join-Path $root 'snapshots'
$dbContainer = 'rowad-dev-db-1'
$appContainer = 'rowad-dev-app-1'
$uploadVolume = 'rowad-dev_uploads'
$postgresImage = 'postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'
$backupStatusPath = Join-Path $status 'rowad-backup-status.properties'
$resultPath = Join-Path $status 'rowad-backup-command.properties'
$heartbeatPath = Join-Path $status 'rowad-backup-worker.properties'
$diskPath = Join-Path $status 'rowad-backup-disk.properties'
$pendingPath = Join-Path $commands 'request.pending'
$processingPath = Join-Path $commands 'request.processing'

function Assert-DevRoot {
    if (-not [IO.Path]::GetFullPath($root).Equals(
            'C:\RowadBuildCache\disposable\rowad-dev-backup',
            [StringComparison]::OrdinalIgnoreCase)) { throw 'Not the fixed disposable backup root.' }
    foreach ($path in @('C:\RowadBuildCache', 'C:\RowadBuildCache\disposable',
            $root, $commands, $status, $snapshots)) {
        if (-not (Test-Path -LiteralPath $path -PathType Container) -or
            ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw "Disposable backup directory is absent or linked: $path"
        }
    }
    if ((Get-Content -LiteralPath (Join-Path $root 'ROWAD_DEV_ONLY.marker') -Raw).Trim() -ne
        'ROWAD_DEV_BACKUP_ONLY') { throw 'Disposable backup marker is missing.' }
}

function Write-Properties([string] $path, [System.Collections.IDictionary] $fields) {
    $body = (@($fields.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join "`n") + "`n"
    $temporary = $path + '.' + [guid]::NewGuid().ToString('N') + '.tmp'
    try {
        $bytes = [Text.UTF8Encoding]::new($false).GetBytes($body)
        $stream = [IO.FileStream]::new($temporary, [IO.FileMode]::CreateNew,
            [IO.FileAccess]::Write, [IO.FileShare]::None)
        try { $stream.Write($bytes); $stream.Flush($true) }
        finally { $stream.Dispose() }
        [IO.File]::Move($temporary, $path, $true)
    } finally {
        if (Test-Path -LiteralPath $temporary -PathType Leaf) {
            Remove-Item -LiteralPath $temporary -Force
        }
    }
}

function Read-Properties([string] $path) {
    $fields = @{}
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return $fields }
    foreach ($line in [IO.File]::ReadAllLines($path)) {
        if ($line -match '^([A-Za-z][A-Za-z0-9]*)=([^\r\n]+)$') {
            $fields[$Matches[1]] = $Matches[2]
        }
    }
    return $fields
}

function Assert-DevContainers {
    foreach ($name in @($appContainer, $dbContainer)) {
        $raw = & docker inspect $name 2>$null
        if ($LASTEXITCODE -ne 0) { throw 'The disposable development stack is not running.' }
        $item = @(($raw | Out-String | ConvertFrom-Json))[0]
        if ($item.Config.Labels.'com.docker.compose.project' -ne 'rowad-dev' -or
            $item.State.Running -ne $true) {
            throw 'Refusing a container outside the running rowad-dev project.'
        }
    }
    $profile = & docker exec $appContainer printenv SPRING_PROFILES_ACTIVE
    if ($LASTEXITCODE -ne 0 -or ($profile | Out-String).Trim() -ne 'dev') {
        throw 'The app is not in the development profile.'
    }
    $database = & docker exec $appContainer printenv ROWAD_DB_URL
    if ($LASTEXITCODE -ne 0 -or ($database | Out-String).Trim() -ne
        'jdbc:postgresql://db:5432/rowad_dev') { throw 'Not the disposable development database.' }
}

function Invoke-Docker([string[]] $arguments, [string] $step) {
    $output = & docker @arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "$step failed (Docker exit $LASTEXITCODE)." }
    return $output
}

function Invoke-Maintenance([string] $action, [object] $body) {
    $json = $body | ConvertTo-Json -Compress -Depth 4
    $script = 'exec curl --fail --silent --show-error -H "Content-Type: application/json" ' +
        '-H "X-Rowad-Maintenance-Key: $ROWAD_MAINTENANCE_CONTROL_TOKEN" ' +
        '-d "$1" "http://127.0.0.1:8080/internal/maintenance/$2"'
    $reply = Invoke-Docker -arguments @('exec', $appContainer, 'sh', '-c', $script,
        'sh', $json, $action) -step "maintenance $action"
    if (-not $reply) { return $null }
    return ($reply | Out-String | ConvertFrom-Json)
}

function Update-BackupStatus([string] $state, [string] $attempt, [string] $success) {
    $fields = [ordered]@{ schemaVersion = '1'; backupState = $state }
    if ($attempt) { $fields.lastAttemptAtUtc = $attempt }
    if ($success) { $fields.lastSuccessfulAtUtc = $success }
    $fields.restoreTestState = 'NOT_PERFORMED'
    Write-Properties $backupStatusPath $fields
}

function Update-DiskStatus {
    $drive = [IO.DriveInfo]::new('C:\')
    if (-not $drive.IsReady) { return }
    $free = [long] $drive.AvailableFreeSpace
    Write-Properties $diskPath ([ordered]@{
        schemaVersion = '1'; measuredAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        partition = 'C:'; totalBytes = [long] $drive.TotalSize; freeBytes = $free
        availableForBackupBytes = [Math]::Max([long]0, [long]($free - 1GB))
    })
}

function Verify-Snapshot([string] $snapshot) {
    $full = [IO.Path]::GetFullPath($snapshot)
    $prefix = [IO.Path]::GetFullPath($snapshots).TrimEnd('\') + '\'
    if (-not $full.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase) -or
        ((Get-Item -LiteralPath $full -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'Snapshot is outside the disposable backup directory or linked.'
    }
    $manifestPath = Join-Path $full 'manifest.json'
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
    if ($manifest.schemaVersion -ne 1 -or $manifest.project -ne 'rowad-dev' -or
        $manifest.database -ne 'rowad_dev') { throw 'Development snapshot identity is invalid.' }
    foreach ($name in @('database.dump', 'uploads.tar')) {
        $path = Join-Path $full $name
        if (-not (Test-Path -LiteralPath $path -PathType Leaf) -or
            (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() -ne
                [string] $manifest.hashes.$name) { throw "Snapshot checksum failed: $name" }
    }
    $verification = 'rowad-dev-verify-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
    try {
        [void] (Invoke-Docker -arguments @('run', '-d', '--rm', '--name', $verification,
            '--network', 'none', '--env', 'POSTGRES_HOST_AUTH_METHOD=trust',
            '--mount', "type=bind,source=$full,target=/snapshot,readonly",
            $postgresImage) -step 'isolated PostgreSQL start')
        $ready = $false
        for ($i = 0; $i -lt 30; $i++) {
            # The image briefly starts and stops a temporary initialization
            # server. Wait for its final PID 1 before beginning the restore.
            & docker exec $verification sh -c `
                'test "$(cat /proc/1/comm)" = postgres && pg_isready -U postgres' *> $null
            if ($LASTEXITCODE -eq 0) { $ready = $true; break }
            Start-Sleep -Seconds 1
        }
        if (-not $ready) { throw 'Isolated PostgreSQL did not become ready.' }
        [void] (Invoke-Docker -arguments @('exec', '-u', 'postgres', $verification, 'pg_restore',
            '--exit-on-error', '--no-owner', '--no-acl', '-U', 'postgres', '-d', 'postgres',
            '/snapshot/database.dump') -step 'isolated database restore')
        $migrations = Invoke-Docker -arguments @('exec', '-u', 'postgres', $verification, 'psql',
            '-X', '-At', '-U', 'postgres', '-d', 'postgres', '-c',
            'SELECT count(*) FROM flyway_schema_history') -step 'restored migration check'
        if ([int](($migrations | Out-String).Trim()) -lt 1) {
            throw 'The isolated database has no migration history.'
        }
        [void] (Invoke-Docker -arguments @('exec', $verification, 'tar', '-tf',
            '/snapshot/uploads.tar') -step 'upload archive listing')
    } finally {
        & docker rm -f $verification *> $null
    }
}

function New-Snapshot([string] $requestId) {
    Assert-DevContainers
    $name = [DateTimeOffset]::UtcNow.ToString('yyyyMMddTHHmmssZ') + '-' +
        $requestId.Substring(0, 8)
    $snapshot = Join-Path $snapshots $name
    [void](New-Item -ItemType Directory -Path $snapshot -ErrorAction Stop)
    $lease = $null
    $heartbeatJob = $null
    $readerStopped = $true
    try {
        $lease = (Invoke-Maintenance 'prepare' @{ ownerId = "dev-backup-$requestId" }).token
        [void](Invoke-Maintenance 'quiesce' @{ token = $lease })
        [void](Invoke-Maintenance 'phase' @{ token = $lease; phase = 'SNAPSHOTTING' })
        $heartbeatJob = Start-ThreadJob -ArgumentList $appContainer, ([string]$lease) -ScriptBlock {
            param($container, $token)
            $body = '{"token":"' + $token + '"}'
            $script = 'exec curl --fail --silent --show-error ' +
                '-H "Content-Type: application/json" ' +
                '-H "X-Rowad-Maintenance-Key: $ROWAD_MAINTENANCE_CONTROL_TOKEN" ' +
                '-d "$1" http://127.0.0.1:8080/internal/maintenance/heartbeat'
            while ($true) {
                Start-Sleep -Seconds 60
                & docker exec $container sh -c $script sh $body *> $null
                if ($LASTEXITCODE -ne 0) { throw 'Development backup maintenance heartbeat failed.' }
            }
        }
        $dumpInContainer = '/tmp/rowad-dev-' + $requestId + '.dump'
        try {
            $readerStopped = $false
            [void](Invoke-Docker -arguments @('exec', '-u', 'postgres', $dbContainer, 'pg_dump',
                '-Fc', '-U', 'postgres', '-d', 'rowad_dev', '-f', $dumpInContainer) -step 'database dump')
            [void](Invoke-Docker -arguments @('cp', "${dbContainer}:$dumpInContainer",
                (Join-Path $snapshot 'database.dump')) -step 'database dump copy')
            [void](Invoke-Maintenance 'heartbeat' @{ token = $lease })
            [void](Invoke-Docker -arguments @('run', '--rm', '--network', 'none',
                '--mount', "type=volume,source=$uploadVolume,target=/uploads,readonly",
                '--mount', "type=bind,source=$snapshot,target=/out",
                $postgresImage, 'tar', '-cf', '/out/uploads.tar', '-C', '/uploads', 'final') -step 'finalized upload copy')
            $readerStopped = $true
            [void](Invoke-Maintenance 'heartbeat' @{ token = $lease })
            if ($heartbeatJob.State -eq 'Failed') {
                throw 'Development backup maintenance heartbeat failed.'
            }
        } finally {
            & docker exec $dbContainer rm -f $dumpInContainer *> $null
        }
        [void](Invoke-Maintenance 'phase' @{ token = $lease; phase = 'VERIFYING' })
    } finally {
        if ($heartbeatJob) {
            Stop-Job $heartbeatJob -ErrorAction SilentlyContinue
            Remove-Job $heartbeatJob -Force -ErrorAction SilentlyContinue
        }
        if ($lease -and $readerStopped) {
            [void](Invoke-Maintenance 'release' @{
                token = $lease; confirmedNoBackupReader = $true })
        }
    }
    $hashes = [ordered]@{}
    foreach ($name in @('database.dump', 'uploads.tar')) {
        $hashes[$name] = (Get-FileHash -LiteralPath (Join-Path $snapshot $name) -Algorithm SHA256).
            Hash.ToLowerInvariant()
    }
    @{ schemaVersion = 1; project = 'rowad-dev'; database = 'rowad_dev'
       createdAtUtc = [DateTimeOffset]::UtcNow.ToString('o'); hashes = $hashes } |
        ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $snapshot 'manifest.json')
    Verify-Snapshot $snapshot
    return $snapshot
}

function Invoke-LiveRestore([string] $requestId) {
    # This path is deliberately limited to the disposable development stack.
    Assert-DevContainers
    $webIdentity = Invoke-Docker -arguments @('inspect', '--format',
        '{{.State.Running}}|{{ index .Config.Labels "com.docker.compose.project" }}',
        'rowad-dev-web-1') -step 'web identity check'
    if (($webIdentity | Out-String).Trim() -ne 'true|rowad-dev') {
        throw 'The development web entry point is not in its expected running state.'
    }
    $volumeIdentity = Invoke-Docker -arguments @('volume', 'inspect', '--format',
        '{{ index .Labels "com.docker.compose.project" }}', $uploadVolume) `
        -step 'upload volume identity check'
    if (($volumeIdentity | Out-String).Trim() -ne 'rowad-dev') {
        throw 'The upload volume does not belong to rowad-dev.'
    }
    $pointer = Read-Properties (Join-Path $status 'rowad-dev-current-snapshot.properties')
    if ($pointer.schemaVersion -ne '1' -or
        $pointer.name -notmatch '^\d{8}T\d{6}Z-[a-f0-9]{8}$') {
        throw 'No published development snapshot is available.'
    }
    $snapshot = Join-Path $snapshots $pointer.name
    $suffix = $requestId.Replace('-', '').Substring(0, 12)
    $stagedDatabase = 'rowad_dev_stage_' + $suffix
    $oldDatabase = 'rowad_dev_before_' + $suffix
    $safety = Join-Path $root ('before-live-restore-' + $suffix)
    [void](New-Item -ItemType Directory -Path $safety -ErrorAction Stop)
    $web = 'rowad-dev-web-1'
    $webStopped = $false
    $appStopped = $false
    $databaseRenamed = $false
    $databaseActivated = $false
    try {
        # Stop the only published entry point first. No browser can reach the
        # application while the database and finalized files are being changed.
        [void](Invoke-Docker -arguments @('stop', '-t', '30', $web) -step 'web shutdown')
        $webStopped = $true
        [void](Invoke-Docker -arguments @('stop', '-t', '30', $appContainer) -step 'app shutdown')
        $appStopped = $true
        Verify-Snapshot $snapshot

        $safetyDump = '/tmp/rowad-before-' + $suffix + '.dump'
        try {
            [void](Invoke-Docker -arguments @('exec', '-u', 'postgres', $dbContainer,
                'pg_dump', '-Fc', '-U', 'postgres', '-d', 'rowad_dev', '-f', $safetyDump) `
                -step 'pre-restore database safety copy')
            [void](Invoke-Docker -arguments @('cp', "${dbContainer}:$safetyDump",
                (Join-Path $safety 'database.dump')) -step 'safety dump copy')
        } finally { & docker exec $dbContainer rm -f $safetyDump *> $null }
        [void](Invoke-Docker -arguments @('run', '--rm', '--network', 'none',
            '--mount', "type=volume,source=$uploadVolume,target=/uploads,readonly",
            '--mount', "type=bind,source=$safety,target=/out",
            $postgresImage, 'tar', '-cf', '/out/uploads.tar', '-C', '/uploads', 'final') `
            -step 'pre-restore upload safety copy')
        foreach ($name in @('database.dump', 'uploads.tar')) {
            $hash = (Get-FileHash -LiteralPath (Join-Path $safety $name) -Algorithm SHA256).Hash
            Set-Content -LiteralPath (Join-Path $safety ($name + '.sha256')) -Value $hash
        }

        [void](Invoke-Docker -arguments @('exec', '-u', 'postgres', $dbContainer,
            'createdb', '-U', 'postgres', '-O', 'rowad_migrator', '-T', 'template0',
            $stagedDatabase) -step 'create staged database')
        [void](Invoke-Docker -arguments @('exec', '-u', 'postgres', $dbContainer,
            'psql', '-X', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d', 'postgres',
            '-c', "REVOKE ALL ON DATABASE $stagedDatabase FROM PUBLIC; GRANT CONNECT ON DATABASE $stagedDatabase TO rowad_runtime") `
            -step 'stage database access')
        [void](Invoke-Docker -arguments @('cp', (Join-Path $snapshot 'database.dump'),
            "${dbContainer}:/tmp/rowad-restore-$suffix.dump") -step 'copy restore dump')
        try {
            [void](Invoke-Docker -arguments @('exec', '-u', 'postgres', $dbContainer,
                'pg_restore', '--exit-on-error', '-U', 'postgres', '-d', $stagedDatabase,
                "/tmp/rowad-restore-$suffix.dump") -step 'restore staged database')
        } finally { & docker exec $dbContainer rm -f "/tmp/rowad-restore-$suffix.dump" *> $null }
        $migrationCount = Invoke-Docker -arguments @('exec', '-u', 'postgres', $dbContainer,
            'psql', '-X', '-At', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d',
            $stagedDatabase, '-c', 'SELECT count(*) FROM flyway_schema_history') `
            -step 'staged migration check'
        if ([int](($migrationCount | Out-String).Trim()) -lt 1) {
            throw 'The staged database has no migrations.'
        }
        $managerCount = Invoke-Docker -arguments @('exec', '-u', 'postgres', $dbContainer,
            'psql', '-X', '-At', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d',
            $stagedDatabase, '-c', "SELECT count(*) FROM app_user a JOIN user_role ur ON ur.user_id=a.id WHERE a.normalized_username='admin@test.com' AND a.active=true AND ur.role_id='00000000-0000-4000-8100-000000000003'") `
            -step 'selected administrator check'
        if ((($managerCount | Out-String).Trim()) -ne '1') {
            throw 'The selected System Manager account is missing from the snapshot.'
        }
        [void](Invoke-Docker -arguments @('exec', '-u', 'postgres', $dbContainer,
            'psql', '-X', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d', $stagedDatabase,
            '-c', "DELETE FROM user_role WHERE role_id='00000000-0000-4000-8100-000000000003' AND user_id <> (SELECT id FROM app_user WHERE normalized_username='admin@test.com'); UPDATE app_user SET auth_version=auth_version+1") `
            -step 'enforce one administrator and revoke restored sessions')

        $stageScript = 'set -eu; mkdir "/uploads/.restore-new-' + $suffix + '"; ' +
            'tar -xf /snapshot/uploads.tar -C "/uploads/.restore-new-' + $suffix + '"; ' +
            'test -d "/uploads/.restore-new-' + $suffix + '/final"'
        [void](Invoke-Docker -arguments @('run', '--rm', '--network', 'none',
            '--mount', "type=volume,source=$uploadVolume,target=/uploads",
            '--mount', "type=bind,source=$snapshot,target=/snapshot,readonly",
            $postgresImage, 'sh', '-ec', $stageScript) -step 'stage finalized uploads')

        [void](Invoke-Docker -arguments @('exec', '-u', 'postgres', $dbContainer,
            'psql', '-X', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d', 'postgres',
            '-c', "ALTER DATABASE rowad_dev RENAME TO $oldDatabase") -step 'preserve old database')
        $databaseRenamed = $true
        [void](Invoke-Docker -arguments @('exec', '-u', 'postgres', $dbContainer,
            'psql', '-X', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d', 'postgres',
            '-c', "ALTER DATABASE $stagedDatabase RENAME TO rowad_dev") -step 'activate restored database')
        $databaseActivated = $true
        $swapScript = 'set -eu; mv /uploads/final "/uploads/.restore-old-' + $suffix + '"; ' +
            'mv "/uploads/.restore-new-' + $suffix + '/final" /uploads/final'
        [void](Invoke-Docker -arguments @('run', '--rm', '--network', 'none',
            '--mount', "type=volume,source=$uploadVolume,target=/uploads",
            $postgresImage, 'sh', '-ec', $swapScript) -step 'activate restored uploads')
        [void](Invoke-Docker -arguments @('run', '--rm', '--network', 'none',
            '--mount', "type=volume,source=$uploadVolume,target=/uploads,readonly",
            '--mount', "type=bind,source=$snapshot,target=/snapshot,readonly",
            $postgresImage, 'tar', '-df', '/snapshot/uploads.tar', '-C', '/uploads') `
            -step 'compare restored upload bytes')

        [void](Invoke-Docker -arguments @('start', $appContainer) -step 'restart app')
        $appStopped = $false
        # The consistent dump was captured while backup maintenance blocked
        # writes. With the web closed and no snapshot reader remaining, clear
        # that captured lease through the guarded local recovery channel.
        $leaseReleased = $false
        for ($i = 0; $i -lt 60; $i++) {
            try {
                [void](Invoke-Maintenance 'recover' @{
                    confirmedNoBackupReader = $true; reason = 'DEV_LIVE_RESTORE' })
                $leaseReleased = $true; break
            } catch { Start-Sleep -Seconds 2 }
        }
        if (-not $leaseReleased) { throw 'Restored maintenance lease did not clear.' }
        $healthy = $false
        for ($i = 0; $i -lt 60; $i++) {
            $health = & docker inspect --format '{{.State.Health.Status}}' $appContainer 2>$null
            if ($LASTEXITCODE -eq 0 -and ($health | Out-String).Trim() -eq 'healthy') {
                $healthy = $true; break
            }
            Start-Sleep -Seconds 3
        }
        if (-not $healthy) { throw 'Restored app did not pass its health check.' }
        Write-Properties (Join-Path $status 'rowad-dev-live-restore.properties') ([ordered]@{
            schemaVersion = '1'; snapshot = $pointer.name; safety = [IO.Path]::GetFileName($safety)
            completedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        })
        [void](Invoke-Docker -arguments @('start', $web) -step 'reopen web')
        $webReady = $false
        for ($i = 0; $i -lt 20; $i++) {
            try {
                $response = Invoke-WebRequest -Uri 'https://127.0.0.1:8443/' `
                    -SkipCertificateCheck -TimeoutSec 3 -ErrorAction Stop
                if ($response.StatusCode -eq 200) { $webReady = $true; break }
            } catch { Start-Sleep -Seconds 1 }
        }
        if (-not $webReady) { throw 'Restored web entry point did not respond.' }
        $webStopped = $false
    } catch {
        $failure = $_
        # On any failed cutover, keep the web closed until the previous data
        # and application are healthy again. A failed rollback stays offline.
        if ($webStopped) {
            try {
                & docker stop -t 30 $web *> $null
                & docker stop -t 30 $appContainer *> $null
                $appStopped = $true
                $rollbackFiles = 'set -eu; if [ -d "/uploads/.restore-old-' + $suffix +
                    '" ]; then if [ -d /uploads/final ]; then mv /uploads/final ' +
                    '"/uploads/.restore-failed-' + $suffix + '"; fi; ' +
                    'mv "/uploads/.restore-old-' + $suffix + '" /uploads/final; fi'
                [void](Invoke-Docker -arguments @('run', '--rm', '--network', 'none',
                    '--mount', "type=volume,source=$uploadVolume,target=/uploads",
                    $postgresImage, 'sh', '-ec', $rollbackFiles) -step 'rollback uploads')
                if ($databaseActivated) {
                    [void](Invoke-Docker -arguments @('exec', '-u', 'postgres', $dbContainer,
                        'psql', '-X', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d', 'postgres',
                        '-c', "ALTER DATABASE rowad_dev RENAME TO rowad_dev_failed_$suffix") `
                        -step 'preserve failed database')
                }
                if ($databaseRenamed) {
                    [void](Invoke-Docker -arguments @('exec', '-u', 'postgres', $dbContainer,
                        'psql', '-X', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d', 'postgres',
                        '-c', "ALTER DATABASE $oldDatabase RENAME TO rowad_dev") `
                        -step 'rollback database')
                }
                [void](Invoke-Docker -arguments @('start', $appContainer) -step 'restart original app')
                $appStopped = $false
                $healthy = $false
                for ($i = 0; $i -lt 60; $i++) {
                    $health = & docker inspect --format '{{.State.Health.Status}}' $appContainer 2>$null
                    if ($LASTEXITCODE -eq 0 -and ($health | Out-String).Trim() -eq 'healthy') {
                        $healthy = $true; break
                    }
                    Start-Sleep -Seconds 3
                }
                if (-not $healthy) { throw 'Original app did not recover.' }
                [void](Invoke-Docker -arguments @('start', $web) -step 'reopen original web')
                $webStopped = $false
            } catch {
                Add-Content -LiteralPath (Join-Path $root 'worker-errors.log') -Value `
                    "$([DateTimeOffset]::UtcNow.ToString('o')) LIVE RESTORE ROLLBACK FAILED: $($_.Exception.Message)"
            }
        }
        throw $failure
    }
}

function Invoke-Request {
    if (Test-Path -LiteralPath $processingPath) { return }
    if (-not (Test-Path -LiteralPath $pendingPath -PathType Leaf)) { return }
    [IO.File]::Move($pendingPath, $processingPath)
    $request = $null
    $completed = $false
    $prior = Read-Properties $backupStatusPath
    $lastSuccess = if ($prior.ContainsKey('lastSuccessfulAtUtc')) {
        [string] $prior.lastSuccessfulAtUtc
    } else { '' }
    try {
        . (Join-Path $PSScriptRoot 'Backup-CommandContract.ps1')
        $request = Read-RowadBackupCommand $processingPath ([DateTimeOffset]::UtcNow) `
            @('BACKUP', 'RESTORE_VERIFY', 'RESTORE_LIVE')
        $attempt = [DateTimeOffset]::UtcNow.ToString('o')
        Write-Properties $resultPath ([ordered]@{
            schemaVersion = '1'; requestId = $request.id; action = $request.action
            state = 'RUNNING'; atUtc = $attempt
        })
        if ($request.action -eq 'BACKUP') {
            Update-BackupStatus 'RUNNING' $attempt $lastSuccess
            $snapshot = New-Snapshot $request.id
            $lastSuccess = [DateTimeOffset]::UtcNow.ToString('o')
            Write-Properties -path (Join-Path $status 'rowad-dev-current-snapshot.properties') -fields `
                ([ordered]@{ schemaVersion = '1'; name = [IO.Path]::GetFileName($snapshot) })
            Update-BackupStatus 'SUCCEEDED' $attempt $lastSuccess
        } elseif ($request.action -eq 'RESTORE_VERIFY') {
            $current = Read-Properties (Join-Path $status 'rowad-dev-current-snapshot.properties')
            if ($current.schemaVersion -ne '1' -or
                $current.name -notmatch '^\d{8}T\d{6}Z-[a-f0-9]{8}$') {
                throw 'No verified disposable development snapshot is published.'
            }
            Verify-Snapshot (Join-Path $snapshots $current.name)
        } else {
            Invoke-LiveRestore $request.id
        }
        Write-Properties $resultPath ([ordered]@{
            schemaVersion = '1'; requestId = $request.id; action = $request.action
            state = 'SUCCEEDED'; atUtc = [DateTimeOffset]::UtcNow.ToString('o')
        })
        $completed = $true
    } catch {
        if ($request) {
            if ($request.action -eq 'BACKUP') {
                Update-BackupStatus 'FAILED' ([DateTimeOffset]::UtcNow.ToString('o')) $lastSuccess
            }
            Write-Properties $resultPath ([ordered]@{
                schemaVersion = '1'; requestId = $request.id; action = $request.action
                state = 'FAILED'; atUtc = [DateTimeOffset]::UtcNow.ToString('o')
            })
            $completed = $true
        }
        Add-Content -LiteralPath (Join-Path $root 'worker-errors.log') -Value `
            "$([DateTimeOffset]::UtcNow.ToString('o')) $($_.Exception.Message)"
    } finally {
        if ($completed -and (Test-Path -LiteralPath $processingPath -PathType Leaf)) {
            Remove-Item -LiteralPath $processingPath -Force
        }
    }
}

Assert-DevRoot
$mutex = [Threading.Mutex]::new($false, 'Global\RowadDevBackupWorker')
try {
    try { $owned = $mutex.WaitOne(0) }
    catch [Threading.AbandonedMutexException] { $owned = $true }
    if (-not $owned) { return }
    do {
        Assert-DevRoot
        try {
            Assert-DevContainers
            Write-Properties $heartbeatPath ([ordered]@{
                schemaVersion = '1'; checkedAtUtc = [DateTimeOffset]::UtcNow.ToString('o') })
            Update-DiskStatus
            Invoke-Request
        } catch {
            Add-Content -LiteralPath (Join-Path $root 'worker-errors.log') -Value `
                "$([DateTimeOffset]::UtcNow.ToString('o')) $($_.Exception.Message)"
        }
        if ($Once -or -not $Watch) { break }
        Start-Sleep -Seconds 30
    } while ($true)
} finally {
    if ($owned) { $mutex.ReleaseMutex() }
    $mutex.Dispose()
}
