[CmdletBinding()]
param(
    [ValidateSet('Status','StageRenewal')][string]$Operation='Status',
    [string]$ServerDirectory='C:\RowadData\secrets\tls-server',
    [string]$PublicDirectory='C:\RowadData\config\pki-public',
    [string]$CaDirectory='C:\RowadData\secrets\pki-ca',
    [string]$CandidateDirectory,
    [Security.SecureString]$CaPassword,
    [switch]$ReservationVerified,
    [DateTimeOffset]$ReferenceTimeUtc=[DateTimeOffset]::UtcNow,
    [string]$ResultPath
)
$ErrorActionPreference='Stop'
function Hash($path){(Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()}
function Fingerprint($cert){[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($cert.RawData))}
function NoLinks($path){
    $walk=[IO.Path]::GetFullPath($path)
    while($walk){
        if((Test-Path -LiteralPath $walk) -and ((Get-Item -LiteralPath $walk -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked TLS paths refused.'}
        $walk=[IO.Path]::GetDirectoryName($walk)
    }
}
function ProtectedDirectory($path){
    $full=[IO.Path]::GetFullPath($path);NoLinks $full
    if(-not $full.StartsWith('C:\RowadData\',[StringComparison]::OrdinalIgnoreCase)){throw 'Use protected local C:\RowadData storage outside the repository.'}
    $acl=Get-Acl -LiteralPath $full
    $allowed=@([Security.Principal.WindowsIdentity]::GetCurrent().User.Value,'S-1-5-18','S-1-5-32-544')
    if(-not $acl.AreAccessRulesProtected){throw 'TLS directory must disable inherited permissions.'}
    foreach($entry in @($acl.Access)+(Get-ChildItem -LiteralPath $full -File | ForEach-Object{(Get-Acl -LiteralPath $_.FullName).Access})){
        if($entry.AccessControlType -ne 'Allow' -or $entry.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value -notin $allowed){throw 'Unexpected principal in TLS storage ACL.'}
    }
}
function CreateProtected($path){
    NoLinks $path
    $null=New-Item -ItemType Directory -Path $path
    $acl=[Security.AccessControl.DirectorySecurity]::new();$acl.SetAccessRuleProtection($true,$false)
    $owner=[Security.Principal.WindowsIdentity]::GetCurrent().User;$acl.SetOwner($owner)
    foreach($id in @($owner.Value,'S-1-5-18','S-1-5-32-544')){
        $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new([Security.Principal.SecurityIdentifier]::new($id),'FullControl','ContainerInherit,ObjectInherit','None','Allow'))
    }
    Set-Acl -LiteralPath $path -AclObject $acl
}
$chainPath=Join-Path $ServerDirectory 'fullchain.pem';$publicPath=Join-Path $PublicDirectory 'rowad-local-ca.crt';$issuancePath=Join-Path $PublicDirectory 'issuance.json'
function SaveResult($record){
    if(-not $ResultPath){return}
    NoLinks $ResultPath
    if([IO.Path]::GetExtension($ResultPath) -ne '.json' -or [IO.Path]::GetFullPath($ResultPath) -eq [IO.Path]::GetFullPath($issuancePath)){throw 'Use a separate JSON status/evidence path; never overwrite certificate or issuance material.'}
    $record|ConvertTo-Json -Depth 8|Set-Content -LiteralPath $ResultPath -Encoding utf8
}
$status=[ordered]@{schemaVersion=1;scope='LOCAL_CERTIFICATE_FILES_ONLY';observedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');
    referenceTimeUtc=$ReferenceTimeUtc.ToUniversalTime().ToString('o');referenceTimeOverridden=$PSBoundParameters.ContainsKey('ReferenceTimeUtc');
    endpoint='https://192.168.1.3/';state='MISSING';server=$null;ca=$null;reason='Production certificate/issuance files are missing.';
    serverWarningDays=30;caWarningDays=90;servedCertificateVerified=$false;clientTrustVerified=$false}
$ca=$null;$leaf=$null;$chain=$null;$includedCa=$null
try{
    foreach($path in @($chainPath,$publicPath,$issuancePath)){NoLinks $path}
    if(@($chainPath,$publicPath,$issuancePath | Where-Object{-not(Test-Path -LiteralPath $_ -PathType Leaf)}).Count -eq 0){
        $status.state='INVALID';$status.reason='Certificate files or issuance metadata do not match.'
        $caText=[IO.File]::ReadAllText($publicPath);$leafText=[IO.File]::ReadAllText($chainPath)
        if($caText -match 'PRIVATE KEY' -or $leafText -match 'PRIVATE KEY' -or
            ([regex]::Matches($caText,'-----BEGIN CERTIFICATE-----')).Count -ne 1 -or
            ([regex]::Matches($leafText,'-----BEGIN CERTIFICATE-----')).Count -ne 2){throw 'Public TLS material must contain public certificates only.'}
        $ca=[Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPem($caText)
        $leaf=[Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPem($leafText)
        $certBlocks=[regex]::Matches($leafText,'-----BEGIN CERTIFICATE-----[\s\S]*?-----END CERTIFICATE-----')
        $includedCa=[Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPem($certBlocks[1].Value)
        if((Fingerprint $includedCa) -ne (Fingerprint $ca)){throw 'Full chain does not contain the approved public CA.'}
        $caConstraints=@($ca.Extensions|Where-Object {$_.Oid.Value -eq '2.5.29.19'})
        $leafConstraints=@($leaf.Extensions|Where-Object {$_.Oid.Value -eq '2.5.29.19'})
        $leafEku=@($leaf.Extensions|Where-Object {$_.Oid.Value -eq '2.5.29.37'})
        if($caConstraints.Count -ne 1 -or -not $caConstraints[0].CertificateAuthority -or
            $leafConstraints.Count -ne 1 -or $leafConstraints[0].CertificateAuthority -or
            $leafEku.Count -ne 1 -or '1.3.6.1.5.5.7.3.1' -notin @($leafEku[0].EnhancedKeyUsages|ForEach-Object {$_.Value})){throw 'Certificate roles do not match CA and HTTPS server.'}
        $issued=Get-Content -LiteralPath $issuancePath -Raw | ConvertFrom-Json
        $san=@($leaf.Extensions | Where-Object {$_.Oid.Value -eq '2.5.29.17'})
        if($issued.endpoint -ne $status.endpoint -or $issued.san -ne 'IP:192.168.1.3' -or
            $issued.caSha256 -ne (Fingerprint $ca) -or $issued.serverSha256 -ne (Fingerprint $leaf) -or
            $san.Count -ne 1 -or [Convert]::ToHexString($san[0].RawData) -ne '30068704C0A80103'){throw 'Endpoint/SAN/fingerprint mismatch.'}
        foreach($kind in @('server','ca')){
            $cert=if($kind -eq 'server'){$leaf}else{$ca};$lead=if($kind -eq 'server'){30}else{90}
            $expiry=[DateTimeOffset]$cert.NotAfter.ToUniversalTime()
            $status[$kind]=@{sha256=Fingerprint $cert;notBeforeUtc=$cert.NotBefore.ToUniversalTime().ToString('o');expiresAtUtc=$expiry.ToString('o');
                renewByUtc=$expiry.AddDays(-$lead).ToString('o');daysRemaining=[Math]::Floor(($expiry-$ReferenceTimeUtc.ToUniversalTime()).TotalDays)}
        }
        $chain=[Security.Cryptography.X509Certificates.X509Chain]::new()
        $chain.ChainPolicy.TrustMode=[Security.Cryptography.X509Certificates.X509ChainTrustMode]::CustomRootTrust
        $null=$chain.ChainPolicy.CustomTrustStore.Add($ca)
        $chain.ChainPolicy.RevocationMode=[Security.Cryptography.X509Certificates.X509RevocationMode]::NoCheck
        $chain.ChainPolicy.DisableCertificateDownloads=$true
        $chain.ChainPolicy.VerificationTime=$ReferenceTimeUtc.UtcDateTime
        if($ReferenceTimeUtc.UtcDateTime -ge $ca.NotAfter.ToUniversalTime() -or $ReferenceTimeUtc.UtcDateTime -ge $leaf.NotAfter.ToUniversalTime()){$status.state='EXPIRED';$status.reason='Certificate expired; do not bypass browser validation.'}
        elseif($ReferenceTimeUtc.UtcDateTime -lt $ca.NotBefore.ToUniversalTime() -or $ReferenceTimeUtc.UtcDateTime -lt $leaf.NotBefore.ToUniversalTime()){$status.state='NOT_YET_VALID';$status.reason='Certificate not yet valid; check host/client clock.'}
        elseif(-not $chain.Build($leaf)){throw 'Offline certificate chain validation failed.'}
        elseif($status.ca.daysRemaining -le 90){$status.state='CA_ROLLOVER_DUE';$status.reason='Plan overlapping CA trust rollover before expiry.'}
        elseif($status.server.daysRemaining -le 30){$status.state='SERVER_RENEWAL_DUE';$status.reason='Stage server renewal under the current protected CA.'}
        else{$status.state='OK';$status.reason='Local certificate files valid; served chain and client trust require separate verification.'}
    }
}catch{$status.state='INVALID';$status.reason='Local certificate files, path safety or issuance verification failed.'}
finally{foreach($object in @($chain,$leaf,$ca,$includedCa)){if($object){$object.Dispose()}}}
if($Operation -eq 'Status'){
    SaveResult $status
    [pscustomobject]$status
    return
}
if(-not $ReservationVerified){throw 'Verify exclusive 192.168.1.3 allocation before staging production renewal.'}
if($PSBoundParameters.ContainsKey('ReferenceTimeUtc')){throw 'Renewal must use the current system clock.'}
if($status.state -notin @('OK','SERVER_RENEWAL_DUE')){throw "Renewal source is not usable: $($status.state)."}
foreach($path in @($ServerDirectory,$PublicDirectory,$CaDirectory)){ProtectedDirectory $path}
$pfx=Join-Path $CaDirectory 'rowad-local-ca.pfx';$oldKey=Join-Path $ServerDirectory 'privkey.pem'
foreach($path in @($pfx,$oldKey)){NoLinks $path;if(-not(Test-Path -LiteralPath $path -PathType Leaf)){throw 'Original CA/server recovery material is required.'}}
if(-not $CandidateDirectory){throw 'Choose a fresh protected candidate directory under C:\RowadData\secrets.'}
$candidate=[IO.Path]::GetFullPath($CandidateDirectory);NoLinks $candidate
if(-not $candidate.StartsWith('C:\RowadData\secrets\',[StringComparison]::OrdinalIgnoreCase) -or
    (Test-Path -LiteralPath $candidate)){throw 'Candidate must be a fresh directory under protected local secrets; existing keys cannot be overwritten.'}
ProtectedDirectory ([IO.Path]::GetDirectoryName($candidate))
if(-not $CaPassword){$CaPassword=Read-Host 'Enter the escrowed CA PFX password (not recorded)' -AsSecureString}
$before=@($pfx,$oldKey,$chainPath,$publicPath,$issuancePath|ForEach-Object{@{path=$_;sha256=Hash $_}})
$loadedCa=$null;$oldPair=$null;$rsa=$null;$renewed=$null;$plain=$null;$bstr=[IntPtr]::Zero
try{
    $bstr=[Runtime.InteropServices.Marshal]::SecureStringToBSTR($CaPassword);$plain=[Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
    $loadedCa=[Security.Cryptography.X509Certificates.X509Certificate2]::new($pfx,$plain,[Security.Cryptography.X509Certificates.X509KeyStorageFlags]::EphemeralKeySet)
    if(-not $loadedCa.HasPrivateKey -or (Fingerprint $loadedCa) -ne $status.ca.sha256){throw 'CA recovery key does not match approved current CA.'}
    $oldPair=[Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPemFile($chainPath,$oldKey)
    if(-not $oldPair.HasPrivateKey -or (Fingerprint $oldPair) -ne $status.server.sha256){throw 'Original server recovery key does not match current certificate.'}
    $now=[DateTimeOffset]::UtcNow;$until=$now.AddDays(397)
    if($until.UtcDateTime -ge $loadedCa.NotAfter.ToUniversalTime()){$until=([DateTimeOffset]$loadedCa.NotAfter.ToUniversalTime()).AddDays(-1)}
    $rsa=[Security.Cryptography.RSA]::Create(3072)
    $request=[Security.Cryptography.X509Certificates.CertificateRequest]::new('CN=192.168.1.3',$rsa,[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)
    $request.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509BasicConstraintsExtension]::new($false,$false,0,$true))
    $request.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509KeyUsageExtension]::new(([Security.Cryptography.X509Certificates.X509KeyUsageFlags]::DigitalSignature -bor [Security.Cryptography.X509Certificates.X509KeyUsageFlags]::KeyEncipherment),$true))
    $eku=[Security.Cryptography.OidCollection]::new();$null=$eku.Add([Security.Cryptography.Oid]::new('1.3.6.1.5.5.7.3.1'))
    $request.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509EnhancedKeyUsageExtension]::new($eku,$true))
    $san=[Security.Cryptography.X509Certificates.SubjectAlternativeNameBuilder]::new();$san.AddIpAddress([Net.IPAddress]::Parse('192.168.1.3'));$request.CertificateExtensions.Add($san.Build())
    $request.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509SubjectKeyIdentifierExtension]::new($request.PublicKey,$false))
    $serial=[Security.Cryptography.RandomNumberGenerator]::GetBytes(16);$serial[0]=$serial[0] -band 0x7f
    $renewed=$request.Create($loadedCa,$now.AddMinutes(-5),$until,$serial)
    CreateProtected $candidate;CreateProtected (Join-Path $candidate 'server');CreateProtected (Join-Path $candidate 'public')
    [IO.File]::WriteAllText((Join-Path $candidate 'server/privkey.pem'),$rsa.ExportPkcs8PrivateKeyPem())
    [IO.File]::WriteAllText((Join-Path $candidate 'server/fullchain.pem'),$renewed.ExportCertificatePem()+[Environment]::NewLine+$loadedCa.ExportCertificatePem())
    [IO.File]::WriteAllText((Join-Path $candidate 'public/rowad-local-ca.crt'),$loadedCa.ExportCertificatePem())
    $issuance=@{endpoint=$status.endpoint;san='IP:192.168.1.3';issuedUtc=$now.ToString('o');serverSha256=Fingerprint $renewed;caSha256=Fingerprint $loadedCa;
        serverExpiresUtc=$renewed.NotAfter.ToUniversalTime().ToString('o');renewServerByUtc=$renewed.NotAfter.ToUniversalTime().AddDays(-30).ToString('o');
        caExpiresUtc=$loadedCa.NotAfter.ToUniversalTime().ToString('o');renewCaByUtc=$loadedCa.NotAfter.ToUniversalTime().AddDays(-90).ToString('o')}
    $issuance|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $candidate 'public/issuance.json') -Encoding utf8
    foreach($item in $before){if((Hash $item.path) -ne $item.sha256){throw 'Original recovery material changed; stop activation.'}}
    $result=@{schemaVersion=1;state='STAGED_ONLY';candidateDirectory=$candidate;originalsUnchanged=$true;previousServerSha256=$status.server.sha256;
        serverSha256=$issuance.serverSha256;caSha256=$issuance.caSha256;requiresClientTest=$true;activated=$false;trustChanged=$false}
    $result|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $candidate 'renewal.json') -Encoding utf8
    SaveResult $result
    [pscustomobject]$result
}finally{
    if($bstr -ne [IntPtr]::Zero){[Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)};$plain=$null
    foreach($object in @($renewed,$rsa,$oldPair,$loadedCa)){if($object){$object.Dispose()}}
}
