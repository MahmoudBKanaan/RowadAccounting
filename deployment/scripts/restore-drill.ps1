[CmdletBinding()]
param([Parameter(Mandatory)] [string] $ConfigPath)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')

$mutex = Enter-RowadMaintenanceMutex
$run = $null
$published = $null
try {
    $run = Start-RowadScriptRun -Operation restore-drill
    $published = Read-RowadBackupStatus -Root 'C:\RowadData'
    if ($published.backupState -ne 'SUCCEEDED' -or
        -not $published.Contains('lastSuccessfulSnapshotId') -or
        -not $published.Contains('lastSuccessfulCutoffUtc')) {
        throw 'لا توجد لقطة نسخ احتياطي مكتملة ومنشورة؛ لا يمكن وصف فحص القوائم بأنه تمرين استعادة.'
    }
    $expectedConfig = 'C:\RowadData\config\restore-drill.json'
    Assert-RowadProtectedDirectory 'C:\RowadData\config'
    if (-not [IO.Path]::GetFullPath($ConfigPath).Equals($expectedConfig,
            [StringComparison]::OrdinalIgnoreCase) -or
        -not (Test-Path -LiteralPath $expectedConfig -PathType Leaf) -or
        (Get-Item -LiteralPath $expectedConfig).Length -gt 32768 -or
        (Get-Item -LiteralPath $expectedConfig).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'Use the protected exact restore-drill config under C:\RowadData\config.'
    }
    $config = Get-Content -LiteralPath $expectedConfig -Raw |
        ConvertFrom-Json -AsHashtable -DateKind String
    $verificationPath = 'C:\RowadData\status\verified-restore.json'
    if (-not (Test-Path -LiteralPath $verificationPath -PathType Leaf) -or
        (Get-Item -LiteralPath $verificationPath).Length -gt 65536 -or
        (Get-Item -LiteralPath $verificationPath).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'A completed independent restore verification record is missing.'
    }
    $verified = Get-Content -LiteralPath $verificationPath -Raw |
        ConvertFrom-Json -AsHashtable -DateKind String
    if ($verified.state -ne 'VERIFIED' -or $verified.snapshotId -ne
            $published.lastSuccessfulSnapshotId -or
        $verified.sourceCutoffUtc -ne $published.lastSuccessfulCutoffUtc -or
        $verified.sequenceReconciled -ne $true -or
        $verified.referencedFileHashCount -lt 1 -or
        $verified.documentHashCount -lt 2 -or
        $verified.migrationVersion -notmatch '^[0-9]+([._][0-9]+)*$' -or
        $verified.releaseManifestSha256 -notmatch '^[a-f0-9]{64}$' -or
        $verified.maintenanceImageReference -notmatch '^rowad/maintenance@sha256:[a-f0-9]{64}$' -or
        $verified.operator -notmatch '^[\p{L}0-9 ._-]{3,100}$' -or
        $verified.nextDrillOwner -notmatch '^[\p{L}0-9 ._-]{3,100}$' -or
        $verified.nextDrillAtUtc -notmatch '^\d{4}-\d{2}-\d{2}T' -or
        $verified.dockerAvailableAtUtc -notmatch '^\d{4}-\d{2}-\d{2}T' -or
        $verified.releaseId -notmatch '^[A-Za-z0-9._-]{1,128}$') {
        throw 'Independent restore verification does not match the published snapshot and cutoff.'
    }
    if ($config.snapshotId -ne $verified.snapshotId -or
        $config.origin -notmatch '^https://127\.0\.0\.1:[0-9]{2,5}$' -or
        $config.dbContainerId -notmatch '^[a-f0-9]{12,64}$' -or
        $config.appContainerId -notmatch '^[a-f0-9]{12,64}$' -or
        $config.designSamplePath -notmatch '^[A-Za-z]:\\' -or
        $config.designSampleSha256 -notmatch '^[a-f0-9]{64}$' -or
        $config.repositoryPath -notmatch '^[A-Za-z]:\\' -or
        $config.releaseBundlePath -notmatch '^C:\\RowadApp\\releases\\') {
        throw 'Restore-drill config has an invalid isolated target or sample.'
    }
    $repository = Assert-RowadLocalBackupPath $config.repositoryPath 'Restic repository'
    $bundle = Assert-RowadLocalBackupPath $config.releaseBundlePath 'Offline release bundle'
    $desktop = Assert-RowadLocalBackupPath `
        ([Environment]::GetFolderPath('DesktopDirectory')) 'Desktop'
    $approvedRepositoryPath = 'C:\RowadData\config\backup-repository-path.txt'
    if ($repository -ne (Join-Path $desktop 'نسخ_رواد_الاحتياطية') -or
        -not (Test-Path -LiteralPath $approvedRepositoryPath -PathType Leaf)) {
        throw 'The approved local Desktop restic repository is unavailable.'
    }
    Assert-RowadProtectedFile $approvedRepositoryPath
    if ((Get-Content -LiteralPath $approvedRepositoryPath -Raw).Trim() -ne $repository) {
        throw 'The restic repository differs from the approved host path.'
    }
    if (-not (Test-Path -LiteralPath $repository -PathType Container) -or
        -not (Test-Path -LiteralPath $bundle -PathType Container) -or
        -not [IO.Path]::GetFullPath($bundle).Equals(
            [IO.Path]::GetFullPath([string]$verified.releaseBundlePath),
            [StringComparison]::OrdinalIgnoreCase)) {
        throw 'The approved Desktop repository or matching offline release bundle is unavailable.'
    }
    Assert-RowadProtectedDirectory $repository
    $bundleManifest = Join-Path $bundle 'manifest.json'
    if (-not (Test-Path -LiteralPath $bundleManifest -PathType Leaf) -or
        (Get-FileHash -LiteralPath $bundleManifest -Algorithm SHA256).Hash.ToLowerInvariant() -ne
            $verified.releaseManifestSha256) {
        throw 'The offline release manifest differs from the verified restored release.'
    }
    & (Join-Path $PSScriptRoot 'Invoke-MaintenanceTool.ps1') -Operation SnapshotFiles `
        -ImageReference $verified.maintenanceImageReference `
        -RepositoryPath $repository -SnapshotId $verified.snapshotId | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'The published restic snapshot cannot be listed locally.' }
    foreach ($kind in @('invoice','receipt','file')) {
        if ($verified.existing[$kind].id -notmatch '^[a-f0-9-]{36}$' -or
            $verified.existing[$kind].sha256 -notmatch '^[a-f0-9]{64}$') {
            throw "Verified restored $kind sample is missing."
        }
    }
    if (-not (Test-Path -LiteralPath $config.designSamplePath -PathType Leaf) -or
        (Get-FileHash -LiteralPath $config.designSamplePath -Algorithm SHA256).Hash.ToLowerInvariant() -ne
            $config.designSampleSha256) {
        throw 'The benign design sample is missing or changed.'
    }
    $db = @(& docker inspect --format '{{ index .Config.Labels "com.docker.compose.project" }}|{{ index .Config.Labels "com.docker.compose.service" }}|{{ .State.Running }}|{{ .State.Health.Status }}' $config.dbContainerId)
    if ($LASTEXITCODE -ne 0 -or $db.Count -ne 1 -or
        $db[0] -notmatch '^(rowad-restore-[a-z0-9-]{1,40})\|db\|true\|healthy$') {
        throw 'The restored database is not a healthy isolated restore-project DB.'
    }
    $project = $Matches[1]
    $app = @(& docker inspect --format '{{ index .Config.Labels "com.docker.compose.project" }}|{{ index .Config.Labels "com.docker.compose.service" }}|{{ .State.Running }}|{{ .State.Health.Status }}' $config.appContainerId)
    if ($LASTEXITCODE -ne 0 -or $app.Count -ne 1 -or
        $app[0] -ne "$project|app|true|healthy") {
        throw 'The restored app is not healthy in the same isolated project.'
    }
    if ($verified.dbContainerId -ne $config.dbContainerId -or
        $verified.appContainerId -ne $config.appContainerId -or
        $verified.project -ne $project) {
        throw 'The running isolated containers differ from the verified restore.'
    }
    $started = [DateTimeOffset]::MinValue
    if (-not [DateTimeOffset]::TryParse([string]$verified.dockerAvailableAtUtc,
            [Globalization.CultureInfo]::InvariantCulture,
            [Globalization.DateTimeStyles]::AssumeUniversal -bor
            [Globalization.DateTimeStyles]::AdjustToUniversal, [ref]$started) -or
        $started -gt [DateTimeOffset]::UtcNow) {
        throw 'The recovery start time is invalid.'
    }
    $origin = [uri]$config.origin
    $ready = Invoke-WebRequest -Uri $origin.AbsoluteUri `
        -SkipCertificateCheck -TimeoutSec 15 -SkipHttpErrorCheck
    if ($ready.StatusCode -ne 200) { throw 'The isolated restored app is not ready over HTTPS.' }

    $runtime = [ordered]@{
        origin = $config.origin; snapshotId = $verified.snapshotId
        cutoffUtc = $verified.sourceCutoffUtc; releaseId = $verified.releaseId
        designSamplePath = $config.designSamplePath
        designSampleSha256 = $config.designSampleSha256
        existing = $verified.existing; evidenceDirectory = $run.RunDirectory
    }
    Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'runtime-config.json') -Value $runtime
    Write-RowadRunState -Run $run -State RUNNING -Step restore-verified

    # Seed only after the restored snapshot, hashes, app and DB have passed
    # preflight. The SQL refuses collisions and never updates restored users.
    $seed = Join-Path (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)) `
        'tests\evidence\restore-drill\seed-disposable-accounts.sql'
    Get-Content -LiteralPath $seed -Raw | & docker exec -i -u postgres `
        $config.dbContainerId psql -X -v ON_ERROR_STOP=1 -d rowad
    if ($LASTEXITCODE -ne 0) { throw 'Disposable restore-drill account provisioning failed.' }
    Write-RowadRunState -Run $run -State RUNNING -Step disposable-accounts-created

    $e2e = Join-Path (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)) 'tests\e2e'
    $cli = Join-Path $e2e 'node_modules\@playwright\test\cli.js'
    $bundleRoot = Split-Path -Parent (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
    $bundleNode = Join-Path $bundleRoot 'runtime\maintenance\node.exe'
    $nodeCommand = if (Test-Path -LiteralPath $bundleNode -PathType Leaf) {
        $bundleNode
    } else { 'node' }
    if (-not (Test-Path -LiteralPath $cli -PathType Leaf)) {
        throw 'The offline Playwright test dependencies are missing.'
    }
    $priorConfig = $env:ROWAD_RESTORE_DRILL_CONFIG
    $priorEvidence = $env:ROWAD_TEST_EVIDENCE_DIR
    try {
        $env:ROWAD_RESTORE_DRILL_CONFIG = Join-Path $run.RunDirectory 'runtime-config.json'
        $env:ROWAD_TEST_EVIDENCE_DIR = $run.RunDirectory
        Push-Location $e2e
        try { & $nodeCommand $cli test restore-drill.spec.ts }
        finally { Pop-Location }
        if ($LASTEXITCODE -ne 0) { throw 'The restored business workflow failed.' }
    } finally {
        $env:ROWAD_RESTORE_DRILL_CONFIG = $priorConfig
        $env:ROWAD_TEST_EVIDENCE_DIR = $priorEvidence
    }
    $workflowPath = Join-Path $run.RunDirectory 'workflow.json'
    if (-not (Test-Path -LiteralPath $workflowPath -PathType Leaf)) {
        throw 'The browser workflow produced no complete evidence record.'
    }
    $workflow = Get-Content -LiteralPath $workflowPath -Raw |
        ConvertFrom-Json -AsHashtable -DateKind String
    if ($workflow.snapshotId -ne $verified.snapshotId -or
        $workflow.exports.Count -ne 8 -or
        $workflow.order.finalStatus -ne 'REFUNDED' -or
        -not $workflow.tasks.completedId -or -not $workflow.tasks.failedId) {
        throw 'Browser evidence is incomplete.'
    }
    $completed = [DateTimeOffset]::UtcNow
    $elapsed = $completed - $started
    $nextDrill = [DateTimeOffset]::MinValue
    if (-not [DateTimeOffset]::TryParse([string]$verified.nextDrillAtUtc,
            [Globalization.CultureInfo]::InvariantCulture,
            [Globalization.DateTimeStyles]::AssumeUniversal -bor
            [Globalization.DateTimeStyles]::AdjustToUniversal, [ref]$nextDrill) -or
        $nextDrill -le $completed -or $nextDrill -gt $completed.AddDays(35)) {
        throw 'The next monthly drill owner/date must be recorded before publishing success.'
    }
    $summary = [ordered]@{
        state = if ($elapsed.TotalMinutes -le 120) { 'PASSED' } else { 'TARGET_MISSED' }
        snapshotId = $verified.snapshotId; cutoffUtc = $verified.sourceCutoffUtc
        releaseId = $verified.releaseId; releaseManifestSha256 = $verified.releaseManifestSha256
        migrationVersion = $verified.migrationVersion; operator = $verified.operator
        nextDrillOwner = $verified.nextDrillOwner
        nextDrillAtUtc = $nextDrill.ToString('o')
        dockerAvailableAtUtc = $started.ToString('o'); verifiedReadyAtUtc = $completed.ToString('o')
        elapsedSeconds = [math]::Round($elapsed.TotalSeconds, 1); targetSeconds = 7200
        referencedFileHashCount = $verified.referencedFileHashCount
        documentHashCount = $verified.documentHashCount
        workflowSha256 = (Get-FileHash -LiteralPath $workflowPath -Algorithm SHA256).Hash.ToLowerInvariant()
    }
    Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'restore-drill-result.json') -Value $summary
    if ($elapsed.TotalMinutes -gt 120) { throw 'The full restore drill exceeded the two-hour target.' }
    Write-RowadRestoreTestResult -Root 'C:\RowadData' -Previous $published `
        -Result PASSED -AtUtc $completed.ToString('o') `
        -DurationSeconds ([long][math]::Ceiling($elapsed.TotalSeconds)) `
        -CutoffUtc $verified.sourceCutoffUtc -Operator $verified.operator `
        -NextOwner $verified.nextDrillOwner -NextAtUtc $nextDrill.ToString('o')
    Write-RowadAtomicJson -Path 'C:\RowadData\status\restore-drill-qualified.json' -Value @{
        schemaVersion = 1; state = 'PASSED'; snapshotId = $verified.snapshotId
        cutoffUtc = $verified.sourceCutoffUtc; operator = $verified.operator
        completedAtUtc = $completed.ToString('o')
        elapsedSeconds = [math]::Ceiling($elapsed.TotalSeconds)
        nextDrillOwner = $verified.nextDrillOwner
        nextDrillAtUtc = $nextDrill.ToString('o')
        evidenceDirectory = $run.RunDirectory
    }
    Write-RowadRunState -Run $run -State VERIFIED -Step full-restore-drill-passed
    Write-Output "FULL RESTORE DRILL PASSED. Protected evidence: $($run.RunDirectory)"
} catch {
    $qualification = 'C:\RowadData\status\restore-drill-qualified.json'
    if ($run -and (Test-Path -LiteralPath $qualification -PathType Leaf)) {
        try { Remove-Item -LiteralPath $qualification -Force }
        catch { Write-Warning 'Could not invalidate an earlier drill qualification.' }
    }
    if ($run -and $published -and
        $published.Contains('lastSuccessfulSnapshotId')) {
        try { Write-RowadRestoreTestResult -Root 'C:\RowadData' -Previous $published `
                -Result FAILED -AtUtc ([DateTimeOffset]::UtcNow.ToString('o')) }
        catch { Write-Warning 'Could not publish failed restore-drill status.' }
    }
    if ($run -and -not $run.Failed -and -not $run.Completed) {
        try { Write-RowadRunState -Run $run -State FAILED -Step restore-drill-failed -ExitCode 1 }
        catch { Write-Warning 'Could not write protected restore-drill failure status.' }
    }
    throw
} finally {
    Exit-RowadMaintenanceMutex $mutex
}
