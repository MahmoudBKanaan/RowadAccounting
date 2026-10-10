[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop';$PSNativeCommandUseErrorActionPreference=$false
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/Production-FirewallPolicy.ps1')
$cases=[Collections.Generic.List[object]]::new()
function Require($ok,$message){if(-not $ok){throw $message}}
function Case($name,[scriptblock]$action){& $action;$cases.Add(@{name=$name;result='PASS'});Write-Output "PASS $name"}
function Inputs {
    $script:address=@{IPAddress='192.168.1.3';PrefixLength=24;AddressState='Preferred';InterfaceIndex=15;InterfaceAlias='Wi-Fi'}
    $script:adapter=@{Name='Wi-Fi';ifIndex=15;MacAddress='20-E1-5D-F7-3E-50';Status='Up';HardwareInterface=$true}
    $script:profile=@{InterfaceIndex=15;NetworkCategory='Private'}
    $script:profiles=@('Domain','Private','Public')|ForEach-Object {@{Name=$_;Enabled=$true;DefaultInboundAction='Block';AllowInboundRules='True';AllowLocalFirewallRules='True'}}
}
function Plan($rules=@()){Get-RowadProductionFirewallPlan $address $adapter $profile $profiles $rules}
function Reject([scriptblock]$action){$failed=$false;try{& $action|Out-Null}catch{$failed=$true};Require $failed 'Unsafe policy accepted.'}
function Rule { @{Name='fixture-rule';DisplayName='fixture';Direction='Inbound';Action='Allow';Enabled='True';Profile='Any';Protocol='TCP';LocalPort=@('443');LocalAddress=@('Any');RemoteAddress=@('Any');InterfaceAlias=@('Any');Program='Any';Package='Any';Service='Any';EdgeTraversalPolicy='Block'} }
$record=@{schemaVersion=1;instruction=133;state='RUNNING';scope='ISOLATED_FIREWALL_POLICY_GUARDS';liveFirewallChanged=$false;separateWorkstationVerified=$false;launchApproved=$false}
try {
    Inputs
    Case 'only selected interface, exact IPv4 HTTPS and private subnet allowed' {$p=Plan;Require ($p.LocalAddress -eq '192.168.1.3' -and $p.LocalPort -eq 443 -and $p.InterfaceAlias -eq 'Wi-Fi' -and $p.RemoteAddress -eq '192.168.1.0/24' -and $p.Profile -eq 'Private' -and $p.EdgeTraversalPolicy -eq 'Block') 'Incorrect production plan.'}
    foreach($bad in @(@{key='IPAddress';value='0.0.0.0'},@{key='PrefixLength';value=16},@{key='AddressState';value='Duplicate'},@{key='InterfaceAlias';value='vEthernet (WSL)'})) {
        Inputs;$address[$bad.key]=$bad.value;Case "reject address $($bad.key) mismatch" {Reject {Plan}}
    }
    foreach($bad in @(@{key='MacAddress';value='28-F0-76-1B-B0-08'},@{key='Status';value='Disconnected'},@{key='HardwareInterface';value=$false},@{key='ifIndex';value=44})) {
        Inputs;$adapter[$bad.key]=$bad.value;Case "reject adapter $($bad.key) mismatch" {Reject {Plan}}
    }
    Inputs;$profile.NetworkCategory='Public';Case 'public profile refused without changing it' {Reject {Plan}}
    Inputs;$profile.InterfaceIndex=44;Case 'different profile interface refused' {Reject {Plan}}
    Inputs;$profiles[1].Enabled=$false;Case 'disabled or unknown firewall state refused' {Reject {Plan};$profiles[1].Enabled='NotConfigured';Reject {Plan}}
    Inputs;$profiles[2].DefaultInboundAction='Allow';Case 'allow-by-default effective policy refused' {Reject {Plan}}
    Inputs;$profiles[1].AllowLocalFirewallRules='False';Case 'GPO local-rule merge prohibition or unknown refused' {Reject {Plan};$profiles[1].AllowLocalFirewallRules='NotConfigured';Reject {Plan}}
    Inputs;$r=Rule;Case 'broad inbound 443 allow requires review' {Reject {Plan @($r)}}
    Inputs;$r=Rule;$r.LocalPort=@('1-65535');$r.Program='C:\Program Files\Docker\com.docker.backend.exe';Case 'Docker port-range allow requires review' {Reject {Plan @($r)}}
    Inputs;$r=Rule;$r.LocalPort=@('Any');$r.Program='C:\tools\node.exe';Case 'application Any-port allow requires review' {Reject {Plan @($r)}}
    Inputs;$r=Rule;$r.LocalPort=@('5432');Case 'database allow requires review' {Reject {Plan @($r)}}
    $specificSid='S-1-15-2-1880626798-2296700190-2192216202-2581987570-949377748-777141861-2889999867'
    Inputs;$r=Rule;$r.Package=$specificSid;$r.LocalPort=@('Any');$r.Protocol='Any'
    Case 'specific Store package rule is not an unrestricted ROWAD allow' {$p=Plan @($r);Require ($p.LocalPort -eq 443 -and $r.Package -eq $specificSid) 'Package-scoped rule changed or blocked.'}
    foreach($badPackage in @('Any','','Unknown','S-1-15-2-1','S-1-15-2-2','S-1-5-18','S-1-15-2-1-2-3','S-1-15-2-4294967296-2-3-4-5-6-7')) {
        Inputs;$r=Rule;$r.Package=$badPackage
        Case "unrestricted or invalid package requires broad-rule review: '$badPackage'" {Reject {Plan @($r)}}
    }
    Inputs;$r=Rule;$r.Remove('Package');Case 'missing package metadata never exempts a broad rule' {Reject {Plan @($r)}}
    Inputs;$r=Rule;$r.Package=@($specificSid,$specificSid);Case 'ambiguous package metadata requires review' {Reject {Plan @($r)}}
    Inputs;$r=Rule;$r.DisplayName='Microsoft Store';Case 'trusted-looking display name does not exempt a broad rule' {Reject {Plan @($r)}}
    foreach($runtime in @('C:\Program Files\Docker\com.docker.backend.exe','C:\tools\java.exe','C:\tools\javaw.exe','C:\tools\node.exe','C:\RowadApp\rowad.exe')) {
        Inputs;$r=Rule;$r.Package=$specificSid;$r.Program=$runtime
        Case "runtime allow still requires review with a package constraint: $runtime" {Reject {Plan @($r)}}
    }
    Inputs;$r=Rule;$r.Name='Rowad.Production.Https.Lan';Case 'existing production rule cannot be overwritten' {Reject {Plan @($r)}}
    Inputs;$r=Rule;$r.LocalPort=@('3389');Case 'unrelated rules are not changed by app installer' {$p=Plan @($r);Require ($p.LocalPort -eq 443 -and $r.LocalPort[0] -eq '3389') 'Unrelated rule modified.'}
    Inputs;$p=Plan;$r=Rule;foreach($key in $p.Keys){$r[$key]=$p[$key]};$r.Program='Any';$r.Service='Any'
    Case 'effective exact rule readback accepted' {Assert-RowadFirewallRuleScope $r $p}
    $r.Package=$specificSid;Case 'unexpected package restriction on created HTTPS rule refused' {Reject {Assert-RowadFirewallRuleScope $r $p}};$r.Package='Any'
    foreach($field in @('InterfaceAlias','RemoteAddress','LocalAddress','LocalPort','Profile','EdgeTraversalPolicy')) {
        $prior=$r[$field];$r[$field]='Any';Case "effective broadened $field rejected" {Reject {Assert-RowadFirewallRuleScope $r $p}};$r[$field]=$prior
    }
    Case 'unverified LAN/router rejected by actual entry script' {
        $rejected=$false
        try{& (Join-Path $repo 'deployment/scripts/Set-ProductionFirewall.ps1') -LanAndRouterVerified:$false}catch{$rejected=$_.Exception.Message -match 'Verify exclusive'}
        Require $rejected 'Actual entry script did not enforce verification prerequisite.'
    }
    $record.state='PASS'
}catch{$record.state='FAIL';$record.error=$_.Exception.Message;throw}
finally{$record.cases=@($cases.ToArray());$record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');if($ResultPath){$record|ConvertTo-Json -Depth 10|Set-Content -LiteralPath $ResultPath -Encoding utf8}}
Write-Output "PASS $($cases.Count) firewall policy checks; live elevated application and separate workstation NOT RUN."
