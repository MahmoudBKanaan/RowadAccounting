#Requires -Version 7.3
[CmdletBinding()]
param([switch] $PreparedConfiguration,[string] $EvidencePath='')
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'Packaging-Contract.ps1')
. (Join-Path $PSScriptRoot 'Offline-Images.ps1')
. (Join-Path $PSScriptRoot 'Production-Configuration.ps1')
. (Join-Path $PSScriptRoot 'Container-Hardening.ps1')
. (Join-Path $PSScriptRoot 'Production-ComposeValidation.ps1')
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$root='C:\RowadData'
if ($PreparedConfiguration) {
    $compose=Join-Path $repo 'deployment/compose.yaml'
    $envFile=Join-Path $root 'config/production-preparation/production.env'
    $setup=Join-Path $root 'config/production-preparation/setup.pending.json'
    $scope='PREPARED_PROTECTED'
} else {
    $compose=Join-Path $root 'config/release/compose.yaml'
    $envFile=Join-Path $root 'config/release/production.env'
    $setup=Join-Path $root 'config/setup.config.json'
    $scope='FINAL_PROTECTED'
}
try {
    $report=Test-RowadProductionCompose $repo $root $compose $envFile $setup $scope
    $json=($report | ConvertTo-Json -Depth 10)+"`n"
    if ($EvidencePath) {
        if (Test-Path -LiteralPath $EvidencePath) { throw 'EVIDENCE_ALREADY_EXISTS' }
        [IO.File]::WriteAllText([IO.Path]::GetFullPath($EvidencePath),$json,[Text.UTF8Encoding]::new($false))
    }
    Write-Output "$($report.state) [$scope]: $($report.failedChecks.Count) failed checks. No resolved values or child diagnostics printed."
    if ($EvidencePath) { Write-Output 'Sanitized verification evidence saved.' }
    else { Write-Output $json }
    exit $report.exitCode
} catch {
    Write-Output 'REJECTED: validation/evidence handling failed. Diagnostic content suppressed.'
    exit 2
}
