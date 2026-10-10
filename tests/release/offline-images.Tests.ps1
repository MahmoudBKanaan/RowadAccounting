#Requires -Version 7.3
[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/Packaging-Contract.ps1')
. (Join-Path $repo 'deployment/scripts/Offline-Images.ps1')
$parent=[IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')
$root=Join-Path $parent ('rowad-offline-tests-' + [guid]::NewGuid().ToString('N'))
function Assert([bool] $Value,[string] $Message) { if (-not $Value) { throw "FAIL: $Message" } }
function Reject([scriptblock] $Action,[string] $Expected) {
    $caught=''
    try { & $Action | Out-Null } catch { $caught=$_.Exception.Message }
    Assert ($caught.Contains($Expected)) "Expected '$Expected', got '$caught'"
}
function Bytes($Value) { return ,([Text.UTF8Encoding]::new($false).GetBytes((ConvertTo-Json -InputObject $Value -Depth 16 -Compress))) }
function Digest([byte[]] $Value) { return 'sha256:' + [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($Value)).ToLowerInvariant() }
function New-Archive([string] $Path,[string] $Service,[string] $Mutation='') {
    $repository=if ($Service -eq 'db') { 'postgres' } else { "rowad/$Service" }
    $export=if ($Service -eq 'db') { 'postgres:17.11-bookworm' } else { "$repository`:fixture" }
    $members=[ordered]@{}
    $layer=[Text.Encoding]::UTF8.GetBytes("fixture layer for $Service")
    $layerDigest=Digest $layer
    $config=Bytes @{architecture= $(if ($Mutation -eq 'platform') { 'arm64' } else { 'amd64' });os='linux'
        rootfs=@{type='layers';diff_ids=@($layerDigest)};config=@{Labels=@{fixture=$Service}}}
    $configDigest=Digest $config
    $manifest=Bytes @{schemaVersion=2;mediaType='application/vnd.oci.image.manifest.v1+json'
        config=@{mediaType='application/vnd.oci.image.config.v1+json';size=$config.Length;digest=$configDigest}
        layers=@(@{mediaType='application/vnd.oci.image.layer.v1.tar';size=$layer.Length;digest=$layerDigest})}
    $manifestDigest=Digest $manifest
    $index=Bytes @{schemaVersion=2;mediaType='application/vnd.oci.image.index.v1+json'
        manifests=@(@{mediaType='application/vnd.oci.image.manifest.v1+json';size=$manifest.Length;digest=$manifestDigest
            platform=@{os='linux';architecture='amd64'}},
            @{mediaType='application/vnd.oci.image.manifest.v1+json';size=99;digest=('sha256:' + ('0' * 64));platform=@{os='linux';architecture='arm64'}})}
    $indexDigest=Digest $index
    $members['oci-layout']=Bytes @{imageLayoutVersion='1.0.0'}
    $members['index.json']=Bytes @{schemaVersion=2;mediaType='application/vnd.oci.image.index.v1+json'
        manifests=@(@{mediaType='application/vnd.oci.image.index.v1+json';size=$index.Length;digest=$indexDigest
            annotations=@{'io.containerd.image.name'="docker.io/$(if ($Service -eq 'db') { 'library/' })$export"
                'org.opencontainers.image.ref.name'='fixture'}})}
    $members['manifest.json']=Bytes @(@{Config=('blobs/sha256/' + $configDigest.Substring(7));
        RepoTags=@($(if ($Mutation -eq 'tag') { 'wrong:fixture' } else { $export }));Layers=@('blobs/sha256/' + $layerDigest.Substring(7))})
    $members['blobs/sha256/' + $indexDigest.Substring(7)]=$index
    $members['blobs/sha256/' + $manifestDigest.Substring(7)]=$manifest
    $members['blobs/sha256/' + $configDigest.Substring(7)]=$config
    if ($Mutation -ne 'missing-layer') {
        $members['blobs/sha256/' + $layerDigest.Substring(7)]=$(if ($Mutation -eq 'corrupt') { [byte[]]@(1,2,3) } else { $layer })
    }
    if ($Mutation -eq 'traversal') { $members['../escape']=[byte[]]@(1) }
    [void](New-Item -ItemType Directory -Path (Split-Path -Parent $Path) -Force)
    $stream=[IO.File]::Open($Path,[IO.FileMode]::Create)
    $writer=[System.Formats.Tar.TarWriter]::new($stream,$false)
    try {
        foreach ($name in $members.Keys) {
            $entry=[System.Formats.Tar.PaxTarEntry]::new([System.Formats.Tar.TarEntryType]::RegularFile,$name)
            $entry.DataStream=[IO.MemoryStream]::new([byte[]]$members[$name],$false)
            try { $writer.WriteEntry($entry) } finally { $entry.DataStream.Dispose() }
        }
        if ($Mutation -eq 'duplicate') {
            $entry=[System.Formats.Tar.PaxTarEntry]::new([System.Formats.Tar.TarEntryType]::RegularFile,'oci-layout')
            $entry.DataStream=[IO.MemoryStream]::new([byte[]]$members['oci-layout'],$false)
            try { $writer.WriteEntry($entry) } finally { $entry.DataStream.Dispose() }
        }
    } finally { $writer.Dispose() }
    return @{service=$Service;sourceReference=$export;exportReference=$export;pinnedReference="$repository@$indexDigest"
        referenceDigest=$indexDigest;manifestDigest=$manifestDigest;configDigest=$configDigest;imageId=$indexDigest
        platform='linux/amd64';archive="images/$Service.tar";archiveBytes=(Get-Item -LiteralPath $Path).Length
        archiveSha256=Get-RowadPackagingHash $Path}
}
try {
    [void](New-Item -ItemType Directory -Path $root)
    $images=@(foreach ($service in @('db','app','web','maintenance')) { New-Archive (Join-Path $root "images/$service.tar") $service })
    foreach ($image in $images) {
        $identity=Get-RowadOfflineArchive (Join-Path $root $image.archive) $image.exportReference $image.referenceDigest
        Assert ($identity.configDigest -cne $identity.referenceDigest -and $identity.manifestDigest -cne $identity.referenceDigest) 'Config, platform manifest and root reference digests remain distinct.'
        Assert ($identity.archiveSha256 -ceq $image.archiveSha256 -and $identity.verifiedBlobCount -eq 4) 'Every target blob and the complete archive are hashed.'
    }
    $bad=Join-Path $root 'bad.tar'
    foreach ($case in @(@('corrupt','blob checksum'),@('missing-layer','offline image layer'),@('platform','image configuration'),
            @('tag','Docker import manifest'),@('traversal','Unsafe or duplicate'),@('duplicate','Unsafe or duplicate'))) {
        $record=New-Archive $bad 'app' $case[0]
        Reject { Get-RowadOfflineArchive $bad $record.exportReference } $case[1]
    }
    Reject { Get-RowadOfflineArchive (Join-Path $root $images[0].archive) $images[0].exportReference ('sha256:' + ('0' * 64)) } 'required reference digest'
    Reject { Get-RowadOfflineArchive (Join-Path $root $images[0].archive) 'postgres:mutable' } 'exactly one importable'
    Write-Host 'PASS real OCI tar fixtures: digest separation, corrupt/missing blobs, platform, import tag, duplicate/traversal and required root.'
    $compose=Join-Path $root 'compose.yaml'
    $db=$images[0]
    $composeText="services:`n  db:`n    image: postgres:17.11-bookworm@$($db.referenceDigest)`n    platform: linux/amd64`n    pull_policy: never`n  db-volume-init:`n    image: postgres:17.11-bookworm@$($db.referenceDigest)`n    platform: linux/amd64`n    pull_policy: never`n"
    [IO.File]::WriteAllText($compose,$composeText)
    $initializer=Get-RowadInitializerRecord $images $compose
    Assert ($initializer.archiveService -eq 'db' -and -not $initializer.separateArchiveRequired) 'Initializer explicitly shares the database archive.'
    [IO.File]::WriteAllText($compose,$composeText.Replace('pull_policy: never','pull_policy: always'))
    Reject { Get-RowadInitializerRecord $images $compose } 'Compose database/initializer'
    [IO.File]::WriteAllText($compose,$composeText)
    & {
        $script:mode='pass'; $script:loads=0; $script:probe=@{}; $script:removed=[Collections.Generic.List[string]]::new()
        function Invoke-RowadPackagingCommand {
            param($Executable,$Arguments,$TimeoutSeconds,$InputText)
            Assert ($Arguments[0] -eq '--context' -and $Arguments[1] -eq 'clean-fixture') 'Every import command targets the selected engine.'
            $cliArgs=@($Arguments | Select-Object -Skip 2)
            if ($cliArgs[0] -eq 'info') {
                return (@{ID=$(if ($script:mode -eq 'alias') { 'builder' } else { 'isolated' });OSType='linux';Architecture='x86_64'} | ConvertTo-Json)
            }
            if ($cliArgs[1] -eq 'ls' -and $cliArgs -notcontains '--filter') {
                if ($script:mode -eq 'cache') { return 'previous-image' }; return ''
            }
            if ($cliArgs[1] -eq 'load') { $script:loads++; return 'loaded fixture' }
            if ($cliArgs[0] -eq 'image' -and $cliArgs[1] -eq 'inspect') {
                $image=@(@($images) + @($initializer) | Where-Object pinnedReference -eq $cliArgs[2])[0]
                return (ConvertTo-Json -InputObject @(@{Id=$(if ($script:mode -eq 'identity') { 'sha256:wrong' } else { $image.imageId })
                    Os='linux';Architecture=$(if ($script:mode -eq 'architecture') { 'arm64' } else { 'amd64' })}))
            }
            if ($cliArgs[1] -eq 'create') {
                Assert ($cliArgs -contains 'never' -and $cliArgs -contains 'none' -and $cliArgs -contains '--read-only' -and $cliArgs -notcontains '--volume') 'Offline probes prohibit pulls, network and host mounts.'
                $image=@(@($images) + @($initializer) | Where-Object { $cliArgs -contains $_.pinnedReference })[0]
                $script:probe=@{Name=$cliArgs[3];Image=$image.imageId}; return 'container-fixture'
            }
            if ($cliArgs[1] -eq 'inspect') {
                return (ConvertTo-Json -InputObject @(@{Image=$script:probe.Image;State=@{Running=$false;ExitCode=$(if ($script:mode -eq 'exit') { 1 } else { 0 })}}))
            }
            if ($cliArgs[1] -eq 'start') { return 'fixture executable version' }
            if ($cliArgs[1] -eq 'ls') { return $script:probe.Name }
            if ($cliArgs[1] -eq 'rm') { $script:removed.Add($cliArgs[-1]); return '' }
            throw "Unexpected mock command: $cliArgs"
        }
        $proof=Test-RowadOfflineImport 'mock-docker' 'clean-fixture' $root $images $initializer 'builder'
        Assert ($proof.loadedIdentities.Count -eq 5 -and $script:loads -eq 4 -and $script:removed.Count -eq 5) 'Four archives load and all five roles resolve and execute, with cleanup.'
        $manifest=@{images=$images;offlineImages=@{contractVersion=1;verification='images/import-verification.json';initializer=$initializer}
            source=@{snapshotSha256=('a' * 64)};buildManifestSha256=('b' * 64)
            artifacts=@($images | ForEach-Object { @{path=$_.archive;sha256=$_.archiveSha256;bytes=$_.archiveBytes} })}
        $proof.sourceSnapshotSha256=$manifest.source.snapshotSha256; $proof.buildManifestSha256=$manifest.buildManifestSha256
        function Save-Proof { $proof | ConvertTo-Json -Depth 16 | Set-Content -LiteralPath (Join-Path $root 'images/import-verification.json') }
        Save-Proof
        Assert-RowadOfflineProof $manifest $root $compose
        $proof.validationEngineId='builder'; Save-Proof
        Reject { Assert-RowadOfflineProof $manifest $root $compose } 'clean independent engine'
        $proof.validationEngineId='isolated'; $proof.loadedIdentities[4].imageId='sha256:wrong'; Save-Proof
        Reject { Assert-RowadOfflineProof $manifest $root $compose } 'loaded identity proof mismatch'
        foreach ($case in @(@('alias','separate linux/amd64 engine'),@('cache','zero images'),@('identity','identity/platform mismatch'),
                @('architecture','identity/platform mismatch'),@('exit','executable probe failed'))) {
            $script:mode=$case[0]; $script:loads=0
            Reject { Test-RowadOfflineImport 'mock-docker' 'clean-fixture' $root $images $initializer 'builder' } $case[1]
            if ($case[0] -in @('alias','cache')) { Assert ($script:loads -eq 0) 'Unsafe validation stores are rejected before loading.' }
        }
        $script:mode='pass'; $script:loads=0
        $images[0].archiveSha256='0' * 64
        Reject { Test-RowadOfflineImport 'mock-docker' 'clean-fixture' $root $images $initializer 'builder' } 'archive record mismatch'
        Assert ($script:loads -eq 0) 'All archive bytes validate before the first import.'
    }
    Write-Host 'PASS simulated Docker: empty separate engine, four loads/five immutable identities, no pulls/network/mounts, cleanup, wrong identities/platform/exit and proof binding.'
    $setup=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/setup.ps1') -Raw
    Assert ($setup -notmatch 'imageByService\.(app|web)\.imageId\.Substring' -and $setup.Contains('app.pinnedReference -split')) 'Production environment uses the reference digest instead of image ID.'
    Write-Host 'PASS instruction 115 contract regressions. Synthetic tests do not certify a real release.'
} finally {
    $resolved=[IO.Path]::GetFullPath($root)
    if ($resolved.StartsWith($parent + '\rowad-offline-tests-',[StringComparison]::OrdinalIgnoreCase) -and (Test-Path -LiteralPath $resolved)) {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
