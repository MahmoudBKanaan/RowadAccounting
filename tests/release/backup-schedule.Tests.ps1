[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$scripts=Join-Path $repo 'deployment/scripts'
. (Join-Path $scripts 'common.ps1')
. (Join-Path $scripts 'Backup-SchedulePolicy.ps1')
$root=Join-Path 'C:\RowadBuildCache\disposable' ('backup-schedule-'+[guid]::NewGuid().ToString('N'))
New-RowadProtectedDirectory $root
$cases=[Collections.Generic.List[object]]::new()
function Require($ok,$message){if(-not $ok){throw $message}}
function Case($name,[scriptblock]$body){& $body;$cases.Add(@{name=$name;state='PASS'});Write-Output "PASS $name"}
function Status($cutoff){@{backupState='SUCCEEDED';lastSuccessfulVerificationLevel='SNAPSHOT_SANITY_CHECKED';lastSuccessfulSnapshotId=('a'*64);lastSuccessfulCutoffUtc=$cutoff}}
function Decision($now,$cutoff){Get-RowadDailyBackupDecision -Now ([DateTimeOffset]$now) -Status (Status $cutoff)}
Case 'registered monthly action uses the restore config while other tasks use backup config' {
 $tokens=$null;$parseErrors=$null
 $register=[Management.Automation.Language.Parser]::ParseFile((Join-Path $scripts 'Register-BackupSchedule.ps1'),[ref]$tokens,[ref]$parseErrors)
 Require ($parseErrors.Count -eq 0) 'Registration script does not parse'
 $action=$register.Find({param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'New-RowadAction'},$true)
 Invoke-Expression $action.Extent.Text
 function New-ScheduledTaskAction {param($Execute,$Argument,$WorkingDirectory) @{execute=$Execute;arguments=$Argument;directory=$WorkingDirectory}}
 $scriptRoot='C:\RowadApp\releases\synthetic\inventory\deployment\scripts'
 $configFull='C:\RowadData\config\backup-run.json';$drillConfigFull='C:\RowadData\config\restore-drill.json';$pwsh='pwsh.exe'
 $names=@('daily','weekly','monthly','disk','command');$daily=$logon=$weekly=$monthlyGate=$diskCheck=$commandCheck='fixture trigger'
 $definitionsNode=$register.Find({param($n) $n -is [Management.Automation.Language.AssignmentStatementAst] -and $n.Left.Extent.Text -eq '$definitions'},$true)
 Invoke-Expression $definitionsNode.Extent.Text
 Require ($definitions.Count -eq 5) 'Scheduled task set incomplete'
 foreach($definition in $definitions){
  $expected=if($definition.name -eq 'monthly'){$drillConfigFull}else{$configFull}
  Require ($definition.action.arguments.Contains('-ConfigPath "'+$expected+'"')) 'Task received the wrong operation configuration'
 }
 Require ($definitions[2].action.arguments.Contains('scheduled-restore-drill.ps1')) 'Monthly action targets wrong wrapper'
 $manualNode=$register.Find({param($n) $n -is [Management.Automation.Language.IfStatementAst] -and $n.Extent.Text.StartsWith('if ($ManualRestoreChecks)') -and $n.Extent.Text.Contains('$definitions = @(')},$true)
 if(-not $manualNode) { throw 'Manual restore schedule selection is absent' }
 $ManualRestoreChecks=$true
 Invoke-Expression $manualNode.Extent.Text
 Require ($definitions.Count -eq 4 -and @($definitions | Where-Object name -eq 'monthly').Count -eq 0) 'Manual restore mode retained an automatic restore task'
}
Case 'before 03 covered previous due point skips duplicate' {Require (-not (Decision '2026-10-07T23:59:00Z' '2026-10-07T00:00:00Z').needsBackup) 'Duplicate snapshot requested'}
Case 'before 03 missed previous due point catches up' {Require (Decision '2026-10-07T23:59:00Z' '2026-10-06T00:00:00Z').needsBackup 'Missed run skipped'}
Case 'exact 03 advances due point' {Require (Decision '2026-10-08T00:00:00Z' '2026-10-07T00:00:00Z').needsBackup '03 trigger skipped'}
Case '01 manual point cannot suppress 03 schedule' {Require (Decision '2026-10-08T01:00:00Z' '2026-10-07T22:00:00Z').needsBackup 'Calendar-date suppression remains'}
Case 'exact due cutoff covers schedule' {Require (-not (Decision '2026-10-08T01:00:00Z' '2026-10-08T00:00:00Z').needsBackup) 'Exact cutoff missed'}
Case 'later cutoff covers schedule' {Require (-not (Decision '2026-10-08T01:00:00Z' '2026-10-08T00:30:00Z').needsBackup) 'Later cutoff missed'}
Case 'Riyadh date boundary retains latest due' {$d=Decision '2026-10-08T22:00:00Z' '2026-10-07T00:00:00Z';Require ($d.needsBackup -and $d.dueAtUtc -eq '2026-10-08T00:00:00.0000000+00:00') 'Wrong timezone due point'}
foreach($cutoff in @('invalid','2026-10-09T00:00:00Z')){Case "invalid/future cutoff rejected $cutoff" {$rejected=$false;try{Decision '2026-10-08T01:00:00Z' $cutoff|Out-Null}catch{$rejected=$true};Require $rejected 'Invalid success accepted'}}
Case 'failed state retries despite last good point' {$s=Status '2026-10-08T00:00:00Z';$s.backupState='FAILED';Require (Get-RowadDailyBackupDecision -Now ([DateTimeOffset]'2026-10-08T01:00:00Z') -Status $s).needsBackup 'Failed run skipped'}
Case 'missing recovery point requires snapshot' {Require (Get-RowadDailyBackupDecision -Status @{}).needsBackup 'Missing point skipped'}
Case 'unqualified point requires snapshot' {$s=Status '2026-10-08T00:00:00Z';$s.lastSuccessfulVerificationLevel='PREFLIGHT';Require (Get-RowadDailyBackupDecision -Now ([DateTimeOffset]'2026-10-08T01:00:00Z') -Status $s).needsBackup 'Unqualified point accepted'}
Case 'actual protected common logger persists only allowlisted failure code' {
 $loggerRoot=Join-Path 'C:\RowadBuildCache\disposable\19-04-script-test' ([guid]::NewGuid().ToString('N'))
 New-RowadProtectedDirectory $loggerRoot
 [IO.File]::WriteAllText((Join-Path $loggerRoot 'ROWAD_DISPOSABLE_SCRIPT_TEST.marker'),'ROWAD_DISPOSABLE_SCRIPT_TEST_V1')
 $actualRun=Start-RowadScriptRun -Operation scheduled-backup -Root $loggerRoot -DisposableTest
 Write-RowadRunState -Run $actualRun -State FAILED -Step scheduled-backup-failed -ExitCode 1 -FailureCode DOCKER_UNAVAILABLE
 $record=Get-Content -LiteralPath $actualRun.StatusPath -Raw|ConvertFrom-Json
 Require ($record.failureCode -eq 'DOCKER_UNAVAILABLE' -and $record.state -eq 'FAILED') 'Actual logger lost sanitized failure reason'
 $hash=(Get-FileHash -LiteralPath $actualRun.StatusPath).Hash
 $rejected=$false;try{Write-RowadRunState -Run $actualRun -State FAILED -Step failed -FailureCode 'password=synthetic-private'}catch{$rejected=$true}
 Require ($rejected -and (Get-FileHash -LiteralPath $actualRun.StatusPath).Hash -eq $hash) 'Unsafe failure detail reached protected status'
}

# Execute an unchanged wrapper in real child PowerShell processes. Dependencies
# are isolated fixture adapters; no production status, Docker or repository used.
Copy-Item -LiteralPath (Join-Path $scripts 'scheduled-backup.ps1') -Destination $root
Copy-Item -LiteralPath (Join-Path $scripts 'Backup-SchedulePolicy.ps1') -Destination $root
$common=@'
function Save($name,$value){$value|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $env:ROWAD_SCHEDULE_TEST_ROOT $name) -Encoding utf8}
function Start-RowadScriptRun {param($Operation) return @{RunDirectory=$env:ROWAD_SCHEDULE_TEST_ROOT;Completed=$false}}
function Write-RowadAtomicJson {param($Path,$Value) $Value|ConvertTo-Json -Depth 8|Set-Content -LiteralPath $Path -Encoding utf8}
function Write-RowadRunState {param($Run,$State,$Step,$ExitCode,$FailureCode) Save 'state.json' @{state=$State;step=$Step;exitCode=$ExitCode;failureCode=$FailureCode};if($State -eq 'SUCCEEDED'){$Run.Completed=$true}}
function Assert-RowadLastExit {param($Run,$Step,$ExitCode) if($ExitCode -ne 0){throw "$Step exit $ExitCode"}}
function docker {$script:probes++;Save 'probes.json' @{count=$script:probes};$global:LASTEXITCODE=if($script:probes -ge [int]$env:ROWAD_SCHEDULE_TEST_READY){0}else{1}}
function Start-Sleep {param($Seconds) $script:sleeps++;Save 'sleeps.json' @{count=$script:sleeps;seconds=$Seconds}}
$script:probes=0;$script:sleeps=0
'@
$preflight=@'
function Read-RowadBackupStatus {param($Root)
 $cutoff=if($env:ROWAD_SCHEDULE_TEST_FRESH -eq '1'){[DateTimeOffset]::UtcNow.AddSeconds(-1)}else{[DateTimeOffset]::UtcNow.AddDays(-2)}
 $published=(Test-Path -LiteralPath (Join-Path $env:ROWAD_SCHEDULE_TEST_ROOT 'backup.json')) -and $env:ROWAD_SCHEDULE_TEST_NO_PUBLISH -ne '1'
 return @{backupState='SUCCEEDED';lastSuccessfulVerificationLevel='SNAPSHOT_SANITY_CHECKED';lastSuccessfulSnapshotId=$(if($published){'b'*64}else{'a'*64});lastSuccessfulCutoffUtc=$cutoff.ToString('o')}
}
'@
$backup=@'
param([switch]$SnapshotOnce,[string]$ConfigPath)
@{snapshotOnce=[bool]$SnapshotOnce;config=$ConfigPath}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $env:ROWAD_SCHEDULE_TEST_ROOT 'backup.json')
exit ([int]$env:ROWAD_SCHEDULE_TEST_BACKUP_EXIT)
'@
$retention=@'
param([string]$ConfigPath)
@{config=$ConfigPath}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $env:ROWAD_SCHEDULE_TEST_ROOT 'retention.json')
exit ([int]$env:ROWAD_SCHEDULE_TEST_RETENTION_EXIT)
'@
foreach($entry in @{ 'common.ps1'=$common;'Backup-Preflight.ps1'=$preflight;'backup.ps1'=$backup;'retention.ps1'=$retention}.GetEnumerator()){[IO.File]::WriteAllText((Join-Path $root $entry.Key),$entry.Value,[Text.UTF8Encoding]::new($false))}
$definitions=@(
 @{name='due snapshot then retention';ready=1;fresh=0;backupExit=0;retentionExit=0;exit=0;backup=$true;retention=$true;probes=1;sleeps=0},
 @{name='qualified latest point skips snapshot and retention';ready=1;fresh=1;backupExit=0;retentionExit=0;exit=0;backup=$false;retention=$false;probes=1;sleeps=0},
 @{name='unavailable Docker persists failed status';ready=999;fresh=0;backupExit=0;retentionExit=0;exit=1;backup=$false;retention=$false;probes=61;sleeps=60},
 @{name='delayed Docker recovers within window';ready=3;fresh=0;backupExit=0;retentionExit=0;exit=0;backup=$true;retention=$true;probes=3;sleeps=2},
 @{name='snapshot nonzero prevents retention and success';ready=1;fresh=0;backupExit=7;retentionExit=0;exit=1;backup=$true;retention=$false;probes=1;sleeps=0},
 @{name='retention nonzero fails cycle';ready=1;fresh=0;backupExit=0;retentionExit=9;exit=1;backup=$true;retention=$true;probes=1;sleeps=0},
 @{name='zero backup exit without new published point refuses retention';ready=1;fresh=0;backupExit=0;retentionExit=0;exit=1;backup=$true;retention=$false;probes=1;sleeps=0;noPublish=$true}
)
$keys=@('ROOT','READY','FRESH','BACKUP_EXIT','RETENTION_EXIT','NO_PUBLISH');$saved=@{}
foreach($key in $keys){$saved[$key]=[Environment]::GetEnvironmentVariable('ROWAD_SCHEDULE_TEST_'+$key)}
try{
 foreach($def in $definitions){Case ('wrapper '+$def.name) {
  $caseRoot=Join-Path $root ([guid]::NewGuid().ToString('N'));New-RowadProtectedDirectory $caseRoot
  $env:ROWAD_SCHEDULE_TEST_ROOT=$caseRoot;$env:ROWAD_SCHEDULE_TEST_READY=[string]$def.ready;$env:ROWAD_SCHEDULE_TEST_FRESH=[string]$def.fresh
  $env:ROWAD_SCHEDULE_TEST_BACKUP_EXIT=[string]$def.backupExit;$env:ROWAD_SCHEDULE_TEST_RETENTION_EXIT=[string]$def.retentionExit
  $env:ROWAD_SCHEDULE_TEST_NO_PUBLISH=if($def.ContainsKey('noPublish')){'1'}else{'0'}
  & (Join-Path $PSHOME 'pwsh.exe') -NoProfile -NonInteractive -File (Join-Path $root 'scheduled-backup.ps1') -ConfigPath (Join-Path $caseRoot 'fixture-config.json') *> (Join-Path $caseRoot 'output.log')
  Require ($LASTEXITCODE -eq $def.exit) 'Wrong wrapper exit'
  $state=Get-Content -LiteralPath (Join-Path $caseRoot 'state.json') -Raw|ConvertFrom-Json
  Require ($state.state -eq $(if($def.exit -eq 0){'SUCCEEDED'}else{'FAILED'})) 'Wrong durable wrapper status'
  if($def.exit -ne 0){$expectedCode=if($def.ready -eq 999){'DOCKER_UNAVAILABLE'}elseif($def.backupExit){'BACKUP_FAILED'}elseif($def.retentionExit){'RETENTION_FAILED'}else{'NEW_POINT_NOT_VERIFIED'};Require ($state.failureCode -eq $expectedCode) 'Missing or wrong sanitized failure reason'}
  Require ((Test-Path -LiteralPath (Join-Path $caseRoot 'backup.json')) -eq $def.backup) 'Unexpected snapshot invocation'
  Require ((Test-Path -LiteralPath (Join-Path $caseRoot 'retention.json')) -eq $def.retention) 'Unexpected retention invocation'
  if($def.backup){Require (Get-Content -LiteralPath (Join-Path $caseRoot 'backup.json') -Raw|ConvertFrom-Json).snapshotOnce 'SnapshotOnce absent'}
  $probes=Get-Content -LiteralPath (Join-Path $caseRoot 'probes.json') -Raw|ConvertFrom-Json
  Require ($probes.count -eq $def.probes) 'Wrong Docker probe count'
  if($def.sleeps){$sleeps=Get-Content -LiteralPath (Join-Path $caseRoot 'sleeps.json') -Raw|ConvertFrom-Json;Require ($sleeps.count -eq $def.sleeps -and $sleeps.seconds -eq 30) 'Wrong retry delay'}
  else{Require (-not (Test-Path -LiteralPath (Join-Path $caseRoot 'sleeps.json'))) 'Unexpected retry delay'}
  Require (Test-Path -LiteralPath (Join-Path $caseRoot 'schedule-decision.json')) 'No durable due decision'
 }}
}finally{foreach($key in $keys){[Environment]::SetEnvironmentVariable('ROWAD_SCHEDULE_TEST_'+$key,$saved[$key])}}
$wrapperHash=(Get-FileHash -LiteralPath (Join-Path $scripts 'scheduled-backup.ps1')).Hash.ToLowerInvariant()
Require ($wrapperHash -eq (Get-FileHash -LiteralPath (Join-Path $root 'scheduled-backup.ps1')).Hash.ToLowerInvariant()) 'Wrapper changed during fixture execution'
$record=@{schemaVersion=1;instruction=149;state='PASS';cases=@($cases);fixtureRoot=$root;scope='REAL_POWERSHELL_WRAPPER_WITH_ISOLATED_DEPENDENCY_ADAPTERS_AND_FIXED_TIME_POLICY';sourceWrapperSha256=$wrapperHash;sourcePolicySha256=(Get-FileHash -LiteralPath (Join-Path $scripts 'Backup-SchedulePolicy.ps1')).Hash.ToLowerInvariant();productionTouched=$false;realDockerFailureTested=$false;realScheduledBackupTested=$false;lockedSessionTested=$false;postRebootTested=$false}
if($ResultPath){$record|ConvertTo-Json -Depth 8|Set-Content -LiteralPath $ResultPath -Encoding utf8}
Write-Output "PASS $($cases.Count) schedule policy/wrapper checks; isolated adapters, no production backup."
