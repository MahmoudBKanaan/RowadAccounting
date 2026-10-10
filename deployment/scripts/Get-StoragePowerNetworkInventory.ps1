#Requires -Version 7.6
[CmdletBinding()]
param([Parameter(Mandatory)][string]$ResultPath)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$identity=[Security.Principal.WindowsIdentity]::GetCurrent()
$principal=[Security.Principal.WindowsPrincipal]::new($identity)
$record=[ordered]@{instruction=127; startedAt=(Get-Date).ToString('o'); computerName=$env:COMPUTERNAME; elevated=$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator); mode='READ_ONLY'; probes=[Collections.Generic.List[object]]::new()}
if(Test-Path -LiteralPath $ResultPath){throw 'Use a new inventory output path.'}
function Probe([string]$Name,[scriptblock]$Action){
    try{$data=@(& $Action); $record.probes.Add([ordered]@{name=$Name; at=(Get-Date).ToString('o'); status='OBSERVED'; data=$data})}
    catch{$record.probes.Add([ordered]@{name=$Name; at=(Get-Date).ToString('o'); status='UNAVAILABLE'; error=$_.Exception.Message})}
}
Probe disks {Get-Disk | Select-Object Number,FriendlyName,BusType,HealthStatus,OperationalStatus,IsBoot,IsSystem,Size}
Probe physicalDisks {Get-PhysicalDisk | Select-Object DeviceId,FriendlyName,MediaType,BusType,HealthStatus,OperationalStatus,Size}
foreach($disk in @(Get-PhysicalDisk)){
    $selected=$disk
    Probe ('reliability-disk-'+$disk.DeviceId) {$selected | Get-StorageReliabilityCounter -ErrorAction Stop | Select-Object DeviceId,Temperature,TemperatureMax,Wear,PowerOnHours,ReadErrorsTotal,ReadErrorsUncorrected,WriteErrorsTotal,WriteErrorsUncorrected}
}
Probe smartPrediction {Get-CimInstance -Namespace root\wmi -ClassName MSStorageDriver_FailurePredictStatus -ErrorAction Stop | Select-Object Active,PredictFailure,Reason}
Probe partitions {Get-Partition | Select-Object DiskNumber,PartitionNumber,DriveLetter,Type,Size,IsBoot,IsSystem}
Probe volumes {Get-Volume -DriveLetter C,D | Select-Object DriveLetter,FileSystem,HealthStatus,OperationalStatus,Size,SizeRemaining}
Probe networkAdapters {Get-NetAdapter -IncludeHidden | Select-Object Name,InterfaceDescription,Status,LinkSpeed,HardwareInterface,MediaType,PhysicalMediaType,ifIndex}
Probe networkAddresses {Get-NetIPConfiguration | Select-Object InterfaceAlias,InterfaceIndex,@{n='IPv4';e={$_.IPv4Address.IPAddress}},@{n='Gateway';e={$_.IPv4DefaultGateway.NextHop}}}
Probe networkProfile {Get-NetConnectionProfile | Select-Object Name,InterfaceAlias,NetworkCategory,IPv4Connectivity}
Probe pnpNetwork {Get-PnpDevice -Class Net -PresentOnly | Select-Object Class,FriendlyName,Status,Problem}
Probe pnpProblems {Get-PnpDevice -PresentOnly | Where-Object {$_.Status -ne 'OK'} | Select-Object Class,FriendlyName,Status,Problem}
Probe battery {Get-CimInstance Win32_Battery | Select-Object Name,BatteryStatus,EstimatedRunTime,EstimatedChargeRemaining}
Probe upsDevices {Get-PnpDevice -PresentOnly | Where-Object {$_.Class -eq 'Battery' -or $_.FriendlyName -match '\bUPS\b|Uninterruptible|APC|CyberPower|Eaton'} | Select-Object Class,FriendlyName,Status}
Probe upsServices {Get-Service | Where-Object {$_.DisplayName -match '\bUPS\b|PowerChute|CyberPower|Eaton|WinPower|ViewPower'} | Select-Object Name,DisplayName,Status,StartType}
Probe recentStoragePowerWarnings {
    Get-WinEvent -FilterHashtable @{LogName='System'; StartTime=(Get-Date).AddDays(-7); Level=1,2,3} -ErrorAction Stop |
        Where-Object {$_.ProviderName -in @('disk','Ntfs','Microsoft-Windows-Ntfs','storahci','stornvme','Microsoft-Windows-Kernel-Power','Microsoft-Windows-WHEA-Logger','EventLog')} |
        Select-Object -First 100 TimeCreated,ProviderName,Id,LevelDisplayName
}
$record.completedAt=(Get-Date).ToString('o')
$record | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $ResultPath -Encoding utf8
Write-Output ('Read-only inventory recorded: '+$ResultPath)
