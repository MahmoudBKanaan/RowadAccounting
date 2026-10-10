[CmdletBinding()]
param([Parameter(Mandatory)][string]$Root)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$Root=[IO.Path]::GetFullPath($Root)
if($Root -notmatch '^C:\\RowadBuildCache\\disposable\\operations-restore\\[a-f0-9]{32}$' -or
 (Get-Content -LiteralPath (Join-Path $Root 'ROWAD_OPERATIONS_VERIFY.marker') -Raw).Trim() -ne [IO.Path]::GetFileName($Root)) {throw 'Unowned operations fixture.'}
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$pg='C:\RowadBuildTools\postgresql-17.11\pgsql\bin'
$image='postgres@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'
$maintenance='rowad/maintenance:18-07-local'
if($env:ROWAD_OPERATIONS_TEST_MAINTENANCE_IMAGE){$maintenance=$env:ROWAD_OPERATIONS_TEST_MAINTENANCE_IMAGE}
$docker=(Get-Command docker.exe).Source
$calls=[Collections.Generic.List[object]]::new()
function Checked([string]$what){if($LASTEXITCODE -ne 0){throw "$what failed."}}
function Sql([string]$sql){$r=& (Join-Path $pg 'psql.exe') -X -qAt -v ON_ERROR_STOP=1 -h 127.0.0.1 -p 55435 -U postgres -d rowad_test_0205 -c "SET TIME ZONE 'UTC'; $sql" | Out-String;Checked 'Owned source query';return $r.Trim().Replace("`r`n","`n")}
function Sha([string]$path){(Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()}
if([IO.Path]::GetFullPath((Sql 'SHOW data_directory')) -ne (Join-Path $Root 'cluster')){throw 'Wrong physical source database.'}
$sourceOid=Sql "SELECT oid FROM pg_database WHERE datname=current_database()"
$work=Join-Path $Root 'isolation'
$source=Join-Path $work 'source';$repository=Join-Path $work 'repository';$stage=Join-Path $work 'fresh-stage'
if(Test-Path -LiteralPath $work){throw 'Restore fixture must be fresh.'}
New-Item -ItemType Directory -Path $source,$repository,$stage -Force|Out-Null
$password=Join-Path $work 'synthetic-restic-password.txt'
[IO.File]::WriteAllText($password,[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(48)))
[void](Sql "CREATE TABLE operations_restore_survivor(id integer PRIMARY KEY,value text NOT NULL); INSERT INTO operations_restore_survivor VALUES(1,'snapshot-cutoff');")
$tables=@((Sql "SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY tablename") -split '\r?\n')
foreach($t in $tables){if($t -notmatch '^[a-z_][a-z0-9_]*$'){throw 'Unexpected fixture table name.'}}
$fingerprintSql=($tables|ForEach-Object{('SELECT json_build_object(''table'',''{0}'',''count'',(SELECT count(*) FROM {0}),''sha256'',(SELECT encode(sha256(convert_to(coalesce(jsonb_agg(to_jsonb(r) ORDER BY to_jsonb(r)::text COLLATE "C"),''[]''::jsonb)::text,''UTF8'')),''hex'') FROM {0} r))::text' -f $_)}) -join ' UNION ALL '
$snapshotTables=Sql $fingerprintSql
[IO.File]::WriteAllText((Join-Path $work 'snapshot-cutoff.jsonl'),$snapshotTables)
$dump=Join-Path $source 'rowad.dump'
& (Join-Path $pg 'pg_dump.exe') -Fc --no-owner -h 127.0.0.1 -p 55435 -U postgres -d rowad_test_0205 -f $dump
Checked 'Full current V46 source dump'
$survivingFile=Join-Path $source 'surviving-business-file.bin'
[IO.File]::WriteAllBytes($survivingFile,[Security.Cryptography.RandomNumberGenerator]::GetBytes(2048))
$snapshotFileHash=Sha $survivingFile
$repositoryMount="type=bind,src=$repository,dst=/repository"
$passwordMount="type=bind,src=$password,dst=/run/secrets/restic-password,readonly"
$sourceMount="type=bind,src=$source,dst=/source,readonly"
& $docker run --rm --pull never --network none --user 0:0 --entrypoint restic --mount $repositoryMount --mount $passwordMount $maintenance -r /repository --password-file /run/secrets/restic-password init | Out-Null
Checked 'Disposable repository init'
$backup=@(& $docker run --rm --pull never --network none --user 0:0 --entrypoint restic --mount $repositoryMount --mount $passwordMount --mount $sourceMount $maintenance -r /repository --password-file /run/secrets/restic-password backup --json /source)
Checked 'Actual full dump/file restic backup'
$summary=@($backup|ForEach-Object{if($_ -match '^\s*\{'){$_|ConvertFrom-Json -AsHashtable}}|Where-Object message_type -eq summary)
if($summary.Count -ne 1 -or $summary[0].snapshot_id -notmatch '^[a-f0-9]{64}$'){throw 'No exact completed snapshot.'}
$snapshot=[string]$summary[0].snapshot_id
# Advance the still-serving source beyond the backup; ordinary Restore must not roll it back.
[void](Sql "UPDATE operations_restore_survivor SET value='live-after-cutoff' WHERE id=1; INSERT INTO operations_restore_survivor VALUES(2,'post-backup-only');")
[IO.File]::AppendAllText($survivingFile,'post-backup-only')
$sourceBefore=Sql $fingerprintSql;$fileBefore=Sha $survivingFile
$repoBefore=@(Get-ChildItem -LiteralPath $repository -File -Recurse|ForEach-Object{"$([IO.Path]::GetRelativePath($repository,$_.FullName))|$(Sha $_.FullName)"}|Sort-Object)
$entry=Join-Path $repo 'deployment/maintenance-entrypoint.sh'
$restoreArgs=@('run','--rm','--pull','never','--network','none','--user','0:0','--entrypoint','/bin/sh','--mount',"type=bind,src=$repository,dst=/repository,readonly",'--mount',$passwordMount,'--mount',"type=bind,src=$stage,dst=/restore-stage",'--mount',"type=bind,src=$entry,dst=/entrypoint.sh,readonly",$maintenance,'/entrypoint.sh','restore-stage',$snapshot)
$calls.Add(@{kind='actual-restic-restore';arguments=$restoreArgs})
& $docker @restoreArgs|Out-Null;Checked 'Current uploaded restore-stage entrypoint'
$restoredDump=Join-Path $stage 'source/rowad.dump';$restoredFile=Join-Path $stage 'source/surviving-business-file.bin'
if((Sha $dump) -ne (Sha $restoredDump) -or (Sha $restoredFile) -ne $snapshotFileHash -or (Sha $restoredFile) -eq $fileBefore){throw 'Restored bytes are not the original snapshot.'}
& $docker @restoreArgs *> (Join-Path $work 'populated-stage-rejection.log')
if($LASTEXITCODE -eq 0){throw 'Populated restore stage was accepted.'}
$script:restoredTables=$null;$script:restoredOid=$null
# Observe real Docker invocations without changing production helper code or responses.
# Query the actual fresh restored database before its owned container is removed.
function docker {
 $arguments=@($args);$calls.Add(@{kind='actual-database-health';arguments=$arguments})
 & $docker @arguments
 $code=$LASTEXITCODE
 if($code -eq 0 -and $arguments -contains 'pg_restore'){
  $script:restoredTables=(& $docker exec -u postgres $arguments[3] psql -X -qAt -v ON_ERROR_STOP=1 -d rowad_verify -c "SET TIME ZONE 'UTC'; $fingerprintSql"|Out-String).Trim().Replace("`r`n","`n");Checked 'Fresh restored table fingerprints'
  [IO.File]::WriteAllText((Join-Path $work 'restored-cutoff.jsonl'),$script:restoredTables)
  $script:restoredOid=(& $docker exec -u postgres $arguments[3] psql -X -At -v ON_ERROR_STOP=1 -d rowad_verify -c "SELECT oid FROM pg_database WHERE datname=current_database()"|Out-String).Trim();Checked 'Fresh restored database identity'
 }
 $global:LASTEXITCODE=$code
}
. (Join-Path $repo 'deployment/scripts/Backup-SnapshotHealth.ps1')
$manifest=@{schemaVersion=2;inventory=@{schemaVersion=2;csvSchemaVersion=2;indexSchemaVersion=2;includeListSchemaVersion=1};finalizedFiles=@{referenceSchemaVersion=2;referenceTypes=@('task_attachment','complaint_attachment');uniqueCount=0;uniqueStorageKeyCount=0;attachmentReferenceCount=0;referenceCounts=@{task_attachment=0;complaint_attachment=0}}}
$facts=Sql "SELECT (SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1)||'|'||(SELECT count(*) FROM company_settings)||'|'||(SELECT count(*) FROM invoice)||'|'||(SELECT count(*) FROM receipt)"
$runId='operations-verify-'+[IO.Path]::GetFileName($Root)
Test-RowadIsolatedDatabaseArchive -Dump $restoredDump -ImageReference $image -RunId $runId -ExpectedFacts $facts -Manifest $manifest -Records @()
if($script:restoredTables -ne $snapshotTables){throw 'Restored full-table fingerprints differ from cutoff snapshot.'}
$sourceAfter=Sql $fingerprintSql
if($sourceBefore -ne $sourceAfter -or $fileBefore -ne (Sha $survivingFile) -or $sourceOid -ne (Sql "SELECT oid FROM pg_database WHERE datname=current_database()")){throw 'Surviving source was replaced or changed.'}
if((Sql 'SELECT value FROM operations_restore_survivor ORDER BY id') -ne "live-after-cutoff`npost-backup-only"){throw 'Post-backup live changes lost.'}
$repoAfter=@(Get-ChildItem -LiteralPath $repository -File -Recurse|ForEach-Object{"$([IO.Path]::GetRelativePath($repository,$_.FullName))|$(Sha $_.FullName)"}|Sort-Object)
if(($repoBefore -join "`n") -ne ($repoAfter -join "`n")){throw 'Read-only restore altered repository.'}
if(@(& $docker ps -a --filter "label=rowad.backup.health=$runId" --format '{{.ID}}').Count -ne 0){throw 'Owned health destination not removed.'}
foreach($call in @($calls|Where-Object{$_.kind -eq 'actual-database-health' -and $_.arguments[0] -eq 'run'})){
 $a=$call.arguments -join ' ';if($a -notmatch '--network none' -or $a -match '(C:\\RowadData|rowad_database|--publish|/var/run/docker.sock)' -or $a -notmatch '/restore.dump,readonly'){throw 'Unexpected live target or network in health container.'}
}
[IO.File]::WriteAllText((Join-Path $work 'source-before.jsonl'),$sourceBefore)
[IO.File]::WriteAllText((Join-Path $work 'source-after.jsonl'),$sourceAfter)
[IO.File]::WriteAllText((Join-Path $work 'restored-cutoff.jsonl'),$script:restoredTables)
@{instruction=23;state='PASS';fixtureRoot=$Root;snapshotId=$snapshot;sourceOid=$sourceOid;restoredOid=$script:restoredOid;tableCount=$tables.Count;fullCutoffTableFingerprintsEqual=$true;sourceBeforeSha256=Sha (Join-Path $work 'source-before.jsonl');sourceAfterSha256=Sha (Join-Path $work 'source-after.jsonl');dumpSha256=Sha $dump;restoredDumpSha256=Sha $restoredDump;snapshotFileSha256=$snapshotFileHash;restoredFileSha256=Sha $restoredFile;liveFileBeforeSha256=$fileBefore;liveFileAfterSha256=Sha $survivingFile;postBackupDatabaseAndFileChangesPreserved=$true;repositoryUnchanged=$true;populatedStageRejected=$true;freshDestinationRemoved=$true;sourceStillServing=$true;productionTouched=$false;installedHostWorkerExecuted=$false;currentEntrypointSha256=Sha $entry;currentDatabaseHealthSha256=Sha (Join-Path $repo 'deployment/scripts/Backup-SnapshotHealth.ps1');dockerCalls=@($calls)}|ConvertTo-Json -Depth 15|Set-Content -LiteralPath (Join-Path $Root 'isolation-evidence.json')
Write-Output 'PASS actual restic isolated restore and current database health function; cutoff database/file equality, post-cutoff surviving source and repository preservation.'
