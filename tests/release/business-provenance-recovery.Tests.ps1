[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$base='C:\RowadBuildCache\disposable\business-provenance'
$runId=[guid]::NewGuid().ToString('N')
$root=Join-Path $base $runId
$cluster=Join-Path $root 'cluster'
$pgBin='C:\RowadBuildTools\postgresql-17.11\pgsql\bin'
$jdk='C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1'
$mavenRepo='C:\RowadBuildCache\packages\maven-repository'
$databaseUrl='jdbc:postgresql://127.0.0.1:55435/rowad_test_0205'
$started=$false;$locked=$false
$mutex=[Threading.Mutex]::new($false,'Global\RowadDisposableTestCluster0205')
$keys=@('JAVA_HOME','Path','ROWAD_DB_URL','ROWAD_DB_MIGRATION_USER','ROWAD_DB_MIGRATION_PASSWORD','ROWAD_DB_RUNTIME_USER','ROWAD_DB_RUNTIME_PASSWORD','ROWAD_TEST_CLUSTER_DIR','ROWAD_UPLOAD_ROOT','ROWAD_PROVENANCE_RECOVERY_RUN_ID','ROWAD_PROVENANCE_RECOVERY_ROOT','ROWAD_PROVENANCE_RECOVERY_PHASE')
$saved=@{};foreach($key in $keys){$saved[$key]=[Environment]::GetEnvironmentVariable($key,'Process')}
function Checked([string]$Step){if($LASTEXITCODE -ne 0){throw "$Step failed (exit $LASTEXITCODE)."}}
function Sql([string]$Database,[string]$Query){
 $value=& (Join-Path $pgBin 'psql.exe') -X -At -v ON_ERROR_STOP=1 -h 127.0.0.1 -p 55435 -U postgres -d $Database -c $Query | Out-String
 Checked 'Disposable database query';return $value.Trim()
}
function Sha([string]$Path){(Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()}
function ProductionHashes {
 $hashes=[ordered]@{}
 foreach($relative in @('backend/src/main','frontend/src','renderer/src/main','deployment')){
  $path=Join-Path $repo $relative
  if(Test-Path -LiteralPath $path){foreach($file in Get-ChildItem -LiteralPath $path -File -Recurse){$hashes[[IO.Path]::GetRelativePath($repo,$file.FullName).Replace('\','/')]=Sha $file.FullName}}
 }
 return $hashes
}
$result=$null
$reports=[Collections.Generic.List[object]]::new()
function Phase([string]$Phase,[string]$Uploads) {
 $env:ROWAD_PROVENANCE_RECOVERY_PHASE=$Phase;$env:ROWAD_UPLOAD_ROOT=$Uploads
 Push-Location (Join-Path $repo 'backend')
 try{& .\mvnw.cmd -o -B -ntp "-Dmaven.repo.local=$mavenRepo" '-Dtest=BusinessProvenanceRecoveryTests' test *> (Join-Path $root "$Phase-maven.log");$mavenExit=$LASTEXITCODE}
 finally{Pop-Location}
 $path=Join-Path $repo 'backend/target/surefire-reports/TEST-com.rowad.identity.BusinessProvenanceRecoveryTests.xml'
 [xml]$xml=Get-Content -LiteralPath $path -Raw
 if($mavenExit -ne 0 -or $xml.testsuite.tests -ne '1' -or $xml.testsuite.failures -ne '0' -or $xml.testsuite.errors -ne '0' -or $xml.testsuite.skipped -ne '0'){throw "$Phase business-provenance regression did not pass exactly one executed test."}
 $savedReport=Join-Path $root "$Phase-junit.xml";Copy-Item -LiteralPath $path -Destination $savedReport
 $reports.Add(@{phase=$Phase;state='PASS';tests=1;failures=0;errors=0;skipped=0;reportPath=$savedReport;sha256=Sha $savedReport})
 Write-Output "PASS $Phase authenticated-service business-provenance phase."
}
function AssertOwnedDatabase {
 if(-not $locked -or (Get-Content -LiteralPath (Join-Path $root 'ROWAD_PROVENANCE_RECOVERY.marker') -Raw).Trim() -ne $runId -or
    [IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory')) -ne [IO.Path]::GetFullPath($cluster) -or
    (Sql postgres "SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname='rowad_test_0205'") -ne 'rowad_migrator'){throw 'Refuse an unowned disposable database.'}
}
try {
 try{$locked=$mutex.WaitOne(0)}catch [Threading.AbandonedMutexException]{$locked=$true}
 if(-not $locked){throw 'Another runner owns the disposable PostgreSQL test port.'}
 foreach($part in @('C:\RowadBuildCache','C:\RowadBuildCache\disposable',$base)){
  if((Test-Path -LiteralPath $part) -and ((Get-Item -LiteralPath $part -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Disposable fixture parent is linked.'}
 }
 if(Test-Path -LiteralPath $root){throw 'Fresh fixture directory already exists.'}
 $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,55435);try{$listener.Start()}finally{$listener.Stop()}
 foreach($tool in @('initdb.exe','pg_ctl.exe','psql.exe','pg_dump.exe','pg_restore.exe')){if(-not(Test-Path -LiteralPath (Join-Path $pgBin $tool) -PathType Leaf)){throw 'Pinned PostgreSQL tool missing.'}}
 New-Item -ItemType Directory -Path $root,(Join-Path $root 'uploads'),(Join-Path $root 'restored/uploads') -Force | Out-Null
 Set-Content -LiteralPath (Join-Path $root 'ROWAD_PROVENANCE_RECOVERY.marker') -Value $runId
 $before=ProductionHashes;$before|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $root 'production-source-before.json')
 $env:JAVA_HOME=$jdk;$env:Path=(Join-Path $jdk 'bin')+';'+$env:Path
 & (Join-Path $pgBin 'initdb.exe') -D $cluster -U postgres -A trust -E UTF8 --no-instructions *> (Join-Path $root 'initdb.log');Checked 'Initialize marked cluster'
 Set-Content -LiteralPath (Join-Path $cluster 'ROWAD_TEST_ONLY.marker') -Value 'ROWAD_DISPOSABLE_TEST_CLUSTER_0205'
 $launcher=Start-Process -FilePath (Join-Path $pgBin 'pg_ctl.exe') -ArgumentList @('-D',$cluster,'-o','"-h 127.0.0.1 -p 55435"','-l',(Join-Path $root 'postgres.log'),'-w','start') -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $root 'start.log') -RedirectStandardError (Join-Path $root 'start-error.log')
 $launcher.WaitForExit();if($launcher.ExitCode -ne 0){throw 'Start disposable PostgreSQL failed.'};$started=$true
 if([IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory')) -ne [IO.Path]::GetFullPath($cluster)){throw 'Physical cluster mismatch.'}
 [void](Sql postgres 'CREATE ROLE rowad_migrator LOGIN; CREATE ROLE rowad_runtime LOGIN; CREATE ROLE rowad_backup LOGIN; GRANT pg_read_all_settings TO rowad_migrator; GRANT pg_read_all_data TO rowad_backup;')
 [void](Sql postgres 'CREATE DATABASE rowad_test_0205 OWNER rowad_migrator')
 [void](Sql rowad_test_0205 'GRANT USAGE ON SCHEMA public TO rowad_runtime')
 $env:ROWAD_DB_URL=$databaseUrl;$env:ROWAD_DB_MIGRATION_USER='rowad_migrator';$env:ROWAD_DB_RUNTIME_USER='rowad_runtime'
 $env:ROWAD_DB_MIGRATION_PASSWORD='disposable-trust-only';$env:ROWAD_DB_RUNTIME_PASSWORD='disposable-trust-only';$env:ROWAD_TEST_CLUSTER_DIR=$cluster
 $env:ROWAD_PROVENANCE_RECOVERY_RUN_ID=$runId;$env:ROWAD_PROVENANCE_RECOVERY_ROOT=$root
 $target=[IO.Path]::GetFullPath((Join-Path $repo 'backend/target')).TrimEnd('\');$preserved=[IO.Path]::GetFullPath((Join-Path $root 'prior-backend-target'))
 if([IO.Path]::GetDirectoryName($target) -ne (Join-Path $repo 'backend') -or -not $preserved.StartsWith($root+'\',[StringComparison]::OrdinalIgnoreCase) -or (Test-Path -LiteralPath $preserved)){throw 'Unsafe build-output preservation path.'}
 if(Test-Path -LiteralPath $target){if((Resolve-Path -LiteralPath $target).Path.TrimEnd('\') -ne $target -or ((Get-Item -LiteralPath $target -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked build target.'};Move-Item -LiteralPath $target -Destination $preserved}
 Phase source (Join-Path $root 'uploads')
 AssertOwnedDatabase
 $sourceOid=Sql postgres "SELECT oid FROM pg_database WHERE datname='rowad_test_0205'"
 $source=Get-Content -LiteralPath (Join-Path $root 'source-provenance-evidence.json') -Raw|ConvertFrom-Json -AsHashtable
 $backup=Join-Path $root 'backup';New-Item -ItemType Directory -Path $backup -Force|Out-Null
 $archive=Join-Path $backup 'business-provenance.dump'
 # The JVM has exited. A real read-only backup role exports all tables and ACLs,
 # independently of the focused provenance projection/fingerprint in the test.
 & (Join-Path $pgBin 'pg_dump.exe') -h 127.0.0.1 -p 55435 -U rowad_backup -d rowad_test_0205 --format=custom --file=$archive *> (Join-Path $root 'pg-dump.log');Checked 'Archive complete source through read-only backup role'
 & (Join-Path $pgBin 'pg_restore.exe') --list $archive > (Join-Path $backup 'archive.list');Checked 'Inspect custom archive'
 if(-not (Get-Content -LiteralPath (Join-Path $backup 'archive.list') -Raw).Contains('order_review_event')){throw 'Archive is missing review history table.'}
 Copy-Item -LiteralPath (Join-Path $root 'uploads') -Destination $backup -Recurse
 # Original stores become unavailable before restored verification. Paths stay
 # under this freshly created marked cache fixture; no installed store is named.
 $sourceUploads=[IO.Path]::GetFullPath((Join-Path $root 'uploads'));$savedUploads=[IO.Path]::GetFullPath((Join-Path $root 'source-uploads-unavailable'))
 if((Resolve-Path -LiteralPath $sourceUploads).Path -ne $sourceUploads -or -not $sourceUploads.StartsWith($root+'\',[StringComparison]::OrdinalIgnoreCase) -or -not $savedUploads.StartsWith($root+'\',[StringComparison]::OrdinalIgnoreCase) -or (Test-Path -LiteralPath $savedUploads) -or ((Get-Item -LiteralPath $sourceUploads -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Unsafe source-upload preservation path.'}
 Move-Item -LiteralPath $sourceUploads -Destination $savedUploads
 AssertOwnedDatabase
 if((Sql postgres "SELECT oid FROM pg_database WHERE datname='rowad_test_0205'") -ne $sourceOid){throw 'Disposable source database changed identity.'}
 [void](Sql postgres 'DROP DATABASE rowad_test_0205 WITH (FORCE)')
 if((Sql postgres "SELECT count(*) FROM pg_database WHERE oid=$sourceOid") -ne '0'){throw 'Disposable source remains available.'}
 [void](Sql postgres 'CREATE DATABASE rowad_test_0205 OWNER rowad_migrator')
 $restoredOid=Sql postgres "SELECT oid FROM pg_database WHERE datname='rowad_test_0205'"
 if($restoredOid -eq $sourceOid -or (Sql rowad_test_0205 "SELECT count(*) FROM pg_tables WHERE schemaname='public'") -ne '0'){throw 'Recovery destination is not fresh and empty.'}
 & (Join-Path $pgBin 'pg_restore.exe') -h 127.0.0.1 -p 55435 -U postgres -d rowad_test_0205 --exit-on-error $archive *> (Join-Path $root 'pg-restore.log');Checked 'Restore all rows/constraints/ACLs into fresh database'
 Copy-Item -Path (Join-Path $backup 'uploads/*') -Destination (Join-Path $root 'restored/uploads') -Recurse
 if(Test-Path -LiteralPath $sourceUploads){throw 'Original file root is available during verification.'}
 # Restored JVM runs separately against new database OID + new file root.
 Phase restored (Join-Path $root 'restored/uploads')
 $restored=Get-Content -LiteralPath (Join-Path $root 'restored-provenance-evidence.json') -Raw|ConvertFrom-Json -AsHashtable
 if($source.businessFingerprint -ne $restored.businessFingerprint){throw 'Recovered business rows differ.'}
 foreach($table in $source.counts.Keys){if($source.counts[$table] -ne $restored.counts[$table]){throw "Recovered provenance count differs: $table"}}
 foreach($key in $source.authorizedFileDownloads.Keys){if($source.authorizedFileDownloads[$key].sha256 -ne $restored.authorizedFileDownloads[$key].sha256){throw 'Recovered authorized download differs.'}}
 # Actual current read-only recovery checks run on the new OID only.
 . (Join-Path $repo 'deployment/scripts/Restore-BusinessState.ps1')
 $business=Assert-RowadRestoredBusinessState -Query {param($q) if((Sql postgres "SELECT oid FROM pg_database WHERE datname='rowad_test_0205'") -ne $restoredOid){throw 'Validator reached wrong database.'};Sql rowad_test_0205 $q}
 $tokens=$null;$errors=$null;$ast=[Management.Automation.Language.Parser]::ParseFile((Join-Path $repo 'deployment/scripts/Restore-Host.ps1'),[ref]$tokens,[ref]$errors)
 if($errors.Count){throw 'Existing financial verifier did not parse.'}
 $definition=$ast.Find({param($n)$n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'AssertBusinessInvariants'},$true).Extent.Text
 Invoke-Expression $definition
 function Query([string]$Id,[string]$QueryText){if($Id -ne $runId -or (Sql postgres "SELECT oid FROM pg_database WHERE datname='rowad_test_0205'") -ne $restoredOid){throw 'Financial validator reached an unowned/source database.'};Sql rowad_test_0205 $QueryText}
 # Restore-Host uses Sql, not Query, for its database callback. Shadow only its
 # expected argument identity, preserving the actual validator text unchanged.
 $nativeSql=${function:Sql}
 function Sql([string]$Database,[string]$Query){if($Database -eq $runId){if((& $nativeSql postgres "SELECT oid FROM pg_database WHERE datname='rowad_test_0205'") -ne $restoredOid){throw 'Financial validator reached wrong database.'};return & $nativeSql rowad_test_0205 $Query};return & $nativeSql $Database $Query}
 AssertBusinessInvariants $runId
 $after=ProductionHashes;foreach($p in $before.Keys){if($before[$p] -ne $after[$p]){throw "Production source changed: $p"}};if($before.Count -ne $after.Count){throw 'Unexpected new production file.'}
 $schema=Sql rowad_test_0205 'SELECT json_build_object(''latestVersion'',(SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1),''successfulMigrations'',(SELECT count(*) FROM flyway_schema_history WHERE success),''runtimeBackupRoleMembership'',pg_has_role(''rowad_runtime'',''rowad_backup'',''MEMBER''))::text'
 $result=[ordered]@{instruction=19;state='PASS';runId=$runId;fixtureRoot=$root;databaseUrl=$databaseUrl;databaseVersion=(Sql postgres 'SHOW server_version');physicalCluster=$cluster;freshCluster=$true;productionTouched=$false;sourceUnavailableBeforeVerification=$true;originalFileRootUnavailableBeforeVerification=$true;restoredFreshAndEmpty=$true;sourceDatabaseOid=$sourceOid;restoredDatabaseOid=$restoredOid;archivePath=$archive;archiveSha256=Sha $archive;archiveFormat='PGDMP';backupRole='rowad_backup';backupPreservesOwnersAndAcls=$true;reports=@($reports);sourceEvidence=$source;restoredEvidence=$restored;businessVerifierFacts=$business;financialVerifierState='PASS';schema=($schema|ConvertFrom-Json -AsHashtable);productionSourcesUnchanged=$true;productionSourceBeforeSha256=Sha (Join-Path $root 'production-source-before.json');productionFileCount=$before.Count;testSha256=Sha (Join-Path $repo 'backend/src/test/java/com/rowad/identity/BusinessProvenanceRecoveryTests.java');runnerSha256=Sha $PSCommandPath;productionActivation='NOT RUN';fullReleaseAcceptance='NOT RUN';completeApiAudit=$false}
 Write-Output 'PASS source business actors/events, complete archive, fresh restore, independent record/actor/hash/count checks and existing recovery invariants.'
} finally {
 if($started){if([IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory')) -ne [IO.Path]::GetFullPath($cluster) -or (Get-Content -LiteralPath (Join-Path $root 'ROWAD_PROVENANCE_RECOVERY.marker') -Raw).Trim() -ne $runId){throw 'Refuse to stop unowned PostgreSQL'};& (Join-Path $pgBin 'pg_ctl.exe') -D $cluster -m fast -w stop *> (Join-Path $root 'stop.log');Checked 'Stop test-only PostgreSQL';if($result){$result.databaseStopped=$true}}
 foreach($key in $keys){[Environment]::SetEnvironmentVariable($key,$saved[$key],'Process')}
 if($locked){$mutex.ReleaseMutex()};$mutex.Dispose()
}
if($result){$serialized=$result|ConvertTo-Json -Depth 25;$serialized|Set-Content -LiteralPath (Join-Path $root 'result.json');if($ResultPath){$serialized|Set-Content -LiteralPath $ResultPath};Write-Output "Evidence retained at $root"}
