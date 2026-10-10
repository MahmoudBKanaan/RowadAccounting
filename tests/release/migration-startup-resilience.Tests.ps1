[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
# Preserve the verified source/tool inputs and physically guarded native lifecycle.
& (Join-Path $PSScriptRoot 'fresh-migration-chain.Tests.ps1') -StartupResilience -ResultPath $ResultPath
