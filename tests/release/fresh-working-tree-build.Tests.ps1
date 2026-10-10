[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$catalog=Get-Content -LiteralPath (Join-Path $repo 'docs/dependency-inputs.json') -Raw|ConvertFrom-Json -AsHashtable
if($catalog.instruction -ne 26 -or $catalog.softwareInputsVerified -ne $true){throw 'Verified connected build inputs required.'}
$vault=[string]$catalog.inputRoot
$id=[guid]::NewGuid().ToString('N');$base='C:\RowadBuildCache\disposable\working-tree-build';$root=Join-Path $base $id
foreach($path in @('C:\RowadBuildCache','C:\RowadBuildCache\disposable',$base,$vault)){
 if((Test-Path -LiteralPath $path) -and ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked build parent refused.'}
}
if(Test-Path -LiteralPath $root){throw 'Fresh fixture already exists.'}
$source=Join-Path $root 'source';$steps=[Collections.Generic.List[object]]::new();$result=$null
$environmentKeys=@('JAVA_HOME','Path','MAVEN_SKIP_RC','MAVEN_USER_HOME','MAVEN_CONFIG','MAVEN_OPTS','MAVEN_ARGS','MAVEN_DEBUG_OPTS','NODE_OPTIONS','NPM_CONFIG_USERCONFIG','NPM_CONFIG_GLOBALCONFIG','ROWAD_TEST_INJECT_FAILURE')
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
 Set-Content -LiteralPath (Join-Path $root 'ROWAD_WORKING_TREE_BUILD.marker') -Value $id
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
 foreach($step in @('test','typecheck','build','verify:bundle')){Run ('frontend-'+$step.Replace(':','-')) (Join-Path $source 'frontend') $nodeExe @($npmCli,'run',$step)}
 foreach($rel in $lockedBefore.Keys){if((Sha (Join-Path $source $rel)) -ne $lockedBefore[$rel]){throw 'npm ci changed package declarations or lockfiles.'}}
 $after=@(Inputs|Sort-Object relative);if($after.Count -ne $before.Count){throw 'Working-tree file count changed.'}
 for($i=0;$i -lt $before.Count;$i++){if($before[$i].relative -ne $after[$i].relative -or $before[$i].sha256 -ne $after[$i].sha256){throw 'Working tree changed during qualification.'}}
 $outputs=@(foreach($part in @('backend/target','frontend/dist')){foreach($file in Get-ChildItem -LiteralPath (Join-Path $source $part) -File -Recurse){@{relative=[IO.Path]::GetRelativePath($source,$file.FullName).Replace('\','/');bytes=$file.Length;sha256=(Sha $file.FullName)}}})
 $result=@{instruction=27;state='PASS_FRESH_WORKING_TREE_BUILDS';runId=$id;fixtureRoot=$root;sourceCopy=$source;sourceFileCount=$before.Count;sourceManifestSha256=(Sha (Join-Path $root 'source-inputs.json'));sourceUnchanged=$true;freshDependencyInstalls=$true;freshGeneratedOutput=$true;lockfilesUnchanged=$true;toolchain=$versions;steps=@($steps.ToArray());artifacts=$outputs;runnerSha256=(Sha $PSCommandPath);inputCatalogSha256=(Sha (Join-Path $repo 'docs/dependency-inputs.json'));backendTestExecution='NOT RUN: compile/package uses -DskipTests, compiles test sources';browserTestExecution='NOT RUN: dependencies installed only';fullAcceptance='NOT RUN';releaseQualification='BLOCKED_F03';productionTouched=$false;releasePublished=$false;launch='NOT APPROVED';executedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')}
}catch{
 $result=@{instruction=27;state='FAIL_FRESH_WORKING_TREE_BUILDS';runId=$id;fixtureRoot=$root;reason=$_.Exception.Message;steps=@($steps.ToArray());productionTouched=$false;releasePublished=$false;launch='NOT APPROVED'}
 throw
}finally{
 foreach($key in $saved.Keys){[Environment]::SetEnvironmentVariable($key,$saved[$key],'Process')}
 if($result){$json=$result|ConvertTo-Json -Depth 15;[IO.File]::WriteAllText((Join-Path $root 'result.json'),$json);if($ResultPath){[IO.File]::WriteAllText($ResultPath,$json)}}
}
Write-Output "PASS fresh wrapper/frontend builds; retained evidence: $root"
