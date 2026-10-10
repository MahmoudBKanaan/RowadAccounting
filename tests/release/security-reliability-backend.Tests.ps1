[CmdletBinding()]
param([string]$ResultPath, [string]$RendererJar)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$base='C:\RowadBuildCache\disposable\commercial-locks'
$runId=[guid]::NewGuid().ToString('N')
$root=Join-Path $base $runId
$cluster=Join-Path $root 'cluster'
$pgBin='C:\RowadBuildTools\postgresql-17.11\pgsql\bin'
$jdk='C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1'
$mavenRepo='C:\RowadBuildCache\packages\maven-repository'
$databaseUrl='jdbc:postgresql://127.0.0.1:55435/rowad_test_0205'
$started=$false;$locked=$false
$mutex=[Threading.Mutex]::new($false,'Global\RowadDisposableTestCluster0205')
$keys=@('JAVA_HOME','Path','ROWAD_DB_URL','ROWAD_DB_MIGRATION_USER','ROWAD_DB_MIGRATION_PASSWORD','ROWAD_DB_RUNTIME_USER','ROWAD_DB_RUNTIME_PASSWORD','ROWAD_TEST_CLUSTER_DIR','ROWAD_UPLOAD_ROOT','ROWAD_TEST_EVIDENCE_DIR','ROWAD_COMMERCIAL_LOCKS_RUN_ID','ROWAD_COMMERCIAL_LOCKS_ROOT','ROWAD_UPGRADE_MATRIX_RUN_ID','ROWAD_UPGRADE_PGBIN','PLAYWRIGHT_BROWSERS_PATH','PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD')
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
try {
 try{$locked=$mutex.WaitOne(60000)}catch [Threading.AbandonedMutexException]{$locked=$true}
 if(-not $locked){throw 'Another runner owns the marked PostgreSQL test port.'}
 foreach($part in @('C:\RowadBuildCache','C:\RowadBuildCache\disposable',$base)){
  if((Test-Path -LiteralPath $part) -and ((Get-Item -LiteralPath $part -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Disposable fixture parent is linked.'}
 }
 if(Test-Path -LiteralPath $root){throw 'Fresh fixture directory already exists.'}
 $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,55435)
 try{$listener.Start()}finally{$listener.Stop()}
 foreach($tool in @('initdb.exe','pg_ctl.exe','psql.exe')){if(-not(Test-Path -LiteralPath (Join-Path $pgBin $tool) -PathType Leaf)){throw 'Pinned PostgreSQL tool missing.'}}
 New-Item -ItemType Directory -Path $root,(Join-Path $root 'uploads') -Force | Out-Null
 Set-Content -LiteralPath (Join-Path $root 'ROWAD_FRESH_MIGRATION.marker') -Value $runId
 # Upgrade-copy tests require native tools physically inside the owned fixture.
 $fixtureTools=Join-Path $root 'tools/postgres'
 New-Item -ItemType Directory -Path $fixtureTools -Force|Out-Null
 Copy-Item -LiteralPath 'C:\RowadBuildTools\postgresql-17.11\pgsql' -Destination $fixtureTools -Recurse
 $pgBin=Join-Path $fixtureTools 'pgsql/bin'
 $renderer=Join-Path $root 'renderer.jar'
 if(-not $RendererJar){$RendererJar=Join-Path $repo 'backend/target/rowad-backend-0.0.1-SNAPSHOT-renderer.jar'}
 Copy-Item -LiteralPath $RendererJar -Destination $renderer
 $env:PLAYWRIGHT_BROWSERS_PATH='C:\Users\Neo\AppData\Local\ms-playwright';$env:PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD='1'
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
 $env:ROWAD_COMMERCIAL_LOCKS_RUN_ID=$runId;$env:ROWAD_COMMERCIAL_LOCKS_ROOT=$root
 $env:ROWAD_UPGRADE_MATRIX_RUN_ID=$runId;$env:ROWAD_UPGRADE_PGBIN=$pgBin
 $env:ROWAD_TEST_EVIDENCE_DIR=Join-Path $root 'database-evidence';New-Item -ItemType Directory -Path $env:ROWAD_TEST_EVIDENCE_DIR|Out-Null
 & (Join-Path $jdk 'bin/keytool.exe') -genkeypair -noprompt -alias manager-test -keyalg RSA -keysize 2048 -validity 2 -dname 'CN=127.0.0.1' -ext 'SAN=IP:127.0.0.1,DNS:localhost' -storetype PKCS12 -keystore (Join-Path $root 'loopback.p12') -storepass 'Manager-TLS-Test-2026!' -keypass 'Manager-TLS-Test-2026!' *> (Join-Path $root 'tls-generation.log');Checked 'Create test-only TLS certificate'
 # Preserve prior artifacts and force compilation of the uploaded working tree.
 $target=[IO.Path]::GetFullPath((Join-Path $repo 'backend/target')).TrimEnd('\')
 $preserved=[IO.Path]::GetFullPath((Join-Path $root 'prior-backend-target'))
 if([IO.Path]::GetDirectoryName($target) -ne (Join-Path $repo 'backend') -or -not $preserved.StartsWith($root+'\',[StringComparison]::OrdinalIgnoreCase) -or (Test-Path -LiteralPath $preserved)){throw 'Unsafe build-output preservation path.'}
 if(Test-Path -LiteralPath $target){
  if((Resolve-Path -LiteralPath $target).Path.TrimEnd('\') -ne $target -or ((Get-Item -LiteralPath $target -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Build target is linked or outside the project.'}
  Move-Item -LiteralPath $target -Destination $preserved
 }
 Push-Location (Join-Path $repo 'backend')
 try{& .\mvnw.cmd -o -B -ntp "-Dmaven.repo.local=$mavenRepo" '-Dsurefire.runOrder=alphabetical' "-Drowad.renderer.jar=$renderer" "-Drowad.renderer.qa.pdf=$(Join-Path $root 'pdf/invoice.pdf')" "-Drowad.renderer.raw.pdf.root=$(Join-Path $root 'pdf')" '-Dtest=AuthHttpIntegrationTests,TrustedProxyHeadersFilterTests,LocalPdfRendererTest,SearchablePdfTextTest,LocalPdfRenderIntegrationTest' test *> (Join-Path $root 'maven.log');$mavenExit=$LASTEXITCODE}
 finally{Pop-Location}
 $reports=@();$testCount=0;$failures=0;$errors=0;$skipped=0
 foreach($file in Get-ChildItem -LiteralPath (Join-Path $repo 'backend/target/surefire-reports') -Filter 'TEST-*.xml' -File){
  $report=$file.FullName;$name=$file.BaseName
  [xml]$xml=Get-Content -LiteralPath $report -Raw
  $suite=$xml.testsuite
  $testCount += [int]$suite.tests;$failures += [int]$suite.failures;$errors += [int]$suite.errors;$skipped += [int]$suite.skipped
  $caseResults=@(foreach($case in $suite.testcase){$state=if($case.SelectSingleNode('failure')){'FAIL'}elseif($case.SelectSingleNode('error')){'ERROR'}elseif($case.SelectSingleNode('skipped')){'SKIPPED'}else{'PASS'};@{name=$case.name;state=$state}})
  $reports += @{name=$name;tests=[int]$suite.tests;failures=[int]$suite.failures;errors=[int]$suite.errors;skipped=[int]$suite.skipped;cases=$caseResults;sha256=Sha $report}
  Copy-Item -LiteralPath $report -Destination $root
 }
 if($reports.Count -ne 5 -or $testCount -lt 26 -or $errors -ne 0 -or $skipped -ne 0){throw 'All five security/reliability suites must execute without errors/skips.'}
 & 'C:\Users\Neo\.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe' (Join-Path $repo 'tests/release/security-reliability-pdf.py') $root *> (Join-Path $root 'pdf-native.log')
 Checked 'Native PDFium Arabic search and pixel equivalence'
 $pdfEvidence=Get-Content -LiteralPath (Join-Path $root 'pdf-native-results.json') -Raw|ConvertFrom-Json -AsHashtable
 if($pdfEvidence.state -ne 'PASS'){throw 'Native PDF checks failed.'}
 $api=@()
 $after=ProductionHashes
 foreach($path in $before.Keys){if($before[$path] -ne $after[$path]){throw "Production source changed during verification: $path"}}
 if($before.Count -ne $after.Count){throw 'Unexpected new production source file.'}
 $schema=Sql rowad_test_0205 'SELECT json_build_object(''latestVersion'',(SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1),''successfulMigrations'',(SELECT count(*) FROM flyway_schema_history WHERE success),''userRoleIndexes'',(SELECT json_agg(indexdef ORDER BY indexname) FROM pg_indexes WHERE schemaname=''public'' AND tablename=''user_role''),''protectedManagerRoles'',(SELECT count(*) FROM app_role WHERE code=''SYSTEM_MANAGER'' AND protected),''remainingFixtureUsers'',(SELECT count(*) FROM app_user))::text'
 $result=[ordered]@{qualification='security/reliability: real HTTPS spoofing, bounded renderer and Arabic PDF search';instruction='security-reliability-20261008';state=$(if($failures -eq 0 -and $mavenExit -eq 0){'PASS'}else{'FAILED_SECURITY_RELIABILITY'});runId=$runId;fixtureRoot=$root;databaseUrl=$databaseUrl;databaseVersion=(Sql postgres 'SHOW server_version');physicalCluster=$cluster;freshCluster=$true;productionTouched=$false;executedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');mavenExitCode=$mavenExit;nativePdfChecks=$pdfEvidence.checks.Count;nativePdfSha256=Sha (Join-Path $root 'pdf-native-results.json');rendererJarSha256=Sha $renderer;tests=$testCount;failures=$failures;errors=$errors;skipped=$skipped;reports=$reports;apiEvidence=$api;schema=($schema|ConvertFrom-Json -AsHashtable);productionSourcesUnchanged=$true;productionSourceBeforeSha256=Sha (Join-Path $root 'production-source-before.json');productionFileCount=$before.Count;testSha256=Sha (Join-Path $repo 'backend/src/test/java/com/rowad/identity/AuthHttpIntegrationTests.java');runnerSha256=Sha $PSCommandPath;productionActivation='NOT RUN';fullReleaseAcceptance='NOT RUN'}
 Write-Output "Executed $testCount regressions: $($testCount-$failures) PASS, $failures FAIL, $errors ERROR, $skipped SKIPPED."
} finally {
 if($started){
  $physical=[IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory'))
  if($physical -ne [IO.Path]::GetFullPath($cluster) -or (Get-Content -LiteralPath (Join-Path $root 'ROWAD_FRESH_MIGRATION.marker') -Raw).Trim() -ne $runId){throw 'Refuse to stop an unowned PostgreSQL process.'}
  & (Join-Path $pgBin 'pg_ctl.exe') -D $cluster -m fast -w stop *> (Join-Path $root 'stop.log');Checked 'Stop owned test-only PostgreSQL'
  if($result){$result.databaseStopped=$true}
 }
 foreach($key in $keys){[Environment]::SetEnvironmentVariable($key,$saved[$key],'Process')}
 if($locked){$mutex.ReleaseMutex()};$mutex.Dispose()
}
if($result){
 $serialized=$result|ConvertTo-Json -Depth 20
 $serialized|Set-Content -LiteralPath (Join-Path $root 'result.json')
 if($ResultPath){$serialized|Set-Content -LiteralPath $ResultPath}
 Write-Output "Evidence retained at $root"
 if($result.state -ne 'PASS'){exit 1}
}
