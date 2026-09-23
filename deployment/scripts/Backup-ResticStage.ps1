# Dot-source after common.ps1. The caller retains the maintenance lease and
# host mutex until this function and final status publication are complete.
function Invoke-RowadResticStage {
    param(
        [Parameter(Mandatory)] [string] $Generation,
        [Parameter(Mandatory)] [string] $GenerationDirectory,
        [Parameter(Mandatory)] [string] $RepositoryPath,
        [Parameter(Mandatory)] [string] $ImageReference,
        [Parameter(Mandatory)] [object] $Run
    )
    if ($Generation -notmatch '^dump-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{8}$' -or
        [IO.Path]::GetFullPath($GenerationDirectory).TrimEnd('\') -ne
            "C:\RowadData\backup-staging\$Generation") {
        throw 'Restic stage requires one owned production recovery generation.'
    }
    Assert-RowadProtectedDirectory $GenerationDirectory
    $manifestPath = Join-Path $GenerationDirectory 'recovery-manifest.json'
    $includePath = Join-Path $GenerationDirectory 'include-files.txt'
    foreach ($file in @($manifestPath,$includePath)) {
        if (-not (Test-Path -LiteralPath $file -PathType Leaf) -or
            (Get-Item -LiteralPath $file).Length -le 0) {
            throw 'Verified recovery manifest/include list is missing.'
        }
    }
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    if ($manifest.generationId -ne $Generation -or
        $manifest.database.dumpSha256 -ne
            (Get-FileHash -LiteralPath "C:\RowadData\backup-staging\$Generation.dump" -Algorithm SHA256).Hash.ToLowerInvariant()) {
        throw 'Recovery manifest and staged dump disagree.'
    }
    $cutoff = [DateTimeOffset]::MinValue
    if (-not [DateTimeOffset]::TryParse([string]$manifest.sourceCutoffUtc,
            [Globalization.CultureInfo]::InvariantCulture,
            [Globalization.DateTimeStyles]::AdjustToUniversal, [ref]$cutoff) -or
        $cutoff -gt [DateTimeOffset]::UtcNow.AddMinutes(2)) {
        throw 'Recovery cutoff is invalid.'
    }
    $expected = @([IO.File]::ReadAllLines($includePath, [Text.Encoding]::UTF8) |
        Where-Object { $_ -ne '' })
    $unique = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    if ($expected.Count -lt 10) { throw 'Recovery include set is unexpectedly short.' }
    foreach ($path in $expected) {
        if ($path -notmatch '^/(staging|uploads)/' -or -not $unique.Add($path)) {
            throw 'Recovery include list contains an unsafe or duplicate path.'
        }
    }
    $output = @(& (Join-Path $PSScriptRoot 'Invoke-MaintenanceTool.ps1') -Operation Backup `
        -ImageReference $ImageReference -Generation $Generation -RepositoryPath $RepositoryPath `
        -BackupRunId $Run.RunId)
    Assert-RowadLastExit -Run $Run -Step restic-backup-exit -ExitCode $LASTEXITCODE
    $summaries = @($output | ForEach-Object {
        if ($_ -match '^\s*\{') {
            try { $_ | ConvertFrom-Json -AsHashtable } catch { $null }
        }
    } | Where-Object { $_ -and $_.message_type -eq 'summary' })
    if ($summaries.Count -ne 1 -or
        $summaries[0].snapshot_id -notmatch '^[a-f0-9]{64}$') {
        throw 'Restic did not return one completed snapshot identity.'
    }
    $snapshotId = [string]$summaries[0].snapshot_id
    $listing = @(& (Join-Path $PSScriptRoot 'Invoke-MaintenanceTool.ps1') -Operation SnapshotFiles `
        -ImageReference $ImageReference -SnapshotId $snapshotId -RepositoryPath $RepositoryPath `
        -BackupRunId $Run.RunId)
    Assert-RowadLastExit -Run $Run -Step restic-snapshot-list-exit -ExitCode $LASTEXITCODE
    $actual = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($line in $listing) {
        if ($line -notmatch '^\s*\{') { throw 'Restic snapshot listing is malformed.' }
        $entry = $line | ConvertFrom-Json -AsHashtable
        if ($entry.struct_type -eq 'snapshot') { continue }
        if ($entry.struct_type -ne 'node' -or [string]::IsNullOrWhiteSpace([string]$entry.path)) {
            throw 'Restic snapshot listing has an unexpected record.'
        }
        if ($entry.type -eq 'file' -and -not $actual.Add([string]$entry.path)) {
            throw 'Restic snapshot contains a duplicate file path.'
        }
    }
    if ($actual.Count -ne $unique.Count) {
        throw 'Restic snapshot file count differs from the verified recovery set.'
    }
    foreach ($path in $unique) {
        if (-not $actual.Contains($path)) { throw 'Restic snapshot omitted a verified recovery file.' }
    }
    $result = [ordered]@{
        schemaVersion = 1
        generationId = $Generation
        snapshotId = $snapshotId
        sourceCutoffUtc = $cutoff.ToString('o')
        snapshotVerifiedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        includedFileCount = $actual.Count
        verificationLevel = 'SNAPSHOT_SANITY_CHECKED'
        fullRestoreVerified = $false
    }
    Write-RowadAtomicJson -Path (Join-Path $GenerationDirectory 'snapshot-verification.json') -Value $result
    Write-RowadRunState -Run $Run -State RUNNING -Step snapshot-sanity-checked
    return $result
}
