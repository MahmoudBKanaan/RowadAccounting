[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$catalog=Get-Content -LiteralPath (Join-Path $repo 'docs/dependency-inputs.json') -Raw|ConvertFrom-Json -AsHashtable
if($catalog.instruction -ne 26 -or $catalog.softwareInputsVerified -ne $true){throw 'Verified connected build inputs required.'}
$vault=[string]$catalog.inputRoot
$id=[guid]::NewGuid().ToString('N');$base='C:\RowadBuildCache\disposable\backend-full-suite';$root=Join-Path $base $id
foreach($path in @('C:\RowadBuildCache','C:\RowadBuildCache\disposable',$base,$vault)){
 if((Test-Path -LiteralPath $path) -and ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked build parent refused.'}
}
if(Test-Path -LiteralPath $root){throw 'Fresh fixture already exists.'}
$source=Join-Path $root 'source';$steps=[Collections.Generic.List[object]]::new();$result=$null;$started=$false;$locked=$false;$mutex=[Threading.Mutex]::new($false,'Global\RowadDisposableTestCluster0205')
$environmentKeys=@('JAVA_HOME','Path','MAVEN_SKIP_RC','MAVEN_USER_HOME','MAVEN_CONFIG','MAVEN_OPTS','MAVEN_ARGS','MAVEN_DEBUG_OPTS','NODE_OPTIONS','NPM_CONFIG_USERCONFIG','NPM_CONFIG_GLOBALCONFIG','ROWAD_TEST_INJECT_FAILURE','PLAYWRIGHT_BROWSERS_PATH','PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD','ROWAD_DB_URL','ROWAD_DB_MIGRATION_USER','ROWAD_DB_MIGRATION_PASSWORD','ROWAD_DB_RUNTIME_USER','ROWAD_DB_RUNTIME_PASSWORD','ROWAD_TEST_CLUSTER_DIR','ROWAD_TEST_EVIDENCE_DIR','ROWAD_UPLOAD_ROOT','ROWAD_RENDERER_JAR')
$environmentKeys+=@([Environment]::GetEnvironmentVariables('Process').Keys|Where-Object { [string]$_ -like 'ROWAD_*' })
$saved=@{};foreach($key in $environmentKeys|Sort-Object -Unique){$saved[$key]=[Environment]::GetEnvironmentVariable($key,'Process')}
$filesByRelative=@{};foreach($file in $catalog.files){$filesByRelative[[string]$file.relative]=$file}
function Sha([string]$Path){(Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()}
function Verified([string]$Relative){
 if(-not $filesByRelative.ContainsKey($Relative)){throw "Input not in verified catalog: $Relative"}
 $entry=$filesByRelative[$Relative];$path=Join-Path $vault $Relative
 $walk=$path
 while($walk -and ($walk -eq $vault -or $walk.StartsWith($vault+'\',[StringComparison]::OrdinalIgnoreCase))){
  if((Get-Item -LiteralPath $walk -Force).Attributes -band [IO.FileAttributes]::ReparsePoint){throw 'Linked connected input refused.'};$walk=[IO.Path]::GetDirectoryName($walk)
 }
 if((Get-Item -LiteralPath $path).Length -ne [long]$entry.bytes -or (Sha $path) -ne $entry.sha256){throw "Connected input checksum mismatch: $Relative"}
 return $path
}
function Inputs {
 foreach($part in @('backend','frontend','tests','deployment','docs')){
  foreach($file in Get-ChildItem -LiteralPath (Join-Path $repo $part) -File -Force -Recurse){
   $relative=[IO.Path]::GetRelativePath($repo,$file.FullName).Replace('\','/')
   if($relative -match '(^|/)(node_modules|target|dist|evidence|playwright-report|test-results|\.git)(/|$)'){continue}
   if($relative -match '(^|/)(secrets|uploads|backup-staging|production-dumps)(/|$)' -and $relative -notmatch '^frontend/src/shared/uploads/'){throw 'Unexpected protected build input.'}
   if($file.Name -eq '.env' -or $file.Extension -in '.key','.pem','.pfx','.dump','.bak'){throw 'Unexpected protected build input.'}
   if($file.Attributes -band [IO.FileAttributes]::ReparsePoint){throw 'Linked source input refused.'}
   [pscustomobject]@{relative=$relative;path=$file.FullName;sha256=(Sha $file.FullName)}
  }
 }
}
function Run([string]$Name,[string]$WorkingDirectory,[string]$Executable,[string[]]$Arguments){
 $log=Join-Path $root ($Name+'.log');$started=[DateTimeOffset]::UtcNow
 Push-Location $WorkingDirectory
 try{& $Executable @Arguments *> $log;$code=$LASTEXITCODE}finally{Pop-Location}
 $steps.Add(@{step=$Name;command=@($Executable)+$Arguments;workingDirectory=$WorkingDirectory;log=$log;logSha256=(Sha $log);exitCode=$code;startedAtUtc=$started.ToString('o');completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')})
 if($code -ne 0){throw "$Name failed with exit code $code; evidence: $log"}
 Write-Output "PASS $Name"
}
try{
 New-Item -ItemType Directory -Path $root,$source | Out-Null
 Set-Content -LiteralPath (Join-Path $root 'ROWAD_BACKEND_SUITE.marker') -Value $id
 $before=@(Inputs|Sort-Object relative);$before|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $root 'source-inputs.json')
 foreach($file in $before){$destination=Join-Path $source $file.relative;New-Item -ItemType Directory -Path ([IO.Path]::GetDirectoryName($destination)) -Force|Out-Null;Copy-Item -LiteralPath $file.path -Destination $destination;if((Sha $destination) -ne $file.sha256){throw 'Working-tree copy differs.'}}
 foreach($part in @('frontend/node_modules','tests/e2e/node_modules','frontend/dist','backend/target')){if(Test-Path -LiteralPath (Join-Path $source $part)){throw 'Generated input was imported.'}}
 $toolchain=Get-Content -LiteralPath (Join-Path $source 'deployment/build-toolchain.json') -Raw|ConvertFrom-Json
 foreach($kind in @('java','node')){
  $archive=@($toolchain.archives|Where-Object directory -eq $kind)[0]
  $zip=Verified ('tool-archives/'+$archive.file);if((Sha $zip) -ne $archive.sha256){throw 'Toolchain pin differs.'}
  $destination=Join-Path $root "tools/$kind";New-Item -ItemType Directory -Path $destination|Out-Null
  [IO.Compression.ZipFile]::ExtractToDirectory($zip,$destination)
 }
 $jdk=Join-Path $root 'tools/java/jdk-21.0.12.1+1';$node=Join-Path $root 'tools/node/node-v24.19.0-win-x64'
 $nodeExe=Join-Path $node 'node.exe';$npmCli=Join-Path $node 'node_modules/npm/bin/npm-cli.js'
 foreach($key in $saved.Keys){if($key -like 'ROWAD_*'){[Environment]::SetEnvironmentVariable($key,$null,'Process')}}
 $env:JAVA_HOME=$jdk;$env:Path=(Join-Path $jdk 'bin')+';'+$node+';'+$env:Path;$env:MAVEN_SKIP_RC='true';$env:MAVEN_CONFIG='';$env:MAVEN_OPTS='';$env:MAVEN_ARGS='';$env:MAVEN_DEBUG_OPTS='';$env:NODE_OPTIONS=''
 foreach($key in @('USERCONFIG','GLOBALCONFIG')){$path=Join-Path $root "npm-$key.config";[IO.File]::WriteAllText($path,'');[Environment]::SetEnvironmentVariable('NPM_CONFIG_'+$key,$path,'Process')}
 $versions=@{java=(& (Join-Path $jdk 'bin/java.exe') -version 2>&1|Out-String).Trim();node=(& $nodeExe --version|Out-String).Trim();npm=(& $nodeExe $npmCli --version|Out-String).Trim()}
 if($versions.java -notmatch '21\.0\.12\.1' -or $versions.node -ne 'v24.19.0' -or $versions.npm -ne '11.17.0'){throw 'Executed tool version mismatch.'}
 $mavenRepo=Join-Path $root 'maven-repository';New-Item -ItemType Directory -Path $mavenRepo|Out-Null
 $mavenEntries=@($catalog.files|Where-Object relative -like 'licensed-maven-repository/*')
 if($mavenEntries.Count -ne 1142){throw 'Verified licensed Maven closure incomplete.'}
 foreach($entry in $mavenEntries){$original=Verified $entry.relative;$destination=Join-Path $mavenRepo $entry.relative.Substring('licensed-maven-repository/'.Length);New-Item -ItemType Directory -Path ([IO.Path]::GetDirectoryName($destination)) -Force|Out-Null;Copy-Item -LiteralPath $original -Destination $destination;if((Sha $destination) -ne $entry.sha256){throw 'Copied Maven input mismatch.'}}
 $npmInputs=Get-Content -LiteralPath (Verified 'npm-acquisition.json') -Raw|ConvertFrom-Json
 foreach($item in $npmInputs){$relative=[IO.Path]::GetRelativePath($vault,$item.acquiredPath).Replace('\','/');[void](Verified $relative)}
 $npmCache=Join-Path $root 'npm-cache';New-Item -ItemType Directory -Path $npmCache|Out-Null
 $seed=Join-Path $root 'seed-npm.cjs'
 [IO.File]::WriteAllText($seed,@'
const fs=require('node:fs');const cacache=require(process.argv[2]);const items=JSON.parse(fs.readFileSync(process.argv[3],'utf8').replace(/^\uFEFF/,''));(async()=>{for(const i of items){await cacache.put(process.argv[4]+'/_cacache','make-fetch-happen:request-cache:'+i.resolved,fs.readFileSync(i.acquiredPath),{integrity:i.integrity,metadata:{url:i.resolved,reqHeaders:{},resHeaders:{'content-type':'application/octet-stream','cache-control':'public, immutable'},time:Date.now(),options:{}}});}console.log('Seeded '+items.length+' lock-verified tarballs');})().catch(e=>{console.error(e);process.exit(1)});
'@)
 Run 'seed-verified-npm-tarballs' $root $nodeExe @($seed,(Join-Path $node 'node_modules/npm/node_modules/cacache'),(Join-Path $vault 'npm-acquisition.json'),$npmCache)
 $lockedBefore=@{};foreach($part in @('frontend','tests/e2e')){foreach($file in @('package.json','package-lock.json')){$rel="$part/$file";$lockedBefore[$rel]=Sha (Join-Path $source $rel)}}
 foreach($part in @('frontend','tests/e2e')){Run ($part.Replace('/','-')+'-npm-ci') (Join-Path $source $part) $nodeExe @($npmCli,'ci','--offline','--cache',$npmCache,'--engine-strict','--no-audit','--no-fund')}
 # Seed the wrapper's own distribution cache from the verified vendor ZIP. The
 # bucket is the observed uploaded wrapper's URL hash, not a system Maven home.
 $properties=@{};foreach($line in Get-Content -LiteralPath (Join-Path $source 'backend/.mvn/wrapper/maven-wrapper.properties')){if($line -match '^([^=#]+)=(.*)$'){$properties[$Matches[1]]=$Matches[2]}}
 $distribution=Verified 'maven-wrapper/apache-maven-3.9.16-bin.zip'
 if((Sha $distribution) -ne $properties.distributionSha256Sum -or (Sha (Join-Path $source 'backend/.mvn/wrapper/maven-wrapper.jar')) -ne $properties.wrapperSha256Sum){throw 'Uploaded wrapper integrity pin mismatch.'}
 $env:MAVEN_USER_HOME=Join-Path $root 'wrapper-home'
 $distributionCache=Join-Path $env:MAVEN_USER_HOME 'wrapper/dists/apache-maven-3.9.16-bin/4200fbc6'
 New-Item -ItemType Directory -Path $distributionCache -Force|Out-Null
 Copy-Item -LiteralPath $distribution -Destination (Join-Path $distributionCache 'apache-maven-3.9.16-bin.zip')
 [IO.Compression.ZipFile]::ExtractToDirectory($distribution,$distributionCache)
 $wrapper=Join-Path $source 'backend/mvnw.cmd';Run 'uploaded-wrapper-version' (Join-Path $source 'backend') $wrapper @('--version')
 $versions.maven=Get-Content -LiteralPath (Join-Path $root 'uploaded-wrapper-version.log') -Raw
 if($versions.maven -notmatch 'Apache Maven 3\.9\.16' -or -not $versions.maven.Contains($distributionCache)){throw 'Wrapper did not use its private verified distribution.'}
 $settings=Join-Path $root 'maven-settings.xml';[IO.File]::WriteAllText($settings,'<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0"/>')
 Run 'backend-wrapper-clean-package' (Join-Path $source 'backend') $wrapper @('-o','-B','-ntp','-s',$settings,"-Dmaven.repo.local=$mavenRepo",'-DskipTests','clean','package')

 $renderer=Join-Path $root 'fresh-renderer.jar';Copy-Item -LiteralPath (Join-Path $source 'backend/target/rowad-backend-0.0.1-SNAPSHOT-renderer.jar') -Destination $renderer
 $env:ROWAD_RENDERER_JAR=$renderer;$env:PLAYWRIGHT_BROWSERS_PATH=Join-Path $vault 'windows-browsers';$env:PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD='1'
 foreach($entry in @($catalog.files|Where-Object relative -like 'windows-browsers/*')){[void](Verified $entry.relative)}
 $pgArchive=@($toolchain.archives|Where-Object directory -eq 'postgres')[0];$pgZip=Verified ('tool-archives/'+$pgArchive.file)
 if((Sha $pgZip) -ne $pgArchive.sha256){throw 'PostgreSQL archive pin mismatch.'}
 $pgTools=Join-Path $root 'tools/postgres';New-Item -ItemType Directory -Path $pgTools|Out-Null;[IO.Compression.ZipFile]::ExtractToDirectory($pgZip,$pgTools);$pgBin=Join-Path $pgTools 'pgsql/bin'
 $versions.postgres=(& (Join-Path $pgBin 'postgres.exe') --version|Out-String).Trim();if($versions.postgres -ne 'postgres (PostgreSQL) 17.11'){throw 'Actual PostgreSQL version mismatch.'}
 try{$locked=$mutex.WaitOne(0)}catch [Threading.AbandonedMutexException]{$locked=$true};if(-not $locked){throw 'Another runner owns test port.'}
 $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,55435);try{$listener.Start()}finally{$listener.Stop()}
 $cluster=Join-Path $root 'cluster'
 Run 'postgres-initdb' $root (Join-Path $pgBin 'initdb.exe') @('-D',$cluster,'-U','postgres','-A','trust','-E','UTF8','--no-instructions')
 Set-Content -LiteralPath (Join-Path $cluster 'ROWAD_TEST_ONLY.marker') -Value 'ROWAD_DISPOSABLE_TEST_CLUSTER_0205'
 $launcher=Start-Process -FilePath (Join-Path $pgBin 'pg_ctl.exe') -ArgumentList @('-D',$cluster,'-o','"-h 127.0.0.1 -p 55435"','-l',(Join-Path $root 'postgres.log'),'-w','start') -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $root 'start.log') -RedirectStandardError (Join-Path $root 'start-error.log')
 $launcher.WaitForExit();if($launcher.ExitCode -ne 0){throw 'PostgreSQL startup failed.'};$started=$true
 function Sql([string]$Database,[string]$Query){$v=& (Join-Path $pgBin 'psql.exe') -X -At -v ON_ERROR_STOP=1 -h 127.0.0.1 -p 55435 -U postgres -d $Database -c $Query|Out-String;if($LASTEXITCODE -ne 0){throw 'Owned-cluster SQL failed.'};$v.Trim()}
 if([IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory')) -ne [IO.Path]::GetFullPath($cluster) -or (Sql postgres 'SHOW server_version') -ne '17.11'){throw 'Physical PostgreSQL cluster/version mismatch.'}
 [void](Sql postgres 'CREATE ROLE rowad_migrator LOGIN; CREATE ROLE rowad_runtime LOGIN; GRANT pg_read_all_settings TO rowad_migrator;')
 [void](Sql postgres 'CREATE DATABASE rowad_test_0205 OWNER rowad_migrator');[void](Sql rowad_test_0205 'GRANT USAGE ON SCHEMA public TO rowad_runtime')
 $env:ROWAD_DB_URL='jdbc:postgresql://127.0.0.1:55435/rowad_test_0205';$env:ROWAD_DB_MIGRATION_USER='rowad_migrator';$env:ROWAD_DB_RUNTIME_USER='rowad_runtime';$env:ROWAD_DB_MIGRATION_PASSWORD='disposable-trust-only';$env:ROWAD_DB_RUNTIME_PASSWORD='disposable-trust-only';$env:ROWAD_TEST_CLUSTER_DIR=$cluster;$env:ROWAD_UPLOAD_ROOT=Join-Path $root 'uploads';$env:ROWAD_TEST_EVIDENCE_DIR=Join-Path $root 'database-evidence'
 New-Item -ItemType Directory -Path $env:ROWAD_TEST_EVIDENCE_DIR|Out-Null
 # Discover every JUnit source class, including IT names absent from default Surefire includes.
 $classes=@(foreach($file in Get-ChildItem -LiteralPath (Join-Path $source 'backend/src/test/java') -File -Recurse -Filter '*.java'){$content=Get-Content -LiteralPath $file.FullName -Raw;if($content -match '@(?:Test|ParameterizedTest|RepeatedTest|TestFactory|TestTemplate)\b'){$file.BaseName}})|Sort-Object -Unique
 $classes|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $root 'discovered-test-classes.json')
 $command=@('-o','-B','-ntp','-s',$settings,"-Dmaven.repo.local=$mavenRepo",("-Dtest="+($classes -join ',')),"-Drowad.renderer.jar=$renderer",("-Drowad.renderer.qa.pdf="+(Join-Path $root 'rendered/invoice.pdf')),'clean','test')
 $begin=[DateTimeOffset]::UtcNow;Push-Location (Join-Path $source 'backend')
 try{& $wrapper @command *> (Join-Path $root 'backend-full-suite.log');$testExit=$LASTEXITCODE}finally{Pop-Location}
 $steps.Add(@{step='backend-full-suite';command=@($wrapper)+$command;exitCode=$testExit;log=Join-Path $root 'backend-full-suite.log';startedAtUtc=$begin.ToString('o');completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')})
 $reportRoot=Join-Path $root 'baseline-junit';New-Item -ItemType Directory -Path $reportRoot|Out-Null
 $reports=@(foreach($file in Get-ChildItem -LiteralPath (Join-Path $source 'backend/target/surefire-reports') -Filter 'TEST-*.xml' -File){Copy-Item -LiteralPath $file.FullName -Destination $reportRoot;[xml]$xml=Get-Content -LiteralPath $file.FullName -Raw;@{name=$xml.testsuite.name;path=Join-Path $reportRoot $file.Name;sha256=Sha $file.FullName;tests=[int]$xml.testsuite.tests;failures=[int]$xml.testsuite.failures;errors=[int]$xml.testsuite.errors;skipped=[int]$xml.testsuite.skipped}})
 $after=@(Inputs|Sort-Object relative);if($before.Count -ne $after.Count){throw 'Source file count changed.'};for($i=0;$i -lt $before.Count;$i++){if($before[$i].relative -ne $after[$i].relative -or $before[$i].sha256 -ne $after[$i].sha256){throw 'Source changed during verification.'}}
 $result=@{instruction=29;state=$(if($testExit -eq 0){'BASELINE_PASS_SUPPLEMENTS_REQUIRED'}else{'BASELINE_FAILED_SUPPLEMENTS_REQUIRED'});runId=$id;fixtureRoot=$root;sourceCopy=$source;sourceFileCount=$before.Count;sourceManifestSha256=Sha (Join-Path $root 'source-inputs.json');sourceUnchanged=$true;actualToolchain=$versions;freshPhysicalCluster=$cluster;databaseVersion=Sql postgres 'SHOW server_version';freshDatabase=$true;h2Substitution=$false;rendererSha256=Sha $renderer;discoveredClasses=$classes;reports=$reports;steps=@($steps.ToArray());mavenExitCode=$testExit;productionTouched=$false;launch='NOT APPROVED';fullAcceptance='NOT RUN';executedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')}
}catch{
 $result=@{instruction=29;state='RUNNER_ERROR';fixtureRoot=$root;sourceCopy=$source;reason=$_.Exception.Message;steps=@($steps.ToArray());productionTouched=$false};throw
}finally{
 if($started){if([IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory')) -ne [IO.Path]::GetFullPath($cluster) -or (Get-Content -LiteralPath (Join-Path $root 'ROWAD_BACKEND_SUITE.marker') -Raw).Trim() -ne $id){throw 'Refuse to stop unowned cluster.'};& (Join-Path $pgBin 'pg_ctl.exe') -D $cluster -m fast -w stop *> (Join-Path $root 'stop.log');if($LASTEXITCODE -ne 0){throw 'Owned-cluster stop failed.'};if($result){$result.databaseStopped=$true}}
 foreach($key in $saved.Keys){[Environment]::SetEnvironmentVariable($key,$saved[$key],'Process')};if($locked){$mutex.ReleaseMutex()};$mutex.Dispose()
 if($result){$json=$result|ConvertTo-Json -Depth 18;[IO.File]::WriteAllText((Join-Path $root 'result.json'),$json);if($ResultPath){[IO.File]::WriteAllText($ResultPath,$json)}}
}
Write-Output "Baseline Maven exit $testExit; evidence $root"
if($testExit -ne 0){exit $testExit}
