[CmdletBinding()]
param([string]$ResultPath,[string]$MaintenanceImage='rowad/maintenance:18-07-local',
 [string]$ResticExecutable='C:\RowadOperatorTools\restic\0.19.1\restic.exe')
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
. (Join-Path $repo 'deployment/scripts/Retention-Safety.ps1')
$root=Join-Path 'C:\RowadBuildCache\disposable' ('retention-safety-'+[guid]::NewGuid().ToString('N'))
New-RowadProtectedDirectory $root
$cases=[Collections.Generic.List[object]]::new()
function Require($ok,$message){if(-not $ok){throw $message}}
function Case($name,[scriptblock]$body){& $body;$cases.Add(@{name=$name;state='PASS'});Write-Output "PASS $name"}
function Reject([scriptblock]$body){$rejected=$false;try{& $body|Out-Null}catch{$rejected=$true};Require $rejected 'Unsafe retention was accepted'}
function Write-RowadRunState {param($Run,$State,$Step) $script:events.Add($Step)}
$first='a'*64;$second='b'*64;$latest='c'*64
$status=@{backupState='SUCCEEDED';lastSuccessfulVerificationLevel='SNAPSHOT_SANITY_CHECKED';lastSuccessfulSnapshotId=$latest}
function Reset {
 $script:inventory=@(@{id=$first;time='2026-10-05T00:00:00Z'},@{id=$second;time='2026-10-06T00:00:00Z'},@{id=$latest;time='2026-10-07T00:00:00Z'})
 $script:preview=@(@{keep=@($script:inventory[1],$script:inventory[2]);remove=@($script:inventory[0])})
 $script:calls=[Collections.Generic.List[string]]::new();$script:events=[Collections.Generic.List[string]]::new()
 $script:fail='';$script:dropSecond=$false;$script:checkCount=0
}
$adapter={param($operation)
 $script:calls.Add($operation);if($operation -eq 'Check'){$script:checkCount++}
 if($script:fail -eq $operation -or ($script:fail -eq 'PostCheck' -and $operation -eq 'Check' -and $script:checkCount -eq 2)){throw 'Injected tool nonzero exit'}
 switch($operation){
  'ProductionSnapshots' {ConvertTo-Json -InputObject @($script:inventory) -Depth 8}
  'RetentionPreview' {ConvertTo-Json -InputObject @($script:preview) -Depth 8}
  'RetentionApply' {$script:inventory=@($script:inventory|Where-Object {$_['id'] -ne $first -and (-not $script:dropSecond -or $_['id'] -ne $second)})}
 }
}
foreach($state in @('NEVER','RUNNING','FAILED')){Case "no repository work for $state backup" {Reset;$s=$status.Clone();$s.backupState=$state;Reject {Invoke-RowadRetentionCycle -Status $s -InvokeTool $adapter -Run @{}};Require ($script:calls.Count -eq 0) 'Tool invoked without verified new point'}}
Case 'unqualified backup blocks repository operations' {Reset;$s=$status.Clone();$s.lastSuccessfulVerificationLevel='PREFLIGHT';Reject {Invoke-RowadRetentionCycle -Status $s -InvokeTool $adapter -Run @{}};Require ($script:calls.Count -eq 0) 'Unqualified point reached repository'}
Case 'already retained point is non-destructive no-op' {Reset;$r=Invoke-RowadRetentionCycle -Status $status -LastRetention @{state='SUCCEEDED';snapshotId=$latest} -InvokeTool $adapter -Run @{};Require ($r.alreadyRetained -and $script:calls.Count -eq 0) 'Repeated point changed repository'}
Case 'unverified newer snapshot blocks retention' {Reset;$s=$status.Clone();$s.lastSuccessfulSnapshotId=$second;Reject {Invoke-RowadRetentionCycle -Status $s -InvokeTool $adapter -Run @{}};Require (($script:calls -join ',') -eq 'ProductionSnapshots') 'Stale point allowed deletion'}
Case 'preview cannot delete second latest' {Reset;$script:preview=@(@{keep=@($script:inventory[2]);remove=@($script:inventory[0],$script:inventory[1])});Reject {Invoke-RowadRetentionCycle -Status $status -InvokeTool $adapter -Run @{}};Require ('RetentionApply' -notin $script:calls -and 'Prune' -notin $script:calls) 'Unsafe plan applied'}
Case 'incomplete preview cannot reach apply' {Reset;$script:preview=@(@{keep=@($script:inventory[2]);remove=@($script:inventory[0])});Reject {Invoke-RowadRetentionCycle -Status $status -InvokeTool $adapter -Run @{}};Require ('RetentionApply' -notin $script:calls) 'Incomplete preview applied'}
foreach($failure in @('Check','RetentionPreview','RetentionApply','Prune','PostCheck')){Case "failure in $failure propagates and preserves protected set" {
 Reset;$script:fail=$failure;Reject {Invoke-RowadRetentionCycle -Status $status -InvokeTool $adapter -Run @{}}
 Assert-RowadRetentionPreserved -Snapshots $script:inventory -ProtectedIds @($second,$latest)
 if($failure -in @('Check','RetentionPreview','RetentionApply')){Require ('Prune' -notin $script:calls) 'Prune ran after earlier failure'}
}}
Case 'loss of second latest after forget prevents prune' {Reset;$script:dropSecond=$true;Reject {Invoke-RowadRetentionCycle -Status $status -InvokeTool $adapter -Run @{}};Require ('Prune' -notin $script:calls) 'Prune followed invalid inventory'}
Case 'success verifies both protected points before and after prune' {Reset;$r=Invoke-RowadRetentionCycle -Status $status -InvokeTool $adapter -Run @{};Require (($script:calls -join ',') -eq 'ProductionSnapshots,Check,RetentionPreview,RetentionApply,ProductionSnapshots,Prune,Check,ProductionSnapshots') 'Wrong failure boundary order';Require ($r.keepLast -eq 2 -and $r.keepDaily -eq 14 -and $r.keepWeekly -eq 8 -and $r.keepMonthly -eq 12 -and $r.protectedSnapshotIds.Count -eq 2) 'Wrong policy result'}
Case 'first recovery point is preserved when no second exists' {Reset;$script:inventory=@($script:inventory[2]);$script:preview=@(@{keep=$script:inventory;remove=$null});$r=Invoke-RowadRetentionCycle -Status $status -InvokeTool $adapter -Run @{};Require ($r.protectedSnapshotIds.Count -eq 1 -and $r.protectedSnapshotIds[0] -eq $latest) 'First point not preserved'}

# Actual encrypted repository; actual unchanged shell entrypoint; offline tools.
$repository=Join-Path $root 'repository';$source=Join-Path $root 'source'
New-RowadProtectedDirectory $repository;New-RowadProtectedDirectory $source
$password=Join-Path $root 'password.txt'
[IO.File]::WriteAllText($password,[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(48)))
$entry=Join-Path $repo 'deployment/maintenance-entrypoint.sh';$entryHash=(Get-FileHash -LiteralPath $entry).Hash.ToLowerInvariant()
Require ((Get-FileHash -LiteralPath $ResticExecutable).Hash.ToLowerInvariant() -eq 'b0dd1fd21eea5d8fe1325f55f7118213c21f36de8a261e04c0624a5ab9fd7830') 'Unpinned restic test executable'
function InvokeRestic([string[]]$ResticArgs){
 $result=@(& $ResticExecutable --repo $repository --password-file $password --cache-dir (Join-Path $root 'cache') @ResticArgs)
 if($LASTEXITCODE -ne 0){throw "Fixture restic $($ResticArgs[0]) exit $LASTEXITCODE"};return $result
}
InvokeRestic @('init')|Out-Null
$times=[Collections.Generic.HashSet[DateTime]]::new();$base=[DateTime]'2026-10-07T12:00:00'
for($i=0;$i -lt 20;$i++){[void]$times.Add($base.AddDays(-$i))}
for($i=1;$i -le 10;$i++){[void]$times.Add($base.AddDays(-20-7*$i))}
for($i=1;$i -le 15;$i++){[void]$times.Add($base.AddMonths(-$i).AddDays(-5))}
for($i=1;$i -le 4;$i++){[void]$times.Add($base.AddMinutes($i))}
$number=0;$contents=@{}
foreach($time in ($times|Sort-Object)){
 $number++;[IO.File]::WriteAllText((Join-Path $source 'record.txt'),"generation $number")
 InvokeRestic @('backup','--tag','rowad-production','--tag',"rowad-dump-$number",'--time',$time.ToString('yyyy-MM-dd HH:mm:ss'),$source)|Out-Null
}
$before=@(InvokeRestic @('snapshots','--json','--tag','rowad-production')|ConvertFrom-Json -AsHashtable)
$ordered=@($before|Sort-Object {[DateTimeOffset]::Parse([string]$_['time'])})
$protected=@($ordered|Select-Object -Last 2|ForEach-Object {[string]$_['id']})
$realStatus=@{backupState='SUCCEEDED';lastSuccessfulVerificationLevel='SNAPSHOT_SANITY_CHECKED';lastSuccessfulSnapshotId=$ordered[-1]['id']}
$nodes=@(InvokeRestic @('ls','--json',$ordered[-1]['id'])|ForEach-Object {$_|ConvertFrom-Json -AsHashtable})
$filePath=[string](@($nodes|Where-Object {$_['message_type'] -eq 'node' -and $_['name'] -eq 'record.txt'})[0]['path'])
foreach($snapshot in ($ordered|Select-Object -Last 2)){$contents[$snapshot['id']]=[string](InvokeRestic @('dump',$snapshot['id'],$filePath))}
InvokeRestic @('backup','--tag','unrelated',$source)|Out-Null
$allBefore=@(InvokeRestic @('snapshots','--json')|ConvertFrom-Json -AsHashtable)
function InvokePolicy([string]$Operation){
 $result=@(& docker run --rm --pull never --network none --mount "type=bind,src=$repository,dst=/repository" --mount "type=bind,src=$password,dst=/run/secrets/restic-password,readonly" --mount "type=bind,src=$entry,dst=/entrypoint.sh,readonly" --entrypoint /bin/sh $MaintenanceImage /entrypoint.sh $Operation)
 if($LASTEXITCODE -ne 0){throw "Fixture policy $Operation exit $LASTEXITCODE"};return $result
}
$map=@{ProductionSnapshots='production-snapshots';Check='check';RetentionPreview='retention-preview';RetentionApply='retention-apply';Prune='prune'}
Case 'real calendar preview preserves repository and exact bucket defaults' {
 $p=@(InvokePolicy 'retention-preview'|ConvertFrom-Json -AsHashtable)
 $p|ConvertTo-Json -Depth 12|Set-Content -LiteralPath (Join-Path $root 'calendar-preview.json') -Encoding utf8
 $ids=@(InvokeRestic @('snapshots','--json')|ConvertFrom-Json -AsHashtable|ForEach-Object {$_['id']})
 Require ((($ids|Sort-Object) -join ',') -eq ((@($allBefore|ForEach-Object {$_['id']}|Sort-Object)) -join ',')) 'Dry run changed snapshots'
 foreach($pair in @(@('daily',14),@('weekly',8),@('monthly',12))){
  $matching=@($p|ForEach-Object {$_['reasons']}|Where-Object {($pair[0]+' snapshot') -in $_['matches']})
  Require ($matching.Count -eq $pair[1]) "Wrong calendar bucket $($pair[0]): $($matching.Count)"
 }
}
$script:failRealPrune=$true
$realTool={param($operation) if($operation -eq 'Prune' -and $script:failRealPrune){throw 'Injected prune failure after actual forget'};InvokePolicy $map[$operation]}
Case 'actual forget then injected prune failure preserves real latest bytes' {
 Reject {Invoke-RowadRetentionCycle -Status $realStatus -InvokeTool $realTool -Run @{}}
 $after=@(InvokeRestic @('snapshots','--json','--tag','rowad-production')|ConvertFrom-Json -AsHashtable)
 Assert-RowadRetentionPreserved -Snapshots $after -ProtectedIds $protected
 Require ($after.Count -lt $before.Count) 'Fixture did not expire older production snapshots'
 foreach($id in $protected){Require ([string](InvokeRestic @('dump',$id,$filePath)) -eq $contents[$id]) 'Protected bytes lost after failure'}
}
Case 'retry completes real prune/check and preserves latest two and unrelated snapshot' {
 $script:failRealPrune=$false;$r=Invoke-RowadRetentionCycle -Status $realStatus -InvokeTool $realTool -Run @{}
 $allAfter=@(InvokeRestic @('snapshots','--json')|ConvertFrom-Json -AsHashtable)
 Require (@($allAfter|Where-Object {'unrelated' -in $_['tags']}).Count -eq 1) 'Unrelated snapshot deleted'
 foreach($id in $protected){Require ([string](InvokeRestic @('dump',$id,$filePath)) -eq $contents[$id]) 'Protected bytes lost after prune'}
 Require ($r.protectedSnapshotIds.Count -eq 2) 'Missing persisted protection identities'
}
Require ($entryHash -eq (Get-FileHash -LiteralPath $entry).Hash.ToLowerInvariant()) 'Entrypoint changed during qualification'
$record=@{schemaVersion=1;instruction=150;state='PASS';cases=@($cases);fixtureRoot=$root;scope='REAL_ENCRYPTED_RESTIC_CALENDAR_POLICY_AND_FAILURE_ADAPTERS';maintenanceImage=$MaintenanceImage;maintenanceEntrypointSha256=$entryHash;retentionSafetySha256=(Get-FileHash -LiteralPath (Join-Path $repo 'deployment/scripts/Retention-Safety.ps1')).Hash.ToLowerInvariant();productionSnapshotsBefore=$before.Count;protectedSnapshotIds=$protected;realForgetExecuted=$true;realPruneExecuted=$true;pruneFailureInjected=$true;productionTouched=$false;fullApplicationRestoreTested=$false;launchApproved=$false}
if($ResultPath){$record|ConvertTo-Json -Depth 10|Set-Content -LiteralPath $ResultPath -Encoding utf8}
Write-Output "PASS $($cases.Count) retention safety/calendar/failure checks; encrypted disposable repository only: $root"
