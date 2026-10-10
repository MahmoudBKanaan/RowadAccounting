[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^[A-Fa-f0-9]{64}$')][string]$ExpectedCaSha256,
    [Parameter(Mandatory)][ValidatePattern('^[A-Fa-f0-9]{64}$')][string]$ExpectedServerSha256,
    [Parameter(Mandatory)][string]$ResultPath,
    [ValidateRange(1,65535)][int[]]$AdditionalBlockedPorts=@()
)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'Production-NetworkPolicy.ps1')
$target='192.168.1.3'
$record=@{schemaVersion=1;instruction=133;scope='SEPARATE_WORKSTATION_LAN_CHECK';state='RUNNING';client=$env:COMPUTERNAME;target=$target;endpoint='https://192.168.1.3/';observedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');ports=@();tls=$null;browserTrustVerified=$false;applicationLoginVerified=$false;outsideSubnetTested=$false;launchApproved=$false}
$record.verifiedInstructions=@(133,134);$record.privateRoutesVerified=$false;$record.httpsRoutes=@()
function TcpProbe([int]$Port) {
    $tcp=[Net.Sockets.TcpClient]::new()
    try{
        $task=$tcp.ConnectAsync($target,$Port)
        if(-not $task.Wait(2000)){return $false}
        return $tcp.Connected
    }catch{return $false}finally{$tcp.Dispose()}
}
function Fingerprint($cert){[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($cert.RawData))}
try {
    if($PSVersionTable.PSVersion.Major -lt 7){throw 'PowerShell 7 required.'}
    $addresses=@(Get-NetIPAddress -AddressFamily IPv4 -ErrorAction Stop)
    if($env:COMPUTERNAME -eq 'DESKTOP-SLO5H96' -or $target -in $addresses.IPAddress){throw 'Run this test on a separate workstation, never the production host.'}
    $lan=@($addresses|Where-Object {$_.IPAddress -match '^192\.168\.1\.(\d+)$' -and [int]$Matches[1] -gt 0 -and [int]$Matches[1] -lt 255 -and $_.PrefixLength -eq 24 -and $_.AddressState -eq 'Preferred'})
    if(-not $lan.Count){throw 'A separate workstation on the approved 192.168.1.0/24 LAN is required.'}
    if(443 -in $AdditionalBlockedPorts){throw '443 is the required HTTPS positive control and cannot be listed as blocked.'}
    foreach($port in @((@(443,80,5432,8080,9090,8443,18080,2375,2376)+$AdditionalBlockedPorts)|Select-Object -Unique)) {
        $connected=TcpProbe $port
        $record.ports+=@{port=$port;connected=$connected;expectedOpen=($port -eq 443)}
    }
    if(-not $record.ports[0].connected){throw 'HTTPS 443 is unreachable; closed private ports alone do not qualify the firewall.'}
    if(@($record.ports|Where-Object {$_.port -ne 443 -and $_.connected}).Count){throw 'An HTTP/backend/database/management port is reachable from this LAN workstation.'}
    foreach($probePath in (@('/')+@(Get-RowadPrivateIngressProbePaths))) {
    $tcp=$null;$ssl=$null;$leaf=$null;$chain=$null;$timer=$null;$reader=$null
    try {
        $tcp=[Net.Sockets.TcpClient]::new();$connect=$tcp.ConnectAsync($target,443)
        if(-not $connect.Wait(5000)) {throw 'HTTPS connect timed out.'}
        $record.clientSourceIp=$tcp.Client.LocalEndPoint.Address.ToString()
        if($record.clientSourceIp -notin $lan.IPAddress){throw 'HTTPS did not use the approved client LAN interface.'}
        # No certificate callback or custom trust override: use installed OS trust.
        $ssl=[Net.Security.SslStream]::new($tcp.GetStream(),$false)
        $options=[Net.Security.SslClientAuthenticationOptions]::new();$options.TargetHost=$target
        $options.EnabledSslProtocols=[Security.Authentication.SslProtocols]::Tls12 -bor [Security.Authentication.SslProtocols]::Tls13
        $options.CertificateRevocationCheckMode=[Security.Cryptography.X509Certificates.X509RevocationMode]::NoCheck
        $timer=[Threading.CancellationTokenSource]::new(10000)
        $ssl.AuthenticateAsClientAsync($options,$timer.Token).GetAwaiter().GetResult()
        $leaf=[Security.Cryptography.X509Certificates.X509Certificate2]::new($ssl.RemoteCertificate)
        if((Fingerprint $leaf) -ne $ExpectedServerSha256){throw 'Served leaf differs from protected production issuance.'}
        $chain=[Security.Cryptography.X509Certificates.X509Chain]::new()
        $chain.ChainPolicy.RevocationMode=[Security.Cryptography.X509Certificates.X509RevocationMode]::NoCheck
        $chain.ChainPolicy.DisableCertificateDownloads=$true
        if(-not $chain.Build($leaf) -or (Fingerprint $chain.ChainElements[$chain.ChainElements.Count-1].Certificate) -ne $ExpectedCaSha256){throw 'Served CA differs from expected installed production root.'}
        $ssl.ReadTimeout=5000;$ssl.WriteTimeout=5000
        $request=[Text.Encoding]::ASCII.GetBytes("GET $probePath HTTP/1.1`r`nHost: 192.168.1.3`r`nConnection: close`r`n`r`n")
        $ssl.Write($request);$ssl.Flush()
        $reader=[IO.StreamReader]::new($ssl,[Text.Encoding]::ASCII,$false,1024,$true)
        $line=$reader.ReadLine()
        $record.httpsRoutes+=@{path=$probePath;responseStatusLine=$line;hostnameAndFingerprintValidated=$true}
        Assert-RowadIngressHttpStatus $probePath $line
        if($probePath -eq '/'){$record.tls=@{state='PASS';hostnameValidated=$true;osTrustValidated=$true;caSha256=$ExpectedCaSha256;serverSha256=$ExpectedServerSha256;protocol=[string]$ssl.SslProtocol;responseStatusLine=$line;onlineRevocationChecked=$false}}
    }finally{foreach($item in @($reader,$chain,$leaf,$ssl,$tcp,$timer)){if($item){$item.Dispose()}}}
    }
    $record.privateRoutesVerified=$true
    $record.state='PASS_NETWORK_AND_OS_TLS_BROWSER_LOGIN_PENDING'
}catch{$record.state='FAIL_OR_REFUSED';$record.error=$_.Exception.Message}
finally{$record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');$record|ConvertTo-Json -Depth 10|Set-Content -LiteralPath $ResultPath -Encoding utf8}
[pscustomobject]$record
if($record.state -ne 'PASS_NETWORK_AND_OS_TLS_BROWSER_LOGIN_PENDING'){exit 1}
