[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$base='C:\RowadBuildCache\disposable\build-environment'
$runId=[guid]::NewGuid().ToString('N');$root=Join-Path $base $runId
$source=Join-Path $root 'source';$cluster=Join-Path $root 'cluster'
$config=Get-Content -LiteralPath (Join-Path $repo 'deployment/build-toolchain.json') -Raw|ConvertFrom-Json -AsHashtable
$mutex=[Threading.Mutex]::new($false,'Global\RowadDisposableTestCluster0205')
$locked=$false;$started=$false;$result=$null
$keys=@('JAVA_HOME','Path','MAVEN_OPTS','MAVEN_ARGS','NODE_OPTIONS','NPM_CONFIG_USERCONFIG','NPM_CONFIG_GLOBALCONFIG','ROWAD_DB_URL','ROWAD_DB_MIGRATION_USER','ROWAD_DB_MIGRATION_PASSWORD','ROWAD_DB_RUNTIME_USER','ROWAD_DB_RUNTIME_PASSWORD','ROWAD_TEST_CLUSTER_DIR','ROWAD_UPLOAD_ROOT')
$saved=@{};foreach($key in $keys){$saved[$key]=[Environment]::GetEnvironmentVariable($key,'Process')}
function Sha([string]$Path){(Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()}
function Checked([string]$Step){if($LASTEXITCODE -ne 0){throw "$Step failed (exit $LASTEXITCODE)."}}
function Sql([string]$Database,[string]$Query){$value=& (Join-Path $pgBin 'psql.exe') -X -At -v ON_ERROR_STOP=1 -h 127.0.0.1 -p 55435 -U postgres -d $Database -c $Query|Out-String;Checked 'Owned cluster SQL';$value.Trim()}
function SourceFiles {
 # All filesystem build inputs, including ignored/untracked uploaded sources.
 # Prior generated outputs, Git metadata and operating credentials are not build inputs.
 foreach($part in @('backend','frontend','tests','deployment','docs')){
  foreach($file in Get-ChildItem -LiteralPath (Join-Path $repo $part) -File -Recurse -Force){
   $relative=[IO.Path]::GetRelativePath($repo,$file.FullName).Replace('\','/')
   if($relative -match '^(backend/target/|frontend/(node_modules|dist)/|tests/(evidence|e2e/(node_modules|playwright-report|test-results))/)'){continue}
   if($file.Attributes -band [IO.FileAttributes]::ReparsePoint){throw 'Linked build input refused.'}
   [pscustomobject]@{relative=$relative;path=$file.FullName;sha256=(Sha $file.FullName)}
  }
 }
}
try {
 try{$locked=$mutex.WaitOne(0)}catch [Threading.AbandonedMutexException]{$locked=$true}
 if(-not $locked){throw 'Another runner owns the disposable PostgreSQL port.'}
 foreach($part in @('C:\RowadBuildCache','C:\RowadBuildCache\disposable',$base)){
  if((Test-Path -LiteralPath $part) -and ((Get-Item -LiteralPath $part -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked fixture parent refused.'}
 }
 if(Test-Path -LiteralPath $root){throw 'Fresh destination already exists.'}
 $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,55435);try{$listener.Start()}finally{$listener.Stop()}
 New-Item -ItemType Directory -Path $root,$source -Force|Out-Null
 Set-Content -LiteralPath (Join-Path $root 'ROWAD_CLEAN_BUILD.marker') -Value $runId
 $before=@(SourceFiles);$before|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $root 'source-inputs.json')
 foreach($file in $before){$destination=Join-Path $source $file.relative;New-Item -ItemType Directory -Path ([IO.Path]::GetDirectoryName($destination)) -Force|Out-Null;Copy-Item -LiteralPath $file.path -Destination $destination;if((Sha $destination) -ne $file.sha256){throw 'Working-tree input copy mismatch.'}}
 if((Sha (Join-Path $source 'docs/KNOWLEDGE_BASE.md')) -ne '6978d0a8743c507a3c4e365080826ea1059121096e70460411b890c52d1e225d'){throw 'Adopted KB guard mismatch.'}
 foreach($archive in $config.archives){
  $path=Join-Path 'C:\RowadBuildCache\installers' $archive.file
  if((Sha $path) -ne $archive.sha256){throw "Pinned archive checksum mismatch: $($archive.file)"}
  $destination=Join-Path $root "tools/$($archive.directory)";New-Item -ItemType Directory -Path $destination -Force|Out-Null
  [IO.Compression.ZipFile]::ExtractToDirectory($path,$destination)
 }
 $jdk=Join-Path $root 'tools/java/jdk-21.0.12.1+1';$node=Join-Path $root 'tools/node/node-v24.19.0-win-x64'
 $pgBin=Join-Path $root 'tools/postgres/pgsql/bin';$maven=Join-Path $root 'tools/maven/apache-maven-3.9.16/bin/mvn.cmd';$npm=Join-Path $node 'npm.cmd'
 $env:JAVA_HOME=$jdk;$env:Path=(Join-Path $jdk 'bin')+';'+$node+';'+$pgBin+';'+$env:Path
 $env:MAVEN_OPTS=$null;$env:MAVEN_ARGS=$null;$env:NODE_OPTIONS=$null
 foreach($name in @('npm-user.config','npm-global.config')){Set-Content -LiteralPath (Join-Path $root $name) -Value ''}
 $env:NPM_CONFIG_USERCONFIG=Join-Path $root 'npm-user.config';$env:NPM_CONFIG_GLOBALCONFIG=Join-Path $root 'npm-global.config'
 $versions=[ordered]@{}
 $versions.java=(& (Join-Path $jdk 'bin/java.exe') -version 2>&1|Out-String).Trim();Checked 'Java version'
 $versions.node=(& (Join-Path $node 'node.exe') --version|Out-String).Trim();Checked 'Node version'
 $versions.npm=(& $npm --version|Out-String).Trim();Checked 'npm version'
 $versions.postgres=(& (Join-Path $pgBin 'postgres.exe') --version|Out-String).Trim();Checked 'PostgreSQL version'
 $versions.maven=(& $maven --version|Out-String).Trim();Checked 'Maven version'
 if($versions.java -notmatch ('version "'+[regex]::Escape($config.javaRuntime)+'"') -or $versions.node -ne "v$($config.node)" -or $versions.npm -ne $config.npm -or $versions.postgres -ne "postgres (PostgreSQL) $($config.postgres)" -or $versions.maven -notmatch ('Apache Maven '+[regex]::Escape($config.maven))){throw 'Actual tool versions differ from declared pins.'}
 foreach($part in @('frontend','tests/e2e')){$package=Get-Content -LiteralPath (Join-Path $source "$part/package.json") -Raw|ConvertFrom-Json;if($package.engines.node -ne $config.node -or $package.packageManager -ne "npm@$($config.npm)"){throw 'Package tool declarations disagree.'}}
 [xml]$pom=Get-Content -LiteralPath (Join-Path $source 'backend/pom.xml') -Raw;if([int]$pom.project.properties.'java.version' -ne $config.javaMajor){throw 'Maven Java release disagrees.'}
 $versions|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $root 'actual-tool-versions.json')
 # Seed private repositories with immutable downloads, not prior installed dependencies.
 $mavenRepo=Join-Path $root 'maven-repository';$npmCache=Join-Path $root 'npm-cache'
 Copy-Item -LiteralPath 'C:\RowadBuildCache\packages\maven-repository' -Destination $mavenRepo -Recurse
 Copy-Item -LiteralPath 'C:\RowadBuildCache\packages\npm-cache' -Destination $npmCache -Recurse
 $mavenSettings=Join-Path $root 'maven-settings.xml';Set-Content -LiteralPath $mavenSettings -Value '<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0"/>'
 foreach($part in @('frontend','tests/e2e')){
  Push-Location (Join-Path $source $part)
  try{& $npm ci --offline --cache $npmCache --no-audit --no-fund --engine-strict *> (Join-Path $root ($part.Replace('/','-')+'-npm-ci.log'));Checked "Fresh npm ci $part"}finally{Pop-Location}
 }
 Push-Location (Join-Path $source 'frontend')
 try{foreach($step in @('test','typecheck','build','verify:bundle')){& $npm run $step *> (Join-Path $root "frontend-$($step.Replace(':','-')).log");Checked "Frontend $step"}}finally{Pop-Location}
 & (Join-Path $pgBin 'initdb.exe') -D $cluster -U postgres -A trust -E UTF8 --no-instructions *> (Join-Path $root 'initdb.log');Checked 'Fresh PostgreSQL initialization'
 Set-Content -LiteralPath (Join-Path $cluster 'ROWAD_TEST_ONLY.marker') -Value 'ROWAD_DISPOSABLE_TEST_CLUSTER_0205'
 $launcher=Start-Process -FilePath (Join-Path $pgBin 'pg_ctl.exe') -ArgumentList @('-D',$cluster,'-o','"-h 127.0.0.1 -p 55435"','-l',(Join-Path $root 'postgres.log'),'-w','start') -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $root 'start.log') -RedirectStandardError (Join-Path $root 'start-error.log')
 $launcher.WaitForExit();if($launcher.ExitCode -ne 0){throw 'Fresh PostgreSQL startup failed.'};$started=$true
 if([IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory')) -ne [IO.Path]::GetFullPath($cluster) -or (Sql postgres 'SHOW server_version') -ne $config.postgres){throw 'Physical cluster/version mismatch.'}
 [void](Sql postgres 'CREATE ROLE rowad_migrator LOGIN; CREATE ROLE rowad_runtime LOGIN; GRANT pg_read_all_settings TO rowad_migrator;')
 [void](Sql postgres 'CREATE DATABASE rowad_test_0205 OWNER rowad_migrator')
 [void](Sql rowad_test_0205 'GRANT USAGE ON SCHEMA public TO rowad_runtime')
 $env:ROWAD_DB_URL='jdbc:postgresql://127.0.0.1:55435/rowad_test_0205';$env:ROWAD_DB_MIGRATION_USER='rowad_migrator';$env:ROWAD_DB_RUNTIME_USER='rowad_runtime'
 $env:ROWAD_DB_MIGRATION_PASSWORD='disposable-trust-only';$env:ROWAD_DB_RUNTIME_PASSWORD='disposable-trust-only';$env:ROWAD_TEST_CLUSTER_DIR=$cluster;$env:ROWAD_UPLOAD_ROOT=Join-Path $root 'uploads'
 $selected=@('OrderReviewIntegrationTests','PaymentIntegrationTests','RefundIntegrationTests','ComplaintIntegrationTests','TaskOrderLinkIntegrationTests','ReportReadIntegrationTests')
 Push-Location (Join-Path $source 'backend')
 try{
  & $maven -o -B -ntp -s $mavenSettings "-Dmaven.repo.local=$mavenRepo" "-Dtest=$($selected -join ',')" test *> (Join-Path $root 'backend-test.log');Checked 'Fresh Java/PostgreSQL compatibility tests'
  & $maven -o -B -ntp -s $mavenSettings "-Dmaven.repo.local=$mavenRepo" '-DskipTests' package *> (Join-Path $root 'backend-package.log');Checked 'Fresh backend and renderer package'
 }finally{Pop-Location}
 $reports=@();$testCount=0;$failures=0;$errors=0;$skipped=0
 foreach($file in Get-ChildItem -LiteralPath (Join-Path $source 'backend/target/surefire-reports') -Filter 'TEST-*.xml' -File){[xml]$xml=Get-Content -LiteralPath $file.FullName -Raw;$suite=$xml.testsuite;$testCount+=[int]$suite.tests;$failures+=[int]$suite.failures;$errors+=[int]$suite.errors;$skipped+=[int]$suite.skipped;$reports+=@{path=$file.FullName;sha256=Sha $file.FullName;name=$suite.name;tests=[int]$suite.tests;failures=[int]$suite.failures;errors=[int]$suite.errors;skipped=[int]$suite.skipped}}
 if($reports.Count -ne $selected.Count -or $testCount -lt 6 -or ($failures+$errors+$skipped) -ne 0){throw 'Compatibility tests did not execute without failures or skips.'}
 $after=@(SourceFiles);if($after.Count -ne $before.Count){throw 'Working-tree input count changed.'};foreach($i in 0..($before.Count-1)){if($before[$i].relative -ne $after[$i].relative -or $before[$i].sha256 -ne $after[$i].sha256){throw 'Working-tree source changed during build.'}}
 $artifacts=@(foreach($path in @('backend/target/rowad-backend-0.0.1-SNAPSHOT.jar','backend/target/rowad-backend-0.0.1-SNAPSHOT-renderer.jar','frontend/dist/index.html')){@{path=Join-Path $source $path;sha256=Sha (Join-Path $source $path)}})
 $result=[ordered]@{instruction=25;state='PASS_CLEAN_BUILD_COMPATIBILITY';runId=$runId;fixtureRoot=$root;sourceCopy=$source;sourceFileCount=$before.Count;sourceManifestSha256=Sha (Join-Path $root 'source-inputs.json');sourceUnchanged=$true;toolchain=$versions;toolchainManifestSha256=Sha (Join-Path $repo 'deployment/build-toolchain.json');freshExtractedTools=$true;privateSeededDownloadCaches=$true;freshDependencyInstalls=$true;freshCluster=$true;physicalCluster=$cluster;databaseVersion=Sql postgres 'SHOW server_version';tests=$testCount;failures=$failures;errors=$errors;skipped=$skipped;selectedCompatibilityTests=$selected;reports=$reports;artifacts=$artifacts;runnerSha256=Sha $PSCommandPath;productionTouched=$false;sourceVersionsChanged=$false;releaseQualification='BLOCKED_F03';fullAcceptance='NOT RUN';releasePublished=$false;launch='NOT APPROVED';executedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')}
} finally {
 if($started){if([IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory')) -ne [IO.Path]::GetFullPath($cluster) -or (Get-Content -LiteralPath (Join-Path $root 'ROWAD_CLEAN_BUILD.marker') -Raw).Trim() -ne $runId){throw 'Refuse to stop an unowned database.'};& (Join-Path $pgBin 'pg_ctl.exe') -D $cluster -m fast -w stop *> (Join-Path $root 'stop.log');Checked 'Stop fresh owned PostgreSQL';if($result){$result.databaseStopped=$true}}
 foreach($key in $keys){[Environment]::SetEnvironmentVariable($key,$saved[$key],'Process')}
 if($locked){$mutex.ReleaseMutex()};$mutex.Dispose()
}
if($result){$serialized=$result|ConvertTo-Json -Depth 15;$serialized|Set-Content -LiteralPath (Join-Path $root 'result.json');if($ResultPath){$serialized|Set-Content -LiteralPath $ResultPath};Write-Output "PASS clean build compatibility: $testCount Java/PostgreSQL tests. Evidence $root"}
