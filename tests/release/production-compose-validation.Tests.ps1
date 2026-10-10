#Requires -Version 7.3
[CmdletBinding()]
param([switch] $WithRealCompose)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
foreach ($helper in @('Packaging-Contract','Offline-Images','Production-Configuration','Container-Hardening','Production-ComposeValidation')) {
    . (Join-Path $repo "deployment/scripts/$helper.ps1")
}
$actualPrivate=(Get-Command Invoke-RowadPrivateComposeProcess).ScriptBlock
$actualFinder=(Get-Command Find-RowadOfflineDocker).ScriptBlock
$parent=[IO.Path]::GetTempPath().TrimEnd('\')
$root=Join-Path $parent ('rowad-compose-validation-tests-'+[guid]::NewGuid().ToString('N'))
function Assert([bool] $Value,[string] $Message) { if (-not $Value) { throw "FAIL: $Message" } }
try {
    [void](New-Item -ItemType Directory -Path $root); Set-RowadConfigurationAcl $root
    $hostRoot=Join-Path $root 'host'; New-RowadConfigurationDirectory $hostRoot
    $desktop=Join-Path $root 'Desktop'; New-RowadConfigurationDirectory $desktop
    $bundle=Join-Path $root 'bundle'
    [void](New-Item -ItemType Directory -Path (Join-Path $bundle 'inventory/deployment') -Force)
    Copy-Item -LiteralPath (Join-Path $repo 'deployment/compose.yaml') -Destination (Join-Path $bundle 'inventory/deployment/compose.yaml')
    $script:images=@(@{service='app';pinnedReference=('rowad/app@sha256:'+('a'*64));imageId=('sha256:'+('a'*64))},
        @{service='web';pinnedReference=('rowad/web@sha256:'+('b'*64));imageId=('sha256:'+('b'*64))},
        @{service='db';pinnedReference='postgres@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652';imageId='sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'},
        @{service='maintenance';pinnedReference=('rowad/maintenance@sha256:'+('c'*64));imageId=('sha256:'+('c'*64))})
    $draft=@{hostDataRoot=$hostRoot;reservedIp='192.168.1.3';httpsPort=443;minimumFreeGiB=245;desktopBackupRoot=(Join-Path $desktop 'نسخ_رواد_الاحتياطية')
        caCertificatePath=(Join-Path $hostRoot 'config/pki-public/rowad-local-ca.crt');bundlePath=$bundle;approvedManifestSha256=('d'*64)
        managerUsername='approved-fixture-manager';managerDisplayName='مدير تجريبي'}
    Initialize-RowadProductionFiles $repo $hostRoot $desktop $draft $script:images
    New-RowadConfigurationDirectory (Join-Path $hostRoot 'config/release')
    $compose=Join-Path $hostRoot 'config/release/compose.yaml'
    $envFile=Join-Path $hostRoot 'config/release/production.env'
    $setup=Join-Path $hostRoot 'config/setup.config.json'
    Write-RowadConfigurationFile $compose ([IO.File]::ReadAllText((Join-Path $repo 'deployment/compose.yaml')))
    Write-RowadConfigurationFile $envFile ([IO.File]::ReadAllText((Join-Path $hostRoot 'config/production-preparation/production.env')))
    Write-RowadConfigurationFile $setup ($draft | ConvertTo-Json)
    $script:maps=Get-RowadProductionConfigurationMaps $repo $hostRoot $script:images
    $script:secrets=Get-RowadProductionCredentials $hostRoot $script:maps.runtime
    $script:hostRoot=$hostRoot
    $script:fixture=Get-Content -LiteralPath (Join-Path $PSScriptRoot 'fixtures/container-hardening.compose.json') -Raw

    $caKey=[Security.Cryptography.RSA]::Create(2048); $leafKey=[Security.Cryptography.RSA]::Create(2048)
    $ca=$null; $leaf=$null
    try {
        $now=[DateTimeOffset]::UtcNow
        $caReq=[Security.Cryptography.X509Certificates.CertificateRequest]::new('CN=Disposable compose CA',$caKey,
            [Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)
        $caReq.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509BasicConstraintsExtension]::new($true,$false,0,$true))
        $caReq.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509KeyUsageExtension]::new([Security.Cryptography.X509Certificates.X509KeyUsageFlags]::KeyCertSign,$true))
        $ca=$caReq.CreateSelfSigned($now.AddMinutes(-5),$now.AddYears(2))
        $leafReq=[Security.Cryptography.X509Certificates.CertificateRequest]::new('CN=192.168.1.3',$leafKey,
            [Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)
        $san=[Security.Cryptography.X509Certificates.SubjectAlternativeNameBuilder]::new(); $san.AddIpAddress([Net.IPAddress]::Parse('192.168.1.3'))
        $leafReq.CertificateExtensions.Add($san.Build())
        $eku=[Security.Cryptography.OidCollection]::new(); [void]$eku.Add([Security.Cryptography.Oid]::new('1.3.6.1.5.5.7.3.1'))
        $leafReq.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509EnhancedKeyUsageExtension]::new($eku,$true))
        $leaf=$leafReq.Create($ca,$now.AddMinutes(-5),$now.AddYears(1),[byte[]](5,6,7,8))
        Write-RowadConfigurationFile (Join-Path $hostRoot 'secrets/tls-server/fullchain.pem') ($leaf.ExportCertificatePem()+"`n"+$ca.ExportCertificatePem())
        Write-RowadConfigurationFile (Join-Path $hostRoot 'secrets/tls-server/privkey.pem') ($leafKey.ExportPkcs8PrivateKeyPem())
        Write-RowadConfigurationFile (Join-Path $hostRoot 'config/pki-public/rowad-local-ca.crt') ($ca.ExportCertificatePem())
        Write-RowadConfigurationFile (Join-Path $hostRoot 'config/pki-public/issuance.json') (@{san='IP:192.168.1.3'
            serverSha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($leaf.RawData))
            caSha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($ca.RawData))} | ConvertTo-Json)
    } finally { if ($ca) { $ca.Dispose() }; if ($leaf) { $leaf.Dispose() }; $caKey.Dispose(); $leafKey.Dispose() }

    function Render([bool] $Resolved) {
        $c=$script:fixture | ConvertFrom-Json -AsHashtable; $c.name='rowad'
        foreach ($role in $c.services.Values) { foreach ($mount in $role.volumes) {
            if ($mount.type -eq 'bind') { $mount.source=$mount.source.Replace('C:/RowadHardeningFixture',$script:hostRoot.Replace('\','/')) }
        } }
        $c.secrets.postgres_admin_password.file=(Join-Path $script:hostRoot 'secrets/postgres-admin-password.txt').Replace('\','/')
        $c.services.app.env_file[0].path=(Join-Path $script:hostRoot 'secrets/app.env').Replace('\','/')
        if ($Resolved) {
            foreach ($key in $script:maps.runtime.Keys) { $c.services.app.environment[$key]=$script:maps.runtime[$key] }
            foreach ($key in @('ROWAD_DB_MIGRATION_PASSWORD','ROWAD_DB_RUNTIME_PASSWORD','ROWAD_MAINTENANCE_CONTROL_TOKEN')) { $c.services.app.environment[$key]=$script:secrets[$key] }
            [void]$c.services.app.Remove('env_file')
        }
        if ($script:mode -eq 'platform') { $c.services.web.platform='linux/arm64' }
        if ($script:mode -eq 'compose-dev' -or ($script:mode -eq 'resolved-dev' -and $Resolved)) { $c.services.app.environment.SPRING_PROFILES_ACTIVE='prod,dev' }
        if ($script:mode -eq 'compose-profile') { $c.services.app.profiles=@('development') }
        return $c
    }
    function Find-RowadOfflineDocker { return 'SIMULATED_DOCKER_NO_EXECUTION' }
    function Get-RowadApprovedConfigurationImages { return $script:images }
    $script:calls=[Collections.Generic.List[object]]::new()
    function Invoke-RowadPrivateComposeProcess([string] $Executable,[string[]] $Arguments,[int] $TimeoutSeconds=30) {
        $script:calls.Add(@($Arguments))
        $output=''; $code=0
        switch ($Arguments[0]) {
            'compose' {
                Assert ($Arguments -contains 'config') 'Validation must never run services.'
                if ($Arguments -contains '--quiet') {
                    if ($script:mode -eq 'diagnostic-error') { $code=1; $output=$script:secrets['ROWAD_DB_RUNTIME_PASSWORD'] }
                } elseif ($script:mode -eq 'bad-json') { $output='invalid-json-'+$script:secrets['ROWAD_DB_RUNTIME_PASSWORD'] }
                else { $output=Render (-not ($Arguments -contains '--no-env-resolution')) | ConvertTo-Json -Depth 20 }
            }
            'info' { $output=@{OSType=$(if ($script:mode -eq 'engine-platform') { 'windows' } else { 'linux' });Architecture='amd64'} | ConvertTo-Json }
            'volume' { if ($script:mode -eq 'missing-volume') { $code=1 } else { $output=ConvertTo-Json -InputObject @(@{Name='rowad_pgdata';Driver='local';Scope='local';Options=$null}) } }
            'image' {
                $record=@($script:images | Where-Object pinnedReference -eq $Arguments[2])[0]
                $output=ConvertTo-Json -InputObject @(@{Id=$record.imageId;Os='linux';Architecture=$(if ($script:mode -eq 'image-platform') { 'arm64' } else { 'amd64' })})
            }
            default { throw 'Mutating or unexpected Docker command.' }
        }
        return @{exitCode=$code;output=$output;timedOut=$false}
    }
    function Verify([string] $ExpectedState,[string] $ExpectedFailure='') {
        $report=Test-RowadProductionCompose $repo $hostRoot $compose $envFile $setup 'DISPOSABLE_TEST'
        Assert ($report.state -ceq $ExpectedState) "Unexpected state for mode $script:mode; failed checks: $($report.failedChecks -join ',')"
        if ($ExpectedFailure) { Assert ($report.failedChecks -contains $ExpectedFailure) "Expected failed check $ExpectedFailure" }
        $json=$report | ConvertTo-Json -Depth 12
        foreach ($value in $script:secrets.Values) { Assert (-not $json.Contains($value)) 'Secret value reached evidence.' }
        Assert (-not $json.Contains('invalid-json-') -and -not $json.Contains('SPRING_PROFILES_ACTIVE')) 'No raw diagnostic or resolved configuration reaches evidence.'
        return $report
    }
    $script:mode='valid'; $report=Verify 'VALIDATED'
    Assert ($report.quietComposeInvoked -and $report.resolvedComposeInvoked -and $report.exitCode -eq 0) 'Complete safe candidate is checked at quiet, schema and resolved stages.'
    foreach ($case in @(@('platform','rendered-mounts-platform-and-hardening'),@('compose-dev','rendered-mounts-platform-and-hardening'),
            @('compose-profile','rendered-mounts-platform-and-hardening'),@('resolved-dev','resolved-production-profile-and-environment'),
            @('engine-platform','supported-running-engine'),@('image-platform','approved-release-compose-and-loaded-identities'),
            @('missing-volume','external-database-volume'),@('diagnostic-error','compose-quiet-validation'),@('bad-json','rendered-mounts-platform-and-hardening'))) {
        $script:mode=$case[0]; $null=Verify 'REJECTED' $case[1]
    }
    $script:mode='valid'
    $originalEnv=[IO.File]::ReadAllText($envFile)
    foreach ($bad in @('','REPLACE_WITH_DIGEST')) {
        $changed=Read-RowadConfigurationPairs $originalEnv; $changed['ROWAD_APP_DIGEST']=$bad
        Write-RowadConfigurationFile $envFile (ConvertTo-RowadConfigurationEnv $changed) -Reconcile
        $null=Verify 'REJECTED' 'concrete-app-web-digests'
    }
    Write-RowadConfigurationFile $envFile $originalEnv -Reconcile
    $appPath=Join-Path $hostRoot 'secrets/app.env'; $appOriginal=[IO.File]::ReadAllText($appPath)
    Write-RowadConfigurationFile $appPath ($appOriginal.Replace('SPRING_PROFILES_ACTIVE=prod','SPRING_PROFILES_ACTIVE=dev')) -Reconcile
    $null=Verify 'REJECTED' 'protected-runtime-profile-and-credentials'
    Write-RowadConfigurationFile $appPath $appOriginal -Reconcile
    $uploads=Join-Path $hostRoot 'uploads'; $hold=Join-Path $hostRoot 'uploads-held'
    Move-Item -LiteralPath $uploads -Destination $hold
    try { $null=Verify 'REJECTED' 'required-host-mounts-and-tls-files' }
    finally { Move-Item -LiteralPath $hold -Destination $uploads }
    Write-Host 'PASS protected NTFS fixtures, complete simulated candidate, missing mounts/digests/volume, placeholder, development profile and unsupported engine/image/service platforms.'
    Write-Host 'PASS malformed resolved JSON/child-error redaction; all reports exclude every fixture secret. Docker calls were simulated and read-only.'

    $script:simulatedPrivate=(Get-Command Invoke-RowadPrivateComposeProcess).ScriptBlock
    Set-Item -Path Function:\Invoke-RowadPrivateComposeProcess -Value $actualPrivate
    $child=Join-Path $root 'private-child.ps1'
    [IO.File]::WriteAllText($child,"[Console]::Out.WriteLine('private-output-sentinel'); [Console]::Error.WriteLine('private-error-sentinel'); exit 7")
    $result=Invoke-RowadPrivateComposeProcess (Join-Path $PSHOME 'pwsh.exe') @('-NoProfile','-File',$child)
    Assert ($result.exitCode -eq 7 -and $result.output -ceq '' -and -not ($result | ConvertTo-Json).Contains('private-')) 'Failed real child output is discarded.'
    $saved=@{}; foreach ($key in @('ROWAD_TEST_119','SPRING_PROFILES_ACTIVE','COMPOSE_PROFILES','DOCKER_DEFAULT_PLATFORM')) { $saved[$key]=[Environment]::GetEnvironmentVariable($key); [Environment]::SetEnvironmentVariable($key,'forbidden-inherited-value') }
    try {
        [IO.File]::WriteAllText($child,'if (@(Get-ChildItem Env: | Where-Object Name -match ''^(ROWAD_|SPRING_|COMPOSE_)|^DOCKER_DEFAULT_PLATFORM$'').Count) { exit 9 }; Write-Output ''clean''')
        $result=Invoke-RowadPrivateComposeProcess (Join-Path $PSHOME 'pwsh.exe') @('-NoProfile','-File',$child)
        Assert ($result.exitCode -eq 0 -and $result.output.Trim() -ceq 'clean') 'Ambient interpolation/profile overrides are removed from the actual child process.'
    } finally { foreach ($key in $saved.Keys) { [Environment]::SetEnvironmentVariable($key,$saved[$key]) } }
    if ($WithRealCompose) {
        Set-Item -Path Function:\Find-RowadOfflineDocker -Value $actualFinder
        $docker=Find-RowadOfflineDocker
        $args=@('compose','--env-file',$envFile,'-f',$compose,'config')
        foreach ($flags in @(@('--no-env-resolution','--quiet'),@('--no-env-resolution','--format','json'),@('--format','json'))) {
            $result=Invoke-RowadPrivateComposeProcess $docker ($args+$flags)
            Assert ($result.exitCode -eq 0) 'Actual Compose accepts the complete disposable input.'
            if ($flags -notcontains '--quiet') {
                $c=$result.output | ConvertFrom-Json -AsHashtable
                if ($flags -contains '--no-env-resolution') { $null=Assert-RowadComposeHardening $c $hostRoot }
                else { Assert-RowadResolvedProductionEnvironment $c $script:maps.runtime $script:secrets }
                $c=$null
            }
            $result=$null
        }
        Write-Host 'PASS actual Docker Compose quiet/schema/full-resolution checks with disposable secrets kept only in memory; no containers or volumes created.'
        $script:actualPrivate=$actualPrivate
        function Invoke-RowadPrivateComposeProcess([string] $Executable,[string[]] $Arguments,[int] $TimeoutSeconds=30) {
            if ($Arguments[0] -ceq 'compose') { return (& $script:actualPrivate $Executable $Arguments $TimeoutSeconds) }
            return (& $script:simulatedPrivate $Executable $Arguments $TimeoutSeconds)
        }
        $null=Verify 'VALIDATED'
        Write-Host 'PASS complete validator with actual Compose and simulated approval/image/volume records; no production readiness asserted.'
    }
    Write-Host 'PASS real private-process error suppression and ambient environment isolation.'
} finally {
    $script:secrets=$null; $result=$null; $report=$null
    $resolved=[IO.Path]::GetFullPath($root)
    if ($resolved.StartsWith($parent+'\rowad-compose-validation-tests-',[StringComparison]::OrdinalIgnoreCase) -and (Test-Path -LiteralPath $resolved)) {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
