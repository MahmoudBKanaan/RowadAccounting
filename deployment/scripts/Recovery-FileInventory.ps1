# Format and filesystem checks are shared. Database reconstruction below deliberately
# uses file_object + independent EXISTS/count queries, not the export UNION query.
function Assert-RowadRecoveryFileVersions([object] $Manifest) {
    if ($Manifest.schemaVersion -ne 2 -or $Manifest.inventory.schemaVersion -ne 2 -or
        $Manifest.inventory.csvSchemaVersion -ne 2 -or $Manifest.inventory.indexSchemaVersion -ne 2 -or
        $Manifest.inventory.includeListSchemaVersion -ne 1 -or
        $Manifest.finalizedFiles.referenceSchemaVersion -ne 2 -or
        (@($Manifest.finalizedFiles.referenceTypes | Sort-Object) -join ',') -ne 'complaint_attachment,task_attachment') {
        throw 'Unsupported recovery inventory versions or durable reference coverage; regenerate and independently verify the recovery set.'
    }
}
function Get-RowadReferenceIdentity([object] $Record) {
    return @($Record.fileId,$Record.storageKey,[long]$Record.bytes,$Record.sha256,
        [long]$Record.referenceCounts.task_attachment,[long]$Record.referenceCounts.complaint_attachment) -join '|'
}
function Read-RowadReferenceIndex([string] $Path) {
    $ids = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    $keys = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    $reader = [IO.StreamReader]::new($Path, [Text.Encoding]::UTF8)
    try { while (($line = $reader.ReadLine()) -ne $null) {
        $r = $line | ConvertFrom-Json -AsHashtable
        $fileId = [guid]::Empty; $storageKey = [guid]::Empty
        if ($r.schemaVersion -ne 2 -or
            -not [guid]::TryParseExact([string]$r.fileId,'D',[ref]$fileId) -or
            -not [guid]::TryParseExact([string]$r.storageKey,'D',[ref]$storageKey) -or
            -not $ids.Add($r.fileId) -or -not $keys.Add($r.storageKey) -or
            $r.sha256 -notmatch '^[a-f0-9]{64}$' -or
            $r.referenceCounts -isnot [Collections.IDictionary] -or
            $r.referenceCounts.Count -ne 2 -or
            -not $r.referenceCounts.Contains('task_attachment') -or
            -not $r.referenceCounts.Contains('complaint_attachment')) {
            throw 'Restored reference index has invalid versions, identities or duplicate IDs/keys.'
        }
        foreach ($n in @($r.bytes,$r.attachmentCount,$r.referenceCounts.task_attachment,$r.referenceCounts.complaint_attachment)) {
            if (($n -isnot [int] -and $n -isnot [long]) -or $n -lt 0) { throw 'Invalid restored reference integer count.' }
        }
        $types = @('task_attachment','complaint_attachment' | Where-Object { $r.referenceCounts[$_] -gt 0 })
        if ($r.bytes -lt 1 -or $r.bytes -gt 100000000 -or $r.attachmentCount -lt 1 -or
            [long]$r.attachmentCount -ne ([long]$r.referenceCounts.task_attachment + [long]$r.referenceCounts.complaint_attachment) -or
            (@($r.referenceTypes | Sort-Object) -join ',') -ne (@($types | Sort-Object) -join ',')) {
            throw 'Restored reference types or counts do not reconcile.'
        }
        Write-Output -NoEnumerate $r
    } } finally { $reader.Dispose() }
}
function Assert-RowadRecoveryFileInventory {
    param([Parameter(Mandatory)] [object] $Manifest,
          [Parameter(Mandatory)] [scriptblock] $ResolveFile)
    Assert-RowadRecoveryFileVersions $Manifest
    $g = [string]$Manifest.generationId
    if ($g -notmatch '^dump-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{8}$') { throw 'Invalid recovery inventory generation.' }
    $factsPath = & $ResolveFile "/staging/$g/database-facts.json"
    $csvPath = & $ResolveFile "/staging/$g/references.csv"
    $indexPath = & $ResolveFile "/staging/$g/file-references.jsonl"
    $includePath = & $ResolveFile "/staging/$g/include-files.txt"
    foreach ($pair in @(@($factsPath,$Manifest.inventory.databaseFactsSha256),
            @($csvPath,$Manifest.finalizedFiles.sourceIndexSha256),
            @($indexPath,$Manifest.finalizedFiles.indexSha256),@($includePath,$Manifest.inventory.includeListSha256))) {
        if ($pair[1] -notmatch '^[a-f0-9]{64}$' -or
            (Get-FileHash -LiteralPath $pair[0] -Algorithm SHA256).Hash.ToLowerInvariant() -ne $pair[1]) {
            throw 'Recovery facts, CSV, index or include list differs from the manifest hash.'
        }
    }
    $facts = Get-Content -LiteralPath $factsPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    if ($facts.schemaVersion -ne 2 -or
        (@($facts.referenceTypes | Sort-Object) -join ',') -ne 'complaint_attachment,task_attachment' -or
        [string]$facts.migrationVersion -ne [string]$Manifest.database.migrationVersion -or
        $facts.sourceCutoffUtc -ne $Manifest.sourceCutoffUtc) { throw 'Recovery facts versions, coverage or cutoff differ.' }
    $records = @(Read-RowadReferenceIndex $indexPath)
    $task = 0L; $complaint = 0L
    $expected = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($p in @("/staging/$g.dump","/staging/$g.list","/staging/$g.metadata","/staging/$g.recovery.json",
            "/staging/$g/recovery-manifest.json","/staging/$g/file-references.jsonl","/staging/$g/references.csv",
            "/staging/$g/database-facts.json","/staging/$g/restore-transient-metadata.sql","/staging/$g/include-files.txt")) {
        [void]$expected.Add($p)
    }
    foreach ($entry in $Manifest.protectedConfiguration) {
        if ($entry.path -notmatch '^(config|secrets)/[A-Za-z0-9._/-]+$' -or $entry.path -match '(^|/)\.\.?(/|$)') {
            throw 'Unsafe protected recovery inventory path.'
        }
        if (-not $expected.Add("/staging/$g/secure-config/$($entry.path)")) { throw 'Duplicate protected recovery inventory path.' }
    }
    $byId = @{}
    foreach ($r in $records) {
        $byId[$r.fileId] = $r
        $task += [long]$r.referenceCounts.task_attachment; $complaint += [long]$r.referenceCounts.complaint_attachment
        $p = "/uploads/final/$($r.storageKey)/blob"
        if (-not $expected.Add($p)) { throw 'Duplicate finalized blob include.' }
        $blob = & $ResolveFile $p
        if ((Get-Item -LiteralPath $blob).Length -ne [long]$r.bytes -or
            (Get-FileHash -LiteralPath $blob -Algorithm SHA256).Hash.ToLowerInvariant() -ne $r.sha256) {
            throw 'Restored finalized blob bytes or SHA-256 differ.'
        }
    }
    foreach ($counts in @(@{files=$facts.referencedFileCount;keys=$facts.referencedStorageKeyCount;total=$facts.attachmentReferenceCount;types=$facts.referenceCounts},
            @{files=$Manifest.finalizedFiles.uniqueCount;keys=$Manifest.finalizedFiles.uniqueStorageKeyCount;total=$Manifest.finalizedFiles.attachmentReferenceCount;types=$Manifest.finalizedFiles.referenceCounts})) {
        if ($counts.types -isnot [Collections.IDictionary] -or $counts.types.Count -ne 2) { throw 'Missing recovery reference count coverage.' }
        foreach ($n in @($counts.files,$counts.keys,$counts.total,$counts.types.task_attachment,$counts.types.complaint_attachment)) {
            if (($n -isnot [int] -and $n -isnot [long]) -or $n -lt 0) { throw 'Invalid recovery aggregate integer count.' }
        }
        if ($counts.files -ne $records.Count -or $counts.keys -ne $records.Count -or
            $counts.total -ne ($task + $complaint) -or $counts.types.task_attachment -ne $task -or
            $counts.types.complaint_attachment -ne $complaint) { throw 'Recovery facts/index/manifest aggregate counts differ.' }
    }
    $header = Get-Content -LiteralPath $csvPath -TotalCount 1
    if ($header -ne 'file_id,storage_key,byte_size,sha256,attachment_count,task_attachment_count,complaint_attachment_count') { throw 'Unsupported recovery CSV schema.' }
    $seenCsv = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($c in @(Import-Csv -LiteralPath $csvPath)) {
        if (-not $seenCsv.Add($c.file_id) -or -not $byId.ContainsKey($c.file_id)) { throw 'Recovery CSV has duplicate or unindexed file ID.' }
        $r = $byId[$c.file_id]
        if (($c.file_id,$c.storage_key,[long]$c.byte_size,$c.sha256,[long]$c.task_attachment_count,[long]$c.complaint_attachment_count -join '|') -ne (Get-RowadReferenceIdentity $r) -or
            [long]$c.attachment_count -ne [long]$r.attachmentCount) { throw 'Recovery CSV and index identities or type counts differ.' }
    }
    if ($seenCsv.Count -ne $records.Count) { throw 'Recovery CSV omitted an indexed file.' }
    $included = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($p in [IO.File]::ReadAllLines($includePath)) {
        if (-not $included.Add($p) -or -not $expected.Contains($p)) { throw 'Recovery include list contains a duplicate or unexpected file.' }
        [void](& $ResolveFile $p)
    }
    if (-not $included.SetEquals($expected)) { throw 'Recovery include list omitted a required recovery file.' }
    return [pscustomobject]@{ Records=$records; Included=$included; TaskReferences=$task; ComplaintReferences=$complaint }
}
function Assert-RowadRestoredFileReferences {
    param([Parameter(Mandatory)] [scriptblock] $Query,
          [Parameter(Mandatory)] [object] $Manifest,
          [Parameter(Mandatory)] [AllowEmptyCollection()] [object[]] $Records)
    Assert-RowadRecoveryFileVersions $Manifest
    if ($Records.Count -ne [long]$Manifest.finalizedFiles.uniqueCount -or
        $Records.Count -ne [long]$Manifest.finalizedFiles.uniqueStorageKeyCount) {
        throw 'Independent restored database verification received inconsistent inventory counts.'
    }
    # Discover any future FK parent rather than silently claiming two-table coverage.
    $parents = [string](& $Query "SELECT coalesce(string_agg(DISTINCT conrelid::regclass::text,',' ORDER BY conrelid::regclass::text),'') FROM pg_constraint WHERE contype='f' AND confrelid='file_object'::regclass")
    foreach ($parent in $parents.Split(',', [StringSplitOptions]::RemoveEmptyEntries)) {
        if ($parent -notin @('task_attachment','complaint_attachment','temporary_upload')) { throw "Unsupported durable file reference parent in restored database: $parent" }
    }
    $orphans = & $Query "SELECT (SELECT count(*) FROM task_attachment t WHERE NOT EXISTS (SELECT 1 FROM file_object f WHERE f.id=t.file_id)) + (SELECT count(*) FROM complaint_attachment c WHERE NOT EXISTS (SELECT 1 FROM file_object f WHERE f.id=c.file_id))"
    if ([string]$orphans -ne '0') { throw 'Restored durable file references contain orphan file IDs.' }
    # Independent reconstruction: drive from file_object, test each parent separately,
    # and recover exact identities and metadata, not just a matching aggregate count.
    $sql = @'
SELECT row_to_json(r)::text FROM (
 SELECT f.id AS "fileId", f.storage_key AS "storageKey", f.byte_size AS bytes, f.sha256,
        (SELECT count(*) FROM task_attachment t WHERE t.file_id=f.id) AS task_count,
        (SELECT count(*) FROM complaint_attachment c WHERE c.file_id=f.id) AS complaint_count
 FROM file_object f
 WHERE (to_jsonb(f)->>'purged_at') IS NULL AND
       (EXISTS (SELECT 1 FROM task_attachment t WHERE t.file_id=f.id)
    OR EXISTS (SELECT 1 FROM complaint_attachment c WHERE c.file_id=f.id))
 ORDER BY f.id
) r
'@
    $actual = @{}
    foreach ($line in @((& $Query $sql) -split '\r?\n' | Where-Object { $_ -ne '' })) {
        $r = $line | ConvertFrom-Json -AsHashtable
        $r.referenceCounts = @{ task_attachment=$r.task_count; complaint_attachment=$r.complaint_count }
        if ($actual.ContainsKey($r.fileId)) { throw 'Independent restored database query returned duplicate file IDs.' }
        $actual[$r.fileId] = Get-RowadReferenceIdentity $r
    }
    $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($r in $Records) {
        if (-not $seen.Add($r.fileId) -or -not $actual.ContainsKey($r.fileId) -or
            $actual[$r.fileId] -ne (Get-RowadReferenceIdentity $r)) {
            throw 'Independent restored database file identities, metadata or typed links differ from the inventory.'
        }
    }
    if ($actual.Count -ne $seen.Count) { throw 'Independent restored database contains a durable business file omitted from the inventory.' }
    $counts = [string](& $Query 'SELECT (SELECT count(*) FROM task_attachment a JOIN file_object f ON f.id=a.file_id WHERE (to_jsonb(f)->>''purged_at'') IS NULL)::text || ''|'' || (SELECT count(*) FROM complaint_attachment)::text')
    $expected = "$($Manifest.finalizedFiles.referenceCounts.task_attachment)|$($Manifest.finalizedFiles.referenceCounts.complaint_attachment)"
    if ($counts -ne $expected) { throw 'Independent restored durable parent counts differ from the manifest.' }
    return $actual.Count
}
