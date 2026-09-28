param(
    [Parameter(Mandatory = $true)]
    [string] $OutputDirectory,
    [string] $AdditionalIpAddress
)

$ErrorActionPreference = 'Stop'
if (-not [IO.Path]::IsPathFullyQualified($OutputDirectory)) {
    throw 'OutputDirectory must be an absolute, local, non-synced path.'
}
$resolvedPath = [IO.Path]::GetFullPath($OutputDirectory)
if ($resolvedPath -notmatch '^[A-Za-z]:\\') {
    throw 'OutputDirectory must be on a local drive, not a UNC share.'
}
if ($resolvedPath -match '(?i)onedrive') {
    throw 'Do not store even disposable certificate keys under OneDrive.'
}
$certificateName = if ($AdditionalIpAddress) { 'lan' } else { 'localhost' }
if ($AdditionalIpAddress) {
    $parsedIp = $null
    if (-not [Net.IPAddress]::TryParse($AdditionalIpAddress, [ref] $parsedIp) -or
        $parsedIp.AddressFamily -ne [Net.Sockets.AddressFamily]::InterNetwork -or
        $parsedIp.ToString() -ne $AdditionalIpAddress) {
        throw 'AdditionalIpAddress must be a canonical IPv4 address.'
    }
}
$certPath = Join-Path $resolvedPath "$certificateName.crt"
$keyPath = Join-Path $resolvedPath "$certificateName.key"
if ((Test-Path -LiteralPath $certPath) -or (Test-Path -LiteralPath $keyPath)) {
    throw 'A development certificate already exists. It was not overwritten.'
}
New-Item -ItemType Directory -Path $resolvedPath -Force | Out-Null

$rsa = [Security.Cryptography.RSA]::Create(3072)
try {
    $request = [Security.Cryptography.X509Certificates.CertificateRequest]::new(
        "CN=$(if ($AdditionalIpAddress) { $AdditionalIpAddress } else { 'localhost' })", $rsa,
        [Security.Cryptography.HashAlgorithmName]::SHA256,
        [Security.Cryptography.RSASignaturePadding]::Pkcs1
    )
    $request.CertificateExtensions.Add(
        [Security.Cryptography.X509Certificates.X509BasicConstraintsExtension]::new($false, $false, 0, $true)
    )
    $usage = [Security.Cryptography.X509Certificates.X509KeyUsageFlags]::DigitalSignature -bor
        [Security.Cryptography.X509Certificates.X509KeyUsageFlags]::KeyEncipherment
    $request.CertificateExtensions.Add(
        [Security.Cryptography.X509Certificates.X509KeyUsageExtension]::new($usage, $true)
    )
    $eku = [Security.Cryptography.OidCollection]::new()
    [void] $eku.Add([Security.Cryptography.Oid]::new('1.3.6.1.5.5.7.3.1'))
    $request.CertificateExtensions.Add(
        [Security.Cryptography.X509Certificates.X509EnhancedKeyUsageExtension]::new($eku, $false)
    )
    $san = [Security.Cryptography.X509Certificates.SubjectAlternativeNameBuilder]::new()
    $san.AddDnsName('localhost')
    $san.AddIpAddress([Net.IPAddress]::Parse('127.0.0.1'))
    if ($AdditionalIpAddress) { $san.AddIpAddress($parsedIp) }
    $request.CertificateExtensions.Add($san.Build())
    $certificate = $request.CreateSelfSigned(
        [DateTimeOffset]::UtcNow.AddMinutes(-5),
        [DateTimeOffset]::UtcNow.AddDays(30)
    )
    try {
        [IO.File]::WriteAllText($certPath, $certificate.ExportCertificatePem())
        [IO.File]::WriteAllText($keyPath, $rsa.ExportPkcs8PrivateKeyPem())
    } finally {
        $certificate.Dispose()
    }
} finally {
    $rsa.Dispose()
}
Write-Output "Created disposable HTTPS certificate at $certPath (30-day validity)."
Write-Output 'Trust this certificate on each development client before testing authenticated cookies.'
