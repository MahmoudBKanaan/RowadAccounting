[CmdletBinding()]
param([string] $ResultPath, [string] $MaintenanceImage = 'rowad/maintenance:18-07-local')

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
. (Join-Path $repo 'deployment/scripts/Backup-Preflight.ps1')
$base = 'C:\RowadBuildCache\disposable\20-06-restic-probe'
$root = Join-Path $base ([guid]::NewGuid().ToString('N'))
if (Test-Path -LiteralPath $root) { throw 'Disposable root already exists.' }
foreach ($path in @($base,$root,(Join-Path $root 'status'),
        (Join-Path $root 'repository'),(Join-Path $root 'source'))) {
    New-RowadProtectedDirectory $path
}
[IO.File]::WriteAllText((Join-Path $root 'ROWAD_DISPOSABLE_RESTIC_TEST.marker'),
    'ROWAD_DISPOSABLE_RESTIC_TEST_V1')
$password = Join-Path $root 'password.txt'
[IO.File]::WriteAllText($password, [Convert]::ToHexString(
    [Security.Cryptography.RandomNumberGenerator]::GetBytes(48)))
$source = Join-Path $root 'source'
[IO.File]::WriteAllText((Join-Path $source 'data.txt'), 'disposable recovery component')
[IO.File]::WriteAllText((Join-Path $source 'include.txt'), "/source/data.txt`n")
$repository = Join-Path $root 'repository'
$repoMount = "type=bind,src=$repository,dst=/repository"
$sourceMount = "type=bind,src=$source,dst=/source,readonly"
$passwordMount = "type=bind,src=$password,dst=/run/secrets/restic-password,readonly"
$image = $MaintenanceImage
& docker run --rm --pull never --network none --user 0:0 --entrypoint restic `
    --mount $repoMount --mount $passwordMount $image -r /repository `
    --password-file /run/secrets/restic-password init | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Disposable repository init failed.' }
$backupOutput = @(& docker run --rm --pull never --network none --user 0:0 `
    --entrypoint restic --mount $repoMount --mount $passwordMount --mount $sourceMount `
    $image -r /repository --password-file /run/secrets/restic-password `
    backup --json --tag rowad-test --files-from /source/include.txt)
if ($LASTEXITCODE -ne 0) { throw 'Disposable restic backup failed.' }
$summary = @($backupOutput | ForEach-Object {
    if ($_ -match '^\s*\{') { $_ | ConvertFrom-Json -AsHashtable }
} | Where-Object message_type -eq 'summary')
if ($summary.Count -ne 1 -or $summary[0].snapshot_id -notmatch '^[a-f0-9]{64}$') {
    throw 'Restic JSON completion did not include one snapshot identity.'
}
$snapshotId = [string]$summary[0].snapshot_id
$snapshotFiles = @(& docker run --rm --pull never --network none --user 0:0 `
    --entrypoint restic --mount $repoMount --mount $passwordMount $image `
    -r /repository --password-file /run/secrets/restic-password ls --json $snapshotId |
    ForEach-Object { $_ | ConvertFrom-Json -AsHashtable } |
    Where-Object { $_.struct_type -eq 'node' -and $_.type -eq 'file' } |
    ForEach-Object path)
if ($LASTEXITCODE -ne 0 -or $snapshotFiles.Count -ne 1 -or
    $snapshotFiles[0] -ne '/source/data.txt') {
    throw 'Restic snapshot did not contain exactly the intended file.'
}
$prior = Read-RowadBackupStatus -Root $root
$attempt = [DateTimeOffset]::UtcNow.AddSeconds(-10).ToString('o')
Write-RowadBackupAttempt -Root $root -Previous $prior -State RUNNING -AttemptAtUtc $attempt
$generation = 'dump-20260923T200000Z-abcdef01'
$cutoff = [DateTimeOffset]::UtcNow.AddSeconds(-5).ToString('o')
$healthDir = Join-Path $root ('runs\backup-' + [guid]::NewGuid().ToString('N'))
New-RowadProtectedDirectory (Split-Path -Parent $healthDir)
New-RowadProtectedDirectory $healthDir
$health = Join-Path $healthDir 'snapshot-health.json'
Write-RowadAtomicJson -Path $health -Value @{
    schemaVersion = 1; state = 'VERIFIED'; snapshotId = $snapshotId
    generationId = $generation; sourceCutoffUtc = $cutoff; checkedFileCount = 1
    verification = 'RESTIC_CHECK_FULL_RESTORE_HASHES_AND_DB_HEALTH'
}
$oldHealthRejected=$false
try {
    Write-RowadBackupSuccess -Root $root -Previous $prior -AttemptAtUtc $attempt `
        -CompletedAtUtc ([DateTimeOffset]::UtcNow.ToString('o')) -CutoffAtUtc $cutoff `
        -GenerationId $generation -SnapshotId $snapshotId -HealthEvidencePath $health
} catch { $oldHealthRejected=$_.Exception.Message -like 'Restored snapshot health evidence does not match*' }
if(-not $oldHealthRejected -or (Read-RowadBackupStatus -Root $root).backupState -ne 'RUNNING') {
    throw 'Old count-only health evidence published a successful current backup.'
}
$completeHealth = @{
    schemaVersion = 2; recoveryManifestVersion = 2; state = 'VERIFIED'; snapshotId = $snapshotId
    generationId = $generation; sourceCutoffUtc = $cutoff; checkedFileCount = 1
    referenceTypes=@('task_attachment','complaint_attachment'); referenceCounts=@{task_attachment=0;complaint_attachment=0}
    archiveMetadataVerified=$true
    verification = 'RESTIC_CHECK_FULL_RESTORE_HASHES_AND_INDEPENDENT_DB_FILE_IDENTITIES'
}
foreach ($case in @('missing','false','string')) {
    $incompleteHealth = $completeHealth | ConvertTo-Json -Depth 6 | ConvertFrom-Json -AsHashtable -DateKind String
    switch ($case) {
        'missing' { $incompleteHealth.Remove('archiveMetadataVerified') }
        'false' { $incompleteHealth.archiveMetadataVerified=$false }
        'string' { $incompleteHealth.archiveMetadataVerified='true' }
    }
    Write-RowadAtomicJson -Path $health -Value $incompleteHealth
    $rejected=$false
    try {
        Write-RowadBackupSuccess -Root $root -Previous $prior -AttemptAtUtc $attempt `
            -CompletedAtUtc ([DateTimeOffset]::UtcNow.ToString('o')) -CutoffAtUtc $cutoff `
            -GenerationId $generation -SnapshotId $snapshotId -HealthEvidencePath $health
    } catch { $rejected=$_.Exception.Message -like 'Restored snapshot health evidence does not match*' }
    if (-not $rejected -or (Read-RowadBackupStatus -Root $root).backupState -ne 'RUNNING') {
        throw "Incomplete archive verification proof published success: $case"
    }
}
Write-RowadAtomicJson -Path $health -Value $completeHealth
Write-RowadBackupSuccess -Root $root -Previous $prior -AttemptAtUtc $attempt `
    -CompletedAtUtc ([DateTimeOffset]::UtcNow.ToString('o')) -CutoffAtUtc $cutoff `
    -GenerationId $generation -SnapshotId $snapshotId -HealthEvidencePath $health
$good = Read-RowadBackupStatus -Root $root
if ($good.backupState -ne 'SUCCEEDED' -or
    $good.lastSuccessfulSnapshotId -ne $snapshotId -or
    $good.lastSuccessfulGenerationId -ne $generation -or
    $good.lastSuccessfulVerificationLevel -ne 'SNAPSHOT_SANITY_CHECKED' -or
    $good.restoreTestState -ne 'NOT_PERFORMED') {
    throw 'Completed snapshot status was not recorded truthfully.'
}
$nextAttempt = [DateTimeOffset]::UtcNow.ToString('o')
Write-RowadBackupAttempt -Root $root -Previous $good -State RUNNING -AttemptAtUtc $nextAttempt
try {
    Write-RowadBackupSuccess -Root $root -Previous $good -AttemptAtUtc $nextAttempt `
        -CompletedAtUtc ([DateTimeOffset]::UtcNow.ToString('o')) -CutoffAtUtc $cutoff `
        -GenerationId $generation -SnapshotId $snapshotId -HealthEvidencePath (Join-Path $root 'missing.json')
    throw 'Missing restore-health evidence was accepted.'
} catch {
    if ($_.Exception.Message -eq 'Missing restore-health evidence was accepted.') { throw }
}
try {
    Write-RowadBackupSuccess -Root $root -Previous $good -AttemptAtUtc $nextAttempt `
        -CompletedAtUtc ([DateTimeOffset]::UtcNow.ToString('o')) -CutoffAtUtc $cutoff `
        -GenerationId $generation -SnapshotId 'bad' -HealthEvidencePath $health
    throw 'Invalid snapshot ID was accepted.'
} catch {
    if ($_.Exception.Message -eq 'Invalid snapshot ID was accepted.') { throw }
}
Write-RowadBackupAttempt -Root $root -Previous $good -State FAILED -AttemptAtUtc $nextAttempt
$failed = Read-RowadBackupStatus -Root $root
if ($failed.backupState -ne 'FAILED' -or
    $failed.lastSuccessfulSnapshotId -ne $snapshotId -or
    $failed.lastSuccessfulCutoffUtc -ne $good.lastSuccessfulCutoffUtc -or
    $failed.lastSuccessfulAtUtc -ne $good.lastSuccessfulAtUtc -or
    $failed.restoreTestState -ne 'NOT_PERFORMED') {
    throw 'Failed attempt replaced or mislabelled the known-good snapshot.'
}
& docker run --rm --pull never --network none --user 0:0 `
    --entrypoint restic --mount $repoMount $image `
    -r /repository --password-file /run/secrets/missing snapshots | Out-Null
if ($LASTEXITCODE -eq 0) { throw 'A missing repository secret unexpectedly unlocked the backup.' }
$oldDockerHost = $env:DOCKER_HOST
try {
    $env:DOCKER_HOST = 'tcp://127.0.0.1:1'
    & docker info --format '{{.ServerVersion}}' 2>$null | Out-Null
    if ($LASTEXITCODE -eq 0) { throw 'Unavailable Docker engine was reported ready.' }
} finally {
    $env:DOCKER_HOST = $oldDockerHost
}
$readback = @(& docker run --rm --pull never --network none --user 0:0 `
    --entrypoint restic --mount $repoMount --mount $passwordMount $image `
    -r /repository --password-file /run/secrets/restic-password `
    dump $snapshotId /source/data.txt)
if ($LASTEXITCODE -ne 0 -or $readback.Count -ne 1 -or
    $readback[0] -ne 'disposable recovery component') {
    throw 'The previous snapshot was unreadable after failed attempts.'
}
$snapshots = @(& docker run --rm --pull never --network none --user 0:0 `
    --entrypoint restic --mount $repoMount --mount $passwordMount $image `
    -r /repository --password-file /run/secrets/restic-password snapshots --json |
    ConvertFrom-Json -AsHashtable)
if ($LASTEXITCODE -ne 0 -or $snapshots.Count -ne 1 -or $snapshots[0].id -ne $snapshotId) {
    throw 'A failed attempt changed the previous snapshot generation.'
}
if ($ResultPath) {
    @{state='PASS';oldHealthRejected=$oldHealthRejected;archiveMetadataProofRequired=$true;invalidMetadataProofCases=3;newHealthAccepted=$true;lastGoodSnapshotPreservedAfterFailure=$true;
      fixtureRoot=$root;productionTouched=$false;checkedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')} |
      ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $ResultPath -Encoding utf8
}
Write-Output "PASS disposable restic snapshot, old health rejection, exact file listing and last-good status preservation: $root"
