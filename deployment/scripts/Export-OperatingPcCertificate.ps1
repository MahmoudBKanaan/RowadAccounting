[CmdletBinding()]
param(
    [string] $PublicDirectory = 'C:\RowadData\config\pki-public',
    [string] $OutputDirectory = (Join-Path $PSScriptRoot '..\..\operating-pc-certificate')
)

$ErrorActionPreference = 'Stop'
$certificatePath = Join-Path $PublicDirectory 'rowad-local-ca.crt'
$issuancePath = Join-Path $PublicDirectory 'issuance.json'
foreach ($path in @($certificatePath, $issuancePath)) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "Required production CA file is missing: $path"
    }
}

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

New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
$destination = Join-Path $OutputDirectory 'rowad-local-ca.crt'
Copy-Item -LiteralPath $certificatePath -Destination $destination -Force
$copied = Get-PfxCertificate -FilePath $destination
if ($copied.Thumbprint -ne $certificate.Thumbprint) {
    throw 'The copied certificate does not match the protected host copy.'
}
Write-Output "Public CA certificate ready: $destination"
Write-Output "SHA-256: $actualSha256"
Write-Output "Expires: $($certificate.NotAfter.ToString('yyyy-MM-dd'))"
