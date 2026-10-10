# Archive inspection requires System.Formats.Tar (PowerShell 7.3 or newer).
# Import checks never pull, retag, prune images, or mount production storage.

function Find-RowadOfflineDocker {
    $commands=@(Get-Command docker.exe -CommandType Application -ErrorAction SilentlyContinue)
    if ($commands.Count) { return $commands[0].Source }
    if ($env:ProgramFiles) {
        $installed=Join-Path $env:ProgramFiles 'Docker/Docker/resources/bin/docker.exe'
        if (Test-Path -LiteralPath $installed -PathType Leaf) { return $installed }
    }
    throw 'Docker CLI is missing. Install the prepared Docker Desktop prerequisite.'
}

function ConvertTo-RowadImageName([string] $Name) {
    $name = $Name -replace '^docker.io/', ''
    $name = $name -replace '^library/', ''
    return $name
}

function Get-RowadOfflineArchive {
    param([string] $Path, [string] $ExportReference, [string] $ReferenceDigest='')
    if (-not ('System.Formats.Tar.TarReader' -as [type])) {
        throw 'Offline archive inspection requires PowerShell 7.3 or newer.'
    }
    $blobs=@{}; $metadata=@{}; $names=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $retained=0L
    $stream=[IO.File]::OpenRead($Path)
    $reader=[System.Formats.Tar.TarReader]::new($stream, $false)
    try {
        while ($null -ne ($entry=$reader.GetNextEntry($false))) {
            $name=$entry.Name
            if ($name.StartsWith('./')) { $name=$name.Substring(2) }
            if ($name -match '(^/|\\|:|(^|/)\.\.?(/|$)|[\x00-\x1f])' -or -not $names.Add($name)) {
                throw "Unsafe or duplicate image archive member: $name"
            }
            if ($entry.EntryType -eq [System.Formats.Tar.TarEntryType]::Directory) { continue }
            if ($entry.EntryType -notin @([System.Formats.Tar.TarEntryType]::RegularFile,
                    [System.Formats.Tar.TarEntryType]::V7RegularFile)) {
                throw "Unsupported image archive member: $name"
            }
            if ($name -notmatch '^blobs/sha256/[a-f0-9]{64}$' -and $name -notin @('index.json','manifest.json','oci-layout')) {
                throw "Unexpected image archive member: $name"
            }
            if ($entry.Length -le 2MB) {
                $retained += $entry.Length
                if ($retained -gt 64MB) { throw 'Image archive metadata exceeds inspection limit.' }
                $memory=[IO.MemoryStream]::new()
                try { if ($entry.Length) { $entry.DataStream.CopyTo($memory) }; $bytes=$memory.ToArray() } finally { $memory.Dispose() }
                if ($bytes.LongLength -ne $entry.Length) { throw "Truncated image archive member: $name" }
                $hash=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
                $metadata[$name]=$bytes
            } else {
                $hash=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($entry.DataStream)).ToLowerInvariant()
            }
            if ($name.StartsWith('blobs/')) {
                if ($hash -cne $name.Substring(13)) { throw "Image blob checksum mismatch: $name" }
                $blobs['sha256:' + $hash]=[long]$entry.Length
            }
        }
    } finally { $reader.Dispose() }
    function Read-ArchiveJson([string] $Name) {
        if (-not $metadata.ContainsKey($Name)) { throw "Missing or oversized image metadata: $Name" }
        return [Text.Encoding]::UTF8.GetString($metadata[$Name]) | ConvertFrom-Json -AsHashtable
    }
    function Read-Descriptor($Descriptor) {
        $digest=[string]$Descriptor.digest
        if ($digest -notmatch '^sha256:[a-f0-9]{64}$' -or -not $blobs.ContainsKey($digest) -or
            [long]$Descriptor.size -ne $blobs[$digest]) { throw "Missing or invalid image descriptor: $digest" }
        return Read-ArchiveJson ('blobs/sha256/' + $digest.Substring(7))
    }
    $layout=Read-ArchiveJson 'oci-layout'
    if ($layout.imageLayoutVersion -ne '1.0.0') { throw 'Unsupported OCI image layout.' }
    $index=Read-ArchiveJson 'index.json'
    if ($index.schemaVersion -ne 2) { throw 'Unsupported OCI archive index.' }
    $roots=@($index.manifests | Where-Object {
        $_.ContainsKey('annotations') -and $_.annotations.ContainsKey('io.containerd.image.name') -and
        (ConvertTo-RowadImageName $_.annotations['io.containerd.image.name']) -ceq (ConvertTo-RowadImageName $ExportReference)
    })
    if ($roots.Count -ne 1 -or @($index.manifests).Count -ne 1) {
        throw 'Archive must contain exactly one importable tagged root for its declared export reference.'
    }
    $root=$roots[0]
    if ($ReferenceDigest -and $root.digest -cne $ReferenceDigest) { throw 'Archive does not preserve the required reference digest.' }
    $descriptor=$root; $visited=[Collections.Generic.HashSet[string]]::new()
    while ($true) {
        if (-not $visited.Add([string]$descriptor.digest) -or $visited.Count -gt 8) { throw 'Cyclic or excessive image index nesting.' }
        $document=Read-Descriptor $descriptor
        if ($document.schemaVersion -ne 2) { throw 'Unsupported image descriptor schema.' }
        if ($descriptor.mediaType -in @('application/vnd.oci.image.index.v1+json','application/vnd.docker.distribution.manifest.list.v2+json')) {
            # Other platforms/attestations may be absent from a platform-local save.
            # Every blob present is hashed; the complete target-platform chain is mandatory.
            $candidates=@($document.manifests | Where-Object {
                $_.ContainsKey('platform') -and $_.platform.os -eq 'linux' -and $_.platform.architecture -eq 'amd64'
            })
            if ($candidates.Count -ne 1) { throw 'Image index must identify exactly one linux/amd64 manifest.' }
            $descriptor=$candidates[0]; continue
        }
        if ($descriptor.mediaType -notin @('application/vnd.oci.image.manifest.v1+json','application/vnd.docker.distribution.manifest.v2+json')) {
            throw 'Unsupported target image manifest media type.'
        }
        break
    }
    $config=Read-Descriptor $document.config
    if ($config.os -ne 'linux' -or $config.architecture -ne 'amd64' -or $config.rootfs.type -ne 'layers' -or
        @($config.rootfs.diff_ids).Count -ne @($document.layers).Count) { throw 'Invalid linux/amd64 image configuration.' }
    foreach ($layer in $document.layers) {
        if ($layer.digest -notmatch '^sha256:[a-f0-9]{64}$' -or -not $blobs.ContainsKey([string]$layer.digest) -or
            [long]$layer.size -ne $blobs[[string]$layer.digest]) { throw "Missing or invalid offline image layer: $($layer.digest)" }
    }
    if (-not $metadata.ContainsKey('manifest.json') -or
        -not [Text.Encoding]::UTF8.GetString($metadata['manifest.json']).TrimStart().StartsWith('[')) {
        throw 'Docker import manifest must be a JSON array.'
    }
    $legacy=@(Read-ArchiveJson 'manifest.json' | Where-Object { @($_.RepoTags) -ccontains $ExportReference })
    if ($legacy.Count -ne 1 -or $legacy[0].Config -cne ('blobs/sha256/' + $document.config.digest.Substring(7)) -or
        (@($legacy[0].Layers) -join "`n") -cne (@($document.layers | ForEach-Object { 'blobs/sha256/' + $_.digest.Substring(7) }) -join "`n")) {
        throw 'Docker import manifest does not match the verified OCI target image.'
    }
    return @{
        referenceDigest=[string]$root.digest; manifestDigest=[string]$descriptor.digest
        configDigest=[string]$document.config.digest; platform='linux/amd64'; verifiedBlobCount=$blobs.Count
        archiveBytes=(Get-Item -LiteralPath $Path).Length; archiveSha256=Get-RowadPackagingHash $Path
    }
}

function Assert-RowadImageRecords($Images) {
    if (@($Images).Count -ne 4 -or @($Images.service | Sort-Object -Unique).Count -ne 4) { throw 'Expected exactly four distinct offline image archives.' }
    foreach ($image in $Images) {
        if ($image.service -notin @('db','app','web','maintenance') -or $image.platform -ne 'linux/amd64' -or
            $image.imageId -notmatch '^sha256:[a-f0-9]{64}$' -or
            $image.pinnedReference -notmatch '^[a-z0-9/.-]+@sha256:[a-f0-9]{64}$' -or
            $image.archive -cne "images/$($image.service).tar" -or $image.archiveBytes -le 0 -or
            $image.archiveSha256 -notmatch '^[a-f0-9]{64}$') { throw 'Invalid immutable offline image record.' }
        foreach ($key in @('referenceDigest','manifestDigest','configDigest')) {
            if (-not $image.Contains($key) -or $image[$key] -notmatch '^sha256:[a-f0-9]{64}$') { throw "Missing immutable image $key." }
        }
        if (($image.pinnedReference -split '@')[1] -cne $image.referenceDigest) { throw 'Pinned reference differs from recorded reference digest.' }
        if ($image.imageId -cnotin @($image.referenceDigest,$image.manifestDigest,$image.configDigest) -or
            -not $image.Contains('exportReference') -or $image.exportReference -notmatch '^[a-z0-9][a-z0-9/._:-]+$') {
            throw 'Image ID/export reference is not bound to the archived content.'
        }
    }
}

function Get-RowadInitializerRecord($Images, [string] $ComposePath) {
    $db=@($Images | Where-Object service -eq 'db')
    if ($db.Count -ne 1) { throw 'Database archive is required for the initializer.' }
    $compose=Get-Content -LiteralPath $ComposePath -Raw
    foreach ($service in @('db','db-volume-init')) {
        $block=[regex]::Match($compose, '(?ms)^  ' + [regex]::Escape($service) + ':\r?\n(?<body>.*?)(?=^  [a-zA-Z0-9_-]+:|\z)').Groups['body'].Value
        $reference=[regex]::Match($block,'(?m)^    image: (\S+)\r?$').Groups[1].Value
        if (-not $reference -or (ConvertTo-RowadImageName ($reference -replace ':[^/@]+@','@')) -cne $db[0].pinnedReference -or
            $block -notmatch '(?m)^    platform: linux/amd64\r?$' -or $block -notmatch '(?m)^    pull_policy: never\r?$') {
            throw 'Compose database/initializer must use the verified database archive digest with pull_policy never.'
        }
    }
    return @{service='db-volume-init';archiveService='db';archive=$db[0].archive;imageId=$db[0].imageId
        pinnedReference=$reference;referenceDigest=$db[0].referenceDigest;platform='linux/amd64';separateArchiveRequired=$false}
}

function Invoke-RowadOfflineDocker([string] $Docker,[string] $Context,[string[]] $Arguments,[int] $TimeoutSeconds=60) {
    return Invoke-RowadPackagingCommand $Docker (@('--context',$Context) + $Arguments) $TimeoutSeconds
}

function Test-RowadOfflineImport {
    param([string] $Docker,[string] $Context,[string] $Root,$Images,$Initializer,[string] $BuilderEngineId='')
    Assert-RowadImageRecords $Images
    if (-not $Context) { throw 'A disposable validation Docker context is required.' }
    $info=Invoke-RowadOfflineDocker $Docker $Context @('info','--format','{{json .}}') | ConvertFrom-Json -AsHashtable
    if (-not $info.ID -or $info.OSType -ne 'linux' -or $info.Architecture -notin @('x86_64','amd64') -or
        ($BuilderEngineId -and $info.ID -eq $BuilderEngineId)) { throw 'Validation must use a separate linux/amd64 engine, not a builder-context alias.' }
    foreach ($command in @(@('image','ls','--all','--quiet'),@('container','ls','--all','--quiet'),@('volume','ls','--quiet'))) {
        if ((Invoke-RowadOfflineDocker $Docker $Context $command).Trim()) {
            throw 'Validation engine must begin with zero images, containers and volumes. No automatic prune is performed.'
        }
    }
    # Verify ALL archive bytes before making ANY changes to the validation engine.
    foreach ($image in $Images) {
        $path=Get-RowadPackagingPath $Root $image.archive
        $verified=Get-RowadOfflineArchive $path $image.exportReference $image.referenceDigest
        foreach ($key in @('referenceDigest','manifestDigest','configDigest','archiveSha256','archiveBytes','platform')) {
            if ($verified[$key] -cne $image[$key]) { throw "Offline archive record mismatch: $($image.service)/$key" }
        }
    }
    if ($Initializer.archiveService -ne 'db' -or $Initializer.separateArchiveRequired -ne $false) { throw 'Unsupported initializer archive mapping.' }
    $records=[Collections.Generic.List[object]]::new()
    foreach ($image in $Images) {
        Write-Host "Loading verified offline archive: $($image.service)"
        $null=Invoke-RowadOfflineDocker $Docker $Context @('image','load','--input',(Get-RowadPackagingPath $Root $image.archive)) 600
    }
    foreach ($image in @($Images) + @($Initializer)) {
        $loaded=@(Invoke-RowadOfflineDocker $Docker $Context @('image','inspect',$image.pinnedReference) | ConvertFrom-Json -AsHashtable)
        if ($loaded.Count -ne 1 -or $loaded[0].Id -cne $image.imageId -or $loaded[0].Os -ne 'linux' -or $loaded[0].Architecture -ne 'amd64') {
            throw "Loaded immutable identity/platform mismatch: $($image.service)"
        }
        $name='rowad-import-' + [guid]::NewGuid().ToString('N')
        try {
            # Create proves digest resolution with pull disabled. Start also exercises
            # the platform's binaries. No port, bind mount or business data is used.
            $probe=@{app=@('java','-version');web=@('nginx','-v');db=@('postgres','--version')
                maintenance=@('/usr/local/bin/rowad-maintenance','versions');'db-volume-init'=@('chown','--version')}[$image.service]
            $null=Invoke-RowadOfflineDocker $Docker $Context (@('container','create','--name',$name,'--pull','never',
                '--platform','linux/amd64','--network','none','--read-only','--cap-drop','ALL',
                '--security-opt','no-new-privileges:true','--entrypoint',$probe[0],$image.pinnedReference) + @($probe | Select-Object -Skip 1))
            $created=@(Invoke-RowadOfflineDocker $Docker $Context @('container','inspect',$name) | ConvertFrom-Json -AsHashtable)
            if (@($created).Count -ne 1 -or $created[0].Image -cne $image.imageId) { throw 'Created container resolved to a different image identity.' }
            $output=Invoke-RowadOfflineDocker $Docker $Context @('container','start','--attach',$name) 120
            $finished=@(Invoke-RowadOfflineDocker $Docker $Context @('container','inspect',$name) | ConvertFrom-Json -AsHashtable)
            if ($finished[0].State.Running -or $finished[0].State.ExitCode -ne 0 -or $finished[0].Image -cne $image.imageId) {
                throw "Imported image executable probe failed: $($image.service)"
            }
            $records.Add(@{service=$image.service;pinnedReference=$image.pinnedReference;imageId=$loaded[0].Id
                platform='linux/amd64';status='PASS';pullPolicy='never';network='none';probe=$probe;output=$output.Trim()})
        } finally {
            $remaining=(Invoke-RowadOfflineDocker $Docker $Context @('container','ls','--all','--filter',"name=^/$name$",'--format','{{.Names}}') 15).Trim()
            if ($remaining -eq $name) { $null=Invoke-RowadOfflineDocker $Docker $Context @('container','rm','--force','--volumes',$name) 20 }
            elseif ($remaining) { throw 'Unexpected disposable probe name during cleanup.' }
        }
    }
    return @{contractVersion=1;status='PASS';verifiedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
        validationContext=$Context;validationEngineId=$info.ID;builderEngineId=$BuilderEngineId
        initialImageCount=0;initialContainerCount=0;initialVolumeCount=0;network='none';pullPolicy='never'
        images=@($Images);initializer=$Initializer;loadedIdentities=@($records)}
}

function Assert-RowadOfflineProof($Manifest,[string] $Root,[string] $ComposePath) {
    Assert-RowadImageRecords $Manifest.images
    if (-not $Manifest.Contains('offlineImages') -or $Manifest.offlineImages.contractVersion -ne 1 -or
        $Manifest.offlineImages.verification -cne 'images/import-verification.json') { throw 'Release requires offline image import verification.' }
    $proofPath=Get-RowadPackagingPath $Root $Manifest.offlineImages.verification
    $proof=Get-Content -LiteralPath $proofPath -Raw | ConvertFrom-Json -AsHashtable
    if ($proof.status -ne 'PASS' -or $proof.contractVersion -ne 1 -or -not $proof.builderEngineId -or
        -not $proof.validationEngineId -or $proof.builderEngineId -eq $proof.validationEngineId -or
        $proof.initialImageCount -ne 0 -or $proof.initialContainerCount -ne 0 -or $proof.initialVolumeCount -ne 0 -or
        $proof.network -ne 'none' -or $proof.pullPolicy -ne 'never' -or
        $proof.sourceSnapshotSha256 -cne $Manifest.source.snapshotSha256 -or
        $proof.buildManifestSha256 -cne $Manifest.buildManifestSha256) { throw 'Offline import proof is not bound to a clean independent engine and tested build.' }
    $initializer=Get-RowadInitializerRecord $Manifest.images $ComposePath
    foreach ($key in $initializer.Keys) {
        if ($proof.initializer[$key] -cne $initializer[$key] -or $Manifest.offlineImages.initializer[$key] -cne $initializer[$key]) {
            throw 'Offline initializer proof differs from Compose.'
        }
    }
    if (@($proof.loadedIdentities).Count -ne 5 -or @($proof.images).Count -ne 4) { throw 'Offline import proof must cover four archives and all five image roles.' }
    foreach ($image in $Manifest.images) {
        $artifact=@($Manifest.artifacts | Where-Object path -eq $image.archive)
        if ($artifact.Count -ne 1 -or $artifact[0].sha256 -cne $image.archiveSha256 -or
            [long]$artifact[0].bytes -ne [long]$image.archiveBytes) { throw 'Offline image archive differs from the artifact inventory.' }
        $record=@($proof.images | Where-Object service -eq $image.service)
        if ($record.Count -ne 1) { throw 'Missing offline image proof record.' }
        foreach ($key in @('imageId','pinnedReference','referenceDigest','manifestDigest','configDigest','platform','archive','archiveBytes','archiveSha256','exportReference')) {
            if ($record[0][$key] -cne $image[$key]) { throw "Offline import proof differs from image record: $key" }
        }
    }
    foreach ($image in @($Manifest.images) + @($initializer)) {
        $loaded=@($proof.loadedIdentities | Where-Object service -eq $image.service)
        if ($loaded.Count -ne 1 -or $loaded[0].status -ne 'PASS' -or $loaded[0].imageId -cne $image.imageId -or
            $loaded[0].pinnedReference -cne $image.pinnedReference -or $loaded[0].platform -ne 'linux/amd64' -or
            $loaded[0].network -ne 'none' -or $loaded[0].pullPolicy -ne 'never') { throw 'Offline loaded identity proof mismatch.' }
    }
}
