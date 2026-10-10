[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$sourceSetup = Join-Path $repo 'deployment/scripts/setup.ps1'
$testRoot = Join-Path 'C:\RowadBuildCache\disposable' ('19-02-setup-' + [guid]::NewGuid().ToString('N'))
$bundle = Join-Path $testRoot 'bundle'
$setup = Join-Path $bundle 'inventory\deployment\scripts\setup.ps1'
[void](New-Item -ItemType Directory -Path $bundle -Force)

function Add-Artifact([string] $relative) {
    $path = Join-Path $bundle ($relative.Replace('/', '\'))
    [void](New-Item -ItemType Directory -Path (Split-Path -Parent $path) -Force)
    [IO.File]::WriteAllText($path, "fixture $relative`n")
    return [ordered]@{
        path = $relative
        bytes = (Get-Item -LiteralPath $path).Length
        sha256 = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
    }
}
$required = @('inventory/deployment/compose.yaml',
    'inventory/deployment/scripts/setup.ps1', 'inventory/deployment/scripts/common.ps1',
    'inventory/deployment/scripts/start.ps1',
    'inventory/deployment/scripts/backup.ps1', 'inventory/deployment/scripts/restore.ps1',
    'inventory/deployment/templates/production.env.example',
    'inventory/backend/src/main/resources/db/migration/V11__initial_seeds.sql',
    'runtime/manifest.json','runtime/backend/rowad-backend.jar',
    'runtime/backend/rowad-renderer.jar','runtime/web/index.html',
    'images/app.tar','images/web.tar','images/db.tar','images/maintenance.tar')
$artifacts = @($required | ForEach-Object { Add-Artifact $_ })
Copy-Item -LiteralPath $sourceSetup -Destination $setup -Force
$fixtureCommon = Join-Path $bundle 'inventory\deployment\scripts\common.ps1'
Copy-Item -LiteralPath (Join-Path $repo 'deployment\scripts\common.ps1') -Destination $fixtureCommon -Force
$setupArtifact = @($artifacts | Where-Object { $_.path -eq 'inventory/deployment/scripts/setup.ps1' })[0]
$setupArtifact.bytes = (Get-Item -LiteralPath $setup).Length
$setupArtifact.sha256 = (Get-FileHash -LiteralPath $setup -Algorithm SHA256).Hash.ToLowerInvariant()
$commonArtifact = @($artifacts | Where-Object { $_.path -eq 'inventory/deployment/scripts/common.ps1' })[0]
$commonArtifact.bytes = (Get-Item -LiteralPath $fixtureCommon).Length
$commonArtifact.sha256 = (Get-FileHash -LiteralPath $fixtureCommon -Algorithm SHA256).Hash.ToLowerInvariant()
$runtimeManifestPath = Join-Path $bundle 'runtime\manifest.json'
[IO.File]::WriteAllText($runtimeManifestPath,
    '{"schema":{"latestVersion":"21","migrations":[{"version":"21"}]}}')
$runtimeArtifact = @($artifacts | Where-Object { $_.path -eq 'runtime/manifest.json' })[0]
$runtimeArtifact.bytes = (Get-Item -LiteralPath $runtimeManifestPath).Length
$runtimeArtifact.sha256 = (Get-FileHash -LiteralPath $runtimeManifestPath -Algorithm SHA256).Hash.ToLowerInvariant()
$images = @('app','web','db','maintenance' | ForEach-Object {
    $service = $_
    $artifact = @($artifacts | Where-Object { $_.path -eq "images/$service.tar" })[0]
    $repository = if ($service -eq 'db') { 'postgres' } else { "rowad/$service" }
    [ordered]@{
        service = $service
        platform = 'linux/amd64'
        imageId = 'sha256:' + ('a' * 64)
        pinnedReference = "$repository@sha256:" + ('a' * 64)
        archive = $artifact.path
        archiveBytes = $artifact.bytes
        archiveSha256 = $artifact.sha256
    }
})
$manifest = [ordered]@{
    manifestVersion = 2
    releaseId = 'test-final'
    status = 'FINAL_PENDING_APPROVAL'
    targetPlatform = 'linux/amd64'
    missingFinal = @()
    businessDataIncluded = $false
    productionSecretsIncluded = $false
    dataBackup = $false
    images = $images
    requiredInventory = $required
    artifacts = $artifacts
}
$manifestPath = Join-Path $bundle 'manifest.json'
[IO.File]::WriteAllText($manifestPath, ($manifest | ConvertTo-Json -Depth 20))
$config = [ordered]@{
    bundlePath = $bundle
    approvedManifestSha256 = (Get-FileHash -LiteralPath $manifestPath -Algorithm SHA256).Hash.ToLowerInvariant()
    hostDataRoot = 'C:\RowadData'
    desktopBackupRoot = Join-Path ([Environment]::GetFolderPath('DesktopDirectory')) 'نسخ_رواد_الاحتياطية'
    reservedIp = '192.168.1.3'
    httpsPort = 443
    caCertificatePath = 'C:\RowadData\config\pki-public\rowad-local-ca.crt'
    managerUsername = 'systemadmin@rowad.com'
    managerDisplayName = 'مدير تجريبي'
    minimumFreeGiB = 245
}
$configPath = Join-Path $testRoot 'setup.json'
[IO.File]::WriteAllText($configPath, ($config | ConvertTo-Json -Depth 5))
$acl = Get-Acl -LiteralPath $configPath
$acl.SetAccessRuleProtection($true, $false)
foreach ($rule in @($acl.Access)) { [void]$acl.RemoveAccessRuleAll($rule) }
foreach ($name in @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
        'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators') | Select-Object -Unique) {
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($name, 'FullControl', 'Allow'))
}
Set-Acl -LiteralPath $configPath -AclObject $acl
$beforeVolume = @(docker volume ls --filter 'name=^rowad_pgdata$' --format '{{.Name}}')
if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect Docker volume state before test.' }

$unknown = [ordered]@{}
foreach ($key in $config.Keys) { $unknown[$key] = $config[$key] }
$unknown['unexpectedField'] = 'reject'
[IO.File]::WriteAllText($configPath, ($unknown | ConvertTo-Json -Depth 5))
$output = & pwsh -NoProfile -File $setup -ConfigPath $configPath -PreflightOnly 2>&1 | Out-String
if ($LASTEXITCODE -eq 0 -or $output -notmatch 'Unknown setup config field') {
    throw 'Unknown configuration field did not fail before changes.'
}
[IO.File]::WriteAllText($configPath, ($config | ConvertTo-Json -Depth 5))
$wrongApproval = [ordered]@{}
foreach ($key in $config.Keys) { $wrongApproval[$key] = $config[$key] }
$wrongApproval['approvedManifestSha256'] = '0' * 64
[IO.File]::WriteAllText($configPath, ($wrongApproval | ConvertTo-Json -Depth 5))
$output = & pwsh -NoProfile -File $setup -ConfigPath $configPath -PreflightOnly 2>&1 | Out-String
if ($LASTEXITCODE -eq 0 -or $output -notmatch 'independently approved SHA-256') {
    throw 'Substituted manifest did not fail before changes.'
}
[IO.File]::WriteAllText($configPath, ($config | ConvertTo-Json -Depth 5))
$manifest.status = 'DEVELOPMENT_ONLY_NOT_APPROVED'
[IO.File]::WriteAllText($manifestPath, ($manifest | ConvertTo-Json -Depth 20))
$config.approvedManifestSha256 = (Get-FileHash -LiteralPath $manifestPath -Algorithm SHA256).Hash.ToLowerInvariant()
[IO.File]::WriteAllText($configPath, ($config | ConvertTo-Json -Depth 5))
$output = & pwsh -NoProfile -File $setup -ConfigPath $configPath -PreflightOnly 2>&1 | Out-String
if ($LASTEXITCODE -eq 0 -or $output -notmatch 'approved-for-installation final-format') {
    throw 'Development bundle was accepted for production setup.'
}
$manifest.status = 'FINAL_PENDING_APPROVAL'
[IO.File]::WriteAllText($manifestPath, ($manifest | ConvertTo-Json -Depth 20))
$config.approvedManifestSha256 = (Get-FileHash -LiteralPath $manifestPath -Algorithm SHA256).Hash.ToLowerInvariant()
[IO.File]::WriteAllText($configPath, ($config | ConvertTo-Json -Depth 5))
$actualDesktop = [Environment]::GetFolderPath('DesktopDirectory')
if ($actualDesktop -match '(?i)onedrive') {
    $output = & pwsh -NoProfile -File $setup -ConfigPath $configPath -PreflightOnly 2>&1 | Out-String
    if ($LASTEXITCODE -eq 0 -or $output -notmatch 'Desktop is cloud-synced') {
        throw 'Cloud-redirected Desktop was not rejected after valid bundle verification.'
    }
}
$tampered = Join-Path $bundle 'images\app.tar'
$badRepository = [ordered]@{}
foreach ($key in $config.Keys) { $badRepository[$key] = $config[$key] }
$badRepository.desktopBackupRoot = Join-Path $actualDesktop 'RowadBackups'
[IO.File]::WriteAllText($configPath, ($badRepository | ConvertTo-Json -Depth 5))
$output = & pwsh -NoProfile -File $setup -ConfigPath $configPath -PreflightOnly 2>&1 | Out-String
if ($LASTEXITCODE -eq 0 -or $output -notmatch 'exact نسخ_رواد_الاحتياطية') {
    throw 'Competing backup directory name passed setup preflight.'
}
[IO.File]::WriteAllText($configPath, ($config | ConvertTo-Json -Depth 5))
[IO.File]::AppendAllText($tampered, 'tampered')
$output = & pwsh -NoProfile -File $setup -ConfigPath $configPath -PreflightOnly 2>&1 | Out-String
if ($LASTEXITCODE -eq 0 -or $output -notmatch 'checksum/size mismatch') {
    throw 'Tampered archive did not fail before changes.'
}
$afterVolume = @(docker volume ls --filter 'name=^rowad_pgdata$' --format '{{.Name}}')
if ($LASTEXITCODE -ne 0 -or ($beforeVolume -join '|') -ne ($afterVolume -join '|')) {
    throw 'Preflight failure changed production volume state.'
}
Write-Output "PASS invalid-field, manifest-hash, development-bundle, cloud-Desktop and archive preflight: $testRoot"
