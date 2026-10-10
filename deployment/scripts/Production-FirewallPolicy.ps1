# Pure policy checks shared by the installer and isolated qualification.
function Get-RowadProductionFirewallPlan($Address,$Adapter,$Profile,$FirewallProfiles,$ExistingRules) {
    if($Address.IPAddress -ne '192.168.1.3' -or $Address.PrefixLength -ne 24 -or $Address.AddressState -ne 'Preferred') {throw 'Approved preferred host address must be 192.168.1.3/24.'}
    if($Adapter.MacAddress -ne '20-E1-5D-F7-3E-50' -or $Adapter.Status -ne 'Up' -or -not $Adapter.HardwareInterface -or $Adapter.ifIndex -ne $Address.InterfaceIndex -or $Adapter.Name -ne $Address.InterfaceAlias){throw 'Address must belong to the selected active physical Wi-Fi adapter 20-E1-5D-F7-3E-50.'}
    if($Profile.InterfaceIndex -ne $Address.InterfaceIndex -or $Profile.NetworkCategory -ne 'Private'){throw 'The selected approved LAN interface must use Private profile.'}
    foreach($name in @('Domain','Private','Public')) {
        $p=@($FirewallProfiles|Where-Object Name -eq $name)
        if($p.Count -ne 1 -or [string]$p[0].Enabled -ne 'True' -or $p[0].DefaultInboundAction -ne 'Block'){throw 'All effective firewall profiles must be enabled with default inbound Block.'}
        if($name -eq 'Private' -and ([string]$p[0].AllowInboundRules -ne 'True' -or [string]$p[0].AllowLocalFirewallRules -ne 'True')){throw 'Effective Private policy does not permit the local scoped allow rule.'}
    }
    $plan=[ordered]@{Name='Rowad.Production.Https.Lan';DisplayName='Rowad HTTPS private LAN 192.168.1.3';Direction='Inbound';Action='Allow';Enabled='True';Profile='Private';Protocol='TCP';LocalAddress='192.168.1.3';LocalPort=443;RemoteAddress='192.168.1.0/24';InterfaceAlias=$Adapter.Name;EdgeTraversalPolicy='Block';PolicyStore='PersistentStore';Description='ROWAD HTTPS web entry only on selected physical LAN; no backend/database ports'}
    foreach($rule in $ExistingRules) {
        if($rule.Name -eq $plan.Name -or $rule.DisplayName -eq $plan.DisplayName){throw 'Production rule already exists; inspect its effective scope before changing it.'}
    }
    $conflicts=@(Get-RowadFirewallReviewRules $ExistingRules)
    if($conflicts.Count){throw "Review existing inbound application/Docker/broad port allows before installation: $($conflicts.Name -join ', '). No existing rules were changed."}
    return $plan
}
function Test-RowadSpecificAppPackageSid($Package) {
    # Package is an application constraint, separate from Program/Service.
    # Do not exempt Any, unknown/malformed values, or ALL APPLICATION PACKAGES.
    if (@($Package).Count -ne 1) { return $false }
    $value=[string]$Package
    if ($value -cnotmatch '^S-1-15-2(?:-[0-9]{1,10}){7}$') { return $false }
    return @($value.Split('-')[4..10] | Where-Object { [uint64]$_ -gt [uint32]::MaxValue }).Count -eq 0
}
function Get-RowadRulePackage($Rule) {
    if ($Rule -is [Collections.IDictionary]) { return $Rule['Package'] }
    $property=$Rule.PSObject.Properties['Package']
    if ($property) { return $property.Value }
    return $null
}
function Get-RowadFirewallReviewRules($Rules) {
    $ports=@(80,443,5432,8080,9090,8443,18080,2375,2376)
    foreach($rule in $Rules) {
        if($rule.Enabled -ne 'True' -or $rule.Direction -ne 'Inbound' -or $rule.Action -ne 'Allow' -or $rule.Protocol -notin @('TCP','6','Any','256')){continue}
        $relevant=$false
        foreach($port in $rule.LocalPort) {
            if($port -eq 'Any'){$relevant=$true;break}
            if($port -match '^\d+$' -and [int]$port -in $ports){$relevant=$true;break}
            if($port -match '^(\d+)-(\d+)$') {
                $low=[int]$Matches[1];$high=[int]$Matches[2]
                foreach($target in $ports){if($target -ge $low -and $target -le $high){$relevant=$true;break}}
            }
        }
        $specificPackage=Test-RowadSpecificAppPackageSid (Get-RowadRulePackage $rule)
        if($relevant -and (($rule.Program -eq 'Any' -and $rule.Service -eq 'Any' -and -not $specificPackage) -or $rule.Program -match '(?i)(docker|rowad|java(?:w)?\.exe|node\.exe)')){$rule}
    }
}
function Assert-RowadFirewallRuleScope($Rule,$Plan) {
    foreach($field in @('Name','Direction','Action','Enabled','Profile','LocalAddress','RemoteAddress','LocalPort','InterfaceAlias','EdgeTraversalPolicy')) {
        if(@($Rule.$field).Count -ne 1 -or [string]$Rule.$field -ne [string]$Plan[$field]){throw "Effective production firewall rule differs: $field."}
    }
    if($Rule.Protocol -notin @('TCP','6') -or $Rule.Program -ne 'Any' -or $Rule.Service -ne 'Any'){throw 'Effective protocol/application filter differs.'}
    $package=Get-RowadRulePackage $Rule
    if ($package -and (@($package).Count -ne 1 -or [string]$package -ne 'Any')) { throw 'Effective production rule has an unexpected package constraint.' }
}
