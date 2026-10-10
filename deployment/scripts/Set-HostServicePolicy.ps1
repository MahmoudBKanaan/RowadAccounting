#Requires -Version 7.6
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$ResultPath,
    [switch]$Apply
)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
if (-not $IsWindows -or -not [Environment]::Is64BitProcess) { throw 'Windows x64 PowerShell 7.6+ required.' }
$stage='C:\RowadHostSetup-125'
$full=[IO.Path]::GetFullPath($ResultPath)
if ([IO.Path]::GetDirectoryName($full) -ne $stage -or (Test-Path -LiteralPath $full)) { throw 'Use a new result file directly inside the protected host-125 staging directory.' }
$cursor=$stage
while($cursor) {
    if (-not(Test-Path -LiteralPath $cursor -PathType Container) -or ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'Staging path is missing or linked.' }
    $parent=Split-Path -Parent $cursor
    if(-not $parent -or $parent -eq $cursor){break};$cursor=$parent
}
$identity=[Security.Principal.WindowsIdentity]::GetCurrent()
$elevated=([Security.Principal.WindowsPrincipal]::new($identity)).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if($Apply -and -not $elevated){throw 'Administrator elevation required; no policy changes performed.'}
$record=[ordered]@{instruction=125;startedAt=(Get-Date).ToString('o');computerName=$env:COMPUTERNAME;identity=$identity.Name;elevated=$elevated;mode=$(if($Apply){'APPLY'}else{'READ_ONLY'});status='RUNNING';commands=[Collections.Generic.List[object]]::new();checks=[Collections.Generic.List[object]]::new();maintenance=[ordered]@{day='Friday';start='06:00';end='08:00';timezone='Asia/Riyadh';ownerSelected=$true;execution='Operator-controlled; no automatic reboot task'};changes=[Collections.Generic.List[string]]::new();rebootPerformed=$false;updatesInstalled=$false;screenLockPolicyChanged=$false;launchApproved=$false}
function Save { $record|ConvertTo-Json -Depth 16|Set-Content -LiteralPath $full -Encoding utf8 }
function Native([string]$Name,[string]$Exe,[string[]]$Arguments,[switch]$TolerateFailure) {
    $start=[Diagnostics.ProcessStartInfo]::new()
    $start.FileName=Join-Path "$env:WINDIR\System32" $Exe
    $start.UseShellExecute=$false;$start.CreateNoWindow=$true
    $start.RedirectStandardOutput=$true;$start.RedirectStandardError=$true
    foreach($argument in $Arguments){$start.ArgumentList.Add($argument)}
    $process=[Diagnostics.Process]::new();$process.StartInfo=$start
    try{
        [void]$process.Start();$out=$process.StandardOutput.ReadToEndAsync();$err=$process.StandardError.ReadToEndAsync()
        if(-not $process.WaitForExit(45000)){$process.Kill();throw "Native probe timed out: $Name"}
        $result=[ordered]@{name=$Name;at=(Get-Date).ToString('o');exe=$Exe;arguments=$Arguments;exitCode=$process.ExitCode;stdout=$out.GetAwaiter().GetResult().Trim();stderr=$err.GetAwaiter().GetResult().Trim()}
        $record.commands.Add($result);Save
        if($process.ExitCode -ne 0 -and -not $TolerateFailure){throw "Native step failed: $Name (exit $($process.ExitCode))"}
        return $result
    }finally{$process.Dispose()}
}
function Values([string]$Path) {
    $values=[ordered]@{}
    if(Test-Path -LiteralPath $Path){
        $item=Get-ItemProperty -LiteralPath $Path
        foreach($property in $item.PSObject.Properties){if($property.Name -notmatch '^PS'){ $values[$property.Name]=$property.Value }}
    }
    return $values
}
function LockState {
    $machine=Values 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\System'
    $desktop=Values ('Registry::HKEY_USERS\'+$identity.User.Value+'\Control Panel\Desktop')
    $policy=Values ('Registry::HKEY_USERS\'+$identity.User.Value+'\Software\Policies\Microsoft\Windows\Control Panel\Desktop')
    $state=[ordered]@{observedUserSid=$identity.User.Value;machine=[ordered]@{};userDesktop=[ordered]@{};userPolicy=[ordered]@{}}
    foreach($key in @('InactivityTimeoutSecs','DisableLockWorkstation')){$state.machine[$key]=[ordered]@{present=$machine.Contains($key);value=$machine[$key]}}
    foreach($key in @('ScreenSaveActive','ScreenSaverIsSecure','ScreenSaveTimeOut','SCRNSAVE.EXE')){
        $state.userDesktop[$key]=[ordered]@{present=$desktop.Contains($key);value=$desktop[$key]}
        $state.userPolicy[$key]=[ordered]@{present=$policy.Contains($key);value=$policy[$key]}
    }
    return $state
}
function Snapshot([string]$Label) {
    $power=[ordered]@{}
    foreach($entry in @(
        @('sleep','SUB_SLEEP','29f6c1db-86da-48c5-9fdb-f2b67b1f44da'),
        @('unattendedSleep','SUB_SLEEP','7bc4a2f9-d8fc-4469-b07b-33eb785aaca0'),
        @('hibernateTimer','SUB_SLEEP','9d7815a6-7ee4-497e-8888-515a05f02364'),
        @('hybridSleep','SUB_SLEEP','94ac6d29-73ce-41a6-809f-6363ba21b47e'),
        @('display','SUB_VIDEO','3c0bc021-c8a8-4e07-a973-6b14cbcb2b7e'))){
        $query=Native ($Label+'-'+$entry[0]) 'powercfg.exe' @('/qh','SCHEME_CURRENT',$entry[1],$entry[2])
        $ac=[regex]::Match($query.stdout,'Current AC Power Setting Index:\s*0x([0-9a-fA-F]+)')
        $dc=[regex]::Match($query.stdout,'Current DC Power Setting Index:\s*0x([0-9a-fA-F]+)')
        if(-not $ac.Success -or -not $dc.Success){throw 'Power setting readback cannot be parsed; no success inferred from missing data.'}
        $power[$entry[0]]=[ordered]@{ac=[Convert]::ToUInt32($ac.Groups[1].Value,16);dc=[Convert]::ToUInt32($dc.Groups[1].Value,16)}
    }
    $timeStatus=Native ($Label+'-time-status') 'w32tm.exe' @('/query','/status','/verbose') -TolerateFailure
    $leap=[regex]::Match($timeStatus.stdout,'Leap Indicator:\s*(\d+)')
    $stratum=[regex]::Match($timeStatus.stdout,'Stratum:\s*(\d+)')
    $age=[regex]::Match($timeStatus.stdout,'Time since Last Good Sync Time:\s*([0-9.]+)s')
    $source=[regex]::Match($timeStatus.stdout,'(?m)^Source:\s*(.+)$')
    $service=Get-Service W32Time
    return [ordered]@{
        at=(Get-Date).ToString('o');timezone=(Get-TimeZone|Select-Object Id,DisplayName,BaseUtcOffset,SupportsDaylightSavingTime)
        power=$power;activePowerScheme=(Native ($Label+'-active-scheme') 'powercfg.exe' @('/getactivescheme')).stdout
        sleepStates=(Native ($Label+'-sleep-states') 'powercfg.exe' @('/a')).stdout
        hiberbootPreference=(Values 'HKLM:\SYSTEM\CurrentControlSet\Control\Session Manager\Power')['HiberbootEnabled']
        time=[ordered]@{statusExitCode=$timeStatus.exitCode;statusRaw=$timeStatus.stdout;source=$(if($source.Success){$source.Groups[1].Value.Trim()}else{$null});leapIndicator=$(if($leap.Success){[int]$leap.Groups[1].Value}else{$null});stratum=$(if($stratum.Success){[int]$stratum.Groups[1].Value}else{$null});lastGoodSyncAgeSeconds=$(if($age.Success){[double]::Parse($age.Groups[1].Value,[Globalization.CultureInfo]::InvariantCulture)}else{$null});serviceStatus=$service.Status.ToString();serviceStartType=$service.StartType.ToString();parameters=(Values 'HKLM:\SYSTEM\CurrentControlSet\Services\W32Time\Parameters')}
        updatePolicy=(Values 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\WindowsUpdate');automaticUpdatePolicy=(Values 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\WindowsUpdate\AU');lock=(LockState)
    }
}
function Check([string]$Name,[bool]$Condition){$record.checks.Add([ordered]@{name=$Name;passed=$Condition});Save}
$mutex=$null;$owned=$false
try{
    $record.before=Snapshot before
    $record.networkTimeProbe=Native 'before-ntp-offset' 'w32tm.exe' @('/stripchart','/computer:time.windows.com','/samples:5','/dataonly') -TolerateFailure
    if(-not $Apply){$record.status='READ_ONLY_CAPTURED';Save;return}
    if((Get-CimInstance Win32_ComputerSystem).PartOfDomain){throw 'Domain member: preserve domain time/update management and use its administrator.'}
    if(Test-Path -LiteralPath 'C:\Windows\System32\GroupPolicy\Machine\Registry.pol'){throw 'Existing local Group Policy requires reconciliation before registry fallback.'}
    if((Test-Path -LiteralPath 'HKLM:\SOFTWARE\Policies\Microsoft\Power\PowerSettings') -or
        $record.before.updatePolicy.Count -gt 0 -or $record.before.automaticUpdatePolicy.Count -gt 0){throw 'Existing managed power/update policy requires review; no silent policy override.'}
    $mutex=[Threading.Mutex]::new($false,'Global\RowadBackupRestore')
    try{$owned=$mutex.WaitOne(0)}catch [Threading.AbandonedMutexException]{$mutex.ReleaseMutex();throw 'Abandoned maintenance state requires review.'}
    if(-not $owned){throw 'Another backup/restore/maintenance operation is active.'}
    if((Get-TimeZone).Id -ne 'Arab Standard Time'){Set-TimeZone -Id 'Arab Standard Time';$record.changes.Add('Timezone set to Arab Standard Time')}
    foreach($supply in @('ac','dc')){
        foreach($setting in @('standby-timeout','hibernate-timeout')){[void](Native ('set-'+$setting+'-'+$supply) 'powercfg.exe' @('/change',($setting+'-'+$supply),'0'))}
        foreach($setting in @('7bc4a2f9-d8fc-4469-b07b-33eb785aaca0','94ac6d29-73ce-41a6-809f-6363ba21b47e')){[void](Native ('set-'+$supply+'-'+$setting) 'powercfg.exe' @(('/set'+$supply+'valueindex'),'SCHEME_CURRENT','SUB_SLEEP',$setting,'0'))}
    }
    [void](Native 'disable-hibernation' 'powercfg.exe' @('/hibernate','off'))
    [void](Native 'activate-updated-scheme' 'powercfg.exe' @('/setactive','SCHEME_CURRENT'))
    $record.changes.Add('Current plan AC/DC idle sleep, unattended sleep, hybrid sleep and hibernate timers disabled; hibernation globally disabled')
    Set-Service W32Time -StartupType Automatic
    Start-Service W32Time
    [void](Native 'configure-time-client' 'w32tm.exe' @('/config','/manualpeerlist:time.windows.com,0x8','/syncfromflags:manual','/update'))
    $record.changes.Add('Windows Time Automatic; standalone Microsoft NTP client selected')
    $record.resync=Native 'resynchronize' 'w32tm.exe' @('/resync','/rediscover') -TolerateFailure
    $wu='HKLM:\SOFTWARE\Policies\Microsoft\Windows\WindowsUpdate'
    $au=$wu+'\AU'
    [void](New-Item -Path $wu -Force)
    [void](New-Item -Path $au -Force)
    foreach($entry in @(@($au,'NoAutoUpdate',0),@($au,'AUOptions',2),@($wu,'SetActiveHours',1),@($wu,'ActiveHoursStart',8),@($wu,'ActiveHoursEnd',23))){[void](New-ItemProperty -LiteralPath $entry[0] -Name $entry[1] -PropertyType DWord -Value $entry[2] -Force)}
    $record.changes.Add('Standalone documented Windows Update notification policy; active hours 08:00-23:00; operator window Friday 06:00-08:00')
    # No reboot/update installer, auto-logon, screen-lock or display-timeout write.
    Start-Sleep -Seconds 3
    $record.after=Snapshot after
    $after=$record.after
    Check riyadhTimezone ($after.timezone.Id -eq 'Arab Standard Time')
    foreach($setting in @('sleep','unattendedSleep','hibernateTimer','hybridSleep')){Check ($setting+'DisabledAcDc') ($after.power[$setting].ac -eq 0 -and $after.power[$setting].dc -eq 0)}
    Check hibernationUnavailable ($after.sleepStates -match 'Hibernation has not been enabled')
    Check displayTimeoutUnchanged (($record.before.power.display|ConvertTo-Json -Compress) -eq ($after.power.display|ConvertTo-Json -Compress))
    Check screenLockUnchanged (($record.before.lock|ConvertTo-Json -Depth 6 -Compress) -eq ($after.lock|ConvertTo-Json -Depth 6 -Compress))
    Check timeServiceAutomaticRunning ($after.time.serviceStartType -eq 'Automatic' -and $after.time.serviceStatus -eq 'Running')
    Check timeSynchronized ($after.time.leapIndicator -eq 0 -and $after.time.stratum -ge 1 -and $after.time.stratum -lt 16 -and $null -ne $after.time.lastGoodSyncAgeSeconds -and $after.time.lastGoodSyncAgeSeconds -le 300 -and $after.time.source -notmatch 'Local CMOS|Free-running' -and -not [string]::IsNullOrWhiteSpace($after.time.source))
    Check updatesEnabledNotifyControlled ($after.automaticUpdatePolicy['NoAutoUpdate'] -eq 0 -and $after.automaticUpdatePolicy['AUOptions'] -eq 2)
    Check activeHoursConfigured ($after.updatePolicy['SetActiveHours'] -eq 1 -and $after.updatePolicy['ActiveHoursStart'] -eq 8 -and $after.updatePolicy['ActiveHoursEnd'] -eq 23)
    if(@($record.checks|Where-Object{-not $_.passed}).Count){$record.status='INCOMPLETE_READBACK'}else{$record.status='CONFIGURED_READBACK_PASS'}
}catch{$record.status='INCOMPLETE';$record.error=$_.Exception.Message}
finally{
    if($owned){$mutex.ReleaseMutex()};if($mutex){$mutex.Dispose()}
    $record.completedAt=(Get-Date).ToString('o');Save
}
Write-Output "$($record.status): $full"
if($record.status -notin @('CONFIGURED_READBACK_PASS','READ_ONLY_CAPTURED')){exit 1}
