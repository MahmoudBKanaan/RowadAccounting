[CmdletBinding()]
param([Parameter(Mandatory)][string]$EvidenceRoot)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$root=[IO.Path]::GetFullPath($EvidenceRoot)
if ($root -notmatch '^C:\\RowadBuildCache\\disposable\\operations-166\\[a-f0-9]{32}$') { throw 'Wrong evidence root.' }
$marker=Join-Path $root 'ROWAD_OPERATIONAL_STATUS166_DISPOSABLE.marker'
if (-not (Test-Path -LiteralPath $marker) -or (Get-Content -LiteralPath $marker -Raw).Trim() -ne 'ROWAD_OPERATIONAL_STATUS166_DISPOSABLE_V1') { throw 'Missing disposable marker.' }
$source=Get-Content -LiteralPath (Join-Path $repo 'backend/src/main/java/com/rowad/operations/OperationalSignals.java') -Raw
$jobSql=[regex]::Match($source,'(?s)JOBS_SQL = """(.*?)"""').Groups[1].Value.Trim()
$loginSql=[regex]::Match($source,'(?s)LOGINS_SQL = """(.*?)"""').Groups[1].Value.Trim()
if (-not $jobSql.StartsWith('SELECT') -or -not $loginSql.StartsWith('SELECT')) { throw 'SQL extraction failed.' }
$migration=Get-Content -LiteralPath (Join-Path $repo 'backend/src/main/resources/db/migration/V6__jobs_and_operational_state.sql') -Raw
$loginMigration=Get-Content -LiteralPath (Join-Path $repo 'backend/src/main/resources/db/migration/V14__identity_throttle_and_reset.sql') -Raw
$documentDdl=[regex]::Match($migration,'(?s)CREATE TABLE document_job \(.*?\r?\n\);').Value
$reportDdl=[regex]::Match($migration,'(?s)CREATE TABLE report_job \(.*?\r?\n\);').Value
$loginDdl=[regex]::Match($loginMigration,'(?s)CREATE TABLE login_throttle \(.*?\r?\n\);').Value
if (-not $documentDdl -or -not $reportDdl -or -not $loginDdl) { throw 'Migration shape extraction failed.' }
$fixture=@"
CREATE TABLE app_user (id uuid PRIMARY KEY);
CREATE TABLE invoice (id uuid PRIMARY KEY);
CREATE TABLE receipt (id uuid PRIMARY KEY);
$documentDdl
$reportDdl
$loginDdl
CREATE TEMP TABLE fixture AS SELECT gen_random_uuid() id, state FROM
 (VALUES ('FAILED'),('RETRY'),('PENDING'),('PENDING'),('RUNNING'),('RUNNING'),('SUCCEEDED')) s(state);
INSERT INTO invoice SELECT id FROM fixture;
INSERT INTO app_user VALUES ('11111111-1111-1111-1111-111111111111');
INSERT INTO document_job(id,invoice_id,state,attempts,next_attempt_at,claimed_at,claim_token,
 lease_expires_at,worker_id,last_error_code,completed_at,created_at,updated_at)
SELECT id,id,state,1,
 CASE WHEN state IN ('PENDING','RETRY') THEN now()-interval '10 minutes' END,
 CASE WHEN state='RUNNING' THEN now()-interval '20 minutes' END,
 CASE WHEN state='RUNNING' THEN gen_random_uuid() END,
 CASE WHEN state='RUNNING' THEN now()-interval '1 minute' END,
 CASE WHEN state='RUNNING' THEN 'synthetic-worker' END,
 CASE WHEN state IN ('FAILED','RETRY') THEN 'SYNTHETIC_FAILURE' END,
 CASE WHEN state IN ('FAILED','SUCCEEDED') THEN now() END,now()-interval '1 hour',now()
FROM fixture;
UPDATE document_job SET next_attempt_at=now()+interval '1 hour'
WHERE id=(SELECT id FROM document_job WHERE state='PENDING' LIMIT 1);
UPDATE document_job SET lease_expires_at=now()+interval '1 hour'
WHERE id=(SELECT id FROM document_job WHERE state='RUNNING' LIMIT 1);
INSERT INTO report_job(id,requester_id,report_type,filters_json,as_of,state,attempts,next_attempt_at,
 claimed_at,claim_token,lease_expires_at,worker_id,last_error_code,completed_at,created_at,updated_at)
SELECT id,'11111111-1111-1111-1111-111111111111','ORDER_REGISTER','{}',now()-interval '2 hours',
 CASE WHEN state='SUCCEEDED' THEN 'EXPIRED' ELSE state END,attempts,next_attempt_at,claimed_at,
 claim_token,lease_expires_at,worker_id,last_error_code,completed_at,created_at,updated_at FROM document_job;
INSERT INTO login_throttle VALUES
 ('IP',repeat('a',64),now()-interval '5 minutes',7,now()+interval '5 minutes',now()),
 ('USERNAME',repeat('b',64),now()-interval '5 minutes',7,now()+interval '5 minutes',now()),
 ('IP',repeat('c',64),now()-interval '16 minutes',99,null,now()),
 ('IP',repeat('d',64),now()-interval '2 hours',99,null,now()-interval '2 hours');
"@
Set-Content -LiteralPath (Join-Path $root 'operational-signals-fixture.sql') -Value $fixture -Encoding utf8
Set-Content -LiteralPath (Join-Path $root 'operational-signals-queries.sql') -Value ($jobSql+"`n"+$loginSql) -Encoding utf8
$token=[guid]::NewGuid().ToString('N');$container=$null
function Owned {
 if ($container -notmatch '^[a-f0-9]{64}$') { throw 'Invalid owned container ID.' }
 $label=& docker inspect --format '{{index .Config.Labels "rowad.verification166"}}' $container
 if ($LASTEXITCODE -ne 0 -or $label.Trim() -ne $token) { throw 'Container ownership mismatch.' }
}
function Sql([string]$text) {
 Owned
 $result=& docker exec $container psql -U postgres -d postgres -X -q -t -A -v ON_ERROR_STOP=1 -c $text 2>&1
 if ($LASTEXITCODE -ne 0) { throw ($result -join "`n") }
 return ($result -join "`n").Trim()
}
try {
 $container=(& docker run -d --pull never --network none --label "rowad.verification166=$token" --name "rowad-operations166-$token" -e POSTGRES_HOST_AUTH_METHOD=trust 'postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652').Trim()
 if ($LASTEXITCODE -ne 0) { throw 'Disposable PostgreSQL creation failed.' }
 Owned
 $ready=$false
 for ($attempt=0;$attempt -lt 30;$attempt++) {
   & docker exec $container pg_isready -U postgres *> $null
   if ($LASTEXITCODE -eq 0) { $ready=$true;break }
   Start-Sleep -Milliseconds 500
 }
 if (-not $ready) { throw 'Disposable PostgreSQL not ready.' }
 $null=Sql $fixture
 $results=[ordered]@{}
 foreach ($table in @('document_job','report_job')) {
   $query=$jobSql.Replace('%s',$table)
   $result=(Sql "BEGIN READ ONLY;SET LOCAL statement_timeout='3s';SELECT row_to_json(q) FROM ($query) q;COMMIT;") | ConvertFrom-Json
   foreach ($pair in @{failed=1;retrying=1;queued=3;running=2;expired=1;overdue=2}.GetEnumerator()) {
     if ($result.($pair.Key) -ne $pair.Value) { throw "$table $($pair.Key) mismatch." }
   }
   $results[$table]=$result
 }
 $login=(Sql "BEGIN READ ONLY;SET LOCAL statement_timeout='3s';SELECT row_to_json(q) FROM ($loginSql) q;COMMIT;") | ConvertFrom-Json
 if ($login.failures -ne 7 -or $login.blocked_ip -ne 1 -or $login.blocked_user -ne 1) { throw 'Login buckets wrong or double counted.' }
 $results.logins=$login
 $null=Sql 'TRUNCATE report_job;'
 $empty=(Sql ('SELECT row_to_json(q) FROM ('+$jobSql.Replace('%s','report_job')+') q;')) | ConvertFrom-Json
 if ($empty.failed -ne 0 -or $empty.expired -ne 0 -or $null -ne $empty.oldest) { throw 'Empty export queue is not measured zero.' }
 $results.emptyExports=$empty
 $results.state='PASS';$results.syntheticRowsOnly=$true;$results.actualMigrationTableShapes=$true
 $results.productionTouched=$false;$results.ownedContainerId=$container
 $results | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $root 'sql-evidence.json') -Encoding utf8
 Write-Output 'PASS actual PostgreSQL queries: document/export failure, due delay, leases, login buckets, empty queue.'
} finally {
 if ($container) { Owned; & docker rm -f -v $container | Out-Null; if ($LASTEXITCODE -ne 0) { throw 'Owned container cleanup failed.' } }
}
