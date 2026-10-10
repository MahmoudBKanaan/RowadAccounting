[CmdletBinding()]
param([string] $ResultPath, [string] $MaintenanceImage = 'rowad/maintenance:18-07-local')

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../../deployment/scripts/Recovery-FileInventory.ps1')
. (Join-Path $PSScriptRoot '../../deployment/scripts/Backup-SnapshotHealth.ps1')
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$builder = Join-Path $repo 'deployment/scripts/Build-RecoveryManifest.ps1'
$base = 'C:\RowadBuildCache\disposable\20-05-recovery-probe'
function Protect([string] $Path) {
    if (Test-Path -LiteralPath $Path -PathType Leaf) { return }
    $acl = Get-Acl -LiteralPath $Path
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($rule in @($acl.Access)) { [void]$acl.RemoveAccessRuleAll($rule) }
    foreach ($name in @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
            'NT AUTHORITY\SYSTEM','BUILTIN\Administrators') | Select-Object -Unique) {
        $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($name,
            'FullControl','ContainerInherit,ObjectInherit','None','Allow'))
    }
    Set-Acl -LiteralPath $Path -AclObject $acl
}
function Mk([string] $Path) {
    [void](New-Item -ItemType Directory -Path $Path -Force)
    Protect $Path
}
function Put([string] $Path, [string] $Value) {
    [IO.File]::WriteAllText($Path, $Value, [Text.UTF8Encoding]::new($false))
}
function Sha([string] $Path) {
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}
function Fixture([bool] $Tamper, [bool] $Legacy = $false, [bool] $Empty = $false,
        [bool] $RepositoryConfigPresent = $true, [string] $SchemaVersion = '46') {
    if ($SchemaVersion -notmatch '^[1-9][0-9]*$') { throw 'Invalid synthetic schema version.' }
    $version = if ($Legacy) { '21' } else { $SchemaVersion }
    $id = 'dump-20260923T200000Z-' + [guid]::NewGuid().ToString('N').Substring(0,8)
    $root = Join-Path $base $id
    Mk $root
    Put (Join-Path $root 'ROWAD_RECOVERY_GENERATION.marker') "ROWAD_RECOVERY_GENERATION_V1:$id"
    foreach ($sub in @('uploads','uploads\final','uploads\staging','uploads\multipart-temp',
            'config','config\pki-public','config\release','secrets','secrets\tls-server','secrets\pki-ca',
            'release','release\runtime','release\runtime\backend','release\images',
            'release\inventory','release\inventory\deployment')) {
        Mk (Join-Path $root $sub)
    }
    $public = @('setup.json','upload-policy.properties','approved-logos.txt',
        'pki-public\rowad-local-ca.crt','pki-public\issuance.json',
        'backup-repository-path.txt','backup-run.json','backup-repository.config.json')
    foreach ($name in $public) {
        if ($name -eq 'backup-repository.config.json' -and -not $RepositoryConfigPresent) { continue }
        Put (Join-Path $root "config\$name") "public-$name"
    }
    $secret = @('app.env','postgres-admin-password.txt','backup-db-password.txt',
        'backup-repository-password.txt','tls-server\fullchain.pem',
        'tls-server\privkey.pem','pki-ca\rowad-local-ca.pfx')
    foreach ($name in $secret) { Put (Join-Path $root "secrets\$name") "secret-$name" }
    $artifacts = @()
    foreach ($name in @('runtime/backend/rowad-backend.jar','runtime/backend/rowad-renderer.jar',
            'images/app.tar','images/web.tar','images/db.tar','images/maintenance.tar')) {
        $file = Join-Path $root ('release\' + $name.Replace('/','\'))
        Put $file "release-$name"
        $artifacts += [ordered]@{ path = $name; bytes = (Get-Item $file).Length; sha256 = Sha $file }
    }
    $runtimePath = Join-Path $root 'release\runtime\manifest.json'
    Put $runtimePath ('{"schema":{"latestVersion":"' + $version + '"}}')
    $artifacts += [ordered]@{ path = 'runtime/manifest.json'; bytes = (Get-Item $runtimePath).Length;
        sha256 = Sha $runtimePath }
    $composePath = Join-Path $root 'release\inventory\deployment\compose.yaml'
    Put $composePath 'fixture: compose'
    $artifacts += [ordered]@{ path = 'inventory/deployment/compose.yaml';
        bytes = (Get-Item $composePath).Length; sha256 = Sha $composePath }
    $images = @(@('app','web','db','maintenance') | ForEach-Object {
        [ordered]@{ service = $_; pinnedReference = "rowad/${_}@sha256:$('a' * 64)";
            imageId = 'sha256:' + ('a' * 64); archive = "images/$_.tar";
            archiveSha256 = Sha (Join-Path $root "release\images\$_.tar");
            platform = 'linux/amd64' }
    })
    $manifestPath = Join-Path $root 'release\manifest.json'
    Put $manifestPath (([ordered]@{ manifestVersion = 2; releaseId = 'fixture-release';
        status = 'FINAL_PENDING_APPROVAL'; targetPlatform = 'linux/amd64';
        images = $images; artifacts = $artifacts } | ConvertTo-Json -Depth 8))
    [IO.File]::Copy($manifestPath, (Join-Path $root 'config\release\manifest.json'))
    Put (Join-Path $root 'config\installation.json') (([ordered]@{
        releaseId = 'fixture-release'; releaseManifestSha256 = Sha $manifestPath } | ConvertTo-Json))
    [IO.File]::Copy($composePath, (Join-Path $root 'config\release\compose.yaml'))
    Put (Join-Path $root 'config\release\production.env') 'FIXTURE=only'
    $dump = Join-Path $base "$id.dump"
    [IO.File]::WriteAllBytes($dump, [Text.Encoding]::ASCII.GetBytes('PGDMPfixture'))
    $list = Join-Path $base "$id.list"
    Put $list "; PostgreSQL database dump`n1; 0 TABLE public fixture`n"
    Put (Join-Path $base "$id.metadata") "serverVersionNum=170011`nclientMajor=17`nschemaVersion=$version`n"
    Put (Join-Path $base "$id.recovery.json") (([ordered]@{
        generation = $id; sanityCheck = 'PG_RESTORE_LIST_ONLY'; migrationVersion = $version;
        appVersion = 'fixture-release';
        dumpCompletedAtUtc = [DateTimeOffset]::UtcNow.AddSeconds(-2).ToString('o');
        dumpSha256 = Sha $dump; listSha256 = Sha $list } | ConvertTo-Json))
    $rows = @()
    $contents = if ($Empty) { @() } else { @('shared retained design','complaint-only retained file') }
    foreach ($content in $contents) {
        $fileId = [guid]::NewGuid().ToString('D')
        $key = [guid]::NewGuid().ToString('D')
        $directory = Join-Path $root "uploads\final\$key"
        Mk $directory
        $blob = Join-Path $directory 'blob'
        Put $blob $content
        $rows += [ordered]@{ fileId = $fileId; key = $key; blob = $blob;
            bytes = (Get-Item $blob).Length; hash = Sha $blob }
    }
    Put (Join-Path $root 'uploads\staging\abandoned.part') 'excluded upload'
    Put (Join-Path $root 'uploads\multipart-temp\request.tmp') 'excluded multipart'
    $csv = 'file_id,storage_key,byte_size,sha256,attachment_count'
    if (-not $Legacy) { $csv += ',task_attachment_count,complaint_attachment_count' }
    $csv += "`n"
    for ($index = 0; $index -lt $rows.Count; $index++) {
        $row = $rows[$index]
        $counts = if ($Legacy) { '1' } elseif ($index -eq 0) { '3,2,1' } else { '1,0,1' }
        $csv += "$($row.fileId),$($row.key),$($row.bytes),$($row.hash),$counts`n"
    }
    Put (Join-Path $root 'references.csv') $csv
    $facts = [ordered]@{
        schemaVersion = $(if ($Legacy) { 1 } else { 2 }); sourceCutoffUtc = [DateTimeOffset]::UtcNow.ToString('o');
        migrationVersion = $version; referencedFileCount = $rows.Count;
        attachmentReferenceCount = $(if ($Legacy) { $rows.Count } else { $rows.Count * 2 });
        companySettingsCount = 1; brandAssetCount = 1; invoiceCount = 2;
        invoicePdfCount = 1; receiptCount = 1; receiptPdfCount = 1 }
    if (-not $Legacy) {
        $facts.referenceTypes = @('task_attachment','complaint_attachment')
        $facts.referencedStorageKeyCount = $rows.Count
        $facts.referenceCounts = @{ task_attachment=$rows.Count; complaint_attachment=$rows.Count }
    }
    Put (Join-Path $root 'database-facts.json') ($facts | ConvertTo-Json -Depth 5)
    if ($Tamper) { Put $rows[1].blob 'tampered bytes' }
    return [pscustomobject]@{ Root = $root; Id = $id; Rows = $rows;
        ApprovedHash = Sha $manifestPath }
}
function InvokeBuilder([object] $Fixture, [switch] $Cleanup) {
    $args = @('-NoProfile','-File',$builder,'-GenerationDirectory',$Fixture.Root,
        '-UploadRoot',(Join-Path $Fixture.Root 'uploads'),
        '-ConfigRoot',(Join-Path $Fixture.Root 'config'),
        '-SecretRoot',(Join-Path $Fixture.Root 'secrets'),
        '-ReleaseBundle',(Join-Path $Fixture.Root 'release'),
        '-ApprovedReleaseManifestSha256',$Fixture.ApprovedHash,'-DisposableProbe')
    if ($Cleanup) { $args += '-CleanupOwnedSecrets' }
    $output = & pwsh @args 2>&1 | Out-String
    return [pscustomobject]@{ Exit = $LASTEXITCODE; Output = $output }
}
$good = Fixture $false
$result = InvokeBuilder $good
if ($result.Exit -ne 0) { throw "Recovery builder failed: $($result.Output)" }
$manifest = Get-Content -LiteralPath (Join-Path $good.Root 'recovery-manifest.json') -Raw |
    ConvertFrom-Json -AsHashtable -DateKind String
$included = @(Get-Content -LiteralPath (Join-Path $good.Root 'include-files.txt'))
if ($manifest.schemaVersion -ne 2 -or $manifest.inventory.schemaVersion -ne 2 -or $manifest.finalizedFiles.uniqueCount -ne 2 -or
    $manifest.finalizedFiles.uniqueStorageKeyCount -ne 2 -or
    $manifest.finalizedFiles.attachmentReferenceCount -ne 4 -or
    $manifest.finalizedFiles.referenceSchemaVersion -ne 2 -or
    ($manifest.finalizedFiles.referenceTypes -join ',') -ne 'task_attachment,complaint_attachment' -or
    $manifest.finalizedFiles.referenceCounts.task_attachment -ne 2 -or
    $manifest.finalizedFiles.referenceCounts.complaint_attachment -ne 2 -or
    $manifest.database.invoicePdfInDumpCount -ne 1 -or
    $included.Count -ne (10 + 19 + 2) -or
    @($manifest.protectedConfiguration | Where-Object path -eq 'config/setup.json').Count -ne 1 -or
    @($manifest.protectedConfiguration | Where-Object path -eq 'config/backup-repository.config.json').Count -ne 1 -or
    @($included | Where-Object { $_ -match '/uploads/staging|multipart-temp|reports-temp|/logs/' }).Count -ne 0) {
    throw 'Recovery manifest counts or exact include set are wrong.'
}
$indexRecords = @(Get-Content -LiteralPath (Join-Path $good.Root 'file-references.jsonl') | ForEach-Object { $_ | ConvertFrom-Json -AsHashtable -DateKind String })
if ($indexRecords.Count -ne 2 -or $indexRecords[0].schemaVersion -ne 2 -or $indexRecords[0].attachmentCount -ne 3 -or
    ($indexRecords[0].referenceTypes -join ',') -ne 'task_attachment,complaint_attachment' -or
    $indexRecords[0].referenceCounts.task_attachment -ne 2 -or $indexRecords[0].referenceCounts.complaint_attachment -ne 1 -or
    ($indexRecords[1].referenceTypes -join ',') -ne 'complaint_attachment' -or
    $indexRecords[1].referenceCounts.task_attachment -ne 0 -or $indexRecords[1].referenceCounts.complaint_attachment -ne 1) {
    throw 'Per-file durable reference type/count provenance was lost.'
}
foreach ($row in $good.Rows) {
    if (@($included | Where-Object { $_ -eq "/uploads/final/$($row.key)/blob" }).Count -ne 1) {
        throw 'A retained business file was omitted or duplicated.'
    }
}
$repository = Join-Path $good.Root 'repository'
Mk $repository
$resticPassword = Join-Path $good.Root 'restic-test-password.txt'
Put $resticPassword 'disposable-restic-password-only'
$repositoryMount = 'type=bind,src=' + $repository + ',dst=/repository'
$passwordMount = 'type=bind,src=' + $resticPassword + ',dst=/run/secrets/restic-password,readonly'
$stageMount = 'type=bind,src=' + $base + ',dst=/staging,readonly'
$uploadMount = 'type=bind,src=' + (Join-Path $good.Root 'uploads') + ',dst=/uploads,readonly'
$entrypointMount = 'type=bind,src=' + (Join-Path $repo 'deployment/maintenance-entrypoint.sh') + ',dst=/tmp/entrypoint.sh,readonly'
& docker run --rm --pull never --network none --user 0:0 --entrypoint restic `
    --mount $repositoryMount --mount $passwordMount $MaintenanceImage `
    -r /repository --password-file /run/secrets/restic-password init | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Disposable restic repository initialization failed.' }
$snapshotOutput = & docker run --rm --pull never --network none --user 0:0 `
    --entrypoint /bin/sh --mount $repositoryMount --mount $passwordMount `
    --mount $stageMount --mount $uploadMount --mount $entrypointMount `
    $MaintenanceImage /tmp/entrypoint.sh backup $good.Id 2>&1 | Out-String
if ($LASTEXITCODE -ne 0) { throw "Exact-list restic backup failed: $snapshotOutput" }
$snapshotPaths = @(& docker run --rm --pull never --network none --user 0:0 `
    --entrypoint restic --mount $repositoryMount --mount $passwordMount `
    $MaintenanceImage -r /repository `
    --password-file /run/secrets/restic-password ls latest --json | ForEach-Object {
        if ($_ -and $_.StartsWith('{')) { ($_ | ConvertFrom-Json).path }
    })
if ($LASTEXITCODE -ne 0 -or
    @($snapshotPaths | Where-Object { $_ -match '/uploads/staging|multipart-temp|reports-temp|/logs/' }).Count -ne 0) {
    throw 'Restic snapshot included transient or unwanted paths.'
}
foreach ($row in $good.Rows) {
    if (@($snapshotPaths | Where-Object { $_ -eq "/uploads/final/$($row.key)/blob" }).Count -ne 1) {
        throw 'Restic snapshot omitted or duplicated a retained file.'
    }
}
# Restore the encrypted snapshot and exercise the same inventory validator used
# by snapshot health and all staged/host restore consumers, before secret cleanup.
$restored = Join-Path $good.Root 'snapshot-restored'
Mk $restored
& docker run --rm --pull never --network none --user 0:0 --entrypoint restic `
    --mount $repositoryMount --mount $passwordMount `
    --mount ("type=bind,src=$restored,dst=/restored") $MaintenanceImage `
    -r /repository --password-file /run/secrets/restic-password restore latest --target /restored | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Disposable snapshot restore failed.' }
$resolve = { param($p) Join-Path $restored $p.TrimStart('/').Replace('/','\') }
$restoredManifest = Get-Content -LiteralPath (& $resolve "/staging/$($good.Id)/recovery-manifest.json") -Raw | ConvertFrom-Json -AsHashtable -DateKind String
$checked = Assert-RowadRecoveryFileInventory -Manifest $restoredManifest -ResolveFile $resolve
if ($checked.Records.Count -ne 2 -or $checked.Included.Count -ne $included.Count) { throw 'Restored inventory validation omitted durable blobs.' }
[void](Assert-RowadSnapshotArchiveIntegrity -Manifest $restoredManifest -ResolveFile $resolve)
foreach ($entry in $restoredManifest.protectedConfiguration) {
    $file = & $resolve "/staging/$($good.Id)/secure-config/$($entry.path)"
    if ((Get-Item -LiteralPath $file).Length -ne [long]$entry.bytes -or (Sha $file) -ne $entry.sha256) {
        throw 'Encrypted snapshot did not preserve protected configuration bytes.'
    }
}
$versionBad = ($restoredManifest | ConvertTo-Json -Depth 20) | ConvertFrom-Json -AsHashtable -DateKind String
$versionBad.schemaVersion=1
$rejectVersion=$false
try { [void](Assert-RowadRecoveryFileInventory -Manifest $versionBad -ResolveFile $resolve) } catch { $rejectVersion=$_.Exception.Message -like 'Unsupported recovery inventory*' }
if (-not $rejectVersion) { throw 'Old recovery manifest was accepted by current inventory validation.' }
$includePath = & $resolve "/staging/$($good.Id)/include-files.txt"
$originalIncludes = [IO.File]::ReadAllText($includePath)
[IO.File]::WriteAllText($includePath, $originalIncludes + "/uploads/final/$($good.Rows[0].key)/blob`n")
$restoredManifest.inventory.includeListSha256 = Sha $includePath
$rejectDuplicate=$false
try { [void](Assert-RowadRecoveryFileInventory -Manifest $restoredManifest -ResolveFile $resolve) } catch { $rejectDuplicate=$_.Exception.Message -like '*duplicate or unexpected*' }
if (-not $rejectDuplicate) { throw 'Rehashed duplicate include was accepted.' }
[IO.File]::WriteAllText($includePath, $originalIncludes)
$restoredManifest.inventory.includeListSha256 = Sha $includePath
$csvPath = & $resolve "/staging/$($good.Id)/references.csv"
$originalCsv=[IO.File]::ReadAllText($csvPath)
[IO.File]::WriteAllText($csvPath, $originalCsv.Replace(($originalCsv.Split("`n")[2].Split(',')[0]),'eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee'))
$restoredManifest.finalizedFiles.sourceIndexSha256=Sha $csvPath
$rejectMismatch=$false
try { [void](Assert-RowadRecoveryFileInventory -Manifest $restoredManifest -ResolveFile $resolve) } catch { $rejectMismatch=$_.Exception.Message -like '*unindexed file ID*' }
if (-not $rejectMismatch) { throw 'Rehashed CSV/index identity mismatch was accepted.' }
[IO.File]::WriteAllText($csvPath,$originalCsv)
$restoredManifest.finalizedFiles.sourceIndexSha256=Sha $csvPath
# Reproduce the dangerous case: every exported artifact agrees on an incomplete
# task-only inventory. Verify it against a separately reconstructed real database.
$sourceName='rowad-inventory-source-'+[guid]::NewGuid().ToString('N').Substring(0,12)
$sourceId=$null
try {
    $sourceId=(& docker run -d --rm --pull never --network none --name $sourceName `
        --label rowad.disposable=inventory-completeness --env POSTGRES_HOST_AUTH_METHOD=trust `
        postgres@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652 | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or $sourceId -notmatch '^[a-f0-9]{64}$') { throw 'Independent inventory database failed to start.' }
    $ready=$false
    for ($i=0;$i -lt 60;$i++) {
        & docker exec -u postgres $sourceId pg_isready -U postgres -d postgres *> $null
        if ($LASTEXITCODE -eq 0) {$ready=$true;break}; Start-Sleep -Seconds 1
    }
    if (-not $ready) {throw 'Independent inventory database did not become ready.'}
    $csvRows=@(Import-Csv -LiteralPath $csvPath)
    $create='CREATE TABLE file_object(id uuid PRIMARY KEY,storage_key uuid UNIQUE NOT NULL,byte_size bigint,sha256 text); CREATE TABLE task_attachment(file_id uuid REFERENCES file_object(id)); CREATE TABLE complaint_attachment(file_id uuid UNIQUE REFERENCES file_object(id));'
    foreach($row in $csvRows) {
        $create += "INSERT INTO file_object VALUES ('$($row.file_id)','$($row.storage_key)',$($row.byte_size),'$($row.sha256)');"
        for($n=0;$n -lt [long]$row.task_attachment_count;$n++) {$create += "INSERT INTO task_attachment VALUES ('$($row.file_id)');"}
        for($n=0;$n -lt [long]$row.complaint_attachment_count;$n++) {$create += "INSERT INTO complaint_attachment VALUES ('$($row.file_id)');"}
    }
    & docker exec -u postgres $sourceId psql -X -q -v ON_ERROR_STOP=1 -d postgres -c $create | Out-Null
    if($LASTEXITCODE -ne 0) {throw 'Independent inventory database setup failed.'}
    $queryIndependent={param($q)
        $out=& docker exec -u postgres $sourceId psql -X -At -v ON_ERROR_STOP=1 -d postgres -c $q | Out-String
        if($LASTEXITCODE -ne 0) {throw 'Independent inventory database query failed.'};return $out.Trim()
    }
    [void](Assert-RowadRestoredFileReferences -Query $queryIndependent -Manifest $restoredManifest -Records $checked.Records)
    $indexPath=& $resolve "/staging/$($good.Id)/file-references.jsonl"
    $factsPath=& $resolve "/staging/$($good.Id)/database-facts.json"
    $record=($checked.Records[0] | ConvertTo-Json -Depth 10) | ConvertFrom-Json -AsHashtable -DateKind String
    $record.referenceCounts.complaint_attachment=0; $record.attachmentCount=2; $record.referenceTypes=@('task_attachment')
    [IO.File]::WriteAllText($indexPath,($record | ConvertTo-Json -Depth 10 -Compress)+"`n")
    $csvLines=$originalCsv.Split("`n");$fields=$csvLines[1].Split(',');$fields[4]='2';$fields[6]='0'
    [IO.File]::WriteAllText($csvPath,$csvLines[0]+"`n"+($fields -join ',')+"`n")
    $facts=Get-Content -LiteralPath $factsPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    $facts.referencedFileCount=1;$facts.referencedStorageKeyCount=1;$facts.attachmentReferenceCount=2;$facts.referenceCounts.complaint_attachment=0
    [IO.File]::WriteAllText($factsPath,($facts | ConvertTo-Json -Depth 10))
    $omitPath="/uploads/final/$($csvRows[1].storage_key)/blob"
    $incompleteIncludes=@($originalIncludes.Split("`n") | Where-Object {$_ -ne '' -and $_ -ne $omitPath})
    [IO.File]::WriteAllText($includePath,($incompleteIncludes -join "`n")+"`n")
    $restoredManifest.finalizedFiles.uniqueCount=1;$restoredManifest.finalizedFiles.uniqueStorageKeyCount=1
    $restoredManifest.finalizedFiles.attachmentReferenceCount=2;$restoredManifest.finalizedFiles.referenceCounts.complaint_attachment=0
    $restoredManifest.finalizedFiles.indexSha256=Sha $indexPath;$restoredManifest.finalizedFiles.sourceIndexSha256=Sha $csvPath
    $restoredManifest.inventory.databaseFactsSha256=Sha $factsPath;$restoredManifest.inventory.includeListSha256=Sha $includePath
    Put (& $resolve "/staging/$($good.Id)/recovery-manifest.json") ($restoredManifest | ConvertTo-Json -Depth 15)
    $coherent=Assert-RowadRecoveryFileInventory -Manifest $restoredManifest -ResolveFile $resolve
    if($coherent.Records.Count -ne 1) {throw 'Coherent negative fixture did not preserve the task-only inventory.'}
    $rejectedIncomplete=$false
    try {[void](Assert-RowadRestoredFileReferences -Query $queryIndependent -Manifest $restoredManifest -Records $coherent.Records)}
    catch {$rejectedIncomplete=$_.Exception.Message -like 'Independent restored database*'}
    if(-not $rejectedIncomplete) {throw 'Coherent task-only facts/index/includes/manifest passed independent database verification.'}
} finally {
    if($sourceId) {
        $identity=(& docker inspect --format '{{.Name}}|{{index .Config.Labels "rowad.disposable"}}' $sourceId | Out-String).Trim()
        if($identity -ne "/$sourceName|inventory-completeness") {throw 'Independent inventory database identity changed.'}
        & docker rm -f -v $sourceId | Out-Null
    }
}
$cleanup = InvokeBuilder $good -Cleanup
if ($cleanup.Exit -ne 0 -or
    (Test-Path -LiteralPath (Join-Path $good.Root 'secure-config\secrets\app.env')) -or
    -not (Test-Path -LiteralPath (Join-Path $good.Root 'secure-config\config\upload-policy.properties'))) {
    throw 'Owned temporary secret cleanup removed wrong files or failed.'
}
$bad = Fixture $true
$rejected = InvokeBuilder $bad
if ($rejected.Exit -eq 0 -or $rejected.Output -notmatch 'length or SHA-256 mismatch' -or
    (Test-Path -LiteralPath (Join-Path $bad.Root 'recovery-manifest.json'))) {
    throw 'Changed referenced blob was accepted as a complete recovery set.'
}
$null = InvokeBuilder $bad -Cleanup
$cases = [Collections.Generic.List[object]]::new()
$cases.Add(@{ name='mixed-shared-and-complaint-only'; state='PASS'; root=$good.Root; uniqueFiles=2; taskReferences=2; complaintReferences=2; exactResticIncludes='PASS'; restoredInventoryValidation='PASS'; protectedConfigurationRestored='PASS'; repositoryInitializationConfigCaptured=$true; oldVersionRejected=$true; rehashedDuplicateIncludeRejected=$true; rehashedCsvIdentityMismatchRejected=$true; coherentAllArtifactsTaskOnlyAcceptedLocally=$true; coherentAllArtifactsTaskOnlyRejectedByIndependentDatabase=$true })
$cases.Add(@{ name='tampered-complaint-only-blob'; state='PASS'; rejected=$true; root=$bad.Root })
foreach ($name in @('legacy-before-complaints','empty-current','wrong-type-totals','wrong-row-type-counts','duplicate-storage-key','legacy-after-complaints','header-only-object-list','without-repository-config')) {
    $fixture = Fixture $false ($name -like 'legacy-*') ($name -eq 'empty-current') ($name -ne 'without-repository-config')
    $expectedError = if ($name -like 'legacy-*') { 'Database recovery facts are incomplete' } else { $null }
    if ($name -in @('wrong-type-totals','legacy-after-complaints')) {
        $factsPath = Join-Path $fixture.Root 'database-facts.json'
        $facts = Get-Content -LiteralPath $factsPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
        if ($name -eq 'wrong-type-totals') {
            $facts.referenceCounts.complaint_attachment++
            $facts.attachmentReferenceCount++
            $expectedError = 'durable attachment counts disagree'
        } else {
            $facts.migrationVersion = '46'
            $expectedError = 'Database recovery facts are incomplete'
        }
        Put $factsPath ($facts | ConvertTo-Json -Depth 5)
    } elseif ($name -eq 'header-only-object-list') {
        # The old phrase check accepted this invented header. A real listing must
        # contain archive objects, even when list/dump-stage hashes agree.
        $list = Join-Path $base "$($fixture.Id).list"
        Put $list "; PostgreSQL database dump`n; Selected TOC Entries:`n"
        $recordPath = Join-Path $base "$($fixture.Id).recovery.json"
        $record = Get-Content -LiteralPath $recordPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
        $record.listSha256 = Sha $list
        Put $recordPath ($record | ConvertTo-Json)
        $expectedError = 'Custom-format database dump/list are absent or invalid'
    } elseif ($name -in @('wrong-row-type-counts','duplicate-storage-key')) {
        $path = Join-Path $fixture.Root 'references.csv'
        $lines = @(Get-Content -LiteralPath $path)
        if ($name -eq 'wrong-row-type-counts') {
            $fields = $lines[1].Split(','); $fields[5] = '99'; $lines[1] = $fields -join ','
            $expectedError = 'type counts do not reconcile'
        } else {
            $fields = $lines[2].Split(','); $fields[1] = $lines[1].Split(',')[1]; $lines[2] = $fields -join ','
            $expectedError = 'invalid or duplicated'
        }
        Put $path (($lines -join "`n") + "`n")
    }
    $outcome = InvokeBuilder $fixture
    if ($expectedError) {
        if ($outcome.Exit -eq 0 -or $outcome.Output -notmatch $expectedError -or
            (Test-Path -LiteralPath (Join-Path $fixture.Root 'recovery-manifest.json'))) {
            throw "Unsafe reference fixture was not rejected ($name): $($outcome.Output)"
        }
    } else {
        if ($outcome.Exit -ne 0) { throw "Reference compatibility fixture failed ($name): $($outcome.Output)" }
        $built = Get-Content -LiteralPath (Join-Path $fixture.Root 'recovery-manifest.json') -Raw | ConvertFrom-Json -AsHashtable -DateKind String
        $expected = if ($name -eq 'empty-current') { 0 } else { 2 }
        if ($built.finalizedFiles.uniqueCount -ne $expected -or $built.finalizedFiles.uniqueStorageKeyCount -ne $expected) {
            throw "Reference compatibility count mismatch: $name"
        }
        if ($name -eq 'without-repository-config' -and
            @($built.protectedConfiguration | Where-Object path -eq 'config/backup-repository.config.json').Count -ne 0) {
            throw 'Absent optional repository configuration was invented.'
        }
    }
    $null = InvokeBuilder $fixture -Cleanup
    $cases.Add(@{ name=$name; state='PASS'; rejected=[bool]$expectedError; root=$fixture.Root })
}
if ($ResultPath) {
    @{ state='PASS'; cases=@($cases); builderSha256=Sha $builder; productionTouched=$false;
        checkedAtUtc=[DateTimeOffset]::UtcNow.ToString('o') } | ConvertTo-Json -Depth 8 |
        Set-Content -LiteralPath $ResultPath -Encoding utf8
}
Write-Output "PASS v2 restored inventory, exact restic includes, coherent omission rejected independently, empty inventory and legacy/unsafe-reference rejection: $($good.Root)"
