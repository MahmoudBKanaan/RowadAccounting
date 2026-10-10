[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
Set-StrictMode -Version Latest
$originalRepo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$repo=$originalRepo
$base='C:\RowadBuildCache\disposable\locked-price-review'
$runId=[guid]::NewGuid().ToString('N')
$root=Join-Path $base $runId
$cluster=Join-Path $root 'cluster'
$pgBin='C:\RowadBuildTools\postgresql-17.11\pgsql\bin'
$jdk='C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1'
$mavenRepo='C:\RowadBuildCache\packages\maven-repository'
$databaseUrl='jdbc:postgresql://127.0.0.1:55435/rowad_test_0205'
$started=$false;$locked=$false
$mutex=[Threading.Mutex]::new($false,'Global\RowadDisposableTestCluster0205')
$keys=@('JAVA_HOME','Path','ROWAD_DB_URL','ROWAD_DB_MIGRATION_USER','ROWAD_DB_MIGRATION_PASSWORD','ROWAD_DB_RUNTIME_USER','ROWAD_DB_RUNTIME_PASSWORD','ROWAD_TEST_CLUSTER_DIR','ROWAD_UPLOAD_ROOT','ROWAD_LOCKED_REVIEW_RUN_ID','ROWAD_LOCKED_REVIEW_ROOT')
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
$startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
try {
 try{$locked=$mutex.WaitOne(0)}catch [Threading.AbandonedMutexException]{$locked=$true}
 if(-not $locked){throw 'Another runner owns the marked PostgreSQL test port.'}
 foreach($part in @('C:\RowadBuildCache','C:\RowadBuildCache\disposable',$base)){
  if((Test-Path -LiteralPath $part) -and ((Get-Item -LiteralPath $part -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Disposable fixture parent is linked.'}
 }
 if(Test-Path -LiteralPath $root){throw 'Fresh fixture directory already exists.'}
 $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,55435)
 try{$listener.Start()}finally{$listener.Stop()}
 foreach($tool in @('initdb.exe','pg_ctl.exe','psql.exe')){if(-not(Test-Path -LiteralPath (Join-Path $pgBin $tool) -PathType Leaf)){throw 'Pinned PostgreSQL tool missing.'}}
 New-Item -ItemType Directory -Path $root,(Join-Path $root 'uploads') -Force | Out-Null
 Set-Content -LiteralPath (Join-Path $root 'ROWAD_LOCKED_REVIEW.marker') -Value $runId
 $before=ProductionHashes
 $before|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $root 'production-source-before.json')
 $env:JAVA_HOME=$jdk;$env:Path=(Join-Path $jdk 'bin')+';'+$env:Path
 & (Join-Path $pgBin 'initdb.exe') -D $cluster -U postgres -A trust -E UTF8 --no-instructions *> (Join-Path $root 'initdb.log');Checked 'Initialize fresh marked cluster'
 Set-Content -LiteralPath (Join-Path $cluster 'ROWAD_TEST_ONLY.marker') -Value 'ROWAD_DISPOSABLE_TEST_CLUSTER_0205'
 # pg_ctl's Windows server can inherit a pipeline handle after pg_ctl exits.
 # Wait on the launcher itself with file handles, avoiding a blocked host runner.
 $launcher=Start-Process -FilePath (Join-Path $pgBin 'pg_ctl.exe') -ArgumentList @('-D',$cluster,'-o','"-h 127.0.0.1 -p 55435"','-l',(Join-Path $root 'postgres.log'),'-w','start') -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $root 'start.log') -RedirectStandardError (Join-Path $root 'start-error.log')
 $launcher.WaitForExit()
 if($launcher.ExitCode -ne 0){throw 'Start test-only loopback PostgreSQL failed.'};$started=$true
 if([IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory')) -ne [IO.Path]::GetFullPath($cluster)){throw 'Database physical cluster identity mismatch.'}
 [void](Sql postgres 'CREATE ROLE rowad_migrator LOGIN; CREATE ROLE rowad_runtime LOGIN; GRANT pg_read_all_settings TO rowad_migrator;')
 [void](Sql postgres 'CREATE DATABASE rowad_test_0205 OWNER rowad_migrator')
 [void](Sql rowad_test_0205 'GRANT USAGE ON SCHEMA public TO rowad_runtime')
 $env:ROWAD_DB_URL=$databaseUrl;$env:ROWAD_DB_MIGRATION_USER='rowad_migrator';$env:ROWAD_DB_RUNTIME_USER='rowad_runtime'
 $env:ROWAD_DB_MIGRATION_PASSWORD='disposable-trust-only';$env:ROWAD_DB_RUNTIME_PASSWORD='disposable-trust-only'
 $env:ROWAD_TEST_CLUSTER_DIR=$cluster;$env:ROWAD_UPLOAD_ROOT=Join-Path $root 'uploads'
 $env:ROWAD_LOCKED_REVIEW_RUN_ID=$runId;$env:ROWAD_LOCKED_REVIEW_ROOT=$root
 & (Join-Path $jdk 'bin/keytool.exe') -genkeypair -noprompt -alias manager-test -keyalg RSA -keysize 2048 -validity 2 -dname 'CN=127.0.0.1' -ext 'SAN=IP:127.0.0.1,DNS:localhost' -storetype PKCS12 -keystore (Join-Path $root 'loopback.p12') -storepass 'Manager-TLS-Test-2026!' -keypass 'Manager-TLS-Test-2026!' *> (Join-Path $root 'tls-generation.log');Checked 'Create test-only TLS certificate'
 # Compile the complete uploaded source in an isolated fresh copy; never from HEAD.
 $repo=Join-Path $root 'source'
 New-Item -ItemType Directory -Path (Join-Path $repo 'backend')|Out-Null
 foreach($relative in @('src','.mvn','pom.xml','mvnw.cmd','mvnw')){Copy-Item -LiteralPath (Join-Path $originalRepo ('backend/'+$relative)) -Destination (Join-Path $repo 'backend') -Recurse}
 $sourceManifest=@(Get-ChildItem -LiteralPath (Join-Path $repo 'backend') -File -Recurse|ForEach-Object{@{relative=[IO.Path]::GetRelativePath($repo,$_.FullName).Replace('\','/');sha256=Sha $_.FullName;bytes=$_.Length}})
 $sourceManifest|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $root 'compiled-source-inputs.json')
 Push-Location (Join-Path $repo 'backend')
 try{& .\mvnw.cmd -o -B -ntp "-Dmaven.repo.local=$mavenRepo" '-Dtest=LockedPriceReviewApiTests,OrderReviewIntegrationTests' test *> (Join-Path $root 'maven.log');$mavenExit=$LASTEXITCODE}
 finally{Pop-Location}
 $reports=@();$testCount=0;$failures=0;$errors=0;$skipped=0
 foreach($name in @('LockedPriceReviewApiTests','OrderReviewIntegrationTests')){
  $report=Join-Path $repo "backend/target/surefire-reports/TEST-com.rowad.$(if($name -eq 'OrderReviewIntegrationTests'){'orders'}else{'identity'}).$name.xml"
  [xml]$xml=Get-Content -LiteralPath $report -Raw
  $suite=$xml.testsuite
  $testCount += [int]$suite.tests;$failures += [int]$suite.failures;$errors += [int]$suite.errors;$skipped += [int]$suite.skipped
  $caseResults=@(foreach($case in $suite.testcase){$state=if($case.SelectSingleNode('failure')){'FAIL'}elseif($case.SelectSingleNode('error')){'ERROR'}elseif($case.SelectSingleNode('skipped')){'SKIPPED'}else{'PASS'};@{name=$case.name;state=$state}})
  $reports += @{name=$name;tests=[int]$suite.tests;failures=[int]$suite.failures;errors=[int]$suite.errors;skipped=[int]$suite.skipped;cases=$caseResults;sha256=Sha $report}
  Copy-Item -LiteralPath $report -Destination $root
 }
 if($testCount -ne 22 -or $errors -ne 0 -or $skipped -ne 0){throw 'Manager suite did not execute all 22 manual-price review regressions without errors/skips.'}
 $api=@(Get-ChildItem -LiteralPath $root -Filter '*.json' -File | Where-Object{$_.Name -notin @('production-source-before.json','compiled-source-inputs.json')} | ForEach-Object{Get-Content -LiteralPath $_.FullName -Raw|ConvertFrom-Json -AsHashtable})
 if($api.Count -ne 18 -or @($api|Where-Object{$_.name -like 'locked-commercial-*'}).Count -ne 6 -or @($api|Where-Object{$_.name -like 'no-review-prerequisite-*'}).Count -ne 2 -or @($api|Where-Object{$_.name -like 'configured-no-review-prerequisite-*'}).Count -ne 2){throw 'Locked-price API/database evidence is incomplete.'}
 $repo=$originalRepo
 $after=ProductionHashes
 foreach($path in $before.Keys){if($before[$path] -ne $after[$path]){throw "Production source changed during verification: $path"}}
 if($before.Count -ne $after.Count){throw 'Unexpected new production source file.'}
 $schema=Sql rowad_test_0205 'SELECT json_build_object(''latestVersion'',(SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1),''successfulMigrations'',(SELECT count(*) FROM flyway_schema_history WHERE success),''userRoleIndexes'',(SELECT json_agg(indexdef ORDER BY indexname) FROM pg_indexes WHERE schemaname=''public'' AND tablename=''user_role''),''protectedManagerRoles'',(SELECT count(*) FROM app_role WHERE code=''SYSTEM_MANAGER'' AND protected),''remainingFixtureUsers'',(SELECT count(*) FROM app_user))::text'
 $result=[ordered]@{instruction=55;state=$(if($failures -eq 0 -and $mavenExit -eq 0){'PASS_LOCKED_PRICE_REVIEW'}else{'FAILED_LOCKED_PRICE_REVIEW'});runId=$runId;fixtureRoot=$root;databaseUrl=$databaseUrl;databaseVersion=(Sql postgres 'SHOW server_version');physicalCluster=$cluster;freshCluster=$true;productionTouched=$false;executedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');mavenExitCode=$mavenExit;tests=$testCount;failures=$failures;errors=$errors;skipped=$skipped;reports=$reports;apiEvidence=$api;browserEvidence='NOT RUN instruction 55; historical instruction 22 remains historical';schema=($schema|ConvertFrom-Json -AsHashtable);productionSourcesUnchanged=$true;productionSourceBeforeSha256=Sha (Join-Path $root 'production-source-before.json');productionFileCount=$before.Count;testSha256=Sha (Join-Path $repo 'backend/src/test/java/com/rowad/identity/LockedPriceReviewApiTests.java');runnerSha256=Sha $PSCommandPath;productionActivation='NOT RUN';fullReleaseAcceptance='NOT RUN'}
 Write-Output "Executed $testCount regressions: $($testCount-$failures) PASS, $failures FAIL, $errors ERROR, $skipped SKIPPED."
} catch {
 $result=[ordered]@{instruction=55;state='FAILED_LOCKED_PRICE_REVIEW';runId=$runId;fixtureRoot=$root;error=$_.Exception.Message;productionTouched=$false;launchApproved=$false};Write-Host ('FAIL '+$_.Exception.Message)
} finally {
 if($started){
  $physical=[IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory'))
  if($physical -ne [IO.Path]::GetFullPath($cluster) -or (Get-Content -LiteralPath (Join-Path $root 'ROWAD_LOCKED_REVIEW.marker') -Raw).Trim() -ne $runId){throw 'Refuse to stop an unowned PostgreSQL process.'}
  & (Join-Path $pgBin 'pg_ctl.exe') -D $cluster -m fast -w stop *> (Join-Path $root 'stop.log');Checked 'Stop owned test-only PostgreSQL'
  if($result){$result.databaseStopped=$true}
  Remove-Item -LiteralPath (Join-Path $root 'loopback.p12') -Force
 }
 foreach($key in $keys){[Environment]::SetEnvironmentVariable($key,$saved[$key],'Process')}
 if($locked){$mutex.ReleaseMutex()};$mutex.Dispose()
}
if($result){
 $result.startedAtUtc=$startedAtUtc;$result.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');$result.launchApproved=$false;$result.uploadedArchiveSha256='cdb41bb3be09b41318f7539f4c80d923cecd49071af139110ae7e822e21ccc43';$result.embeddedHead='f766f2a707ce336fdc6f4cc8cf7593511aab155a';$result.releaseRef='UNASSIGNED';$result.newApprovalPrerequisite=$false;$result.fixtureStorageBudget=@{hostReserveBytes=1073741824;backupForecastBytes=1073741824;productionDefaultsUnchanged=$true}
 $serialized=$result|ConvertTo-Json -Depth 20
 $serialized|Set-Content -LiteralPath (Join-Path $root 'result.json')
 if($ResultPath){$serialized|Set-Content -LiteralPath $ResultPath}
 Write-Output "Evidence retained at $root"
 if($result.state -ne 'PASS_LOCKED_PRICE_REVIEW'){exit 1}
}
