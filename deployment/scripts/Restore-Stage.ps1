[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $ConfigPath,
    [Parameter(Mandatory)] [ValidatePattern('^[a-f0-9]{64}$')] [string] $SnapshotId,
    [Parameter(Mandatory)] [string] $Destination,
    [Parameter(Mandatory)] [string] $ConfirmSnapshotId,
    [Parameter(Mandatory)] [string] $ConfirmDestination
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Recovery-FileInventory.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')
. (Join-Path $PSScriptRoot 'Recovery-Failure.ps1')

function Get-StageSha([string] $Path) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf) -or
        (Get-Item -LiteralPath $Path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'A required staged recovery file is missing or unsafe.'
    }
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}
function Get-StagedPath([string] $Root, [string] $ResticPath) {
    if ($ResticPath -notmatch '^/(staging|uploads)/' -or
        $ResticPath -match '(^|/)\.\.?(/|$)|\\|:') {
        throw 'Snapshot contains an unsafe recovery path.'
    }
    $relative = $ResticPath.TrimStart('/').Replace('/','\')
    $full = [IO.Path]::GetFullPath((Join-Path $Root $relative))
    if (-not $full.StartsWith($Root + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Snapshot path escaped the isolated restore destination.'
    }
    $cursor = Split-Path -Parent $full
    while ($cursor -and $cursor.StartsWith($Root, [StringComparison]::OrdinalIgnoreCase)) {
        if (Test-Path -LiteralPath $cursor) {
            if ((Get-Item -LiteralPath $cursor -Force).Attributes -band
                [IO.FileAttributes]::ReparsePoint) {
                throw 'Staged recovery path traverses a reparse point.'
            }
        }
        if ($cursor -eq $Root) { break }
        $cursor = Split-Path -Parent $cursor
    }
    return $full
}

$run = $null; $mutex = $null; $recoveryStep = 'preflight'
try {
    $run = Start-RowadRecoveryRun -Operation restore-stage
if ($ConfirmSnapshotId -cne $SnapshotId) { throw 'Confirm the exact 64-character snapshot ID.' }
$target = [IO.Path]::GetFullPath($Destination).TrimEnd('\')
if (-not $target.Equals([IO.Path]::GetFullPath($ConfirmDestination).TrimEnd('\'),
        [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Confirm the exact isolated restore destination.'
}
if ($target -notmatch '^C:\\RowadData\\restore-staging\\[A-Za-z0-9][A-Za-z0-9_-]{7,63}$' -or
    (Test-Path -LiteralPath $target)) {
    throw 'Restore destination must be a new direct child of C:\RowadData\restore-staging.'
}
[void](Assert-RowadLocalBackupPath $target 'Restore destination')
if ([IO.Path]::GetFullPath($ConfigPath) -ne 'C:\RowadData\config\backup-run.json') {
    throw 'Restore selection requires the approved protected backup run config.'
}
$configPath = Assert-RowadLocalBackupPath $ConfigPath 'Restore config'
Assert-RowadProtectedFile $configPath
$config = Get-Content -LiteralPath $configPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
if ($config.expectedWindowsIdentity -ne [Security.Principal.WindowsIdentity]::GetCurrent().Name) {
    throw 'Restore requires the approved host/backup account.'
}
$repository = Assert-RowadLocalBackupPath ([string]$config.repositoryPath) 'Repository'
$desktop = Assert-RowadLocalBackupPath ([Environment]::GetFolderPath('DesktopDirectory')) 'Desktop'
if ($repository -ne (Join-Path $desktop 'نسخ_رواد_الاحتياطية') -or
    -not (Test-Path -LiteralPath $repository -PathType Container) -or
    (Get-Content -LiteralPath 'C:\RowadData\config\backup-repository-path.txt' -Raw).Trim() -ne $repository) {
    throw 'Approved non-cloud Desktop repository is unavailable.'
}
Assert-RowadProtectedDirectory $repository
Assert-RowadProtectedFile 'C:\RowadData\secrets\backup-repository-password.txt'
$bundle = Assert-RowadLocalBackupPath ([string]$config.releaseBundlePath) 'Offline release bundle'
if (-not (Test-Path -LiteralPath $bundle -PathType Container)) {
    throw 'Matching offline release bundle is unavailable.'
}
$published = Read-RowadBackupStatus -Root 'C:\RowadData'
if ($published.lastSuccessfulSnapshotId -ne $SnapshotId -or
    $published.lastSuccessfulVerificationLevel -ne 'SNAPSHOT_SANITY_CHECKED') {
    throw 'Selected snapshot is not the published known-good recovery point.'
}
$releaseManifestPath = Join-Path $bundle 'manifest.json'
$releaseManifestSha = Get-StageSha $releaseManifestPath
$release = Get-Content -LiteralPath $releaseManifestPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
if ($release.manifestVersion -ne 2 -or $release.status -ne 'FINAL_PENDING_APPROVAL' -or
    $release.targetPlatform -ne 'linux/amd64' -or @($release.images).Count -ne 4) {
    throw 'Offline release manifest is not the approved complete Linux release.'
}
$images = @($release.images | Where-Object service -eq 'maintenance')
if ($images.Count -ne 1 -or $images[0].pinnedReference -notmatch
    '^rowad/maintenance@sha256:[a-f0-9]{64}$') {
    throw 'Matching pinned maintenance image is unavailable.'
}
$image = [string]$images[0].pinnedReference
Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'recovery-context.json') -Value @{
    schemaVersion=1; snapshotId=$SnapshotId; destination=$target
    liveSourceMayBeReplaced=$false; retryRequiresOperatorReview=$true
}
$mutex = Enter-RowadMaintenanceMutex
    $recoveryStep = 'validate-recovery-selection'
    $identityMarker = Assert-RowadInstallationIdentity -Mode Configuration
    $leasePath = 'C:\RowadData\status\backup-active-lease.json'
    if (Test-Path -LiteralPath $leasePath -PathType Leaf) {
        $lease = Get-Content -LiteralPath $leasePath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
        if ($lease.state -notin @('RELEASED','RECOVERED')) {
            throw 'An unfinished backup lease must be resolved before restore staging.'
        }
    }
    $tool = Join-Path $PSScriptRoot 'Invoke-MaintenanceTool.ps1'
    $listing = @(& $tool -Operation SnapshotFiles -ImageReference $image `
        -RepositoryPath $repository -SnapshotId $SnapshotId)
    $files = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($line in $listing) {
        $entry = $line | ConvertFrom-Json -AsHashtable -DateKind String
        if ($entry.struct_type -eq 'node' -and $entry.type -notin @('file','dir')) {
            throw 'Snapshot contains a non-file recovery object.'
        }
        if ($entry.struct_type -eq 'node' -and $entry.type -eq 'file') {
            [void](Get-StagedPath $target ([string]$entry.path))
            if (-not $files.Add([string]$entry.path)) {
                throw 'Snapshot has a duplicate recovery file path.'
            }
        }
    }
    $generations = @($files | Where-Object { $_ -match '^/staging/(dump-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{8})/recovery-manifest\.json$' })
    if ($generations.Count -ne 1) { throw 'Snapshot does not contain one recovery manifest.' }
    $generation = [regex]::Match($generations[0],
        '^/staging/(dump-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{8})/').Groups[1].Value
    if ($published.lastSuccessfulGenerationId -ne $generation -or
        -not $files.Contains("/staging/$generation.dump") -or
        -not $files.Contains("/staging/$generation/include-files.txt")) {
        throw 'Snapshot identity differs from the published recovery generation.'
    }
    $writers = @(& docker ps --filter 'label=com.docker.compose.project=rowad' `
        --filter 'label=com.docker.compose.service=app' --format '{{.ID}}')
    if ($LASTEXITCODE -ne 0 -or $writers.Count -gt 1) {
        throw 'Cannot establish the unique live application writer.'
    }
    $databases = @(& docker ps -a --filter 'label=com.docker.compose.project=rowad' `
        --filter 'label=com.docker.compose.service=db' --format '{{.ID}}')
    if ($LASTEXITCODE -ne 0 -or $databases.Count -gt 1) {
        throw 'Could not identify the surviving database container without ambiguity.'
    }
    $restoreActive = 'C:\RowadData\status\restore-active.json'
    if (Test-Path -LiteralPath $restoreActive) {
        throw 'An earlier restore selection is still active; operator review is required.'
    }
    $survivor = [ordered]@{ schemaVersion = 1; snapshotId = $SnapshotId
        observedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        appContainerId = if ($writers.Count -eq 1) { $writers[0] } else { $null }
        databaseContainerId = if ($databases.Count -eq 1) { $databases[0] } else { $null }
        liveUploadsUntouched = (Test-Path -LiteralPath 'C:\RowadData\uploads' -PathType Container)
        liveDatabaseUntouched = $true; cutoverPerformed = $false }
    Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'surviving-state.json') -Value $survivor
    $stageRoot = 'C:\RowadData\restore-staging'
    New-RowadProtectedDirectory $stageRoot
    New-RowadProtectedDirectory $target
    Write-RowadRunState -Run $run -State RUNNING -Step validating-isolated-snapshot
    $recoveryStep = 'restore-isolated-snapshot'
    & $tool -Operation RestoreStage -ImageReference $image `
        -RepositoryPath $repository -SnapshotId $SnapshotId -Destination $target | Out-Null
    $recoveryStep = 'validate-isolated-content'
    $manifestPath = Get-StagedPath $target "/staging/$generation/recovery-manifest.json"
    [void](Get-StageSha $manifestPath)
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    Assert-RowadRecoveryInstallationIdentity -Manifest $manifest -Marker $identityMarker
    [void](Assert-RowadRecoveryFileInventory -Manifest $manifest -ResolveFile { param($p) Get-StagedPath $target $p })
    $includePath = Get-StagedPath $target "/staging/$generation/include-files.txt"
    $included = @([IO.File]::ReadAllLines($includePath, [Text.Encoding]::UTF8) |
        Where-Object { $_ -ne '' })
    $cutoff = [DateTimeOffset]::MinValue
    $publishedCutoff = [DateTimeOffset]::MinValue
    if (-not [DateTimeOffset]::TryParse([string]$manifest.sourceCutoffUtc,
            [Globalization.CultureInfo]::InvariantCulture,
            [Globalization.DateTimeStyles]::AdjustToUniversal, [ref]$cutoff) -or
        -not [DateTimeOffset]::TryParse([string]$published.lastSuccessfulCutoffUtc,
            [Globalization.CultureInfo]::InvariantCulture,
            [Globalization.DateTimeStyles]::AdjustToUniversal, [ref]$publishedCutoff) -or
        $manifest.schemaVersion -ne 2 -or $manifest.generationId -ne $generation -or
        $cutoff -ne $publishedCutoff -or
        $included.Count -ne $files.Count) {
        throw 'Staged manifest, source cutoff or file inventory differs from the published backup.'
    }
    foreach ($path in $included) {
        if (-not $files.Contains($path)) { throw 'Snapshot omitted a manifest-listed recovery file.' }
        [void](Get-StageSha (Get-StagedPath $target $path))
    }
    $dump = Get-StagedPath $target "/staging/$generation.dump"
    if ((Get-Item -LiteralPath $dump).Length -ne [long]$manifest.database.dumpBytes -or
        (Get-StageSha $dump) -ne $manifest.database.dumpSha256 -or
        (Get-StageSha (Get-StagedPath $target "/staging/$generation.list")) -ne
            $manifest.database.listSha256 -or
        (Get-StageSha (Get-StagedPath $target "/staging/$generation.metadata")) -ne
            $manifest.database.metadataSha256 -or
        (Get-StageSha (Get-StagedPath $target "/staging/$generation.recovery.json")) -ne
            $manifest.database.dumpStageRecordSha256 -or
        (Get-StageSha (Get-StagedPath $target "/staging/$generation/file-references.jsonl")) -ne
            $manifest.finalizedFiles.indexSha256 -or
        (Get-StageSha (Get-StagedPath $target "/staging/$generation/restore-transient-metadata.sql")) -ne
            $manifest.restoreTransientMetadata.sha256) {
        throw 'Staged recovery checksum differs from the manifest.'
    }
    foreach ($entry in $manifest.protectedConfiguration) {
        $path = Get-StagedPath $target "/staging/$generation/secure-config/$($entry.path)"
        if ((Get-Item -LiteralPath $path).Length -ne [long]$entry.bytes -or
            (Get-StageSha $path) -ne $entry.sha256) {
            throw 'Staged protected configuration checksum differs.'
        }
    }
    $references = Get-StagedPath $target "/staging/$generation/file-references.jsonl"
    $count = 0
    foreach ($line in [IO.File]::ReadLines($references)) {
        $reference = $line | ConvertFrom-Json -AsHashtable -DateKind String
        if ($reference.storageKey -notmatch '^[a-f0-9-]{36}$') { throw 'Invalid restored file key.' }
        $blob = Get-StagedPath $target "/uploads/final/$($reference.storageKey)/blob"
        if ((Get-Item -LiteralPath $blob).Length -ne [long]$reference.bytes -or
            (Get-StageSha $blob) -ne $reference.sha256) {
            throw 'Restored finalized file checksum differs.'
        }
        $count++
    }
    if ($count -ne [long]$manifest.finalizedFiles.uniqueCount -or
        $manifest.offlineRelease.manifestSha256 -ne $releaseManifestSha -or
        $manifest.offlineRelease.releaseId -ne $release.releaseId) {
        throw 'Restored file count or matching offline release identity differs.'
    }
    foreach ($recorded in $manifest.offlineRelease.imageIdentities) {
        $matching = @($release.images | Where-Object service -eq $recorded.service)
        if ($matching.Count -ne 1 -or
            $matching[0].pinnedReference -ne $recorded.pinnedReference -or
            $matching[0].archiveSha256 -ne $recorded.archiveSha256) {
            throw 'Staged image identities differ from the matching offline release.'
        }
    }
    if (@($manifest.offlineRelease.imageIdentities).Count -ne 4) {
        throw 'Staged image identity set is incomplete.'
    }
    $runtime = Get-Content -LiteralPath (Join-Path $bundle 'runtime\manifest.json') -Raw |
        ConvertFrom-Json -AsHashtable -DateKind String
    $dumpStage = Get-Content -LiteralPath (Get-StagedPath $target "/staging/$generation.recovery.json") -Raw |
        ConvertFrom-Json -AsHashtable -DateKind String
    if ([string]$runtime.schema.latestVersion -ne [string]$manifest.database.migrationVersion -or
        [string]$dumpStage.migrationVersion -ne [string]$manifest.database.migrationVersion -or
        [string]$dumpStage.databaseMajor -ne '17') {
        throw 'Restored database schema and offline application version differ.'
    }
    $volumeName = 'rowad_restore_' + $SnapshotId.Substring(0, 12) + '_' +
        [guid]::NewGuid().ToString('N').Substring(0, 8)
    $existingVolume = @(& docker volume ls --filter "name=^$volumeName$" --format '{{.Name}}')
    if ($LASTEXITCODE -ne 0 -or $existingVolume.Count -ne 0) {
        throw 'Could not establish an unused isolated restore database volume.'
    }
    & docker volume create --driver local --label "rowad.restore.snapshot=$SnapshotId" `
        --name $volumeName | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the new isolated database volume.' }
    $recoveryStep = 'controlled-writer-stop'
    Write-RowadAtomicJson -Path $restoreActive -Value @{
        schemaVersion = 1; state = 'STAGING'; snapshotId = $SnapshotId
        destination = $target; runId = $run.RunId
        appWriterMustRemainStopped = $true
        startedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    }
    if ($writers.Count -eq 1) {
        $control = Join-Path $PSScriptRoot 'Invoke-LocalMaintenanceControl.ps1'
        $state = & $control -ContainerId $writers[0] -Operation Status
        if ($state.phase -ne 'IDLE' -or $state.blocked -ne $false) {
            throw 'Live app is already under maintenance; do not bypass its lease.'
        }
        & docker stop --time 30 $writers[0] | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Could not stop the live app writer.' }
    }
    $remaining = @(& docker ps --filter 'label=com.docker.compose.project=rowad' `
        --filter 'label=com.docker.compose.service=app' --format '{{.ID}}')
    if ($LASTEXITCODE -ne 0 -or $remaining.Count -ne 0) {
        throw 'Live application writes are not stopped.'
    }
    Write-RowadRunState -Run $run -State RUNNING -Step app-writes-stopped
    Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'restore-selection.json') -Value @{
        schemaVersion = 1; state = 'STAGED'; snapshotId = $SnapshotId
        generationId = $generation; sourceCutoffUtc = $manifest.sourceCutoffUtc
        destination = $target; newDatabaseVolume = $volumeName
        releaseId = $release.releaseId; releaseManifestSha256 = $releaseManifestSha
        recoveryManifestSha256 = Get-StageSha $manifestPath
        verifiedFileCount = $files.Count; liveSourceUntouched = $true
        appWriterStopped = $true; cutoverPerformed = $false
        completedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    }
    Write-RowadAtomicJson -Path $restoreActive -Value @{
        schemaVersion = 1; state = 'STAGED'; snapshotId = $SnapshotId
        destination = $target; runId = $run.RunId
        appWriterMustRemainStopped = $true
        newDatabaseVolume = $volumeName
        completedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    }
    Write-RowadRunState -Run $run -State VERIFIED -Step restore-staged-no-cutover
    Write-Output "تم تجهيز اللقطة المحددة في مجلد منفصل. بقيت البيانات الحية دون استبدال والكتابة متوقفة. سجل التشغيل: $($run.RunDirectory)"
} catch {
    if ($run) {
        try { Write-RowadRecoveryFailure -Run $run -ErrorRecord $_ -Step $recoveryStep }
        catch { Write-Warning 'Could not persist protected recovery failure diagnostics.' }
    }
    throw
} finally {
    Exit-RowadMaintenanceMutex $mutex
}
