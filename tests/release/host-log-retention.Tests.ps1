[CmdletBinding()]
param([Parameter(Mandatory)][string]$EvidenceRoot)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
if ($EvidenceRoot -notmatch '^C:\\RowadBuildCache\\disposable\\operations-167\\[a-f0-9]{32}$') { throw 'Wrong test root.' }
$fixtureRoot=Join-Path 'C:\RowadBuildCache\disposable\operations-167' ([guid]::NewGuid().ToString('N'))
New-RowadProtectedDirectory $fixtureRoot
Set-Content -LiteralPath (Join-Path $fixtureRoot 'ROWAD_OPERATIONS167_DISPOSABLE.marker') -Value 'ROWAD_OPERATIONS167_DISPOSABLE_V1'
$runs=Join-Path $fixtureRoot 'runs';New-RowadProtectedDirectory $runs
$cases=[Collections.Generic.List[string]]::new()
function Require($ok,$message){if(-not $ok){throw $message}}
function Case($name,[scriptblock]$body){& $body;$cases.Add($name);Write-Output "PASS $name"}
function RunFixture($days,$state='SUCCEEDED',$extra=$false) {
 $id=[guid]::NewGuid().ToString('N');$directory=Join-Path $runs "backup-$id";New-RowadProtectedDirectory $directory
 @{schemaVersion=1;operation='backup';runId=$id;state=$state;updatedAtUtc=[DateTimeOffset]::UtcNow.AddDays(-$days).ToString('o')} |
   ConvertTo-Json | Set-Content -LiteralPath (Join-Path $directory 'status.json') -Encoding utf8
 Set-Content -LiteralPath (Join-Path $directory 'events.jsonl') -Value '{"fixture":true}'
 if ($extra) {Set-Content -LiteralPath (Join-Path $directory 'recovery-manifest.json') -Value 'PRESERVE'}
 return $directory
}
Case 'empty run tree is safe' {Require ((Remove-RowadExpiredRunDiagnostics -Root $fixtureRoot) -eq 0) 'Empty tree failed'}
$old=RunFixture 31;$keep=RunFixture 2;$running=RunFixture 60 'RUNNING';$unknown=RunFixture 60 'UNKNOWN';$extra=RunFixture 60 'SUCCEEDED' $true
$fresh=RunFixture 0
Case 'age retention deletes only recognized finalized diagnostics' {
 Require ((Remove-RowadExpiredRunDiagnostics -Root $fixtureRoot) -eq 1) 'Wrong age retention count'
 Require (-not(Test-Path -LiteralPath $old)) 'Old diagnostic retained'
 foreach ($path in @($keep,$running,$unknown,$extra,$fresh)) {Require (Test-Path -LiteralPath $path) 'Active/unknown/evidence/fresh run deleted'}
}
$older=RunFixture 3
Case 'count retention preserves newest final run and fresh safety window' {
 Require ((Remove-RowadExpiredRunDiagnostics -Root $fixtureRoot -KeepCompleted 1) -eq 1) 'Count retention failed'
 Require (-not(Test-Path -LiteralPath $older)) 'Older eligible run retained'
 Require (Test-Path -LiteralPath $keep) 'Newest eligible run lost'
 Require (Test-Path -LiteralPath $fresh) 'Fresh run lost'
}
Case 'event rotation retains at most active file and two archives' {
 for($index=0;$index -lt 8;$index++) {
   Rotate-RowadRunEvents -Directory $keep -IncomingBytes 80 -LimitBytes 128
   $path=Join-Path $keep 'events.jsonl'
   [IO.File]::AppendAllText($path,('x'*80))
 }
 $logs=@(Get-ChildItem -LiteralPath $keep -Filter '*.jsonl')
 Require ($logs.Count -eq 3 -and @($logs|Where-Object Length -gt 128).Count -eq 0) 'Rotation is unbounded'
}
Case 'oversized single event is refused before append' {
 $rejected=$false;try{Rotate-RowadRunEvents -Directory $keep -IncomingBytes 8193}catch{$rejected=$true}
 Require $rejected 'Oversized event accepted'
}
Case 'arbitrary root cannot authorize diagnostic deletion' {
 $rejected=$false;try{Remove-RowadExpiredRunDiagnostics -Root (Join-Path $EvidenceRoot 'other')}catch{$rejected=$true}
 Require $rejected 'Arbitrary root accepted'
}
Case 'unknown run contents remain byte-identical' {
 Require ((Get-Content -LiteralPath (Join-Path $extra 'recovery-manifest.json') -Raw).Trim() -eq 'PRESERVE') 'Unknown evidence changed'
}
Case 'duplicate status keys preserve ambiguous diagnostics' {
 $ambiguous=RunFixture 60
 $path=Join-Path $ambiguous 'status.json';$body=Get-Content -LiteralPath $path -Raw
 $body=$body.Replace('"state": "SUCCEEDED"','"state": "RUNNING", "state": "SUCCEEDED"')
 Set-Content -LiteralPath $path -Value $body
 $null=Remove-RowadExpiredRunDiagnostics -Root $fixtureRoot
 Require (Test-Path -LiteralPath $ambiguous) 'Ambiguous status authorized deletion'
}
Case 'production service and maintenance helper logs have explicit bounds' {
 $compose=Get-Content -LiteralPath (Join-Path $repo 'deployment/compose.yaml') -Raw
 Require ([regex]::Matches($compose,'max-size: "10m", max-file: "3"').Count -eq 4) 'A production service lost its log bound'
 foreach($file in @('common.ps1','Invoke-MaintenanceTool.ps1','Backup-SnapshotHealth.ps1','Restore-Host.ps1','Restore-RuntimeStage.ps1')) {
   $path=Join-Path $repo ('deployment/scripts/'+$file);$tokens=$null;$errors=$null
   $null=[Management.Automation.Language.Parser]::ParseFile($path,[ref]$tokens,[ref]$errors)
   Require ($errors.Count -eq 0) "PowerShell parse failure $file"
   if($file -ne 'common.ps1') {
     $text=Get-Content -LiteralPath $path -Raw
     Require ($text.Contains('max-size=10m') -and $text.Contains('max-file=3')) "Helper log bound missing $file"
   }
 }
}
@{state='PASS';cases=$cases;fixtureRoot=$fixtureRoot;productionTouched=$false;rotationTestLimitBytes=128;productionEventLimitBytes=10485760;
 completedRunRetentionDays=30;eligibleCompletedCount=200;freshSafetyHours=24} | ConvertTo-Json -Depth 6 |
 Set-Content -LiteralPath (Join-Path $EvidenceRoot 'host-log-evidence.json') -Encoding utf8
