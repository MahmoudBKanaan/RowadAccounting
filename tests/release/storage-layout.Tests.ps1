[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop';$PSNativeCommandUseErrorActionPreference=$false
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
$root=Join-Path 'C:\RowadBuildCache\disposable' ('rowad-storage-layout-'+[guid]::NewGuid().ToString('N'))
New-RowadProtectedDirectory $root
$checks=[Collections.Generic.List[object]]::new()
$record=@{schemaVersion=1;instruction=142;result='RUNNING';fixtureRoot=$root;productionTouched=$false;launchApproved=$false;installedAcceptance='NOT RUN';startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')}
function Check([string]$CheckName,[scriptblock]$Action){& $Action;$checks.Add(@{name=$CheckName;result='PASS'});Write-Output "PASS $CheckName"}
function Reject([scriptblock]$Action){$failed=$false;try{& $Action|Out-Null}catch{$failed=$true};if(-not $failed){throw 'Unsafe storage was accepted.'}}
$sources=@('deployment/scripts/common.ps1','deployment/scripts/setup.ps1','deployment/scripts/start.ps1','deployment/scripts/Backup-Preflight.ps1',
 'deployment/scripts/Initialize-BackupRepository.ps1','deployment/scripts/Initialize-ProductionHostFiles.ps1','deployment/scripts/Get-ProductionStorageLayout.ps1','deployment/scripts/Release-TestEvidence.ps1')
$before=@($sources|ForEach-Object {@{path=$_;sha256=(Get-FileHash -LiteralPath (Join-Path $repo $_)).Hash.ToLowerInvariant()}})
$savedOneDrive=[Environment]::GetEnvironmentVariable('OneDrive','Process')
try{
 Check 'absolute drive root retains its separator during ancestor checks' {
  $driveRoot=[IO.Path]::GetPathRoot($root)
  if((Assert-RowadUnsyncedLocalPath -Path $driveRoot) -ne $driveRoot){throw 'Drive root was converted into a relative drive path.'}
 }
 Check 'native path maps through volume and partition to reported disks' {
  $storage=Get-RowadPathStorage $root
  if(-not $storage.volumeId -or -not @($storage.partitions).Count -or -not @($storage.diskNumbers).Count){throw 'Native storage mapping incomplete.'}
  $record.nativeStorage=$storage
 }
 Check 'planned nonexistent descendant retains actual ancestor volume mapping' {
  $future=Get-RowadPathStorage (Join-Path $root 'not-created/deeper/uploads')
  if($future.exists -or $future.volumeId -ne $record.nativeStorage.volumeId){throw 'Missing future path was mistaken for installed data or different storage.'}
 }
 $renamedRoot=Join-Path $root 'Private Documents'
 [Environment]::SetEnvironmentVariable('OneDrive',$renamedRoot,'Process')
 Check 'real sync-root discovery recognizes renamed account folder' {if($renamedRoot -notin @(Get-RowadSynchronizationRoots)){throw 'Renamed configured sync root absent.'}}
 foreach($suffix in @('','/data','/missing/deeper/uploads','/sub/../database')){
  Check "reject renamed sync root descendant $suffix" {Reject {Assert-RowadUnsyncedLocalPath -Path ($renamedRoot+$suffix)}}
 }
 Check 'case-insensitive sync root boundary refuses child' {Reject {Assert-RowadUnsyncedLocalPath -Path ($renamedRoot.ToUpperInvariant()+'\config')}}
 Check 'similar prefix outside sync root remains local' {$null=Assert-RowadUnsyncedLocalPath -Path ($renamedRoot+'-local\uploads')}
 [Environment]::SetEnvironmentVariable('OneDrive',$savedOneDrive,'Process')
 foreach($path in @('C:\Users\Example\OneDrive - Company\data','C:\Users\Example\Dropbox\data','C:\Users\Example\Google Drive\data','C:\Users\Example\iCloudDrive\data','\\server\share\data','relative\data')){
  Check "reject unsafe path $path" {Reject {Assert-RowadUnsyncedLocalPath -Path $path}}
 }
 $link=Join-Path $root 'redirected';New-Item -ItemType Junction -Path $link -Target $root|Out-Null
 Check 'reject linked existing directory' {Reject {Assert-RowadUnsyncedLocalPath -Path $link}}
 Check 'missing child cannot conceal a linked ancestor' {Reject {Assert-RowadUnsyncedLocalPath -Path (Join-Path $link 'not-created/data')}}
 $first=@{volumeId='volume-a';driveLetter='C';diskNumbers=@(1);physicalTopology='DIRECT_DISKS_REPORTED_BY_WINDOWS'}
 $second=@{volumeId='volume-a';driveLetter='X';diskNumbers=@(1);physicalTopology='DIRECT_DISKS_REPORTED_BY_WINDOWS'}
 Check 'different access letters to same volume share capacity and disk risk' {if((Compare-RowadStorageFailureDomain $first $second) -ne 'SAME_VOLUME_SHARED_CAPACITY_AND_DISK_FAILURE'){throw 'Letter alias falsely independent.'}}
 $second.volumeId='volume-b'
 Check 'different partitions on same disk share disk failure' {if((Compare-RowadStorageFailureDomain $first $second) -ne 'SAME_DISK_DIFFERENT_VOLUMES_SHARED_DISK_FAILURE'){throw 'Partition falsely independent.'}}
 $second.diskNumbers=@(2)
 Check 'distinct reported disks retain shared-host limitation' {if((Compare-RowadStorageFailureDomain $first $second) -ne 'DISTINCT_OS_REPORTED_DISKS_SHARED_HOST_FAILURES'){throw 'Disk result incorrect.'}}
 $second.physicalTopology='VIRTUAL_OR_POOLED_BACKING_UNVERIFIED'
 Check 'virtual or pooled backing never establishes independent failure protection' {if((Compare-RowadStorageFailureDomain $first $second) -ne 'UNKNOWN_NO_INDEPENDENCE_CLAIM'){throw 'Unknown pool falsely independent.'}}
 $second.diskNumbers=@()
 Check 'missing disk mapping remains unknown' {if((Compare-RowadStorageFailureDomain $first $second) -ne 'UNKNOWN_NO_INDEPENDENCE_CLAIM'){throw 'Missing mapping falsely independent.'}}
 $tokens=$null;$errors=$null;$ast=[Management.Automation.Language.Parser]::ParseFile((Join-Path $repo 'deployment/scripts/Backup-Preflight.ps1'),[ref]$tokens,[ref]$errors)
 $capacity=$ast.Find({param($node) $node -is [Management.Automation.Language.IfStatementAst] -and $node.Extent.Text.StartsWith('if ($stagingStorage.volumeId -eq $repositoryStorage.volumeId)')},$true)
 if(-not $capacity -or $errors.Count){throw 'Real capacity guard unavailable.'}
 $capacityGuard=[scriptblock]::Create($capacity.Extent.Text)
 $stagingNeed=100L;$repositoryNeed=200L;$reserve=50L
 $stagingStorage=@{volumeId='same';freeBytes=349L};$repositoryStorage=@{volumeId='same';freeBytes=349L}
 Check 'real capacity guard sums shared-volume staging and repository needs' {Reject {& $capacityGuard}}
 $stagingStorage.freeBytes=350L;$repositoryStorage.freeBytes=350L
 Check 'real capacity guard accepts shared-volume exact budget' {& $capacityGuard}
 $repositoryStorage.volumeId='separate';$stagingStorage.freeBytes=150L;$repositoryStorage.freeBytes=249L
 Check 'real capacity guard checks each separate-volume reserve' {Reject {& $capacityGuard}}
 $repositoryStorage.freeBytes=250L
 Check 'partition capacity can pass without asserting independent disks' {& $capacityGuard}
 Check 'native Docker VHD candidates stay outside detected synchronization roots' {
  $files=@(Assert-RowadDockerStorageOutsideSync)
  if(-not $files.Count){throw 'Native Docker disk metadata missing.'};$record.nativeDockerVhdx=$files
 }
 $script:nativeDockerInvoker=(Get-Command Invoke-RowadStorageDocker).ScriptBlock
 function Invoke-RowadStorageDocker([string[]]$Arguments){
  if($Arguments[1] -eq 'show'){return $script:fakeContext}
  if($Arguments[1] -eq 'inspect'){return 'npipe:////./pipe/dockerDesktopLinuxEngine'}
  throw 'Unexpected mock Docker operation.'
 }
 try{
  $script:fakeContext='remote-context'
  Check 'remote Docker context cannot be qualified by local VHD files' {Reject {Assert-RowadDockerStorageOutsideSync}}
  $script:fakeContext='desktop-linux';$savedDockerHost=[Environment]::GetEnvironmentVariable('DOCKER_HOST','Process')
  [Environment]::SetEnvironmentVariable('DOCKER_HOST','tcp://example.invalid:2376','Process')
  try{Check 'DOCKER_HOST override refuses local disk qualification' {Reject {Assert-RowadDockerStorageOutsideSync}}}
  finally{[Environment]::SetEnvironmentVariable('DOCKER_HOST',$savedDockerHost,'Process')}
  $script:nativeVhdDiscovery=(Get-Command Get-RowadDockerStorageFiles).ScriptBlock
  function Get-RowadDockerStorageFiles {return $script:fakeVhdFiles}
  try{
   $script:fakeVhdFiles=@()
   Check 'missing Docker VHD metadata refuses startup qualification' {Reject {Assert-RowadDockerStorageOutsideSync}}
   $script:fakeVhdFiles=@(@{path='boot/ext4.vhdx';dataDiskCandidate=$false})
   Check 'WSL boot disk alone cannot stand in for Docker data disk' {Reject {Assert-RowadDockerStorageOutsideSync}}
   $script:fakeVhdFiles=@(@{path='first/docker_data.vhdx';dataDiskCandidate=$true},@{path='second/docker_data.vhdx';dataDiskCandidate=$true})
   Check 'ambiguous Docker data disk candidates require review' {Reject {Assert-RowadDockerStorageOutsideSync}}
  }finally{Set-Item -LiteralPath Function:Get-RowadDockerStorageFiles -Value $script:nativeVhdDiscovery}
 }finally{Set-Item -LiteralPath Function:Invoke-RowadStorageDocker -Value $script:nativeDockerInvoker}
 Check 'setup start provisioning and backup validators wire centralized sync checks' {
  foreach($file in @('setup.ps1','Backup-Preflight.ps1','Initialize-BackupRepository.ps1','Initialize-ProductionHostFiles.ps1')){
   if(-not (Get-Content -LiteralPath (Join-Path $repo ('deployment/scripts/'+$file)) -Raw).Contains('Assert-RowadUnsyncedLocalPath')){throw "Missing centralized guard: $file"}
  }
  foreach($file in @('setup.ps1','start.ps1')){if(-not (Get-Content -LiteralPath (Join-Path $repo ('deployment/scripts/'+$file)) -Raw).Contains('Assert-RowadDockerStorageOutsideSync')){throw 'Docker disk sync guard missing.'}}
  . (Join-Path $repo 'deployment/scripts/Release-TestEvidence.ps1')
  if('storage-layout' -notin @(Get-CompleteReleaseTestNames)){throw 'Storage regression module is not mandatory.'}
 }
 Check 'verified input bytes remained unchanged' {foreach($file in $before){if((Get-FileHash -LiteralPath (Join-Path $repo $file.path)).Hash.ToLowerInvariant() -ne $file.sha256){throw "Source changed: $($file.path)"}}}
 $record.result='PASS'
}catch{$record.result='FAIL';$record.error=$_.Exception.Message;throw}
finally{
 [Environment]::SetEnvironmentVariable('OneDrive',$savedOneDrive,'Process')
 $record.source=$before;$record.checks=$checks.ToArray();$record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
 $record|ConvertTo-Json -Depth 14|Set-Content -LiteralPath (Join-Path $root 'result.json')
 if($ResultPath){Copy-Item -LiteralPath (Join-Path $root 'result.json') -Destination $ResultPath}
}
Write-Output "PASS $($checks.Count) storage layout/sync guards; installed acceptance NOT RUN. Evidence: $root"
