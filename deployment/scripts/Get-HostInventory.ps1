[CmdletBinding()]
param([Parameter(Mandatory)][string]$ResultPath, [string]$ProductionHostConfirmation)
# Read-only host probes. Does not start Docker/WSL, search/install updates,
# change networking/power settings, or read application credentials.
$ErrorActionPreference = 'Stop'
$inventory = [ordered]@{
    schemaVersion = 1
    instruction = 121
    startedAt = (Get-Date).ToString('o')
    computerName = $env:COMPUTERNAME
    productionHostConfirmation = $ProductionHostConfirmation
    physicalUpsConfirmation = $null
    elevated = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    probes = [ordered]@{}
}
function Read-Probe([string]$Name, [string]$Command, [scriptblock]$Action) {
    $stamp = (Get-Date).ToString('o')
    try {
        $captured = @(& $Action 2>&1)
        $probeErrors = @($captured | Where-Object { $_ -is [System.Management.Automation.ErrorRecord] })
        $value = @($captured | Where-Object { $_ -isnot [System.Management.Automation.ErrorRecord] })
        if ($probeErrors.Count) {
            $inventory.probes[$Name] = [ordered]@{ collectedAt = $stamp; command = $Command; status = 'unavailable'; errors = @($probeErrors | ForEach-Object { $_.Exception.Message }); partialData = $value }
        } else {
            $inventory.probes[$Name] = [ordered]@{ collectedAt = $stamp; command = $Command; status = 'collected'; data = $value }
        }
    } catch {
        $inventory.probes[$Name] = [ordered]@{ collectedAt = $stamp; command = $Command; status = 'unavailable'; error = $_.Exception.Message }
    }
}
function Read-Native([string]$Name, [string]$Executable, [string[]]$Arguments, [int]$TimeoutSeconds = 15) {
    Read-Probe $Name "$Executable $($Arguments -join ' ')" {
        $start = [Diagnostics.ProcessStartInfo]::new()
        $start.FileName = $Executable
        foreach ($arg in $Arguments) { $start.ArgumentList.Add($arg) }
        $start.UseShellExecute = $false
        $start.CreateNoWindow = $true
        $start.RedirectStandardOutput = $true
        $start.RedirectStandardError = $true
        $process = [Diagnostics.Process]::new()
        $process.StartInfo = $start
        try {
            [void]$process.Start()
            $stdout = $process.StandardOutput.ReadToEndAsync()
            $stderr = $process.StandardError.ReadToEndAsync()
            if (-not $process.WaitForExit($TimeoutSeconds * 1000)) {
                $process.Kill()
                throw "Read-only probe exceeded ${TimeoutSeconds}s; probe process terminated."
            }
            $outText = $stdout.GetAwaiter().GetResult().Replace([string][char]0, '').Trim()
            $errText = $stderr.GetAwaiter().GetResult().Replace([string][char]0, '').Trim()
            [ordered]@{ exitCode = $process.ExitCode; successful = ($process.ExitCode -eq 0 -and $errText -notmatch 'Error response from daemon'); stdout = $outText; stderr = $errText }
        } finally { $process.Dispose() }
    }
}
Read-Probe os 'Win32_OperatingSystem + CurrentVersion registry (selected fields)' {
    Get-CimInstance Win32_OperatingSystem | Select-Object Caption,Version,BuildNumber,OSArchitecture,InstallDate,LastBootUpTime,TotalVisibleMemorySize,FreePhysicalMemory
    Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion' | Select-Object ProductName,EditionID,DisplayVersion,CurrentBuild,UBR,InstallationType
}
Read-Probe hardware 'Win32_ComputerSystem/Processor/PhysicalMemory/BIOS (no serial numbers)' {
    Get-CimInstance Win32_ComputerSystem | Select-Object Manufacturer,Model,TotalPhysicalMemory,HypervisorPresent
    Get-CimInstance Win32_Processor | Select-Object Name,NumberOfCores,NumberOfLogicalProcessors,VirtualizationFirmwareEnabled,VMMonitorModeExtensions,SecondLevelAddressTranslationExtensions
    Get-CimInstance Win32_PhysicalMemory | Select-Object BankLabel,Capacity,Speed,ConfiguredClockSpeed,Manufacturer
    Get-CimInstance Win32_BIOS | Select-Object Manufacturer,SMBIOSBIOSVersion,ReleaseDate
}
Read-Probe hotfixes 'Get-HotFix (selected fields; inventory only)' { Get-HotFix | Select-Object HotFixID,Description,InstalledOn }
Read-Probe windowsLicensing 'SoftwareLicensingProduct Windows/ESU (no keys or activation identifiers)' {
    Get-CimInstance SoftwareLicensingProduct -Filter "ApplicationID='55c92734-d682-4d71-983e-d6ec3f16059f'" | Where-Object { $_.LicenseStatus -ne 0 -or $_.Name -match 'ESU|Extended Security' } | Select-Object Name,Description,LicenseStatus,GracePeriodRemaining
}
Read-Probe updateHistory 'Microsoft.Update.Session QueryHistory only; no Search/Download/Install' {
    $session = New-Object -ComObject Microsoft.Update.Session
    $searcher = $session.CreateUpdateSearcher()
    $count = $searcher.GetTotalHistoryCount()
    [pscustomobject]@{ totalHistoryCount = $count }
    if ($count -gt 0) { $searcher.QueryHistory(0, [Math]::Min(30,$count)) | Select-Object Date,Title,Operation,ResultCode,HResult }
}
Read-Probe pendingReboot 'CBS/WU reboot registry markers and pending file rename presence' {
    [pscustomobject]@{
        cbsRebootPending = Test-Path 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Component Based Servicing\RebootPending'
        windowsUpdateRebootRequired = Test-Path 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\WindowsUpdate\Auto Update\RebootRequired'
        pendingFileRenamePresent = $null -ne (Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Control\Session Manager').PendingFileRenameOperations
    }
}
Read-Probe services 'Get-Service selected Windows Update, Docker, WSL and virtualization services' {
    Get-Service -Name wuauserv,BITS,UsoSvc,W32Time,'com.docker.service',WslService,LxssManager,vmcompute,hns,LanmanServer -ErrorAction SilentlyContinue | Select-Object Name,@{n='Status';e={$_.Status.ToString()}},@{n='StartType';e={$_.StartType.ToString()}}
}
Read-Probe disks 'Get-Disk (no serial/unique identifiers)' { Get-Disk | Select-Object Number,FriendlyName,BusType,Size,PartitionStyle,IsBoot,IsSystem,IsOffline,IsReadOnly,HealthStatus,OperationalStatus }
Read-Probe physicalDisks 'Get-PhysicalDisk (no serial numbers)' { Get-PhysicalDisk | Select-Object FriendlyName,DeviceId,MediaType,BusType,Size,HealthStatus,OperationalStatus }
Read-Probe reliability 'Get-PhysicalDisk | Get-StorageReliabilityCounter, individually captured' {
    foreach ($disk in Get-PhysicalDisk) {
        try { [pscustomobject]@{ disk = $disk.FriendlyName; status = 'collected'; counters = ($disk | Get-StorageReliabilityCounter -ErrorAction Stop | Select-Object Temperature,TemperatureMax,Wear,PowerOnHours,ReadErrorsTotal,ReadErrorsUncorrected,WriteErrorsTotal,WriteErrorsUncorrected) } }
        catch { [pscustomobject]@{ disk = $disk.FriendlyName; status = 'unavailable'; error = $_.Exception.Message } }
    }
}
Read-Probe volumes 'Get-Volume capacity/health' { Get-Volume | Select-Object DriveLetter,DriveType,FileSystemType,Size,SizeRemaining,HealthStatus,OperationalStatus }
Read-Probe partitions 'Get-Partition disk/letter mapping' { Get-Partition | Select-Object DiskNumber,PartitionNumber,DriveLetter,Size,Type }
Read-Probe smartPrediction 'MSStorageDriver_FailurePredictStatus (no device identifiers)' { Get-CimInstance -Namespace root/wmi -ClassName MSStorageDriver_FailurePredictStatus | Select-Object Active,PredictFailure,Reason }
Read-Probe optionalFeatures 'Get-WindowsOptionalFeature -Online selected virtualization features' {
    Get-WindowsOptionalFeature -Online | Where-Object FeatureName -match 'Hyper-V|VirtualMachinePlatform|Subsystem-Linux|HypervisorPlatform' | Select-Object FeatureName,@{n='State';e={$_.State.ToString()}}
}
Read-Probe secureBoot 'Confirm-SecureBootUEFI' { [pscustomobject]@{ enabled = Confirm-SecureBootUEFI } }
Read-Probe optionalFeaturesCim 'Win32_OptionalFeature read-only fallback; 1=enabled, 2=disabled' {
    Get-CimInstance Win32_OptionalFeature | Where-Object Name -match 'Hyper-V|VirtualMachinePlatform|Subsystem-Linux|HypervisorPlatform' | Select-Object Name,InstallState
}
Read-Probe secureBootRegistry 'SecureBoot State registry fallback (not a firmware attestation)' {
    Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Control\SecureBoot\State' | Select-Object UEFISecureBootEnabled
}
Read-Probe wslConfig 'Current user .wslconfig resource keys only' {
    $path = Join-Path $env:USERPROFILE '.wslconfig'
    [pscustomobject]@{ path = $path; exists = Test-Path -LiteralPath $path; resourceSettings = @(if (Test-Path -LiteralPath $path) { Get-Content -LiteralPath $path | Where-Object { $_ -match '^\s*(\[.*\]|memory\s*=|processors\s*=|swap\s*=|nestedVirtualization\s*=|autoMemoryReclaim\s*=)' } }) }
}
Read-Probe wslDistributions 'HKCU Lxss distro version and VHDX metadata (does not start distros)' {
    if (Test-Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Lxss') {
        Get-ChildItem 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Lxss' | ForEach-Object {
            $entry = Get-ItemProperty $_.PSPath
            [pscustomobject]@{ name = $entry.DistributionName; version = $entry.Version; basePath = $entry.BasePath; vhdx = @(Get-ChildItem -LiteralPath $entry.BasePath -Filter '*.vhdx' -ErrorAction SilentlyContinue | Select-Object FullName,Length,LastWriteTime) }
        }
    }
}
Read-Native wslVersion wsl.exe @('--version')
Read-Native wslStatus wsl.exe @('--status')
Read-Native wslList wsl.exe @('--list','--verbose')
Read-Probe dockerDesktop 'Docker Desktop.exe file version and running process names' {
    $exe = Join-Path $env:ProgramFiles 'Docker\Docker\Docker Desktop.exe'
    [pscustomobject]@{ executable = $exe; exists = Test-Path -LiteralPath $exe; version = $(if (Test-Path -LiteralPath $exe) {(Get-Item -LiteralPath $exe).VersionInfo.ProductVersion}); runningProcesses = @(Get-Process -Name 'Docker Desktop','com.docker.backend' -ErrorAction SilentlyContinue | Select-Object ProcessName,Id) }
}
Read-Probe dockerSettings 'Selected Docker Desktop settings only; no credentials/proxy values' {
    $path = Join-Path $env:APPDATA 'Docker\settings-store.json'
    if (Test-Path -LiteralPath $path) {
        Get-Content -LiteralPath $path -Raw | ConvertFrom-Json | Select-Object WslEngineEnabled,UseWindowsContainers,MemoryMiB,Cpus,SwapMiB,DiskSizeMiB,DataFolder,AutoStart
    }
}
Read-Probe dockerVhdx 'Current-user Docker WSL virtual-disk file metadata only' {
    $path = Join-Path $env:LOCALAPPDATA 'Docker\wsl'
    [pscustomobject]@{ path = $path; exists = Test-Path -LiteralPath $path; files = @(if (Test-Path -LiteralPath $path) { Get-ChildItem -LiteralPath $path -Filter '*.vhdx' -Recurse | Select-Object FullName,Length,LastWriteTime }) }
}
$docker = Get-Command docker.exe -ErrorAction SilentlyContinue
if ($docker) {
    Read-Native dockerVersion $docker.Source @('version','--format','{{json .}}')
    Read-Native composeVersion $docker.Source @('compose','version')
    Read-Native dockerContext $docker.Source @('context','show')
    Read-Native dockerInfo $docker.Source @('info','--format','{"OSType":{{json .OSType}},"Architecture":{{json .Architecture}},"ServerVersion":{{json .ServerVersion}},"NCPU":{{json .NCPU}},"MemTotal":{{json .MemTotal}},"Driver":{{json .Driver}},"DockerRootDir":{{json .DockerRootDir}},"OperatingSystem":{{json .OperatingSystem}},"KernelVersion":{{json .KernelVersion}},"SecurityOptions":{{json .SecurityOptions}}}')
}
Read-Probe networkAdapters 'Get-NetAdapter selected status/link fields (no MAC)' { Get-NetAdapter | Select-Object Name,InterfaceDescription,Status,LinkSpeed,HardwareInterface }
Read-Probe networkAddresses 'Get-NetIPAddress IPv4 addressing' { Get-NetIPAddress -AddressFamily IPv4 | Select-Object InterfaceAlias,InterfaceIndex,IPAddress,PrefixLength,PrefixOrigin,SuffixOrigin,AddressState }
Read-Probe networkConfiguration 'Get-NetIPConfiguration selected LAN/gateway/DNS fields' { Get-NetIPConfiguration | Select-Object InterfaceAlias,InterfaceIndex,@{n='IPv4';e={$_.IPv4Address.IPAddress}},@{n='Gateway';e={$_.IPv4DefaultGateway.NextHop}},@{n='DNS';e={$_.DNSServer.ServerAddresses}} }
Read-Probe networkProfiles 'Get-NetConnectionProfile' { Get-NetConnectionProfile | Select-Object InterfaceAlias,@{n='NetworkCategory';e={$_.NetworkCategory.ToString()}},@{n='IPv4Connectivity';e={$_.IPv4Connectivity.ToString()}},@{n='IPv6Connectivity';e={$_.IPv6Connectivity.ToString()}} }
Read-Probe networkDhcp 'Get-NetIPInterface IPv4' { Get-NetIPInterface -AddressFamily IPv4 | Select-Object InterfaceAlias,@{n='Dhcp';e={$_.Dhcp.ToString()}},ConnectionState,InterfaceMetric }
Read-Probe defaultRoute 'Get-NetRoute IPv4 default route' { Get-NetRoute -AddressFamily IPv4 -DestinationPrefix '0.0.0.0/0' | Select-Object InterfaceAlias,NextHop,RouteMetric }
Read-Probe firewallProfiles 'Get-NetFirewallProfile effective ActiveStore profile defaults' { Get-NetFirewallProfile -PolicyStore ActiveStore | Select-Object Name,Enabled,DefaultInboundAction,DefaultOutboundAction,AllowInboundRules,AllowLocalFirewallRules }
Read-Probe rowadFirewallRules 'ActiveStore firewall rules named Rowad (not an exhaustive firewall audit)' { Get-NetFirewallRule -PolicyStore ActiveStore -ErrorAction Stop | Where-Object DisplayName -match 'Rowad' | Select-Object DisplayName,Enabled,Direction,Action,Profile }
Read-Probe hostDirectories 'Expected production directory presence only; no file/secret contents' {
    foreach ($path in @('C:\RowadData','C:\RowadApp')) { [pscustomobject]@{ path = $path; exists = Test-Path -LiteralPath $path } }
}
Read-Probe relevantListeners 'Get-NetTCPConnection Listen, relevant app/database ports only' {
    Get-NetTCPConnection -State Listen | Where-Object LocalPort -in 443,8443,8080,5432,9090 | Select-Object LocalAddress,LocalPort,@{n='Process';e={(Get-Process -Id $_.OwningProcess -ErrorAction SilentlyContinue).ProcessName}}
}
Read-Probe batteries 'Win32_Battery (no result does not establish UPS absence)' { Get-CimInstance Win32_Battery | Select-Object Name,BatteryStatus,EstimatedChargeRemaining,EstimatedRunTime }
Read-Probe upsCim 'Win32_UninterruptiblePowerSupply (class may not be implemented)' { Get-CimInstance Win32_UninterruptiblePowerSupply | Select-Object Name,Status,BatteryInstalled,EstimatedRunTime }
Read-Probe upsPnp 'UPS-named present PnP devices only' { Get-PnpDevice -PresentOnly | Where-Object FriendlyName -match '\bUPS\b|Uninterruptible' | Select-Object Class,FriendlyName,Status }
Read-Native activePowerScheme powercfg.exe @('/getactivescheme')
Read-Native sleepStates powercfg.exe @('/a')
Read-Native sleepPolicy powercfg.exe @('/query','SCHEME_CURRENT','SUB_SLEEP')
Read-Probe timezone 'Get-TimeZone' { Get-TimeZone | Select-Object Id,DisplayName,BaseUtcOffset }
Read-Native timeSynchronization w32tm.exe @('/query','/status')
$inventory.completedAt = (Get-Date).ToString('o')
$inventory | ConvertTo-Json -Depth 15 | Set-Content -LiteralPath $ResultPath -Encoding utf8
Write-Output "Saved read-only inventory: $ResultPath"
$inventory.probes.GetEnumerator() | ForEach-Object { [pscustomobject]@{ probe = $_.Key; status = $_.Value.status } } | Format-Table -AutoSize
