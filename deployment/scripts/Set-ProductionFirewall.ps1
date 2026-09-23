param(
    [Parameter(Mandatory = $true)]
    [switch] $LanAndRouterVerified
)

$ErrorActionPreference = 'Stop'
if (-not $LanAndRouterVerified) { throw 'Verify the controlled 192.168.1.0/24 LAN and absence of WAN forwarding first.' }
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'Run from an elevated PowerShell session.' }
$address = Get-NetIPAddress -IPAddress '192.168.1.3' -AddressFamily IPv4 -ErrorAction Stop
if ($address.PrefixLength -ne 24) { throw 'Host IP/prefix differs from the approved 192.168.1.3/24.' }
$profile = Get-NetConnectionProfile -InterfaceIndex $address.InterfaceIndex
if ($profile.NetworkCategory -ne 'Private') { throw 'Approved LAN interface must use Private profile.' }
$ruleName = 'Rowad HTTPS private LAN 192.168.1.3'
if (Get-NetFirewallRule -DisplayName $ruleName -ErrorAction SilentlyContinue) { throw "Firewall rule already exists; inspect it before changing: $ruleName" }
New-NetFirewallRule -DisplayName $ruleName -Direction Inbound -Action Allow -Enabled True -Profile Private -Protocol TCP -LocalAddress '192.168.1.3' -LocalPort 443 -RemoteAddress '192.168.1.0/24' -Description 'ROWAD HTTPS web entry only; no backend or database port' | Out-Null
Get-NetFirewallRule -DisplayName $ruleName | Format-List DisplayName,Enabled,Direction,Action,Profile
Get-NetFirewallRule -DisplayName $ruleName | Get-NetFirewallAddressFilter | Format-List LocalAddress,RemoteAddress
Get-NetFirewallRule -DisplayName $ruleName | Get-NetFirewallPortFilter | Format-List Protocol,LocalPort
