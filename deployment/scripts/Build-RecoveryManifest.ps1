[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $GenerationDirectory,
    [Parameter(Mandatory)] [string] $UploadRoot,
    [Parameter(Mandatory)] [string] $ConfigRoot,
    [Parameter(Mandatory)] [string] $SecretRoot,
    [Parameter(Mandatory)] [string] $ReleaseBundle,
    [Parameter(Mandatory)] [ValidatePattern('^[a-fA-F0-9]{64}$')] [string] $ApprovedReleaseManifestSha256,
    [switch] $DisposableProbe,
    [switch] $CleanupOwnedSecrets
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
if (-not $DisposableProbe) { $null = Assert-RowadInstallationIdentity -Mode Running }
$generation = [IO.Path]::GetFullPath($GenerationDirectory).TrimEnd('\')
$id = [IO.Path]::GetFileName($generation)
$probeBase = 'C:\RowadBuildCache\disposable\20-05-recovery-probe'
if ($id -notmatch '^dump-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{8}$') {
    throw 'Recovery generation must use the exact dump-stage name.'
}
if ($DisposableProbe) {
    if (-not $generation.StartsWith($probeBase + '\', [StringComparison]::OrdinalIgnoreCase) -or
        [IO.Path]::GetDirectoryName($generation) -ne $probeBase) {
        throw 'Disposable recovery generation escaped the fixed test root.'
    }
} elseif (-not $generation.Equals("C:\RowadData\backup-staging\$id",
        [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Production recovery generation must be an exact protected staging child.'
}
$marker = Join-Path $generation 'ROWAD_RECOVERY_GENERATION.marker'
if (-not (Test-Path -LiteralPath $marker -PathType Leaf) -or
    (Get-Content -LiteralPath $marker -Raw).Trim() -ne "ROWAD_RECOVERY_GENERATION_V1:$id") {
    throw 'Recovery generation ownership marker is missing or invalid.'
}
Assert-RowadProtectedDirectory $generation
function Assert-LocalInput([string] $Path, [string] $Label, [bool] $Directory) {
    if (-not [IO.Path]::IsPathFullyQualified($Path) -or $Path -notmatch '^[A-Za-z]:\\' -or
        $Path -match '(?i)(onedrive|dropbox|google drive|icloud|\\\\)') {
        throw "$Label must be a local absolute non-cloud path."
    }
    $full = [IO.Path]::GetFullPath($Path).TrimEnd('\')
    $cursor = $full
    while ($cursor -and (Test-Path -LiteralPath $cursor)) {
        if ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw "$Label traverses a reparse point."
        }
        $parent = Split-Path -Parent $cursor
        if (-not $parent -or $parent -eq $cursor) { break }
        $cursor = $parent
    }
    if (-not (Test-Path -LiteralPath $full -PathType $(if ($Directory) { 'Container' } else { 'Leaf' }))) {
        throw "$Label is missing."
    }
    return $full
}
function Get-Sha([string] $Path) {
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}
function Assert-PlainFile([string] $Path, [string] $Label) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf) -or
        (Get-Item -LiteralPath $Path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw "$Label is missing or linked."
    }
    $cursor = Split-Path -Parent $Path
    while ($cursor -and (Test-Path -LiteralPath $cursor)) {
        if ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw "$Label traverses a linked directory."
        }
        $parent = Split-Path -Parent $cursor
        if (-not $parent -or $parent -eq $cursor) { break }
        $cursor = $parent
    }
}
$uploads = Assert-LocalInput $UploadRoot 'Upload root' $true
$config = Assert-LocalInput $ConfigRoot 'Config root' $true
$secrets = Assert-LocalInput $SecretRoot 'Secret root' $true
$bundle = Assert-LocalInput $ReleaseBundle 'Release bundle' $true
foreach ($protected in @($uploads,$config,$secrets)) { Assert-RowadProtectedDirectory $protected }
if ($DisposableProbe) {
    foreach ($path in @($uploads,$config,$secrets,$bundle)) {
        if (-not $path.StartsWith($generation + '\', [StringComparison]::OrdinalIgnoreCase)) {
            throw 'Disposable recovery input escaped its marked generation.'
        }
    }
} elseif ($uploads -ne 'C:\RowadData\uploads' -or $config -ne 'C:\RowadData\config' -or
    $secrets -ne 'C:\RowadData\secrets' -or
    -not $bundle.StartsWith('C:\RowadApp\releases\', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Recovery input violates the protected production layout.'
}

$secureStage = Join-Path $generation 'secure-config'
$secretNames = @('app.env','postgres-admin-password.txt','backup-db-password.txt',
    'backup-repository-password.txt','tls-server\fullchain.pem',
    'tls-server\privkey.pem','pki-ca\rowad-local-ca.pfx')
if ($CleanupOwnedSecrets) {
    if (-not (Test-Path -LiteralPath $secureStage -PathType Container)) { return }
    Assert-RowadProtectedDirectory $secureStage
    foreach ($name in $secretNames) {
        $copy = Join-Path $secureStage ('secrets\' + $name)
        if (Test-Path -LiteralPath $copy -PathType Leaf) {
            Assert-PlainFile $copy 'Owned staging secret'
            Remove-Item -LiteralPath $copy -Force
        }
    }
    return
}
foreach ($name in @('recovery-manifest.json','include-files.txt','file-references.jsonl',
        'restore-transient-metadata.sql')) {
    if (Test-Path -LiteralPath (Join-Path $generation $name)) {
        throw 'Recovery manifest output already exists; refusing overwrite.'
    }
}
$dump = Join-Path (Split-Path -Parent $generation) "$id.dump"
$dumpList = Join-Path (Split-Path -Parent $generation) "$id.list"
$dumpMetadata = Join-Path (Split-Path -Parent $generation) "$id.metadata"
$dumpRecovery = Join-Path (Split-Path -Parent $generation) "$id.recovery.json"
$refs = Join-Path $generation 'references.csv'
$factsPath = Join-Path $generation 'database-facts.json'
foreach ($item in @($dump,$dumpList,$dumpMetadata,$dumpRecovery,$refs,$factsPath)) { Assert-PlainFile $item 'Recovery input' }
if ((Get-Item -LiteralPath $dump).Length -le 0 -or
    (Get-Item -LiteralPath $dumpList).Length -le 0 -or
    (Get-Content -LiteralPath $dumpList -Raw) -notmatch '(?m)^[0-9]+;') {
    throw 'Custom-format database dump/list are absent or invalid.'
}
$dumpStream = [IO.File]::OpenRead($dump)
try {
    $header = [byte[]]::new(5)
    if ($dumpStream.Read($header, 0, 5) -ne 5 -or
        [Text.Encoding]::ASCII.GetString($header) -ne 'PGDMP') {
        throw 'Database dump does not have a custom-format header.'
    }
} finally { $dumpStream.Dispose() }
$facts = Get-Content -LiteralPath $factsPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
$dumpRecord = Get-Content -LiteralPath $dumpRecovery -Raw |
    ConvertFrom-Json -AsHashtable -DateKind String
if ($dumpRecord.generation -ne $id -or $dumpRecord.sanityCheck -ne 'PG_RESTORE_LIST_ONLY' -or
    $dumpRecord.dumpSha256 -ne (Get-Sha $dump) -or
    $dumpRecord.listSha256 -ne (Get-Sha $dumpList)) {
    throw 'Verified dump-stage recovery record does not match its files.'
}
if ($facts.schemaVersion -ne 2 -or $facts.referencedFileCount -lt 0 -or
    $facts.attachmentReferenceCount -lt 0 -or $facts.companySettingsCount -ne 1 -or
    $facts.invoiceCount -lt $facts.invoicePdfCount -or
    $facts.receiptCount -lt $facts.receiptPdfCount -or
    $facts.brandAssetCount -lt 0 -or $facts.migrationVersion -notmatch '^[0-9]+$') {
    throw 'Database recovery facts are incomplete or inconsistent.'
}
$typedReferences = $facts.schemaVersion -eq 2
if (-not $typedReferences -and [long]$facts.migrationVersion -ge 44) {
    throw 'Legacy task-only references cannot verify a database with complaint attachments.'
}
if ($typedReferences) {
    if (-not $facts.ContainsKey('referenceCounts') -or
        $facts.referenceCounts -isnot [Collections.IDictionary] -or
        @($facts.referenceCounts.Keys).Count -ne 2 -or
        -not $facts.referenceCounts.Contains('task_attachment') -or
        -not $facts.referenceCounts.Contains('complaint_attachment') -or
        @($facts.referenceTypes).Count -ne 2 -or
        (@($facts.referenceTypes | Sort-Object) -join ',') -ne 'complaint_attachment,task_attachment') {
        throw 'Database durable reference types are missing or unsupported.'
    }
    foreach ($value in @($facts.referenceCounts.task_attachment,
            $facts.referenceCounts.complaint_attachment, $facts.referencedStorageKeyCount,
            $facts.referencedFileCount, $facts.attachmentReferenceCount)) {
        if (($value -isnot [int] -and $value -isnot [long]) -or $value -lt 0) {
            throw 'Database durable reference counts must be nonnegative integers.'
        }
    }
    if ([long]$facts.referenceCounts.task_attachment + [long]$facts.referenceCounts.complaint_attachment -ne
            [long]$facts.attachmentReferenceCount -or
        [long]$facts.referencedStorageKeyCount -ne [long]$facts.referencedFileCount) {
        throw 'Database durable reference totals or unique storage keys disagree.'
    }
}
if ([string]$dumpRecord.migrationVersion -ne [string]$facts.migrationVersion) {
    throw 'Reference index and dump-stage migration versions disagree.'
}
$cutoff = [DateTimeOffset]::MinValue
$rawCutoff = [string]$facts.sourceCutoffUtc
$hasUtcSuffix = $rawCutoff.EndsWith('Z', [StringComparison]::Ordinal) -or
    $rawCutoff.EndsWith('+00:00', [StringComparison]::Ordinal)
$parsedCutoff = [DateTimeOffset]::TryParse($rawCutoff,
    [Globalization.CultureInfo]::InvariantCulture,
    [Globalization.DateTimeStyles]::AdjustToUniversal, [ref]$cutoff)
if (-not $hasUtcSuffix -or -not $parsedCutoff -or
    $cutoff -gt [DateTimeOffset]::UtcNow.AddMinutes(2)) {
    throw 'Database source cutoff must be a valid UTC instant.'
}
$dumpCompleted = [DateTimeOffset]::MinValue
if (-not [DateTimeOffset]::TryParse([string]$dumpRecord.dumpCompletedAtUtc,
        [Globalization.CultureInfo]::InvariantCulture,
        [Globalization.DateTimeStyles]::AdjustToUniversal, [ref]$dumpCompleted) -or
    $cutoff -lt $dumpCompleted) {
    throw 'Database references precede the verified dump; recovery set is not coherent.'
}
$releaseManifestPath = Join-Path $bundle 'manifest.json'
Assert-PlainFile $releaseManifestPath 'Release manifest'
$releaseHash = Get-Sha $releaseManifestPath
if ($releaseHash -ne $ApprovedReleaseManifestSha256.ToLowerInvariant()) {
    throw 'Offline release manifest differs from the independently approved identity.'
}
$release = Get-Content -LiteralPath $releaseManifestPath -Raw | ConvertFrom-Json -AsHashtable
if ($release.manifestVersion -ne 2 -or $release.status -ne 'FINAL_PENDING_APPROVAL' -or
    $release.targetPlatform -ne 'linux/amd64' -or $release.releaseId -notmatch '^[A-Za-z0-9._-]{1,64}$' -or
    @($release.images).Count -ne 4 -or @($release.artifacts).Count -eq 0) {
    throw 'Matching offline release bundle is incomplete or not final.'
}
if ([string]$dumpRecord.appVersion -ne [string]$release.releaseId) {
    throw 'Dump-stage application version differs from the offline release.'
}
$installedRelease = Join-Path $config 'release\manifest.json'
$installation = Join-Path $config 'installation.json'
Assert-PlainFile $installedRelease 'Installed release manifest'
Assert-PlainFile $installation 'Installed release marker'
$installed = Get-Content -LiteralPath $installation -Raw | ConvertFrom-Json -AsHashtable
if ((Get-Sha $installedRelease) -ne $releaseHash -or
    [string]$installed.releaseManifestSha256 -ne $releaseHash -or
    [string]$installed.releaseId -ne [string]$release.releaseId) {
    throw 'Installed release marker differs from the matching offline bundle.'
}
$artifactNames = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
foreach ($artifact in $release.artifacts) {
    $relative = [string]$artifact.path
    if (-not $relative -or $relative.StartsWith('/') -or $relative.Contains('\') -or
        $relative -match '[:\x00-\x1f]' -or $relative -match '(^|/)(\.|\.\.)(/|$)' -or
        -not $artifactNames.Add($relative)) { throw 'Unsafe release artifact path.' }
    $candidate = [IO.Path]::GetFullPath((Join-Path $bundle ($relative.Replace('/','\'))))
    if (-not $candidate.StartsWith($bundle + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Release artifact escaped the bundle.'
    }
    Assert-PlainFile $candidate 'Release artifact'
    if ((Get-Item -LiteralPath $candidate).Length -ne [long]$artifact.bytes -or
        (Get-Sha $candidate) -ne [string]$artifact.sha256) {
        throw 'Release artifact checksum or length mismatch.'
    }
}
foreach ($required in @('runtime/backend/rowad-backend.jar','runtime/backend/rowad-renderer.jar',
        'runtime/manifest.json','inventory/deployment/compose.yaml',
        'images/app.tar','images/web.tar','images/db.tar',
        'images/maintenance.tar')) {
    if (-not $artifactNames.Contains($required)) { throw "Release lacks $required." }
}
$installedCompose = Join-Path $config 'release\compose.yaml'
if ((Get-Sha $installedCompose) -ne
    (Get-Sha (Join-Path $bundle 'inventory\deployment\compose.yaml'))) {
    throw 'Installed Compose configuration differs from the offline release.'
}
$runtime = Get-Content -LiteralPath (Join-Path $bundle 'runtime\manifest.json') -Raw |
    ConvertFrom-Json -AsHashtable
if ([string]$runtime.schema.latestVersion -ne [string]$facts.migrationVersion) {
    throw 'Database migration version does not match the offline release.'
}
$imageServices = @($release.images | ForEach-Object { [string]$_.service })
if (@($imageServices | Sort-Object -Unique).Count -ne 4 -or
    @($imageServices | Where-Object { $_ -notin @('app','web','db','maintenance') }).Count) {
    throw 'Offline release image identity is incomplete.'
}
foreach ($image in $release.images) {
    $archive = "images/$($image.service).tar"
    if ($image.archive -ne $archive -or $image.platform -ne 'linux/amd64' -or
        $image.pinnedReference -notmatch '@sha256:[a-f0-9]{64}$' -or
        $image.imageId -notmatch '^sha256:[a-f0-9]{64}$' -or
        $image.archiveSha256 -ne (Get-Sha (Join-Path $bundle ($archive.Replace('/','\'))))) {
        throw 'Offline release image identity or archive checksum is invalid.'
    }
}

$include = [Collections.Generic.List[string]]::new()
$include.Add("/staging/$id.dump")
$include.Add("/staging/$id.list")
$include.Add("/staging/$id.metadata")
$include.Add("/staging/$id.recovery.json")
$include.Add("/staging/$id/recovery-manifest.json")
$include.Add("/staging/$id/file-references.jsonl")
$include.Add("/staging/$id/references.csv")
$include.Add("/staging/$id/database-facts.json")
$include.Add("/staging/$id/restore-transient-metadata.sql")
$include.Add("/staging/$id/include-files.txt")
$hashes = [Collections.Generic.List[object]]::new()
New-RowadProtectedDirectory $secureStage
foreach ($entry in @(@('config','setup.json'),@('config','upload-policy.properties'),@('config','approved-logos.txt'),
        @('config','pki-public\rowad-local-ca.crt'),@('config','pki-public\issuance.json'),
        @('config','backup-repository-path.txt'),@('config','backup-run.json'),
        @('config','installation.json'),@('config','release\compose.yaml'),
        @('config','release\manifest.json'),@('config','release\production.env'),
        @('secrets','app.env'),
        @('secrets','postgres-admin-password.txt'),@('secrets','backup-db-password.txt'),
        @('secrets','backup-repository-password.txt'),@('secrets','tls-server\fullchain.pem'),
        @('secrets','tls-server\privkey.pem'),@('secrets','pki-ca\rowad-local-ca.pfx'),
        @(if (Test-Path -LiteralPath (Join-Path $config 'synchronization-roots.json')) { 'config'; 'synchronization-roots.json' }),
        @(if (Test-Path -LiteralPath (Join-Path $config 'backup-repository.config.json')) { 'config'; 'backup-repository.config.json' }))) {
    if ($entry.Count -eq 0) { continue }
    $root = if ($entry[0] -eq 'config') { $config } else { $secrets }
    $source = Join-Path $root $entry[1]
    Assert-PlainFile $source 'Required protected configuration'
    $relative = ($entry[0] + '/' + $entry[1].Replace('\','/'))
    $destination = Join-Path $secureStage ($relative.Replace('/','\'))
    $top = Join-Path $secureStage $entry[0]
    New-RowadProtectedDirectory $top
    $parent = Split-Path -Parent $destination
    if ($parent -ne $top) {
        $middle = Split-Path -Parent $parent
        if ($middle -ne $top) { New-RowadProtectedDirectory $middle }
        New-RowadProtectedDirectory $parent
    }
    [IO.File]::Copy($source, $destination, $false)
    if ((Get-Sha $source) -ne (Get-Sha $destination)) {
        throw 'Protected configuration changed while staging.'
    }
    $hashes.Add([ordered]@{ path = $relative; bytes = (Get-Item -LiteralPath $destination).Length;
        sha256 = Get-Sha $destination })
    $include.Add("/staging/$id/secure-config/$relative")
}

$referenceOutput = Join-Path $generation 'file-references.jsonl'
$referenceWriter = [IO.StreamWriter]::new($referenceOutput, $false, [Text.UTF8Encoding]::new($false))
$reader = [IO.StreamReader]::new($refs, [Text.UTF8Encoding]::new($false))
$count = [long]0
$attachmentCount = [long]0
$taskAttachmentCount = [long]0
$complaintAttachmentCount = [long]0
$seenIds = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
$seenKeys = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
try {
    $expectedHeader = 'file_id,storage_key,byte_size,sha256,attachment_count'
    if ($typedReferences) { $expectedHeader += ',task_attachment_count,complaint_attachment_count' }
    if ($reader.ReadLine() -ne $expectedHeader) {
        throw 'Reference index header is invalid.'
    }
    while ($null -ne ($line = $reader.ReadLine())) {
        $fields = $line.Split(',')
        $size = [long]0
        $links = [long]0
        $fileGuid = [guid]::Empty
        $keyGuid = [guid]::Empty
        $fieldCount = if ($typedReferences) { 7 } else { 5 }
        if ($fields.Count -ne $fieldCount -or -not [guid]::TryParseExact($fields[0], 'D', [ref]$fileGuid) -or
            -not [guid]::TryParseExact($fields[1], 'D', [ref]$keyGuid) -or
            -not [long]::TryParse($fields[2], [ref]$size) -or $size -lt 1 -or
            $size -gt 100000000 -or $fields[3] -notmatch '^[a-f0-9]{64}$' -or
            -not [long]::TryParse($fields[4], [ref]$links) -or $links -lt 1 -or
            -not $seenIds.Add($fields[0]) -or -not $seenKeys.Add($fields[1])) {
            throw 'Referenced finalized file row is invalid or duplicated.'
        }
        $taskLinks = $links
        $complaintLinks = [long]0
        if ($typedReferences -and
            (-not [long]::TryParse($fields[5], [ref]$taskLinks) -or $taskLinks -lt 0 -or
             -not [long]::TryParse($fields[6], [ref]$complaintLinks) -or $complaintLinks -lt 0 -or
             $taskLinks + $complaintLinks -ne $links)) {
            throw 'Referenced finalized file type counts do not reconcile.'
        }
        $blob = Join-Path $uploads "final\$($fields[1])\blob"
        Assert-PlainFile $blob 'Referenced finalized blob'
        if ((Get-Item -LiteralPath $blob).Length -ne $size -or (Get-Sha $blob) -ne $fields[3]) {
            throw 'Referenced finalized blob length or SHA-256 mismatch.'
        }
        $record = [ordered]@{ schemaVersion = 2; fileId = $fields[0]; storageKey = $fields[1]; bytes = $size;
            sha256 = $fields[3]; attachmentCount = $links
            referenceTypes = @('task_attachment','complaint_attachment' | Where-Object {
                if ($_ -eq 'task_attachment') { $taskLinks -gt 0 } else { $complaintLinks -gt 0 }
            })
            referenceCounts = [ordered]@{ task_attachment = $taskLinks; complaint_attachment = $complaintLinks }
        }
        $referenceWriter.WriteLine(($record | ConvertTo-Json -Compress))
        $include.Add("/uploads/final/$($fields[1])/blob")
        $count++
        $attachmentCount += $links
        $taskAttachmentCount += $taskLinks
        $complaintAttachmentCount += $complaintLinks
    }
} finally { $reader.Dispose(); $referenceWriter.Dispose() }
if ($count -ne [long]$facts.referencedFileCount -or
    $attachmentCount -ne [long]$facts.attachmentReferenceCount) {
    throw 'Referenced file and durable attachment counts disagree with database facts.'
}
if ($typedReferences -and
    ($taskAttachmentCount -ne [long]$facts.referenceCounts.task_attachment -or
     $complaintAttachmentCount -ne [long]$facts.referenceCounts.complaint_attachment -or
     $seenKeys.Count -ne [long]$facts.referencedStorageKeyCount)) {
    throw 'Durable reference type counts or storage keys disagree with database facts.'
}
$restoreSql = Join-Path $generation 'restore-transient-metadata.sql'
$restoreSource = Join-Path $PSScriptRoot 'restore-transient-metadata.sql'
Assert-PlainFile $restoreSource 'Reviewed restore transient-metadata script'
[IO.File]::Copy($restoreSource, $restoreSql, $false)
$includePath = Join-Path $generation 'include-files.txt'
[IO.File]::WriteAllText($includePath, (($include -join "`n") + "`n"),
    [Text.UTF8Encoding]::new($false))
$manifest = [ordered]@{
    schemaVersion = 2
    installationIdentity = if ($DisposableProbe) { $null } else { $installed.identity }
    inventory = [ordered]@{ schemaVersion = 2; csvSchemaVersion = 2; indexSchemaVersion = 2; includeListSchemaVersion = 1
        databaseFactsSha256 = Get-Sha $factsPath; includeListSha256 = Get-Sha $includePath }
    generationId = $id
    sourceCutoffUtc = [string]$facts.sourceCutoffUtc
    createdAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    database = [ordered]@{
        dump = "$id.dump"; dumpBytes = (Get-Item -LiteralPath $dump).Length; dumpSha256 = Get-Sha $dump
        list = "$id.list"; listSha256 = Get-Sha $dumpList
        metadataSha256 = Get-Sha $dumpMetadata
        dumpStageRecordSha256 = Get-Sha $dumpRecovery
        migrationVersion = [string]$facts.migrationVersion
        companySettingsCount = [long]$facts.companySettingsCount
        brandAssetCount = [long]$facts.brandAssetCount
        invoiceCount = [long]$facts.invoiceCount
        invoicePdfInDumpCount = [long]$facts.invoicePdfCount
        receiptCount = [long]$facts.receiptCount
        receiptPdfInDumpCount = [long]$facts.receiptPdfCount
    }
    finalizedFiles = [ordered]@{
        uniqueCount = $count; attachmentReferenceCount = $attachmentCount
        uniqueStorageKeyCount = $seenKeys.Count; referenceSchemaVersion = [int]$facts.schemaVersion
        referenceTypes = if ($typedReferences) { @('task_attachment','complaint_attachment') } else { @('task_attachment') }
        referenceCounts = [ordered]@{ task_attachment = $taskAttachmentCount; complaint_attachment = $complaintAttachmentCount }
        index = 'file-references.jsonl'; indexSha256 = Get-Sha $referenceOutput
        sourceIndexSha256 = Get-Sha $refs
    }
    protectedConfiguration = @($hashes)
    offlineRelease = [ordered]@{
        releaseId = [string]$release.releaseId
        localBundlePath = $bundle
        manifestSha256 = $releaseHash
        imageIdentities = @($release.images | ForEach-Object {
            [ordered]@{ service = $_.service; pinnedReference = $_.pinnedReference;
                archiveSha256 = $_.archiveSha256 }
        })
        externalTemplateAssets = 'verified release artifacts, including backend and renderer JARs'
    }
    excluded = @('uploads/staging','uploads/multipart-temp','reports-temp','logs','caches')
    restoreTransientMetadata = [ordered]@{
        script = 'restore-transient-metadata.sql'; sha256 = Get-Sha $restoreSql
        requirement = 'Apply to a separate restored database before exposing LAN access.'
    }
}
$manifestPath = Join-Path $generation 'recovery-manifest.json'
Write-RowadAtomicJson -Path $manifestPath -Value $manifest

Write-Output "RECOVERY SET VERIFIED: $count finalized files/storage keys, $taskAttachmentCount task and $complaintAttachmentCount complaint references ($attachmentCount total), $($facts.invoicePdfCount) invoice PDFs and $($facts.receiptPdfCount) receipt PDFs in dump."
