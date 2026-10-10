[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$ResultPath)
$ErrorActionPreference='Stop';$PSNativeCommandUseErrorActionPreference=$false
Set-StrictMode -Version Latest
if(Test-Path -LiteralPath $ResultPath){throw 'Evidence already exists; use a fresh result path.'}
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
$run=[guid]::NewGuid().ToString('N')
$project='rowad-safety-144-'+$run
$external=$project+'-external';$managed=$project+'-managed'
$root=Join-Path 'C:\RowadBuildCache\disposable' $project
New-RowadProtectedDirectory $root
$originals=Join-Path $root 'originals';New-RowadProtectedDirectory $originals
$checks=[Collections.Generic.List[object]]::new();$commands=[Collections.Generic.List[object]]::new()
$record=@{schemaVersion=1;instruction=144;result='RUNNING';runId=$run;fixtureRoot=$root;project=$project;
 externalVolume=$external;managedVolume=$managed;productionTouched=$false;rebootPerformed=$false;
 pruneOrDockerResetPerformed=$false;installedBusinessRehearsal='NOT RUN';launchApproved=$false;
 startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')}
$compose=Join-Path $root 'compose.yaml'
$composeArgs=@('compose','--project-directory',$root,'-p',$project,'-f',$compose)
$created=$false
function Native([string[]]$Arguments,[switch]$MayFail){
 $out=@(& docker @Arguments 2>&1 | ForEach-Object { $_.ToString() });$code=$LASTEXITCODE
 $commands.Add(@{arguments=$Arguments;exitCode=$code;output=$out})
 if($code -ne 0 -and -not $MayFail){throw "Native Docker operation failed: $($Arguments -join ' ') :: $($out -join ' ')"}
 return @{code=$code;output=$out;text=($out -join "`n").Trim()}
}
function Check([string]$Name,[scriptblock]$Action){& $Action;$checks.Add(@{name=$Name;result='PASS'});Write-Output "PASS $Name"}
function Reject([scriptblock]$Action){$rejected=$false;try{& $Action|Out-Null}catch{$rejected=$true};if(-not $rejected){throw 'Unsafe operation was accepted.'}}
function Volume([string]$Name){
 $r=Native @('volume','inspect',$Name,'--format','{{json .}}')
 return $r.text | ConvertFrom-Json -AsHashtable
}
function Assert-OwnedVolume([string]$Name){
 if($Name -notin @($external,$managed) -or -not $Name.StartsWith($project+'-', [StringComparison]::Ordinal)){
  throw 'Only exact internally generated disposable volumes may be deleted.'
 }
 $v=Volume $Name
 if($v.Name -cne $Name -or $v.Labels['rowad.storage-safety-run'] -cne $run){throw 'Volume ownership label differs.'}
}
function Assert-OwnedContainer([string]$Id){
 if($Id -cnotmatch '^[a-f0-9]{64}$'){throw 'An exact container ID is required.'}
 $r=Native @('inspect','--format','{{json .Config.Labels}}',$Id)
 $labels=$r.text | ConvertFrom-Json -AsHashtable
 if($labels['com.docker.compose.project'] -cne $project -or $labels['rowad.storage-safety-run'] -cne $run){throw 'Container is not owned by this disposable run.'}
}
function Worker {
 $r=Native ($composeArgs+@('ps','-q','worker'))
 Assert-OwnedContainer $r.text
 return $r.text
}
function Start-Worker { $null=Native ($composeArgs+@('up','-d','--no-build','--pull','never','worker'));return Worker }
function Hash-InContainer([string]$Id,[string]$Path){
 Assert-OwnedContainer $Id
 $r=Native @('exec',$Id,'sha256sum',$Path)
 if($r.text -cnotmatch '^([a-f0-9]{64})\s'){throw 'File digest unavailable.'};return $Matches[1]
}
function Same-External {
 $v=Volume $external
 foreach($k in @('Name','Driver','Scope','CreatedAt','Mountpoint')){if($v[$k] -cne $script:baselineVolume[$k]){throw "External volume identity changed: $k"}}
 if($v.Labels['rowad.storage-safety-run'] -cne $run){throw 'External volume label changed.'}
}
function Assert-SafeLaunchText([string]$Text,[bool]$PowerShell=$true){
 if($PowerShell){
  $tokens=$null;$errors=$null;$ast=[Management.Automation.Language.Parser]::ParseInput($Text,[ref]$tokens,[ref]$errors)
  if($errors.Count){throw 'Launcher does not parse.'}
  $Text=(@($tokens|Where-Object Kind -ne Comment|ForEach-Object Text)-join ' ')
  foreach($command in $ast.FindAll({param($n)$n -is [Management.Automation.Language.CommandAst] -and $n.GetCommandName() -eq 'Remove-Item'},$true)){
   $allowedLog=$command.Extent.Text -match '^Remove-Item -LiteralPath \$(failureLog|commandLog) -ErrorAction SilentlyContinue$'
   $allowedBuild=$command.Extent.Text -ceq 'Remove-Item -LiteralPath $previousJar -Force' -and
     $Text.Contains("'C:\RowadBuildCache\disposable\rowad-dev-runtime\rowad-backend.jar'") -and
     $Text.Contains("'rowad-backend.previous.jar'")
   if(-not ($allowedLog -or $allowedBuild)){
    throw 'Launcher deletes files outside the reviewed disposable logs/build artifact.'
   }
  }
 }
 $normalized=($Text -replace '["''(),@]',' ')-replace '\s+',' '
 if($normalized -match '(?i)\b(prune|down|unregister|factory-reset|reset-to-factory|clean-purge)\b|\bvolume\s+(rm|remove)\b|\bcontainer\s+(rm|remove)\b|\bdocker\s+rm\b|\b(rmdir|del|erase)\b'){
  throw 'Destructive cleanup/reset is not an ordinary launch operation.'
 }
}
$sourcePaths=@('Start-Rowad.cmd','Start-Rowad.ps1','deployment/scripts/start.ps1','deployment/scripts/common.ps1',
 'deployment/compose.yaml','deployment/scripts/Release-TestEvidence.ps1','tests/release/storage-safety.Tests.ps1')
$before=@(foreach($p in $sourcePaths){@{path=$p;sha256=(Get-FileHash -LiteralPath (Join-Path $repo $p)).Hash.ToLowerInvariant()}})
try {
 Check 'native fixture uses the local Linux Docker engine' {
  if((Native @('context','show')).text -cne 'desktop-linux' -or
     (Native @('context','inspect','--format','{{.Endpoints.docker.Host}}')).text -cne 'npipe:////./pipe/dockerDesktopLinuxEngine' -or
     [Environment]::GetEnvironmentVariable('DOCKER_HOST','Process')){throw 'Only the reviewed local Desktop endpoint is allowed.'}
  if((Native @('info','--format','{{.OSType}}')).text -cne 'linux'){throw 'Linux engine required.'}
 }
 foreach($p in @('Start-Rowad.cmd','Start-Rowad.ps1','deployment/scripts/start.ps1')){
  Check "ordinary launcher contains no destructive storage operations: $p" {Assert-SafeLaunchText (Get-Content -LiteralPath (Join-Path $repo $p) -Raw) ($p.EndsWith('.ps1'))}
 }
 foreach($text in @('docker volume rm rowad_pgdata','docker volume prune -a','docker system prune --volumes',
   "Invoke-Docker -arguments @('volume','rm','rowad_pgdata')", "Invoke-Docker -arguments @('compose','down','-v')",
   'wsl --unregister docker-desktop','docker rm rowad-db','Remove-Item -LiteralPath C:\RowadData -Recurse')){
  Check "launcher audit refuses injected cleanup: $text" {Reject {Assert-SafeLaunchText $text}}
 }
 Check 'test deletion guard rejects production and foreign names before Docker access' {
  $n=$commands.Count;Reject {Assert-OwnedVolume 'rowad_pgdata'};Reject {Assert-OwnedVolume ($project+'-unowned')}
  if($commands.Count -ne $n){throw 'Forbidden deletion target reached Docker.'}
 }
 $image=(Native @('image','inspect','alpine:3.24','--format','{{.Id}}')).text
 if($image -cnotmatch '^sha256:[a-f0-9]{64}$'){throw 'A locally available immutable image ID is required.'}
 $record.imageId=$image
 $file=Join-Path $originals 'original.bin'
 [IO.File]::WriteAllBytes($file,[Security.Cryptography.RandomNumberGenerator]::GetBytes(65537))
 $sha=(Get-FileHash -LiteralPath $file).Hash.ToLowerInvariant();$record.original=@{bytes=65537;sha256=$sha;path=$file}
 foreach($name in @($external,$managed)){
  $existing=Native @('volume','ls','--filter',"name=^$name$",'--format','{{.Name}}')
  if($existing.text){throw 'Unexpected existing disposable volume; never reuse it.'}
 }
 $null=Native @('volume','create','--label',"rowad.storage-safety-run=$run",$external);$created=$true
 $script:baselineVolume=Volume $external;$record.baselineVolume=$script:baselineVolume
 $hostPath=$originals.Replace('\','/')
 @"
name: $project
services:
  worker:
    image: $image
    pull_policy: never
    network_mode: none
    labels:
      rowad.storage-safety-run: "$run"
    command: ["sleep", "3600"]
    volumes:
      - type: volume
        source: kept
        target: /data
        volume: {nocopy: true}
      - type: volume
        source: managed
        target: /managed
        volume: {nocopy: true}
      - type: bind
        source: "$hostPath"
        target: /originals
        read_only: true
        bind: {create_host_path: false}
volumes:
  kept:
    external: true
    name: $external
  managed:
    name: $managed
    labels:
      rowad.storage-safety-run: "$run"
"@ | Set-Content -LiteralPath $compose -Encoding utf8NoBOM
 $id=Start-Worker;$record.firstContainerId=$id
 $null=Native @('exec',$id,'cp','/originals/original.bin','/data/original.bin')
 $null=Native @('exec',$id,'cp','/originals/original.bin','/managed/original.bin')
 $null=Native @('exec',$id,'cp','/originals/original.bin','/only-layer.bin')
 Check 'baseline exact bytes exist in volume, bind and disposable writable layer' {
  foreach($p in @('/data/original.bin','/managed/original.bin','/originals/original.bin','/only-layer.bin')){
   if((Hash-InContainer $id $p) -cne $sha){throw "Original bytes differ: $p"}
  }
 }
 Assert-OwnedContainer $id;$null=Native @('stop','--time','5',$id);$null=Native @('rm',$id)
 $replacement=Start-Worker;$record.replacementContainerId=$replacement
 Check 'normal container removal actually replaces the container' {if($id -ceq $replacement){throw 'Container was not replaced.'}}
 Check 'normal container removal retains external volume identity and exact bytes' {Same-External;if((Hash-InContainer $replacement '/data/original.bin') -cne $sha){throw 'External original changed.'}}
 Check 'normal container removal retains named managed volume and host bind bytes' {
  foreach($p in @('/managed/original.bin','/originals/original.bin')){if((Hash-InContainer $replacement $p) -cne $sha){throw 'Retained bytes changed.'}}
 }
 Check 'normal container removal destroys writable-layer-only original' {if((Native @('exec',$replacement,'test','!','-e','/only-layer.bin')).code -ne 0){throw 'Old writable layer unexpectedly retained.'}}
 Assert-OwnedContainer $replacement;Assert-OwnedVolume $external;Assert-OwnedVolume $managed
 $null=Native ($composeArgs+@('down','--timeout','5'))
 Check 'ordinary Compose down preserves external identity and managed named volume' {Same-External;Assert-OwnedVolume $managed}
 $replacement=Start-Worker
 Check 'start after ordinary Compose down returns the same external bytes' {if((Hash-InContainer $replacement '/data/original.bin') -cne $sha){throw 'Original missing after down.'}}
 Assert-OwnedContainer $replacement;Assert-OwnedVolume $external;Assert-OwnedVolume $managed
 $null=Native ($composeArgs+@('down','--volumes','--timeout','5'))
 Check 'disposable down with volumes still preserves the declared external volume' {Same-External}
 Check 'disposable down with volumes deletes its managed volume' {if((Native @('volume','inspect',$managed) -MayFail).code -eq 0){throw 'Managed volume survived destructive teardown.'}}
 Check 'volume teardown does not delete protected host source bytes' {if((Get-FileHash -LiteralPath $file).Hash.ToLowerInvariant() -cne $sha){throw 'Host source changed.'}}
 $replacement=Start-Worker
 Check 'managed-volume restart can silently create empty replacement storage' {if((Native @('exec',$replacement,'test','!','-e','/managed/original.bin')).code -ne 0){throw 'Managed volume not empty.'}}
 Check 'external original survives the managed-volume deletion and recreation' {Same-External;if((Hash-InContainer $replacement '/data/original.bin') -cne $sha){throw 'External bytes changed.'}}
 Assert-OwnedContainer $replacement;Assert-OwnedVolume $managed;$null=Native ($composeArgs+@('down','--timeout','5'))
 Assert-OwnedVolume $external;$null=Native @('volume','rm',$external)
 Check 'explicit deletion removes the disposable external volume' {if((Native @('volume','inspect',$external) -MayFail).code -eq 0){throw 'External volume remains.'}}
 Check 'Compose refuses missing external storage instead of making an empty volume' {
  $r=Native ($composeArgs+@('up','-d','--no-build','--pull','never','worker')) -MayFail
  if($r.code -eq 0 -or $r.text -notmatch 'external.*(not found|does not exist)'){throw 'Expected missing-external-volume refusal not observed.'}
  if((Native @('volume','inspect',$external) -MayFail).code -eq 0){throw 'Missing external storage was recreated.'}
 }
 Check 'all audited source bytes remain unchanged during execution' {
  foreach($s in $before){if((Get-FileHash -LiteralPath (Join-Path $repo $s.path)).Hash.ToLowerInvariant() -cne $s.sha256){throw "Source changed: $($s.path)"}}
 }
 $record.result='PASS'
} catch {$record.result='FAIL';$record.failure=$_.Exception.Message;throw}
finally {
 try {
  # Delete only exact names and ownership-labelled resources of this invocation.
  # Never use prune, a wildcard, production paths, or a recursive filesystem delete.
  $ids=Native @('ps','-aq','--no-trunc','--filter',"label=com.docker.compose.project=$project")
  foreach($id in $ids.output){if($id){Assert-OwnedContainer $id;$null=Native @('rm','-f',$id)}}
  if($created){foreach($name in @($external,$managed)){
   $exists=Native @('volume','ls','--filter',"name=^$name$",'--format','{{.Name}}')
   if($exists.text){Assert-OwnedVolume $name;$null=Native @('volume','rm',$name)}
  }}
  $record.cleanup='PASS_EXACT_OWNED_RESOURCES_ONLY_HOST_FIXTURE_RETAINED'
 } catch {$record.cleanup='FAIL';$record.cleanupFailure=$_.Exception.Message;$record.result='FAIL'}
 $record.checks=$checks.ToArray();$record.checkCount=$checks.Count;$record.commands=$commands.ToArray();$record.sourceHashes=$before
 $record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
 $record | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $ResultPath -Encoding utf8NoBOM
}
if($record.result -cne 'PASS'){throw 'Storage safety disposable verification failed.'}
