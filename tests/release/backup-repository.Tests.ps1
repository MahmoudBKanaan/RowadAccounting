[CmdletBinding()]
param([string] $ResticExecutable = 'C:\RowadOperatorTools\restic\0.19.1\restic.exe')

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$backup = Join-Path $repo 'deployment/scripts/backup.ps1'
$root = Join-Path 'C:\RowadBuildCache\disposable\20-01-repository-probe' ([guid]::NewGuid().ToString('N'))
if (Test-Path -LiteralPath $root) { throw 'Disposable repository probe root already exists; do not overwrite it.' }
$restic = $ResticExecutable
if (-not (Test-Path -LiteralPath $restic -PathType Leaf)) { throw 'Pinned local restic.exe is unavailable.' }

function Protect([string] $path) {
    $acl = Get-Acl -LiteralPath $path
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($rule in @($acl.Access)) { [void]$acl.RemoveAccessRuleAll($rule) }
    $inheritance = if (Test-Path -LiteralPath $path -PathType Container) {
        [Security.AccessControl.InheritanceFlags]'ContainerInherit, ObjectInherit'
    } else { [Security.AccessControl.InheritanceFlags]::None }
    foreach ($identity in @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
            'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators') | Select-Object -Unique) {
        $rule = [Security.AccessControl.FileSystemAccessRule]::new($identity, 'FullControl',
            $inheritance, [Security.AccessControl.PropagationFlags]::None,
            [Security.AccessControl.AccessControlType]::Allow)
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $path -AclObject $acl
}

foreach ($sub in @('Desktop','staging','secrets','recovery','config')) {
    $path = Join-Path $root $sub
    [void](New-Item -ItemType Directory -Path $path -Force)
    Protect $path
}
[IO.File]::WriteAllText((Join-Path $root 'ROWAD_DISPOSABLE_REPOSITORY_TEST.marker'),
    'ROWAD_DISPOSABLE_REPOSITORY_TEST_V1')
$passwordFile = Join-Path $root 'secrets\repository-password.txt'
$secret = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
[IO.File]::WriteAllText($passwordFile, $secret + "`n")
$secret = $null
Protect $passwordFile
$config = [ordered]@{
    expectedWindowsIdentity = [Security.Principal.WindowsIdentity]::GetCurrent().Name
    repositoryPath = Join-Path (Join-Path $root 'Desktop') 'نسخ_رواد_الاحتياطية'
    resticExecutable = $restic
    passwordFile = $passwordFile
    recoveryRecordPath = Join-Path $root 'recovery\restic-recovery-secret.txt'
    backupStagingPath = Join-Path $root 'staging'
    disposableRoot = $root
    disposableDesktopPath = Join-Path $root 'Desktop'
}
$configPath = Join-Path $root 'config\repository.json'
[IO.File]::WriteAllText($configPath, ($config | ConvertTo-Json -Depth 4))
Protect $configPath

$repoPath = Join-Path $config.disposableDesktopPath 'نسخ_رواد_الاحتياطية'
$cloudConfig = [ordered]@{}
foreach ($key in $config.Keys) {
    if ($key -notin @('disposableRoot','disposableDesktopPath')) { $cloudConfig[$key] = $config[$key] }
}
$cloudConfigPath = Join-Path $root 'config\cloud-reject.json'
[IO.File]::WriteAllText($cloudConfigPath, ($cloudConfig | ConvertTo-Json -Depth 4))
Protect $cloudConfigPath
$cloudOutput = & pwsh -NoProfile -File $backup -ConfigPath $cloudConfigPath -InitializeRepository 2>&1 | Out-String
if ($LASTEXITCODE -eq 0 -or $cloudOutput -notmatch 'non-cloud|non-synchronized|synchronization root|exact نسخ_رواد' -or
    (Test-Path -LiteralPath $repoPath)) { throw 'Noncanonical or cloud Desktop was not rejected before writes.' }

& pwsh -NoProfile -File $backup -ConfigPath $configPath -InitializeRepository -DisposableRepositoryProbe | Out-Null
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath (Join-Path $repoPath 'config'))) {
    throw 'Disposable repository initialization failed.'
}
$approvedPath = (Get-Content -LiteralPath (Join-Path $root 'config\backup-repository-path.txt') -Raw).Trim()
if ($approvedPath -ne $repoPath) { throw 'Maintenance-tool approval path is not the exact repository.' }
$recovery = [string]$config.recoveryRecordPath
if ((Get-FileHash -LiteralPath $passwordFile -Algorithm SHA256).Hash -ne
    (Get-FileHash -LiteralPath $recovery -Algorithm SHA256).Hash) {
    throw 'Separate protected recovery secret does not match.'
}
foreach ($protectedPath in @($repoPath,$recovery)) {
    $acl = Get-Acl -LiteralPath $protectedPath
    $allowed = @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
        'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators')
    if (-not $acl.AreAccessRulesProtected -or
        @($acl.Access | Where-Object { $_.IdentityReference.Value -notin $allowed }).Count -ne 0) {
        throw 'Ordinary staff or inherited ACL can access repository/recovery record.'
    }
}
$oldPasswordFile = $env:RESTIC_PASSWORD_FILE
try {
    $env:RESTIC_PASSWORD_FILE = $recovery
    & $restic -r $repoPath snapshots | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Recovery record cannot unlock repository.' }
} finally { $env:RESTIC_PASSWORD_FILE = $oldPasswordFile }
$before = (Get-FileHash -LiteralPath (Join-Path $repoPath 'config') -Algorithm SHA256).Hash
$retryOutput = & pwsh -NoProfile -File $backup -ConfigPath $configPath -InitializeRepository -DisposableRepositoryProbe 2>&1 | Out-String
if ($LASTEXITCODE -eq 0 -or $retryOutput -notmatch 'refusing reinitialization' -or
    (Get-FileHash -LiteralPath (Join-Path $repoPath 'config') -Algorithm SHA256).Hash -ne $before) {
    throw 'Repository reinitialization guard failed.'
}
Write-Output "PASS production Desktop mismatch refusal, local restic init/check, separate recovery unlock, and reinit refusal: $root"
