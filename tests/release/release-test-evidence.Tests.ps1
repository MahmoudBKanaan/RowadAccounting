[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/Release-TestEvidence.ps1')
$root=Join-Path $env:TEMP ('rowad-test-evidence-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $root|Out-Null
$cases=[Collections.Generic.List[object]]::new()
function New-Fixture {
 New-Item -ItemType Directory -Path (Join-Path $root 'results') -Force|Out-Null
 @{result='PASS';backendClasses=1;browserCases=1;missingBackendClasses=@();uncovered=@();failed=@()}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $root 'results/test-coverage.json')
 Set-Content -LiteralPath (Join-Path $root 'source-inputs.json') -Value '[]'
 @{result='PASS';mandatoryChecksComplete=$true;staffDevicesVerified=$true;openFindings=@();notRunMandatory=@();sourceManifestSha256=(Get-ReleaseEvidenceHash (Join-Path $root 'source-inputs.json'))}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $root 'results/arabic-accessibility.json')
 @{result='PASS';acceptanceComplete=$true;privateUiCleared=$true;oldTabRecovered=$true;apiMismatchRecovered=$true;openFindings=@();notRunMandatory=@();sourceManifestSha256=(Get-ReleaseEvidenceHash (Join-Path $root 'source-inputs.json'))}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $root 'results/asset-release.json')
 Set-Content -LiteralPath (Join-Path $root 'command.log') -Value 'SYNTHETIC VALIDATOR FIXTURE ONLY'
 $files=@(foreach($name in @('source-inputs.json','command.log','results/test-coverage.json','results/arabic-accessibility.json','results/asset-release.json')){$path=Join-Path $root $name;@{path=$name;bytes=(Get-Item -LiteralPath $path).Length;sha256=Get-ReleaseEvidenceHash $path}})
 $source=@{commit=('a'*40);tree=('b'*40);ref='refs/tags/validator-fixture';refCommit=('a'*40);workingTreeClean=$true;unchanged=$true;manifestSha256=$files[0].sha256;knowledgeBaseSha256=('c'*64)}
 $images=@(foreach($name in @('app','web','db','maintenance')){@{service=$name;imageId=('sha256:'+('d'*64));archiveSha256=('e'*64);pinnedReference=($name+'@sha256:'+('d'*64))}})
 $steps=@(Get-CompleteReleaseTestNames|ForEach-Object{@{name=$_;result='PASS';exitCode=0;command=@('pwsh','-File','synthetic-fixture.ps1');workingDirectory=$root;log='command.log';startedAtUtc='2026-10-05T00:00:00Z';completedAtUtc='2026-10-05T00:01:00Z'}})
 @{schemaVersion=1;result='PASS';source=$source;environment=@{os='fixture Windows';powershell='7.6.5';java='21.0.12.1';node='v24.19.0';npm='11.17.0';postgres='PostgreSQL 17.11';maven='Apache Maven 3.9.16';docker='fixture docker';restic='fixture restic 0.19.1';edge='fixture browser';chromium='fixture browser'};steps=$steps;images=$images;files=$files}
}
function Candidate($Record){@{source=@{commit=$Record.source.commit;workingTreeClean=$true;releaseRef=$Record.source.ref;knowledgeBaseSha256=$Record.source.knowledgeBaseSha256};images=$Record.images|ConvertTo-Json -Depth 6|ConvertFrom-Json -AsHashtable}}
function Check([string]$Name,[scriptblock]$Mutation,[bool]$Accept=$false){
 $r=New-Fixture;$c=Candidate $r;& $Mutation $r $c
 $r|ConvertTo-Json -Depth 15|Set-Content -LiteralPath (Join-Path $root 'qualification.json')
 $accepted=$false;$why=$null
 try{$null=Assert-CompleteReleaseTestEvidence $root $c;$accepted=$true}catch{$why=$_.Exception.Message}
 if($accepted -ne $Accept){throw "Unexpected verifier result: $Name, accepted=$accepted, $why"}
 $cases.Add(@{name=$Name;state='PASS';accepted=$accepted;rejection=$why})
}
try{
 Check 'complete synthetic fixture' {} $true
 Check 'missing suite' {param($r,$c)$r.steps=@($r.steps|Select-Object -Skip 1)}
 Check 'duplicated suite' {param($r,$c)$r.steps[1].name=$r.steps[0].name}
 Check 'failed suite' {param($r,$c)$r.steps[0].result='FAIL';$r.steps[0].exitCode=37}
 Check 'nonzero disguised as PASS' {param($r,$c)$r.steps[0].exitCode=37}
 Check 'NOT RUN' {param($r,$c)$r.steps[0].result='NOT RUN';$r.steps[0].exitCode=$null}
 Check 'interrupted RUNNING' {param($r,$c)$r.steps[0].result='RUNNING';$r.steps[0].completedAtUtc=$null}
 Check 'unknown exit' {param($r,$c)$r.steps[0].exitCode=$null}
 Check 'missing command' {param($r,$c)$r.steps[0].command=@()}
 Check 'dirty uploaded changes' {param($r,$c)$r.source.workingTreeClean=$false}
 Check 'changed during test' {param($r,$c)$r.source.unchanged=$false}
 Check 'wrong source commit' {param($r,$c)$c.source.commit=('f'*40)}
 Check 'different release ref' {param($r,$c)$c.source.releaseRef='refs/heads/other'}
 Check 'ref moved' {param($r,$c)$r.source.refCommit=('f'*40)}
 Check 'wrong image digest' {param($r,$c)$c.images[0].imageId='sha256:'+('f'*64)}
 Check 'wrong image archive' {param($r,$c)$c.images[0].archiveSha256=('f'*64)}
 Check 'wrong KB' {param($r,$c)$c.source.knowledgeBaseSha256=('f'*64)}
 Check 'wrong environment version' {param($r,$c)$r.environment.postgres='PostgreSQL 16.0'}
 Check 'missing environment version' {param($r,$c)$r.environment.Remove('docker')}
 Check 'tampered evidence' {param($r,$c)Add-Content -LiteralPath (Join-Path $root 'command.log') -Value 'tampered'}
 Check 'missing evidence' {param($r,$c)$r.files[1].path='absent.log'}
 Check 'traversal' {param($r,$c)$r.files[1].path='../escape.log'}
 Check 'duplicate file' {param($r,$c)$r.files+=@($r.files[0])}
 Check 'unsealed source manifest' {param($r,$c)$r.source.manifestSha256=('f'*64)}
 Check 'failed top level' {param($r,$c)$r.result='FAIL'}
 Check 'reversed command timestamps' {param($r,$c)$r.steps[0].completedAtUtc='2026-10-04T00:00:00Z'}
 Check 'uncovered case despite zero exits' {param($r,$c)
  $p=Join-Path $root 'results/test-coverage.json'
  @{result='FAIL';backendClasses=1;browserCases=1;missingBackendClasses=@();uncovered=@('browser|fixture|disabled');failed=@()}|ConvertTo-Json|Set-Content -LiteralPath $p
  $r.files[2].sha256=Get-ReleaseEvidenceHash $p;$r.files[2].bytes=(Get-Item -LiteralPath $p).Length
 }
 Check 'unmanifested evidence' {param($r,$c)Set-Content -LiteralPath (Join-Path $root 'unlisted.txt') -Value 'fixture'}
 foreach($fault in @('open-finding','staff-unverified','mandatory-not-run','wrong-ui-source')){
  Check ("Arabic UI rejects $fault") {param($r,$c)
   $p=Join-Path $root 'results/arabic-accessibility.json';$ui=Get-Content -LiteralPath $p -Raw|ConvertFrom-Json -AsHashtable
   switch($fault){'open-finding'{$ui.openFindings=@('C111-fixture')};'staff-unverified'{$ui.staffDevicesVerified=$false};'mandatory-not-run'{$ui.notRunMandatory=@('actual staff screen')};'wrong-ui-source'{$ui.sourceManifestSha256=('f'*64)}}
   $ui|ConvertTo-Json|Set-Content -LiteralPath $p;$r.files[3].sha256=Get-ReleaseEvidenceHash $p;$r.files[3].bytes=(Get-Item -LiteralPath $p).Length
  }
 }
 foreach($assetFault in @('open-finding','incomplete','private-ui','old-tab','api-mismatch','not-run','wrong-source','review-only','missing-fields')){
  Check ("Asset release rejects $assetFault") {param($r,$c)
   $p=Join-Path $root 'results/asset-release.json';$a=Get-Content -LiteralPath $p -Raw|ConvertFrom-Json -AsHashtable
   switch($assetFault){'open-finding'{$a.openFindings=@('C112-fixture')};'incomplete'{$a.acceptanceComplete=$false};'private-ui'{$a.privateUiCleared=$false};'old-tab'{$a.oldTabRecovered=$false};'api-mismatch'{$a.apiMismatchRecovered=$false};'not-run'{$a.notRunMandatory=@('actual release pair')};'wrong-source'{$a.sourceManifestSha256=('f'*64)};'review-only'{$a.result='PASS_REVIEW_EXECUTION'};'missing-fields'{$a.Remove('openFindings')}}
   $a|ConvertTo-Json|Set-Content -LiteralPath $p;$r.files[4].sha256=Get-ReleaseEvidenceHash $p;$r.files[4].bytes=(Get-Item -LiteralPath $p).Length
  }
 }
 # Exercise the real JUnit coverage reader: a skipped baseline case needs a
 # successful supplemental execution, and browser skips never count as passes.
 $coverageRoot=Join-Path $root 'coverage-reader'
 New-Item -ItemType Directory -Path (Join-Path $coverageRoot 'raw'),(Join-Path $coverageRoot 'results') -Force|Out-Null
 @{discoveredClasses=@('ExampleTests')}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $coverageRoot 'results/backend-full-suite.json')
 $backendXml='<testsuite name="fixture.ExampleTests"><testcase classname="fixture.ExampleTests" name="one" /></testsuite>'
 $browserXml='<testsuites><testsuite name="browser"><testcase classname="browser" name="screen" /></testsuite></testsuites>'
 function Coverage-Case([string]$Name,[string]$Backend,[string]$Browser,[string]$Supplement,[bool]$Accept){
  Set-Content -LiteralPath (Join-Path $coverageRoot 'raw/TEST-baseline.xml') -Value $Backend
  Set-Content -LiteralPath (Join-Path $coverageRoot 'raw/browser-junit.xml') -Value $Browser
  $supplementPath=Join-Path $coverageRoot 'raw/TEST-supplement.xml'
  if($Supplement){Set-Content -LiteralPath $supplementPath -Value $Supplement}else{Remove-Item -LiteralPath $supplementPath -ErrorAction SilentlyContinue}
  $output=Join-Path $coverageRoot 'coverage.json'
  & (Join-Path $PSHOME ('pwsh'+$(if($IsWindows){'.exe'}))) -NoProfile -File (Join-Path $repo 'deployment/scripts/Measure-CompleteTestCoverage.ps1') -EvidenceRoot $coverageRoot -ResultPath $output *> (Join-Path $coverageRoot 'reader.log')
  $code=$LASTEXITCODE
  if(($code -eq 0) -ne $Accept){throw "Coverage reader unexpectedly accepted/rejected $Name"}
  $cases.Add(@{name=$Name;state='PASS';accepted=($code -eq 0);readerExitCode=$code})
 }
 Coverage-Case 'real coverage reader complete fixture' $backendXml $browserXml '' $true
 $skippedBackend=$backendXml.Replace('name="one" />','name="one"><skipped /></testcase>')
 Coverage-Case 'baseline skip uncovered' $skippedBackend $browserXml '' $false
 Coverage-Case 'baseline skip executed in supplement' $skippedBackend $browserXml $backendXml $true
 Coverage-Case 'browser skip rejected' $backendXml ($browserXml.Replace('name="screen" />','name="screen"><skipped /></testcase>')) '' $false
 Coverage-Case 'failed case not hidden by later pass' ($backendXml.Replace('name="one" />','name="one"><failure>fixture failure</failure></testcase>')) $browserXml $backendXml $false
 Coverage-Case 'missing discovered class' ($backendXml.Replace('ExampleTests','AnotherTests')) $browserXml '' $false
 Coverage-Case 'missing browser execution' $backendXml '<testsuites />' '' $false
 $result=@{state='PASS';fixtureOnly=$true;cases=@($cases.ToArray());count=$cases.Count;actualReleaseTests='NOT RUN';launchApproved=$false}
 if($ResultPath){$result|ConvertTo-Json -Depth 8|Set-Content -LiteralPath $ResultPath}
 Write-Output "PASS $($cases.Count) release evidence/real JUnit coverage validator cases."
}finally{
 $full=[IO.Path]::GetFullPath($root);$prefix=[IO.Path]::GetFullPath($env:TEMP).TrimEnd('\')+'\'
 if(-not $full.StartsWith($prefix,[StringComparison]::OrdinalIgnoreCase) -or [IO.Path]::GetFileName($full) -notmatch '^rowad-test-evidence-[a-f0-9]{32}$'){throw 'Unsafe fixture cleanup target.'}
 Remove-Item -LiteralPath $full -Recurse -Force
}
