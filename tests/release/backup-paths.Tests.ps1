[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
$root=Join-Path 'C:\RowadBuildCache\disposable\backup-paths' ([guid]::NewGuid().ToString('N'))
$walk=$root
while($walk){if((Test-Path -LiteralPath $walk) -and ((Get-Item -LiteralPath $walk -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked test root refused.'};$walk=[IO.Path]::GetDirectoryName($walk)}
New-Item -ItemType Directory -Path $root|Out-Null
$acl=[Security.AccessControl.DirectorySecurity]::new();$acl.SetAccessRuleProtection($true,$false)
$owner=[Security.Principal.WindowsIdentity]::GetCurrent().User;$acl.SetOwner($owner)
foreach($sid in @($owner,[Security.Principal.SecurityIdentifier]::new('S-1-5-18'),[Security.Principal.SecurityIdentifier]::new('S-1-5-32-544'))){$acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($sid,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))}
Set-Acl -LiteralPath $root -AclObject $acl
$cases=[Collections.Generic.List[object]]::new()
$record=@{schemaVersion=1;instruction=145;state='RUNNING';scope='REAL_PATH_GUARDS_AND_PROTECTED_DRAFT_FIXTURES';fixtureRoot=$root;productionTouched=$false;repositoryInitialized=$false;schedulerRegistered=$false;launchApproved=$false}
function Require($ok,$message){if(-not $ok){throw $message}}
function Case($name,[scriptblock]$body){& $body;$cases.Add(@{name=$name;state='PASS'});Write-Output "PASS $name"}
function Reject([scriptblock]$body,[string]$pattern){$errorText=$null;try{& $body|Out-Null}catch{$errorText=$_.Exception.Message};Require ($errorText -and $errorText -match $pattern) 'Unsafe/incorrect path was not rejected as expected.'}
$identity=[Security.Principal.WindowsIdentity]::GetCurrent().Name
$desktop=[Environment]::GetFolderPath('DesktopDirectory')
$canonical=Join-Path $desktop 'نسخ_رواد_الاحتياطية'
$sources=@('deployment/scripts/common.ps1','deployment/scripts/setup.ps1','deployment/scripts/Initialize-BackupRepository.ps1','deployment/scripts/Backup-Preflight.ps1','deployment/scripts/Register-BackupSchedule.ps1','deployment/scripts/Resolve-ProductionBackupPath.ps1','deployment/templates/setup.config.example.json','deployment/templates/backup-repository.config.example.json','deployment/templates/backup-run.config.example.json')
$before=@($sources|ForEach-Object {@{path=$_;sha256=(Get-FileHash -LiteralPath (Join-Path $repo $_)).Hash}})
$repositoryBefore=Test-Path -LiteralPath $canonical
$approvalBefore=Test-Path 'C:\RowadData\config\backup-repository-path.txt'
try{
 Case 'actual account Known Folder resolves canonical Arabic child' {Require ((Get-RowadDesktopBackupRoot -ExpectedWindowsIdentity $identity) -eq $canonical) 'Known Folder differs.'}
 Case 'canonical path accepted without creating repository' {Require ((Assert-RowadDesktopBackupRoot $canonical $identity) -eq $canonical) 'Canonical path rejected.'}
 Case 'canonical path comparison is case-insensitive and trims final slash' {Require ((Assert-RowadDesktopBackupRoot ($canonical.ToUpperInvariant()+'\') $identity) -eq $canonical) 'Equivalent local path rejected.'}
 Case 'other hosting account rejected before output' {Reject {Get-RowadDesktopBackupRoot -ExpectedWindowsIdentity 'OTHER_HOST\OtherUser'} 'expected hosting'}
 Case 'unresolved account placeholder rejected' {Reject {Get-RowadDesktopBackupRoot -ExpectedWindowsIdentity 'REPLACE_WITH_HOST'} 'expected hosting'}
 Case 'obsolete RowadBackups folder rejected' {Reject {Assert-RowadDesktopBackupRoot (Join-Path $desktop 'RowadBackups')} 'exact نسخ_رواد'}
 Case 'another users Desktop rejected' {Reject {Assert-RowadDesktopBackupRoot 'C:\Users\OtherUser\Desktop\نسخ_رواد_الاحتياطية'} 'exact نسخ_رواد'}
 Case 'nested repository path rejected' {Reject {Assert-RowadDesktopBackupRoot (Join-Path $canonical 'nested')} 'exact نسخ_رواد'}
 Case 'sibling prefix path rejected' {Reject {Assert-RowadDesktopBackupRoot ($canonical+'-other')} 'exact نسخ_رواد'}
 Case 'relative repository rejected' {Reject {Assert-RowadDesktopBackupRoot '.\نسخ_رواد_الاحتياطية'} 'local absolute'}
 Case 'UNC repository rejected' {Reject {Assert-RowadDesktopBackupRoot '\\server\share\نسخ_رواد_الاحتياطية'} 'local absolute'}
 Case 'cloud-named repository rejected' {Reject {Assert-RowadDesktopBackupRoot 'C:\OneDrive\Desktop\نسخ_رواد_الاحتياطية'} 'non-synchronized'}
 $syncOriginal=(Get-Command Get-RowadSynchronizationRoots).ScriptBlock
 try{
  $script:testSyncedDesktop=$desktop
  function Get-RowadSynchronizationRoots {return @($script:testSyncedDesktop)}
  Case 'registered synchronization root rejected even without cloud brand in path' {Reject {Get-RowadDesktopBackupRoot} 'synchronization root'}
 }finally{Set-Item -LiteralPath Function:Get-RowadSynchronizationRoots -Value $syncOriginal}
 $resolverOriginal=(Get-Command Get-RowadDesktopBackupRoot).ScriptBlock
 try{
  $script:fixtureDesktop=Join-Path $root 'MovedLocalDesktop'
  New-Item -ItemType Directory -Path $script:fixtureDesktop|Out-Null
  $resolverText=$resolverOriginal.ToString().Replace("[Environment]::GetFolderPath('DesktopDirectory')",'$script:fixtureDesktop')
  Set-Item -LiteralPath Function:Get-RowadDesktopBackupRoot -Value ([scriptblock]::Create($resolverText))
  Case 'local moved Known Folder is accepted without C Users Desktop assumption' {Require ((Assert-RowadDesktopBackupRoot (Join-Path $script:fixtureDesktop 'نسخ_رواد_الاحتياطية')) -eq (Join-Path $script:fixtureDesktop 'نسخ_رواد_الاحتياطية')) 'Moved local Desktop rejected.'}
  $script:fixtureDesktop=''
  Case 'unresolved Known Folder rejected' {Reject {Get-RowadDesktopBackupRoot} 'no resolved'}
  $script:fixtureDesktop=Join-Path $root 'MissingDesktop'
  Case 'missing Known Folder directory rejected' {Reject {Get-RowadDesktopBackupRoot} 'directory is missing'}
 }finally{Set-Item -LiteralPath Function:Get-RowadDesktopBackupRoot -Value $resolverOriginal}
 Case 'setup initialization runtime and scheduler use same canonical guard' {
  foreach($name in @('setup.ps1','Initialize-BackupRepository.ps1','Backup-Preflight.ps1','Register-BackupSchedule.ps1')){Require ((Get-Content -LiteralPath (Join-Path $repo ('deployment/scripts/'+$name)) -Raw).Contains('Assert-RowadDesktopBackupRoot')) "Canonical guard missing: $name"}
 }
 Case 'all five path templates declare same unresolved Known Folder child' {
  $values=@((Get-Content (Join-Path $repo 'deployment/templates/setup.config.example.json') -Raw|ConvertFrom-Json).desktopBackupRoot)
  foreach($name in @('backup-repository.config.example.json','backup-run.config.example.json','restore-drill.representative.example.json','restore-drill.snapshot-recovery.example.json')){$values+=((Get-Content (Join-Path $repo ('deployment/templates/'+$name)) -Raw|ConvertFrom-Json).repositoryPath)}
  Require (@($values|Select-Object -Unique).Count -eq 1 -and $values[0] -eq 'C:\REPLACE_WITH_RESOLVED_LOCAL_DESKTOP\نسخ_رواد_الاحتياطية') 'Path templates diverge.'
 }
 $producer=Join-Path $repo 'deployment/scripts/Resolve-ProductionBackupPath.ps1'
 Case 'wrong identity cannot create configuration drafts' {Reject {& $producer -ExpectedWindowsIdentity 'OTHER_HOST\OtherUser' -OutputDirectory (Join-Path $root 'wrong')} 'expected hosting';Require (-not(Test-Path (Join-Path $root 'wrong'))) 'Wrong identity created output.'}
 $out=Join-Path $root 'drafts'
 Case 'five protected drafts carry identical actual path and account' {
  & $producer -ExpectedWindowsIdentity $identity -OutputDirectory $out|Out-Null
  $selection=Get-Content (Join-Path $out 'backup-path-selection.json') -Raw|ConvertFrom-Json
  Require ($selection.state -eq 'RESOLVED_DRAFTS_NOT_INSTALLED' -and $selection.drafts.Count -eq 5 -and $selection.repositoryPath -eq $canonical) 'Draft resolution record invalid.'
  foreach($draft in $selection.drafts){$file=Join-Path $out $draft.file;Assert-RowadProtectedFile $file;$value=Get-Content $file -Raw|ConvertFrom-Json -AsHashtable;Require ($value[$draft.repositoryField] -eq $canonical) 'Draft path diverges.';if($value.ContainsKey('expectedWindowsIdentity')){Require ($value.expectedWindowsIdentity -eq $identity) 'Draft identity diverges.'}}
 }
 Case 'draft writer never overwrites existing directory' {Reject {& $producer -ExpectedWindowsIdentity $identity -OutputDirectory $out} 'fresh draft directory'}
 Case 'repository initializer refuses mismatched configured path before secrets or restic' {
  $value=Get-Content (Join-Path $out 'backup-repository.draft.json') -Raw|ConvertFrom-Json -AsHashtable
  $value.repositoryPath=Join-Path $desktop 'RowadBackups'
  $bad=Join-Path $root 'mismatched-init.json';$value|ConvertTo-Json|Set-Content -LiteralPath $bad
  Reject {& (Join-Path $repo 'deployment/scripts/Initialize-BackupRepository.ps1') -ConfigPath $bad} 'exact نسخ_رواد'
 }
 Case 'setup leaves repository creation to guarded initializer' {
  $setupSource=Get-Content (Join-Path $repo 'deployment/scripts/setup.ps1') -Raw
  $initializerSource=Get-Content (Join-Path $repo 'deployment/scripts/Initialize-BackupRepository.ps1') -Raw
  Require ($setupSource -notmatch 'New-ProtectedDirectory\s+\$backupRoot\b') 'Setup would pre-create a repository rejected by initialization.'
  Require ($initializerSource -match 'Repository or recovery/approval record already exists; refusing reinitialization' -and $initializerSource -match 'New-Item -ItemType Directory -Path \$repository') 'Repository creation or refusal guard is missing.'
 }
 Case 'no production repository or approval created by path resolution tests' {Require ((Test-Path $canonical) -eq $repositoryBefore -and (Test-Path 'C:\RowadData\config\backup-repository-path.txt') -eq $approvalBefore) 'Path resolution mutated installation state.'}
 Case 'qualified source files unchanged' {foreach($file in $before){Require ((Get-FileHash -LiteralPath (Join-Path $repo $file.path)).Hash -eq $file.sha256) 'Source changed during tests.'}}
 $record.state='PASS';$record.sourceInputs=$before
}catch{$record.state='FAIL';$record.error=$_.Exception.Message;throw}
finally{$record.cases=@($cases);$record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');$record.syntheticSecretsCreated=$false;$record.fixtureRetained=$true;$record|ConvertTo-Json -Depth 10|Set-Content (Join-Path $root 'result.json');if($ResultPath){Copy-Item -LiteralPath (Join-Path $root 'result.json') -Destination $ResultPath}}
Write-Output "PASS $($cases.Count) backup path/identity/template guards; no repository initialization or scheduling."
