[CmdletBinding()]
param([Parameter(Mandatory)][string]$FixtureRoot,[Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{32}$')][string]$RunId,[Parameter(Mandatory)][string]$Database)
$ErrorActionPreference='Stop';$PSNativeCommandUseErrorActionPreference=$false
if(-not $IsWindows -or $PSVersionTable.PSVersion.Major -lt 7){throw 'Windows PowerShell 7 required.'}
$root=[IO.Path]::GetFullPath($FixtureRoot)
if($root -cne (Join-Path 'C:\RowadBuildCache\disposable\number-allocation-recovery' $RunId) -or
 (Get-Content -LiteralPath (Join-Path $root 'ROWAD_FRESH_MIGRATION.marker') -Raw).Trim() -cne $RunId -or
 $Database -cne ('rowad_numbers_'+$RunId.Substring(0,8)+'_restored')){throw 'Exact owned fixture and restored database required.'}
$walk=$root;while($walk){if((Get-Item -LiteralPath $walk).Attributes -band [IO.FileAttributes]::ReparsePoint){throw 'Linked fixture refused.'};$walk=[IO.Path]::GetDirectoryName($walk)}
$pg=Join-Path $root 'tools/postgres/pgsql/bin/psql.exe'
function NativeSql([string]$Sql,[string]$Name=$Database){
 if($Name -notin @($Database,'rowad_test_0205')){throw 'Foreign database refused.'}
 $rows=@(& $pg -X -q -A -t -v ON_ERROR_STOP=1 -F '|' -h 127.0.0.1 -p 55435 -U rowad_migrator -d $Name -c $Sql)
 if($LASTEXITCODE -ne 0){throw "Native PostgreSQL query failed: exit $LASTEXITCODE"};return $rows
}
$cluster=[IO.Path]::GetFullPath(@(NativeSql 'SHOW data_directory;' 'rowad_test_0205')[0])
if($cluster -cne (Join-Path $root 'cluster') -or (Get-Content -LiteralPath (Join-Path $cluster 'ROWAD_TEST_ONLY.marker') -Raw).Trim() -cne 'ROWAD_DISPOSABLE_TEST_CLUSTER_0205'){throw 'Physical server is not this marked cluster.'}
. (Join-Path $root 'source/deployment/scripts/Restore-NumberSequences.ps1')
# Transport adapter only: the unchanged production state/decision functions execute
# their own SQL against real native PostgreSQL, with no Docker or live container.
function Invoke-RowadRestoreSql([string]$ContainerId,[string]$DatabaseName,[string]$Sql){
 if($ContainerId -cne '393939393939' -or $DatabaseName -cne $Database){throw 'Foreign sequence target refused.'};NativeSql $Sql
}
$before=Get-RowadNumberState '393939393939' $Database
$controls=[Collections.Generic.List[object]]::new();$rowFallback=[ordered]@{}
foreach($kind in $script:RowadNumberKinds.Keys){
 $spec=$script:RowadNumberKinds[$kind];$seq=$spec.sequence;$first=[long]$spec.first
 if([long]$before[$kind].sequenceAllocatedHighWater -le [long]$before[$kind].rowHighWater){throw 'Expected genuine allocated gap above retained rows.'}
 try{
  [void](NativeSql "SELECT setval('$seq',$first,false)")
  $observed=Get-RowadNumberState '393939393939' $Database
  if([long]$observed[$kind].sequenceAllocatedHighWater -ne $first-1 -or [long]$observed[$kind].effectiveHighWater -ne [long]$before[$kind].rowHighWater){throw 'Retained-row high-water fallback failed.'}
  $rowFallback[$kind]=$observed[$kind]
 }finally{[void](NativeSql "SELECT setval('$seq',$($before[$kind].sequenceAllocatedHighWater),true)")}
 try{
  [void](NativeSql "ALTER SEQUENCE $seq CYCLE")
  $rejected=$false;try{[void](Get-RowadNumberState '393939393939' $Database)}catch{if($_.Exception.Message -notlike '*Sequence contract differs*'){throw};$rejected=$true}
  if(-not $rejected){throw 'CYCLE contract was accepted.'};$controls.Add(@{kind=$kind;control='cycle';result='REJECTED'})
 }finally{[void](NativeSql "ALTER SEQUENCE $seq NO CYCLE")}
 $acl=@(NativeSql "SELECT has_sequence_privilege('rowad_runtime','$seq','USAGE'),has_sequence_privilege('rowad_runtime','$seq','UPDATE')")[0]
 if($acl -cne 't|f'){throw 'Runtime allocation/reset privilege boundary differs.'}
}
$cutoff='2026-10-05T00:00:00.0000000+00:00';$snapshot='39'*32
$decision=@{schemaVersion=1;snapshotId=$snapshot;cutoffUtc=$cutoff;mode='MANUAL_RESERVATION';approvedBy='Disposable qualification owner';rationale='Synthetic isolated reservation test; no production authority granted.';unrecoverableWindowEndUtc=$cutoff;reservedHighWater=@{};knownExternalHighWater=@{};evidenceReferences=@{}}
foreach($kind in $script:RowadNumberKinds.Keys){$decision.reservedHighWater[$kind]=[long]$before[$kind].effectiveHighWater}
Assert-RowadRestoreDecision $decision $snapshot $cutoff
foreach($control in @('snapshot','cutoff','schema','mode','approver','window','reservation-missing','reservation-range','reservation-string','complete-evidence-missing')){
 $bad=$decision|ConvertTo-Json -Depth 12|ConvertFrom-Json -AsHashtable -DateKind String
 switch($control){
  'snapshot'{$bad.snapshotId='00'*32}
  'cutoff'{$bad.cutoffUtc='2026-10-04T00:00:00+00:00'}
  'schema'{$bad.schemaVersion=2}
  'mode'{$bad.mode='UNREVIEWED'}
  'approver'{$bad.approvedBy=''}
  'window'{$bad.unrecoverableWindowEndUtc='2026-10-04T00:00:00+00:00'}
  'reservation-missing'{$bad.reservedHighWater.Remove('task')}
  'reservation-range'{$bad.reservedHighWater.order=100000000L}
  'reservation-string'{$bad.reservedHighWater.receipt='9'}
  'complete-evidence-missing'{$bad.mode='COMPLETE_EVIDENCE'}
 }
 $rejected=$false;try{Assert-RowadRestoreDecision $bad $snapshot $cutoff}catch{$rejected=$true}
 if(-not $rejected){throw "Invalid allocation decision accepted: $control"};$controls.Add(@{control=$control;result='REJECTED'})
}
$after=Get-RowadNumberState '393939393939' $Database
if(($before|ConvertTo-Json -Depth 8 -Compress) -cne ($after|ConvertTo-Json -Depth 8 -Compress)){throw 'Probe failed to preserve original restored sequence state.'}
@{instruction=39;result='PASS';transport='owned native PostgreSQL adapter';productionFunctionsUnmodified=$true;hostRestoreRun=$false;before=$before;rowFallback=$rowFallback;controls=@($controls.ToArray());after=$after;syntheticDecision=$decision;productionTouched=$false}|ConvertTo-Json -Depth 15|Set-Content -LiteralPath (Join-Path $root 'number-sequence-state-probe.json')
Write-Output 'PASS production sequence state and allocation decision functions on isolated native PostgreSQL'
