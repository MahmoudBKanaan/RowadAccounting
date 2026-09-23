param(
    [Parameter(Mandatory = $true)]
    [ValidateScript({ $_.Equals('192.168.1.3') })]
    [string] $ReservedIp,
    [Parameter(Mandatory = $true)]
    [switch] $ReservationVerified,
    [Security.SecureString] $CaPassword,
    [string] $CaDirectory = 'C:\RowadData\secrets\pki-ca',
    [string] $ServerDirectory = 'C:\RowadData\secrets\tls-server',
    [string] $PublicDirectory = 'C:\RowadData\config\pki-public'
)

$ErrorActionPreference = 'Stop'
if (-not $ReservationVerified) { throw 'Verify the permanent, conflict-free 192.168.1.3 allocation before issuance.' }
if ($PSVersionTable.PSVersion.Major -lt 7) { throw 'PowerShell 7 is required.' }

$paths = @($CaDirectory, $ServerDirectory, $PublicDirectory)
foreach ($path in $paths) {
    if (-not [IO.Path]::IsPathFullyQualified($path) -or $path -notmatch '^[A-Za-z]:\\' -or $path -match '(?i)onedrive') {
        throw "Use an absolute, local, non-synced certificate path: $path"
    }
    if (-not (Test-Path -LiteralPath $path -PathType Container)) { throw "Pre-create protected directory: $path" }
}
$caPfx = Join-Path $CaDirectory 'rowad-local-ca.pfx'
$caPem = Join-Path $PublicDirectory 'rowad-local-ca.crt'
$leafPem = Join-Path $ServerDirectory 'fullchain.pem'
$keyPem = Join-Path $ServerDirectory 'privkey.pem'
$record = Join-Path $PublicDirectory 'issuance.json'
foreach ($path in @($caPfx, $caPem, $leafPem, $keyPem, $record)) {
    if (Test-Path -LiteralPath $path) { throw "Refusing to overwrite existing certificate material: $path" }
}

if (-not $CaPassword) { $CaPassword = Read-Host 'Choose and separately escrow the CA PFX recovery password' -AsSecureString }
if ($caPassword.Length -lt 20) { throw 'CA recovery password must contain at least 20 characters.' }
$bstr = [IntPtr]::Zero
$plainPassword = $null
$caRsa = $null
$leafRsa = $null
$ca = $null
$leaf = $null
try {
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($caPassword)
    $plainPassword = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
    $now = [DateTimeOffset]::UtcNow
    $caRsa = [Security.Cryptography.RSA]::Create(4096)
    $caRequest = [Security.Cryptography.X509Certificates.CertificateRequest]::new(
        'CN=Rowad Local Root CA', $caRsa, [Security.Cryptography.HashAlgorithmName]::SHA256,
        [Security.Cryptography.RSASignaturePadding]::Pkcs1)
    $caRequest.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509BasicConstraintsExtension]::new($true, $false, 0, $true))
    $caUsage = [Security.Cryptography.X509Certificates.X509KeyUsageFlags]::KeyCertSign -bor [Security.Cryptography.X509Certificates.X509KeyUsageFlags]::CrlSign
    $caRequest.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509KeyUsageExtension]::new($caUsage, $true))
    $caRequest.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509SubjectKeyIdentifierExtension]::new($caRequest.PublicKey, $false))
    $ca = $caRequest.CreateSelfSigned($now.AddMinutes(-5), $now.AddYears(10))

    $leafRsa = [Security.Cryptography.RSA]::Create(3072)
    $leafRequest = [Security.Cryptography.X509Certificates.CertificateRequest]::new(
        'CN=192.168.1.3', $leafRsa, [Security.Cryptography.HashAlgorithmName]::SHA256,
        [Security.Cryptography.RSASignaturePadding]::Pkcs1)
    $leafRequest.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509BasicConstraintsExtension]::new($false, $false, 0, $true))
    $leafUsage = [Security.Cryptography.X509Certificates.X509KeyUsageFlags]::DigitalSignature -bor [Security.Cryptography.X509Certificates.X509KeyUsageFlags]::KeyEncipherment
    $leafRequest.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509KeyUsageExtension]::new($leafUsage, $true))
    $eku = [Security.Cryptography.OidCollection]::new()
    [void] $eku.Add([Security.Cryptography.Oid]::new('1.3.6.1.5.5.7.3.1'))
    $leafRequest.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509EnhancedKeyUsageExtension]::new($eku, $true))
    $san = [Security.Cryptography.X509Certificates.SubjectAlternativeNameBuilder]::new()
    $san.AddIpAddress([Net.IPAddress]::Parse($ReservedIp))
    $leafRequest.CertificateExtensions.Add($san.Build())
    $leafRequest.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509SubjectKeyIdentifierExtension]::new($leafRequest.PublicKey, $false))
    $serial = [byte[]]::new(16)
    [Security.Cryptography.RandomNumberGenerator]::Fill($serial)
    $serial[0] = $serial[0] -band 0x7f
    $leaf = $leafRequest.Create($ca, $now.AddMinutes(-5), $now.AddDays(397), $serial)

    # Private material stays in separate protected host directories. No private
    # bytes, password or PFX are written into the repository or public CA folder.
    [IO.File]::WriteAllBytes($caPfx, $ca.Export([Security.Cryptography.X509Certificates.X509ContentType]::Pkcs12, $plainPassword))
    [IO.File]::WriteAllText($keyPem, $leafRsa.ExportPkcs8PrivateKeyPem())
    [IO.File]::WriteAllText($leafPem, $leaf.ExportCertificatePem() + [Environment]::NewLine + $ca.ExportCertificatePem())
    [IO.File]::WriteAllText($caPem, $ca.ExportCertificatePem())
    $metadata = [ordered]@{
        endpoint = 'https://192.168.1.3/'
        issuedUtc = $now.ToString('o')
        serverExpiresUtc = $leaf.NotAfter.ToUniversalTime().ToString('o')
        renewServerByUtc = $leaf.NotAfter.ToUniversalTime().AddDays(-30).ToString('o')
        caExpiresUtc = $ca.NotAfter.ToUniversalTime().ToString('o')
        renewCaByUtc = $ca.NotAfter.ToUniversalTime().AddDays(-90).ToString('o')
        caSha256 = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($ca.RawData))
        serverSha256 = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($leaf.RawData))
        san = "IP:$ReservedIp"
    }
    [IO.File]::WriteAllText($record, ($metadata | ConvertTo-Json -Depth 3))
    Write-Output "Issued local CA and server certificate for IP:$ReservedIp. Public fingerprint and renewal dates: $record"
} finally {
    if ($bstr -ne [IntPtr]::Zero) { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
    $plainPassword = $null
    if ($leaf) { $leaf.Dispose() }
    if ($ca) { $ca.Dispose() }
    if ($leafRsa) { $leafRsa.Dispose() }
    if ($caRsa) { $caRsa.Dispose() }
}
