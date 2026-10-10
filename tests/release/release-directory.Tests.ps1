#Requires -Version 7.3
[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
foreach ($helper in @('Packaging-Contract','Release-Directory','Production-Configuration')) {
    . (Join-Path $repo "deployment/scripts/$helper.ps1")
}
$parent=[IO.Path]::GetTempPath().TrimEnd('\')
$root=Join-Path $parent ('rowad-release-directory-tests-'+[guid]::NewGuid().ToString('N'))
$bundle=Join-Path $root 'bundle'; $sourceRoot=Join-Path $root 'source'
function Assert([bool] $Value,[string] $Message) { if (-not $Value) { throw "FAIL: $Message" } }
function Reject([scriptblock] $Action,[string] $Expected) {
    $message=$null
    try { & $Action | Out-Null } catch { $message=$_.Exception.Message }
    Assert ($message -and $message.Contains($Expected)) "Expected rejection: $Expected"
}
function Put([string] $Base,[string] $Relative,[string] $Text) {
    $path=Get-RowadPackagingPath $Base $Relative
    [void](New-Item -ItemType Directory -Path (Split-Path -Parent $path) -Force)
    [IO.File]::WriteAllText($path,$Text,[Text.UTF8Encoding]::new($false))
}
function Save([switch] $KeepChecksums) {
    if (-not $KeepChecksums) { Write-RowadReleaseChecksums $bundle }
    $script:m.artifacts=@(Get-ChildItem -LiteralPath $bundle -File -Recurse -Force | Where-Object Name -ne 'manifest.json' | ForEach-Object {
        @{path=[IO.Path]::GetRelativePath($bundle,$_.FullName).Replace('\','/');bytes=$_.Length;sha256=(Get-RowadPackagingHash $_.FullName)}
    })
    $script:m.requiredInventory=@($script:m.artifacts.path)
    Put $bundle 'manifest.json' ($script:m | ConvertTo-Json -Depth 30)
}
function Verify {
    return Invoke-RowadPackagingCommand (Join-Path $PSHOME 'pwsh.exe') @('-NoProfile','-File',
        (Join-Path $repo 'deployment/scripts/package-release.ps1'),'-VerifyOnly','-BundlePath',$bundle) 60
}
try {
    [void](New-Item -ItemType Directory -Path $bundle,$sourceRoot)
    $actual=Get-RowadPackagingSource $repo
    $required=@(Get-RowadReleaseDirectoryInventory $actual)
    Assert ($required -contains 'deployment/scripts/Restore-RuntimeStage.ps1' -and
        $required -contains 'deployment/scripts/Recover-InterruptedBackup.ps1' -and
        $required -contains 'deployment/templates/backup-run.config.example.json' -and
        $required -notcontains 'deployment/templates/dev.env.example' -and
        $required -notcontains 'deployment/scripts/Stage-MaintenanceRelease.ps1') 'Production and recovery closure excludes development/legacy entry points.'
    foreach ($relative in $required) { Put $sourceRoot $relative "fixture $relative" }
    $source=@{snapshotVersion=1;commit=('a'*40);workingTreeClean=$false;files=@($required | ForEach-Object {
        $path=Join-Path $sourceRoot $_
        @{path=$_;bytes=(Get-Item -LiteralPath $path).Length;sha256=(Get-RowadPackagingHash $path)}
    })}
    $source.snapshotSha256=Get-RowadSourceDigest $source.files
    foreach ($relative in $required) { Put $bundle ('inventory/'+$relative) ([IO.File]::ReadAllText((Join-Path $sourceRoot $relative))) }
    [void](New-Item -ItemType Directory -Path (Join-Path $bundle 'handover'))
    New-RowadSourceArchive (Join-Path $bundle 'handover/source-and-lockfiles.zip') $sourceRoot $source
    $evidence=@{scope='RELEASE_GUARDS_ONLY';sourceSnapshotSha256=$source.snapshotSha256;fullApplicationBuildTested=$false;rawChildOutputSaved=$false
        tests=@(Get-RowadReleaseGuardTests | ForEach-Object { @{script=$_;scriptSha256=(Get-RowadPackagingHash (Join-Path $sourceRoot $_));status='PASS';exitCode=0} })}
    $originalEvidence=$evidence | ConvertTo-Json -Depth 12
    Put $bundle 'evidence/release-guards.json' $originalEvidence
    $script:m=@{manifestVersion=2;releaseId='preparation-fixture';status='PREPARATION_ONLY_NOT_INSTALLABLE'
        source=$source;images=@();missingFinal=@('NO_RUNTIME_PAYLOAD');businessDataIncluded=$false;productionSecretsIncluded=$false;dataBackup=$false
        releaseDirectory=(New-RowadReleaseDirectoryContract $source $false);artifacts=@();requiredInventory=@()}
    Save
    Assert ((Verify).Contains('VERIFIED preparation-fixture PREPARATION_ONLY_NOT_INSTALLABLE')) 'Complete preparation integrity verifies.'
    $migration='inventory/backend/src/main/resources/db/migration/V11__initial_seeds.sql'
    Remove-Item -LiteralPath (Join-Path $bundle $migration)
    Save
    Reject { Verify } 'source-bound required inventory'
    Put $bundle $migration ([IO.File]::ReadAllText((Join-Path $sourceRoot $migration.Substring(10))))
    $helper='inventory/deployment/scripts/Restore-RuntimeStage.ps1'
    Put $bundle $helper 'tampered helper, even with recomputed outer hashes'
    Save
    Reject { Verify } 'source-bound required inventory'
    Put $bundle $helper ([IO.File]::ReadAllText((Join-Path $sourceRoot $helper.Substring(10))))
    Save
    Put $bundle 'checksums.sha256' 'incomplete checksum list'
    Save -KeepChecksums
    Reject { Verify } 'checksum list'
    Save
    Put $bundle 'unmanifested.txt' 'unexpected file'
    Reject { Verify } 'unmanifested'
    Remove-Item -LiteralPath (Join-Path $bundle 'unmanifested.txt')
    $script:m.productionSecretsIncluded=$true; Save
    Reject { Verify } 'privacy declaration'
    $script:m.productionSecretsIncluded=$false
    $script:m.images=@(@{service='app'}); Save
    Reject { Verify } 'must not claim tested runtime'
    $script:m.images=@()
    $script:m.releaseDirectory.templates=@(); Save
    Reject { Verify } 'template inventory'
    $script:m.releaseDirectory=New-RowadReleaseDirectoryContract $source $false
    $evidence.sourceSnapshotSha256='b'*64
    Put $bundle 'evidence/release-guards.json' ($evidence | ConvertTo-Json -Depth 12); Save
    Reject { Verify } 'belongs to another source'
    $evidence=$originalEvidence | ConvertFrom-Json -AsHashtable
    $evidence.tests[0].status='FAIL'
    Put $bundle 'evidence/release-guards.json' ($evidence | ConvertTo-Json -Depth 12); Save
    Reject { Verify } 'incomplete or failing'
    Put $bundle 'evidence/release-guards.json' $originalEvidence; Save
    Reject { Get-RowadApprovedConfigurationImages $repo $bundle (Get-RowadPackagingHash (Join-Path $bundle 'manifest.json')) } 'rejects development/build-only'
    $script:m.status='FINAL_PENDING_APPROVAL'; $script:m.missingFinal=@(); Save
    Reject { Assert-RowadReleaseDirectory $script:m $bundle } 'requires clean source'
    Reject { Verify } 'canonical tested-source'
    Reject { Assert-RowadReleaseSourceSafety $sourceRoot @{files=@(@{path='deployment/app.env'})} } 'forbidden runtime'
    Reject { Assert-RowadReleaseContentSafety ([Text.Encoding]::UTF8.GetBytes(('-----BEGIN '+'PRIVATE KEY-----'))) } 'private material'
    Reject { Assert-RowadReleaseContentSafety ([Text.Encoding]::UTF8.GetBytes(('ROWAD_DB_RUNTIME_PASSWORD='+('a'*96)))) } 'private material'
    Write-Host 'PASS source-bound scripts/migrations/templates/recovery inventory and complete preparation verification.'
    Write-Host 'PASS missing helper/migration, recomputed tamper hashes, checksum omissions, unmanifested files, private material and conflicting evidence rejection.'
    Write-Host 'PASS preparation cannot claim images/final build evidence or satisfy production release approval. No host data or Docker used.'
} finally {
    $resolved=[IO.Path]::GetFullPath($root)
    if ($resolved.StartsWith($parent+'\rowad-release-directory-tests-',[StringComparison]::OrdinalIgnoreCase) -and (Test-Path -LiteralPath $resolved)) {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
