param()

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
$root = 'C:\RowadData'
$null = Assert-RowadUnsyncedLocalPath -Path $root -Label 'Live host data'
if (-not (Test-Path -LiteralPath $root -PathType Container)) { throw 'Protected C:\RowadData root is missing.' }
Assert-RowadProtectedDirectory $root
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$requiredIdentities = @('NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators', $identity.Name)

function Assert-RestrictedAcl([string] $path) {
    $cursor = $path
    while ($cursor) {
        if ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw 'Host provisioning cannot traverse a reparse point.'
        }
        $parent = Split-Path -Parent $cursor
        if (-not $parent -or $parent -eq $cursor) { break }
        $cursor = $parent
    }
    $acl = Get-Acl -LiteralPath $path
    $observed = @($acl.Access | ForEach-Object { $_.IdentityReference.Value })
    foreach ($name in $observed) {
        if ($name -notin $requiredIdentities) { throw "Unexpected ACL identity on $path : $name" }
    }
    foreach ($name in $requiredIdentities) {
        if ($name -notin $observed) { throw "Required ACL identity missing on $path : $name" }
    }
}

foreach ($name in @('uploads', 'uploads\final', 'uploads\staging', 'reports-temp', 'config', 'secrets', 'logs', 'status', 'status\access-gate', 'runs', 'backup-staging', 'backup-commands')) {
    $path = Join-Path $root $name
    if (-not (Test-Path -LiteralPath $path)) { New-RowadProtectedDirectory $path }
    Assert-RestrictedAcl $path
}
$multipart = Join-Path $root 'uploads\multipart-temp'
if (-not (Test-Path -LiteralPath $multipart)) { New-RowadProtectedDirectory $multipart }
Assert-RestrictedAcl $multipart

function New-RandomSecret() {
    return [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
}
function New-ProtectedFile([string] $path, [string] $value) {
    if (Test-Path -LiteralPath $path) { throw "Refusing to overwrite host file: $path" }
    $stream = [IO.FileStream]::new($path, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
    try {
        $bytes = [Text.UTF8Encoding]::new($false).GetBytes($value + "`n")
        $stream.Write($bytes, 0, $bytes.Length)
        $stream.Flush($true)
    } finally { $stream.Dispose() }
}

$secretRoot = Join-Path $root 'secrets'
$configRoot = Join-Path $root 'config'
$appEnv = Join-Path $secretRoot 'app.env'
$adminPassword = Join-Path $secretRoot 'postgres-admin-password.txt'
$backupDbPassword = Join-Path $secretRoot 'backup-db-password.txt'
$backupRepositoryPassword = Join-Path $secretRoot 'backup-repository-password.txt'
$policy = Join-Path $configRoot 'upload-policy.properties'
$logos = Join-Path $configRoot 'approved-logos.txt'
foreach ($path in @($appEnv, $adminPassword, $backupDbPassword, $backupRepositoryPassword, $policy, $logos)) {
    if (Test-Path -LiteralPath $path) { throw "Provisioning requires a clean target; existing file was not changed: $path" }
}

$migration = New-RandomSecret
$runtime = New-RandomSecret
$admin = New-RandomSecret
$backupDb = New-RandomSecret
$backupRepository = New-RandomSecret
$maintenance = New-RandomSecret
if (@($migration, $runtime, $admin, $backupDb, $backupRepository, $maintenance | Select-Object -Unique).Count -ne 6) {
    throw 'Credential generation did not produce unique values.'
}

New-ProtectedFile $appEnv "ROWAD_DB_MIGRATION_PASSWORD=$migration`nROWAD_DB_RUNTIME_PASSWORD=$runtime`nROWAD_MAINTENANCE_CONTROL_TOKEN=$maintenance"
New-ProtectedFile $adminPassword $admin
New-ProtectedFile $backupDbPassword $backupDb
New-ProtectedFile $backupRepositoryPassword $backupRepository
$sourcePolicy = Join-Path $PSScriptRoot '..\..\backend\src\main\resources\upload-policy.properties'
$sourceLogos = Join-Path $PSScriptRoot '..\templates\approved-logos.example.txt'
New-ProtectedFile $policy ([IO.File]::ReadAllText([IO.Path]::GetFullPath($sourcePolicy)).TrimEnd())
New-ProtectedFile $logos ([IO.File]::ReadAllText([IO.Path]::GetFullPath($sourceLogos)).TrimEnd())

Write-Output 'Created protected app/admin/backup credentials and host config files. Values were not printed.'
Write-Output 'Database roles, backup job, dedicated hosting account and TLS material require separate provisioning.'
