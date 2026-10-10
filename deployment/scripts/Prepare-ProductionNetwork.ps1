#Requires -Version 7.3
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
Start-Transcript -Path 'C:\RowadData\logs\production-network-preparation.log' -Append | Out-Null
trap { Write-Output $_.Exception.Message; Stop-Transcript | Out-Null; exit 1 }
$principal = [Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw 'Run this host preparation script as administrator.'
}
$address = @(Get-NetIPAddress -IPAddress '192.168.1.3' -AddressFamily IPv4 -ErrorAction Stop)
if ($address.Count -ne 1 -or $address[0].PrefixLength -ne 24 -or $address[0].AddressState -ne 'Preferred') {
    throw 'Expected one active 192.168.1.3/24 interface.'
}
Set-NetConnectionProfile -InterfaceIndex $address[0].InterfaceIndex -NetworkCategory Private
$name = 'Rowad HTTPS private LAN 192.168.1.3'
$rules = @(Get-NetFirewallRule -DisplayName $name -ErrorAction SilentlyContinue)
if ($rules.Count -eq 0) {
    New-NetFirewallRule -DisplayName $name -Direction Inbound -Action Allow -Enabled True -Profile Private -Protocol TCP -LocalAddress '192.168.1.3' -LocalPort 443 -RemoteAddress '192.168.1.0/24' | Out-Null
} elseif ($rules.Count -ne 1 -or $rules[0].Direction -ne 'Inbound' -or $rules[0].Action -ne 'Allow' -or
    $rules[0].Enabled -ne 'True' -or $rules[0].Profile -ne 'Private') {
    throw 'An existing Rowad firewall rule has unexpected settings; inspect it before changing it.'
}
$rule = Get-NetFirewallRule -DisplayName $name
$addresses = $rule | Get-NetFirewallAddressFilter
$ports = $rule | Get-NetFirewallPortFilter
Write-Output (@{localAddress=@($addresses.LocalAddress);remoteAddress=@($addresses.RemoteAddress);
    protocol=$ports.Protocol;localPort=@($ports.LocalPort)} | ConvertTo-Json -Compress)
# Windows versions serialize the same TCP protocol/subnet in different forms.
if (@($addresses.LocalAddress).Count -ne 1 -or $addresses.LocalAddress -ne '192.168.1.3' -or
    @($addresses.RemoteAddress).Count -ne 1 -or $addresses.RemoteAddress -notin @('192.168.1.0/24','192.168.1.0/255.255.255.0') -or
    $ports.Protocol -notin @('TCP','6') -or @($ports.LocalPort).Count -ne 1 -or $ports.LocalPort -ne '443') {
    throw 'The Rowad firewall address/port scope does not match the production LAN.'
}
Write-Output 'PASS: Private LAN and HTTPS-only firewall rule verified. Router reservation remains a separate check.'
Stop-Transcript | Out-Null
