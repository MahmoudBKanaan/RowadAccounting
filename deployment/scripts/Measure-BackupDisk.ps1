[CmdletBinding()]
param([Parameter(Mandatory)] [string] $ConfigPath)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')

if ($PSVersionTable.PSVersion.Major -lt 7 -or -not [Environment]::Is64BitProcess -or
    -not [Runtime.InteropServices.RuntimeInformation]::IsOSPlatform(
        [Runtime.InteropServices.OSPlatform]::Windows)) {
    throw 'Backup disk measurement requires Windows x64 and PowerShell 7.'
}
$expectedConfig = 'C:\RowadData\config\backup-run.json'
if (-not [IO.Path]::GetFullPath($ConfigPath).Equals($expectedConfig,
        [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Use the protected production backup run config.'
}
Assert-RowadProtectedFile $expectedConfig
$config = Get-Content -LiteralPath $expectedConfig -Raw | ConvertFrom-Json -AsHashtable
if ($config.expectedWindowsIdentity -ne [Security.Principal.WindowsIdentity]::GetCurrent().Name) {
    throw 'Run the disk check as the approved hosting/backup account.'
}
# The existing 15-minute disk task also refreshes local certificate expiry.
# A certificate-probe failure must not suppress the independent disk measurement.
try {
    & (Join-Path $PSScriptRoot 'Measure-CertificateStatus.ps1') `
        -ExpectedWindowsIdentity ([string]$config.expectedWindowsIdentity) | Out-Null
} catch { Write-Warning 'Certificate status could not be published; inspect protected host logs and status age.' }
$repository = Assert-RowadLocalBackupPath ([string]$config.repositoryPath) 'Repository'
$staging = Assert-RowadLocalBackupPath ([string]$config.backupStagingPath) 'Staging'
$desktop = Assert-RowadLocalBackupPath ([Environment]::GetFolderPath('DesktopDirectory')) 'Desktop'
$record = 'C:\RowadData\config\backup-repository-path.txt'
Assert-RowadProtectedFile $record
if ($repository -ne (Join-Path $desktop 'نسخ_رواد_الاحتياطية') -or
    (Get-Content -LiteralPath $record -Raw).Trim() -ne $repository -or
    $staging -ne 'C:\RowadData\backup-staging') {
    throw 'Backup repository or staging path is not the approved local location.'
}
Assert-RowadProtectedDirectory $repository
$reserve = [long]0
$stagingNeed = [long]0
if (-not [long]::TryParse([string]$config.untouchedReserveBytes, [ref]$reserve) -or
    -not [long]::TryParse([string]$config.stagingRequiredBytes, [ref]$stagingNeed) -or
    $reserve -lt 50000000000 -or $stagingNeed -lt 21474836480) {
    throw 'Protected backup capacity budgets are invalid.'
}
$drive = [IO.DriveInfo]::new([IO.Path]::GetPathRoot($repository))
$stagingDrive = [IO.DriveInfo]::new([IO.Path]::GetPathRoot($staging))
if (-not $drive.IsReady -or $drive.DriveType -ne [IO.DriveType]::Fixed -or
    $drive.DriveFormat -ne 'NTFS' -or -not $stagingDrive.IsReady) {
    throw 'Backup repository partition is not a ready local NTFS fixed disk.'
}
$total = [long]$drive.TotalSize
$free = [long]$drive.AvailableFreeSpace
if ($total -le 0 -or $free -lt 0 -or $free -gt $total) {
    throw 'Backup repository partition returned an invalid capacity.'
}
$scratch = if ($drive.Name -eq $stagingDrive.Name) { $stagingNeed } else { [long]0 }
$available = [Math]::Max([long]0, ($free - $reserve - $scratch))
$partition = $drive.Name.TrimEnd('\').ToUpperInvariant()
$measured = [DateTimeOffset]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ss.fffffffZ',
    [Globalization.CultureInfo]::InvariantCulture)
$statusDirectory = 'C:\RowadData\status'
New-RowadProtectedDirectory $statusDirectory
$target = Join-Path $statusDirectory 'rowad-backup-disk.properties'
if ((Test-Path -LiteralPath $target) -and
    ((Get-Item -LiteralPath $target -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
    throw 'Backup disk status target is unsafe.'
}
$temporary = Join-Path $statusDirectory ('rowad-backup-disk.' + [guid]::NewGuid().ToString('N') + '.tmp')
$body = "schemaVersion=1`nmeasuredAtUtc=$measured`npartition=$partition`n" +
    "totalBytes=$total`nfreeBytes=$free`navailableForBackupBytes=$available`n"
$bytes = [Text.UTF8Encoding]::new($false).GetBytes($body)
try {
    $stream = [IO.FileStream]::new($temporary, [IO.FileMode]::CreateNew,
        [IO.FileAccess]::Write, [IO.FileShare]::None)
    try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) }
    finally { $stream.Dispose() }
    [IO.File]::Move($temporary, $target, $true)
    Assert-RowadProtectedFile $target
} finally {
    [Array]::Clear($bytes, 0, $bytes.Length)
    if (Test-Path -LiteralPath $temporary -PathType Leaf) {
        Remove-Item -LiteralPath $temporary -Force
    }
}
Write-Output "Backup partition $partition measured at $measured."
