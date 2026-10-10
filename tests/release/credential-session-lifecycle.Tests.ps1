[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
& (Join-Path $PSScriptRoot 'fresh-migration-chain.Tests.ps1') -CredentialSessions -ResultPath $ResultPath
