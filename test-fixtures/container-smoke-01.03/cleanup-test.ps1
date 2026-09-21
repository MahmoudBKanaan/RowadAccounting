[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$HostEvidencePath,
    [Parameter(Mandatory)][string]$LanEvidencePath,
    [switch]$RemovePrivateLanFirewall
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$projectName = 'rowad-host-smoke-0103'
$composePath = Join-Path $PSScriptRoot 'compose.yaml'
$expectedContainers = @('rowad-host-smoke-0103-db', 'rowad-host-smoke-0103-http')
$expectedVolume = 'rowad_host_smoke_0103_pgtest'
$expectedNetworks = @('rowad_host_smoke_0103_dbnet', 'rowad_host_smoke_0103_httpnet')
$firewallName = 'ROWAD-01.03-Disposable-HTTP-18080'

if (-not (Test-Path -LiteralPath $HostEvidencePath -PathType Leaf) -or
    -not (Select-String -LiteralPath $HostEvidencePath -SimpleMatch 'HOST_RESULT: PASS' -Quiet)) {
    throw 'Cleanup refused: host PASS evidence was not found.'
}
if (-not (Test-Path -LiteralPath $LanEvidencePath -PathType Leaf) -or
    -not (Select-String -LiteralPath $LanEvidencePath -SimpleMatch 'LAN_RESULT: PASS' -Quiet)) {
    throw 'Cleanup refused: second-PC LAN PASS evidence was not found.'
}

foreach ($container in $expectedContainers) {
    $actualProject = (& docker inspect --format '{{index .Config.Labels "com.docker.compose.project"}}' $container 2>$null)
    if ($LASTEXITCODE -eq 0 -and $actualProject.Trim() -ne $projectName) {
        throw "Cleanup refused: $container is not owned by Compose project $projectName."
    }
}

$volumeProject = (& docker volume inspect --format '{{index .Labels "com.docker.compose.project"}}' $expectedVolume 2>$null)
if ($LASTEXITCODE -eq 0 -and $volumeProject.Trim() -ne $projectName) {
    throw "Cleanup refused: $expectedVolume is not owned by Compose project $projectName."
}
foreach ($network in $expectedNetworks) {
    $networkProject = (& docker network inspect --format '{{index .Labels "com.docker.compose.project"}}' $network 2>$null)
    if ($LASTEXITCODE -eq 0 -and $networkProject.Trim() -ne $projectName) {
        throw "Cleanup refused: $network is not owned by Compose project $projectName."
    }
}

& docker compose -p $projectName -f $composePath down --volumes --remove-orphans
if ($LASTEXITCODE -ne 0) { throw 'Scoped Compose cleanup failed.' }

foreach ($container in $expectedContainers) {
    & docker inspect $container *> $null
    if ($LASTEXITCODE -eq 0) { throw "Container still exists after cleanup: $container" }
}
& docker volume inspect $expectedVolume *> $null
if ($LASTEXITCODE -eq 0) { throw "Volume still exists after cleanup: $expectedVolume" }
foreach ($network in $expectedNetworks) {
    & docker network inspect $network *> $null
    if ($LASTEXITCODE -eq 0) { throw "Network still exists after cleanup: $network" }
}

if ($RemovePrivateLanFirewall) {
    Get-NetFirewallRule -DisplayName $firewallName -ErrorAction SilentlyContinue | Remove-NetFirewallRule
}

Write-Output 'CLEANUP_RESULT: PASS'
Write-Output 'Removed only the explicitly named 01.03 disposable Compose resources.'
Write-Output 'Evidence files were retained.'
