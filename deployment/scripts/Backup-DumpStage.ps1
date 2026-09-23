# Dot-source after common.ps1. The caller must own a QUIESCED/SNAPSHOTTING
# application lease and host maintenance mutex for the whole invocation.
function Invoke-RowadBackupDumpStage {
    param(
        [Parameter(Mandatory)] [string] $Generation,
        [Parameter(Mandatory)] [string] $StagingPath,
        [Parameter(Mandatory)] [string] $ImageReference,
        [Parameter(Mandatory)] [string] $AppVersion,
        [Parameter(Mandatory)] [string] $ExpectedSchemaVersion,
        [Parameter(Mandatory)] [object] $Run,
        [switch] $DisposableCompletedArchiveProbe
    )
    if ($Generation -notmatch '^[A-Za-z0-9_-]{1,64}$' -or
        $AppVersion -notmatch '^[A-Za-z0-9._-]{1,128}$' -or
        $ExpectedSchemaVersion -notmatch '^[0-9]+([._][0-9]+)*$') {
        throw 'Dump generation or release/schema version is invalid.'
    }
    $fullStaging = [IO.Path]::GetFullPath($StagingPath).TrimEnd('\')
    if ($DisposableCompletedArchiveProbe) {
        $root = 'C:\RowadBuildCache\disposable\18-08-production-shape'
        if ($fullStaging -ne (Join-Path $root 'backup-staging') -or
            (Get-Content -LiteralPath (Join-Path $root '.rowad-production-shape') -Raw).Trim() -ne
                'ROWAD_DISPOSABLE_SHAPE_V1') {
            throw 'Completed-archive probe requires the exact marked disposable shape.'
        }
    } elseif ($fullStaging -ne 'C:\RowadData\backup-staging') {
        throw 'Dump stage requires the approved stable production staging directory.'
    }
    Assert-RowadProtectedDirectory $StagingPath
    $stem = Join-Path $StagingPath $Generation
    $forbidden = if ($DisposableCompletedArchiveProbe) { @('.recovery.json') }
        else { @('.dump','.list','.metadata','.recovery.json') }
    foreach ($suffix in $forbidden) {
        if (Test-Path -LiteralPath ($stem + $suffix)) {
            throw 'A dump generation already exists; never overwrite it.'
        }
    }
    $started = [DateTimeOffset]::UtcNow
    if (-not $DisposableCompletedArchiveProbe) {
        & (Join-Path $PSScriptRoot 'Invoke-MaintenanceTool.ps1') -Operation DumpList `
            -ImageReference $ImageReference -Generation $Generation -DatabaseName rowad `
            -BackupRunId $Run.RunId | Out-Null
        Assert-RowadLastExit -Run $Run -Step dump-list-exit -ExitCode $LASTEXITCODE
    }
    $dump = $stem + '.dump'
    $list = $stem + '.list'
    $metadata = $stem + '.metadata'
    foreach ($file in @($dump,$list,$metadata)) {
        if (-not (Test-Path -LiteralPath $file -PathType Leaf) -or
            (Get-Item -LiteralPath $file).Length -le 0) {
            throw 'Dump, object listing or database metadata is missing/empty.'
        }
    }
    $stream = [IO.File]::OpenRead($dump)
    try {
        $header = [byte[]]::new(5)
        if ($stream.Read($header, 0, 5) -ne 5 -or
            [Text.Encoding]::ASCII.GetString($header) -ne 'PGDMP') {
            throw 'Dump is not a PostgreSQL custom-format archive.'
        }
    } finally { $stream.Dispose() }
    if (-not (Select-String -LiteralPath $list -Pattern '^[0-9]+;' -Quiet)) {
        throw 'pg_restore listing has no archive objects.'
    }
    $values = @{}
    foreach ($line in [IO.File]::ReadAllLines($metadata)) {
        if ($line -notmatch '^([A-Za-z]+)=([A-Za-z0-9._-]+)$' -or
            $Matches[1] -notin @('serverVersionNum','clientMajor','schemaVersion') -or
            $values.ContainsKey($Matches[1])) { throw 'Dump metadata is invalid.' }
        $values[$Matches[1]] = $Matches[2]
    }
    $serverNumber = 0
    $clientMajor = 0
    if ($values.Count -ne 3 -or
        -not [int]::TryParse($values.serverVersionNum, [ref]$serverNumber) -or
        -not [int]::TryParse($values.clientMajor, [ref]$clientMajor) -or
        [math]::Floor($serverNumber / 10000) -ne $clientMajor -or
        $clientMajor -ne 17 -or $values.schemaVersion -ne $ExpectedSchemaVersion) {
        throw 'Dump database/client major or schema version does not match the installed release.'
    }
    $completed = [DateTimeOffset]::UtcNow
    $manifest = [ordered]@{
        schemaVersion = 1
        generation = $Generation
        appVersion = $AppVersion
        databaseServerVersionNum = $serverNumber
        databaseMajor = $clientMajor
        migrationVersion = $values.schemaVersion
        dumpStartedAtUtc = $started.ToString('o')
        dumpCompletedAtUtc = $completed.ToString('o')
        dumpFile = "$Generation.dump"
        dumpBytes = (Get-Item -LiteralPath $dump).Length
        dumpSha256 = (Get-FileHash -LiteralPath $dump -Algorithm SHA256).Hash.ToLowerInvariant()
        listFile = "$Generation.list"
        listSha256 = (Get-FileHash -LiteralPath $list -Algorithm SHA256).Hash.ToLowerInvariant()
        sanityCheck = 'PG_RESTORE_LIST_ONLY'
        fullRestoreVerified = $false
    }
    Write-RowadAtomicJson -Path ($stem + '.recovery.json') -Value $manifest
    Write-RowadRunState -Run $Run -State RUNNING -Step dump-listed
    return $manifest
}
