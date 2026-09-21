[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidatePattern('^[0-9a-fA-F:.]+$')]
    [string]$HostAddress,

    [string]$EvidencePath = (Join-Path $PSScriptRoot '01.03-lan-client-evidence.txt')
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$uri = "http://${HostAddress}:18080/"

Start-Transcript -LiteralPath $EvidencePath -Force | Out-Null
try {
    Write-Output "ROWAD 01.03 second-PC LAN test - $(Get-Date -Format o)"
    Write-Output "CLIENT_COMPUTER: $env:COMPUTERNAME"
    Write-Output "TARGET: $uri"

    if (-not (Test-NetConnection -ComputerName $HostAddress -Port 18080 -InformationLevel Quiet)) {
        throw "TCP connection failed: ${HostAddress}:18080"
    }

    $response = Invoke-WebRequest -Uri $uri -UseBasicParsing
    if ($response.StatusCode -ne 200 -or $response.Content -notmatch 'ROWAD-01\.03-LAN-OK') {
        throw 'HTTP response did not contain the expected disposable verification token.'
    }

    Write-Output "HTTP_STATUS: $($response.StatusCode)"
    Write-Output 'TOKEN: ROWAD-01.03-LAN-OK'
    Write-Output 'LAN_RESULT: PASS'
}
finally {
    Stop-Transcript | Out-Null
}

