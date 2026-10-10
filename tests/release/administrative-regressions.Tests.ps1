[CmdletBinding()]
param([Parameter(Mandatory)][string]$ResultPath,[string]$ResumeEvidenceRoot)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$catalogPath=Join-Path $PSScriptRoot 'administrative-regressions.json'
$catalog=Get-Content -LiteralPath $catalogPath -Raw|ConvertFrom-Json -AsHashtable
if($catalog.schemaVersion -ne 1 -or $catalog.mandatory.Count -ne 5){throw 'Unexpected mandatory regression catalog.'}
$base='C:\RowadBuildCache\disposable\administrative-regressions'
foreach($path in @('C:\RowadBuildCache','C:\RowadBuildCache\disposable',$base)){
 if((Test-Path -LiteralPath $path) -and ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked fixture parent.'}
}
if($ResumeEvidenceRoot){
 $root=[IO.Path]::GetFullPath($ResumeEvidenceRoot)
 if($root -notmatch '^C:\\RowadBuildCache\\disposable\\administrative-regressions\\[a-f0-9]{32}$' -or ((Get-Item -LiteralPath $root -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Unowned resume evidence destination.'}
 $runId=[IO.Path]::GetFileName($root)
 if((Get-Content -LiteralPath (Join-Path $root 'ROWAD_ADMINISTRATIVE_REGRESSIONS.marker') -Raw).Trim() -ne $runId -or (Test-Path -LiteralPath (Join-Path $root 'result.json'))){throw 'Resume requires an owned incomplete aggregate.'}
}else{
 $runId=[guid]::NewGuid().ToString('N');$root=Join-Path $base $runId
 if(Test-Path -LiteralPath $root){throw 'Aggregate evidence destination must be fresh.'}
 New-Item -ItemType Directory -Path $root -Force|Out-Null
 Set-Content -LiteralPath (Join-Path $root 'ROWAD_ADMINISTRATIVE_REGRESSIONS.marker') -Value $runId
}
function Sha([string]$path){(Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()}
$suites=[Collections.Generic.List[object]]::new();$failures=[Collections.Generic.List[object]]::new()
$tests=0;$failed=0;$errors=0;$skipped=0
# Sequential physical clusters: every child guards the same loopback test port,
# verifies its own marker/physical data directory and stops only its owned server.
# Continue independent suites after failures, preserving nonzero final qualification.
foreach($entry in $catalog.mandatory){
 if($entry.runner -notmatch '^[a-z-]+\.Tests\.ps1$'){throw 'Unbounded regression runner.'}
 $runner=Join-Path $PSScriptRoot $entry.runner;$output=Join-Path $root ($entry.id+'.json');$log=Join-Path $root ($entry.id+'.log')
 if($ResumeEvidenceRoot){
  if(-not(Test-Path -LiteralPath $output -PathType Leaf)){throw 'Resume cannot omit a mandatory execution record.'}
  $completed=Get-Content -LiteralPath $output -Raw|ConvertFrom-Json -AsHashtable
  $test=Join-Path $repo "backend/src/test/java/com/rowad/identity/$($entry.productionTestClass).java"
  if($completed.runnerSha256 -ne (Sha $runner) -or $completed.testSha256 -ne (Sha $test)){throw 'Completed child runner/test no longer matches resume evidence.'}
  $hashes=Get-Content -LiteralPath (Join-Path $completed.fixtureRoot 'production-source-before.json') -Raw|ConvertFrom-Json -AsHashtable
  foreach($p in $hashes.Keys){if((Sha (Join-Path $repo $p)) -ne $hashes[$p]){throw 'Source changed since completed child execution.'}}
  $code=[int]$completed.mavenExitCode
  Write-Output "Resuming $($entry.id) aggregation from complete, unchanged child evidence."
 }else{
  Write-Output "Running $($entry.id): $($entry.expectedTests) mandatory current-behavior regressions."
  & (Join-Path $PSHOME 'pwsh.exe') -NoProfile -NonInteractive -File $runner -ResultPath $output *> $log
  $code=$LASTEXITCODE
 }
 if(-not(Test-Path -LiteralPath $output -PathType Leaf)){
  $failures.Add(@{suite=$entry.id;kind='NO_EXECUTION_RECORD';exitCode=$code;log=$log});continue
 }
 $r=Get-Content -LiteralPath $output -Raw|ConvertFrom-Json -AsHashtable
 if($r.tests -ne $entry.expectedTests -or $r.instruction -ne $entry.expectedInstruction -or -not $r.databaseStopped -or -not $r.freshCluster -or $r.productionTouched -or -not $r.productionSourcesUnchanged){throw "Unqualified or wrong child evidence: $($entry.id)"}
 $tests += [int]$r.tests;$failed += [int]$r.failures;$errors += [int]$r.errors;$skipped += [int]$r.skipped
 if($r.failures -gt 0 -or $r.errors -gt 0 -or $r.skipped -gt 0 -or $code -ne 0){$failures.Add(@{suite=$entry.id;kind='MANDATORY_REGRESSION_FAILURE';failed=$r.failures;errors=$r.errors;skipped=$r.skipped;exitCode=$code})}
 $suites.Add(@{id=$entry.id;runner=$entry.runner;runnerSha256=Sha $runner;exitCode=$code;resultPath=$output;resultSha256=Sha $output;tests=$r.tests;passed=([int]$r.tests-[int]$r.failures-[int]$r.errors-[int]$r.skipped);failed=$r.failures;errors=$r.errors;skipped=$r.skipped;fixtureRoot=$r.fixtureRoot;reports=$r.reports;testSha256=$r.testSha256;sourceHashesPath=Join-Path $r.fixtureRoot 'production-source-before.json';sourceHashesSha256=$r.productionSourceBeforeSha256;productionFileCount=$r.productionFileCount})
 Write-Output "$($entry.id): $($r.tests-$r.failures-$r.errors-$r.skipped) PASS, $($r.failures) FAIL, $($r.errors) ERROR, $($r.skipped) SKIPPED."
}
$hostPath=Join-Path $root 'host-contract.json';$hostRunner=Join-Path $PSScriptRoot $catalog.hostContractRunner
if($ResumeEvidenceRoot){
 $hostEvidence=Get-Content -LiteralPath $hostPath -Raw|ConvertFrom-Json -AsHashtable
 if($hostEvidence.sourceHashes.worker -ne (Sha (Join-Path $repo 'deployment/scripts/Process-BackupCommand.ps1')) -or $hostEvidence.sourceHashes.tool -ne (Sha (Join-Path $repo 'deployment/scripts/Invoke-MaintenanceTool.ps1'))){throw 'Completed host contract source changed.'}
 $hostExit=$(if($hostEvidence.state -eq 'PASS'){0}else{1})
}else{
 & (Join-Path $PSHOME 'pwsh.exe') -NoProfile -NonInteractive -File $hostRunner -ResultPath $hostPath *> (Join-Path $root 'host-contract.log')
 $hostExit=$LASTEXITCODE;$hostEvidence=$null
 if(Test-Path -LiteralPath $hostPath){$hostEvidence=Get-Content -LiteralPath $hostPath -Raw|ConvertFrom-Json -AsHashtable}
}
if($hostExit -ne 0 -or -not $hostEvidence -or $hostEvidence.state -ne 'PASS' -or $hostEvidence.cases.Count -ne $catalog.expectedHostContractChecks){$failures.Add(@{suite='host-contract';kind='FAILED_OR_INCOMPLETE';exitCode=$hostExit})}
$node='C:\RowadBuildTools\node-v24.19.0\node-v24.19.0-win-x64\node.exe'
$clientLog=Join-Path $root 'client.log'
Push-Location (Join-Path $repo 'frontend')
try{& $node --experimental-strip-types --test --test-reporter=tap @($catalog.clientTests) *> $clientLog;$clientExit=$LASTEXITCODE}finally{Pop-Location}
$clientText=Get-Content -LiteralPath $clientLog -Raw
if($clientExit -ne 0 -or $clientText -notmatch "# tests $($catalog.expectedClientTests)\r?\n" -or $clientText -notmatch '# fail 0' -or $clientText -notmatch '# skipped 0'){$failures.Add(@{suite='client';kind='FAILED_OR_INCOMPLETE';exitCode=$clientExit})}
$expected=($catalog.mandatory|Measure-Object -Property expectedTests -Sum).Sum
if($tests -ne $expected -or $suites.Count -ne 5){$failures.Add(@{suite='aggregate';kind='INCOMPLETE_EXECUTION';expected=$expected;actual=$tests})}
$passed=$tests-$failed-$errors-$skipped
$result=[ordered]@{instruction=24;state=$(if($failures.Count){'FAILED_MANDATORY_REGRESSIONS'}else{'PASS_TARGETED_ADMINISTRATIVE_REGRESSIONS'});checkedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');runId=$runId;fixtureRoot=$root;catalogSha256=Sha $catalogPath;runnerSha256=Sha $PSCommandPath;resumedCompletedEvidence=[bool]$ResumeEvidenceRoot;mandatoryDatabaseApiTests=$tests;passed=$passed;failed=$failed;errors=$errors;skipped=$skipped;suites=@($suites);qualificationFailures=@($failures);hostContractResultPath=$hostPath;hostContractResultSha256=$(if($hostEvidence){Sha $hostPath}else{$null});hostContractChecks=$(if($hostEvidence){$hostEvidence.cases.Count}else{0});hostContractExitCode=$hostExit;clientTests=$catalog.expectedClientTests;clientExitCode=$clientExit;clientLogSha256=Sha $clientLog;excludedHypotheticalRequirements=$catalog.excludedHypotheticalRequirements;knownFailuresRemainFailing=$true;applicationSchemaChanged=$false;productionTouched=$false;installedAcceptance='NOT RUN';productionProvisioning='NOT RUN';installedHostWorker='NOT RUN';launch='NOT APPROVED'}
$text=$result|ConvertTo-Json -Depth 22
$text|Set-Content -LiteralPath (Join-Path $root 'result.json')
$text|Set-Content -LiteralPath $ResultPath
Write-Output "Aggregate: $passed PASS, $failed FAIL, $errors ERROR, $skipped SKIPPED across $tests mandatory database/API cases. Host checks $($result.hostContractChecks); client cases $($result.clientTests)."
Write-Output "Retained aggregate evidence: $root"
if($failures.Count){exit 1}
