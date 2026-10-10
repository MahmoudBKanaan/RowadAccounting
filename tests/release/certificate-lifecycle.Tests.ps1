[CmdletBinding()]
param([string]$ResultPath,[string]$Python=$env:ROWAD_TEST_PYTHON)
$ErrorActionPreference='Stop';$PSNativeCommandUseErrorActionPreference=$false
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$issuer=Join-Path $repo 'deployment/scripts/New-ProductionTls.ps1';$manager=Join-Path $repo 'deployment/scripts/Manage-ProductionTls.ps1'
$root=Join-Path 'C:\RowadData\secrets\tls-lifecycle-qualification' ([guid]::NewGuid().ToString('N'))
$cases=[Collections.Generic.List[object]]::new()
$record=@{instruction=132;schemaVersion=1;state='RUNNING';scope='ISOLATED_CERTIFICATE_LIFECYCLE';isolatedFixturePath=$root;productionCertificatesChanged=$false;installedClientsTested=$false;launchApproved=$false}
function Require([bool]$ok,$message){if(-not $ok){throw $message}}
function NoLinks($path){$walk=[IO.Path]::GetFullPath($path);while($walk){if((Test-Path -LiteralPath $walk) -and ((Get-Item -LiteralPath $walk -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked fixture path refused.'};$walk=[IO.Path]::GetDirectoryName($walk)}}
function Protected($path){
    NoLinks $path;$null=New-Item -ItemType Directory -Path $path -Force
    $acl=[Security.AccessControl.DirectorySecurity]::new();$acl.SetAccessRuleProtection($true,$false)
    $owner=[Security.Principal.WindowsIdentity]::GetCurrent().User;$acl.SetOwner($owner)
    foreach($id in @($owner.Value,'S-1-5-18','S-1-5-32-544')){$acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new([Security.Principal.SecurityIdentifier]::new($id),'FullControl','ContainerInherit,ObjectInherit','None','Allow'))}
    Set-Acl -LiteralPath $path -AclObject $acl
}
function Case($name,[scriptblock]$action){& $action;$cases.Add(@{name=$name;result='PASS'});Write-Output "PASS $name"}
function Hash($path){(Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()}
$plain=$null;$password=$null;$certificate=$null
try{
    Protected $root
    foreach($generation in @('original','rollover')){Protected (Join-Path $root $generation);foreach($part in @('ca','server','public')){Protected (Join-Path $root "$generation/$part")}}
    $plain=[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(48));$password=ConvertTo-SecureString $plain -AsPlainText -Force
    foreach($generation in @('original','rollover')){
        & $issuer -ReservedIp 192.168.1.3 -ReservationVerified -CaPassword $password -CaDirectory (Join-Path $root "$generation/ca") -ServerDirectory (Join-Path $root "$generation/server") -PublicDirectory (Join-Path $root "$generation/public") | Out-Null
    }
    $source=@{CaDirectory=(Join-Path $root 'original/ca');ServerDirectory=(Join-Path $root 'original/server');PublicDirectory=(Join-Path $root 'original/public')}
    $old=@(Get-ChildItem -LiteralPath (Join-Path $root 'original') -File -Recurse|ForEach-Object{@{path=$_.FullName;sha256=Hash $_.FullName}})
    $certificate=[Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPem([IO.File]::ReadAllText((Join-Path $root 'original/server/fullchain.pem')))
    Case 'actual certificate dates and fingerprints visible' {$s=& $manager @source;Require ($s.state -eq 'OK' -and $s.server.expiresAtUtc -and $s.ca.renewByUtc) 'Expected verified local file status.'}
    Case 'missing certificates are not healthy' {$s=& $manager -ServerDirectory (Join-Path $root 'missing') -PublicDirectory (Join-Path $root 'missing');Require ($s.state -eq 'MISSING') 'Missing certificates misreported.'}
    Case 'status output cannot overwrite issuance or key material' {
        foreach($output in @((Join-Path $source.PublicDirectory 'issuance.json'),(Join-Path $source.ServerDirectory 'privkey.pem'))){
            $rejected=$false;try{& $manager @source -ResultPath $output}catch{$rejected=$_.Exception.Message -match 'separate JSON'};Require $rejected 'Status result overwrote recovery material.'
        }
    }
    Case 'server warning begins at 30-day lead' {$s=& $manager @source -ReferenceTimeUtc ([DateTimeOffset]$certificate.NotAfter.ToUniversalTime()).AddDays(-30);Require ($s.state -eq 'SERVER_RENEWAL_DUE' -and $s.referenceTimeOverridden) 'Expiry warning missing.'}
    Case 'expired certificate never healthy' {$s=& $manager @source -ReferenceTimeUtc ([DateTimeOffset]$certificate.NotAfter.ToUniversalTime()).AddSeconds(1);Require ($s.state -eq 'EXPIRED') 'Expired certificate misreported.'}
    Case 'not-yet-valid certificate visible' {$s=& $manager @source -ReferenceTimeUtc ([DateTimeOffset]$certificate.NotBefore.ToUniversalTime()).AddSeconds(-1);Require ($s.state -eq 'NOT_YET_VALID') 'Clock/validity warning missing.'}
    Case 'CA warning begins before CA expiry independently of leaf expiry' {
        # Synthetic long-lived PUBLIC leaf only, to exercise the CA warning at
        # a future reference time. Production leaves still use 397 days.
        $warning=Join-Path $root 'ca-warning';Protected $warning;Protected (Join-Path $warning 'server');Protected (Join-Path $warning 'public')
        $signer=$null;$key=$null;$longLeaf=$null
        try{
            $signer=[Security.Cryptography.X509Certificates.X509Certificate2]::new((Join-Path $source.CaDirectory 'rowad-local-ca.pfx'),$plain,[Security.Cryptography.X509Certificates.X509KeyStorageFlags]::EphemeralKeySet)
            $key=[Security.Cryptography.RSA]::Create(2048)
            $request=[Security.Cryptography.X509Certificates.CertificateRequest]::new('CN=192.168.1.3',$key,[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)
            $request.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509BasicConstraintsExtension]::new($false,$false,0,$true))
            $eku=[Security.Cryptography.OidCollection]::new();$null=$eku.Add([Security.Cryptography.Oid]::new('1.3.6.1.5.5.7.3.1'))
            $request.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509EnhancedKeyUsageExtension]::new($eku,$true))
            $san=[Security.Cryptography.X509Certificates.SubjectAlternativeNameBuilder]::new();$san.AddIpAddress([Net.IPAddress]::Parse('192.168.1.3'));$request.CertificateExtensions.Add($san.Build())
            $longLeaf=$request.Create($signer,[DateTimeOffset]::UtcNow.AddMinutes(-2),([DateTimeOffset]$signer.NotAfter.ToUniversalTime()).AddDays(-1),[byte[]](1,2,3,4,5,6,7,8))
            [IO.File]::WriteAllText((Join-Path $warning 'server/fullchain.pem'),$longLeaf.ExportCertificatePem()+[Environment]::NewLine+$signer.ExportCertificatePem())
            Copy-Item -LiteralPath (Join-Path $source.PublicDirectory 'rowad-local-ca.crt') -Destination (Join-Path $warning 'public/rowad-local-ca.crt')
            $metadata=Get-Content -LiteralPath (Join-Path $source.PublicDirectory 'issuance.json') -Raw|ConvertFrom-Json
            $metadata.serverSha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($longLeaf.RawData))
            $metadata|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $warning 'public/issuance.json') -Encoding utf8
            $s=& $manager -ServerDirectory (Join-Path $warning 'server') -PublicDirectory (Join-Path $warning 'public') -ReferenceTimeUtc ([DateTimeOffset]$signer.NotAfter.ToUniversalTime()).AddDays(-80)
            Require ($s.state -eq 'CA_ROLLOVER_DUE' -and $s.server.daysRemaining -gt 30) 'CA warning was hidden by leaf expiry.'
        }finally{foreach($object in @($longLeaf,$key,$signer)){if($object){$object.Dispose()}}}
    }
    $candidate=Join-Path $root 'candidate'
    Case 'unverified allocation blocks production renewal' {$rejected=$false;try{& $manager @source -Operation StageRenewal -CandidateDirectory $candidate -CaPassword $password}catch{$rejected=$_.Exception.Message -match 'exclusive'};Require $rejected 'Unverified allocation accepted.';Require (-not(Test-Path -LiteralPath $candidate)) 'Rejected renewal wrote keys.'}
    Case 'renewal cannot override the system clock' {$rejected=$false;try{& $manager @source -Operation StageRenewal -CandidateDirectory $candidate -CaPassword $password -ReservationVerified -ReferenceTimeUtc ([DateTimeOffset]::UtcNow)}catch{$rejected=$_.Exception.Message -match 'system clock'};Require $rejected 'Renewal time override accepted.'}
    Case 'incorrect CA recovery password rejected' {$wrong=ConvertTo-SecureString 'wrong-fixture-password-not-logged' -AsPlainText -Force;try{$rejected=$false;try{& $manager @source -Operation StageRenewal -CandidateDirectory $candidate -CaPassword $wrong -ReservationVerified}catch{$rejected=$true};Require $rejected 'Wrong CA password accepted.'}finally{$wrong.Dispose()}}
    Case 'different CA private recovery material rejected' {
        $rejected=$false
        try{& $manager -ServerDirectory $source.ServerDirectory -PublicDirectory $source.PublicDirectory -CaDirectory (Join-Path $root 'rollover/ca') -Operation StageRenewal -CandidateDirectory $candidate -CaPassword $password -ReservationVerified}catch{$rejected=$_.Exception.Message -match 'does not match'}
        Require ($rejected -and -not(Test-Path -LiteralPath $candidate)) 'Wrong CA recovery key accepted.'
    }
    Case 'renewal stages a new leaf/key under the unchanged CA' {
        $r=& $manager @source -Operation StageRenewal -CandidateDirectory $candidate -CaPassword $password -ReservationVerified
        Require ($r.state -eq 'STAGED_ONLY' -and $r.originalsUnchanged -and -not $r.activated -and -not $r.trustChanged -and $r.serverSha256 -ne $r.previousServerSha256) 'Renewal staging contract failed.'
        $s=& $manager -ServerDirectory (Join-Path $candidate 'server') -PublicDirectory (Join-Path $candidate 'public')
        Require ($s.state -eq 'OK' -and $s.ca.sha256 -eq $r.caSha256) 'Renewed certificate status failed.'
    }
    Case 'existing candidate cannot be overwritten' {$rejected=$false;try{& $manager @source -Operation StageRenewal -CandidateDirectory $candidate -CaPassword $password -ReservationVerified}catch{$rejected=$_.Exception.Message -match 'fresh directory'};Require $rejected 'Existing candidate overwritten.'}
    Case 'client export contains only verified public CA and receipt' {
        $export=Join-Path $root 'client-export'
        & (Join-Path $repo 'deployment/scripts/Export-OperatingPcCertificate.ps1') -PublicDirectory (Join-Path $candidate 'public') -ServerDirectory (Join-Path $candidate 'server') -OutputDirectory $export | Out-Null
        $files=@(Get-ChildItem -LiteralPath $export -File)
        Require ($files.Count -eq 2 -and -not @($files|Where-Object {$_.Name -notin @('rowad-local-ca.crt','public-ca-export.json')}).Count) 'Unexpected client export material.'
        Require ((Hash (Join-Path $export 'rowad-local-ca.crt')) -eq (Hash (Join-Path $source.PublicDirectory 'rowad-local-ca.crt'))) 'Client CA changed during same-CA renewal.'
        Require (-not([IO.File]::ReadAllText((Join-Path $export 'rowad-local-ca.crt')) -match 'PRIVATE KEY')) 'Private key in public export.'
    }
    Case 'mismatched certificate generation cannot be exported' {
        $export=Join-Path $root 'invalid-export';$rejected=$false
        try{& (Join-Path $repo 'deployment/scripts/Export-OperatingPcCertificate.ps1') -PublicDirectory (Join-Path $root 'rollover/public') -ServerDirectory $source.ServerDirectory -OutputDirectory $export}catch{$rejected=$_.Exception.Message -match 'not usable'}
        Require ($rejected -and -not(Test-Path -LiteralPath $export)) 'Mismatched public CA exported.'
    }
    Case 'strict TLS clients validate renewal and overlapping CA rollover' {
        if(-not $Python){$Python=(Get-Command python -ErrorAction Stop).Source}
        & $Python (Join-Path $PSScriptRoot 'certificate-renewal-client.py') $root
        Require ($LASTEXITCODE -eq 0) 'Strict client handshakes failed.'
        $record.client=Get-Content -LiteralPath (Join-Path $root 'client-result.json') -Raw|ConvertFrom-Json
        Require ($record.client.result -eq 'PASS' -and $record.client.cases.Count -eq 6) 'Client evidence incomplete.'
    }
    Case 'protected original CA and server recovery files unchanged' {foreach($file in $old){Require ((Hash $file.path) -eq $file.sha256) 'Original recovery material changed.'}}
    Case 'mismatched public CA status is invalid' {
        $s=& $manager -ServerDirectory (Join-Path $root 'original/server') -PublicDirectory (Join-Path $root 'rollover/public')
        Require ($s.state -eq 'INVALID') 'Mismatched generation marked healthy.'
    }
    $record.state='PASS'
}catch{$record.state='FAIL';$record.error=$_.Exception.Message;throw}
finally{
    if($certificate){$certificate.Dispose()};if($password){$password.Dispose()};$plain=$null
    $full=[IO.Path]::GetFullPath($root);Require ($full.StartsWith('C:\RowadData\secrets\tls-lifecycle-qualification\',[StringComparison]::OrdinalIgnoreCase) -and [IO.Path]::GetFileName($full) -match '^[a-f0-9]{32}$') 'Unsafe TLS fixture cleanup.'
    NoLinks $full
    if(Test-Path -LiteralPath $full){Require (-not @(Get-ChildItem -LiteralPath $full -Recurse -Force|Where-Object{$_.Attributes -band [IO.FileAttributes]::ReparsePoint}).Count) 'Linked cleanup refused.';Remove-Item -LiteralPath $full -Recurse -Force}
    $record.fixtureKeysRemoved=-not(Test-Path -LiteralPath $full);$record.cases=@($cases.ToArray());$record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
    if($ResultPath){$record|ConvertTo-Json -Depth 12|Set-Content -LiteralPath $ResultPath -Encoding utf8}
}
Write-Output "PASS $($cases.Count) lifecycle checks and 6 strict TLS clients; installed clients/browser rollover NOT RUN."
