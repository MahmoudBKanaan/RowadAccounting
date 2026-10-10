[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$fixture = Join-Path $repo ('tests/evidence/19.01-package-validation-' + [guid]::NewGuid().ToString('N'))
$validator = Join-Path $repo 'deployment/scripts/package-release.ps1'
New-Item -ItemType Directory -Path $fixture -Force | Out-Null
$payload = Join-Path $fixture 'payload.txt'
Set-Content -LiteralPath $payload -NoNewline -Value 'verified-development-fixture'
$hash = (Get-FileHash -LiteralPath $payload -Algorithm SHA256).Hash.ToLowerInvariant()
$manifest = [ordered]@{
    manifestVersion = 2
    releaseId = 'fixture'
    status = 'DEVELOPMENT_ONLY_NOT_APPROVED'
    artifacts = @([ordered]@{ path = 'payload.txt'; bytes = (Get-Item $payload).Length; sha256 = $hash })
    requiredInventory = @('payload.txt')
    missingFinal = @('deployment/scripts/restore.ps1')
}
$manifest | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $fixture 'manifest.json')

& pwsh -NoProfile -File $validator -VerifyOnly -BundlePath $fixture *> $null
if ($LASTEXITCODE -ne 0) { throw 'Valid fixture did not verify.' }
$manifest.status = 'FINAL_PENDING_APPROVAL'
$manifest.missingFinal = @()
$manifest | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $fixture 'manifest.json')
$errorText = & pwsh -NoProfile -File $validator -VerifyOnly -BundlePath $fixture 2>&1 | Out-String
if ($LASTEXITCODE -eq 0 -or $errorText -notmatch 'sealed complete test gate') { throw 'Final package without complete release evidence was accepted.' }
$manifest.status = 'DEVELOPMENT_ONLY_NOT_APPROVED'
$manifest.missingFinal = @('deployment/scripts/restore.ps1')
$manifest | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $fixture 'manifest.json')
Set-Content -LiteralPath $payload -NoNewline -Value 'tampered-development-fixture'
& pwsh -NoProfile -File $validator -VerifyOnly -BundlePath $fixture *> $null
if ($LASTEXITCODE -eq 0) { throw 'Checksum corruption was accepted.' }
Set-Content -LiteralPath $payload -NoNewline -Value 'verified-development-fixture'
$manifest.artifacts[0].path = 'missing.txt'
$manifest.requiredInventory = @('missing.txt')
$manifest | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $fixture 'manifest.json')
& pwsh -NoProfile -File $validator -VerifyOnly -BundlePath $fixture *> $null
if ($LASTEXITCODE -eq 0) { throw 'Missing required file was accepted.' }
Remove-Item -LiteralPath $payload
$secretFolder = Join-Path $fixture 'secrets'
New-Item -ItemType Directory -Path $secretFolder | Out-Null
$secretFile = Join-Path $secretFolder 'credential.txt'
Set-Content -LiteralPath $secretFile -NoNewline -Value 'test-only-secret'
$manifest.artifacts[0].path = 'secrets/credential.txt'
$manifest.artifacts[0].bytes = (Get-Item -LiteralPath $secretFile).Length
$manifest.artifacts[0].sha256 = (Get-FileHash -LiteralPath $secretFile -Algorithm SHA256).Hash.ToLowerInvariant()
$manifest.requiredInventory = @('secrets/credential.txt')
$manifest | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $fixture 'manifest.json')
$errorText = & pwsh -NoProfile -File $validator -VerifyOnly -BundlePath $fixture 2>&1 | Out-String
if ($LASTEXITCODE -eq 0 -or $errorText -notmatch 'sensitive or unrelated') {
    throw 'Sensitive-file path was accepted.'
}
Write-Output "PASS development/final-gate/checksum/missing-file/sensitive-file checks: $fixture"
exit 0
