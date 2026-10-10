[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $ConfigPath,
    [switch] $DisposableRepositoryProbe
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'common.ps1')
$resticSha256 = 'b0dd1fd21eea5d8fe1325f55f7118213c21f36de8a261e04c0624a5ab9fd7830'
$repositoryName = 'نسخ_رواد_الاحتياطية'
$probeBase = 'C:\RowadBuildCache\disposable\20-01-repository-probe'

function Assert-LocalPath([string] $path, [string] $label) {
    if (-not [IO.Path]::IsPathFullyQualified($path) -or $path -notmatch '^[A-Za-z]:\\' -or
        $path -match '(?i)(onedrive|dropbox|google drive|icloud|\\\\)') {
        throw "$label must be a local, absolute, non-cloud Windows path."
    }
    $full = [IO.Path]::GetFullPath($path).TrimEnd('\')
    $null = Assert-RowadUnsyncedLocalPath -Path $full -Label $label
    $cursor = $full
    while ($cursor -and (Test-Path -LiteralPath $cursor)) {
        if ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw "$label traverses a reparse point: $cursor"
        }
        $parent = Split-Path -Parent $cursor
        if (-not $parent -or $parent -eq $cursor) { break }
        $cursor = $parent
    }
    $drive = [IO.DriveInfo]::new([IO.Path]::GetPathRoot($full))
    if (-not $drive.IsReady -or $drive.DriveType -ne [IO.DriveType]::Fixed -or
        $drive.DriveFormat -ne 'NTFS') { throw "$label must be on a ready local NTFS fixed disk." }
    return $full
}
function Assert-RestrictedAcl([string] $path, [string] $label) {
    $acl = Get-Acl -LiteralPath $path
    $allowed = @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
        'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators')
    foreach ($entry in $acl.Access) {
        if ($entry.IdentityReference.Value -notin $allowed) {
            throw "$label grants access to an unapproved identity."
        }
    }
}
function Set-RestrictedAcl([string] $path) {
    $acl = Get-Acl -LiteralPath $path
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($rule in @($acl.Access)) { [void]$acl.RemoveAccessRuleAll($rule) }
    $user = [Security.Principal.WindowsIdentity]::GetCurrent().Name
    $inheritance = if (Test-Path -LiteralPath $path -PathType Container) {
        [Security.AccessControl.InheritanceFlags]'ContainerInherit, ObjectInherit'
    } else {
        [Security.AccessControl.InheritanceFlags]::None
    }
    foreach ($identity in @($user, 'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators') | Select-Object -Unique) {
        $rule = [Security.AccessControl.FileSystemAccessRule]::new($identity, 'FullControl',
            $inheritance, [Security.AccessControl.PropagationFlags]::None,
            [Security.AccessControl.AccessControlType]::Allow)
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $path -AclObject $acl
    Assert-RestrictedAcl $path 'Protected repository/record'
}
function Assert-ExactChild([string] $candidate, [string] $parent, [string] $label) {
    if (-not $candidate.StartsWith(($parent.TrimEnd('\') + '\'), [StringComparison]::OrdinalIgnoreCase)) {
        throw "$label must stay under its approved root."
    }
}

if ($PSVersionTable.PSVersion.Major -lt 7 -or -not [Environment]::Is64BitOperatingSystem) {
    throw 'Windows x64 and PowerShell 7 are required.'
}
$configFull = Assert-LocalPath $ConfigPath 'ConfigPath'
if (-not (Test-Path -LiteralPath $configFull -PathType Leaf)) { throw 'Protected backup config is missing.' }
Assert-RestrictedAcl $configFull 'Backup config'
$config = Get-Content -LiteralPath $configFull -Raw | ConvertFrom-Json -AsHashtable
$keys = @('expectedWindowsIdentity','repositoryPath','resticExecutable','passwordFile','recoveryRecordPath',
    'backupStagingPath')
if ($DisposableRepositoryProbe) { $keys += @('disposableRoot','disposableDesktopPath') }
foreach ($key in $config.Keys) { if ($key -notin $keys) { throw "Unknown backup config field: $key" } }
foreach ($key in $keys) {
    if (-not $config.ContainsKey($key) -or [string]::IsNullOrWhiteSpace([string]$config[$key])) {
        throw "Missing backup config field: $key"
    }
}
$identity = [Security.Principal.WindowsIdentity]::GetCurrent().Name
if ([string]$config.expectedWindowsIdentity -ne $identity -or
    [string]$config.expectedWindowsIdentity -match 'REPLACE_WITH') {
    throw 'Backup initialization must run in the approved hosting/backup Windows account.'
}

if ($DisposableRepositoryProbe) {
    $probeRoot = Assert-LocalPath ([string]$config.disposableRoot) 'Disposable root'
    if (-not $probeRoot.StartsWith($probeBase + '\', [StringComparison]::OrdinalIgnoreCase) -or
        [IO.Path]::GetDirectoryName($probeRoot) -ne $probeBase -or
        [IO.Path]::GetFileName($probeRoot) -notmatch '^[a-f0-9]{32}$') {
        throw 'Disposable root must be one GUID child of the fixed test base.'
    }
    $marker = Join-Path $probeRoot 'ROWAD_DISPOSABLE_REPOSITORY_TEST.marker'
    if (-not (Test-Path -LiteralPath $marker -PathType Leaf) -or
        (Get-Content -LiteralPath $marker -Raw).Trim() -ne 'ROWAD_DISPOSABLE_REPOSITORY_TEST_V1') {
        throw 'The exact marked disposable repository probe is required.'
    }
    $desktop = Assert-LocalPath ([string]$config.disposableDesktopPath) 'Disposable Desktop'
    if ($desktop -ne (Join-Path $probeRoot 'Desktop')) { throw 'Unexpected disposable Desktop override.' }
} else {
    $desktop = Assert-LocalPath ([Environment]::GetFolderPath('DesktopDirectory')) 'Windows Desktop Known Folder'
}
$approvalPath = if ($DisposableRepositoryProbe) {
    Join-Path $probeRoot 'config\backup-repository-path.txt'
} else {
    'C:\RowadData\config\backup-repository-path.txt'
}
if (-not (Test-Path -LiteralPath $desktop -PathType Container)) { throw 'The local Desktop directory is missing.' }
$repository = Join-Path $desktop $repositoryName
if ($DisposableRepositoryProbe) {
    if (-not [IO.Path]::GetFullPath([string]$config.repositoryPath).TrimEnd('\').Equals($repository,[StringComparison]::OrdinalIgnoreCase)) {
        throw 'Disposable repository configuration differs from its exact Desktop child.'
    }
} else {
    $repository = Assert-RowadDesktopBackupRoot -Path ([string]$config.repositoryPath) -ExpectedWindowsIdentity $identity
}
$repository = Assert-LocalPath $repository 'Backup repository'
$staging = Assert-LocalPath ([string]$config.backupStagingPath) 'Backup staging'
$passwordFile = Assert-LocalPath ([string]$config.passwordFile) 'Repository password file'
$recovery = Assert-LocalPath ([string]$config.recoveryRecordPath) 'Recovery secret record'
$restic = Assert-LocalPath ([string]$config.resticExecutable) 'Restic executable'
$approval = Assert-LocalPath $approvalPath 'Repository approval record'

if ($DisposableRepositoryProbe) {
    foreach ($path in @($staging,$passwordFile,$recovery,$approval)) {
        Assert-ExactChild $path $probeRoot 'Disposable path'
    }
} else {
    if ($staging -ne 'C:\RowadData\backup-staging' -or
        $passwordFile -ne 'C:\RowadData\secrets\backup-repository-password.txt' -or
        -not $recovery.StartsWith('C:\RowadRecovery\', [StringComparison]::OrdinalIgnoreCase) -or
        $recovery.StartsWith($desktop + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Production staging/password/recovery locations violate the protected layout.'
    }
}
if ($repository.StartsWith($staging + '\', [StringComparison]::OrdinalIgnoreCase) -or
    $staging.StartsWith($repository + '\', [StringComparison]::OrdinalIgnoreCase) -or
    $recovery.StartsWith($repository + '\', [StringComparison]::OrdinalIgnoreCase) -or
    $recovery.StartsWith('C:\RowadData\uploads\', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Repository, staging, live uploads and recovery record must be separate.'
}
foreach ($path in @($staging,$passwordFile,$restic,(Split-Path -Parent $recovery),
        (Split-Path -Parent $approval))) {
    if (-not (Test-Path -LiteralPath $path)) { throw "Required protected input is missing: $path" }
}
Assert-RestrictedAcl $passwordFile 'Repository password file'
Assert-RestrictedAcl $staging 'Backup staging'
Assert-RestrictedAcl (Split-Path -Parent $recovery) 'Recovery record parent'
Assert-RestrictedAcl (Split-Path -Parent $approval) 'Approval record parent'
if ((Get-FileHash -LiteralPath $restic -Algorithm SHA256).Hash.ToLowerInvariant() -ne $resticSha256) {
    throw 'The pinned local restic.exe checksum does not match.'
}
$password = (Get-Content -LiteralPath $passwordFile -Raw).Trim()
if ($password -notmatch '^[A-Fa-f0-9]{96}$') { throw 'Repository password must be a generated 48-byte hex secret.' }
$password = $null
if ((Test-Path -LiteralPath $repository) -or (Test-Path -LiteralPath $recovery) -or
    (Test-Path -LiteralPath $approval)) {
    throw 'Repository or recovery/approval record already exists; refusing reinitialization.'
}

$mutex = $null
$oldPasswordFile = [Environment]::GetEnvironmentVariable('RESTIC_PASSWORD_FILE', 'Process')
try {
    $mutex = Enter-RowadMaintenanceMutex
    if (-not $DisposableRepositoryProbe) { $null = Assert-RowadInstallationIdentity -Mode Running }
    if ((Test-Path -LiteralPath $repository) -or (Test-Path -LiteralPath $recovery) -or
        (Test-Path -LiteralPath $approval)) { throw 'Repository setup raced with another operation.' }
    # The recovery copy is outside the repository and every container mount.
    [IO.File]::Copy($passwordFile, $recovery, $false)
    Set-RestrictedAcl $recovery
    [void](New-Item -ItemType Directory -Path $repository)
    Set-RestrictedAcl $repository
    [Environment]::SetEnvironmentVariable('RESTIC_PASSWORD_FILE', $passwordFile, 'Process')
    & $restic -r $repository init | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Restic repository initialization failed; preserve partial state for review.' }
    & $restic -r $repository check | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'New repository integrity check failed; preserve partial state for review.' }
    $configFile = Join-Path $repository 'config'
    if (-not (Test-Path -LiteralPath $configFile -PathType Leaf)) {
        throw 'Restic did not create a repository config; preserve partial state for review.'
    }
    # Invoke-MaintenanceTool.ps1 consumes this exact one-line path.
    [IO.File]::WriteAllText($approval, ($repository + "`n"), [Text.UTF8Encoding]::new($false))
    Set-RestrictedAcl $approval
    Write-Output "INITIALIZED protected local restic repository: $repository"
    Write-Output 'Recovery secret record created outside the repository and container mounts; separately escrow it with the named recovery custodian.'
} finally {
    [Environment]::SetEnvironmentVariable('RESTIC_PASSWORD_FILE', $oldPasswordFile, 'Process')
    Exit-RowadMaintenanceMutex $mutex
}
