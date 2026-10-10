[CmdletBinding()]
param(
    [ValidatePattern('^[A-Za-z0-9][A-Za-z0-9._-]{2,63}$')]
    [string] $ReleaseId = ('dev-' + (Get-Date -Format 'yyyyMMdd-HHmmss')),
    [ValidateSet('Development', 'Final')]
    [string] $Mode = 'Development',
    [switch] $UseExistingBuild,
    [switch] $VerifyOnly,
    [string] $BundlePath,
    [string] $ReleaseRef
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Release-TestEvidence.ps1')
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$releaseRoot = Join-Path $repo 'release'
$buildOut = Join-Path $releaseRoot 'out'
$marker = 'ROWAD_GENERATED_RELEASE_PACKAGE_V1'
$postgresImage = 'postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'
$jdkRoot = 'C:\RowadBuildTools\temurin-21.0.12.1'
$nodeRoot = 'C:\RowadBuildTools\node-v24.19.0'
$mavenCache = 'C:\RowadBuildCache\packages\maven-repository'
$npmCache = 'C:\RowadBuildCache\packages\npm-cache'

function Get-Hash([string] $path) {
    return (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
}
function Assert-Exit([string] $step) {
    if ($LASTEXITCODE -ne 0) { throw "$step failed with exit code $LASTEXITCODE" }
}
function Assert-Under([string] $path, [string] $parent) {
    $resolved = [IO.Path]::GetFullPath($path)
    $prefix = [IO.Path]::GetFullPath($parent).TrimEnd('\') + '\'
    if (-not $resolved.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Path is outside permitted root: $resolved"
    }
}
function Assert-NoReparse([string] $path) {
    if ((Get-Item -LiteralPath $path).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw "Refusing a reparse point: $path"
    }
}
function Assert-File([string] $path) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "Required file missing: $path" }
    Assert-NoReparse $path
}
function Assert-Directory([string] $path) {
    if (-not (Test-Path -LiteralPath $path -PathType Container)) { throw "Required directory missing: $path" }
    Assert-NoReparse $path
}
function Get-Relative([string] $base, [string] $path) {
    return [IO.Path]::GetRelativePath($base, $path).Replace('\', '/')
}
function Assert-DistributablePath([string] $relative) {
    $approvedUploadSource = $relative -in @(
        'frontend/src/shared/uploads/',
        'frontend/src/shared/uploads/uploads.css',
        'frontend/src/shared/uploads/UploadField.tsx',
        'frontend/src/shared/uploads/AttachmentList.tsx')
    if (($relative -match '(?i)(^|/)(secrets|uploads|backup-staging|production-dumps)(/|$)' -and
            -not $approvedUploadSource) -or
        $relative -match '(?i)\.(pem|key|pfx|dump|bak|psd|ai|indd)$' -or
        $relative -match '(?i)(^|/)\.env$') {
        throw "Refusing sensitive or unrelated file in distributable bundle: $relative"
    }
}
function Assert-Manifest([string] $path) {
    Assert-Directory $path
    if (@(Get-ChildItem -LiteralPath $path -Directory -Recurse -Force |
            Where-Object { $_.Attributes -band [IO.FileAttributes]::ReparsePoint }).Count -ne 0) {
        throw 'Bundle contains a linked directory.'
    }
    $manifestPath = Join-Path $path 'manifest.json'
    Assert-File $manifestPath
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable
    if ($manifest.manifestVersion -ne 2 -or
        $manifest.status -notin @('DEVELOPMENT_ONLY_NOT_APPROVED', 'FINAL_PENDING_APPROVAL')) {
        throw 'Unsupported release manifest.'
    }
    if (@($manifest.artifacts).Count -eq 0) { throw 'Manifest has no artifacts.' }
    $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($artifact in $manifest.artifacts) {
        $relative = [string]$artifact.path
        Assert-DistributablePath $relative
        if ([string]::IsNullOrWhiteSpace($relative) -or $relative.StartsWith('/') -or
            $relative.Contains('\') -or $relative -match '[:\x00-\x1f]' -or
            $relative -match '(^|/)(\.|\.\.)(/|$)' -or
            $relative -eq 'manifest.json' -or -not $seen.Add($relative)) {
            throw "Invalid or duplicate artifact path: $relative"
        }
        $candidate = Join-Path $path ($relative.Replace('/', '\'))
        Assert-Under $candidate $path
        Assert-File $candidate
        $item = Get-Item -LiteralPath $candidate
        if ([long]$artifact.bytes -ne $item.Length -or
            [string]$artifact.sha256 -ne (Get-Hash $candidate)) {
            throw "Artifact checksum/size mismatch: $relative"
        }
    }
    foreach ($required in $manifest.requiredInventory) {
        if (-not $seen.Contains([string]$required)) { throw "Required inventory missing: $required" }
    }
    $actual = @(Get-ChildItem -LiteralPath $path -File -Recurse | ForEach-Object {
        Get-Relative $path $_.FullName
    } | Where-Object { $_ -ne 'manifest.json' })
    if ($actual.Count -ne $seen.Count -or @($actual | Where-Object { -not $seen.Contains($_) }).Count -ne 0) {
        throw 'Bundle contains unmanifested or missing files.'
    }
    if ($manifest.status -eq 'FINAL_PENDING_APPROVAL' -and @($manifest.missingFinal).Count -ne 0) {
        throw 'Final manifest still has missing requirements.'
    }
    if ($manifest.status -eq 'FINAL_PENDING_APPROVAL') {
        if ($manifest.testGate.schemaVersion -ne 1 -or $manifest.testGate.path -ne 'evidence/complete-test-gate/qualification.json' -or
            -not $seen.Contains($manifest.testGate.path) -or
            (Get-Hash (Join-Path $path $manifest.testGate.path)) -ne $manifest.testGate.sha256) {
            throw 'Final package lacks its sealed complete test gate.'
        }
        $null = Assert-CompleteReleaseTestEvidence (Join-Path $path 'evidence/complete-test-gate') $manifest
    }
    return $manifest
}
function Copy-InventoryFile([string] $relative, [string] $stage) {
    $source = Join-Path $repo ($relative.Replace('/', '\'))
    Assert-Under $source $repo
    Assert-File $source
    $destination = Join-Path $stage (('inventory/' + $relative).Replace('/', '\'))
    New-Item -ItemType Directory -Path (Split-Path -Parent $destination) -Force | Out-Null
    Copy-Item -LiteralPath $source -Destination $destination
}
function Invoke-TarZip([string] $destination, [string] $workingDirectory, [string[]] $entries) {
    Assert-Directory $workingDirectory
    Push-Location $workingDirectory
    try {
        & tar.exe -a -cf $destination @entries
        Assert-Exit "archive $destination"
        Assert-File $destination
    } finally { Pop-Location }
}
function Get-ImageRecord([string] $reference, [string] $service, [string] $stage) {
    $data = @(& docker image inspect $reference | ConvertFrom-Json)
    Assert-Exit "inspect $service image"
    if ($data.Count -ne 1 -or $data[0].Os -ne 'linux' -or $data[0].Architecture -ne 'amd64') {
        throw "$service image is not a single linux/amd64 image."
    }
    $archive = Join-Path $stage "images/$service.tar"
    $saveReference = if ($service -eq 'db') { 'postgres:17.11-bookworm' } else { $reference }
    $savedImage = @(& docker image inspect $saveReference | ConvertFrom-Json)
    Assert-Exit "inspect tagged $service image"
    if ($savedImage.Count -ne 1 -or $savedImage[0].Id -ne $data[0].Id) {
        throw "$service tag does not resolve to the pinned image."
    }
    # Preserve the tagged OCI index. A platform-only save drops the index
    # digest used by the pinned Compose reference on a fresh offline engine.
    & docker image save --output $archive $saveReference
    Assert-Exit "save $service image"
    Assert-File $archive
    $archiveIndex = (& tar.exe -xOf $archive 'index.json' | Out-String) | ConvertFrom-Json
    Assert-Exit "inspect $service archive index"
    if (@($archiveIndex.manifests | Where-Object { $_.digest -eq $data[0].Id }).Count -ne 1) {
        throw "$service archive does not retain its pinned OCI index digest."
    }
    $archiveTags = (& tar.exe -xOf $archive 'manifest.json' | Out-String) | ConvertFrom-Json
    Assert-Exit "inspect $service archive tag"
    if (@($archiveTags | Where-Object { @($_.RepoTags) -contains $saveReference }).Count -ne 1) {
        throw "$service archive does not retain its importable repository tag."
    }
    $repository = if ($service -eq 'db') { 'postgres' } else { "rowad/$service" }
    return [ordered]@{
        service = $service
        sourceReference = $reference
        pinnedReference = "$repository@$($data[0].Id)"
        platform = 'linux/amd64'
        imageId = $data[0].Id
        archive = "images/$service.tar"
        archiveBytes = (Get-Item -LiteralPath $archive).Length
        archiveSha256 = Get-Hash $archive
    }
}

if ($VerifyOnly) {
    if ([string]::IsNullOrWhiteSpace($BundlePath)) { throw 'VerifyOnly requires BundlePath.' }
    $verified = Assert-Manifest $BundlePath
    Write-Output "VERIFIED $($verified.releaseId) $($verified.status)"
    exit 0
}
if ($BundlePath) { throw 'BundlePath is only valid with VerifyOnly.' }
if ($Mode -eq 'Final') {
    # Validate connected acquisition evidence before any build/output mutation.
    # Supplied asset rights and required application qualification stay explicit.
    & (Join-Path $PSScriptRoot 'Assert-OfflineDependencyInputs.ps1') -RequireFreezeEligible
    $dependencyCatalog = Get-Content -LiteralPath (Join-Path $repo 'docs/dependency-inputs.json') -Raw | ConvertFrom-Json -AsHashtable
    $dependencyRoot = [string]$dependencyCatalog.inputRoot
    $mavenCache = Join-Path $dependencyRoot 'licensed-maven-repository'
    $npmCache = Join-Path $dependencyRoot 'vendor-seeded-npm-cache'
    if ($ReleaseRef -notmatch '^refs/(heads|tags)/[^\s]+$') { throw 'Final packaging requires the actual fully qualified release branch or tag.' }
    $releaseCommit = (& git -C $repo rev-parse ($ReleaseRef + '^{commit}') | Out-String).Trim()
    Assert-Exit 'resolve actual release ref'
    $headCommit = (& git -C $repo rev-parse HEAD | Out-String).Trim()
    Assert-Exit 'resolve checked-out release commit'
    $dirtySource = @(& git -C $repo status --porcelain)
    Assert-Exit 'inspect release working tree'
    if ($releaseCommit -ne $headCommit -or $dirtySource.Count) { throw 'Final package requires the clean exact release ref, including committed uploaded changes.' }
}

$target = Join-Path $releaseRoot $ReleaseId
$stage = Join-Path $releaseRoot ('.package-staging-' + $ReleaseId + '-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
Assert-Under $target $releaseRoot
Assert-Under $stage $releaseRoot
if (Test-Path -LiteralPath $target) { throw "Release ID already exists: $target" }
if (-not $UseExistingBuild) {
    & (Join-Path $PSScriptRoot 'build.ps1')
    Assert-Exit 'guarded build/tests'
}
Assert-Directory $buildOut
Assert-File (Join-Path $buildOut '.rowad-generated')
if ((Get-Content -LiteralPath (Join-Path $buildOut '.rowad-generated') -Raw).Trim() -ne
    'ROWAD_GENERATED_BUILD_OUTPUT_V1') { throw 'Unrecognized build output marker.' }
$buildManifestPath = Join-Path $buildOut 'manifest.json'
Assert-File $buildManifestPath
$buildManifest = Get-Content -LiteralPath $buildManifestPath -Raw | ConvertFrom-Json -AsHashtable
if ($buildManifest.status -ne 'BUILD_ONLY_NOT_APPROVED' -or
    @($buildManifest.artifacts).Count -eq 0) { throw 'Build output is incomplete.' }
foreach ($artifact in $buildManifest.artifacts) {
    $candidate = Join-Path $buildOut ($artifact.path.Replace('/', '\'))
    Assert-Under $candidate $buildOut
    Assert-File $candidate
    if ((Get-Item -LiteralPath $candidate).Length -ne [long]$artifact.bytes -or
        (Get-Hash $candidate) -ne [string]$artifact.sha256) {
        throw "Build output checksum mismatch: $($artifact.path)"
    }
}
$buildFiles = @(Get-ChildItem -LiteralPath $buildOut -File -Recurse |
    ForEach-Object { Get-Relative $buildOut $_.FullName } |
    Where-Object { $_ -ne 'manifest.json' })
$buildListed = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
foreach ($artifact in $buildManifest.artifacts) { [void]$buildListed.Add([string]$artifact.path) }
if ($buildFiles.Count -ne $buildListed.Count -or
    @($buildFiles | Where-Object { -not $buildListed.Contains($_) }).Count -ne 0) {
    throw 'Build output contains an unmanifested file.'
}

$required = @(
    'deployment/compose.yaml',
    'deployment/app/Dockerfile', 'deployment/web.Dockerfile',
    'deployment/nginx/production.conf', 'deployment/maintenance.Dockerfile',
    'deployment/maintenance-entrypoint.sh',
    'deployment/templates/production.env.example',
    'deployment/templates/setup.config.example.json',
    'deployment/templates/backup-repository.config.example.json',
    'deployment/templates/backup-run.config.example.json',
    'deployment/scripts/Resolve-ProductionBackupPath.ps1',
    'deployment/scripts/Backup-SchedulePolicy.ps1',
    'deployment/scripts/Retention-Safety.ps1',
    'docs/production-backup-path-reconciliation.txt',
    'docs/production-backup-repository-146.txt',
    'docs/production-coherent-snapshot-147.txt',
    'docs/production-snapshot-execution-148.txt',
    'docs/production-backup-schedule-149.txt',
    'docs/production-retention-150.txt',
    'docs/same-pc-backup-boundary-151.txt',
    'docs/backup-data-loss-alerts-152.txt',
    'deployment/templates/update-run.example.json',
    'deployment/templates/upload-policy.example.properties',
    'deployment/templates/approved-logos.example.txt',
    'deployment/scripts/Initialize-ProductionHostFiles.ps1',
    'deployment/scripts/Initialize-BackupRepository.ps1',
    'deployment/scripts/setup.ps1',
    'deployment/scripts/Backup-DumpStage.ps1',
    'deployment/scripts/Backup-ResticStage.ps1',
    'deployment/scripts/Backup-LeaseSafety.ps1',
    'deployment/scripts/Build-RecoveryManifest.ps1',
    'deployment/scripts/Restore-Stage.ps1',
    'deployment/scripts/Recovery-Failure.ps1',
    'deployment/scripts/Review-RecoveryInterruption.ps1',
    'deployment/scripts/Restore-RuntimeStage.ps1',
    'deployment/scripts/Restore-Host.ps1',
    'deployment/scripts/Restore-NumberSequences.ps1',
    'deployment/scripts/restore-drill.ps1',
    'tests/e2e/playwright.config.mjs',
    'tests/e2e/restore-drill.spec.ts',
    'tests/e2e/package.json',
    'tests/e2e/package-lock.json',
    'tests/fixtures/restore-drill/seed-disposable-accounts.sql',
    'deployment/templates/verified-restore.empty.example.json',
    'deployment/templates/restore-drill.representative.example.json',
    'deployment/templates/restore-drill.snapshot-recovery.example.json',
    'deployment/scripts/restore-transient-metadata.sql',
    'deployment/scripts/Update-Preflight.ps1',
    'deployment/scripts/update.ps1',
    'deployment/scripts/Backup-Preflight.ps1',
    'deployment/scripts/retention.ps1',
    'deployment/scripts/scheduled-backup.ps1',
    'deployment/scripts/scheduled-restore-drill.ps1',
    'deployment/scripts/Register-BackupSchedule.ps1',
    'deployment/scripts/Measure-BackupDisk.ps1',
    'deployment/scripts/Measure-CertificateStatus.ps1',
    'deployment/scripts/Backup-SnapshotHealth.ps1',
    'deployment/scripts/Recovery-FileInventory.ps1',
    'deployment/scripts/Restore-BusinessState.ps1',
    'deployment/scripts/Restore-DrillScope.ps1',
    'deployment/templates/restore-drill.snapshot-recovery.example.json',
    'deployment/templates/restore-drill.representative.example.json',
    'deployment/templates/verified-restore.empty.example.json',
    'deployment/scripts/Verify-BackupSnapshot.ps1',
    'deployment/scripts/Process-BackupCommand.ps1',
    'deployment/scripts/Backup-CommandContract.ps1',
    'deployment/scripts/common.ps1',
    'deployment/scripts/New-ProductionTls.ps1',
    'deployment/scripts/Manage-ProductionTls.ps1',
    'deployment/scripts/Export-OperatingPcCertificate.ps1',
    'docs/certificate-renewal-rollover.txt',
    'docs/certificate-renewal-rollover-ar.txt',
    'docs/client-ca-windows-android.txt',
    'deployment/scripts/Set-ProductionFirewall.ps1',
    'deployment/scripts/Production-FirewallPolicy.ps1',
    'deployment/scripts/Test-ProductionLanClient.ps1',
    'deployment/scripts/Production-NetworkPolicy.ps1',
    'docs/production-firewall-verification.txt',
      'docs/production-network-isolation-verification.txt',
      'docs/production-nginx-verification.txt',
      'docs/production-wan-disconnected-acceptance.txt',
      'docs/production-wan-client-checklist.csv',
    'deployment/scripts/Invoke-MaintenanceTool.ps1',
    'deployment/scripts/Invoke-LocalMaintenanceControl.ps1',
    'docs/KNOWLEDGE_BASE.md', 'docs/network-plan.txt',
    'docs/client-trust-ar.txt', 'docs/install-ar.txt', 'docs/startup-ar.txt',
    'docs/update-ar.txt',
    'docs/backup-repository-ar.txt',
    'docs/recovery-ar.txt',
    'docs/operator-recovery-runbook-160.txt', 'docs/operator-recovery-parameters-160.json',
    'docs/operator-ownership.txt',
    'docs/operator-operations-status.md', 'docs/release-gate.txt',
    'docs/host-incident-visibility-168.txt',
    'docs/browser-conditional-verification-171.txt',
    'docs/openapi.yaml', 'docs/setup-inputs.txt',
    'docs/evidence/18.08-production-shape-verification.txt',
    'docs/evidence/19.02-setup-verification.txt',
    'backend/src/main/resources/upload-policy.properties',
    'backend/src/main/resources/documents/templates/v1/Almarai-Regular.ttf',
    'backend/src/main/resources/documents/invoice/v2/print.css',
    'backend/src/main/resources/documents/receipt/v2/print.css',
    'frontend/public/assets/fonts/Almarai-Regular.ttf',
    'frontend/public/assets/fonts/Almarai-Bold.ttf'
)
$finalFiles = @('deployment/scripts/start.ps1','deployment/scripts/backup.ps1',
    'deployment/scripts/restore.ps1','docs/operator-backup-restore-ar.txt',
    'docs/evidence/19.01-package-verification.txt')
$sounds = @(Get-ChildItem -LiteralPath (Join-Path $repo 'frontend/public/assets/sounds') -File |
    Where-Object Extension -in '.mp3','.wav','.ogg')
$requiredSoundNames = @('task-new.wav', 'task-completed.wav', 'task-failed.wav')
if ($Mode -eq 'Final') {
    $required += $finalFiles
    $required += @('deployment/scripts/Assert-OfflineDependencyInputs.ps1',
        'docs/dependency-inputs.json','docs/connected-inputs-review.txt',
        'deployment/scripts/Release-TestEvidence.ps1','deployment/scripts/Invoke-CompleteReleaseTests.ps1',
        'deployment/scripts/Measure-CompleteTestCoverage.ps1',
        'deployment/scripts/Invoke-CiPostgresQualification.ps1',
        'deployment/scripts/Invoke-ReleaseSourceChecks.ps1','docs/complete-release-test-gate.txt')
    $required += @($sounds | ForEach-Object { Get-Relative $repo $_.FullName })
}
$missingFinal = [Collections.Generic.List[string]]::new()
foreach ($relative in @('deployment/scripts/start.ps1','deployment/scripts/restore.ps1',
        'docs/operator-backup-restore-ar.txt')) {
    if (-not (Test-Path -LiteralPath (Join-Path $repo $relative) -PathType Leaf)) {
        $missingFinal.Add($relative)
    }
}
$backupPath = Join-Path $repo 'deployment/scripts/backup.ps1'
$backupImplemented = $false
if (Test-Path -LiteralPath $backupPath -PathType Leaf) {
    $backupTokens = $null; $backupErrors = $null
    $backupAst = [Management.Automation.Language.Parser]::ParseFile($backupPath, [ref]$backupTokens, [ref]$backupErrors)
    $backupImplemented = $backupErrors.Count -eq 0 -and
        @($backupAst.ParamBlock.Parameters | Where-Object { $_.Name.VariablePath.UserPath -ceq 'SnapshotOnce' }).Count -eq 1 -and
        $null -ne $backupAst.Find({param($n) $n -is [Management.Automation.Language.CommandAst] -and $n.GetCommandName() -ceq 'Invoke-RowadSnapshotHealth'}, $true) -and
        $null -ne $backupAst.Find({param($n) $n -is [Management.Automation.Language.CommandAst] -and $n.GetCommandName() -ceq 'Write-RowadBackupSuccess'}, $true)
}
if (-not $backupImplemented) {
    $missingFinal.Add('deployment/scripts/backup.ps1 (production implementation)')
}
foreach ($soundName in $requiredSoundNames) {
    $soundPath = Join-Path $repo "frontend/public/assets/sounds/$soundName"
    if (-not (Test-Path -LiteralPath $soundPath -PathType Leaf) -or
        (Get-Item -LiteralPath $soundPath).Length -le 44) {
        $missingFinal.Add("approved local notification sound asset: $soundName")
        continue
    }
    $stream = [IO.File]::OpenRead($soundPath)
    try {
        $header = [byte[]]::new(12)
        if ($stream.Read($header, 0, $header.Length) -ne $header.Length -or
            [Text.Encoding]::ASCII.GetString($header, 0, 4) -ne 'RIFF' -or
            [Text.Encoding]::ASCII.GetString($header, 8, 4) -ne 'WAVE') {
            $missingFinal.Add("invalid local WAV notification sound: $soundName")
        }
    } finally {
        $stream.Dispose()
    }
}
if ($Mode -eq 'Final' -and $missingFinal.Count -ne 0) {
    throw ('Final release requirements missing: ' + ($missingFinal -join '; '))
}
foreach ($relative in $required) { Assert-File (Join-Path $repo $relative) }
$migrations = @(Get-ChildItem -LiteralPath (Join-Path $repo 'backend/src/main/resources/db/migration') -File |
    Where-Object Name -match '^V[0-9_.]+__.*\.sql$' | Sort-Object Name)
if ($migrations.Count -lt 1 -or
    @($migrations | Where-Object Name -eq 'V11__initial_seeds.sql').Count -ne 1) {
    throw 'Migration/seed source inventory is missing.'
}
Assert-File (Join-Path $repo 'backend/src/main/java/com/rowad/documents/InvoiceTemplateV2.java')
Assert-File (Join-Path $repo 'backend/src/main/java/com/rowad/documents/ReceiptTemplateV2.java')
$handoverRoots = if ($Mode -eq 'Final') { @($mavenCache,$npmCache) } else { @($jdkRoot,$nodeRoot,$mavenCache,$npmCache) }
foreach ($path in $handoverRoots) { Assert-Directory $path }

New-Item -ItemType Directory -Path $stage | Out-Null
Set-Content -LiteralPath (Join-Path $stage '.rowad-generated') -NoNewline -Value $marker
foreach ($directory in @('runtime','inventory','images','handover')) {
    New-Item -ItemType Directory -Path (Join-Path $stage $directory) | Out-Null
}
Get-ChildItem -LiteralPath $buildOut -Force | Copy-Item -Destination (Join-Path $stage 'runtime') -Recurse -Force
$offlineNode = Join-Path $nodeRoot 'node-v24.19.0-win-x64\node.exe'
if ($Mode -eq 'Final') { $offlineNode = Join-Path $dependencyRoot 'runtime-windows/node.exe' }
Assert-File $offlineNode
Copy-Item -LiteralPath $offlineNode -Destination `
    (Join-Path $stage 'runtime\maintenance\node.exe')
foreach ($relative in $required) { Copy-InventoryFile $relative $stage }
$drillModules = Join-Path $repo 'tests\e2e\node_modules'
if (-not (Test-Path -LiteralPath (Join-Path $drillModules '@playwright\test\cli.js') -PathType Leaf)) {
    throw 'The offline restore-drill Playwright dependencies are missing.'
}
Copy-Item -LiteralPath $drillModules -Destination `
    (Join-Path $stage 'inventory\tests\e2e\node_modules') -Recurse -Force
Copy-InventoryFile 'backend/src/main/resources/db/migration/README.md' $stage
foreach ($migration in $migrations) {
    Copy-InventoryFile (Get-Relative $repo $migration.FullName) $stage
}
foreach ($relative in @('deployment/scripts/backup.ps1','deployment/scripts/build.ps1',
        'deployment/scripts/test.ps1','deployment/scripts/package-release.ps1',
        'backend/src/main/java/com/rowad/documents/InvoiceTemplateV2.java',
        'backend/src/main/java/com/rowad/documents/ReceiptTemplateV2.java')) {
    Copy-InventoryFile $relative $stage
}

$sourceEntries = @(
    'backend/src','backend/pom.xml','backend/mvnw','backend/mvnw.cmd','backend/.mvn',
    'frontend/src','frontend/public','frontend/package.json','frontend/package-lock.json',
    'frontend/vite.config.ts','frontend/tsconfig.json',
    'tests/e2e/playwright.config.mjs','tests/e2e/package.json','tests/e2e/package-lock.json',
    'tests/e2e/fixtures','tests/release','docs/toolchain-lock.txt','docs/KNOWLEDGE_BASE.md',
    '.github/workflows/ci.yml','deployment/build-toolchain.json',
    'deployment/scripts/Release-TestEvidence.ps1','deployment/scripts/Invoke-CompleteReleaseTests.ps1',
    'deployment/scripts/Invoke-ReleaseSourceChecks.ps1','deployment/scripts/Measure-CompleteTestCoverage.ps1',
    'deployment/scripts/Invoke-CiPostgresQualification.ps1','docs/complete-release-test-gate.txt'
)
$sourceEntries += @(Get-ChildItem -LiteralPath (Join-Path $repo 'tests/e2e') -File |
    Where-Object Name -match '\.spec\.(mjs|ts)$' |
    ForEach-Object { Get-Relative $repo $_.FullName })
Invoke-TarZip (Join-Path $stage 'handover/source-and-lockfiles.zip') $repo $sourceEntries
$sourceArchivePaths = @(& tar.exe -tf (Join-Path $stage 'handover/source-and-lockfiles.zip'))
Assert-Exit 'inspect source handover archive'
foreach ($entry in $sourceArchivePaths) { Assert-DistributablePath ([string]$entry).Replace('\','/') }
$packagedCommit = (& git -C $repo rev-parse HEAD | Out-String).Trim()
Assert-Exit 'resolve source commit'
if ($packagedCommit -notmatch '^[a-f0-9]{40}$' -or
    $packagedCommit -ne [string]$buildManifest.source.commit) {
    throw 'Packaged source commit differs from the tested build manifest.'
}
if ($Mode -eq 'Final' -and $buildManifest.source.workingTreeClean -ne $true) {
    throw 'Final release requires a clean tested source commit.'
}
& git -C $repo bundle create (Join-Path $stage 'handover/source-commit.bundle') HEAD
Assert-Exit 'preserve source commit locally'
Assert-File (Join-Path $stage 'handover/source-commit.bundle')
if ($Mode -eq 'Final') {
    Invoke-TarZip (Join-Path $stage 'handover/windows-compiler-tools.zip') $dependencyRoot @('tool-archives')
} else {
    Invoke-TarZip (Join-Path $stage 'handover/windows-compiler-tools.zip') 'C:\RowadBuildTools' @(
        'temurin-21.0.12.1','node-v24.19.0'
    )
}
Invoke-TarZip (Join-Path $stage 'handover/offline-maven-cache.zip') (Split-Path $mavenCache -Parent) @((Split-Path $mavenCache -Leaf))
Invoke-TarZip (Join-Path $stage 'handover/offline-npm-cache.zip') (Split-Path $npmCache -Parent) @((Split-Path $npmCache -Leaf) + '/_cacache')
if ($Mode -eq 'Final') {
    # Catalog-selected archives, notices, corresponding source and vendor evidence.
    # Do not import raw acquisition quarantine or unrelated build-host files.
    $dependencyList = Join-Path $stage 'handover/dependency-inputs.list'
    [IO.File]::WriteAllLines($dependencyList, [string[]]@($dependencyCatalog.files | ForEach-Object { [string]$_.relative }), [Text.UTF8Encoding]::new($false))
    & tar.exe -a -c -f (Join-Path $stage 'handover/verified-dependency-inputs.zip') -C $dependencyRoot -T $dependencyList
    Assert-Exit 'archive verified dependency inputs and license evidence'
}

$appTag = "rowad/app:$ReleaseId"
$webTag = "rowad/web:$ReleaseId"
$maintenanceTag = "rowad/maintenance:$ReleaseId"
& docker build --platform linux/amd64 -f (Join-Path $buildOut 'deployment/app.Dockerfile') -t $appTag $buildOut
Assert-Exit 'build app image'
& docker build --platform linux/amd64 -f (Join-Path $buildOut 'deployment/web.Dockerfile') -t $webTag $buildOut
Assert-Exit 'build web image'
& docker build --platform linux/amd64 -f (Join-Path $buildOut 'deployment/maintenance.Dockerfile') -t $maintenanceTag $buildOut
Assert-Exit 'build maintenance image'
$images = @(
    Get-ImageRecord $appTag 'app' $stage
    Get-ImageRecord $webTag 'web' $stage
    Get-ImageRecord $postgresImage 'db' $stage
    Get-ImageRecord $maintenanceTag 'maintenance' $stage
)

$testGate = $null
if ($Mode -eq 'Final') {
    $buildManifest.source.releaseRef = $ReleaseRef
    $candidateInput = Join-Path $stage 'candidate-tests-input.json'
    @{ source = $buildManifest.source; images = $images } | ConvertTo-Json -Depth 12 |
        Set-Content -LiteralPath $candidateInput -Encoding utf8
    # Run on the exact clean source, after exports exist. No image rebuild follows
    # qualification. A nonzero or interrupted run never creates a final package.
    & (Join-Path $PSHOME 'pwsh.exe') -NoProfile -NonInteractive -File (Join-Path $PSScriptRoot 'Invoke-CompleteReleaseTests.ps1') `
        -ReleaseRef $ReleaseRef -OutputDirectory (Join-Path $stage 'evidence/complete-test-gate') -CandidateManifestPath $candidateInput
    Assert-Exit 'complete release branch/tag test gate'
    $testGatePath = Join-Path $stage 'evidence/complete-test-gate/qualification.json'
    $testGate = @{ schemaVersion = 1; path = 'evidence/complete-test-gate/qualification.json'; sha256 = Get-Hash $testGatePath }
}

$artifactFiles = @(Get-ChildItem -LiteralPath $stage -File -Recurse | Sort-Object FullName)
$artifacts = @($artifactFiles | ForEach-Object {
    [ordered]@{ path = Get-Relative $stage $_.FullName; bytes = $_.Length; sha256 = Get-Hash $_.FullName }
})
$inventory = @($required | ForEach-Object { 'inventory/' + $_ }) + @(
    'runtime/manifest.json','runtime/backend/rowad-backend.jar',
    'runtime/backend/rowad-renderer.jar','runtime/web/index.html',
    'handover/source-and-lockfiles.zip','handover/source-commit.bundle',
    'handover/windows-compiler-tools.zip',
    'handover/offline-maven-cache.zip','handover/offline-npm-cache.zip',
    'images/app.tar','images/web.tar','images/db.tar','images/maintenance.tar'
)
$inventory += @($migrations | ForEach-Object { 'inventory/' + (Get-Relative $repo $_.FullName) })
if ($Mode -eq 'Final') { $inventory += @('handover/verified-dependency-inputs.zip','handover/dependency-inputs.list',
    'candidate-tests-input.json','evidence/complete-test-gate/qualification.json') }
$manifest = [ordered]@{
    manifestVersion = 2
    releaseId = $ReleaseId
    status = if ($Mode -eq 'Final') { 'FINAL_PENDING_APPROVAL' } else { 'DEVELOPMENT_ONLY_NOT_APPROVED' }
    targetPlatform = 'linux/amd64'
    createdAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    source = $buildManifest.source
    testGate = $testGate
    operatorHandover = [ordered]@{
        installGuide = 'inventory/docs/install-ar.txt'
        startupGuide = 'inventory/docs/startup-ar.txt'
        sourceCommitBundle = 'handover/source-commit.bundle'
        previousKnownGoodReleaseId = $null
        previousKnownGoodManifestSha256 = $null
        hostOperator = $null
        secondOperatorDisposableInstallVerified = $false
        observedRebootDowntimeSeconds = $null
    }
    buildManifestSha256 = Get-Hash (Join-Path $stage 'runtime/manifest.json')
    images = $images
    requiredInventory = @($inventory | Sort-Object -Unique)
    missingFinal = @($missingFinal)
    businessDataIncluded = $false
    productionSecretsIncluded = $false
    dataBackup = $false
    artifacts = $artifacts
}
$manifestPath = Join-Path $stage 'manifest.json'
[IO.File]::WriteAllText($manifestPath, ($manifest | ConvertTo-Json -Depth 30))
$null = Assert-Manifest $stage
Move-Item -LiteralPath $stage -Destination $target
Write-Output "PACKAGED $($manifest.status): $target"
Write-Output "Manifest: $(Join-Path $target 'manifest.json')"
