[CmdletBinding()]
param(
    [string] $Root = 'C:\RowadBuildCache\disposable\18-08-production-shape',
    [string] $AppImage = 'rowad/app:18-08-shape'
)

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$rootFull = [IO.Path]::GetFullPath($Root)
$allowed = [IO.Path]::GetFullPath('C:\RowadBuildCache\disposable') + '\'
if (-not $rootFull.StartsWith($allowed, [StringComparison]::OrdinalIgnoreCase)) {
    throw "Shape root must be under $allowed"
}
if ($rootFull -match '(?i)onedrive') { throw 'Keep disposable keys outside OneDrive.' }
New-Item -ItemType Directory -Path $rootFull -Force | Out-Null
$marker = Join-Path $rootFull '.rowad-production-shape'
if ((Test-Path -LiteralPath $marker) -and (Get-Content -LiteralPath $marker -Raw).Trim() -ne 'ROWAD_DISPOSABLE_SHAPE_V1') {
    throw 'Shape root has an unrecognized marker.'
}
if (-not (Test-Path -LiteralPath $marker)) { Set-Content -LiteralPath $marker 'ROWAD_DISPOSABLE_SHAPE_V1' }
foreach ($subdir in @('uploads','uploads/multipart-temp','reports-temp','config','status','logs',
        'backup-commands','secrets','secrets/tls-server')) {
    New-Item -ItemType Directory -Path (Join-Path $rootFull $subdir) -Force | Out-Null
}
New-Item -ItemType Directory -Path (Join-Path $rootFull 'deployment') -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $repo 'deployment/postgres/shape-init/001-create-roles.sh') -Destination (Join-Path $rootFull 'deployment/001-create-roles.sh') -Force
$secretRoot = Join-Path $rootFull 'secrets'
$adminFile = Join-Path $secretRoot 'postgres-admin-password.txt'
$migrationFile = Join-Path $secretRoot 'migration-password.txt'
$runtimeFile = Join-Path $secretRoot 'runtime-password.txt'
foreach ($file in @($adminFile,$migrationFile,$runtimeFile)) {
    if (-not (Test-Path -LiteralPath $file)) {
        Set-Content -LiteralPath $file -NoNewline -Value ([guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N'))
    }
}
$tlsDir = Join-Path $secretRoot 'tls-server'
if (-not (Test-Path -LiteralPath (Join-Path $tlsDir 'fullchain.pem'))) {
    if (-not (Test-Path -LiteralPath (Join-Path $tlsDir 'localhost.crt'))) {
        & (Join-Path $PSScriptRoot 'New-DevCertificate.ps1') -OutputDirectory $tlsDir
    }
    if (-not (Test-Path -LiteralPath (Join-Path $tlsDir 'localhost.crt'))) { throw 'Certificate creation failed.' }
    Move-Item -LiteralPath (Join-Path $tlsDir 'localhost.crt') -Destination (Join-Path $tlsDir 'fullchain.pem')
    Move-Item -LiteralPath (Join-Path $tlsDir 'localhost.key') -Destination (Join-Path $tlsDir 'privkey.pem')
}
Copy-Item -LiteralPath (Join-Path $repo 'deployment/templates/upload-policy.example.properties') -Destination (Join-Path $rootFull 'config/upload-policy.properties') -Force
Copy-Item -LiteralPath (Join-Path $repo 'deployment/templates/approved-logos.example.txt') -Destination (Join-Path $rootFull 'config/approved-logos.txt') -Force
$migration = (Get-Content -LiteralPath $migrationFile -Raw).Trim()
$runtime = (Get-Content -LiteralPath $runtimeFile -Raw).Trim()
$appEnv = @(
    "ROWAD_DB_MIGRATION_PASSWORD=$migration"
    "ROWAD_DB_RUNTIME_PASSWORD=$runtime"
)
[IO.File]::WriteAllLines((Join-Path $secretRoot 'app.env'), $appEnv)
$slash = { param([string] $path) $path.Replace('\','/') }
$shapeEnv = @(
    'ROWAD_HOST_IP=127.0.0.1'
    'ROWAD_HTTPS_PORT=18443'
    "ROWAD_APP_ENV_FILE=$(& $slash (Join-Path $secretRoot 'app.env'))"
    "ROWAD_HOST_UPLOAD_ROOT=$(& $slash (Join-Path $rootFull 'uploads'))"
    "ROWAD_HOST_REPORT_TEMP_ROOT=$(& $slash (Join-Path $rootFull 'reports-temp'))"
    "ROWAD_CONFIG_ROOT=$(& $slash (Join-Path $rootFull 'config'))"
    "ROWAD_HOST_STATUS_ROOT=$(& $slash (Join-Path $rootFull 'status'))"
    "ROWAD_HOST_BACKUP_COMMAND_ROOT=$(& $slash (Join-Path $rootFull 'backup-commands'))"
    "ROWAD_HOST_LOG_ROOT=$(& $slash (Join-Path $rootFull 'logs'))"
    "ROWAD_SECRET_ROOT=$(& $slash $secretRoot)"
    "ROWAD_SHAPE_MIGRATION_PASSWORD=$migration"
    "ROWAD_SHAPE_RUNTIME_PASSWORD=$runtime"
)
[IO.File]::WriteAllLines((Join-Path $rootFull '.env'), $shapeEnv)
$compose = Get-Content -LiteralPath (Join-Path $repo 'deployment/compose.yaml') -Raw
$compose = $compose.Replace("`r`n", "`n")
$compose = [regex]::Replace($compose, '(?m)^name: rowad$', 'name: rowad-shape')
$compose = $compose.Replace('rowad_pgdata', 'rowad_shape_pgdata')
$compose = $compose.Replace('jdbc:postgresql://db:5432/rowad', 'jdbc:postgresql://db:5432/rowad_shape')
$compose = [regex]::Replace($compose, '(?m)^    image: \$\{ROWAD_APP_REPOSITORY:.*$', "    image: $AppImage")
$compose = [regex]::Replace($compose, '(?m)^    image: \$\{ROWAD_WEB_REPOSITORY:.*$', '    image: rowad/web:18-08-shape')
$compose = $compose.Replace("      TZ: Asia/Riyadh`n    secrets:", "      TZ: Asia/Riyadh`n      ROWAD_SHAPE_MIGRATION_PASSWORD: `${ROWAD_SHAPE_MIGRATION_PASSWORD}`n      ROWAD_SHAPE_RUNTIME_PASSWORD: `${ROWAD_SHAPE_RUNTIME_PASSWORD}`n    secrets:")
$needle = "    volumes:`n      - type: volume"
$replacement = "    volumes:`n      - type: bind`n        source: $(& $slash (Join-Path $rootFull 'deployment/001-create-roles.sh'))`n        target: /docker-entrypoint-initdb.d/001-create-roles.sh`n        read_only: true`n        bind: {create_host_path: false}`n      - type: volume"
$index = $compose.IndexOf($needle, [StringComparison]::Ordinal)
if ($index -lt 0) { throw 'Could not find the database volume in production Compose.' }
$compose = $compose.Substring(0, $index) + $replacement + $compose.Substring($index + $needle.Length)
if ($compose -notmatch 'ROWAD_SHAPE_MIGRATION_PASSWORD' -or $compose -notmatch 'docker-entrypoint-initdb.d') {
    throw 'Could not apply shape overrides to production Compose.'
}
[IO.File]::WriteAllText((Join-Path $rootFull 'compose.yaml'), $compose)
New-Item -ItemType Directory -Path (Join-Path $rootFull 'deployment'), (Join-Path $rootFull 'web') -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $repo 'deployment/nginx/production.conf') -Destination (Join-Path $rootFull 'deployment/production.conf') -Force
Get-ChildItem -LiteralPath (Join-Path $repo 'frontend/dist') -Force | Copy-Item -Destination (Join-Path $rootFull 'web') -Recurse -Force
Write-Output "Shape project prepared at $rootFull"
