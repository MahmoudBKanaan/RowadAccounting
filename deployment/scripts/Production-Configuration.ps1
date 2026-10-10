# Shared production configuration preparation/verification. No actions on import.
Set-StrictMode -Version Latest

function Read-RowadConfigurationPairs([string] $Text, [switch] $Properties) {
    $result=[Collections.Generic.Dictionary[string,string]]::new([StringComparer]::Ordinal)
    $pattern=if ($Properties) { '^[a-z][a-z0-9.-]*$' } else { '^[A-Z][A-Z0-9_]*$' }
    foreach ($line in ($Text -split '\r?\n')) {
        if (-not $line.Trim() -or $line.TrimStart().StartsWith('#')) { continue }
        $pair=$line.Split('=',2)
        if ($pair.Count -ne 2 -or $pair[0] -cnotmatch $pattern -or $pair[1] -match '[\x00\r\n]' -or $result.ContainsKey($pair[0])) {
            throw 'Configuration has an invalid or duplicate key. Values were not logged.'
        }
        $result.Add($pair[0],$pair[1].Trim())
    }
    return ,$result
}

function Assert-RowadConfigurationPath([string] $Path) {
    if (-not [IO.Path]::IsPathFullyQualified($Path) -or $Path -notmatch '^[A-Za-z]:\\' -or
        $Path -match '(?i)(onedrive|dropbox|google drive|icloud)' -or $Path -match '[\x00-\x1f]') {
        throw 'Production configuration requires absolute local non-cloud Windows paths.'
    }
    $full=[IO.Path]::GetFullPath($Path).TrimEnd('\')
    $cursor=$full
    while ($cursor) {
        if ((Test-Path -LiteralPath $cursor) -and ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Production configuration cannot traverse a reparse point.'
        }
        $cursor=Split-Path -Parent $cursor
    }
    return $full
}

function Get-RowadConfigurationSids {
    return @('S-1-5-18','S-1-5-32-544',[Security.Principal.WindowsIdentity]::GetCurrent().User.Value) | Select-Object -Unique
}

function Assert-RowadConfigurationAcl([string] $Path) {
    [void](Assert-RowadConfigurationPath $Path)
    $item=Get-Item -LiteralPath $Path -Force -ErrorAction Stop
    $acl=Get-Acl -LiteralPath $Path
    if ($item.PSIsContainer -and -not $acl.AreAccessRulesProtected) { throw 'Production directory inheritance must be disabled.' }
    $allowed=@(Get-RowadConfigurationSids); $seen=[Collections.Generic.HashSet[string]]::new()
    if ($acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -notin $allowed) { throw 'Production configuration has an unexpected ACL owner.' }
    foreach ($rule in $acl.Access) {
        $sid=$rule.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value
        if ($sid -notin $allowed -or $rule.AccessControlType -ne 'Allow' -or
            ($rule.FileSystemRights -band [Security.AccessControl.FileSystemRights]::FullControl) -ne [Security.AccessControl.FileSystemRights]::FullControl) {
            throw 'Production configuration has an unexpected ACL identity or permission.'
        }
        [void]$seen.Add($sid)
    }
    foreach ($sid in $allowed) { if (-not $seen.Contains($sid)) { throw 'Production configuration lacks a required operator/system ACL.' } }
}

function Set-RowadConfigurationAcl([string] $Path) {
    [void](Assert-RowadConfigurationPath $Path)
    # Write only the DACL; do not request owner or audit/SACL privileges.
    $acl=if (Test-Path -LiteralPath $Path -PathType Container) {
        [Security.AccessControl.DirectorySecurity]::new()
    } else { [Security.AccessControl.FileSecurity]::new() }
    $acl.SetAccessRuleProtection($true,$false)
    $inherit=if (Test-Path -LiteralPath $Path -PathType Container) { [Security.AccessControl.InheritanceFlags]'ContainerInherit,ObjectInherit' }
        else { [Security.AccessControl.InheritanceFlags]::None }
    foreach ($sid in Get-RowadConfigurationSids) {
        $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new(
            [Security.Principal.SecurityIdentifier]::new($sid),'FullControl',$inherit,'None','Allow'))
    }
    if (Test-Path -LiteralPath $Path -PathType Container) {
        [IO.FileSystemAclExtensions]::SetAccessControl([IO.DirectoryInfo]::new($Path),$acl)
    } else { [IO.FileSystemAclExtensions]::SetAccessControl([IO.FileInfo]::new($Path),$acl) }
    Assert-RowadConfigurationAcl $Path
}

function New-RowadConfigurationDirectory([string] $Path) {
    [void](Assert-RowadConfigurationPath $Path)
    if (Test-Path -LiteralPath $Path) { Assert-RowadConfigurationAcl $Path; return }
    Assert-RowadConfigurationAcl (Split-Path -Parent $Path)
    [void](New-Item -ItemType Directory -Path $Path)
    Set-RowadConfigurationAcl $Path
}

function Write-RowadConfigurationFile([string] $Path,[string] $Text,[switch] $Reconcile) {
    [void](Assert-RowadConfigurationPath $Path)
    $parent=Split-Path -Parent $Path
    Assert-RowadConfigurationAcl $parent
    $exists=Test-Path -LiteralPath $Path
    if ($exists) {
        Assert-RowadConfigurationAcl $Path
        if ([IO.File]::ReadAllText($Path) -ceq $Text) { return }
        if (-not $Reconcile) { throw 'Existing protected configuration differs; it was not overwritten.' }
    }
    $temporary=Join-Path $parent ('.rowad-config-' + [guid]::NewGuid().ToString('N') + '.tmp')
    $bytes=[Text.UTF8Encoding]::new($false).GetBytes($Text)
    try {
        $stream=[IO.File]::Open($temporary,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        try {
            Set-RowadConfigurationAcl $temporary
            $stream.Write($bytes,0,$bytes.Length); $stream.Flush($true)
        } finally { $stream.Dispose() }
        [IO.File]::Move($temporary,$Path,[bool]$Reconcile)
        Assert-RowadConfigurationAcl $Path
    } finally {
        [Array]::Clear($bytes,0,$bytes.Length)
        if (Test-Path -LiteralPath $temporary) { Remove-Item -LiteralPath $temporary -Force }
    }
}

function ConvertTo-RowadConfigurationEnv($Values) {
    return (@($Values.Keys | Sort-Object -CaseSensitive | ForEach-Object { "$_=$($Values[$_])" }) -join "`n") + "`n"
}

function Get-RowadProductionConfigurationMaps([string] $Repo,[string] $Root,$Images=@()) {
    $runtime=Read-RowadConfigurationPairs ([IO.File]::ReadAllText((Join-Path $Repo 'deployment/templates/runtime.env.example')))
    $fixed=@{SPRING_PROFILES_ACTIVE='prod';ROWAD_TRUSTED_PROXY_ADDRESSES='web';ROWAD_DB_URL='jdbc:postgresql://db:5432/rowad'
        ROWAD_DB_MIGRATION_USER='rowad_migrator';ROWAD_DB_RUNTIME_USER='rowad_runtime'
        ROWAD_UPLOAD_ROOT='/var/lib/rowad/uploads';ROWAD_MULTIPART_TEMP_ROOT='/var/lib/rowad/uploads/multipart-temp'
        SPRING_SERVLET_MULTIPART_LOCATION='/var/lib/rowad/uploads/multipart-temp';ROWAD_REPORT_TEMP_ROOT='/var/lib/rowad/reports-temp'
        ROWAD_UPLOAD_POLICY_FILE='/etc/rowad/upload-policy.properties';ROWAD_LOGO_APPROVAL_MANIFEST='/etc/rowad/approved-logos.txt'
        ROWAD_BACKUP_STATUS_MANIFEST='/var/lib/rowad/status/rowad-backup-status.properties'
        ROWAD_BACKUP_DISK_STATUS_MANIFEST='/var/lib/rowad/status/rowad-backup-disk.properties'
        ROWAD_BACKUP_COMMAND_ROOT='/var/lib/rowad/backup-commands'
        ROWAD_BACKUP_COMMAND_STATUS_MANIFEST='/var/lib/rowad/status/rowad-backup-command.properties'
        ROWAD_LOG_DIR='/var/log/rowad';TZ='Asia/Riyadh'}
    foreach ($key in $fixed.Keys) { if (-not $runtime.ContainsKey($key) -or $runtime[$key] -cne $fixed[$key]) { throw "Runtime template conflicts with the production contract: $key" } }
    foreach ($key in $runtime.Keys) {
        if (-not $fixed.ContainsKey($key) -and $key -notin @('ROWAD_STORAGE_HOST_RESERVE_BYTES','ROWAD_STORAGE_BACKUP_FORECAST_BYTES',
                'ROWAD_STORAGE_DATABASE_BUDGET_BYTES','ROWAD_STORAGE_DATABASE_FORECAST_BYTES')) { throw 'Runtime template has an unreviewed key.' }
    }
    foreach ($pair in @(@('ROWAD_STORAGE_HOST_RESERVE_BYTES',50000000000L),@('ROWAD_STORAGE_BACKUP_FORECAST_BYTES',21474836480L),
            @('ROWAD_STORAGE_DATABASE_BUDGET_BYTES',10737418240L),@('ROWAD_STORAGE_DATABASE_FORECAST_BYTES',1048576L))) {
        $value=0L
        if (-not $runtime.ContainsKey($pair[0]) -or -not [long]::TryParse($runtime[$pair[0]],[ref]$value) -or $value -lt $pair[1]) {
            throw 'Runtime storage limits are missing, invalid or below the retained safety baseline.'
        }
    }
    if ([long]$runtime['ROWAD_STORAGE_DATABASE_FORECAST_BYTES'] -ge [long]$runtime['ROWAD_STORAGE_DATABASE_BUDGET_BYTES']) { throw 'Database forecast exhausts the database budget.' }
    $compose=@{ROWAD_HOST_IP='192.168.1.3';ROWAD_HTTPS_PORT='443';ROWAD_APP_REPOSITORY='';ROWAD_APP_DIGEST='';ROWAD_WEB_REPOSITORY='';ROWAD_WEB_DIGEST=''
        ROWAD_HOST_UPLOAD_ROOT=(Join-Path $Root 'uploads');ROWAD_HOST_REPORT_TEMP_ROOT=(Join-Path $Root 'reports-temp')
        ROWAD_CONFIG_ROOT=(Join-Path $Root 'config');ROWAD_SECRET_ROOT=(Join-Path $Root 'secrets');ROWAD_HOST_LOG_ROOT=(Join-Path $Root 'logs')
        ROWAD_HOST_STATUS_ROOT=(Join-Path $Root 'status');ROWAD_HOST_BACKUP_COMMAND_ROOT=(Join-Path $Root 'backup-commands')
        ROWAD_APP_ENV_FILE=(Join-Path $Root 'secrets/app.env')}
    foreach ($service in @('app','web')) {
        $image=@($Images | Where-Object service -eq $service)
        if ($image.Count) {
            if ($image.Count -ne 1 -or $image[0].pinnedReference -notmatch '^[a-z0-9/.-]+@sha256:[a-f0-9]{64}$') { throw 'Invalid approved image reference.' }
            $parts=$image[0].pinnedReference -split '@sha256:'
            $compose['ROWAD_' + $service.ToUpperInvariant() + '_REPOSITORY']=$parts[0]
            $compose['ROWAD_' + $service.ToUpperInvariant() + '_DIGEST']=$parts[1]
        }
    }
    foreach ($key in @($compose.Keys)) { $compose[$key]=$compose[$key].Replace('\','/') }
    $template=Read-RowadConfigurationPairs ([IO.File]::ReadAllText((Join-Path $Repo 'deployment/templates/production.env.example')))
    if ($template.Count -ne $compose.Count -or @($template.Keys | Where-Object { -not $compose.ContainsKey($_) }).Count) { throw 'Compose interpolation template has unreconciled keys.' }
    $source=Get-Content -LiteralPath (Join-Path $Repo 'deployment/compose.yaml') -Raw
    foreach ($key in $fixed.Keys) {
        if ($key -eq 'ROWAD_MULTIPART_TEMP_ROOT') { continue }
        if ($source -notmatch ('(?m)^      ' + $key + ': ' + [regex]::Escape($fixed[$key]) + '\r?$')) { throw "Compose runtime differs from the reconciled template: $key" }
    }
    foreach ($mount in @(
            @('ROWAD_HOST_UPLOAD_ROOT','','/var/lib/rowad/uploads',$false),
            @('ROWAD_HOST_REPORT_TEMP_ROOT','','/var/lib/rowad/reports-temp',$false),
            @('ROWAD_CONFIG_ROOT','/upload-policy.properties','/etc/rowad/upload-policy.properties',$true),
            @('ROWAD_CONFIG_ROOT','/approved-logos.txt','/etc/rowad/approved-logos.txt',$true),
            @('ROWAD_HOST_STATUS_ROOT','','/var/lib/rowad/status',$true),
            @('ROWAD_HOST_BACKUP_COMMAND_ROOT','','/var/lib/rowad/backup-commands',$false),
            @('ROWAD_HOST_LOG_ROOT','','/var/log/rowad',$false),
            @('ROWAD_SECRET_ROOT','/tls-server','/etc/rowad/tls',$true))) {
        $pattern='(?m)^        source: \$\{' + $mount[0] + ':\?[^}\r\n]+\}' + [regex]::Escape($mount[1]) +
            '\r?\n        target: ' + [regex]::Escape($mount[2]) + '\r?\n' +
            $(if ($mount[3]) { '        read_only: true\r?\n' } else { '' }) +
            '        bind: \{create_host_path: false\}\r?$'
        if ($source -notmatch $pattern) { throw 'Compose bind paths or write permissions differ from the production contract.' }
    }
    $setup=[IO.File]::ReadAllText((Join-Path $Repo 'deployment/scripts/setup.ps1'))
    foreach ($contract in @('CREATE ROLE rowad_migrator LOGIN','CREATE ROLE rowad_runtime LOGIN','CREATE ROLE rowad_backup LOGIN','CREATE DATABASE rowad OWNER rowad_migrator;')) {
        if (-not $setup.Contains($contract)) { throw 'Setup database/role names differ from the production contract.' }
    }
    if ($source -notmatch '(?m)^      POSTGRES_DB: postgres\r?$' -or $source -notmatch '(?m)^    name: rowad_pgdata\r?\n    external: true\r?$') {
        throw 'Compose admin database or external persistent volume differs from the production contract.'
    }
    $app=Get-Content -LiteralPath (Join-Path $Repo 'backend/src/main/resources/application.yaml') -Raw
    $java=Get-Content -LiteralPath (Join-Path $Repo 'backend/src/main/java/com/rowad/tasks/files/UploadPolicy.java') -Raw
    $proxy=Get-Content -LiteralPath (Join-Path $Repo 'deployment/nginx/production.conf') -Raw
    if ($app -notmatch 'max-file-size: 20000000B' -or $app -notmatch 'max-request-size: 21000000B' -or
        $java -notmatch 'MAX_FILE_BYTES = 20_000_000L' -or $proxy -notmatch 'client_max_body_size 21000000;') { throw 'Upload size contract is not reconciled across application and proxy.' }
    return @{runtime=$runtime;compose=$compose}
}

function Assert-RowadProductionUploadPolicy([string] $Path) {
    $policy=Read-RowadConfigurationPairs ([IO.File]::ReadAllText($Path)) -Properties
    if ($policy.Count -ne 3 -or -not $policy.ContainsKey('allowed-extensions') -or -not $policy.ContainsKey('denied-extensions') -or
        $policy['linked-asset-zip-enabled'] -cnotin @('true','false')) { throw 'Upload policy is incomplete or has unreviewed keys.' }
    $allow=@($policy['allowed-extensions'] -split ','); $deny=@($policy['denied-extensions'] -split ',')
    foreach ($extension in @($allow) + @($deny)) { if ($extension -cnotmatch '^[a-z0-9]{1,16}$') { throw 'Upload policy contains an invalid extension.' } }
    foreach ($extension in @('exe','dll','bat','cmd','ps1','vbs','js','jsx','jsxbin','msi')) { if ($extension -notin $deny) { throw 'Upload policy omits a hard-denied extension.' } }
    if ('zip' -in $allow -or @($allow | Where-Object { $_ -in $deny }).Count) { throw 'Upload policy allows a denied or archive extension.' }
    return @{allowedExtensionCount=$allow.Count;linkedAssetZipEnabled=($policy['linked-asset-zip-enabled'] -eq 'true');maxFileBytes=20000000;maxRequestBytes=21000000}
}

function Get-RowadProductionCredentials([string] $Root,$Runtime,[switch] $CreateMissing) {
    $appPath=Join-Path $Root 'secrets/app.env'
    $keys=@('ROWAD_DB_MIGRATION_PASSWORD','ROWAD_DB_RUNTIME_PASSWORD','ROWAD_MAINTENANCE_CONTROL_TOKEN')
    $app=if (Test-Path -LiteralPath $appPath) {
        Assert-RowadConfigurationAcl $appPath
        Read-RowadConfigurationPairs ([IO.File]::ReadAllText($appPath))
    } else { [Collections.Generic.Dictionary[string,string]]::new([StringComparer]::Ordinal) }
    $existing=Test-Path -LiteralPath $appPath
    foreach ($key in $app.Keys) {
        if ($key -in $keys) { continue }
        if (-not $Runtime.ContainsKey($key) -or $app[$key] -cne $Runtime[$key]) { throw 'Existing app.env contains an unreviewed override; it was preserved.' }
    }
    $secrets=[Collections.Generic.Dictionary[string,string]]::new([StringComparer]::Ordinal)
    foreach ($key in $keys) {
        if ($app.ContainsKey($key)) { $secrets[$key]=$app[$key] }
        elseif ($existing -or -not $CreateMissing) { throw 'Protected app.env is missing a required credential; no credential was rotated.' }
        else { $secrets[$key]=[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(48)) }
    }
    foreach ($file in @('postgres-admin-password.txt','backup-db-password.txt','backup-repository-password.txt')) {
        $path=Join-Path $Root ('secrets/' + $file)
        if (Test-Path -LiteralPath $path) { Assert-RowadConfigurationAcl $path; $secrets[$file]=[IO.File]::ReadAllText($path).Trim() }
        elseif ($CreateMissing) { $secrets[$file]=[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(48)) }
        else { throw 'A required protected database/backup password file is missing.' }
    }
    $unique=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($value in $secrets.Values) {
        if ($value -cnotmatch '^[A-Fa-f0-9]{96}$' -or -not $unique.Add($value)) { throw 'Production credentials must be distinct 384-bit hexadecimal secrets. Values were not logged.' }
    }
    return ,$secrets
}

function Test-RowadProductionTls([string] $Root,[string] $ReservedIp) {
    $server=Join-Path $Root 'secrets/tls-server'; $public=Join-Path $Root 'config/pki-public'
    foreach ($path in @((Join-Path $server 'fullchain.pem'),(Join-Path $server 'privkey.pem'),
            (Join-Path $public 'rowad-local-ca.crt'),(Join-Path $public 'issuance.json'))) {
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw 'Production TLS certificate, key, CA or issuance record is missing.' }
        Assert-RowadConfigurationAcl $path
    }
    if (@(Get-ChildItem -LiteralPath $server -File | Where-Object Name -notin @('fullchain.pem','privkey.pem')).Count) { throw 'Unexpected material in the server-only TLS mount.' }
    $leaf=$null; $ca=$null
    try {
        $leaf=[Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPemFile((Join-Path $server 'fullchain.pem'),(Join-Path $server 'privkey.pem'))
        $ca=[Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPem([IO.File]::ReadAllText((Join-Path $public 'rowad-local-ca.crt')))
        $now=[DateTime]::UtcNow
        if (-not $leaf.HasPrivateKey -or $leaf.NotBefore.ToUniversalTime() -gt $now -or $leaf.NotAfter.ToUniversalTime() -le $now.AddDays(30) -or
            $ca.NotBefore.ToUniversalTime() -gt $now -or $ca.NotAfter.ToUniversalTime() -le $now.AddDays(90)) { throw 'Production TLS validity/renewal threshold failed.' }
        $san=@($leaf.Extensions | Where-Object { $_.Oid.Value -eq '2.5.29.17' })
        if ($san.Count -ne 1) { throw 'Production TLS has no unique SAN.' }
        $decoded=[Security.Cryptography.X509Certificates.X509SubjectAlternativeNameExtension]::new($san[0].RawData,$san[0].Critical)
        if (@($decoded.EnumerateIPAddresses() | Where-Object { $_.ToString() -ceq $ReservedIp }).Count -ne 1) { throw 'Production TLS SAN does not exactly cover the reserved IP.' }
        $chain=[Security.Cryptography.X509Certificates.X509Chain]::new()
        try {
            $chain.ChainPolicy.TrustMode='CustomRootTrust'; [void]$chain.ChainPolicy.CustomTrustStore.Add($ca)
            $chain.ChainPolicy.RevocationMode='NoCheck'
            $chain.ChainPolicy.DisableCertificateDownloads=$true
            [void]$chain.ChainPolicy.ApplicationPolicy.Add([Security.Cryptography.Oid]::new('1.3.6.1.5.5.7.3.1'))
            if (-not $chain.Build($leaf)) { throw 'Production TLS chain/server-auth verification failed.' }
        } finally { $chain.Dispose() }
        $record=Get-Content -LiteralPath (Join-Path $public 'issuance.json') -Raw | ConvertFrom-Json -AsHashtable
        $caHash=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($ca.RawData))
        $leafHash=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($leaf.RawData))
        if ($record.caSha256 -ine $caHash -or $record.serverSha256 -ine $leafHash -or $record.san -cne "IP:$ReservedIp") { throw 'Production TLS issuance identity differs from certificate bytes.' }
        return @{serverSha256=$leafHash.ToLowerInvariant();caSha256=$caHash.ToLowerInvariant();servedCertificateVerified=$false;clientTrustVerified=$false}
    } finally { if ($leaf) { $leaf.Dispose() }; if ($ca) { $ca.Dispose() } }
}

function Get-RowadApprovedConfigurationImages([string] $Repo,[AllowNull()] [string] $Bundle,[AllowNull()] [string] $ApprovedHash) {
    if (-not $Bundle -and -not $ApprovedHash) { return @() }
    if (-not $Bundle -or $ApprovedHash -cnotmatch '^[a-f0-9]{64}$') { throw 'A final bundle and independently approved lowercase SHA-256 must be supplied together.' }
    $path=Assert-RowadConfigurationPath $Bundle
    $manifestPath=Join-Path $path 'manifest.json'
    if ((Get-RowadPackagingHash $manifestPath) -cne $ApprovedHash) { throw 'Production bundle differs from the independently approved manifest hash.' }
    $manifest=Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable
    if ($manifest.status -cne 'FINAL_PENDING_APPROVAL') { throw 'Production configuration rejects development/build-only images.' }
    $null=Invoke-RowadPackagingCommand (Join-Path $PSHOME 'pwsh.exe') @('-NoProfile','-File',
        (Join-Path $Repo 'deployment/scripts/package-release.ps1'),'-VerifyOnly','-BundlePath',$path) 600
    return @($manifest.images)
}

function Initialize-RowadProductionFiles {
    param([string] $Repo,[string] $Root,[string] $Desktop,$Draft,$Images=@(),[switch] $ReconcileApproval)
    Assert-RowadConfigurationAcl $Root
    [void](Assert-RowadConfigurationPath $Desktop)
    foreach ($active in @('config/installation.json','config/release','config/setup.config.json')) {
        if (Test-Path -LiteralPath (Join-Path $Root $active)) { throw 'Installed/active production configuration exists. Use verification or the controlled upgrade procedure.' }
    }
    $maps=Get-RowadProductionConfigurationMaps $Repo $Root $Images
    $credentials=Get-RowadProductionCredentials $Root $maps.runtime -CreateMissing
    # Validate existing files before filling any missing ones. Nothing is rotated.
    foreach ($relative in @('config/upload-policy.properties','config/approved-logos.txt')) {
        $path=Join-Path $Root $relative
        if (Test-Path -LiteralPath $path) {
            Assert-RowadConfigurationAcl $path
            if ($relative.EndsWith('.properties')) { $null=Assert-RowadProductionUploadPolicy $path }
        }
    }
    foreach ($relative in @('config','secrets','uploads','uploads/multipart-temp','reports-temp','logs','status','runs',
            'backup-staging','backup-commands','secrets/tls-server','secrets/pki-ca','config/pki-public','config/production-preparation')) {
        New-RowadConfigurationDirectory (Join-Path $Root $relative)
    }
    $app=@{}; foreach ($key in $maps.runtime.Keys) { $app[$key]=$maps.runtime[$key] }
    foreach ($key in @('ROWAD_DB_MIGRATION_PASSWORD','ROWAD_DB_RUNTIME_PASSWORD','ROWAD_MAINTENANCE_CONTROL_TOKEN')) { $app[$key]=$credentials[$key] }
    Write-RowadConfigurationFile (Join-Path $Root 'secrets/app.env') (ConvertTo-RowadConfigurationEnv $app) -Reconcile
    foreach ($file in @('postgres-admin-password.txt','backup-db-password.txt','backup-repository-password.txt')) {
        $path=Join-Path $Root ('secrets/' + $file)
        if (-not (Test-Path -LiteralPath $path)) { Write-RowadConfigurationFile $path ($credentials[$file] + "`n") }
    }
    foreach ($pair in @(@('upload-policy.properties','upload-policy.example.properties'),@('approved-logos.txt','approved-logos.example.txt'))) {
        $path=Join-Path $Root ('config/' + $pair[0])
        if (-not (Test-Path -LiteralPath $path)) {
            Write-RowadConfigurationFile $path ([IO.File]::ReadAllText((Join-Path $Repo ('deployment/templates/' + $pair[1]))).TrimEnd() + "`n")
        }
    }
    $prepared=Join-Path $Root 'config/production-preparation'
    Write-RowadConfigurationFile (Join-Path $prepared 'runtime.env') (ConvertTo-RowadConfigurationEnv $maps.runtime) -Reconcile:$ReconcileApproval
    Write-RowadConfigurationFile (Join-Path $prepared 'production.env') (ConvertTo-RowadConfigurationEnv $maps.compose) -Reconcile:$ReconcileApproval
    Write-RowadConfigurationFile (Join-Path $prepared 'setup.pending.json') (($Draft | ConvertTo-Json -Depth 8) + "`n") -Reconcile:$ReconcileApproval
    # Exercise only unique scratch files. Never create fake worker/backup status.
    foreach ($directory in @('uploads/multipart-temp','reports-temp','backup-commands','status')) {
        $probe=Join-Path (Join-Path $Root $directory) ('.rowad-config-probe-' + [guid]::NewGuid().ToString('N'))
        try { Write-RowadConfigurationFile $probe "configuration-write-probe`n" }
        finally { if (Test-Path -LiteralPath $probe) { Remove-Item -LiteralPath $probe -Force } }
    }
    $app=$null; $credentials=$null
}

function Test-RowadProductionConfiguration {
    param([string] $Repo,[string] $Root,[string] $ReservationRecordPath='')
    $checks=[Collections.Generic.List[object]]::new()
    function Check([string] $Name,[scriptblock] $Action) {
        try { $detail=& $Action; $checks.Add(@{name=$Name;state='PASS';detail=$detail}) }
        catch { $checks.Add(@{name=$Name;state='BLOCKED';reason=$_.Exception.Message}) }
    }
    $prepared=Join-Path $Root 'config/production-preparation'
    $draftPath=Join-Path $prepared 'setup.pending.json'
    Assert-RowadConfigurationAcl $draftPath
    $draft=Get-Content -LiteralPath $draftPath -Raw | ConvertFrom-Json -AsHashtable
    $maps=Get-RowadProductionConfigurationMaps $Repo $Root
    Check 'protected-paths-and-maintenance-directories' {
        foreach ($relative in @('','config','secrets','uploads','uploads/multipart-temp','reports-temp','logs','status','runs',
                'backup-staging','backup-commands','secrets/tls-server','secrets/pki-ca','config/pki-public','config/production-preparation')) {
            Assert-RowadConfigurationAcl $(if ($relative) { Join-Path $Root $relative } else { $Root })
        }
        foreach ($relative in @('secrets/app.env','secrets/postgres-admin-password.txt','secrets/backup-db-password.txt',
                'secrets/backup-repository-password.txt','config/upload-policy.properties','config/approved-logos.txt',
                'config/production-preparation/runtime.env','config/production-preparation/production.env','config/production-preparation/setup.pending.json')) {
            Assert-RowadConfigurationAcl (Join-Path $Root $relative)
        }
        return @{aclScope='CURRENT_HOSTING_IDENTITY_SYSTEM_ADMINISTRATORS';hostDataRoot=$Root;commandRoot=(Join-Path $Root 'backup-commands');statusRoot=(Join-Path $Root 'status');containerWriteAccessVerified=$false}
    }
    Check 'database-and-runtime-settings' {
        $app=Read-RowadConfigurationPairs ([IO.File]::ReadAllText((Join-Path $Root 'secrets/app.env')))
        foreach ($key in $maps.runtime.Keys) { if (-not $app.ContainsKey($key) -or $app[$key] -cne $maps.runtime[$key]) { throw "Protected runtime setting differs from reconciled template: $key" } }
        if ($draft.hostDataRoot -cne $Root -or $draft.reservedIp -cne '192.168.1.3' -or $draft.httpsPort -ne 443) { throw 'Setup draft does not match the canonical host/IP/port.' }
        return @{database='rowad';adminDatabase='postgres';volume='rowad_pgdata';migrationUser='rowad_migrator';runtimeUser='rowad_runtime';backupUser='rowad_backup';linuxPathsVerified=$true;databaseConnectionVerified=$false}
    }
    Check 'credentials' {
        $secrets=Get-RowadProductionCredentials $Root $maps.runtime
        $count=$secrets.Count; $secrets=$null
        return @{distinctCredentialCount=$count;format='384_BIT_HEX';valuesLogged=$false;databaseAuthenticationVerified=$false}
    }
    Check 'upload-policy-and-size-limits' { return Assert-RowadProductionUploadPolicy (Join-Path $Root 'config/upload-policy.properties') }
    Check 'storage-settings-and-local-capacity' {
        [void](Assert-RowadConfigurationPath $draft.desktopBackupRoot)
        $desktop=[IO.Path]::GetFullPath([Environment]::GetFolderPath('DesktopDirectory')).TrimEnd('\')
        if ($draft.desktopBackupRoot -cne (Join-Path $desktop 'نسخ_رواد_الاحتياطية') -or
            [IO.Path]::GetPathRoot($draft.desktopBackupRoot) -ine [IO.Path]::GetPathRoot($Root)) { throw 'Backup plan is not the separate local Desktop path on the measured disk.' }
        $drive=[IO.DriveInfo]::new([IO.Path]::GetPathRoot($Root))
        if ($draft.minimumFreeGiB -lt 245 -or -not $drive.IsReady -or $drive.DriveType -ne 'Fixed' -or $drive.DriveFormat -ne 'NTFS' -or
            $drive.AvailableFreeSpace -lt ([double]$draft.minimumFreeGiB * 1GB)) { throw 'Production disk type/free-space threshold failed.' }
        return @{partition=$drive.Name;totalBytes=$drive.TotalSize;freeBytes=$drive.AvailableFreeSpace;minimumFreeGiB=$draft.minimumFreeGiB
            hostReserveBytes=[long]$maps.runtime['ROWAD_STORAGE_HOST_RESERVE_BYTES'];backupForecastBytes=[long]$maps.runtime['ROWAD_STORAGE_BACKUP_FORECAST_BYTES']
            databaseBudgetBytes=[long]$maps.runtime['ROWAD_STORAGE_DATABASE_BUDGET_BYTES'];databaseForecastBytes=[long]$maps.runtime['ROWAD_STORAGE_DATABASE_FORECAST_BYTES']
            workloadBudgetQualified=$false;dockerMountMeasurementVerified=$false}
    }
    Check 'reserved-address-on-private-lan' {
        $address=@(Get-NetIPAddress -IPAddress $draft.reservedIp -AddressFamily IPv4 -ErrorAction Stop)
        if ($address.Count -ne 1 -or $address[0].PrefixLength -ne 24 -or
            (Get-NetConnectionProfile -InterfaceIndex $address[0].InterfaceIndex -ErrorAction Stop).NetworkCategory -ne 'Private') { throw 'Reserved 192.168.1.3/24 is not on exactly one Private interface.' }
        return @{reservedIp=$draft.reservedIp;port=443;interface=$address[0].InterfaceAlias}
    }
    Check 'address-reservation-and-conflict-evidence' {
        if (-not $ReservationRecordPath) { throw 'Permanent conflict-free address allocation evidence was not supplied.' }
        [void](Assert-RowadConfigurationPath $ReservationRecordPath)
        $network=Get-Content -LiteralPath $ReservationRecordPath -Raw | ConvertFrom-Json -AsHashtable
        if ($network.reservedIp -cne $draft.reservedIp -or $network.selectedHost -ine $env:COMPUTERNAME -or
            $network.routerReservationVerified -ne $true -or $network.conflictResolved -ne $true) { throw 'The supplied reservation record does not confirm exclusive allocation to this host.' }
        $address=@(Get-NetIPAddress -IPAddress $draft.reservedIp -AddressFamily IPv4 -ErrorAction Stop)
        if ($address.Count -ne 1 -or -not $network.selectedMac) { throw 'Reservation evidence has no unique host adapter identity.' }
        $adapter=Get-NetAdapter -InterfaceIndex $address[0].InterfaceIndex -ErrorAction Stop
        if (($network.selectedMac -replace '[-:]','') -ine ($adapter.MacAddress -replace '[-:]','')) { throw 'Reservation evidence refers to a different host MAC address.' }
        return @{recordPath=$ReservationRecordPath;exclusiveAllocationRecorded=$true;hostMacMatched=$true;independentRouterAuditPerformed=$false}
    }
    Check 'production-tls-files-and-identities' { return Test-RowadProductionTls $Root $draft.reservedIp }
    Check 'approved-release-and-loaded-image-identities' {
        $images=@(Get-RowadApprovedConfigurationImages $Repo $draft.bundlePath $draft.approvedManifestSha256)
        if ($images.Count -ne 4) { throw 'No independently approved current final release was supplied. Historical development images are excluded.' }
        $approved=Get-RowadProductionConfigurationMaps $Repo $Root $images
        $actual=Read-RowadConfigurationPairs ([IO.File]::ReadAllText((Join-Path $prepared 'production.env')))
        foreach ($key in $approved.compose.Keys) { if (-not $actual.ContainsKey($key) -or $actual[$key] -cne $approved.compose[$key]) { throw 'Protected Compose environment differs from the approved image/path identities.' } }
        $docker=Find-RowadOfflineDocker
        foreach ($image in $images) {
            $observed=@(Invoke-RowadPackagingCommand $docker @('image','inspect',$image.pinnedReference) | ConvertFrom-Json -AsHashtable)
            if ($observed.Count -ne 1 -or $observed[0].Id -cne $image.imageId -or $observed[0].Os -ne 'linux' -or $observed[0].Architecture -ne 'amd64') { throw 'A loaded production image differs from its approved immutable identity.' }
        }
        $null=Get-RowadInitializerRecord $images (Join-Path $Repo 'deployment/compose.yaml')
        return @{imageCount=4;initializerSharesDatabase=$true;manifestSha256=$draft.approvedManifestSha256;loadedIdentitiesVerified=$true}
    }
    Check 'compose-environment-paths-and-image-gate' {
        $actual=Read-RowadConfigurationPairs ([IO.File]::ReadAllText((Join-Path $prepared 'production.env')))
        if ($actual.Count -ne $maps.compose.Count) { throw 'Protected Compose environment has unreviewed keys.' }
        foreach ($key in $maps.compose.Keys) {
            if ($key -in @('ROWAD_APP_REPOSITORY','ROWAD_APP_DIGEST','ROWAD_WEB_REPOSITORY','ROWAD_WEB_DIGEST')) { continue }
            if (-not $actual.ContainsKey($key) -or $actual[$key] -cne $maps.compose[$key]) { throw 'Protected Compose path/IP/port differs from the canonical map.' }
        }
        if (-not $draft.approvedManifestSha256) {
            foreach ($key in @('ROWAD_APP_REPOSITORY','ROWAD_APP_DIGEST','ROWAD_WEB_REPOSITORY','ROWAD_WEB_DIGEST')) {
                if ($actual[$key]) { throw 'An unapproved image identity was populated.' }
            }
        }
        return @{approvedImageFieldsFilled=[bool]$draft.approvedManifestSha256;secretsInComposeEnvironment=$false;activeConfigurationCreated=$false}
    }
    Check 'manager-bootstrap-inputs' {
        if (-not $draft.managerUsername -or -not $draft.managerDisplayName -or $draft.managerUsername -match 'REPLACE_WITH') { throw 'Approved production manager identity/display name has not been supplied.' }
        return @{provided=$true;accountCreated=$false}
    }
    $blocked=@($checks | Where-Object state -eq 'BLOCKED')
    return @{schemaVersion=1;instruction=116;state=$(if ($blocked.Count) { 'PREPARED_NOT_READY' } else { 'CONFIGURATION_READY_FOR_GUARDED_SETUP' })
        observedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');hostDataRoot=$Root;preparationDirectory=$prepared
        checks=@($checks);blockedChecks=@($blocked | ForEach-Object { $_.name });productionStarted=$false;secretsIncluded=$false}
}
