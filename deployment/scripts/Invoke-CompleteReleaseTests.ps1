[CmdletBinding()]
param(
 [Parameter(Mandatory)][string]$ReleaseRef,
 [Parameter(Mandatory)][string]$OutputDirectory,
 [string]$CandidateManifestPath
)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
. (Join-Path $PSScriptRoot 'Release-TestEvidence.ps1')
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$out=[IO.Path]::GetFullPath($OutputDirectory)
if(Test-Path -LiteralPath $out){throw 'Qualification evidence requires a fresh output directory.'}
# This job runs only on a dedicated, disposable Windows release runner. It never
# installs a service, touches production accounts or invokes the installed worker.
if(-not $IsWindows -or -not [Environment]::Is64BitProcess -or $PSVersionTable.PSVersion.Major -lt 7){throw 'Windows x64 PowerShell 7 required.'}
$parent=[IO.Path]::GetDirectoryName($out)
while($parent){if((Test-Path -LiteralPath $parent) -and ((Get-Item -LiteralPath $parent).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked evidence parent refused.'};$parent=[IO.Path]::GetDirectoryName($parent)}
New-Item -ItemType Directory -Path (Join-Path $out 'logs'),(Join-Path $out 'results'),(Join-Path $out 'raw') -Force|Out-Null
$pwsh=Join-Path $PSHOME 'pwsh.exe'
$steps=@(Get-CompleteReleaseTestNames|ForEach-Object{@{name=$_;result='NOT RUN';exitCode=$null;command=@();workingDirectory=$repo;log='';startedAtUtc=$null;completedAtUtc=$null}})
$record=@{schemaVersion=1;result='RUNNING';source=@{};environment=@{os=$PSVersionTable.OS;powershell=$PSVersionTable.PSVersion.ToString()};steps=$steps;images=@();files=@();failure=$null;host=$env:COMPUTERNAME;createdAtUtc=[DateTimeOffset]::UtcNow.ToString('o');ci=@{runId=$env:GITHUB_RUN_ID;attempt=$env:GITHUB_RUN_ATTEMPT;repository=$env:GITHUB_REPOSITORY;event=$env:GITHUB_EVENT_NAME;sha=$env:GITHUB_SHA;ref=$env:GITHUB_REF};productionTouched=$false;launchApproved=$false}
$record.scope=if($CandidateManifestPath){'EXACT_CANDIDATE_TESTS'}else{'SOURCE_TESTS_ONLY'}
$record.environmentProbes=@()
$record.fixtureImages=@()
function Save-Record {$record|ConvertTo-Json -Depth 35|Set-Content -LiteralPath (Join-Path $out 'qualification.json') -Encoding utf8}
function Git([string[]]$Arguments){$v=& git.exe -C $repo @Arguments|Out-String;if($LASTEXITCODE -ne 0){throw 'Release Git identity check failed.'};$v.Trim()}
function Inputs {
 foreach($relative in @((Git @('ls-files')) -split "`n")){
  if(-not $relative){continue}
  $file=Resolve-ReleaseEvidenceFile $repo $relative
  @{path=$relative;bytes=(Get-Item -LiteralPath $file).Length;sha256=Get-ReleaseEvidenceHash $file}
 }
}
function Run([string]$Name,[string]$Exe,[string[]]$Arguments,[string]$WorkingDirectory=$repo){
 $entry=@($steps|Where-Object name -eq $Name)[0]
 $entry.command=@($Exe)+$Arguments;$entry.workingDirectory=$WorkingDirectory;$entry.log="logs/$Name.log"
 $entry.result='RUNNING';$entry.startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');Save-Record
 Push-Location $WorkingDirectory
 try{& $Exe @Arguments *> (Join-Path $out $entry.log);$code=$LASTEXITCODE;if($null -eq $code){throw 'Native command did not return an exit code.'};$entry.exitCode=$code;$entry.result=if($code -eq 0){'PASS'}else{'FAIL'}}
 catch{$entry.result='FAIL';$entry.exitCode=$null;$_|Out-String|Add-Content -LiteralPath (Join-Path $out $entry.log)}
 finally{Pop-Location;$entry.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');Save-Record}
 Write-Output "$($entry.result) $Name exit=$($entry.exitCode)"
}
function Run-Test([string]$Name,[string]$Source=$repo){
 if($Name -eq 'ci-postgres-prerequisite'){
  Run $Name $pwsh @('-NoProfile','-NonInteractive','-File',(Join-Path $PSScriptRoot 'Invoke-CiPostgresQualification.ps1'),'-ResultPath',(Join-Path $out "results/$Name.json"))
  return
 }
 $file=Join-Path $Source "tests/release/$Name.Tests.ps1"
 $tokens=$null;$errors=$null;$ast=[Management.Automation.Language.Parser]::ParseFile($file,[ref]$tokens,[ref]$errors)
 if($errors.Count){throw "Cannot parse test $Name"}
 $args=@('-NoProfile','-NonInteractive','-File',$file)
 if(@($ast.ParamBlock.Parameters|Where-Object {$_.Name.VariablePath.UserPath -eq 'ResultPath'}).Count){$args+=@('-ResultPath',(Join-Path $out "results/$Name.json"))}
 Run $Name $pwsh $args $Source
 if(@($args|Where-Object{$_ -eq '-ResultPath'}).Count -and @($steps|Where-Object name -eq $Name)[0].result -eq 'PASS' -and
    -not (Test-Path -LiteralPath (Join-Path $out "results/$Name.json"))){
  @($steps|Where-Object name -eq $Name)[0].result='FAIL';Save-Record
 }
}
function Version([string]$Name,[string]$Exe,[string[]]$Arguments){
 $value=& $Exe @Arguments 2>&1|Out-String;$code=$LASTEXITCODE
 $record.environmentProbes+=@{name=$Name;command=@($Exe)+$Arguments;exitCode=$code;output=$value.Trim()}
 if($code -ne 0){throw "Version probe $Name failed: $code"}
 $record.environment[$Name]=$value.Trim()
}
function Collect([string]$Directory,[string]$Name){
 $path=[IO.Path]::GetFullPath($Directory)
 $prefix='C:\RowadBuildCache\disposable\'
 $repoEvidence=Join-Path $repo 'tests/evidence'
 if(-not $path.StartsWith($prefix,[StringComparison]::OrdinalIgnoreCase) -and -not $path.StartsWith($repoEvidence+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw 'Raw evidence root is not disposable.'}
 if(-not(Test-Path -LiteralPath $path)){return}
 foreach($file in Get-ChildItem -LiteralPath $path -File -Recurse -Force){
  $rel=[IO.Path]::GetRelativePath($path,$file.FullName).Replace('\','/')
  if($rel -match '(^|/)(cluster|maven-repository|npm-cache|wrapper-home|node_modules|\.git)(/|$)' -or
     $rel -match '^wrong-version-tools/' -or
     ($rel -match '(^|/)tools/' -and $rel -notmatch 'tools/postgres-install\.json$')){continue}
  if($rel -match '^source/' -and $rel -notmatch '^source/(tests/evidence/|backend/target/surefire-reports/|tests/e2e/(test-results|playwright-report)/)'){continue}
  $nativeBinaryFixture=$path -match '\\19-04-script-test\\qualification30-[a-f0-9]{32}$' -and $file.Extension -in '.bin','.partial'
  if($file.Extension -notin '.log','.json','.xml','.txt','.png','.pdf','.zip','.webm' -and -not $nativeBinaryFixture){continue}
  if($file.Name -match '(?i)password|credentials|accounts\.local\.json'){continue}
  $approved=Resolve-ReleaseEvidenceFile $path $rel
  $destination=Join-Path $out "raw/$Name/$rel"
  New-Item -ItemType Directory -Path ([IO.Path]::GetDirectoryName($destination)) -Force|Out-Null
  Copy-Item -LiteralPath $approved -Destination $destination
  if((Get-ReleaseEvidenceHash $destination) -ne (Get-ReleaseEvidenceHash $approved)){throw 'Raw evidence copy differs.'}
 }
}
Save-Record
$before=@();$evidenceBefore=@();$catalog=$null
try{
 if($ReleaseRef -notmatch '^refs/(heads|tags)/[^\s]+$'){throw 'Use the actual fully qualified release branch or tag.'}
 $commit=Git @('rev-parse','HEAD');$refCommit=Git @('rev-parse',($ReleaseRef+'^{commit}'))
 if($commit -ne $refCommit -or (Git @('status','--porcelain'))){throw 'Gate requires the clean exact branch/tag checkout, including committed uploaded changes.'}
 $before=@(Inputs|Sort-Object path)
 $before|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $out 'source-inputs.json')
 $record.source=@{commit=$commit;tree=Git @('rev-parse','HEAD^{tree}');ref=$ReleaseRef;refCommit=$refCommit;workingTreeClean=$true;unchanged=$false;manifestSha256=Get-ReleaseEvidenceHash (Join-Path $out 'source-inputs.json');knowledgeBaseSha256=Get-ReleaseEvidenceHash (Join-Path $repo 'docs/KNOWLEDGE_BASE.md');uploadedArchiveSha256='cdb41bb3be09b41318f7539f4c80d923cecd49071af139110ae7e822e21ccc43';uploadedEmbeddedHead='f766f2a707ce336fdc6f4cc8cf7593511aab155a'}
 if($CandidateManifestPath){
  $candidate=Get-Content -LiteralPath $CandidateManifestPath -Raw|ConvertFrom-Json -AsHashtable
  if($candidate.source.commit -ne $commit -or $candidate.source.workingTreeClean -ne $true -or $candidate.source.releaseRef -ne $ReleaseRef){throw 'Candidate is from another source or release ref.'}
  $record.images=@($candidate.images)
  $record.candidateManifestSha256=Get-ReleaseEvidenceHash $CandidateManifestPath
  Copy-Item -LiteralPath $CandidateManifestPath -Destination (Join-Path $out 'candidate-input.json')
  foreach($image in $record.images){
   $archive=Resolve-ReleaseEvidenceFile ([IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($CandidateManifestPath))) $image.archive
   if((Get-ReleaseEvidenceHash $archive) -ne $image.archiveSha256){throw 'Candidate image archive differs.'}
  }
 }
 $jdk='C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1';$node='C:\RowadBuildTools\node-v24.19.0\node-v24.19.0-win-x64';$pg='C:\RowadBuildTools\postgresql-17.11\pgsql\bin'
 $env:JAVA_HOME=$jdk;$env:Path=(Join-Path $jdk 'bin')+';'+$node+';'+$pg+';'+$env:Path
 $env:ROWAD_CI_PG_BIN=$pg;$env:ROWAD_CI_JDK=$jdk;$env:ROWAD_CI_NODE=$node;$env:ROWAD_CI_NPM=Join-Path $node 'npm.cmd'
 $env:ROWAD_CI_MAVEN_REPO='C:\RowadBuildCache\packages\maven-repository';$env:ROWAD_CI_NPM_CACHE='C:\RowadBuildCache\packages\npm-cache'
 $env:MAVEN_SKIP_RC='true';$env:MAVEN_OPTS='';$env:MAVEN_ARGS='';$env:MAVEN_CONFIG='';$env:NODE_OPTIONS=''
 Version java (Join-Path $jdk 'bin/java.exe') @('-version')
 Version node (Join-Path $node 'node.exe') @('--version')
 Version npm (Join-Path $node 'npm.cmd') @('--version')
 Version postgres (Join-Path $pg 'pg_config.exe') @('--version')
 Version docker 'docker.exe' @('version','--format','{{json .}}')
 foreach($fixtureReference in @('postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652','rowad/maintenance:18-07-local')){
  $args=@('image','inspect','--format','{{.Id}}|{{.Os}}|{{.Architecture}}',$fixtureReference)
  $value=(& docker.exe @args|Out-String).Trim();$code=$LASTEXITCODE
  $record.environmentProbes+=@{name='fixture-image';command=@('docker.exe')+$args;exitCode=$code;output=$value}
  $fields=$value -split '\|'
  if($code -ne 0 -or $fields.Count -ne 3 -or $fields[1] -ne 'linux' -or $fields[2] -ne 'amd64'){throw 'Test fixture image is missing or on the wrong platform.'}
  $record.fixtureImages+=@{sourceReference=$fixtureReference;imageId=$fields[0];platform='linux/amd64';use='Existing disposable recovery fixture, separate from candidate exports'}
 }
 Version restic 'C:\RowadBuildCache\packages\restic-0.19.1-windows-amd64\restic_0.19.1_windows_amd64.exe' @('version')
 foreach($browser in @(@{name='edge';path='C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'},
   @{name='chromium';path='C:\RowadBuildCache\packages\playwright-browsers-1.63.0\chromium-1243\chrome-win64\chrome.exe'})){
  $file=Get-Item -LiteralPath $browser.path -ErrorAction Stop
  $record.environment[$browser.name]=$file.VersionInfo.ProductVersion
  $record.environment[$browser.name+'Executable']=@{path=$file.FullName;sha256=Get-ReleaseEvidenceHash $file.FullName;versionSource='PE ProductVersion; invoked by existing browser test harness'}
 }
 if($record.environment.java -notmatch '21\.0\.12\.1' -or $record.environment.node -ne 'v24.19.0' -or
    $record.environment.npm -ne '11.17.0' -or $record.environment.postgres -ne 'PostgreSQL 17.11'){throw 'Executed prepared-runner versions differ from the declared release baseline.'}
 $catalog=Get-Content -LiteralPath (Join-Path $repo 'docs/dependency-inputs.json') -Raw|ConvertFrom-Json
 $env:PLAYWRIGHT_BROWSERS_PATH=Join-Path $catalog.inputRoot 'windows-browsers';$env:PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD='1'
 $evidenceBefore=@(Get-ChildItem -LiteralPath (Join-Path $repo 'tests/evidence') -Directory|ForEach-Object FullName)
 Run 'source-checks' $pwsh @('-NoProfile','-File',(Join-Path $PSScriptRoot 'Invoke-ReleaseSourceChecks.ps1'))
 Run-Test 'fresh-working-tree-build'
 $freshPath=Join-Path $out 'results/fresh-working-tree-build.json'
 if(Test-Path -LiteralPath $freshPath){$fresh=Get-Content -LiteralPath $freshPath -Raw|ConvertFrom-Json;Collect $fresh.fixtureRoot 'fresh-build';if($fresh.state -eq 'PASS_FRESH_WORKING_TREE_BUILDS'){$record.environment.maven=$fresh.toolchain.maven;$env:MAVEN_USER_HOME=Join-Path $fresh.fixtureRoot 'wrapper-home'}}
 Run 'full-browser-suite' $pwsh @('-NoProfile','-File',(Join-Path $PSScriptRoot 'test.ps1'),'-FreshDatabase')
 Run-Test 'backend-full-suite'
 # Supplement runners require a fresh installed frontend and a private wrapper cache.
 # Their own markers and physical database guards remain intact.
 if((Test-Path -LiteralPath $freshPath) -and $fresh.state -eq 'PASS_FRESH_WORKING_TREE_BUILDS'){
  $env:MAVEN_USER_HOME=Join-Path $fresh.fixtureRoot 'wrapper-home';$env:MAVEN_SKIP_RC='true'
  foreach($name in (Get-CompleteReleaseTestNames|Select-Object -Skip 4 -First 8)){Run-Test $name $fresh.sourceCopy}
 }
 foreach($name in (Get-CompleteReleaseTestNames|Select-Object -Skip 12|Where-Object{$_ -ne 'test-coverage'})){Run-Test $name}
 foreach($file in Get-ChildItem -LiteralPath (Join-Path $out 'results') -Filter '*.json' -File){$result=Get-Content -LiteralPath $file.FullName -Raw|ConvertFrom-Json;if($result.PSObject.Properties.Name -contains 'fixtureRoot'){Collect $result.fixtureRoot $file.BaseName}}
 foreach($directory in Get-ChildItem -LiteralPath (Join-Path $repo 'tests/evidence') -Directory){if($directory.FullName -notin $evidenceBefore){Collect $directory.FullName ('suite-'+$directory.Name)}}
 Run 'test-coverage' $pwsh @('-NoProfile','-File',(Join-Path $PSScriptRoot 'Measure-CompleteTestCoverage.ps1'),'-EvidenceRoot',$out,'-ResultPath',(Join-Path $out 'results/test-coverage.json'))
 $after=@(Inputs|Sort-Object path)
 if(($before|ConvertTo-Json -Depth 6 -Compress) -cne ($after|ConvertTo-Json -Depth 6 -Compress) -or
    (Git @('rev-parse','HEAD')) -ne $commit -or (Git @('rev-parse',($ReleaseRef+'^{commit}'))) -ne $commit -or (Git @('status','--porcelain'))){throw 'Release source changed during qualification.'}
 $record.source.unchanged=$true
 $record.result=if(@($steps|Where-Object result -ne 'PASS').Count){'FAIL'}else{'PASS'}
}catch{$record.result='FAIL';$record.failure=$_.Exception.Message;[Console]::Error.WriteLine($record.failure)}
finally{
 try{
  foreach($file in Get-ChildItem -LiteralPath (Join-Path $out 'results') -Filter '*.json' -File){
   $result=Get-Content -LiteralPath $file.FullName -Raw|ConvertFrom-Json
   if($result.PSObject.Properties.Name -contains 'fixtureRoot'){Collect $result.fixtureRoot $file.BaseName}
  }
  if($evidenceBefore.Count){foreach($directory in Get-ChildItem -LiteralPath (Join-Path $repo 'tests/evidence') -Directory){if($directory.FullName -notin $evidenceBefore){Collect $directory.FullName ('suite-'+$directory.Name)}}}
 }catch{$record.result='FAIL';$record.failure='Evidence collection failed: '+$_.Exception.Message}
 $record.files=@(Get-ChildItem -LiteralPath $out -File -Recurse|Where-Object{$_.FullName -ne (Join-Path $out 'qualification.json')}|Sort-Object FullName|ForEach-Object{@{path=[IO.Path]::GetRelativePath($out,$_.FullName).Replace('\','/');bytes=$_.Length;sha256=Get-ReleaseEvidenceHash $_.FullName}})
 $record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');Save-Record
}
if($record.result -eq 'PASS'){
 try{$null=Assert-CompleteReleaseTestEvidence $out $(if($CandidateManifestPath){$candidate}else{$null})}
 catch{$record.result='FAIL';$record.failure=$_.Exception.Message;Save-Record}
}
Write-Output "$($record.result): complete test evidence $out"
if($record.result -ne 'PASS'){exit 1}
