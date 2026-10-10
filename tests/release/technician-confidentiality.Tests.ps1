[CmdletBinding()]
param([string]$ResultPath,[switch]$ReuseVerifiedHostTools)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
& (Join-Path $PSScriptRoot 'fresh-migration-chain.Tests.ps1') -TechnicianConfidentiality -ReuseVerifiedHostTools:$ReuseVerifiedHostTools -ResultPath $ResultPath
