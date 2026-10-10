#Requires -Version 7.0
[CmdletBinding()]
param(
    [string] $ConfigPath = 'C:\RowadData\config\setup.config.json',
    [ValidateRange(30, 600)] [int] $DockerTimeoutSeconds = 180,
    [ValidateRange(60, 1800)] [int] $StartupTimeoutSeconds = 900,
    [switch] $NoBrowser,
    [switch] $CheckOnly
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
try {
    . (Join-Path $PSScriptRoot 'deployment\scripts\Production-Launcher.ps1')
    $result = Start-RowadProduction -ConfigPath $ConfigPath `
        -DockerTimeoutSeconds $DockerTimeoutSeconds -StartupTimeoutSeconds $StartupTimeoutSeconds `
        -NoBrowser:$NoBrowser -CheckOnly:$CheckOnly
    exit $result
} catch {
    # Only deliberately authored messages reach the console; native output and
    # exception details may contain protected configuration or credentials.
    $message = $_.Exception.Message
    if ($message.StartsWith('ROWAD_PRODUCTION: ')) {
        [Console]::Error.WriteLine($message.Substring(18))
    } else {
        [Console]::Error.WriteLine('Production startup stopped after an unexpected local error. Ask the host operator to inspect the protected installation.')
    }
    exit 1
}
