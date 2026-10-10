[CmdletBinding()]
param([string] $ResultPath, [string] $MaintenanceImage = 'rowad/maintenance:18-07-local')
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
. (Join-Path $repo 'deployment/scripts/Recovery-FileInventory.ps1')
$builder=Join-Path $repo 'deployment/scripts/Build-RecoveryManifest.ps1'
$base='C:\RowadBuildCache\disposable\20-05-recovery-probe'
$runId=[guid]::NewGuid().ToString('N')
$dbName='rowad_recovery_'+$runId.Substring(0,8)
$sourceName='rowad-complaint-source-'+$runId.Substring(0,12)
$targetName='rowad-complaint-restored-'+$runId.Substring(0,12)
$network='rowad-complaint-recovery-'+$runId.Substring(0,12)
$sourceId=$null;$targetId=$null;$networkCreated=$false
$pgImage='postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'
$maintenanceImage=$MaintenanceImage
$buildMutex=[Threading.Mutex]::new($false,'Global\RowadDisposableTestCluster0205')
$buildLocked=$false
$jdk='C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1'
$mavenRepo='C:\RowadBuildCache\packages\maven-repository'
$environmentKeys=@('JAVA_HOME','Path','ROWAD_DB_URL','ROWAD_DB_RUNTIME_USER','ROWAD_DB_RUNTIME_PASSWORD',
 'ROWAD_DB_MIGRATION_USER','ROWAD_DB_MIGRATION_PASSWORD','ROWAD_UPLOAD_ROOT','ROWAD_COMPLAINT_RECOVERY_PHASE',
 'ROWAD_COMPLAINT_RECOVERY_RUN_ID','ROWAD_COMPLAINT_RECOVERY_ROOT','ROWAD_COMPLAINT_RECOVERY_KEYSTORE')
$savedEnvironment=@{};foreach($name in $environmentKeys){$savedEnvironment[$name]=[Environment]::GetEnvironmentVariable($name,'Process')}
function Checked([string]$Step){if($LASTEXITCODE -ne 0){throw "$Step failed (exit $LASTEXITCODE)."}}
function Sql([string]$Id,[string]$Database,[string]$Query){
 $out=& docker exec -u postgres $Id psql -X -At -v ON_ERROR_STOP=1 -U postgres -d $Database -c $Query | Out-String
 Checked 'Disposable database query';return $out.Trim()
}
function Ready([string]$Id){
 for($i=0;$i -lt 60;$i++){& docker exec -u postgres $Id sh -c 'test "$(cat /proc/1/comm)" = postgres && pg_isready -U postgres -d postgres' *> $null;if($LASTEXITCODE -eq 0){return};Start-Sleep -Seconds 1}
 throw 'Disposable PostgreSQL did not become ready.'
}
function ApiPhase([string]$Phase,[string]$Id,[string]$Uploads,[string]$KeyStore){
 $binding=(& docker port $Id 5432/tcp | Out-String).Trim();Checked 'Read disposable database port'
 if($binding -notmatch '^127\.0\.0\.1:([0-9]{2,5})$'){throw 'Disposable database is not loopback-only.'}
 $env:ROWAD_DB_URL="jdbc:postgresql://127.0.0.1:$($Matches[1])/$dbName"
 $env:ROWAD_UPLOAD_ROOT=$Uploads;$env:ROWAD_COMPLAINT_RECOVERY_KEYSTORE=$KeyStore;$env:ROWAD_COMPLAINT_RECOVERY_PHASE=$Phase
 $log=Join-Path $fixture.Root "$Phase-maven.log"
 Push-Location (Join-Path $repo 'backend')
 try{& .\mvnw.cmd -o "-Dmaven.repo.local=$mavenRepo" '-Dtest=ComplaintOnlyRecoveryApiTests' test *> $log;Checked "$Phase complaint HTTPS regression"}
 finally{Pop-Location}
 $report=Join-Path $repo 'backend/target/surefire-reports/TEST-com.rowad.complaints.ComplaintOnlyRecoveryApiTests.xml'
 [xml]$xml=Get-Content -LiteralPath $report -Raw
 if($xml.testsuite.tests -ne '1' -or $xml.testsuite.failures -ne '0' -or $xml.testsuite.errors -ne '0' -or $xml.testsuite.skipped -ne '0'){throw 'Complaint API regression did not execute exactly one passing test.'}
 Copy-Item -LiteralPath $report -Destination (Join-Path $fixture.Root "$Phase-junit.xml")
 Write-Output "PASS $Phase real HTTPS complaint API phase."
}
try {
 try{$buildLocked=$buildMutex.WaitOne(0)}catch [Threading.AbandonedMutexException]{$buildLocked=$true}
 if(-not $buildLocked){throw 'Another backend runner owns shared build output; recovery qualification refused.'}
 $maintenanceId=(& docker image inspect $maintenanceImage --format '{{.Id}}' | Out-String).Trim()
 Checked 'Resolve locally available maintenance image before changing build output'
 if($maintenanceId -notmatch '^sha256:[a-f0-9]{64}$'){throw 'Maintenance image identity is invalid.'}
 $maintenanceImage=$maintenanceId
 foreach($p in @((Join-Path $jdk 'bin/java.exe'),(Join-Path $jdk 'bin/keytool.exe'),(Join-Path $repo 'backend/mvnw.cmd'))){if(-not(Test-Path -LiteralPath $p -PathType Leaf)){throw 'Pinned local JVM/Maven tools are missing.'}}
 $env:JAVA_HOME=$jdk;$env:Path=(Join-Path $jdk 'bin')+';'+$env:Path
 $env:ROWAD_DB_RUNTIME_USER='rowad_runtime';$env:ROWAD_DB_RUNTIME_PASSWORD='Recovery-Runtime-2026!'
 $env:ROWAD_DB_MIGRATION_USER='rowad_migrator';$env:ROWAD_DB_MIGRATION_PASSWORD='Recovery-Migration-2026!'
 $env:ROWAD_COMPLAINT_RECOVERY_RUN_ID=$runId
 # Reuse only the isolated protected bundle-fixture factory, never its test entry
 # point. Its synthetic package metadata is not a production release qualification.
 $tokens=$null;$errors=$null
 $ast=[Management.Automation.Language.Parser]::ParseFile((Join-Path $repo 'tests/release/recovery-manifest.Tests.ps1'),[ref]$tokens,[ref]$errors)
 if($errors.Count){throw 'Protected recovery fixture factory did not parse.'}
 foreach($name in @('Protect','Mk','Put','Sha','Fixture')){
  $definition=$ast.Find({param($n)$n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq $name},$true)
  Invoke-Expression $definition.Extent.Text
 }
 $latestMigration = @(Get-ChildItem -LiteralPath (Join-Path $repo 'backend/src/main/resources/db/migration') -Filter 'V*.sql' -File |
   ForEach-Object { if ($_.Name -notmatch '^V([0-9]+)__') { throw 'Invalid migration name.' }; [int]$Matches[1] } | Sort-Object)[-1]
 $fixture=Fixture $false $false $true -SchemaVersion ([string]$latestMigration)
 $env:ROWAD_COMPLAINT_RECOVERY_ROOT=$fixture.Root
 Put (Join-Path $fixture.Root 'ROWAD_COMPLAINT_RECOVERY.marker') $runId
 # Preserve existing build evidence, then force Maven to compile this complete
 # working tree into a new target. No checkout/reset or source deletion occurs.
 $buildTarget=[IO.Path]::GetFullPath((Join-Path $repo 'backend/target')).TrimEnd('\')
 $preservedTarget=[IO.Path]::GetFullPath((Join-Path $fixture.Root 'prior-backend-target'))
 if([IO.Path]::GetDirectoryName($buildTarget) -ne (Join-Path $repo 'backend') -or
    -not $preservedTarget.StartsWith($fixture.Root+'\',[StringComparison]::OrdinalIgnoreCase) -or
    (Test-Path -LiteralPath $preservedTarget)){throw 'Unsafe build-output preservation target.'}
 if(Test-Path -LiteralPath $buildTarget){
  $resolved=(Resolve-Path -LiteralPath $buildTarget).Path.TrimEnd('\')
  if($resolved -ne $buildTarget -or ((Get-Item -LiteralPath $buildTarget -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Build output is linked or outside the expected project.'}
  Move-Item -LiteralPath $buildTarget -Destination $preservedTarget
 }
 $tls=Join-Path $fixture.Root 'secrets/pki-ca/rowad-local-ca.pfx'
 # The fixture factory created a text placeholder. Use a new synthetic TLS key
 # file and then copy it to the exact fixture-owned protected backup input.
 $tlsNew=Join-Path $fixture.Root 'regression-tls.p12'
 & (Join-Path $jdk 'bin/keytool.exe') -genkeypair -alias recovery -keyalg RSA -keysize 2048 -validity 2 `
   -dname 'CN=127.0.0.1' -ext 'SAN=IP:127.0.0.1,DNS:localhost' -storetype PKCS12 `
   -keystore $tlsNew -storepass 'Recovery-TLS-Test-2026!' -keypass 'Recovery-TLS-Test-2026!' *> (Join-Path $fixture.Root 'tls-generation.log')
 Checked 'Create test-only loopback TLS identity';Copy-Item -LiteralPath $tlsNew -Destination $tls -Force
 Put (Join-Path $fixture.Root 'secrets/backup-db-password.txt') 'Recovery-Backup-2026!'
 Put (Join-Path $fixture.Root 'secrets/backup-repository-password.txt') 'Recovery-Restic-Test-2026!'
 [void](& docker network create --label "rowad.complaint.recovery=$runId" $network);Checked 'Create disposable recovery network';$networkCreated=$true
 $sourceId=(& docker run -d --pull never --name $sourceName --network $network --network-alias db `
   --label "rowad.complaint.recovery=$runId" -p '127.0.0.1::5432' --env POSTGRES_PASSWORD=Recovery-Admin-2026! $pgImage | Out-String).Trim()
 Checked 'Create source PostgreSQL';Ready $sourceId
 # CREATE DATABASE cannot be combined with other statements in one transaction.
 [void](Sql $sourceId postgres "CREATE ROLE rowad_migrator LOGIN PASSWORD 'Recovery-Migration-2026!'; CREATE ROLE rowad_runtime LOGIN PASSWORD 'Recovery-Runtime-2026!'; CREATE ROLE rowad_backup LOGIN PASSWORD 'Recovery-Backup-2026!'; GRANT pg_read_all_data TO rowad_backup;")
 [void](Sql $sourceId postgres "CREATE DATABASE $dbName OWNER rowad_migrator")
 [void](Sql $sourceId postgres "ALTER DATABASE $dbName SET rowad.disposable_recovery='$runId'")
 [void](Sql $sourceId $dbName 'ALTER SCHEMA public OWNER TO rowad_migrator; GRANT USAGE ON SCHEMA public TO rowad_runtime;')
 ApiPhase source $sourceId (Join-Path $fixture.Root 'uploads') $tls
 $sample=Get-Content -LiteralPath (Join-Path $fixture.Root 'complaint-sample.json') -Raw|ConvertFrom-Json -AsHashtable
 if((Sql $sourceId $dbName "SELECT count(*) FROM task_attachment WHERE file_id='$($sample.fileId)'") -ne '0'){throw 'Complaint fixture is linked to a task.'}
 # Source JVM is now stopped. Block all source writes, take a complete real dump,
 # then enumerate business files with the updated actual maintenance script.
 [void](Sql $sourceId $dbName "UPDATE maintenance_state SET phase='QUIESCED',business_writes_blocked=true,lease_token=gen_random_uuid(),owner_id='complaint-recovery-regression',heartbeat_at=clock_timestamp(),lease_expires_at=clock_timestamp()+interval '1 hour',updated_at=clock_timestamp(),version=version+1 WHERE singleton_id=1")
 $export=$fixture.Id+'-export';Mk (Join-Path $base $export)
 & docker run --rm --pull never --network $network --user 0:0 --entrypoint /bin/sh `
   --env "ROWAD_DATABASE_NAME=$dbName" --mount "type=bind,src=$base,dst=/staging" `
   --mount "type=bind,src=$($fixture.Root)\secrets\backup-db-password.txt,dst=/run/secrets/backup-db-password,readonly" `
   --mount "type=bind,src=$repo\deployment\maintenance-entrypoint.sh,dst=/tmp/entrypoint.sh,readonly" `
   $maintenanceImage /tmp/entrypoint.sh dump-list $export | Out-Null
 Checked 'Dump complete source database through actual maintenance command and backup role'
 foreach($extension in @('dump','list','metadata')){Copy-Item -LiteralPath (Join-Path $base "$export.$extension") -Destination (Join-Path $base "$($fixture.Id).$extension") -Force}
 $dump=Join-Path $base "$($fixture.Id).dump"
 $list=Join-Path $base "$($fixture.Id).list"
 $migration=Sql $sourceId $dbName 'SELECT version FROM flyway_schema_history WHERE success=true ORDER BY installed_rank DESC LIMIT 1'
 if($migration -ne [string]$latestMigration){throw 'Regression bundle migration differs from current executable migrations.'}
 $dumpRecord=@{generation=$fixture.Id;sanityCheck='PG_RESTORE_LIST_ONLY';migrationVersion=$migration;appVersion='fixture-release';dumpCompletedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');dumpSha256=Sha $dump;listSha256=Sha $list}
 Put (Join-Path $base "$($fixture.Id).recovery.json") ($dumpRecord|ConvertTo-Json)
 Put (Join-Path $base "$export.recovery.json") '{}'
 & docker run --rm --pull never --network $network --user 0:0 --entrypoint /bin/sh `
   --env "ROWAD_DATABASE_NAME=$dbName" --mount "type=bind,src=$base,dst=/staging" `
   --mount "type=bind,src=$($fixture.Root)\secrets\backup-db-password.txt,dst=/run/secrets/backup-db-password,readonly" `
   --mount "type=bind,src=$repo\deployment\maintenance-entrypoint.sh,dst=/tmp/entrypoint.sh,readonly" `
   $maintenanceImage /tmp/entrypoint.sh references $export | Out-Null
 Checked 'Export current durable references'
 foreach($name in @('references.csv','database-facts.json')){Copy-Item -LiteralPath (Join-Path $base "$export\$name") -Destination (Join-Path $fixture.Root $name) -Force}
 & pwsh -NoProfile -File $builder -GenerationDirectory $fixture.Root -UploadRoot (Join-Path $fixture.Root 'uploads') `
   -ConfigRoot (Join-Path $fixture.Root 'config') -SecretRoot (Join-Path $fixture.Root 'secrets') `
   -ReleaseBundle (Join-Path $fixture.Root 'release') -ApprovedReleaseManifestSha256 $fixture.ApprovedHash -DisposableProbe | Out-Null
 Checked 'Build actual recovery inventory'
 $manifest=Get-Content -LiteralPath (Join-Path $fixture.Root 'recovery-manifest.json') -Raw | ConvertFrom-Json -AsHashtable -DateKind String
 if($manifest.finalizedFiles.uniqueCount -ne 1 -or $manifest.finalizedFiles.referenceCounts.task_attachment -ne 0 -or $manifest.finalizedFiles.referenceCounts.complaint_attachment -ne 1){throw 'Recovery set does not contain exactly the complaint-only business file.'}
 $repository=Join-Path $fixture.Root 'repository';Mk $repository
 $repoMount="type=bind,src=$repository,dst=/repository"
 $passwordMount="type=bind,src=$($fixture.Root)\secrets\backup-repository-password.txt,dst=/run/secrets/restic-password,readonly"
 & docker run --rm --pull never --network none --user 0:0 --entrypoint restic --mount $repoMount --mount $passwordMount `
   $maintenanceImage -r /repository --password-file /run/secrets/restic-password init|Out-Null;Checked 'Initialize test-only encrypted repository'
 $snapshotOutput=& docker run --rm --pull never --network none --user 0:0 --entrypoint /bin/sh `
   --mount $repoMount --mount $passwordMount --mount "type=bind,src=$base,dst=/staging,readonly" `
   --mount "type=bind,src=$($fixture.Root)\uploads,dst=/uploads,readonly" `
   --mount "type=bind,src=$repo\deployment\maintenance-entrypoint.sh,dst=/tmp/entrypoint.sh,readonly" `
   $maintenanceImage /tmp/entrypoint.sh backup $fixture.Id | Out-String;Checked 'Back up complaint database and blob using exact inventory'
 $summary=@($snapshotOutput.Split("`n")|Where-Object{$_ -like '{*'}|ForEach-Object{$_|ConvertFrom-Json -AsHashtable}|Where-Object{$_.message_type -eq 'summary'})
 if($summary.Count -ne 1 -or $summary[0].snapshot_id -notmatch '^[a-f0-9]{64}$'){throw 'Encrypted backup did not produce one exact snapshot ID.'}
 $snapshotId=$summary[0].snapshot_id
 $fresh=Join-Path $fixture.Root 'fresh-restored'
 if(Test-Path -LiteralPath $fresh){throw 'Restored destination already exists.'};Mk $fresh
 & docker run --rm --pull never --network none --user 0:0 --entrypoint restic --mount $repoMount --mount $passwordMount `
   --mount "type=bind,src=$fresh,dst=/fresh" $maintenanceImage -r /repository --password-file /run/secrets/restic-password `
   restore $snapshotId --target /fresh | Out-Null;Checked 'Restore exact snapshot into fresh isolated destination'
 $resolve={param($p)Join-Path $fresh $p.TrimStart('/').Replace('/','\')}
 $restoredManifest=Get-Content -LiteralPath (& $resolve "/staging/$($fixture.Id)/recovery-manifest.json") -Raw|ConvertFrom-Json -AsHashtable -DateKind String
 $inventory=Assert-RowadRecoveryFileInventory -Manifest $restoredManifest -ResolveFile $resolve
 $snapshotFiles=@(& docker run --rm --pull never --network none --user 0:0 --entrypoint restic --mount $repoMount --mount $passwordMount `
   $maintenanceImage -r /repository --password-file /run/secrets/restic-password ls $snapshotId --json|ForEach-Object{$_|ConvertFrom-Json -AsHashtable}|Where-Object{$_.struct_type -eq 'node' -and $_.type -eq 'file'}|ForEach-Object{$_.path})
 Checked 'Read actual snapshot listing'
 if(-not $inventory.Included.SetEquals([string[]]$snapshotFiles)){throw 'Restored exact includes differ from the actual snapshot listing.'}
 # Stop the sole source DB and move its blob aside. The new JVM must use only
 # restored database/file paths; preserve source bytes for review, never delete.
 & docker stop $sourceId | Out-Null;Checked 'Stop disposable source database'
 $sourceBlob=Join-Path $fixture.Root "uploads\final\$($sample.storageKey)\blob"
 if(-not [IO.Path]::GetFullPath($sourceBlob).StartsWith($fixture.Root+'\uploads\final\',[StringComparison]::OrdinalIgnoreCase)){throw 'Unsafe source fixture blob path.'}
 Move-Item -LiteralPath $sourceBlob -Destination ($sourceBlob+'.preserved-source')
 $sourceState=(& docker inspect --format '{{.State.Status}}' $sourceId | Out-String).Trim();Checked 'Verify source database is stopped'
 if($sourceState -ne 'exited' -or (Test-Path -LiteralPath $sourceBlob) -or -not(Test-Path -LiteralPath ($sourceBlob+'.preserved-source'))){throw 'Source data is still available to a false restored test.'}
 $targetId=(& docker run -d --pull never --name $targetName --network $network --label "rowad.complaint.recovery=$runId" `
   -p '127.0.0.1::5432' --env POSTGRES_PASSWORD=Recovery-Admin-2026! $pgImage | Out-String).Trim()
 Checked 'Create separate fresh target PostgreSQL';Ready $targetId
 [void](Sql $targetId postgres "CREATE ROLE rowad_migrator LOGIN PASSWORD 'Recovery-Migration-2026!'; CREATE ROLE rowad_runtime LOGIN PASSWORD 'Recovery-Runtime-2026!'; CREATE ROLE rowad_backup LOGIN PASSWORD 'Recovery-Backup-2026!'; GRANT pg_read_all_data TO rowad_backup;")
 [void](Sql $targetId postgres "CREATE DATABASE $dbName OWNER rowad_migrator")
 [void](Sql $targetId postgres "ALTER DATABASE $dbName SET rowad.disposable_recovery='$runId'")
 [void](Sql $targetId $dbName 'ALTER SCHEMA public OWNER TO rowad_migrator; GRANT USAGE ON SCHEMA public TO rowad_runtime;')
 if($targetId -eq $sourceId -or (Sql $targetId $dbName "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'") -ne '0'){throw 'Target database is not an independent fresh empty destination.'}
 $restoredDump=& $resolve "/staging/$($fixture.Id).dump"
 & docker cp $restoredDump "${targetId}:/tmp/recovery.dump";Checked 'Copy restored archive into fresh target'
 & docker exec -u postgres $targetId pg_restore --single-transaction --exit-on-error --no-owner --role=rowad_migrator -U postgres -d $dbName /tmp/recovery.dump | Out-Null
 Checked 'Restore complete database into fresh target with runtime ACLs preserved'
 [void](Assert-RowadRestoredFileReferences -Query {param($q)Sql $targetId $dbName $q} -Manifest $restoredManifest -Records $inventory.Records)
 $reset=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/restore-transient-metadata.sql') -Raw
 [void](Sql $targetId $dbName $reset)
 # The read-only complaint regression needs no reopened business writes.
 $restoredTls=& $resolve "/staging/$($fixture.Id)/secure-config/secrets/pki-ca/rowad-local-ca.pfx"
 ApiPhase restored $targetId (Join-Path $fresh 'uploads') $restoredTls
 $sourceEvidence=Get-Content -LiteralPath (Join-Path $fixture.Root 'source-api-evidence.json') -Raw|ConvertFrom-Json -AsHashtable
 $targetEvidence=Get-Content -LiteralPath (Join-Path $fixture.Root 'restored-api-evidence.json') -Raw|ConvertFrom-Json -AsHashtable
 $record=@{state='PASS';instruction=11;runId=$runId;checkedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');fixtureRoot=$fixture.Root;freshDestination=$fresh;snapshotId=$snapshotId;
   recoveryManifestVersion=$restoredManifest.schemaVersion;sourceDatabaseStopped=$true;sourceBlobUnavailable=$true;productionTouched=$false;
   sourceDatabaseContainerId=$sourceId;restoredDatabaseContainerId=$targetId;targetDatabaseFreshAndEmptyBeforeRestore=$true;
   dumpMethod='ACTUAL_MAINTENANCE_DUMP_LIST_WITH_READ_ONLY_BACKUP_ROLE';restoredDumpSha256=Sha $restoredDump;
   freshWorkingTreeCompilation=$true;priorBackendTargetPreserved=$preservedTarget;
   source=$sourceEvidence;restored=$targetEvidence;originalSha256=Sha (Join-Path $fixture.Root 'original-complaint.pdf');
   ownerDownloadedSha256=Sha (Join-Path $fixture.Root 'restored-owner-download.pdf');managerDownloadedSha256=Sha (Join-Path $fixture.Root 'restored-manager-download.pdf');
   packageQualification='NOT RUN (synthetic offline bundle metadata fixture; current source compiled offline for HTTPS tests)';installedReleaseAcceptance='NOT RUN'}
 Put (Join-Path $fixture.Root 'complaint-only-recovery-result.json') ($record|ConvertTo-Json -Depth 15)
 if($ResultPath){Put $ResultPath ($record|ConvertTo-Json -Depth 15)}
 Write-Output "PASS complaint-only encrypted backup/fresh restore/authorized HTTPS downloads: $($record.originalSha256)"
} finally {
 if($buildLocked){$buildMutex.ReleaseMutex()};$buildMutex.Dispose()
 foreach($entry in @(@($sourceId,$sourceName),@($targetId,$targetName))){
  if($entry[0]){
   $identity=(& docker inspect --format '{{.Name}}|{{index .Config.Labels "rowad.complaint.recovery"}}' $entry[0]|Out-String).Trim()
   if($identity -ne "/$($entry[1])|$runId"){throw 'Disposable complaint container identity changed.'}
   & docker rm -f -v $entry[0]|Out-Null
  }
 }
 if($networkCreated){$label=(& docker network inspect --format '{{index .Labels "rowad.complaint.recovery"}}' $network|Out-String).Trim();if($label -ne $runId){throw 'Disposable complaint network identity changed.'};& docker network rm $network|Out-Null}
 foreach($name in $environmentKeys){[Environment]::SetEnvironmentVariable($name,$savedEnvironment[$name],'Process')}
 # Retain only synthetic protected fixtures and regression evidence for review.
}
