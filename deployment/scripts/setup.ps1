[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $ConfigPath,
    [switch] $PreflightOnly
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Production-ComposeValidation.ps1')
$script:rowadRun = Start-RowadScriptRun -Operation setup

function Assert-LocalPath([string] $path, [string] $label) {
    if (-not [IO.Path]::IsPathFullyQualified($path) -or $path -notmatch '^[A-Za-z]:\\' -or
        $path -match '(?i)(onedrive|dropbox|google drive|icloud)') {
        throw "$label must be an absolute, non-cloud Windows path."
    }
    $full = [IO.Path]::GetFullPath($path)
    $cursor = $full
    while ($cursor -and (Test-Path -LiteralPath $cursor)) {
        if ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw "$label contains a reparse point: $cursor"
        }
        $parent = Split-Path -Parent $cursor
        if (-not $parent -or $parent -eq $cursor) { break }
        $cursor = $parent
    }
    return $full.TrimEnd('\')
}
function Assert-File([string] $path) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "Required file missing: $path" }
    if ((Get-Item -LiteralPath $path).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw "Refusing a reparse point: $path"
    }
}
function Assert-ProtectedFile([string] $path) {
    Assert-File $path
    $allowed = @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
        'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators')
    foreach ($entry in (Get-Acl -LiteralPath $path).Access) {
        if ($entry.IdentityReference.Value -notin $allowed) {
            throw "Unexpected access to protected file: $path"
        }
    }
}
function Assert-Exit([string] $step) {
    if ($script:rowadRun) {
        Assert-RowadLastExit -Run $script:rowadRun -Step ($step -replace '[^A-Za-z0-9_.-]', '-') -ExitCode $LASTEXITCODE
    } elseif ($LASTEXITCODE -ne 0) { throw "$step failed with exit code $LASTEXITCODE" }
}
function Get-Sha([string] $path) {
    return (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
}
function Assert-Bundle([string] $root) {
    $linked = @(Get-ChildItem -LiteralPath $root -Directory -Recurse -Force |
        Where-Object { $_.Attributes -band [IO.FileAttributes]::ReparsePoint })
    if ($linked.Count -ne 0) { throw 'Bundle contains a linked directory.' }
    $manifestPath = Join-Path $root 'manifest.json'
    Assert-File $manifestPath
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable
    if ($manifest.manifestVersion -ne 2 -or $manifest.status -ne 'FINAL_PENDING_APPROVAL' -or
        $manifest.targetPlatform -ne 'linux/amd64' -or @($manifest.missingFinal).Count -ne 0 -or
        $manifest.businessDataIncluded -ne $false -or $manifest.productionSecretsIncluded -ne $false -or
        $manifest.dataBackup -ne $false) {
        throw 'Setup requires a complete, approved-for-installation final-format offline bundle.'
    }
    $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($item in $manifest.artifacts) {
        $relative = [string]$item.path
        if ($relative -match '(?i)(^|/)(secrets|uploads|backup-staging|production-dumps)(/|$)' -or
            $relative -match '(?i)\.(pem|key|pfx|dump|bak|psd|ai|indd)$' -or
            $relative -match '(?i)(^|/)\.env$') {
            throw "Sensitive or unrelated file in release: $relative"
        }
        if (-not $relative -or $relative.StartsWith('/') -or $relative.Contains('\') -or
            $relative -match '[:\x00-\x1f]' -or $relative -match '(^|/)(\.|\.\.)(/|$)' -or
            -not $seen.Add($relative)) { throw "Invalid bundle path: $relative" }
        $path = [IO.Path]::GetFullPath((Join-Path $root ($relative.Replace('/', '\'))))
        if (-not $path.StartsWith(($root.TrimEnd('\') + '\'), [StringComparison]::OrdinalIgnoreCase)) {
            throw "Bundle path escapes release root: $relative"
        }
        Assert-File $path
        if ((Get-Item -LiteralPath $path).Length -ne [long]$item.bytes -or
            (Get-Sha $path) -ne [string]$item.sha256) {
            throw "Bundle checksum/size mismatch: $relative"
        }
    }
    foreach ($required in $manifest.requiredInventory) {
        if (-not $seen.Contains([string]$required)) { throw "Missing required inventory: $required" }
    }
    foreach ($required in @('inventory/deployment/compose.yaml',
            'inventory/deployment/scripts/setup.ps1', 'inventory/deployment/scripts/common.ps1',
            'inventory/deployment/scripts/Production-ComposeValidation.ps1',
            'inventory/deployment/scripts/start.ps1',
            'inventory/deployment/scripts/backup.ps1', 'inventory/deployment/scripts/restore.ps1',
            'inventory/deployment/templates/production.env.example',
            'inventory/backend/src/main/resources/db/migration/V11__initial_seeds.sql',
            'runtime/manifest.json', 'runtime/backend/rowad-backend.jar',
            'runtime/backend/rowad-renderer.jar', 'runtime/web/index.html', 'images/app.tar',
            'images/web.tar', 'images/db.tar', 'images/maintenance.tar')) {
        if (-not $seen.Contains($required)) { throw "Final bundle lacks $required" }
    }
    $actual = @(Get-ChildItem -LiteralPath $root -File -Recurse | ForEach-Object {
        [IO.Path]::GetRelativePath($root, $_.FullName).Replace('\', '/')
    } | Where-Object { $_ -ne 'manifest.json' })
    if ($actual.Count -ne $seen.Count -or @($actual | Where-Object { -not $seen.Contains($_) }).Count) {
        throw 'Bundle contains unmanifested or missing files.'
    }
    foreach ($image in $manifest.images) {
        if ($image.service -notin @('app','web','db','maintenance') -or
            $image.platform -ne 'linux/amd64' -or
            $image.imageId -notmatch '^sha256:[a-f0-9]{64}$' -or
            $image.pinnedReference -notmatch '^[a-z0-9/-]+@sha256:[a-f0-9]{64}$' -or
            $image.archive -ne "images/$($image.service).tar" -or
            -not $seen.Contains([string]$image.archive)) { throw 'Invalid pinned image record.' }
        $archive = Join-Path $root ($image.archive.Replace('/', '\'))
        if ((Get-Sha $archive) -ne [string]$image.archiveSha256 -or
            (Get-Item -LiteralPath $archive).Length -ne [long]$image.archiveBytes) {
            throw "Image archive mismatch: $($image.service)"
        }
    }
    if (@($manifest.images).Count -ne 4 -or @($manifest.images.service | Select-Object -Unique).Count -ne 4) {
        throw 'Expected exactly four distinct production image archives.'
    }
    if ($manifest.ContainsKey('offlineImages')) {
        foreach ($helper in @('Packaging-Contract.ps1','Offline-Images.ps1')) {
            . (Join-Path $PSScriptRoot $helper)
        }
        Assert-RowadOfflineProof $manifest $root (Join-Path $root 'inventory/deployment/compose.yaml')
    }
    return $manifest
}
function Assert-Certificate([string] $serverRoot, [string] $caPath, [string] $ip) {
    $certFile = Join-Path $serverRoot 'fullchain.pem'
    $keyFile = Join-Path $serverRoot 'privkey.pem'
    Assert-File $certFile
    Assert-File $keyFile
    Assert-File $caPath
    $leaf = [Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPemFile($certFile, $keyFile)
    $ca = [Security.Cryptography.X509Certificates.X509Certificate2]::new($caPath)
    try {
        $now = [DateTime]::UtcNow
        if ($leaf.NotBefore.ToUniversalTime() -gt $now -or $leaf.NotAfter.ToUniversalTime() -le $now.AddDays(30) -or
            $ca.NotAfter.ToUniversalTime() -le $now.AddDays(30)) { throw 'TLS certificate is invalid or near expiry.' }
        $san = @($leaf.Extensions | Where-Object { $_.Oid.Value -eq '2.5.29.17' })
        if ($san.Count -ne 1 -or $san[0].Format($false) -notmatch [regex]::Escape($ip)) {
            throw 'Server certificate does not cover the reserved IP.'
        }
        $chain = [Security.Cryptography.X509Certificates.X509Chain]::new()
        try {
            $chain.ChainPolicy.TrustMode = [Security.Cryptography.X509Certificates.X509ChainTrustMode]::CustomRootTrust
            [void]$chain.ChainPolicy.CustomTrustStore.Add($ca)
            $chain.ChainPolicy.RevocationMode = [Security.Cryptography.X509Certificates.X509RevocationMode]::NoCheck
            if (-not $chain.Build($leaf)) { throw 'Server certificate is not signed by the configured local CA.' }
        } finally { $chain.Dispose() }
    } finally { $leaf.Dispose(); $ca.Dispose() }
}
function New-ProtectedText([string] $path, [string] $content) {
    if (Test-Path -LiteralPath $path) { throw "Refusing to overwrite protected output: $path" }
    $bytes = [Text.UTF8Encoding]::new($false).GetBytes($content)
    $stream = [IO.FileStream]::new($path, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
    try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) }
    finally { $stream.Dispose(); [Array]::Clear($bytes, 0, $bytes.Length) }
    $acl = Get-Acl -LiteralPath $path
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($rule in @($acl.Access)) { [void]$acl.RemoveAccessRuleAll($rule) }
    $user = [Security.Principal.WindowsIdentity]::GetCurrent().Name
    foreach ($name in @($user, 'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators') | Select-Object -Unique) {
        $rule = [Security.AccessControl.FileSystemAccessRule]::new($name, 'FullControl', 'Allow')
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $path -AclObject $acl
}
function Assert-ProtectedDirectory([string] $path) {
    if (-not (Test-Path -LiteralPath $path -PathType Container)) { throw "Protected directory missing: $path" }
    $allowed = @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
        'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators')
    foreach ($entry in (Get-Acl -LiteralPath $path).Access) {
        if ($entry.IdentityReference.Value -notin $allowed) {
            throw "Unexpected access to protected directory: $path"
        }
    }
}
function New-ProtectedDirectory([string] $path) {
    if (Test-Path -LiteralPath $path) { throw "Refusing to replace existing directory: $path" }
    [void](New-Item -ItemType Directory -Path $path)
    $acl = Get-Acl -LiteralPath $path
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($rule in @($acl.Access)) { [void]$acl.RemoveAccessRuleAll($rule) }
    $user = [Security.Principal.WindowsIdentity]::GetCurrent().Name
    foreach ($name in @($user, 'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators') | Select-Object -Unique) {
        $rule = [Security.AccessControl.FileSystemAccessRule]::new($name, 'FullControl',
            'ContainerInherit,ObjectInherit', 'None', 'Allow')
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $path -AclObject $acl
    Assert-ProtectedDirectory $path
}

try {
if ($PSVersionTable.PSVersion.Major -lt 7 -or -not [Environment]::Is64BitOperatingSystem -or
    [Runtime.InteropServices.RuntimeInformation]::OSArchitecture -ne [Runtime.InteropServices.Architecture]::X64) {
    throw 'Windows x64 and PowerShell 7 are required.'
}
$configFull = Assert-LocalPath $ConfigPath 'ConfigPath'
Assert-ProtectedFile $configFull
$config = Get-Content -LiteralPath $configFull -Raw | ConvertFrom-Json -AsHashtable
$allowedKeys = @('bundlePath','approvedManifestSha256','hostDataRoot','desktopBackupRoot','reservedIp','httpsPort',
    'caCertificatePath','managerUsername','managerDisplayName','minimumFreeGiB')
foreach ($key in $config.Keys) { if ($key -notin $allowedKeys) { throw "Unknown setup config field: $key" } }
foreach ($key in $allowedKeys) { if (-not $config.ContainsKey($key) -or $null -eq $config[$key] -or
        [string]::IsNullOrWhiteSpace([string]$config[$key])) { throw "Missing setup config field: $key" } }
if ($config.reservedIp -ne '192.168.1.3' -or [int]$config.httpsPort -ne 443 -or
    $config.approvedManifestSha256 -notmatch '^[A-Fa-f0-9]{64}$' -or
    [double]$config.minimumFreeGiB -lt 245 -or [double]$config.minimumFreeGiB -gt 1000 -or
    $config.managerUsername -notmatch '^[A-Za-z0-9][A-Za-z0-9._@-]{1,62}[A-Za-z0-9]$' -or
    [string]$config.managerDisplayName -match 'REPLACE_WITH|[\r\n]' -or
    ([string]$config.managerDisplayName).Length -gt 200 -or
    [string]$config.managerUsername -match 'REPLACE_WITH') { throw 'Invalid or unapproved setup values.' }
# Match UsernameNormalizer's email validation before installation mutates storage.
$managerAt = ([string]$config.managerUsername).IndexOf('@')
if ($managerAt -ge 0 -and ($managerAt -ne ([string]$config.managerUsername).LastIndexOf('@') -or
    ([string]$config.managerUsername)[$managerAt - 1] -eq '.' -or
    ([string]$config.managerUsername)[$managerAt + 1] -eq '.' -or
    ([string]$config.managerUsername).Contains('..') -or
    -not ([string]$config.managerUsername).Substring($managerAt + 1).Contains('.'))) {
    throw 'Invalid manager email username.'
}
$bundle = Assert-LocalPath ([string]$config.bundlePath) 'bundlePath'
$hostRoot = Assert-LocalPath ([string]$config.hostDataRoot) 'hostDataRoot'
$backupRoot = Assert-LocalPath ([string]$config.desktopBackupRoot) 'desktopBackupRoot'
$caPath = Assert-LocalPath ([string]$config.caCertificatePath) 'caCertificatePath'
if ($hostRoot -ne 'C:\RowadData' -or $backupRoot -notmatch '(?i)^[A-Z]:\\Users\\[^\\]+\\Desktop\\[^\\]+$' -or
    $bundle.StartsWith($hostRoot + '\', [StringComparison]::OrdinalIgnoreCase) -or
    $backupRoot.StartsWith($hostRoot + '\', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Host data, bundle and separate local Desktop backup paths violate the approved layout.'
}
if ([IO.Path]::GetPathRoot($hostRoot) -ne [IO.Path]::GetPathRoot($backupRoot) -or
    [IO.Path]::GetPathRoot($hostRoot) -ne [IO.Path]::GetPathRoot($bundle)) {
    throw 'The approved seven-day storage budget assumes data, release and Desktop backups share one measured disk.'
}
if (-not (Test-Path -LiteralPath $bundle -PathType Container)) { throw 'Offline bundle is missing.' }
$manifest = Assert-Bundle $bundle
$manifestPath = Join-Path $bundle 'manifest.json'
$manifestSha = Get-Sha $manifestPath
if ($manifestSha -ne ([string]$config.approvedManifestSha256).ToLowerInvariant()) {
    throw 'Release manifest differs from the independently approved SHA-256.'
}
$bundleSetup = [IO.Path]::GetFullPath((Join-Path $bundle 'inventory\deployment\scripts\setup.ps1'))
if (-not [IO.Path]::GetFullPath($PSCommandPath).Equals($bundleSetup,
        [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Run setup from the independently verified offline bundle copy.'
}
$runtimeManifest = Get-Content -LiteralPath (Join-Path $bundle 'runtime\manifest.json') -Raw |
    ConvertFrom-Json -AsHashtable
$expectedVersion = [string]$runtimeManifest.schema.latestVersion
if ($expectedVersion -notmatch '^[0-9]+([._][0-9]+)*$' -or
    @($runtimeManifest.schema.migrations).Count -lt 1) {
    throw 'Release manifest has no reviewed migration/seed version.'
}
$desktop = [Environment]::GetFolderPath('DesktopDirectory')
if ([string]::IsNullOrWhiteSpace($desktop) -or $desktop -match '(?i)(onedrive|dropbox|google drive|icloud)' -or
    -not $backupRoot.StartsWith(([IO.Path]::GetFullPath($desktop).TrimEnd('\') + '\'),
        [StringComparison]::OrdinalIgnoreCase)) {
    throw 'The Windows Desktop is cloud-synced or the backup root is not on the actual local Desktop.'
}
$appEnv = Join-Path $hostRoot 'secrets\app.env'
$adminPasswordFile = Join-Path $hostRoot 'secrets\postgres-admin-password.txt'
$backupDbPasswordFile = Join-Path $hostRoot 'secrets\backup-db-password.txt'
$serverRoot = Join-Path $hostRoot 'secrets\tls-server'
foreach ($protected in @($hostRoot, (Join-Path $hostRoot 'config'),
        (Join-Path $hostRoot 'secrets'), $serverRoot)) { Assert-ProtectedDirectory $protected }
foreach ($file in @($appEnv, $adminPasswordFile, $backupDbPasswordFile,
        (Join-Path $hostRoot 'config\upload-policy.properties'),
        (Join-Path $hostRoot 'config\approved-logos.txt'))) { Assert-ProtectedFile $file }
if ($caPath -ne (Join-Path $hostRoot 'config\pki-public\rowad-local-ca.crt')) {
    throw 'CA certificate path must be the approved protected host location.'
}
$envText = Get-Content -LiteralPath $appEnv -Raw
foreach ($name in @('ROWAD_DB_MIGRATION_PASSWORD','ROWAD_DB_RUNTIME_PASSWORD','ROWAD_MAINTENANCE_CONTROL_TOKEN')) {
    if ($envText -notmatch "(?m)^$name=[A-Fa-f0-9]{96}$") { throw "Protected app.env lacks a provisioned $name" }
}
if ((Get-Content -LiteralPath $adminPasswordFile -Raw).Trim() -notmatch '^[A-Fa-f0-9]{96}$') {
    throw 'Protected PostgreSQL admin password was not provisioned as expected.'
}
if ((Get-Content -LiteralPath $backupDbPasswordFile -Raw).Trim() -notmatch '^[A-Fa-f0-9]{96}$') {
    throw 'Protected backup database password was not provisioned as expected.'
}
Assert-Certificate $serverRoot $caPath ([string]$config.reservedIp)
$address = @(Get-NetIPAddress -IPAddress $config.reservedIp -AddressFamily IPv4 -ErrorAction Stop)
if ($address.Count -ne 1 -or $address[0].PrefixLength -ne 24 -or
    (Get-NetConnectionProfile -InterfaceIndex $address[0].InterfaceIndex).NetworkCategory -ne 'Private') {
    throw 'The reserved 192.168.1.3/24 address is not on one Private LAN interface.'
}
if ($backupRoot -match '(?i)onedrive' -or (Test-Path -LiteralPath $backupRoot -PathType Leaf)) {
    throw 'Desktop backup root is not a local directory.'
}
$hostDirectories = @('uploads','uploads\multipart-temp','reports-temp','config','secrets',
    'secrets\tls-server','secrets\bootstrap','logs','status','runs','backup-staging',
    'backup-commands')
foreach ($sub in $hostDirectories) {
    $path = Join-Path $hostRoot $sub
    if (Test-Path -LiteralPath $path) { Assert-ProtectedDirectory $path }
}
if (Test-Path -LiteralPath $backupRoot) { Assert-ProtectedDirectory $backupRoot }
$drive = [IO.DriveInfo]::new([IO.Path]::GetPathRoot($hostRoot))
if (-not $drive.IsReady -or $drive.DriveType -ne [IO.DriveType]::Fixed -or
    $drive.AvailableFreeSpace -lt ([double]$config.minimumFreeGiB * 1GB)) {
    throw 'The approved local data drive lacks the configured free-space reserve.'
}
& docker info --format '{{.OSType}}/{{.Architecture}}' | ForEach-Object {
    if ($_ -notin @('linux/x86_64','linux/amd64')) { throw 'Docker engine must run Linux amd64 containers.' }
}
Assert-Exit 'Docker engine validation'
& docker compose version --short | Out-Null
Assert-Exit 'Docker Compose validation'
$markerPath = Join-Path $hostRoot 'config\installation.json'
$volumeExisting = @(& docker volume ls --filter 'name=^rowad_pgdata$' --format '{{.Name}}' |
    Where-Object { $_ -eq 'rowad_pgdata' })
Assert-Exit 'inspect production volume'
if ($volumeExisting.Count -gt 1) { throw 'Ambiguous production volume state.' }
foreach ($name in @('rowad_application','rowad_database')) {
    $network = @(& docker network ls --filter "name=^$name$" --format '{{.Name}}')
    Assert-Exit "inspect $name network"
    if ($network.Count -gt 0 -and -not (Test-Path -LiteralPath $markerPath)) {
        throw "Existing $name network without an installation record requires manual review."
    }
}
if (Test-Path -LiteralPath $markerPath) {
    Assert-ProtectedFile $markerPath
    $existing = Get-Content -LiteralPath $markerPath -Raw | ConvertFrom-Json -AsHashtable
    if ($existing.releaseManifestSha256 -ne $manifestSha -or
        $existing.reservedIp -ne $config.reservedIp -or
        $existing.hostDataRoot -ne $hostRoot -or
        $existing.schemaVersion -ne $expectedVersion -or $volumeExisting.Count -ne 1) {
        throw 'Existing installation differs from this release; use the explicit upgrade path.'
    }
    $existingDb = (& docker ps --filter 'name=^/rowad-db-1$' --filter 'status=running' --format '{{.ID}}' | Out-String).Trim()
    Assert-Exit 'inspect existing database container'
    if ($existingDb -notmatch '^[a-f0-9]{12,64}$') {
        throw 'Existing database is not running; verify it through the explicit recovery or upgrade path.'
    }
    $liveVersion = (& docker exec $existingDb psql -X -U postgres -d rowad -Atqc `
        'SELECT version FROM flyway_schema_history WHERE success=true ORDER BY installed_rank DESC LIMIT 1' | Out-String).Trim()
    Assert-Exit 'verify existing database schema'
    if ($liveVersion -ne $expectedVersion) {
        throw 'Existing database schema differs from this release; use the explicit upgrade path.'
    }
    $backupRole = (& docker exec $existingDb psql -X -U postgres -d rowad -Atqc `
        "SELECT count(*) FROM pg_roles WHERE rolname='rowad_backup' AND rolcanlogin AND NOT rolsuper" | Out-String).Trim()
    Assert-Exit 'verify existing backup role'
    if ($backupRole -ne '1') { throw 'Existing installation lacks the protected read-only backup role; manual review required.' }
    $failedMigrations = (& docker exec $existingDb psql -X -U postgres -d rowad -Atqc `
        'SELECT count(*) FROM flyway_schema_history WHERE success=false' | Out-String).Trim()
    Assert-Exit 'verify existing migration history'
    if ($failedMigrations -ne '0') { throw 'Existing database contains a failed migration; manual review required.' }
    Write-Output 'Existing matching installation verified; no data, credentials or containers changed.'
    Write-RowadRunState -Run $script:rowadRun -State VERIFIED -Step existing-installation
    exit 0
}
if ($volumeExisting.Count -ne 0) {
    throw 'Production volume already exists without a matching installation record; inspect it manually. No data was changed.'
}
if ((Test-Path -LiteralPath $hostRoot) -and
    @(Get-ChildItem -LiteralPath $hostRoot -Force -Recurse -File -ErrorAction Stop |
        Where-Object { $_.FullName -match '(?i)\\(uploads|reports-temp|status)\\' -and
            -not ($_.DirectoryName -eq (Join-Path $hostRoot 'status') -and
                $_.Name -match '^(setup|start|backup|backup-repository-init|backup-barrier-probe)-last-run\.json$') }).Count -gt 0) {
    throw 'Existing business/status files require explicit installation or upgrade review.'
}
if ((Test-Path -LiteralPath (Join-Path $hostRoot 'secrets\manager-initial.txt')) -or
    (Test-Path -LiteralPath (Join-Path $hostRoot 'secrets\bootstrap\manager-bootstrap-credential.txt'))) {
    throw 'Existing manager bootstrap material requires manual review.'
}
if ($PreflightOnly) {
    Write-RowadRunState -Run $script:rowadRun -State PREFLIGHT_SUCCEEDED -Step preflight
    Write-Output "PREFLIGHT PASS $($manifest.releaseId); no installation state changed."
    exit 0
}

foreach ($sub in $hostDirectories) {
    $path = Join-Path $hostRoot $sub
    if (-not (Test-Path -LiteralPath $path)) { New-ProtectedDirectory $path }
}
if (-not (Test-Path -LiteralPath $backupRoot)) {
    New-ProtectedDirectory $backupRoot
}
$deployRoot = Join-Path $hostRoot 'config\release'
if (Test-Path -LiteralPath $deployRoot) { throw 'Existing local deployment configuration requires manual review.' }
New-ProtectedDirectory $deployRoot
Copy-Item -LiteralPath (Join-Path $bundle 'inventory\deployment\compose.yaml') -Destination (Join-Path $deployRoot 'compose.yaml')
Copy-Item -LiteralPath $manifestPath -Destination (Join-Path $deployRoot 'manifest.json')
$imageByService = @{}
foreach ($image in $manifest.images) { $imageByService[$image.service] = $image }
$slash = { param([string]$path) $path.Replace('\','/') }
$composeEnv = @(
    'ROWAD_HOST_IP=192.168.1.3', 'ROWAD_HTTPS_PORT=443',
    "ROWAD_APP_REPOSITORY=$(($imageByService.app.pinnedReference -split '@')[0])", "ROWAD_APP_DIGEST=$(($imageByService.app.pinnedReference -split '@sha256:')[1])",
    "ROWAD_WEB_REPOSITORY=$(($imageByService.web.pinnedReference -split '@')[0])", "ROWAD_WEB_DIGEST=$(($imageByService.web.pinnedReference -split '@sha256:')[1])",
    "ROWAD_HOST_UPLOAD_ROOT=$(& $slash (Join-Path $hostRoot 'uploads'))",
    "ROWAD_HOST_REPORT_TEMP_ROOT=$(& $slash (Join-Path $hostRoot 'reports-temp'))",
    "ROWAD_CONFIG_ROOT=$(& $slash (Join-Path $hostRoot 'config'))",
    "ROWAD_SECRET_ROOT=$(& $slash (Join-Path $hostRoot 'secrets'))",
    "ROWAD_HOST_LOG_ROOT=$(& $slash (Join-Path $hostRoot 'logs'))",
    "ROWAD_HOST_STATUS_ROOT=$(& $slash (Join-Path $hostRoot 'status'))",
    "ROWAD_HOST_BACKUP_COMMAND_ROOT=$(& $slash (Join-Path $hostRoot 'backup-commands'))",
    "ROWAD_APP_ENV_FILE=$(& $slash $appEnv)"
) -join "`n"
New-ProtectedText (Join-Path $deployRoot 'production.env') ($composeEnv + "`n")
$compose = Join-Path $deployRoot 'compose.yaml'
$composeEnvPath = Join-Path $deployRoot 'production.env'
$privateCompose = Invoke-RowadPrivateComposeProcess 'docker' @('compose','--env-file',$composeEnvPath,'-f',$compose,'config','--no-env-resolution','--quiet')
if ($privateCompose.exitCode -ne 0) { throw 'Production Compose configuration was rejected; private diagnostics were suppressed.' }
$privateCompose = $null
foreach ($image in $manifest.images) {
    & docker image load --input (Join-Path $bundle ($image.archive.Replace('/', '\'))) | Out-Null
    Assert-Exit "import $($image.service) image"
    $loaded = @(& docker image inspect $image.pinnedReference | ConvertFrom-Json)
    Assert-Exit "inspect imported $($image.service) image"
    if ($loaded.Count -ne 1 -or $loaded[0].Id -ne $image.imageId -or
        $loaded[0].Os -ne 'linux' -or $loaded[0].Architecture -ne 'amd64') {
        throw "Imported image does not match the manifest: $($image.service)"
    }
}
& docker volume create --name rowad_pgdata | Out-Null
Assert-Exit 'create external production volume'
& docker compose --env-file $composeEnvPath -f $compose up -d --wait db
Assert-Exit 'start first-run PostgreSQL'
$dbId = (& docker compose --env-file $composeEnvPath -f $compose ps -q db | Out-String).Trim()
Assert-Exit 'find PostgreSQL container'
if ($dbId -notmatch '^[a-f0-9]{12,64}$') { throw 'Could not identify the production DB container.' }
$state = (& docker exec $dbId psql -X -U postgres -d postgres -Atqc "SELECT count(*) FROM pg_roles WHERE rolname IN ('rowad_migrator','rowad_runtime','rowad_backup')" | Out-String).Trim()
Assert-Exit 'check database roles'
if ($state -ne '0') { throw 'Database already has Rowad roles; manual first-run review required.' }
$dbState = (& docker exec $dbId psql -X -U postgres -d postgres -Atqc "SELECT count(*) FROM pg_database WHERE datname='rowad'" | Out-String).Trim()
Assert-Exit 'check application database'
if ($dbState -ne '0') { throw 'Application database already exists; manual first-run review required.' }
$migrationPassword = [regex]::Match($envText, '(?m)^ROWAD_DB_MIGRATION_PASSWORD=([^\r\n]+)$').Groups[1].Value.Replace("'", "''")
$runtimePassword = [regex]::Match($envText, '(?m)^ROWAD_DB_RUNTIME_PASSWORD=([^\r\n]+)$').Groups[1].Value.Replace("'", "''")
$backupPassword = (Get-Content -LiteralPath $backupDbPasswordFile -Raw).Trim().Replace("'", "''")
$sql = @(
    "CREATE ROLE rowad_migrator LOGIN PASSWORD '$migrationPassword';",
    "CREATE ROLE rowad_runtime LOGIN PASSWORD '$runtimePassword';",
    "CREATE ROLE rowad_backup LOGIN PASSWORD '$backupPassword';",
    'GRANT pg_read_all_data TO rowad_backup;',
    'CREATE DATABASE rowad OWNER rowad_migrator;',
    'REVOKE ALL ON DATABASE rowad FROM PUBLIC;',
    'GRANT CONNECT ON DATABASE rowad TO rowad_runtime;',
    'GRANT CONNECT ON DATABASE rowad TO rowad_backup;',
    '\connect rowad',
    'GRANT USAGE ON SCHEMA public TO rowad_runtime;'
) -join "`n"
$sql | & docker exec -i $dbId psql -X -v ON_ERROR_STOP=1 -U postgres -d postgres | Out-Null
Assert-Exit 'initialize database roles'
$sql = $null
$migrationPassword = $null
$runtimePassword = $null
$backupPassword = $null
$envText = $null
& docker compose --env-file $composeEnvPath -f $compose up -d --wait app
Assert-Exit 'apply migrations and start application'
$migrationState = (& docker exec $dbId psql -X -U postgres -d rowad -Atqc `
    'SELECT version FROM flyway_schema_history WHERE success=true ORDER BY installed_rank DESC LIMIT 1' | Out-String).Trim()
Assert-Exit 'verify migrations'
if ($migrationState -ne $expectedVersion) { throw "Unexpected migration level $migrationState; expected $expectedVersion" }
$failed = (& docker exec $dbId psql -X -U postgres -d rowad -Atqc `
    'SELECT count(*) FROM flyway_schema_history WHERE success=false' | Out-String).Trim()
Assert-Exit 'verify migration success'
if ($failed -ne '0') { throw 'Failed migration detected; do not continue setup.' }
$bootstrapPassword = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(36))
$secretRoot = Join-Path $hostRoot 'secrets'
$bootstrapRoot = Join-Path $secretRoot 'bootstrap'
$credential = Join-Path $bootstrapRoot 'manager-bootstrap-credential.txt'
$initial = Join-Path $secretRoot 'manager-initial.txt'
New-ProtectedText $credential ($bootstrapPassword + "`n")
New-ProtectedText $initial ("Manager username: $($config.managerUsername)`nTemporary password: $bootstrapPassword`nChange within 24 hours.`n")
$bootstrapPassword = $null
$bootstrapMount = "$($bootstrapRoot.Replace('\','/')):/run/rowad-bootstrap"
& docker compose --env-file $composeEnvPath -f $compose run --rm --no-deps `
    -e ROWAD_SECRETS_DIR=/run/rowad-bootstrap -e ROWAD_DB_URL=jdbc:postgresql://db:5432/rowad `
    -e ROWAD_DB_RUNTIME_USER=rowad_runtime -v $bootstrapMount app bootstrap-manager `
    "--username=$($config.managerUsername)" "--display-name=$($config.managerDisplayName)" `
    '--credential-file=/run/rowad-bootstrap/manager-bootstrap-credential.txt' | Out-Null
Assert-Exit 'bootstrap first manager'
if (Test-Path -LiteralPath $credential) { throw 'Bootstrap credential was not consumed; inspect the protected file.' }
& docker compose --env-file $composeEnvPath -f $compose up -d --wait web
Assert-Exit 'start HTTPS web service'
$record = [ordered]@{
    releaseId = $manifest.releaseId
    releaseManifestSha256 = $manifestSha
    reservedIp = $config.reservedIp
    hostDataRoot = $hostRoot
    schemaVersion = $migrationState
    installedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
}
New-ProtectedText $markerPath (($record | ConvertTo-Json -Depth 4) + "`n")
Write-RowadRunState -Run $script:rowadRun -State SUCCEEDED -Step installation-complete
Write-Output "SETUP COMPLETE: https://$($config.reservedIp)/"
Write-Output "Protected one-time manager output: $initial"
} catch {
    if ($script:rowadRun -and -not $script:rowadRun.Failed -and -not $script:rowadRun.Completed) {
        try { Write-RowadRunState -Run $script:rowadRun -State FAILED -Step setup-exception -ExitCode 1 }
        catch { Write-Warning 'Could not write protected setup failure status; inspect host permissions.' }
    }
    throw
}
