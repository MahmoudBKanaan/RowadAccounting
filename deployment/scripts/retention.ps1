[CmdletBinding()]
param([Parameter(Mandatory)] [string] $ConfigPath, [switch] $CheckOnly)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')

if ([IO.Path]::GetFullPath($ConfigPath) -ne 'C:\RowadData\config\backup-run.json') {
    throw 'Retention requires the approved production backup run config.'
}
$configPath = Assert-RowadLocalBackupPath $ConfigPath 'Backup run config'
Assert-RowadProtectedFile $configPath
$config = Get-Content -LiteralPath $configPath -Raw | ConvertFrom-Json -AsHashtable
if ($config.expectedWindowsIdentity -ne [Security.Principal.WindowsIdentity]::GetCurrent().Name) {
    throw 'Retention requires the approved hosting/backup identity.'
}
$repository = Assert-RowadLocalBackupPath ([string]$config.repositoryPath) 'Repository'
$desktop = Assert-RowadLocalBackupPath ([Environment]::GetFolderPath('DesktopDirectory')) 'Desktop'
if ($repository -ne (Join-Path $desktop 'نسخ_رواد_الاحتياطية') -or
    (Get-Content -LiteralPath 'C:\RowadData\config\backup-repository-path.txt' -Raw).Trim() -ne $repository) {
    throw 'Retention repository is not the approved non-cloud Desktop location.'
}
Assert-RowadProtectedDirectory $repository
$secret = Assert-RowadLocalBackupPath ([string]$config.resticPasswordFile) 'Repository password'
if ($secret -ne 'C:\RowadData\secrets\backup-repository-password.txt' -or
    -not (Test-Path -LiteralPath $secret -PathType Leaf)) {
    throw 'Protected repository credential is missing.'
}
Assert-RowadProtectedFile $secret
$manifestPath = 'C:\RowadData\config\release\manifest.json'
$markerPath = 'C:\RowadData\config\installation.json'
$marker = Get-Content -LiteralPath $markerPath -Raw | ConvertFrom-Json -AsHashtable
$manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable
if ((Get-FileHash -LiteralPath $manifestPath -Algorithm SHA256).Hash.ToLowerInvariant() -ne
    $marker.releaseManifestSha256 -or $manifest.releaseId -ne $marker.releaseId) {
    throw 'Installed release identity does not match.'
}
$images = @($manifest.images | Where-Object service -eq 'maintenance')
if ($images.Count -ne 1 -or $images[0].pinnedReference -notmatch
    '^rowad/maintenance@sha256:[a-f0-9]{64}$') {
    throw 'Approved maintenance image is missing.'
}
$image = [string]$images[0].pinnedReference
$mutex = Enter-RowadMaintenanceMutex
$run = $null
try {
    $run = Start-RowadScriptRun -Operation $(if ($CheckOnly) { 'repository-check' } else { 'retention' })
    $tool = Join-Path $PSScriptRoot 'Invoke-MaintenanceTool.ps1'
    if ($CheckOnly) {
        & $tool -Operation Check -ImageReference $image -RepositoryPath $repository | Out-Null
        Write-RowadRunState -Run $run -State SUCCEEDED -Step repository-check-complete
        return
    }
    $status = Read-RowadBackupStatus -Root 'C:\RowadData'
    if ($status.backupState -ne 'SUCCEEDED' -or
        $status.lastSuccessfulVerificationLevel -ne 'SNAPSHOT_SANITY_CHECKED' -or
        $status.lastSuccessfulSnapshotId -notmatch '^[a-f0-9]{64}$') {
        throw 'Retention requires a newly completed, sanity-checked backup.'
    }
    $snapshotId = [string]$status.lastSuccessfulSnapshotId
    $lastPath = 'C:\RowadData\status\retention-snapshot.json'
    if (Test-Path -LiteralPath $lastPath -PathType Leaf) {
        $last = Get-Content -LiteralPath $lastPath -Raw | ConvertFrom-Json -AsHashtable
        if ($last.state -eq 'SUCCEEDED' -and $last.snapshotId -eq $snapshotId) {
            Write-RowadRunState -Run $run -State SUCCEEDED -Step already-retained
            return
        }
    }
    $before = @(& $tool -Operation ProductionSnapshots -ImageReference $image `
        -RepositoryPath $repository | ConvertFrom-Json -AsHashtable)
    $latest = @($before | Sort-Object { [DateTimeOffset]::Parse([string]$_.time) }) | Select-Object -Last 1
    if ($before.Count -lt 1 -or $latest.id -ne $snapshotId) {
        throw 'The published backup is not the latest production snapshot; retention refused.'
    }
    & $tool -Operation RetentionPreview -ImageReference $image -RepositoryPath $repository | Out-Null
    Write-RowadRunState -Run $run -State RUNNING -Step retention-preview-passed
    & $tool -Operation RetentionApply -ImageReference $image -RepositoryPath $repository | Out-Null
    $after = @(& $tool -Operation ProductionSnapshots -ImageReference $image `
        -RepositoryPath $repository | ConvertFrom-Json -AsHashtable)
    if (@($after | Where-Object id -eq $snapshotId).Count -ne 1 -or $after.Count -lt 1) {
        throw 'Retention did not preserve the published usable snapshot.'
    }
    & $tool -Operation Prune -ImageReference $image -RepositoryPath $repository | Out-Null
    Write-RowadAtomicJson -Path $lastPath -Value @{
        schemaVersion = 1; state = 'SUCCEEDED'; snapshotId = $snapshotId
        completedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        keepDaily = 14; keepWeekly = 8; keepMonthly = 12
    }
    Write-RowadRunState -Run $run -State SUCCEEDED -Step retention-complete
} catch {
    if ($run -and -not $run.Completed -and -not $run.Failed) {
        try { Write-RowadRunState -Run $run -State FAILED -Step retention-failed -ExitCode 1 }
        catch { Write-Warning 'Could not record retention failure.' }
    }
    throw
} finally {
    Exit-RowadMaintenanceMutex $mutex
}
