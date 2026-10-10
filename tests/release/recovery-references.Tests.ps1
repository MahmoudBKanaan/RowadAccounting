[CmdletBinding()]
param([string] $MaintenanceImage = 'rowad/maintenance:18-07-local')

$ErrorActionPreference = 'Stop'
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
        if ($name -eq "/$database") { & docker rm -f $dbId | Out-Null }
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
    postgres:17.11-bookworm | Out-String).Trim()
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
CREATE TABLE file_object(id uuid PRIMARY KEY, storage_key uuid NOT NULL, byte_size bigint NOT NULL, sha256 text NOT NULL);
CREATE TABLE task_attachment(file_id uuid NOT NULL);
CREATE TABLE complaint_attachment(file_id uuid NOT NULL);
CREATE TABLE company_settings(id integer);
CREATE TABLE brand_asset(id uuid);
CREATE TABLE invoice(id uuid, pdf_bytes bytea);
CREATE TABLE receipt(id uuid, pdf_bytes bytea);
CREATE TABLE flyway_schema_history(installed_rank integer, version text, success boolean);
CREATE TABLE report_job(id integer);
CREATE TABLE temporary_upload(id integer);
CREATE TABLE file_cleanup_job(id integer);
CREATE TABLE SPRING_SESSION(primary_id text);
CREATE TABLE document_job(state text, next_attempt_at timestamptz,
    claimed_at timestamptz, claim_token uuid, lease_expires_at timestamptz,
    worker_id text, completed_at timestamptz, created_at timestamptz,
    updated_at timestamptz, version bigint);
CREATE TABLE maintenance_state(singleton_id integer, phase text, business_writes_blocked boolean,
    lease_token uuid, owner_id text, heartbeat_at timestamptz, lease_expires_at timestamptz,
    updated_at timestamptz, version bigint);
INSERT INTO maintenance_state VALUES (1,'IDLE',false,NULL,NULL,NULL,NULL,clock_timestamp(),0);
INSERT INTO app_user VALUES ('00000000-0000-0000-0000-000000000001');
INSERT INTO file_object VALUES ('11111111-1111-1111-1111-111111111111',
 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', 7, repeat('b',64));
INSERT INTO task_attachment VALUES ('11111111-1111-1111-1111-111111111111');
-- One file is shared across reference types; one belongs only to a complaint.
INSERT INTO complaint_attachment VALUES ('11111111-1111-1111-1111-111111111111');
INSERT INTO file_object VALUES ('55555555-5555-5555-5555-555555555555',
 'cccccccc-cccc-cccc-cccc-cccccccccccc', 9, repeat('d',64));
INSERT INTO complaint_attachment VALUES ('55555555-5555-5555-5555-555555555555');
INSERT INTO company_settings VALUES (1);
INSERT INTO brand_asset VALUES ('22222222-2222-2222-2222-222222222222');
INSERT INTO invoice VALUES ('33333333-3333-3333-3333-333333333333', decode('aa','hex'));
INSERT INTO receipt VALUES ('44444444-4444-4444-4444-444444444444', decode('bb','hex'));
INSERT INTO flyway_schema_history VALUES (1,'21',true);
INSERT INTO report_job VALUES (1);
INSERT INTO temporary_upload VALUES (1);
INSERT INTO file_cleanup_job VALUES (1);
INSERT INTO SPRING_SESSION VALUES ('stale');
INSERT INTO document_job VALUES ('RUNNING',NULL,CURRENT_TIMESTAMP,
 '55555555-5555-5555-5555-555555555555',CURRENT_TIMESTAMP + INTERVAL '1 hour',
 'stale-worker',NULL,CURRENT_TIMESTAMP - INTERVAL '1 hour',CURRENT_TIMESTAMP,1);
'@ | & docker exec -i $dbId psql -X -v ON_ERROR_STOP=1 -U postgres -d rowad | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Could not seed disposable reference rows.' }
$stagingMount = 'type=bind,src=' + $root + ',dst=/staging'
$secretMount = 'type=bind,src=' + $secret + ',dst=/run/secrets/backup-db-password,readonly'
$scriptMount = 'type=bind,src=' + $scriptFile + ',dst=/tmp/entrypoint.sh,readonly'
$output = & docker run --rm --pull never --network $network --user 0:0 `
    --entrypoint /bin/sh --env ROWAD_DATABASE_NAME=rowad `
    --mount $stagingMount --mount $secretMount --mount $scriptMount `
    $MaintenanceImage /tmp/entrypoint.sh references $generation 2>&1 | Out-String
if ($LASTEXITCODE -ne 0) { throw "Reference export failed: $output" }
$csv = @(Get-Content -LiteralPath (Join-Path $root "$generation\references.csv"))
$facts = Get-Content -LiteralPath (Join-Path $root "$generation\database-facts.json") -Raw |
    ConvertFrom-Json -AsHashtable -DateKind String
if ($csv.Count -ne 3 -or $csv[0] -ne 'file_id,storage_key,byte_size,sha256,attachment_count' -or
    $csv[1] -notmatch '^11111111-1111-1111-1111-111111111111,aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa,7,b{64},2$' -or
    $csv[2] -notmatch '^55555555-5555-5555-5555-555555555555,cccccccc-cccc-cccc-cccc-cccccccccccc,9,d{64},1$' -or
    $facts.referencedFileCount -ne 2 -or $facts.attachmentReferenceCount -ne 3 -or
    $facts.invoicePdfCount -ne 1 -or $facts.receiptPdfCount -ne 1 -or
    $facts.brandAssetCount -ne 1 -or $facts.migrationVersion -ne '21') {
    throw 'Exported database references or recovery facts did not reconcile.'
}
Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/restore-transient-metadata.sql') -Raw |
    & docker exec -i $dbId psql -X -v ON_ERROR_STOP=1 -U postgres -d rowad | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Restore transient-metadata SQL failed on disposable PostgreSQL.' }
$sanitized = (& docker exec $dbId psql -X -At -U postgres -d rowad -c `
    "SELECT (SELECT count(*) FROM report_job), (SELECT count(*) FROM temporary_upload), (SELECT count(*) FROM file_cleanup_job), (SELECT count(*) FROM SPRING_SESSION), (SELECT state FROM document_job)" | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $sanitized -ne '0|0|0|0|RETRY') {
    throw 'Restored transient records were still presented as available.'
}
Cleanup
Write-Output "PASS live PostgreSQL task/complaint reference export, shared-file counts and transient recovery barrier: $root"
