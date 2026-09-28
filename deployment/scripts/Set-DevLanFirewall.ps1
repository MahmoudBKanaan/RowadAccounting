param()

$ErrorActionPreference = 'Stop'
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw 'Run this script from an elevated PowerShell session to change Windows Firewall.'
}

$address = Get-NetIPAddress -IPAddress '192.168.1.3' -AddressFamily IPv4 -ErrorAction Stop
if ($address.PrefixLength -ne 24) { throw 'Expected 192.168.1.3/24 on this host.' }
$profile = Get-NetConnectionProfile -InterfaceIndex $address.InterfaceIndex
if ($profile.NetworkCategory -ne 'Private') { throw 'The 192.168.1.3 interface must use the Private network profile.' }

$name = 'Rowad disposable HTTPS 192.168.1.3:8443'
$rule = Get-NetFirewallRule -DisplayName $name -ErrorAction SilentlyContinue
if ($rule) {
    $port = $rule | Get-NetFirewallPortFilter
    $addressFilter = $rule | Get-NetFirewallAddressFilter
    if ($rule.Direction -ne 'Inbound' -or $rule.Action -ne 'Allow' -or
        $rule.Profile -ne 'Private' -or $port.Protocol -ne 'TCP' -or
        $port.LocalPort -ne '8443' -or $addressFilter.LocalAddress -ne '192.168.1.3' -or
        $addressFilter.RemoteAddress -ne '192.168.1.0/24') {
        throw "An existing rule named '$name' differs from the required narrow rule; inspect it manually."
    }
    if ($rule.Enabled -ne 'True') { Enable-NetFirewallRule -InputObject $rule }
} else {
    New-NetFirewallRule -DisplayName $name -Direction Inbound -Action Allow -Enabled True `
        -Profile Private -Protocol TCP -LocalAddress '192.168.1.3' -LocalPort 8443 `
        -RemoteAddress '192.168.1.0/24' `
        -Description 'Disposable Rowad HTTPS web only; never the backend or database' | Out-Null
}

$result = Get-NetFirewallRule -DisplayName $name -ErrorAction Stop
$result | Format-List DisplayName,Enabled,Direction,Action,Profile
$result | Get-NetFirewallAddressFilter | Format-List LocalAddress,RemoteAddress
$result | Get-NetFirewallPortFilter | Format-List Protocol,LocalPort
