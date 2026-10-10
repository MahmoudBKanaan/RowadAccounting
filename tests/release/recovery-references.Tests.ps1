[CmdletBinding()]
param([string] $ResultPath, [string] $MaintenanceImage = 'rowad/maintenance:18-07-local')

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../../deployment/scripts/Recovery-FileInventory.ps1')
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$scriptFile = Join-Path $repo 'deployment/maintenance-entrypoint.sh'
$suffix = [guid]::NewGuid().ToString('N').Substring(0, 10)
$network = "rowad-references-$suffix"
$database = "rowad-references-db-$suffix"
$root = Join-Path 'C:\RowadBuildCache\disposable\20-05-references-probe' $suffix
$generation = "dump-20260923T200000Z-$($suffix.Substring(0,8))"
$dbId = $null
$networkCreated = $false
function Cleanup {
    if ($dbId) {
        $name = (& docker inspect --format '{{.Name}}' $dbId 2>$null | Out-String).Trim()
        $label = (& docker inspect --format '{{index .Config.Labels "rowad.disposable"}}' $dbId 2>$null | Out-String).Trim()
        if ($name -eq "/$database" -and $label -eq '20-05-references') { & docker rm -f -v $dbId | Out-Null }
    }
    if ($networkCreated) {
        $label = (& docker network inspect --format '{{index .Labels "rowad.disposable"}}' $network 2>$null | Out-String).Trim()
        if ($label -eq '20-05-references') { & docker network rm $network | Out-Null }
    }
}
trap { Cleanup; break }
[void](New-Item -ItemType Directory -Path (Join-Path $root $generation) -Force)
$secret = Join-Path $root 'backup-db-password.txt'
[IO.File]::WriteAllText($secret, "disposable-only-password`n")
[IO.File]::WriteAllText((Join-Path $root "$generation.dump"), 'PGDMP fixture')
[IO.File]::WriteAllText((Join-Path $root "$generation.recovery.json"), '{}')
$networkId = (& docker network create --label rowad.disposable=20-05-references $network | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $networkId -notmatch '^[a-f0-9]{64}$') { throw 'Disposable network setup failed.' }
$networkCreated = $true
$dbId = (& docker run -d --pull never --name $database --network $network --network-alias db `
    --label rowad.disposable=20-05-references -e POSTGRES_PASSWORD=disposable-admin-only `
    postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652 | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $dbId -notmatch '^[a-f0-9]{64}$') { throw 'Disposable PostgreSQL setup failed.' }
$deadline = [DateTimeOffset]::UtcNow.AddSeconds(60)
do {
    & docker exec $dbId pg_isready -h 127.0.0.1 -U postgres -d postgres | Out-Null
    if ($LASTEXITCODE -eq 0) { break }
    Start-Sleep -Seconds 1
} while ([DateTimeOffset]::UtcNow -lt $deadline)
if ($LASTEXITCODE -ne 0) { throw 'Disposable PostgreSQL never became ready.' }
@'
CREATE ROLE rowad_backup LOGIN PASSWORD 'disposable-only-password';
GRANT pg_read_all_data TO rowad_backup;
CREATE DATABASE rowad;
'@ | & docker exec -i $dbId psql -X -v ON_ERROR_STOP=1 -U postgres -d postgres | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Could not prepare disposable backup role/database.' }
@'
CREATE TABLE app_user(id uuid PRIMARY KEY);
CREATE TABLE file_object(id uuid PRIMARY KEY, storage_key uuid NOT NULL UNIQUE, byte_size bigint NOT NULL, sha256 text NOT NULL);
CREATE TABLE task_attachment(file_id uuid NOT NULL REFERENCES file_object(id));
CREATE TABLE complaint_attachment(file_id uuid NOT NULL UNIQUE REFERENCES file_object(id));
CREATE TABLE company_settings(id integer);
CREATE TABLE brand_asset(id uuid);
CREATE TABLE invoice(id uuid, pdf_bytes bytea, pdf_sha256 text);
CREATE TABLE receipt(id uuid, pdf_bytes bytea, pdf_sha256 text);
CREATE TABLE flyway_schema_history(installed_rank integer, version text, success boolean);
CREATE TABLE report_job(id integer);
CREATE TABLE temporary_upload(id integer);
CREATE TABLE file_cleanup_job(id integer);
CREATE TABLE SPRING_SESSION(primary_id text);
CREATE TABLE maintenance_state(singleton_id integer PRIMARY KEY, phase text,
    business_writes_blocked boolean, lease_token uuid, owner_id text,
    heartbeat_at timestamptz, lease_expires_at timestamptz,
    updated_at timestamptz, version bigint);
CREATE TABLE document_job(state text, next_attempt_at timestamptz,
    claimed_at timestamptz, claim_token uuid, lease_expires_at timestamptz,
    worker_id text, completed_at timestamptz, created_at timestamptz,
    updated_at timestamptz, version bigint);
INSERT INTO app_user VALUES ('00000000-0000-0000-0000-000000000001');
INSERT INTO file_object VALUES ('11111111-1111-1111-1111-111111111111',
 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', 7, repeat('b',64));
INSERT INTO task_attachment VALUES ('11111111-1111-1111-1111-111111111111');
INSERT INTO task_attachment VALUES ('11111111-1111-1111-1111-111111111111');
INSERT INTO complaint_attachment VALUES ('11111111-1111-1111-1111-111111111111');
INSERT INTO file_object VALUES ('22222222-2222-2222-2222-222222222222',
 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb', 9, repeat('c',64));
INSERT INTO complaint_attachment VALUES ('22222222-2222-2222-2222-222222222222');
INSERT INTO file_object VALUES ('99999999-9999-9999-9999-999999999999',
 'cccccccc-cccc-cccc-cccc-cccccccccccc', 3, repeat('d',64));
INSERT INTO company_settings VALUES (1);
INSERT INTO brand_asset VALUES ('22222222-2222-2222-2222-222222222222');
INSERT INTO invoice VALUES ('33333333-3333-3333-3333-333333333333', decode('aa','hex'), encode(sha256(decode('aa','hex')),'hex'));
INSERT INTO receipt VALUES ('44444444-4444-4444-4444-444444444444', decode('bb','hex'), encode(sha256(decode('bb','hex')),'hex'));
INSERT INTO flyway_schema_history VALUES (1,'46',true);
INSERT INTO report_job VALUES (1);
INSERT INTO temporary_upload VALUES (1);
INSERT INTO file_cleanup_job VALUES (1);
INSERT INTO SPRING_SESSION VALUES ('stale');
INSERT INTO maintenance_state(singleton_id,phase,business_writes_blocked,version)
    VALUES (1,'QUIESCED',true,1);
INSERT INTO document_job VALUES ('RUNNING',NULL,CURRENT_TIMESTAMP,
 '55555555-5555-5555-5555-555555555555',CURRENT_TIMESTAMP + INTERVAL '1 hour',
 'stale-worker',NULL,CURRENT_TIMESTAMP - INTERVAL '1 hour',CURRENT_TIMESTAMP,1);
'@ | & docker exec -i $dbId psql -X -v ON_ERROR_STOP=1 -U postgres -d rowad | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Could not seed disposable reference rows.' }
$stagingMount = 'type=bind,src=' + $root + ',dst=/staging'
$secretMount = 'type=bind,src=' + $secret + ',dst=/run/secrets/backup-db-password,readonly'
$scriptMount = 'type=bind,src=' + $scriptFile + ',dst=/tmp/entrypoint.sh,readonly'
function Sql([string] $Id, [string] $Query) {
    $value = & docker exec $Id psql -X -At -v ON_ERROR_STOP=1 -U postgres -d rowad -c $Query 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0) { throw "Disposable SQL failed: $value" }
    return $value.Trim()
}
# Load only the count verifier, never the destructive host recovery entry point.
$tokens = $null; $errors = $null
$ast = [Management.Automation.Language.Parser]::ParseFile(
    (Join-Path $repo 'deployment/scripts/Restore-Host.ps1'), [ref]$tokens, [ref]$errors)
if ($errors.Count) { throw 'Restore-Host count verifier source did not parse.' }
$function = $ast.Find({ param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq 'AssertCounts' }, $true)
Invoke-Expression $function.Extent.Text
$cases = [Collections.Generic.List[object]]::new()
function ExportCase([string] $Name, [long] $Files, [long] $Task, [long] $Complaint) {
    $caseGeneration = "$generation-$Name"
    [void](New-Item -ItemType Directory -Path (Join-Path $root $caseGeneration))
    [IO.File]::WriteAllText((Join-Path $root "$caseGeneration.dump"), 'PGDMP fixture')
    [IO.File]::WriteAllText((Join-Path $root "$caseGeneration.recovery.json"), '{}')
    $output = & docker run --rm --pull never --network $network --user 0:0 `
        --entrypoint /bin/sh --env ROWAD_DATABASE_NAME=rowad `
        --mount $stagingMount --mount $secretMount --mount $scriptMount `
        $MaintenanceImage /tmp/entrypoint.sh references $caseGeneration 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0) { throw "Reference export failed: $output" }
    $csvPath = Join-Path $root "$caseGeneration\references.csv"
    $raw = @(Get-Content -LiteralPath $csvPath)
    $rows = @(Import-Csv -LiteralPath $csvPath)
    $facts = Get-Content -LiteralPath (Join-Path $root "$caseGeneration\database-facts.json") -Raw |
        ConvertFrom-Json -AsHashtable -DateKind String
    if ($raw[0] -ne 'file_id,storage_key,byte_size,sha256,attachment_count,task_attachment_count,complaint_attachment_count' -or
        $rows.Count -ne $Files -or @($rows.file_id | Sort-Object -Unique).Count -ne $Files -or
        @($rows.storage_key | Sort-Object -Unique).Count -ne $Files -or
        $facts.schemaVersion -ne 2 -or $facts.referencedFileCount -ne $Files -or
        $facts.referencedStorageKeyCount -ne $Files -or $facts.attachmentReferenceCount -ne ($Task + $Complaint) -or
        $facts.referenceCounts.task_attachment -ne $Task -or $facts.referenceCounts.complaint_attachment -ne $Complaint -or
        ($facts.referenceTypes -join ',') -ne 'task_attachment,complaint_attachment' -or
        $facts.invoicePdfCount -ne 1 -or $facts.receiptPdfCount -ne 1 -or
        $facts.brandAssetCount -ne 1 -or $facts.migrationVersion -ne '46') {
        throw "Exported references/types/facts did not reconcile: $Name"
    }
    $taskTotal = 0L; $complaintTotal = 0L
    foreach ($row in $rows) {
        if ([long]$row.attachment_count -ne ([long]$row.task_attachment_count + [long]$row.complaint_attachment_count) -or
            $row.file_id -eq '99999999-9999-9999-9999-999999999999') { throw 'Reference row totals or exclusions failed.' }
        $taskTotal += [long]$row.task_attachment_count; $complaintTotal += [long]$row.complaint_attachment_count
    }
    if ($taskTotal -ne $Task -or $complaintTotal -ne $Complaint) { throw 'Per-file reference counts disagree.' }
    if ($Name -eq 'mixed' -and ($raw[1] -notmatch ',7,b{64},3,2,1$' -or $raw[2] -notmatch ',9,c{64},1,0,1$')) {
        throw 'Shared/repeated references were not grouped once per file/storage key.'
    }
    $manifest = @{ schemaVersion=2; inventory=@{schemaVersion=2;csvSchemaVersion=2;indexSchemaVersion=2;includeListSchemaVersion=1}; database = @{ companySettingsCount=1; brandAssetCount=1; invoiceCount=1; invoicePdfInDumpCount=1;
        receiptCount=1; receiptPdfInDumpCount=1; migrationVersion='46' }
        finalizedFiles = @{ referenceTypes=@('task_attachment','complaint_attachment'); referenceSchemaVersion=2; uniqueCount=$Files; uniqueStorageKeyCount=$Files;
            attachmentReferenceCount=($Task+$Complaint); referenceCounts=@{ task_attachment=$Task; complaint_attachment=$Complaint } } }
    $records = @($rows | ForEach-Object { @{schemaVersion=2;fileId=$_.file_id;storageKey=$_.storage_key;bytes=[long]$_.byte_size;sha256=$_.sha256;referenceCounts=@{task_attachment=[long]$_.task_attachment_count;complaint_attachment=[long]$_.complaint_attachment_count}} })
    [void](Assert-RowadRestoredFileReferences -Query {param($q) Sql $dbId $q} -Manifest $manifest -Records $records)
    $null = AssertCounts $dbId $manifest
    $manifest.finalizedFiles.referenceCounts.complaint_attachment++
    $rejected = $false
    try { $null = AssertCounts $dbId $manifest } catch {
        if ($_.Exception.Message -notlike 'Restored business counts differ*') { throw }
        $rejected = $true
    }
    if (-not $rejected) { throw 'Wrong restored complaint count was accepted.' }
    $cases.Add(@{ name=$Name; state='PASS'; uniqueFiles=$Files; uniqueStorageKeys=$Files;
        taskReferences=$Task; complaintReferences=$Complaint; restoredCountVerifier='PASS'; independentFileIdentityVerifier='PASS';
        wrongRestoredComplaintCountRejected=$true; csvSha256=(Get-FileHash $csvPath -Algorithm SHA256).Hash.ToLowerInvariant() })
}
ExportCase 'mixed' 2 2 2
$null = Sql $dbId "DELETE FROM task_attachment; DELETE FROM complaint_attachment WHERE file_id='11111111-1111-1111-1111-111111111111'"
ExportCase 'complaint-only' 1 0 1
$null = Sql $dbId "DELETE FROM complaint_attachment; INSERT INTO task_attachment VALUES ('11111111-1111-1111-1111-111111111111'),('11111111-1111-1111-1111-111111111111')"
ExportCase 'task-only' 1 2 0
$null = Sql $dbId 'DELETE FROM task_attachment'
ExportCase 'empty' 0 0 0
Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/restore-transient-metadata.sql') -Raw |
    & docker exec -i $dbId psql -X -v ON_ERROR_STOP=1 -U postgres -d rowad | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Restore transient-metadata SQL failed on disposable PostgreSQL.' }
$sanitized = (& docker exec $dbId psql -X -At -U postgres -d rowad -c `
    "SELECT (SELECT count(*) FROM report_job), (SELECT count(*) FROM temporary_upload), (SELECT count(*) FROM file_cleanup_job), (SELECT count(*) FROM SPRING_SESSION), (SELECT state FROM document_job), (SELECT phase FROM maintenance_state), (SELECT business_writes_blocked FROM maintenance_state)" | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $sanitized -ne '0|0|0|0|RETRY|RECOVERY|t') {
    throw 'Restored transient records were still presented as available.'
}
Cleanup
if ($ResultPath) {
    @{ state='PASS'; postgresImage='postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652';
        cases=@($cases); fixtureRoot=$root; transientMetadata='PASS';
        productionTouched=$false; checkedAtUtc=[DateTimeOffset]::UtcNow.ToString('o') } |
        ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $ResultPath -Encoding utf8
}
Write-Output "PASS PostgreSQL discovery/restore counts: mixed, complaint-only, task-only, empty; shared keys deduplicated and reference types/counts recorded: $root"
