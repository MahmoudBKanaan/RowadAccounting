[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
# Share the verified tool-input and physically owned cluster lifecycle with
# fresh-installation qualification; this mode tests data-bearing whole DB copies.
& (Join-Path $PSScriptRoot 'fresh-migration-chain.Tests.ps1') -UpgradeCopies -ResultPath $ResultPath
