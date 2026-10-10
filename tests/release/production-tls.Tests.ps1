[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$issuer=Join-Path $repo 'deployment/scripts/New-ProductionTls.ps1'
$issuerHash=(Get-FileHash -LiteralPath $issuer -Algorithm SHA256).Hash
$root=Join-Path 'C:\RowadData\secrets\tls-qualification' ([guid]::NewGuid().ToString('N'))
$cases=[Collections.Generic.List[object]]::new()
$record=@{instruction=130;schemaVersion=1;result='RUNNING';fixtureOnly=$true;productionCertificatesIssued=$false;
    reservationVerified=$false;launchApproved=$false;fixtureRoot=$root;issuerSha256=$issuerHash.ToLowerInvariant()}
$ownerSid=[Security.Principal.WindowsIdentity]::GetCurrent().User
$allowed=@($ownerSid.Value,'S-1-5-18','S-1-5-32-544')
function Require([bool]$value,[string]$message){if(-not $value){throw $message}}
function NoLinks([string]$path){
    $walk=[IO.Path]::GetFullPath($path)
    while($walk){
        if(Test-Path -LiteralPath $walk){Require (-not ((Get-Item -LiteralPath $walk -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) 'Linked fixture ancestor refused.'}
        $walk=[IO.Path]::GetDirectoryName($walk)
    }
}
function Case([string]$name,[scriptblock]$action){& $action;$cases.Add(@{name=$name;result='PASS'});Write-Output "PASS $name"}
function Protected([string]$path){
    $null=New-Item -ItemType Directory -Path $path -Force
    $acl=[Security.AccessControl.DirectorySecurity]::new();$acl.SetAccessRuleProtection($true,$false);$acl.SetOwner($ownerSid)
    foreach($value in $allowed){$sid=[Security.Principal.SecurityIdentifier]::new($value);$acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($sid,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))}
    Set-Acl -LiteralPath $path -AclObject $acl
}
$secure=$null;$plain=$null;$ca=$null;$leaf=$null;$pair=$null;$chain=$null
try{
    # Only disposable synthetic-verified fixture paths receive generated test keys.
    # Never pass ReservationVerified for the unresolved production allocation.
    foreach($path in @('C:\RowadData','C:\RowadData\secrets')){
        Require (Test-Path -LiteralPath $path -PathType Container) 'Prepare protected host storage before the isolated TLS qualification.'
        Require (-not ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) 'Linked host storage refused.'
    }
    NoLinks $root
    Protected $root
    foreach($name in @('ca','server','public')){Protected (Join-Path $root $name)}
    $plain=[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
    $secure=ConvertTo-SecureString -String $plain -AsPlainText -Force
    $options=@{ReservedIp='192.168.1.3';CaPassword=$secure;CaDirectory=(Join-Path $root 'ca');ServerDirectory=(Join-Path $root 'server');PublicDirectory=(Join-Path $root 'public')}
    Case 'unverified reservation rejects before writing' {
        $rejected=$false
        try{& $issuer @options -ReservationVerified:$false}catch{$rejected=$_.Exception.Message -match 'conflict-free'}
        Require $rejected 'Unverified production reservation was accepted.'
        Require (@(Get-ChildItem -LiteralPath $root -File -Recurse).Count -eq 0) 'Rejected invocation wrote certificate material.'
    }
    Case 'unsupported access address rejects' {
        $other=$options.Clone();$other.ReservedIp='192.168.1.4';$rejected=$false
        try{& $issuer @other -ReservationVerified}catch{$rejected=$true}
        Require $rejected 'Unexpected address accepted.'
    }
    Case 'synthetic fixture issues with the existing production tool' {
        & $issuer @options -ReservationVerified | Out-Null
        Require (@(Get-ChildItem -LiteralPath $root -File -Recurse).Count -eq 5) 'Expected five separated certificate/record files.'
    }
    $caPath=Join-Path $root 'public/rowad-local-ca.crt';$leafPath=Join-Path $root 'server/fullchain.pem';$keyPath=Join-Path $root 'server/privkey.pem'
    $ca=[Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPem([IO.File]::ReadAllText($caPath))
    $leaf=[Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPem([IO.File]::ReadAllText($leafPath))
    $pair=[Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPemFile($leafPath,$keyPath)
    Case 'actual endpoint is an IP subject alternative name' {
        $san=@($leaf.Extensions|Where-Object {$_.Oid.Value -eq '2.5.29.17'})
        Require ($san.Count -eq 1 -and [Convert]::ToHexString($san[0].RawData) -eq '30068704C0A80103') 'Expected exactly IP:192.168.1.3 SAN, with no invented DNS name.'
        $record.san='IP:192.168.1.3'
    }
    Case 'CA and server basic constraints and serverAuth EKU' {
        $caBc=@($ca.Extensions|Where-Object {$_.Oid.Value -eq '2.5.29.19'})[0]
        $leafBc=@($leaf.Extensions|Where-Object {$_.Oid.Value -eq '2.5.29.19'})[0]
        Require ($caBc.CertificateAuthority -and -not $leafBc.CertificateAuthority) 'CA/server basic constraints incorrect.'
        $eku=@($leaf.Extensions|Where-Object {$_.Oid.Value -eq '2.5.29.37'})[0]
        Require (@($eku.EnhancedKeyUsages|Where-Object Value -eq '1.3.6.1.5.5.7.3.1').Count -eq 1) 'TLS serverAuth missing.'
    }
    Case 'server private key matches its public certificate' {
        Require ($pair.HasPrivateKey -and $pair.Thumbprint -eq $leaf.Thumbprint) 'Server certificate/key mismatch.'
    }
    Case 'encrypted CA PFX needs its generated fixture password' {
        $pfx=Join-Path $root 'ca/rowad-local-ca.pfx';$rejected=$false;$loaded=$null
        try{$loaded=[Security.Cryptography.X509Certificates.X509Certificate2]::new($pfx,'incorrect-fixture-password',[Security.Cryptography.X509Certificates.X509KeyStorageFlags]::EphemeralKeySet)}catch{$rejected=$true}finally{if($loaded){$loaded.Dispose()}}
        Require $rejected 'CA PFX accepted an incorrect password.'
        $loaded=[Security.Cryptography.X509Certificates.X509Certificate2]::new($pfx,$plain,[Security.Cryptography.X509Certificates.X509KeyStorageFlags]::EphemeralKeySet)
        try{Require ($loaded.HasPrivateKey -and $loaded.Thumbprint -eq $ca.Thumbprint) 'Encrypted CA does not match public CA.'}finally{$loaded.Dispose()}
    }
    Case 'local chain validates without changing Windows trust' {
        $chain=[Security.Cryptography.X509Certificates.X509Chain]::new()
        $chain.ChainPolicy.TrustMode=[Security.Cryptography.X509Certificates.X509ChainTrustMode]::CustomRootTrust
        $null=$chain.ChainPolicy.CustomTrustStore.Add($ca)
        $chain.ChainPolicy.RevocationMode=[Security.Cryptography.X509Certificates.X509RevocationMode]::NoCheck
        $chain.ChainPolicy.DisableCertificateDownloads=$true
        Require ($chain.Build($leaf)) 'Local server/CA chain validation failed.'
        Require ($leaf.NotAfter -gt (Get-Date) -and $ca.NotAfter -gt $leaf.NotAfter) 'Invalid validity periods.'
    }
    Case 'public distribution files contain no private key' {
        Require (-not $ca.HasPrivateKey -and -not $leaf.HasPrivateKey) 'Public-only import contains private key.'
        Require ((Get-Content -LiteralPath $caPath -Raw) -notmatch 'PRIVATE KEY' -and (Get-Content -LiteralPath $leafPath -Raw) -notmatch 'PRIVATE KEY') 'Public PEM leaks key bytes.'
    }
    Case 'private file ACLs exclude ordinary users and shares' {
        foreach($file in Get-ChildItem -LiteralPath $root -File -Recurse){
            $acl=Get-Acl -LiteralPath $file.FullName
            foreach($rule in $acl.Access){Require ($rule.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value -in $allowed) 'Unexpected principal can access fixture certificate storage.'}
        }
    }
    Case 'issuer refuses to overwrite existing material' {
        $before=@(Get-ChildItem -LiteralPath $root -File -Recurse|ForEach-Object{(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash})
        $rejected=$false;try{& $issuer @options -ReservationVerified}catch{$rejected=$_.Exception.Message -match 'Refusing to overwrite'}
        Require $rejected 'Existing keys were not protected against overwrite.'
        $after=@(Get-ChildItem -LiteralPath $root -File -Recurse|ForEach-Object{(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash})
        Require (-not @(Compare-Object $before $after).Count) 'Existing fixture keys changed.'
    }
    Case 'production issuer source unchanged' {Require ((Get-FileHash -LiteralPath $issuer -Algorithm SHA256).Hash -eq $issuerHash) 'Production issuer changed.'}
    $record.result='PASS'
}catch{$record.result='FAIL';$record.error=$_.Exception.Message;throw}
finally{
    foreach($object in @($chain,$pair,$leaf,$ca,$secure)){if($object){$object.Dispose()}}
    $plain=$null
    $full=[IO.Path]::GetFullPath($root)
    Require ($full.StartsWith('C:\RowadData\secrets\tls-qualification\',[StringComparison]::OrdinalIgnoreCase) -and [IO.Path]::GetFileName($full) -match '^[a-f0-9]{32}$') 'Unsafe fixture cleanup target.'
    NoLinks $full
    if(Test-Path -LiteralPath $full){Require (-not @(Get-ChildItem -LiteralPath $full -Recurse -Force | Where-Object {$_.Attributes -band [IO.FileAttributes]::ReparsePoint}).Count) 'Linked fixture cleanup refused.';Remove-Item -LiteralPath $full -Recurse -Force}
    $record.fixtureKeysRemoved=-not(Test-Path -LiteralPath $full)
    $record.cases=@($cases.ToArray());$record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
    if($ResultPath){$record|ConvertTo-Json -Depth 10|Set-Content -LiteralPath $ResultPath -Encoding utf8}
}
Write-Output "PASS $($cases.Count) isolated TLS checks; production issuance remains blocked by unresolved address allocation."
