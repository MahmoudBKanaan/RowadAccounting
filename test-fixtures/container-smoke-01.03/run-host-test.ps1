[CmdletBinding()]
param(
    [string]$EvidencePath = (Join-Path $PSScriptRoot '..\..\docs\evidence\01.03-host-runtime-evidence.txt'),
    [switch]$OpenPrivateLanFirewall
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)

$projectName = 'rowad-host-smoke-0103'
$composePath = Join-Path $PSScriptRoot 'compose.yaml'
$dbContainer = 'rowad-host-smoke-0103-db'
$httpContainer = 'rowad-host-smoke-0103-http'
$volumeName = 'rowad_host_smoke_0103_pgtest'
$networkNames = @('rowad_host_smoke_0103_dbnet', 'rowad_host_smoke_0103_httpnet')
$firewallName = 'ROWAD-01.03-Disposable-HTTP-18080'
$postgresImage = 'postgres:17.11-bookworm@sha256:91eb910c44c7ed13f7f1a4ccadaa9ca72ef14cddc04cacb6e070e48eb44731a3'
$nginxImage = 'nginx:1.28.0-alpine@sha256:09ab424a8c788f8d0fe3a64429f6d19dfa526885c8609b748d0943a75dcb9f8c'
$arabicValue = 'مرحبا من اختبار رواد المؤقت'

function Invoke-DockerChecked {
    param([Parameter(Mandatory)][string[]]$Arguments)
    & docker @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "docker command failed ($LASTEXITCODE): docker $($Arguments -join ' ')"
    }
}

function Wait-ForDatabase {
    for ($attempt = 1; $attempt -le 60; $attempt++) {
        $health = (& docker inspect --format '{{.State.Health.Status}}' $dbContainer 2>$null)
        if ($LASTEXITCODE -eq 0 -and $health -eq 'healthy') {
            return
        }
        Start-Sleep -Seconds 2
    }
    throw 'Disposable PostgreSQL container did not become healthy within 120 seconds.'
}

$evidenceDirectory = Split-Path -Parent $EvidencePath
[System.IO.Directory]::CreateDirectory($evidenceDirectory) | Out-Null
Start-Transcript -LiteralPath $EvidencePath -Force | Out-Null

try {
    Write-Output "ROWAD 01.03 host runtime test - $(Get-Date -Format o)"
    Write-Output "Project: $projectName"
    Write-Output "Expected resources: $dbContainer, $httpContainer, $volumeName, $($networkNames -join ', ')"

    if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
        throw 'Docker CLI is unavailable. Do not continue until the approved platform gate is cleared.'
    }

    Invoke-DockerChecked @('version')
    Invoke-DockerChecked @('compose', 'version')

    $engine = (& docker info --format '{{.OSType}}|{{.Architecture}}').Trim()
    if ($LASTEXITCODE -ne 0 -or $engine -notmatch '^linux\|(x86_64|amd64)$') {
        throw "Docker engine must be Linux amd64; actual value: $engine"
    }
    Write-Output "ENGINE_PLATFORM: $engine"

    $rendered = (& docker compose -p $projectName -f $composePath config)
    if ($LASTEXITCODE -ne 0) { throw 'Compose validation failed.' }
    if (($rendered -join "`n") -match '(?im)^\s*(source|name):\s*rowad_pgdata\s*$') {
        throw 'Safety stop: rendered project references forbidden production volume rowad_pgdata.'
    }

    foreach ($image in @($postgresImage, $nginxImage)) {
        $imagePlatform = (& docker image inspect $image --format '{{.Os}}|{{.Architecture}}' 2>$null)
        if ($LASTEXITCODE -ne 0) {
            throw "Required digest-pinned image is not preloaded: $image. Load it from the connected-build bundle; this test does not pull implicitly."
        }
        if ($imagePlatform.Trim() -notmatch '^linux\|(amd64|x86_64)$') {
            throw "Image is not linux/amd64: $image -> $imagePlatform"
        }
        Write-Output "IMAGE_PLATFORM: $image -> $($imagePlatform.Trim())"
    }

    Invoke-DockerChecked @('compose', '-p', $projectName, '-f', $composePath, 'up', '--detach', '--no-build', '--pull', 'never')
    Wait-ForDatabase

    $sql = "CREATE TABLE IF NOT EXISTS smoke_arabic (id integer PRIMARY KEY, message text NOT NULL); INSERT INTO smoke_arabic(id,message) VALUES (1,'$arabicValue') ON CONFLICT (id) DO UPDATE SET message=EXCLUDED.message;"
    Invoke-DockerChecked @('exec', '-e', 'PGCLIENTENCODING=UTF8', $dbContainer, 'psql', '-v', 'ON_ERROR_STOP=1', '-U', 'rowad_smoke', '-d', 'rowad_host_smoke', '-c', $sql)

    $beforeRestart = (& docker exec -e PGCLIENTENCODING=UTF8 $dbContainer psql -v ON_ERROR_STOP=1 -U rowad_smoke -d rowad_host_smoke -tA -c 'SELECT message FROM smoke_arabic WHERE id=1;').Trim()
    if ($LASTEXITCODE -ne 0 -or $beforeRestart -ne $arabicValue) {
        throw "Arabic UTF-8 value mismatch before restart: $beforeRestart"
    }
    Write-Output "ARABIC_BEFORE_RESTART: $beforeRestart"

    Invoke-DockerChecked @('compose', '-p', $projectName, '-f', $composePath, 'restart', 'db')
    Wait-ForDatabase

    $afterRestart = (& docker exec -e PGCLIENTENCODING=UTF8 $dbContainer psql -v ON_ERROR_STOP=1 -U rowad_smoke -d rowad_host_smoke -tA -c 'SELECT message FROM smoke_arabic WHERE id=1;').Trim()
    if ($LASTEXITCODE -ne 0 -or $afterRestart -ne $arabicValue) {
        throw "Arabic UTF-8 value mismatch after restart: $afterRestart"
    }
    Write-Output "ARABIC_AFTER_RESTART: $afterRestart"

    $mount = (& docker inspect --format '{{range .Mounts}}{{.Type}}|{{.Name}}|{{.Source}}|{{.Destination}}{{end}}' $dbContainer).Trim()
    if ($LASTEXITCODE -ne 0 -or $mount -notmatch "^volume\|$([regex]::Escape($volumeName))\|.+\|/var/lib/postgresql/data$") {
        throw "Expected disposable Linux volume mount not found: $mount"
    }
    Write-Output "LINUX_VOLUME_MOUNT: $mount"

    $localResponse = Invoke-WebRequest -Uri 'http://127.0.0.1:18080/' -UseBasicParsing
    if ($localResponse.StatusCode -ne 200 -or $localResponse.Content -notmatch 'ROWAD-01\.03-LAN-OK') {
        throw 'Local disposable HTTP verification failed.'
    }
    Write-Output 'LOCAL_HTTP: PASS http://127.0.0.1:18080/'

    if ($OpenPrivateLanFirewall) {
        if (-not (Get-NetFirewallRule -DisplayName $firewallName -ErrorAction SilentlyContinue)) {
            New-NetFirewallRule -DisplayName $firewallName -Group 'ROWAD disposable tests' -Direction Inbound -Action Allow -Protocol TCP -LocalPort 18080 -Profile Private -RemoteAddress LocalSubnet | Out-Null
        }
        Write-Output "FIREWALL_RULE: enabled for Private/LocalSubnet as $firewallName"
    } else {
        Write-Output 'FIREWALL_RULE: not changed; use -OpenPrivateLanFirewall if the approved Private LAN test requires it.'
    }

    $lanAddresses = Get-NetIPAddress -AddressFamily IPv4 -AddressState Preferred -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -notmatch '^(127\.|169\.254\.)' } |
        Select-Object -ExpandProperty IPAddress
    Write-Output "LAN_TEST_URLS: $(@($lanAddresses | ForEach-Object { "http://$($_):18080/" }) -join ', ')"
    Write-Output 'Run lan-client-test.ps1 from a different LAN PC and preserve its evidence before cleanup.'
    Write-Output 'HOST_RESULT: PASS'
}
finally {
    Stop-Transcript | Out-Null
}
