[CmdletBinding()]
param([Parameter(Mandatory)][string]$ResultPath,[string]$BackupPath)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
. (Join-Path $PSScriptRoot 'common.ps1')
$destination=[IO.Path]::GetFullPath($ResultPath)
if(Test-Path -LiteralPath $destination){throw 'Storage inventory requires a fresh evidence output file.'}
$record=@{schemaVersion=1;instruction=142;result='INVENTORY_WITH_ACCEPTANCE_LIMITS';createdAtUtc=[DateTimeOffset]::UtcNow.ToString('o');
 scope='READ_ONLY_CURRENT_WINDOWS_USER_AND_LOCAL_DOCKER_WSL_METADATA';host=$env:COMPUTERNAME;windowsIdentity=[Security.Principal.WindowsIdentity]::GetCurrent().Name;
 productionTouched=$false;launchApproved=$false;probes=@();paths=@();comparisons=@();warnings=@();
 sources=@(@{path='deployment/scripts/common.ps1';sha256=(Get-FileHash -LiteralPath (Join-Path $PSScriptRoot 'common.ps1')).Hash.ToLowerInvariant()},
 @{path='deployment/scripts/Get-ProductionStorageLayout.ps1';sha256=(Get-FileHash -LiteralPath $PSCommandPath).Hash.ToLowerInvariant()})}
function Probe([string]$Name,[scriptblock]$Action){
 try{$data=@(& $Action);$record.probes+=@{name=$Name;result='PASS';data=$data};return $data}
 catch{$record.probes+=@{name=$Name;result='UNVERIFIED';error=$_.Exception.Message};$record.warnings+=($Name+': query failed; do not infer absence or independence.');return @()}
}
function Map([string]$Role,[string]$Path,[string]$Selection){
 $entry=@{role=$Role;path=$Path;selection=$Selection;syncGuard='UNVERIFIED';storage=$null}
 try{$null=Assert-RowadUnsyncedLocalPath -Path $Path -Label $Role;$entry.syncGuard='PASS'}catch{$entry.syncGuard='REFUSED';$entry.syncError=$_.Exception.Message}
 try{$entry.storage=Get-RowadPathStorage $Path}catch{$entry.mappingError=$_.Exception.Message}
 $record.paths+=,$entry
}
$record.syncRoots=@(Probe 'Synchronization roots: environment, OneDrive account folders, Windows SyncRootManager, Dropbox paths and protected additional-root inventory' {Get-RowadSynchronizationRoots})
$record.disks=@(Probe 'Get-Disk: Windows disk numbers/models/bus and boot/system dependencies; no serials' {Get-Disk|Select-Object Number,FriendlyName,BusType,Size,PartitionStyle,IsBoot,IsSystem,HealthStatus,OperationalStatus})
$record.physicalDisks=@(Probe 'Get-PhysicalDisk: provider-reported device mapping; no serials' {Get-PhysicalDisk|Select-Object DeviceId,FriendlyName,BusType,MediaType,Size,HealthStatus})
$record.partitions=@(Probe 'Get-Partition: actual volume access paths and disk mapping' {Get-Partition|Select-Object DiskNumber,PartitionNumber,DriveLetter,Type,Size,AccessPaths})
$record.volumes=@(Probe 'Get-Volume: actual volume identities, capacity and filesystem' {Get-Volume|Select-Object DriveLetter,UniqueId,Path,FileSystem,DriveType,Size,SizeRemaining,HealthStatus})
$record.storagePools=@(Probe 'Get-StoragePool non-primordial pools' {Get-StoragePool|Where-Object {-not $_.IsPrimordial}|Select-Object FriendlyName,HealthStatus,OperationalStatus})
$record.virtualDisks=@(Probe 'Get-VirtualDisk: pooled/virtual topology' {Get-VirtualDisk|Select-Object FriendlyName,ResiliencySettingName,Size,HealthStatus})
$record.desktop=[Environment]::GetFolderPath('DesktopDirectory')
$selected='PLANNED_FROM_CURRENT_LOCAL_DESKTOP_NOT_CONFIGURED'
if($BackupPath){$selected='EXPLICIT_INVENTORY_CANDIDATE_NOT_ACTIVATED'}else{
 $marker='C:\RowadData\config\backup-repository-path.txt'
 $runConfig='C:\RowadData\config\backup-run.json'
 if(Test-Path -LiteralPath $marker -PathType Leaf){Assert-RowadProtectedFile $marker;$BackupPath=(Get-Content -LiteralPath $marker -Raw).Trim();$selected='EXISTING_PROTECTED_REPOSITORY_PATH_RECORD'}
 elseif(Test-Path -LiteralPath $runConfig -PathType Leaf){Assert-RowadProtectedFile $runConfig;$value=Get-Content -LiteralPath $runConfig -Raw|ConvertFrom-Json -AsHashtable;$BackupPath=[string]$value.repositoryPath;$selected='PROTECTED_BACKUP_CONFIGURATION_NOT_PROOF_OF_REPOSITORY'}
 else{$BackupPath=Join-Path $record.desktop 'نسخ_رواد_الاحتياطية'}
}
Map 'windows' $env:WINDIR 'CURRENT_WINDOWS_INSTALLATION'
Map 'host-data' 'C:\RowadData' 'FIXED_PRODUCTION_POLICY'
Map 'uploads' 'C:\RowadData\uploads' 'FIXED_PRODUCTION_POLICY'
Map 'backup-staging' 'C:\RowadData\backup-staging' 'FIXED_PRODUCTION_POLICY'
Map 'release' 'C:\RowadApp' 'FIXED_RELEASE_PARENT'
Map 'desktop' $record.desktop 'CURRENT_USER_KNOWN_FOLDER'
Map 'backup-repository' $BackupPath $selected
foreach($volume in $record.volumes | Where-Object { [string]$_.DriveType -eq 'Fixed' -and $_.DriveLetter }) {
 Map ('windows-volume:'+ $volume.DriveLetter) ([string]$volume.DriveLetter+':\') 'EXISTING_FIXED_VOLUME_NOT_BACKUP_SELECTION'
}
$record.dockerVhdx=@(Probe 'Observed Docker VHDX candidates from default path, selected settings and HKCU Lxss registration; metadata only' {Get-RowadDockerStorageFiles})
foreach($file in $record.dockerVhdx){Map ('docker-vhdx:'+ [IO.Path]::GetFileName([IO.Path]::GetDirectoryName($file.path))+'/'+[IO.Path]::GetFileName($file.path)) $file.path 'OBSERVED_FILE_CANDIDATE_NOT_ACTIVE_MOUNT_ATTESTATION'}
$record.wslDistributions=@(Probe 'HKCU Lxss base paths and versions; no distro is started' {
 $key='HKCU:\Software\Microsoft\Windows\CurrentVersion\Lxss'
 if(Test-Path -LiteralPath $key){Get-ChildItem -LiteralPath $key|ForEach-Object {$value=Get-ItemProperty -LiteralPath $_.PSPath;@{name=$value.DistributionName;version=$value.Version;basePath=$value.BasePath}}}
})
foreach($distribution in $record.wslDistributions){Map ('wsl:'+ $distribution.name) ([string]$distribution.basePath -replace '^\\\\\?\\','') 'CURRENT_USER_REGISTERED_DISTRO_BASE'}
foreach($arguments in @(@('context','show'),@('info','--format','{{.OSType}}|{{.Architecture}}|{{.DockerRootDir}}|{{.Driver}}'),@('volume','ls','--filter','name=^rowad_pgdata$','--format','{{.Name}}'))){
 $output=(& docker @arguments 2>&1|Out-String).Trim();$code=$LASTEXITCODE;$record.probes+=@{name='Native Docker read-only probe';command=@('docker')+$arguments;exitCode=$code;result=$(if($code -eq 0){'PASS'}else{'UNVERIFIED'});output=$output}
}
$repository=@($record.paths|Where-Object role -eq 'backup-repository')[0]
foreach($entry in $record.paths|Where-Object {$_.role -eq 'uploads' -or $_.role -eq 'backup-staging' -or $_.role -like 'docker-vhdx:*'}){
 $classification=if($entry.storage -and $repository.storage){Compare-RowadStorageFailureDomain $entry.storage $repository.storage}else{'UNKNOWN_NO_INDEPENDENCE_CLAIM'}
 $record.comparisons+=@{first=$entry.role;second='backup-repository';classification=$classification}
}
$record.warnings+=@('Different Windows letters or partitions are not proof of separate physical disks.',
 'Distinct OS-reported disks still share host, power, controller and site failure risks; no off-host copy is evidenced.',
 'VHDX file length is not guest filesystem usage or a consistent live PostgreSQL backup.',
 'Current-user sync registrations cannot discover every arbitrary third-party synchronized folder; review additional roots under the actual operating account.',
 'Docker VHDX candidates are observed metadata, not independent proof of the active production database mount; no deployed rowad_pgdata volume is implied.')
if($selected -like 'PLANNED*'){$record.warnings+='No protected backup configuration/repository record exists; backup path is a planned candidate only.'}
$record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
$record|ConvertTo-Json -Depth 18|Set-Content -LiteralPath $destination -Encoding utf8
Write-Output "Storage inventory written: $destination"
