[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][switch]$LanAndRouterVerified,
    [switch]$ValidateOnly,
    [string]$ResultPath
)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'Production-FirewallPolicy.ps1')
if(-not $LanAndRouterVerified){throw 'Verify exclusive host allocation, controlled 192.168.1.0/24 LAN and absence of WAN forwarding/UPnP first.'}
if($ResultPath -and ([IO.Path]::GetExtension($ResultPath) -ne '.json' -or (Test-Path -LiteralPath $ResultPath))){throw 'Use a fresh JSON result path; existing host configuration/evidence cannot be overwritten.'}
$identity=[Security.Principal.WindowsIdentity]::GetCurrent()
if(-not ([Security.Principal.WindowsPrincipal]::new($identity)).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)){throw 'Run from an elevated PowerShell session; no firewall/profile changes were made.'}
$address=@(Get-NetIPAddress -IPAddress '192.168.1.3' -AddressFamily IPv4 -ErrorAction Stop)
if($address.Count -ne 1){throw 'Exactly one selected production host address is required.'}
$adapter=Get-NetAdapter -InterfaceIndex $address[0].InterfaceIndex -ErrorAction Stop
$profile=Get-NetConnectionProfile -InterfaceIndex $address[0].InterfaceIndex -ErrorAction Stop
$profiles=Get-NetFirewallProfile -PolicyStore ActiveStore -ErrorAction Stop
function Read-Rule($rule) {
    $port=$rule|Get-NetFirewallPortFilter -ErrorAction Stop
    $addr=$rule|Get-NetFirewallAddressFilter -ErrorAction Stop
    $iface=$rule|Get-NetFirewallInterfaceFilter -ErrorAction Stop
    $app=$rule|Get-NetFirewallApplicationFilter -ErrorAction Stop
    $service=$rule|Get-NetFirewallServiceFilter -ErrorAction Stop
    [pscustomobject]@{Name=$rule.Name;DisplayName=$rule.DisplayName;Direction=[string]$rule.Direction;Action=[string]$rule.Action;Enabled=[string]$rule.Enabled;Profile=[string]$rule.Profile;Protocol=[string]$port.Protocol;LocalPort=@($port.LocalPort);LocalAddress=@($addr.LocalAddress);RemoteAddress=@($addr.RemoteAddress);InterfaceAlias=@($iface.InterfaceAlias);Program=$app.Program;Package=$app.Package;Service=$service.Service;EdgeTraversalPolicy=[string]$rule.EdgeTraversalPolicy}
}
$existing=@(Get-NetFirewallRule -PolicyStore ActiveStore -Direction Inbound -Enabled True -Action Allow -ErrorAction Stop|ForEach-Object {Read-Rule $_})
$plan=Get-RowadProductionFirewallPlan $address[0] $adapter $profile $profiles $existing
$record=@{schemaVersion=1;instruction=133;observedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');state='VALIDATED_NOT_APPLIED';plan=$plan;interfaceIndex=$adapter.ifIndex;macAddress=$adapter.MacAddress;effectiveScopeVerified=$false;separateWorkstationVerified=$false;launchApproved=$false}
$created=$false
try {
    if(-not $ValidateOnly) {
        New-NetFirewallRule @plan -ErrorAction Stop|Out-Null
        $created=$true
        $effective=@(Get-NetFirewallRule -PolicyStore ActiveStore -Name $plan.Name -ErrorAction Stop)
        if($effective.Count -ne 1){throw 'Expected exactly one effective production rule.'}
        Assert-RowadFirewallRuleScope (Read-Rule $effective[0]) $plan
        $record.state='APPLIED_WORKSTATION_TEST_PENDING';$record.effectiveScopeVerified=$true
    }
    if($ResultPath){$record|ConvertTo-Json -Depth 9|Set-Content -LiteralPath $ResultPath -Encoding utf8}
    [pscustomobject]$record
}catch {
    if($created){Remove-NetFirewallRule -PolicyStore PersistentStore -Name $plan.Name -ErrorAction Stop}
    throw
}
