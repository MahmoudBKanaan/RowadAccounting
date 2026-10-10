[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $BundlePath,
    [Parameter(Mandatory)] [string] $EvidencePath,
    [string] $ValidationDockerContext,
    [switch] $InspectOnly,
    [switch] $AllowHistoricalDevelopment
)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'Packaging-Contract.ps1')
. (Join-Path $PSScriptRoot 'Offline-Images.ps1')
$root=[IO.Path]::GetFullPath($BundlePath)
$evidence=[IO.Path]::GetFullPath($EvidencePath)
if ((Test-Path -LiteralPath $evidence) -or $evidence.StartsWith($root.TrimEnd('\') + '\',[StringComparison]::OrdinalIgnoreCase)) {
    throw 'EvidencePath must be a new file outside the immutable bundle.'
}
if (-not $InspectOnly -and -not $ValidationDockerContext) { throw 'Import verification requires a disposable empty ValidationDockerContext.' }
$manifestPath=Join-Path $root 'manifest.json'
$manifest=Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable
$historical=-not $manifest.ContainsKey('offlineImages')
if ($historical -and (-not $AllowHistoricalDevelopment -or $manifest.status -ne 'DEVELOPMENT_ONLY_NOT_APPROVED')) {
    throw 'Legacy bundles are accepted only with AllowHistoricalDevelopment and DEVELOPMENT_ONLY_NOT_APPROVED status.'
}
# The regular verifier checks every artifact and the nested source/build proofs.
$pwsh=(Get-Process -Id $PID).Path
$null=Invoke-RowadPackagingCommand $pwsh @('-NoProfile','-File',(Join-Path $PSScriptRoot 'package-release.ps1'),
    '-VerifyOnly','-BundlePath',$root) 600
$images=@(foreach ($original in $manifest.images) {
    $exportReference=if ($original.service -eq 'db') { 'postgres:17.11-bookworm' }
        elseif ($original.ContainsKey('exportReference')) { $original.exportReference } else { $original.sourceReference }
    $archive=Get-RowadPackagingPath $root $original.archive
    $verified=Get-RowadOfflineArchive $archive $exportReference (($original.pinnedReference -split '@')[1])
    foreach ($key in @('archiveSha256','archiveBytes','platform')) {
        if ($verified[$key] -cne $original[$key]) { throw "Archive differs from bundle image record: $($original.service)/$key" }
    }
    if (-not $historical) {
        foreach ($key in @('referenceDigest','manifestDigest','configDigest')) {
            if ($verified[$key] -cne $original[$key]) { throw "Archive digest differs from bundle: $key" }
        }
    }
    $record=@{}; foreach ($key in $original.Keys) { $record[$key]=$original[$key] }
    foreach ($key in $verified.Keys) { $record[$key]=$verified[$key] }
    $record.exportReference=$exportReference
    $record
})
Assert-RowadImageRecords $images
$initializer=Get-RowadInitializerRecord $images (Join-Path $root 'inventory/deployment/compose.yaml')
if ($InspectOnly) {
    $proof=@{status='ARCHIVES_INSPECTED_NOT_IMPORTED';images=$images;initializer=$initializer}
} else {
    $docker=Find-RowadOfflineDocker
    $builderId=''
    if (-not $historical) {
        $previous=Get-Content -LiteralPath (Join-Path $root $manifest.offlineImages.verification) -Raw | ConvertFrom-Json -AsHashtable
        $builderId=$previous.builderEngineId
    }
    $proof=Test-RowadOfflineImport $docker $ValidationDockerContext $root $images $initializer $builderId
}
$proof.scope=if ($historical) { 'HISTORICAL_DEVELOPMENT_ARCHIVES_ONLY_NOT_A_CURRENT_RELEASE' } else { 'EXISTING_RELEASE_ARCHIVES' }
$proof.releaseId=$manifest.releaseId
$proof.bundleManifestSha256=Get-RowadPackagingHash $manifestPath
$proof.bundlePath=$root
$proof.recordedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
$parent=Split-Path -Parent $evidence
if (-not (Test-Path -LiteralPath $parent)) { [void](New-Item -ItemType Directory -Path $parent) }
# CreateNew prevents overwriting evidence created concurrently.
$stream=[IO.File]::Open($evidence,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
try {
    $bytes=[Text.UTF8Encoding]::new($false).GetBytes(($proof | ConvertTo-Json -Depth 18) + "`n")
    $stream.Write($bytes,0,$bytes.Length)
} finally { $stream.Dispose() }
Write-Output "$($proof.status) $($proof.scope) $evidence"
