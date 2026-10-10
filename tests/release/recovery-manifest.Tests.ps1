[CmdletBinding()]
param([string] $MaintenanceImage = 'rowad/maintenance:18-07-local')

$ErrorActionPreference = 'Stop'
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
function Fixture([bool] $Tamper) {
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
    $public = @('upload-policy.properties','approved-logos.txt',
        'pki-public\rowad-local-ca.crt','pki-public\issuance.json',
        'backup-repository-path.txt','backup-run.json')
    foreach ($name in $public) { Put (Join-Path $root "config\$name") "public-$name" }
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
    Put $runtimePath '{"schema":{"latestVersion":"21"}}'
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
    Put $list "; Archive created at 2026-10-10 15:30:33 UTC`n;     Format: CUSTOM`n; Selected TOC Entries:`n1; 0 TABLE public fixture`n"
    Put (Join-Path $base "$id.metadata") "serverVersionNum=170011`nclientMajor=17`nschemaVersion=21`n"
    Put (Join-Path $base "$id.recovery.json") (([ordered]@{
        generation = $id; sanityCheck = 'PG_RESTORE_LIST_ONLY'; migrationVersion = '21';
        appVersion = 'fixture-release';
        dumpCompletedAtUtc = [DateTimeOffset]::UtcNow.AddSeconds(-2).ToString('o');
        dumpSha256 = Sha $dump; listSha256 = Sha $list } | ConvertTo-Json))
    $rows = @()
    foreach ($content in @('first retained design','second retained design')) {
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
    $csv = "file_id,storage_key,byte_size,sha256,attachment_count`n"
    foreach ($row in $rows) { $csv += "$($row.fileId),$($row.key),$($row.bytes),$($row.hash),1`n" }
    Put (Join-Path $root 'references.csv') $csv
    Put (Join-Path $root 'database-facts.json') (([ordered]@{
        schemaVersion = 1; sourceCutoffUtc = [DateTimeOffset]::UtcNow.ToString('o');
        migrationVersion = '21'; referencedFileCount = 2; attachmentReferenceCount = 2;
        companySettingsCount = 1; brandAssetCount = 1; invoiceCount = 2;
        invoicePdfCount = 1; receiptCount = 1; receiptPdfCount = 1 } | ConvertTo-Json))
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
    ConvertFrom-Json -AsHashtable
$included = @(Get-Content -LiteralPath (Join-Path $good.Root 'include-files.txt'))
if ($manifest.finalizedFiles.uniqueCount -ne 2 -or
    $manifest.finalizedFiles.attachmentReferenceCount -ne 2 -or
    $manifest.database.invoicePdfInDumpCount -ne 1 -or
    $included.Count -ne (10 + 17 + 2) -or
    @($included | Where-Object { $_ -match '/uploads/staging|multipart-temp|reports-temp|/logs/' }).Count -ne 0) {
    throw 'Recovery manifest counts or exact include set are wrong.'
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
Write-Output "PASS coherent reference and checksum inventory, exact exclusions, release identity and owned secret cleanup: $($good.Root)"
