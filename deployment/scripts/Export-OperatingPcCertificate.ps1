[CmdletBinding()]
param(
    [string] $PublicDirectory = 'C:\RowadData\config\pki-public',
    [string] $ServerDirectory = 'C:\RowadData\secrets\tls-server',
    [string] $OutputDirectory = (Join-Path $PSScriptRoot '..\..\operating-pc-certificate')
)

$ErrorActionPreference = 'Stop'
function Assert-NoLinks([string]$Path) {
    $walk=[IO.Path]::GetFullPath($Path)
    while($walk){
        if((Test-Path -LiteralPath $walk) -and ((Get-Item -LiteralPath $walk -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked certificate export path refused.'}
        $walk=[IO.Path]::GetDirectoryName($walk)
    }
}
$certificatePath = Join-Path $PublicDirectory 'rowad-local-ca.crt'
$issuancePath = Join-Path $PublicDirectory 'issuance.json'
foreach ($path in @($certificatePath, $issuancePath)) {
    Assert-NoLinks $path
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "Required production CA file is missing: $path"
    }
}
$status=& (Join-Path $PSScriptRoot 'Manage-ProductionTls.ps1') -ServerDirectory $ServerDirectory -PublicDirectory $PublicDirectory
if($status.state -notin @('OK','SERVER_RENEWAL_DUE','CA_ROLLOVER_DUE')){throw "Production certificate generation is not usable: $($status.state)."}

$certificateText = [IO.File]::ReadAllText($certificatePath)
if (($certificateText | Select-String -Pattern '-----BEGIN CERTIFICATE-----' -AllMatches).Matches.Count -ne 1 -or
    $certificateText -match 'PRIVATE KEY') {
    throw 'The client file must contain exactly one public certificate and no private key.'
}
$certificate = Get-PfxCertificate -FilePath $certificatePath
$caExtension = $certificate.Extensions |
    Where-Object { $_ -is [Security.Cryptography.X509Certificates.X509BasicConstraintsExtension] } |
    Select-Object -First 1
if ($certificate.HasPrivateKey -or -not $caExtension -or -not $caExtension.CertificateAuthority) {
    throw 'The client file is not a public CA certificate.'
}

$issuance = Get-Content -LiteralPath $issuancePath -Raw | ConvertFrom-Json
$actualSha256 = [Convert]::ToHexString(
    [Security.Cryptography.SHA256]::HashData($certificate.RawData))
if ($actualSha256 -ne [string]$issuance.caSha256 -or
    $issuance.endpoint -ne 'https://192.168.1.3/' -or
    $issuance.san -ne 'IP:192.168.1.3') {
    throw 'The public CA certificate does not match the approved LAN issuance record.'
}

$destination = Join-Path $OutputDirectory 'rowad-local-ca.crt'
Assert-NoLinks $destination
if([IO.Path]::GetFullPath($destination) -eq [IO.Path]::GetFullPath($certificatePath)){throw 'Export destination must be separate from protected source.'}
New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
Copy-Item -LiteralPath $certificatePath -Destination $destination -Force
$copied = Get-PfxCertificate -FilePath $destination
if ($copied.Thumbprint -ne $certificate.Thumbprint) {
    throw 'The copied certificate does not match the protected host copy.'
}
$receiptPath=Join-Path $OutputDirectory 'public-ca-export.json'
Assert-NoLinks $receiptPath
@{schemaVersion=1;scope='PUBLIC_CA_ONLY';endpoint=$issuance.endpoint;caSha256=$actualSha256;
    expiresAtUtc=$certificate.NotAfter.ToUniversalTime().ToString('o');exportedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');
    privateMaterialIncluded=$false;clientTrustVerified=$false}|ConvertTo-Json|Set-Content -LiteralPath $receiptPath -Encoding utf8
Write-Output "Public CA certificate ready: $destination"
Write-Output "SHA-256: $actualSha256"
Write-Output "Expires: $($certificate.NotAfter.ToString('yyyy-MM-dd'))"
$copied.Dispose();$certificate.Dispose()
