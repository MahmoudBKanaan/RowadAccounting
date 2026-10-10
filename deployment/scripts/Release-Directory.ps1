# Functions only. The canonical package-release.ps1 entry point owns publication.
Set-StrictMode -Version Latest

function Assert-RowadReleaseSourcePath([string] $Name) {
    if ($Name -match '(?i)(^|/)(secrets|pgdata|backup-staging|production-dumps|customer-data)(/|$)' -or
        ($Name -match '(?i)(^|/)uploads(/|$)' -and -not $Name.StartsWith('frontend/src/shared/uploads/')) -or
        $Name -match '(?i)\.(pem|key|pfx|p12|dump|bak|sqlite3?|psd|ai|indd|log|env)$' -or
        $Name -match '(?i)(^|/)\.env\.(local|prod|production)$') {
        throw 'Release source contains a forbidden runtime, private or customer-data path.'
    }
}

function Assert-RowadReleaseSourceSafety([string] $Repo,$Source) {
    foreach ($file in $Source.files) {
        $name=[string]$file.path
        Assert-RowadReleaseSourcePath $name
        $path=Get-RowadPackagingPath $Repo $name
        Assert-RowadReleaseContentSafety ([IO.File]::ReadAllBytes($path))
    }
}

function Assert-RowadReleaseContentSafety([byte[]] $Bytes) {
    # Check binaries too: literal ASCII private material can be embedded anywhere.
    $text=[Text.Encoding]::UTF8.GetString($Bytes)
    if ($text -match '-----BEGIN (?:RSA |EC |OPENSSH |ENCRYPTED )?PRIVATE KEY-----' -or
        $text -match '(?m)^\s*(?:ROWAD_DB_(?:MIGRATION|RUNTIME)_PASSWORD|ROWAD_MAINTENANCE_CONTROL_TOKEN)\s*=\s*[a-fA-F0-9]{96}\s*$') {
        throw 'Release source contains private material; details suppressed.'
    }
}

function Get-RowadReleaseDirectoryInventory($Source) {
    $guides=@('docs/KNOWLEDGE_BASE.md','docs/packaging.md','docs/offline-images.md',
        'docs/release-directory.md','docs/production-configuration.md','docs/container-hardening.md',
        'docs/production-compose-validation.md','docs/production-launcher.md','docs/release-gate.txt',
        'docs/install-ar.txt','docs/startup-ar.txt','docs/update-ar.txt','docs/recovery-ar.txt',
        'docs/operator-backup-restore-ar.txt','docs/backup-repository-ar.txt','docs/client-trust-ar.txt',
        'docs/operator-ownership.txt','docs/operator-operations-status.md','docs/network-plan.txt',
        'docs/setup-inputs.txt','docs/openapi.yaml','deployment/README.md','release/README.txt')
    $exclude=@('deployment/scripts/New-DevCertificate.ps1','deployment/scripts/Set-DevLanFirewall.ps1',
        'deployment/scripts/Initialize-ProductionShape.ps1','deployment/scripts/Process-DevBackupCommand.ps1',
        'deployment/scripts/dev-app-health.sh','deployment/scripts/Stage-MaintenanceRelease.ps1')
    $files=@($Source.files | Where-Object {
        ($_.path.StartsWith('deployment/scripts/') -and $_.path -notin $exclude) -or
        ($_.path.StartsWith('deployment/templates/') -and $_.path -ne 'deployment/templates/dev.env.example') -or
        $_.path.StartsWith('backend/src/main/resources/db/migration/') -or
        $_.path.StartsWith('backend/src/main/resources/documents/') -or
        $_.path.StartsWith('frontend/public/assets/') -or
        $_.path -in $guides -or $_.path -in @('Start-Rowad-Production.cmd','Start-Rowad-Production.ps1',
            'backend/Dockerfile','deployment/web.Dockerfile','deployment/maintenance.Dockerfile',
            'deployment/build-context.dockerignore','deployment/compose.yaml','deployment/nginx/production.conf',
            'deployment/maintenance-entrypoint.sh') -or
        $_.path -match '^docs/evidence/(114-|115-|116-|117-|119-)' -or
        $_.path -match '^tests/release/(?:[^/]+\.Tests\.ps1|fixtures/[^/]+\.json)$'
    } | ForEach-Object path | Sort-Object -Unique)
    foreach ($required in @('deployment/scripts/Release-Directory.ps1','deployment/scripts/package-release.ps1',
        'deployment/scripts/setup.ps1','deployment/scripts/start.ps1','deployment/scripts/backup.ps1',
        'deployment/scripts/restore.ps1','deployment/scripts/Restore-RuntimeStage.ps1',
        'deployment/scripts/Recover-InterruptedBackup.ps1','deployment/scripts/Production-Launcher.ps1',
        'deployment/templates/production.env.example','deployment/templates/runtime.env.example',
        'deployment/templates/setup.config.example.json','deployment/templates/backup-run.config.example.json',
        'deployment/templates/recovery-allocation.example.json','docs/release-directory.md',
        'backend/src/main/resources/db/migration/V11__initial_seeds.sql')) {
        if ($required -notin $files) { throw "Release directory source inventory is incomplete: $required" }
    }
    return $files
}

function Write-RowadReleaseChecksums([string] $Root) {
    $lines=@(Get-ChildItem -LiteralPath $Root -File -Recurse -Force | ForEach-Object {
        $relative=[IO.Path]::GetRelativePath($Root,$_.FullName).Replace('\','/')
        if ($relative -notin @('manifest.json','checksums.sha256')) {
            "$(Get-RowadPackagingHash $_.FullName)  $relative"
        }
    } | Sort-Object)
    [IO.File]::WriteAllText((Join-Path $Root 'checksums.sha256'),($lines -join "`n")+"`n",[Text.UTF8Encoding]::new($false))
}

function Assert-RowadReleaseDirectory($Manifest,[string] $Root) {
    if ($Manifest.status -ceq 'FINAL_PENDING_APPROVAL' -and $Manifest.source.workingTreeClean -ne $true) {
        throw 'Final release directory requires clean source identity.'
    }
    $c=$Manifest.releaseDirectory
    if ($c.contractVersion -ne 1 -or $c.entryPoint -cne 'deployment/scripts/package-release.ps1' -or
        $c.sourceSnapshotSha256 -cne $Manifest.source.snapshotSha256 -or
        $c.checksums -cne 'checksums.sha256' -or $Manifest.businessDataIncluded -ne $false -or
        $Manifest.productionSecretsIncluded -ne $false -or $Manifest.dataBackup -ne $false) {
        throw 'Release directory contract or privacy declaration is invalid.'
    }
    Assert-RowadPackagingSource $Manifest.source $Manifest.source
    $source=@{}; foreach ($file in $Manifest.source.files) {
        Assert-RowadReleaseSourcePath ([string]$file.path)
        $source[[string]$file.path]=$file
    }
    $artifacts=@{}; foreach ($file in $Manifest.artifacts) { $artifacts[[string]$file.path]=$file }
    $required=@(Get-RowadReleaseDirectoryInventory $Manifest.source)
    foreach ($relative in $required) {
        $key='inventory/'+$relative
        if (-not $artifacts.ContainsKey($key) -or $artifacts[$key].sha256 -cne $source[$relative].sha256 -or
            [long]$artifacts[$key].bytes -ne [long]$source[$relative].bytes -or $key -notin $Manifest.requiredInventory) {
            throw 'Release directory omits or changes a source-bound required inventory file.'
        }
    }
    foreach ($artifact in $Manifest.artifacts) {
        if ($artifact.path.StartsWith('inventory/') -and -not $artifact.path.StartsWith('inventory/tests/e2e/node_modules/')) {
            $relative=$artifact.path.Substring(10)
            if (-not $source.ContainsKey($relative) -or $artifact.sha256 -cne $source[$relative].sha256 -or
                [long]$artifact.bytes -ne [long]$source[$relative].bytes) { throw 'Release inventory is not bound to its source identity.' }
        }
        if ($artifact.path.StartsWith('inventory/')) {
            Assert-RowadReleaseSourcePath $artifact.path.Substring(10)
            Assert-RowadReleaseContentSafety ([IO.File]::ReadAllBytes((Get-RowadPackagingPath $Root $artifact.path)))
        }
    }
    $expected=@($Manifest.artifacts | Where-Object path -ne 'checksums.sha256' | ForEach-Object { "$($_.sha256)  $($_.path)" } | Sort-Object)
    $actual=@([IO.File]::ReadAllLines((Join-Path $Root 'checksums.sha256')))
    if (($actual -join "`n") -cne ($expected -join "`n")) { throw 'Release checksum list is incomplete or conflicting.' }
    Assert-RowadSourceArchive (Join-Path $Root 'handover/source-and-lockfiles.zip') $Manifest.source
    # Independently scan the archive's actual bytes, not only its declared paths.
    $zip=[IO.Compression.ZipFile]::OpenRead((Join-Path $Root 'handover/source-and-lockfiles.zip'))
    try { foreach ($entry in $zip.Entries) { Assert-RowadReleaseContentSafety (Get-RowadZipEntryBytes $zip $entry.FullName) } }
    finally { $zip.Dispose() }
    $templates=@($required | Where-Object { $_.StartsWith('deployment/templates/') })
    if ($c.templateApproval -cne 'SOURCE_CONTROLLED_REQUIRES_RELEASE_APPROVAL' -or
        (@($c.templates | Sort-Object) -join '|') -cne ($templates -join '|')) {
        throw 'Release configuration template inventory or approval declaration is invalid.'
    }
    if ($Manifest.status -ceq 'PREPARATION_ONLY_NOT_INSTALLABLE') {
        if ($c.installable -ne $false -or @($Manifest.images).Count -ne 0 -or @($Manifest.missingFinal).Count -eq 0 -or
            $Manifest.ContainsKey('packaging') -or $Manifest.ContainsKey('offlineImages') -or
            @($Manifest.artifacts | Where-Object { $_.path.StartsWith('runtime/') -or $_.path.StartsWith('images/') }).Count) {
            throw 'Preparation directory must not claim tested runtime images or installation readiness.'
        }
        $evidence=Get-Content -LiteralPath (Join-Path $Root 'evidence/release-guards.json') -Raw | ConvertFrom-Json -AsHashtable
        if ($evidence.sourceSnapshotSha256 -cne $Manifest.source.snapshotSha256 -or
            $evidence.scope -cne 'RELEASE_GUARDS_ONLY' -or $evidence.fullApplicationBuildTested -ne $false -or
            $evidence.rawChildOutputSaved -ne $false -or $evidence.tests.Count -ne (Get-RowadReleaseGuardTests).Count) {
            throw 'Preparation evidence is missing or belongs to another source.'
        }
        foreach ($test in Get-RowadReleaseGuardTests) {
            $record=@($evidence.tests | Where-Object script -ceq $test)
            if ($record.Count -ne 1 -or $record[0].status -cne 'PASS' -or $record[0].exitCode -ne 0 -or
                $record[0].scriptSha256 -cne $source[$test].sha256) { throw 'Preparation release-guard evidence is incomplete or failing.' }
        }
    } elseif ($c.installable -ne $true) { throw 'Complete runtime release must declare an installable payload, pending independent approval.' }
}

function Get-RowadReleaseGuardTests {
    return @('tests/release/release-directory.Tests.ps1','tests/release/package-release.Tests.ps1',
        'tests/release/packaging-contract.Tests.ps1','tests/release/offline-images.Tests.ps1',
        'tests/release/production-configuration.Tests.ps1','tests/release/container-hardening.Tests.ps1',
        'tests/release/production-compose-validation.Tests.ps1','tests/release/production-launcher.Tests.ps1',
        'tests/release/restore-runtime-guards.Tests.ps1')
}

function New-RowadReleaseDirectoryContract($Source,[bool] $Installable) {
    return @{contractVersion=1;entryPoint='deployment/scripts/package-release.ps1';sourceSnapshotSha256=$Source.snapshotSha256
        checksums='checksums.sha256';installable=$Installable;templateApproval='SOURCE_CONTROLLED_REQUIRES_RELEASE_APPROVAL'
        templates=@(Get-RowadReleaseDirectoryInventory $Source | Where-Object { $_.StartsWith('deployment/templates/') })}
}

function New-RowadReleasePreparation([string] $Repo,[string] $Stage,[string] $ReleaseId) {
    $source=Get-RowadPackagingSource $Repo
    Assert-RowadReleaseSourceSafety $Repo $source
    $required=@(Get-RowadReleaseDirectoryInventory $source)
    [void](New-Item -ItemType Directory -Path $Stage)
    foreach ($directory in @('inventory','handover','evidence')) { [void](New-Item -ItemType Directory -Path (Join-Path $Stage $directory)) }
    [IO.File]::WriteAllText((Join-Path $Stage '.rowad-generated'),'ROWAD_GENERATED_RELEASE_PACKAGE_V1')
    $records=@(foreach ($test in Get-RowadReleaseGuardTests) {
        try { $null=Invoke-RowadPackagingCommand (Join-Path $PSHOME 'pwsh.exe') @('-NoProfile','-File',(Join-Path $Repo $test)) 300 }
        catch { throw "Release preparation guard failed: $test. Child diagnostics suppressed; no directory published." }
        Write-Host "PASS $test"
        @{script=$test;scriptSha256=(Get-RowadPackagingHash (Join-Path $Repo $test));status='PASS';exitCode=0}
    })
    Assert-RowadPackagingSource $source (Get-RowadPackagingSource $Repo)
    foreach ($relative in $required) {
        $target=Get-RowadPackagingPath $Stage ('inventory/'+$relative)
        [void](New-Item -ItemType Directory -Path (Split-Path -Parent $target) -Force)
        Copy-Item -LiteralPath (Get-RowadPackagingPath $Repo $relative) -Destination $target
    }
    New-RowadSourceArchive (Join-Path $Stage 'handover/source-and-lockfiles.zip') $Repo $source
    $evidence=@{schemaVersion=1;scope='RELEASE_GUARDS_ONLY';sourceSnapshotSha256=$source.snapshotSha256
        observedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');fullApplicationBuildTested=$false;rawChildOutputSaved=$false;tests=$records}
    [IO.File]::WriteAllText((Join-Path $Stage 'evidence/release-guards.json'),($evidence | ConvertTo-Json -Depth 8))
    [IO.File]::WriteAllText((Join-Path $Stage 'README.txt'),@'
ROWAD OFFLINE RELEASE PREPARATION -- NOT INSTALLABLE OR APPROVED
Current source, scripts, migrations, templates, recovery scripts and local assets
are checksum-bound. Only release guard tests ran; this is not a tested app build.
Missing: current-source JARs/assets/browser/image archives, native recovery tools,
offline compiler/dependency caches, clean-engine import and release acceptance.
Templates require independent release approval and protected host reconciliation.
Never fill secrets, TLS keys or customer data inside this directory.
Verify using inventory/deployment/scripts/package-release.ps1 -VerifyOnly
-BundlePath <this directory>. Exit 0 confirms integrity, not production readiness.
The manifest's SHA-256 must be recorded outside this directory and independently
approved before trusting a complete future release. Rebuild; do not patch this one.
'@)
    Write-RowadReleaseChecksums $Stage
    $artifacts=@(Get-ChildItem -LiteralPath $Stage -File -Recurse -Force | Sort-Object FullName | ForEach-Object {
        @{path=[IO.Path]::GetRelativePath($Stage,$_.FullName).Replace('\','/');bytes=$_.Length;sha256=(Get-RowadPackagingHash $_.FullName)}
    })
    $manifest=@{manifestVersion=2;releaseId=$ReleaseId;status='PREPARATION_ONLY_NOT_INSTALLABLE';targetPlatform='linux/amd64'
        createdAtUtc=[DateTimeOffset]::UtcNow.ToString('o');source=$source;images=@()
        releaseDirectory=(New-RowadReleaseDirectoryContract $source $false)
        businessDataIncluded=$false;productionSecretsIncluded=$false;dataBackup=$false;artifacts=$artifacts
        requiredInventory=@($artifacts.path | Sort-Object)
        missingFinal=@('CURRENT_SOURCE_APPLICATION_BUILD_AND_FULL_TESTS','CURRENT_SOURCE_FOUR_IMAGES_AND_INITIALIZER_IMPORT_PROOF',
            'NATIVE_WINDOWS_RECOVERY_TOOLS_AND_OFFLINE_COMPILER_DEPENDENCIES','CLEAN_TESTED_SOURCE_AND_RECONCILED_FROZEN_KB',
            'INDEPENDENT_RELEASE_TEMPLATE_AND_BUSINESS_APPROVAL','PROTECTED_HOST_CONFIGURATION_TLS_AND_OPERATIONAL_ACCEPTANCE')}
    [IO.File]::WriteAllText((Join-Path $Stage 'manifest.json'),($manifest | ConvertTo-Json -Depth 30),[Text.UTF8Encoding]::new($false))
    Assert-RowadPackagingSource $source (Get-RowadPackagingSource $Repo)
    return $manifest
}
