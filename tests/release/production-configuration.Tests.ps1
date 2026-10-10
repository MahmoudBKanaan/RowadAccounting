#Requires -Version 7.3
[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/Production-Configuration.ps1')
$parent=[IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')
$root=Join-Path $parent ('rowad-production-config-tests-' + [guid]::NewGuid().ToString('N'))
function Assert([bool] $Value,[string] $Message) { if (-not $Value) { throw "FAIL: $Message" } }
function Reject([scriptblock] $Action,[string] $Expected) {
    $caught=''
    try { & $Action | Out-Null } catch { $caught=$_.Exception.Message }
    Assert ($caught.Contains($Expected)) "Expected '$Expected', got '$caught'"
}
try {
    [void](New-Item -ItemType Directory -Path $root)
    Set-RowadConfigurationAcl $root
    $hostRoot=Join-Path $root 'host'; New-RowadConfigurationDirectory $hostRoot
    $desktop=Join-Path $root 'Desktop'; New-RowadConfigurationDirectory $desktop
    $draft=@{hostDataRoot=$hostRoot;reservedIp='192.168.1.3';httpsPort=443;minimumFreeGiB=245
        desktopBackupRoot=(Join-Path $desktop 'نسخ_رواد_الاحتياطية');caCertificatePath=(Join-Path $hostRoot 'config/pki-public/rowad-local-ca.crt')
        bundlePath=$null;approvedManifestSha256=$null;managerUsername=$null;managerDisplayName=$null}
    $output=Initialize-RowadProductionFiles $repo $hostRoot $desktop $draft | Out-String
    $maps=Get-RowadProductionConfigurationMaps $repo $hostRoot
    $first=Get-RowadProductionCredentials $hostRoot $maps.runtime
    Assert ($first.Count -eq 6 -and -not $output) 'Preparation produces six distinct protected secrets without printing them.'
    $before=(Get-FileHash -LiteralPath (Join-Path $hostRoot 'secrets/app.env') -Algorithm SHA256).Hash
    Initialize-RowadProductionFiles $repo $hostRoot $desktop $draft
    $after=(Get-FileHash -LiteralPath (Join-Path $hostRoot 'secrets/app.env') -Algorithm SHA256).Hash
    $second=Get-RowadProductionCredentials $hostRoot $maps.runtime
    Assert ($before -ceq $after) 'Idempotent rerun preserves the entire app.env file.'
    foreach ($key in $first.Keys) { Assert ($first[$key] -ceq $second[$key]) 'All credentials remain unchanged on rerun.' }
    foreach ($relative in @('backup-commands','status','uploads/multipart-temp','reports-temp','config/production-preparation')) {
        Assert-RowadConfigurationAcl (Join-Path $hostRoot $relative)
    }
    Assert (-not (Test-Path -LiteralPath (Join-Path $hostRoot 'config/installation.json')) -and
        -not (Test-Path -LiteralPath (Join-Path $hostRoot 'config/release')) -and
        -not (Test-Path -LiteralPath (Join-Path $hostRoot 'config/setup.config.json'))) 'Preparation creates no installation or active config.'
    Assert (@(Get-ChildItem -LiteralPath (Join-Path $hostRoot 'status'),(Join-Path $hostRoot 'backup-commands') -File).Count -eq 0) 'No fake worker/backup/command status or scratch files remain.'
    $compose=Read-RowadConfigurationPairs ([IO.File]::ReadAllText((Join-Path $hostRoot 'config/production-preparation/production.env')))
    Assert (-not $compose['ROWAD_APP_DIGEST'] -and -not $compose['ROWAD_WEB_DIGEST']) 'Unapproved image identities remain blank.'
    $app=Read-RowadConfigurationPairs ([IO.File]::ReadAllText((Join-Path $hostRoot 'secrets/app.env')))
    Assert ($app['ROWAD_DB_URL'] -ceq 'jdbc:postgresql://db:5432/rowad' -and $app['ROWAD_UPLOAD_ROOT'] -ceq '/var/lib/rowad/uploads') 'Production DB and Linux application paths are explicit.'
    Write-Host 'PASS actual protected NTFS files/ACLs, distinct secrets, idempotence, mounted path separation and pending image gate.'

    # Reconcile the former three-secret app.env without rotating any value.
    $legacy=@{}; foreach ($key in @('ROWAD_DB_MIGRATION_PASSWORD','ROWAD_DB_RUNTIME_PASSWORD','ROWAD_MAINTENANCE_CONTROL_TOKEN')) { $legacy[$key]=$first[$key] }
    Write-RowadConfigurationFile (Join-Path $hostRoot 'secrets/app.env') (ConvertTo-RowadConfigurationEnv $legacy) -Reconcile
    Initialize-RowadProductionFiles $repo $hostRoot $desktop $draft
    $reconciled=Get-RowadProductionCredentials $hostRoot $maps.runtime
    foreach ($key in $first.Keys) { Assert ($first[$key] -ceq $reconciled[$key]) 'Legacy runtime reconciliation preserves credentials.' }
    $malformed=ConvertTo-RowadConfigurationEnv $legacy
    Reject { Read-RowadConfigurationPairs ($malformed + 'ROWAD_DB_RUNTIME_PASSWORD=hidden-duplicate') } 'invalid or duplicate'
    $legacy.ROWAD_DB_URL='jdbc:postgresql://db:5432/rowad_dev'
    Write-RowadConfigurationFile (Join-Path $hostRoot 'secrets/app.env') (ConvertTo-RowadConfigurationEnv $legacy) -Reconcile
    Reject { Initialize-RowadProductionFiles $repo $hostRoot $desktop $draft } 'unreviewed override'
    $legacy.Remove('ROWAD_DB_URL')
    $legacy.ROWAD_DB_RUNTIME_PASSWORD=$legacy.ROWAD_DB_MIGRATION_PASSWORD
    Write-RowadConfigurationFile (Join-Path $hostRoot 'secrets/app.env') (ConvertTo-RowadConfigurationEnv $legacy) -Reconcile
    Reject { Get-RowadProductionCredentials $hostRoot $maps.runtime } 'distinct 384-bit'
    $legacy.ROWAD_DB_RUNTIME_PASSWORD=$first['ROWAD_DB_RUNTIME_PASSWORD']
    Write-RowadConfigurationFile (Join-Path $hostRoot 'secrets/app.env') (ConvertTo-RowadConfigurationEnv $legacy) -Reconcile
    Initialize-RowadProductionFiles $repo $hostRoot $desktop $draft
    Write-Host 'PASS legacy reconciliation, duplicate keys, dev DB override and reused-credential rejection.'

    $policyPath=Join-Path $hostRoot 'config/upload-policy.properties'
    $policy=[IO.File]::ReadAllText($policyPath)
    $null=Assert-RowadProductionUploadPolicy $policyPath
    Write-RowadConfigurationFile $policyPath ($policy.Replace('pdf,ai','exe,pdf,ai')) -Reconcile
    Reject { Assert-RowadProductionUploadPolicy $policyPath } 'denied or archive'
    Write-RowadConfigurationFile $policyPath $policy -Reconcile
    $secretPath=Join-Path $hostRoot 'secrets/postgres-admin-password.txt'
    $null=& icacls.exe $secretPath /grant '*S-1-5-32-545:(R)'
    Assert ($LASTEXITCODE -eq 0) 'Fixture ACL mutation succeeded.'
    Reject { Get-RowadProductionCredentials $hostRoot $maps.runtime } 'unexpected ACL'
    Set-RowadConfigurationAcl $secretPath
    $link=Join-Path $root 'linked-host'
    [void](New-Item -ItemType Junction -Path $link -Target $hostRoot)
    Reject { Assert-RowadConfigurationPath $link } 'reparse point'
    Remove-Item -LiteralPath $link -Force
    Reject { Assert-RowadConfigurationPath 'C:\Users\fixture\OneDrive\RowadData' } 'non-cloud'
    Write-RowadConfigurationFile (Join-Path $hostRoot 'config/installation.json') "{}\n"
    Reject { Initialize-RowadProductionFiles $repo $hostRoot $desktop $draft } 'Installed/active'
    Remove-Item -LiteralPath (Join-Path $hostRoot 'config/installation.json')
    Reject { Test-RowadProductionTls $hostRoot '192.168.1.3' } 'TLS certificate, key'
    Write-Host 'PASS unsafe ACLs/links/cloud paths, denied uploads, installed-state refusal and missing TLS.'

    # Real disposable certificate/key pairs exercise offline X.509 verification.
    $caKey=[Security.Cryptography.RSA]::Create(2048)
    $serverKey=[Security.Cryptography.RSA]::Create(2048)
    $ca=$null; $leaf=$null
    $tlsPaths=@('secrets/tls-server/fullchain.pem','secrets/tls-server/privkey.pem','config/pki-public/rowad-local-ca.crt','config/pki-public/issuance.json')
    try {
        $now=[DateTimeOffset]::UtcNow
        $caReq=[Security.Cryptography.X509Certificates.CertificateRequest]::new('CN=Disposable test CA',$caKey,
            [Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)
        $caReq.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509BasicConstraintsExtension]::new($true,$false,0,$true))
        $caReq.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509KeyUsageExtension]::new(
            [Security.Cryptography.X509Certificates.X509KeyUsageFlags]::KeyCertSign,$true))
        $ca=$caReq.CreateSelfSigned($now.AddMinutes(-5),$now.AddYears(2))
        $leafReq=[Security.Cryptography.X509Certificates.CertificateRequest]::new('CN=192.168.1.3',$serverKey,
            [Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)
        $san=[Security.Cryptography.X509Certificates.SubjectAlternativeNameBuilder]::new()
        $san.AddIpAddress([Net.IPAddress]::Parse('192.168.1.3')); $leafReq.CertificateExtensions.Add($san.Build())
        $eku=[Security.Cryptography.OidCollection]::new(); [void]$eku.Add([Security.Cryptography.Oid]::new('1.3.6.1.5.5.7.3.1'))
        $leafReq.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509EnhancedKeyUsageExtension]::new($eku,$true))
        $leaf=$leafReq.Create($ca,$now.AddMinutes(-5),$now.AddYears(1),[byte[]](1,2,3,4))
        Write-RowadConfigurationFile (Join-Path $hostRoot $tlsPaths[0]) ($leaf.ExportCertificatePem()+"`n"+$ca.ExportCertificatePem())
        Write-RowadConfigurationFile (Join-Path $hostRoot $tlsPaths[1]) ($serverKey.ExportPkcs8PrivateKeyPem())
        Write-RowadConfigurationFile (Join-Path $hostRoot $tlsPaths[2]) ($ca.ExportCertificatePem())
        $issuance=@{san='IP:192.168.1.3';serverSha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($leaf.RawData))
            caSha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($ca.RawData))}
        Write-RowadConfigurationFile (Join-Path $hostRoot $tlsPaths[3]) ($issuance | ConvertTo-Json)
        $verified=Test-RowadProductionTls $hostRoot '192.168.1.3'
        Assert ($verified.serverSha256 -ieq $issuance.serverSha256) 'Valid key, IP SAN, chain and issuance identity pass.'
        Reject { Test-RowadProductionTls $hostRoot '192.168.1.4' } 'SAN does not exactly cover'
        $issuance.serverSha256='0'*64
        Write-RowadConfigurationFile (Join-Path $hostRoot $tlsPaths[3]) ($issuance | ConvertTo-Json) -Reconcile
        Reject { Test-RowadProductionTls $hostRoot '192.168.1.3' } 'issuance identity differs'
        Write-RowadConfigurationFile (Join-Path $hostRoot $tlsPaths[1]) ($caKey.ExportPkcs8PrivateKeyPem()) -Reconcile
        Reject { Test-RowadProductionTls $hostRoot '192.168.1.3' } 'key does not match'
        Write-Host 'PASS real disposable TLS chain/key/SAN verification and wrong-IP, forged-issuance and mismatched-key rejection.'
    } finally {
        if ($leaf) { $leaf.Dispose() }; if ($ca) { $ca.Dispose() }
        $caKey.Dispose(); $serverKey.Dispose()
        foreach ($relative in $tlsPaths) { if (Test-Path -LiteralPath (Join-Path $hostRoot $relative)) { Remove-Item -LiteralPath (Join-Path $hostRoot $relative) -Force } }
    }

    # No Docker or live LAN is touched. Report must stay blocked and never expose secrets.
    $report=Test-RowadProductionConfiguration $repo $hostRoot
    Assert ($report.state -eq 'PREPARED_NOT_READY' -and $report.blockedChecks -contains 'approved-release-and-loaded-image-identities' -and
        $report.blockedChecks -contains 'production-tls-files-and-identities' -and $report.blockedChecks -contains 'address-reservation-and-conflict-evidence') 'Missing prerequisites remain blocked.'
    $json=$report | ConvertTo-Json -Depth 14
    foreach ($value in $first.Values) { Assert (-not $json.Contains($value)) 'Verification output contains no secret values.' }
    Assert (-not $json.Contains('ROWAD_DB_MIGRATION_PASSWORD=')) 'Verification output omits secret-file contents.'
    Write-Host 'PASS redacted readiness reporting. No production files, database, images or network settings were changed.'
} finally {
    $first=$null; $second=$null; $legacy=$null; $reconciled=$null
    $resolved=[IO.Path]::GetFullPath($root)
    if ($resolved.StartsWith($parent + '\rowad-production-config-tests-',[StringComparison]::OrdinalIgnoreCase) -and (Test-Path -LiteralPath $resolved)) {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
