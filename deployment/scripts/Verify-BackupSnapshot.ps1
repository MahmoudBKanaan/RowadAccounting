[CmdletBinding()]
param([Parameter(Mandatory)] [string] $ConfigPath)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')
. (Join-Path $PSScriptRoot 'Backup-SnapshotHealth.ps1')

if (-not [IO.Path]::GetFullPath($ConfigPath).Equals(
        'C:\RowadData\config\backup-run.json', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Restore verification requires the protected production backup config.'
}
Assert-RowadProtectedFile $ConfigPath
$config = Get-Content -LiteralPath $ConfigPath -Raw | ConvertFrom-Json -AsHashtable
if ($config.expectedWindowsIdentity -ne [Security.Principal.WindowsIdentity]::GetCurrent().Name) {
    throw 'Restore verification requires the approved backup host identity.'
}
$repository = Assert-RowadLocalBackupPath ([string]$config.repositoryPath) 'Repository'
$desktop = Assert-RowadLocalBackupPath ([Environment]::GetFolderPath('DesktopDirectory')) 'Desktop'
if ($repository -ne (Join-Path $desktop 'نسخ_رواد_الاحتياطية') -or
    (Get-Content -LiteralPath 'C:\RowadData\config\backup-repository-path.txt' -Raw).Trim() -ne $repository) {
    throw 'The approved local Desktop repository is unavailable.'
}
Assert-RowadProtectedDirectory $repository
$mutex = Enter-RowadMaintenanceMutex
$run = $null
try {
    $null = Assert-RowadInstallationIdentity -Mode Configuration
    $run = Start-RowadScriptRun -Operation restore-verify
    $published = Read-RowadBackupStatus -Root 'C:\RowadData'
    if ($published.lastSuccessfulSnapshotId -notmatch '^[a-f0-9]{64}$' -or
        $published.lastSuccessfulGenerationId -notmatch '^dump-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{8}$') {
        throw 'No published complete backup is available for isolated restore verification.'
    }
    $manifestPath = 'C:\RowadData\config\release\manifest.json'
    $installPath = 'C:\RowadData\config\installation.json'
    Assert-RowadProtectedFile $manifestPath
    Assert-RowadProtectedFile $installPath
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable
    $install = Get-Content -LiteralPath $installPath -Raw | ConvertFrom-Json -AsHashtable
    if ((Get-FileHash -LiteralPath $manifestPath -Algorithm SHA256).Hash.ToLowerInvariant() -ne
        $install.releaseManifestSha256) {
        throw 'Installed release identity differs from its approved manifest.'
    }
    $image = @($manifest.images | Where-Object service -eq 'maintenance')
    if ($image.Count -ne 1 -or
        $image[0].pinnedReference -notmatch '^rowad/maintenance@sha256:[a-f0-9]{64}$') {
        throw 'The approved maintenance image is unavailable.'
    }
    [void](Invoke-RowadSnapshotHealth -SnapshotId $published.lastSuccessfulSnapshotId `
        -Generation $published.lastSuccessfulGenerationId -RepositoryPath $repository `
        -ImageReference $image[0].pinnedReference -Run $run -KeepRestored)
    $evidencePath = Join-Path $run.RunDirectory 'snapshot-health.json'
    Assert-RowadProtectedFile $evidencePath
    $evidence = Get-Content -LiteralPath $evidencePath -Raw | ConvertFrom-Json -AsHashtable
    if ($evidence.sourceCutoffUtc -ne $published.lastSuccessfulCutoffUtc) {
        throw 'Restored snapshot cutoff differs from the published recovery point.'
    }
    Write-RowadRunState -Run $run -State VERIFIED -Step isolated-snapshot-and-database-verified
    Write-Output 'The latest published backup was restored and checked in isolation; live data was not replaced.'
} catch {
    if ($run -and -not $run.Completed -and -not $run.Failed) {
        try { Write-RowadRunState -Run $run -State FAILED -Step isolated-verification-failed -ExitCode 1 }
        catch { Write-Warning 'Could not record isolated restore verification failure.' }
    }
    throw
} finally {
    Exit-RowadMaintenanceMutex $mutex
}
