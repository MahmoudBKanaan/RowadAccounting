[CmdletBinding()]
param([Parameter(Mandatory)] [string] $ConfigPath, [switch] $CheckOnly)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')
. (Join-Path $PSScriptRoot 'Retention-Safety.ps1')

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
    $null = Assert-RowadInstallationIdentity -Mode Storage
    $run = Start-RowadScriptRun -Operation $(if ($CheckOnly) { 'repository-check' } else { 'retention' })
    $tool = Join-Path $PSScriptRoot 'Invoke-MaintenanceTool.ps1'
    if ($CheckOnly) {
        & $tool -Operation Check -ImageReference $image -RepositoryPath $repository | Out-Null
        Write-RowadRunState -Run $run -State SUCCEEDED -Step repository-check-complete
        return
    }
    $status = Read-RowadBackupStatus -Root 'C:\RowadData'
    $lastPath = 'C:\RowadData\status\retention-snapshot.json'
    $last = @{}
    if (Test-Path -LiteralPath $lastPath -PathType Leaf) {
        Assert-RowadProtectedFile $lastPath
        $last = Get-Content -LiteralPath $lastPath -Raw | ConvertFrom-Json -AsHashtable
    }
    $invokeTool = { param($operation)
        & $tool -Operation $operation -ImageReference $image -RepositoryPath $repository
    }
    $result = Invoke-RowadRetentionCycle -Status $status -LastRetention $last -InvokeTool $invokeTool -Run $run
    if ($result.alreadyRetained) {
        Write-RowadRunState -Run $run -State SUCCEEDED -Step already-retained
        return
    }
    Write-RowadAtomicJson -Path $lastPath -Value $result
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
