[CmdletBinding()]
param(
    [string] $ConfigPath,
    [switch] $InitializeRepository,
    [switch] $DisposableRepositoryProbe,
    [string] $AppContainerId,
    [switch] $DisposableBarrierProbe,
    [switch] $DumpOnly,
    [switch] $RecoverySetOnly,
    [switch] $SnapshotOnce,
    [switch] $PreflightOnly,
    [switch] $DisposablePreflightProbe,
    [ValidateRange(0, 90)]
    [int] $ProbeHoldSeconds = 0
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')
. (Join-Path $PSScriptRoot 'Backup-DumpStage.ps1')
. (Join-Path $PSScriptRoot 'Backup-ResticStage.ps1')
. (Join-Path $PSScriptRoot 'Backup-SnapshotHealth.ps1')
. (Join-Path $PSScriptRoot 'Backup-LeaseSafety.ps1')
$captureMode = $DumpOnly -or $RecoverySetOnly -or $SnapshotOnce
if ($PreflightOnly -or $DisposablePreflightProbe -or
    ($ConfigPath -and -not $InitializeRepository -and -not $captureMode)) {
    if (-not $ConfigPath -or $InitializeRepository -or $DisposableRepositoryProbe -or
        $DisposableBarrierProbe -or $AppContainerId -or $ProbeHoldSeconds -ne 0 -and -not $DisposablePreflightProbe) {
        throw 'Backup preflight requires only its protected run config and optional guarded disposable probe.'
    }
    if ($DisposablePreflightProbe -and -not $PreflightOnly) {
        throw 'Disposable preflight probe requires -PreflightOnly.'
    }
    $mutex = Enter-RowadMaintenanceMutex
    $run = $null
    $prior = $null
    $attempt = $null
    $root = if ($DisposablePreflightProbe) {
        [IO.Path]::GetFullPath((Split-Path -Parent (Split-Path -Parent $ConfigPath)))
    } else { 'C:\RowadData' }
    try {
        $run = Start-RowadScriptRun -Operation backup -Root $root -DisposableTest:$DisposablePreflightProbe
        $prior = Read-RowadBackupStatus -Root $root
        $attempt = [DateTimeOffset]::UtcNow.ToString('o')
        Write-RowadBackupAttempt -Root $root -Previous $prior -State RUNNING -AttemptAtUtc $attempt
        $staging = Invoke-RowadBackupPreflight -ConfigPath $ConfigPath -Run $run `
            -DisposableTest:$DisposablePreflightProbe
        $runStaging = Join-Path $staging $run.RunId
        New-RowadProtectedDirectory $runStaging
        Write-RowadRunState -Run $run -State RUNNING -Step staging-owned
        if ($ProbeHoldSeconds -gt 0) { Start-Sleep -Seconds $ProbeHoldSeconds }
        if (-not $PreflightOnly) {
            throw 'Backup preflight passed, but dump, restic and recovery-manifest stages are pending; no snapshot was produced.'
        }
        # A preflight is never a recoverable backup. Keep the manager status failed
        # until the later full pipeline can publish a verified generation.
        Write-RowadBackupAttempt -Root $root -Previous $prior -State FAILED -AttemptAtUtc $attempt
        Write-RowadRunState -Run $run -State PREFLIGHT_SUCCEEDED -Step preflight-complete
        Write-Output "PREFLIGHT PASSED. Protected run: $($run.RunDirectory). No backup snapshot was created."
        exit 0
    } catch {
        if ($run -and -not $run.Failed -and -not $run.Completed) {
            try { Write-RowadRunState -Run $run -State FAILED -Step preflight-failed -ExitCode 1 }
            catch { Write-Warning 'Could not write protected preflight failure run status.' }
        }
        if ($prior -and $attempt) {
            try { Write-RowadBackupAttempt -Root $root -Previous $prior -State FAILED -AttemptAtUtc $attempt }
            catch { Write-Warning 'Could not write protected backup failure manifest.' }
        }
        throw
    } finally {
        Exit-RowadMaintenanceMutex $mutex
    }
}
$runOperation = if ($InitializeRepository) { 'backup-repository-init' }
    elseif ($DisposableBarrierProbe) { 'backup-barrier-probe' }
    elseif ($DumpOnly) { 'backup-dump' }
    elseif ($RecoverySetOnly) { 'backup-recovery-set' }
    else { 'backup' }
$script:rowadRun = Start-RowadScriptRun -Operation $runOperation
try {
if ($InitializeRepository) {
    if ([string]::IsNullOrWhiteSpace($ConfigPath) -or $DisposableBarrierProbe -or $AppContainerId -or
        $DumpOnly -or $RecoverySetOnly -or $SnapshotOnce -or $ProbeHoldSeconds -ne 0) {
        throw 'Repository initialization requires only -ConfigPath and -InitializeRepository (optionally the guarded disposable probe).'
    }
    & (Join-Path $PSScriptRoot 'Initialize-BackupRepository.ps1') -ConfigPath $ConfigPath `
        -DisposableRepositoryProbe:$DisposableRepositoryProbe
    Write-RowadRunState -Run $script:rowadRun -State $(if ($DisposableRepositoryProbe) { 'PROBE_SUCCEEDED' } else { 'SUCCEEDED' }) -Step repository-initialized
    exit 0
}
if (($ConfigPath -and -not $captureMode) -or $DisposableRepositoryProbe) {
    throw 'The production backup command is not enabled; use -InitializeRepository explicitly for one-time setup.'
}
$control = Join-Path $PSScriptRoot 'Invoke-LocalMaintenanceControl.ps1'
if (-not (Test-Path -LiteralPath $control -PathType Leaf)) { throw 'Maintenance control client is missing.' }
if (-not $DisposableBarrierProbe -and -not $captureMode) {
    throw 'Production backup is not enabled: dump, restic, repository and recovery-manifest stages are pending. No maintenance lease was acquired.'
}
if ($captureMode -and ($DisposableBarrierProbe -or $DisposablePreflightProbe -or
    $InitializeRepository -or $PreflightOnly -or $AppContainerId -or $ProbeHoldSeconds -ne 0 -or
    (([int][bool]$DumpOnly + [int][bool]$RecoverySetOnly + [int][bool]$SnapshotOnce) -gt 1) -or
    [string]::IsNullOrWhiteSpace($ConfigPath))) {
    throw 'Dump/recovery-set capture requires just the protected backup run config.'
}
if ($DisposableBarrierProbe -and $AppContainerId -notmatch '^[a-f0-9]{12,64}$') {
    throw 'The disposable app container ID is required for a barrier probe.'
}

# This narrow probe is the only copy work permitted before 20.04. It cannot
# be mistaken for a recovery generation or touch a live upload/backup path.
$probeRoot = 'C:\RowadBuildCache\disposable\20-03-barrier-probe'
if ($captureMode) {
    $releaseRoot = 'C:\RowadData\config\release'
    $releaseManifest = Join-Path $releaseRoot 'manifest.json'
    $installation = 'C:\RowadData\config\installation.json'
    foreach ($file in @($releaseManifest,$installation)) {
        if (-not (Test-Path -LiteralPath $file -PathType Leaf)) {
            throw 'Approved installed release manifest/marker is missing; do not dump an unknown database.'
        }
    }
    $markerData = Get-Content -LiteralPath $installation -Raw | ConvertFrom-Json -AsHashtable
    $manifestData = Get-Content -LiteralPath $releaseManifest -Raw | ConvertFrom-Json -AsHashtable
    if ((Get-FileHash -LiteralPath $releaseManifest -Algorithm SHA256).Hash.ToLowerInvariant() -ne
        $markerData.releaseManifestSha256 -or $manifestData.releaseId -ne $markerData.releaseId -or
        $manifestData.status -ne 'FINAL_PENDING_APPROVAL') {
        throw 'Installed release manifest and database marker do not match.'
    }
    $maintenanceImage = @($manifestData.images | Where-Object service -eq 'maintenance')
    if ($maintenanceImage.Count -ne 1 -or $maintenanceImage[0].pinnedReference -notmatch
        '^rowad/maintenance@sha256:[a-f0-9]{64}$') {
        throw 'Installed matching-major maintenance image is not recorded.'
    }
    $AppContainerId = (& docker ps --filter 'label=com.docker.compose.project=rowad' `
        --filter 'label=com.docker.compose.service=app' --format '{{.ID}}' | Out-String).Trim()
    Assert-RowadLastExit -Run $script:rowadRun -Step find-app -ExitCode $LASTEXITCODE
    if ($AppContainerId -notmatch '^[a-f0-9]{12,64}$') {
        throw 'Exactly one production app writer is required for dump-only.'
    }
}
$marker = Join-Path $probeRoot 'ROWAD_DISPOSABLE_BARRIER_TEST.marker'
$source = Join-Path $probeRoot 'source.txt'
$destination = Join-Path $probeRoot 'copied-under-barrier.txt'
if ($DisposableBarrierProbe -and (-not (Test-Path -LiteralPath $marker -PathType Leaf) -or
    (Get-Content -LiteralPath $marker -Raw).Trim() -ne 'ROWAD_DISPOSABLE_BARRIER_TEST_V1' -or
    -not (Test-Path -LiteralPath $source -PathType Leaf) -or
    (Test-Path -LiteralPath $destination) -or
    ([IO.Path]::GetFullPath($probeRoot) -notlike 'C:\RowadBuildCache\disposable\*'))) {
    throw 'The exact marked disposable probe inputs are required; no live backup path is allowed.'
}
foreach ($path in $(if ($DisposableBarrierProbe) { @('C:\RowadBuildCache', 'C:\RowadBuildCache\disposable', $probeRoot) } else { @() })) {
    if ((Get-Item -LiteralPath $path).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'A reparse point is not allowed in the disposable probe path.'
    }
}

$inspect = & docker inspect --format '{{ index .Config.Labels "com.docker.compose.project" }}|{{ index .Config.Labels "com.docker.compose.service" }}|{{ .State.Running }}' $AppContainerId
Assert-RowadLastExit -Run $script:rowadRun -Step inspect-app -ExitCode $LASTEXITCODE
if (($inspect | Out-String).Trim() -ne "$(if ($captureMode) { 'rowad' } else { 'rowad-barrier-test' })|app|true") {
    throw 'The probe requires one running app container in the isolated rowad-barrier-test project.'
}
$project = if ($captureMode) { 'rowad' } else { 'rowad-barrier-test' }
$writers = @(docker ps --filter "label=com.docker.compose.project=$project" `
    --filter 'label=com.docker.compose.service=app' --format '{{.ID}}')
Assert-RowadLastExit -Run $script:rowadRun -Step inspect-writers -ExitCode $LASTEXITCODE
if ($writers.Count -ne 1 -or
    -not $AppContainerId.StartsWith($writers[0], [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Exactly one disposable application writer is required before acquiring a lease.'
}
$mutex = $null
$token = $null
$stopHeartbeat = $null
$heartbeatJob = $null
$leaseRecord = $null
$releaseSucceeded = $false
$originalFailure = $null
$priorStatus = $null
$attemptAt = $null
$generationDirectory = $null
$releaseBundlePath = $null
$snapshotResult = $null
try {
    $mutex = Enter-RowadMaintenanceMutex
    $leasePath = Get-RowadBackupLeasePath
    if (Test-Path -LiteralPath $leasePath -PathType Leaf) {
        $previousLease = Get-Content -LiteralPath $leasePath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
        if ($previousLease.state -notin @('RELEASED','RECOVERED')) {
            throw 'انتهت محاولة نسخ سابقة دون تحرير آمن. شغّل فحص استعادة جلسة النسخ قبل بدء محاولة جديدة.'
        }
    }
    if ($captureMode) {
        $staging = Invoke-RowadBackupPreflight -ConfigPath $ConfigPath -Run $script:rowadRun
        $priorStatus = Read-RowadBackupStatus -Root 'C:\RowadData'
        $attemptAt = [DateTimeOffset]::UtcNow.ToString('o')
        Write-RowadBackupAttempt -Root 'C:\RowadData' -Previous $priorStatus `
            -State RUNNING -AttemptAtUtc $attemptAt
    }
    $ownerId = 'windows-backup-' + [guid]::NewGuid().ToString('N')
    $hostProcess = Get-Process -Id $PID
    $leaseRecord = @{
        schemaVersion = 1; runId = $script:rowadRun.RunId; operation = $script:rowadRun.Operation; ownerId = $ownerId
        appContainerId = $AppContainerId; hostPid = $PID
        hostProcessStartTicks = $hostProcess.StartTime.ToUniversalTime().Ticks
        runDirectory = $script:rowadRun.RunDirectory; state = 'INTENT'
        startedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    }
    Write-RowadBackupLeaseRecord -Run $script:rowadRun -Record $leaseRecord
    $prepared = & $control -ContainerId $AppContainerId -Operation Prepare -Body @{ ownerId = $ownerId }
    $token = [string]$prepared.token
    if ($token -notmatch '^[a-fA-F0-9-]{36}$' -or $prepared.status.phase -ne 'PREPARING' -or
        $prepared.status.blocked -ne $true -or $prepared.status.ownerId -ne $ownerId) {
        throw 'Maintenance prepare did not establish the expected durable blocked lease.'
    }
    $leaseRecord.state = 'ACTIVE'
    Write-RowadBackupLeaseRecord -Run $script:rowadRun -Record $leaseRecord
    $stopHeartbeat = [Threading.CancellationTokenSource]::new()
    $heartbeatJob = Start-ThreadJob -ArgumentList $control, $AppContainerId, $token, $stopHeartbeat `
        -ScriptBlock {
            param($clientPath, $container, $lease, $stop)
            while (-not $stop.Token.WaitHandle.WaitOne(30000)) {
                $status = & $clientPath -ContainerId $container -Operation Heartbeat `
                    -Body @{ token = $lease } -TimeoutSeconds 15
                if ($status.blocked -ne $true -or $status.phase -eq 'IDLE') {
                    throw 'Maintenance heartbeat lost the durable write barrier.'
                }
            }
        }
    $ready = & $control -ContainerId $AppContainerId -Operation Quiesce `
        -Body @{ token = $token }
    if ($ready.phase -ne 'QUIESCED' -or $ready.blocked -ne $true -or
        $ready.localActiveWork -ne 0 -or $ready.ownerId -ne $ownerId) {
        throw 'Snapshot-ready was not confirmed; no copy may start.'
    }
    if ($heartbeatJob.State -eq 'Failed') { throw 'Maintenance heartbeat failed before copying.' }
    $snapshot = & $control -ContainerId $AppContainerId -Operation Snapshotting `
        -Body @{ token = $token }
    if ($snapshot.phase -ne 'SNAPSHOTTING' -or $snapshot.blocked -ne $true) {
        throw 'The application did not enter the snapshotting phase.'
    }
    $leaseRecord.state = 'READING'
    Write-RowadBackupLeaseRecord -Run $script:rowadRun -Record $leaseRecord
    if ($captureMode) {
        $generation = 'dump-' + [DateTimeOffset]::UtcNow.ToString('yyyyMMddTHHmmssZ') + '-' +
            [guid]::NewGuid().ToString('N').Substring(0, 8)
        $dumpManifest = Invoke-RowadBackupDumpStage -Generation $generation `
            -StagingPath $staging -ImageReference $maintenanceImage[0].pinnedReference `
            -AppVersion $manifestData.releaseId -ExpectedSchemaVersion $markerData.schemaVersion `
            -Run $script:rowadRun
        if ($RecoverySetOnly -or $SnapshotOnce) {
            $runConfig = Get-Content -LiteralPath $ConfigPath -Raw | ConvertFrom-Json -AsHashtable
            $releaseBundlePath = [string]$runConfig.releaseBundlePath
            if ([string]::IsNullOrWhiteSpace($releaseBundlePath)) {
                throw 'Recovery-set capture requires the approved local offline release bundle path.'
            }
            $generationDirectory = Join-Path $staging $generation
            New-RowadProtectedDirectory $generationDirectory
            [IO.File]::WriteAllText((Join-Path $generationDirectory 'ROWAD_RECOVERY_GENERATION.marker'),
                "ROWAD_RECOVERY_GENERATION_V1:$generation", [Text.UTF8Encoding]::new($false))
            & (Join-Path $PSScriptRoot 'Invoke-MaintenanceTool.ps1') -Operation References `
                -ImageReference $maintenanceImage[0].pinnedReference `
                -Generation $generation -DatabaseName rowad `
                -BackupRunId $script:rowadRun.RunId | Out-Null
            Assert-RowadLastExit -Run $script:rowadRun -Step references-exported -ExitCode $LASTEXITCODE
            & (Join-Path $PSScriptRoot 'Build-RecoveryManifest.ps1') `
                -GenerationDirectory $generationDirectory -UploadRoot 'C:\RowadData\uploads' `
                -ConfigRoot 'C:\RowadData\config' -SecretRoot 'C:\RowadData\secrets' `
                -ReleaseBundle $releaseBundlePath `
                -ApprovedReleaseManifestSha256 $markerData.releaseManifestSha256 | Out-Null
            Write-RowadRunState -Run $script:rowadRun -State RUNNING -Step recovery-set-verified
            if ($SnapshotOnce) {
                $snapshotResult = Invoke-RowadResticStage -Generation $generation `
                    -GenerationDirectory $generationDirectory -RepositoryPath $runConfig.repositoryPath `
                    -ImageReference $maintenanceImage[0].pinnedReference -Run $script:rowadRun
                [void](Invoke-RowadSnapshotHealth -SnapshotId $snapshotResult.snapshotId `
                    -Generation $generation -RepositoryPath $runConfig.repositoryPath `
                    -ImageReference $maintenanceImage[0].pinnedReference -Run $script:rowadRun)
                Write-RowadRunState -Run $script:rowadRun -State RUNNING `
                    -Step candidate-restored-and-hashed
            }
        }
    } else {
        [IO.File]::Copy($source, $destination, $false)
        if ($ProbeHoldSeconds -gt 0) { Start-Sleep -Seconds $ProbeHoldSeconds }
        if ((Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash -ne
            (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash) {
            throw 'Disposable probe copy checksum did not match.'
        }
    }
    if ($heartbeatJob.State -eq 'Failed') { throw 'Maintenance heartbeat failed during copying.' }
    $verified = & $control -ContainerId $AppContainerId -Operation Verifying `
        -Body @{ token = $token }
    if ($verified.phase -ne 'VERIFYING' -or $verified.blocked -ne $true) {
        throw 'The application did not enter the verification phase.'
    }
    if ($captureMode) {
        if ($SnapshotOnce) {
            Write-Output "Restic snapshot and exact recovery file set checked under lease: $($snapshotResult.snapshotId). Finalizing host status; restore drill remains separate."
        } elseif ($RecoverySetOnly) {
            Write-Output "Recovery references, hashes and release identity checked under lease: $generation. This is not a restic snapshot."
        } else {
            Write-Output "Dump archive and pg_restore listing checked under lease: $generation. This is not a completed backup or restore test."
        }
    } else {
        Write-Output 'Disposable barrier probe copied and verified one test file while writes were blocked. This is not a backup.'
    }
} catch {
    $originalFailure = $_
} finally {
    if ($stopHeartbeat) { $stopHeartbeat.Cancel() }
    if ($heartbeatJob) {
        [void](Wait-Job -Job $heartbeatJob -Timeout 20)
        if ($heartbeatJob.State -notin @('Completed','Failed')) {
            $originalFailure = [Exception]::new('تعذر تأكيد توقف نبض الصيانة؛ تبقى الكتابة محظورة.')
        }
        if ($heartbeatJob.State -eq 'Failed' -and -not $originalFailure) {
            $originalFailure = [Exception]::new('Maintenance heartbeat failed; backup result is invalid.')
        }
        if ($heartbeatJob.State -in @('Completed','Failed')) {
            Remove-Job -Job $heartbeatJob -ErrorAction SilentlyContinue
        }
    }
    if ($token -and $leaseRecord -and
        (-not $heartbeatJob -or $heartbeatJob.State -in @('Completed','Failed'))) {
        try {
            Assert-RowadBackupReaderStopped $leaseRecord
            $leaseStatus = & $control -ContainerId $AppContainerId -Operation Status
            if ($leaseStatus.blocked -ne $true -or $leaseStatus.ownerId -ne $leaseRecord.ownerId -or
                $leaseStatus.phase -eq 'IDLE') {
                throw 'تعذر إثبات ملكية جلسة الصيانة؛ تبقى الكتابة محظورة.'
            }
            & $control -ContainerId $AppContainerId -Operation Release `
                -Body @{ token = $token; confirmedNoBackupReader = $true } | Out-Null
            $releaseSucceeded = $true
            $leaseRecord.state = 'RELEASED'
            Write-RowadBackupLeaseRecord -Run $script:rowadRun -Record $leaseRecord
        } catch {
            if (-not $originalFailure) { $originalFailure = $_ }
            Write-Warning 'تعذر تحرير جلسة الصيانة بأمان؛ تبقى الكتابة محظورة حتى فحص الاستعادة المنضبط.'
        }
    }
    if (-not $token -and $leaseRecord) {
        try {
            Assert-RowadBackupReaderStopped $leaseRecord
            $leaseStatus = & $control -ContainerId $AppContainerId -Operation Status
            if ($leaseStatus.phase -eq 'IDLE' -and $leaseStatus.blocked -eq $false) {
                $leaseRecord.state = 'RELEASED'
                Write-RowadBackupLeaseRecord -Run $script:rowadRun -Record $leaseRecord
            }
        } catch {
            Write-Warning 'تعذر إثبات عدم بدء جلسة الصيانة؛ افحص سجل المحاولة قبل إعادة النسخ.'
        }
    }
    if (($RecoverySetOnly -or $SnapshotOnce) -and $releaseSucceeded -and $generationDirectory -and $releaseBundlePath) {
        try {
            & (Join-Path $PSScriptRoot 'Build-RecoveryManifest.ps1') `
                -GenerationDirectory $generationDirectory -UploadRoot 'C:\RowadData\uploads' `
                -ConfigRoot 'C:\RowadData\config' -SecretRoot 'C:\RowadData\secrets' `
                -ReleaseBundle $releaseBundlePath `
                -ApprovedReleaseManifestSha256 $markerData.releaseManifestSha256 `
                -CleanupOwnedSecrets | Out-Null
        } catch {
            if (-not $originalFailure) { $originalFailure = $_ }
            Write-Warning 'Could not remove owned temporary recovery secret copies.'
        }
    }
    if ($captureMode -and $priorStatus -and $attemptAt -and
        (-not $SnapshotOnce -or $originalFailure -or -not $snapshotResult)) {
        try { Write-RowadBackupAttempt -Root 'C:\RowadData' -Previous $priorStatus `
                -State FAILED -AttemptAtUtc $attemptAt }
        catch {
            if (-not $originalFailure) { $originalFailure = $_ }
            Write-Warning 'Could not preserve the previous successful-backup status after dump-only.'
        }
    }
    if ($SnapshotOnce -and -not $originalFailure -and $snapshotResult) {
        try {
            Write-RowadBackupSuccess -Root 'C:\RowadData' -Previous $priorStatus `
                -AttemptAtUtc $attemptAt -CompletedAtUtc ([DateTimeOffset]::UtcNow.ToString('o')) `
                -CutoffAtUtc $snapshotResult.sourceCutoffUtc `
                -GenerationId $generation -SnapshotId $snapshotResult.snapshotId `
                -HealthEvidencePath (Join-Path $script:rowadRun.RunDirectory 'snapshot-health.json')
        } catch {
            $originalFailure = $_
            try { Write-RowadBackupAttempt -Root 'C:\RowadData' -Previous $priorStatus `
                    -State FAILED -AttemptAtUtc $attemptAt }
            catch { Write-Warning 'Could not preserve the previous successful-backup status.' }
        }
    }
    Exit-RowadMaintenanceMutex $mutex
    if ($stopHeartbeat) { $stopHeartbeat.Dispose() }
}
if ($originalFailure) { throw $originalFailure }
Write-RowadRunState -Run $script:rowadRun `
    -State $(if ($SnapshotOnce) { 'SUCCEEDED' } elseif ($RecoverySetOnly) { 'RECOVERY_SET_VERIFIED' } elseif ($DumpOnly) { 'DUMP_SUCCEEDED' } else { 'PROBE_SUCCEEDED' }) `
    -Step $(if ($SnapshotOnce) { 'snapshot-sanity-checked' } elseif ($RecoverySetOnly) { 'recovery-set-not-backed-up' } elseif ($DumpOnly) { 'dump-listed-not-backed-up' } else { 'barrier-probe-verified' })
} catch {
    if (-not $script:rowadRun.Failed -and -not $script:rowadRun.Completed) {
        try { Write-RowadRunState -Run $script:rowadRun -State FAILED -Step backup-exception -ExitCode 1 }
        catch { Write-Warning 'Could not write protected backup failure status; inspect host permissions.' }
    }
    throw
}
