#Requires -Version 7.6
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$ResultPath,
    [ValidateSet('BASELINE','AFTER_SIGNIN','LOCKED','AFTER_UNLOCK','AFTER_BOOT','AFTER_POWER_RECOVERY')][string]$Phase='BASELINE',
    [string]$ExpectedAccount='Neo'
)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
if(Test-Path -LiteralPath $ResultPath){throw 'Use a fresh result path.'}
$who=[Security.Principal.WindowsIdentity]::GetCurrent()
$sessionId=[Diagnostics.Process]::GetCurrentProcess().SessionId
$record=[ordered]@{instruction=128; startedAt=(Get-Date).ToString('o'); phaseLabel=$Phase; phaseLabelProvesTransition=$false; mode='READ_ONLY'; computerName=$env:COMPUTERNAME; identity=$who.Name; sid=$who.User.Value; expectedAccount=$ExpectedAccount; accountMatches=($who.Name -ieq ($env:COMPUTERNAME+'\'+$ExpectedAccount)); processSessionId=$sessionId; probes=[Collections.Generic.List[object]]::new(); transitionQualified=$false; applicationAvailabilityQualified=$false; launchApproved=$false}
function Probe([string]$Name,[scriptblock]$Action){
    try{$value=@(& $Action); $record.probes.Add([ordered]@{name=$Name; at=(Get-Date).ToString('o'); status='OBSERVED'; data=$value})}
    catch{$record.probes.Add([ordered]@{name=$Name; at=(Get-Date).ToString('o'); status='UNAVAILABLE'; error=$_.Exception.Message})}
}
function Native([string]$Exe,[string[]]$Arguments){
    $info=[Diagnostics.ProcessStartInfo]::new(); $info.FileName=$Exe; $info.UseShellExecute=$false; $info.CreateNoWindow=$true; $info.RedirectStandardOutput=$true; $info.RedirectStandardError=$true
    foreach($arg in $Arguments){$info.ArgumentList.Add($arg)}
    $p=[Diagnostics.Process]::new(); $p.StartInfo=$info
    try{
        [void]$p.Start(); $out=$p.StandardOutput.ReadToEndAsync(); $err=$p.StandardError.ReadToEndAsync()
        if(-not $p.WaitForExit(15000)){$p.Kill(); throw 'Read-only command exceeded 15 seconds.'}
        $stdout=$out.GetAwaiter().GetResult().Trim(); $stderr=$err.GetAwaiter().GetResult().Trim()
        if($p.ExitCode -ne 0){throw "$Exe exit $($p.ExitCode): $stderr"}
        return $stdout
    }finally{$p.Dispose()}
}
Probe windowsBoot {Get-CimInstance Win32_OperatingSystem | Select-Object Caption,Version,BuildNumber,LastBootUpTime}
Probe selectedLocalAccount {Get-LocalUser -Name $ExpectedAccount -ErrorAction Stop | Select-Object Name,@{n='SID';e={$_.SID.Value}},Enabled,LastLogon}
Probe administratorMembership {Get-LocalGroupMember -SID S-1-5-32-544 | Select-Object Name,ObjectClass}
Probe terminalSessions {Native 'quser.exe' @()}
Probe currentSessionState {
    if([Runtime.InteropServices.RuntimeInformation]::ProcessArchitecture -ne [Runtime.InteropServices.Architecture]::X64){throw 'WTS prefix reader requires x64.'}
    if(-not ('RowadSession128' -as [type])){
        Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class RowadSession128 {
 [DllImport("wtsapi32.dll", SetLastError=true, CharSet=CharSet.Unicode)]
 public static extern bool WTSQuerySessionInformationW(IntPtr server, int session, int infoClass, out IntPtr buffer, out int bytes);
 [DllImport("wtsapi32.dll")] public static extern void WTSFreeMemory(IntPtr buffer);
}
'@
    }
    $buffer=[IntPtr]::Zero; $bytes=0
    try{
        if(-not [RowadSession128]::WTSQuerySessionInformationW([IntPtr]::Zero,$sessionId,25,[ref]$buffer,[ref]$bytes)){throw ('WTS query error '+[Runtime.InteropServices.Marshal]::GetLastWin32Error())}
        if($bytes -lt 20 -or [Runtime.InteropServices.Marshal]::ReadInt32($buffer,0) -ne 1){throw 'Unexpected WTSINFOEX prefix.'}
        # x64 WTSINFOEX: DWORD Level, aligned union at byte 8; level-one prefix.
        $returnedSession=[Runtime.InteropServices.Marshal]::ReadInt32($buffer,8)
        $state=[Runtime.InteropServices.Marshal]::ReadInt32($buffer,12)
        $flags=[Runtime.InteropServices.Marshal]::ReadInt32($buffer,16)
        if($returnedSession -ne $sessionId -or $flags -notin @(0,1)){throw 'WTS session state is not an established lock/unlock state.'}
        [ordered]@{sessionId=$returnedSession; connectionStateCode=$state; sessionFlags=$flags; lockState=$(if($flags -eq 0){'LOCKED'}else{'UNLOCKED'}); source='WTSInfoEx level 1, Windows 10+'}
    }finally{if($buffer -ne [IntPtr]::Zero){[RowadSession128]::WTSFreeMemory($buffer)}}
}
Probe dockerProcesses {
    Get-CimInstance Win32_Process -Filter "Name='Docker Desktop.exe' OR Name='com.docker.backend.exe'" | ForEach-Object {
        $owner=Invoke-CimMethod -InputObject $_ -MethodName GetOwner
        [ordered]@{name=$_.Name; processId=$_.ProcessId; sessionId=$_.SessionId; createdAt=$_.CreationDate; ownerReturnCode=$owner.ReturnValue; owner=$(if($owner.ReturnValue -eq 0){$owner.Domain+'\'+$owner.User}else{$null})}
    }
}
Probe desktopSettings {
    $path=Join-Path $env:APPDATA 'Docker\settings-store.json'
    $settings=Get-Content -LiteralPath $path -Raw | ConvertFrom-Json
    $settings | Select-Object AutoStart,WslEngineEnabled,SettingsVersion
}
Probe autoLogonMetadata {
    $key=Get-Item -LiteralPath 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Winlogon'
    [ordered]@{autoAdminLogon=$key.GetValue('AutoAdminLogon',$null); forceAutoLogon=$key.GetValue('ForceAutoLogon',$null); defaultPasswordValuePresent=($key.GetValueNames() -contains 'DefaultPassword'); passwordValueRead=$false; lsaSecretsInspected=$false}
}
Probe dockerRelatedTasks {
    Get-ScheduledTask | Where-Object {$_.TaskName -match 'Docker|Rowad' -or @($_.Actions | Where-Object {$property=$_.PSObject.Properties['Execute']; $null -ne $property -and $property.Value -match 'Docker|Rowad'}).Count -gt 0} |
        Select-Object TaskName,TaskPath,State,@{n='UserId';e={$_.Principal.UserId}},@{n='LogonType';e={$_.Principal.LogonType}},@{n='RunLevel';e={$_.Principal.RunLevel}}
}
Probe dockerServices {Get-Service com.docker.service,LanmanServer | Select-Object Name,Status,StartType}
Probe engineEndpoint {Native 'docker.exe' @('--context','desktop-linux','context','inspect','desktop-linux','--format','{{json .Endpoints.docker.Host}}') | ConvertFrom-Json}
Probe engine {
    $endpoint=Native 'docker.exe' @('--context','desktop-linux','context','inspect','desktop-linux','--format','{{json .Endpoints.docker.Host}}') | ConvertFrom-Json
    if($endpoint -ne 'npipe:////./pipe/dockerDesktopLinuxEngine'){throw 'Not the expected local Desktop engine; no remote probe performed.'}
    Native 'docker.exe' @('--context','desktop-linux','info','--format','{{json .}}') | ConvertFrom-Json | Select-Object ServerVersion,OSType,Architecture,NCPU,MemTotal,ContainersRunning
}
Probe rowadContainers {Native 'docker.exe' @('--context','desktop-linux','ps','-a','--filter','label=com.docker.compose.project=rowad','--format','{{json .}}')}
Probe installationPresence {[ordered]@{installationMarkerExists=(Test-Path -LiteralPath 'C:\RowadData\config\installation.json'); appRootExists=(Test-Path -LiteralPath 'C:\RowadApp'); appConfigOrSecretsRead=$false}}
Probe listeners {Get-NetTCPConnection -State Listen | Where-Object {$_.LocalPort -in @(443,8443,8080,5432,9090)} | Select-Object LocalAddress,LocalPort,OwningProcess}
$record.status='OBSERVATION_ONLY_TRANSITION_MATRIX_NOT_QUALIFIED'
$record.completedAt=(Get-Date).ToString('o')
$record | ConvertTo-Json -Depth 15 | Set-Content -LiteralPath $ResultPath -Encoding utf8
Write-Output ('Read-only session observation saved; no transition/application PASS inferred: '+$ResultPath)
