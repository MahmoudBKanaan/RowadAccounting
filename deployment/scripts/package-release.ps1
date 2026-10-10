[CmdletBinding()]
param(
    [ValidatePattern('^[A-Za-z0-9][A-Za-z0-9._-]{2,63}$')]
    [string] $ReleaseId = ('dev-' + (Get-Date -Format 'yyyyMMdd-HHmmss')),
    [ValidateSet('Development', 'Final', 'Preparation')]
    [string] $Mode = 'Development',
    [switch] $UseExistingBuild,
    [switch] $VerifyOnly,
    [string] $BundlePath,
    [string] $ValidationDockerContext,
    [string] $PreserveMaintenanceFromBundle
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Packaging-Contract.ps1')
. (Join-Path $PSScriptRoot 'Offline-Images.ps1')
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
        $manifest.status -notin @('DEVELOPMENT_ONLY_NOT_APPROVED', 'FINAL_PENDING_APPROVAL', 'PREPARATION_ONLY_NOT_INSTALLABLE')) {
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
    $actual = @(Get-ChildItem -LiteralPath $path -File -Recurse -Force | ForEach-Object {
        Get-Relative $path $_.FullName
    } | Where-Object { $_ -ne 'manifest.json' })
    if ($actual.Count -ne $seen.Count -or @($actual | Where-Object { -not $seen.Contains($_) }).Count -ne 0) {
        throw 'Bundle contains unmanifested or missing files.'
    }
    if ($manifest.status -eq 'FINAL_PENDING_APPROVAL' -and @($manifest.missingFinal).Count -ne 0) {
        throw 'Final manifest still has missing requirements.'
    }
    if ($manifest.ContainsKey('packaging')) {
        if ($manifest.packaging.contractVersion -ne 1 -or
            $manifest.packaging.entryPoint -ne 'deployment/scripts/package-release.ps1' -or
            $manifest.packaging.sourceSnapshotSha256 -ne $manifest.source.snapshotSha256) {
            throw 'Release does not declare the canonical tested-source packaging contract.'
        }
        Assert-RowadPackagingSource $manifest.source $manifest.source
        $declared=@($manifest.packaging.recipes)
        if ($declared.Count -ne 3) { throw 'Canonical image recipe inventory is incomplete.' }
        foreach ($recipe in Get-RowadPackagingRecipes) {
            if (@($declared | Where-Object { $_.service -eq $recipe.service -and
                $_.source -eq $recipe.source -and $_.staged -eq $recipe.staged }).Count -ne 1) {
                throw 'Release declares a competing image recipe.'
            }
        }
        $sourceFiles=@{}; foreach ($file in $manifest.source.files) { $sourceFiles[[string]$file.path]=$file }
        foreach ($file in $manifest.artifacts) {
            if ($file.path.StartsWith('inventory/')) {
                $sourcePath=$file.path.Substring(10)
                if ($sourceFiles.ContainsKey($sourcePath)) {
                    if ($file.sha256 -ne $sourceFiles[$sourcePath].sha256) { throw "Inventory differs from tested source: $sourcePath" }
                } elseif (-not $sourcePath.StartsWith('tests/e2e/node_modules/')) {
                    throw "Inventory is not bound to tested source: $sourcePath"
                }
            }
        }
        $context=Join-Path $path 'runtime'
        $build=Get-Content -LiteralPath (Join-Path $context 'manifest.json') -Raw | ConvertFrom-Json -AsHashtable
        if ((Get-Hash (Join-Path $context 'manifest.json')) -ne $manifest.buildManifestSha256 -or
            $build.source.snapshotSha256 -ne $manifest.source.snapshotSha256) {
            throw 'Runtime context does not match the tested release build.'
        }
        Assert-RowadBuildArtifacts $context $build
        Assert-RowadBuildRecipes $context $manifest.source
        Assert-RowadSourceArchive (Join-Path $path 'handover/source-and-lockfiles.zip') $manifest.source
        foreach ($service in @('app','web')) {
            $record="images/$service-verification.json"
            if (-not $seen.Contains($record) -or $record -notin $manifest.packaging.runtimeVerification) {
                throw "Missing packaged $service runtime verification."
            }
            $verification=Get-Content -LiteralPath (Join-Path $path $record) -Raw | ConvertFrom-Json -AsHashtable
            $image=@($manifest.images | Where-Object service -eq $service)
            if ($image.Count -ne 1 -or $verification.service -ne $service -or $verification.status -ne 'PASS' -or
                $verification.network -ne 'none' -or $verification.imageId -ne $image[0].imageId -or
                $verification.sourceSnapshotSha256 -ne $manifest.source.snapshotSha256 -or
                $verification.buildManifestSha256 -ne $manifest.buildManifestSha256) {
                throw "Packaged $service runtime verification belongs to a different build/image."
            }
            if ($service -eq 'app' -and ($verification.pdfRendered -ne $true -or
                $verification.browserSha256 -notmatch '^[a-f0-9]{64}$' -or
                $verification.backendSha256 -ne (Get-Hash (Join-Path $context 'backend/rowad-backend.jar')) -or
                $verification.rendererSha256 -ne (Get-Hash (Join-Path $context 'backend/rowad-renderer.jar')))) {
                throw 'Packaged app is missing its bound offline browser/PDF proof.'
            }
            if ($service -eq 'web' -and ($verification.verifiedAssetCount -ne
                @($build.artifacts | Where-Object { $_.path.StartsWith('web/') }).Count -or
                $verification.proxySha256 -ne (Get-Hash (Join-Path $context 'deployment/production.conf')))) {
                throw 'Packaged web proof does not cover its tested assets/proxy.'
            }
        }
    } elseif ($manifest.status -eq 'FINAL_PENDING_APPROVAL') {
        throw 'Final package requires the canonical tested-source packaging contract. Rebuild the release.'
    }
    if ($manifest.ContainsKey('offlineImages')) {
        Assert-RowadOfflineProof $manifest $path (Join-Path $path 'inventory/deployment/compose.yaml')
    } elseif ($manifest.status -eq 'FINAL_PENDING_APPROVAL') {
        throw 'Final release requires offline image import verification.'
    }
    if ($manifest.ContainsKey('releaseDirectory')) {
        . (Join-Path $PSScriptRoot 'Release-Directory.ps1')
        Assert-RowadReleaseDirectory $manifest $path
    } elseif ($manifest.status -in @('FINAL_PENDING_APPROVAL','PREPARATION_ONLY_NOT_INSTALLABLE')) {
        throw 'Release requires the manifest-bound directory contract.'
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
    $data=@(Invoke-RowadPackagingCommand $docker @('image','inspect',$reference) | ConvertFrom-Json -AsHashtable)
    if ($data.Count -ne 1 -or $data[0].Os -ne 'linux' -or $data[0].Architecture -ne 'amd64') {
        throw "$service image is not a single linux/amd64 image."
    }
    $archive=Join-Path $stage "images/$service.tar"
    $saveReference=if ($service -eq 'db') { 'postgres:17.11-bookworm' } else { $reference }
    if ($service -eq 'db') {
        $null=Invoke-RowadPackagingCommand $docker @('image','tag',$reference,$saveReference)
    }
    # Save the full importable root, including its index when present. Platform
    # filtering would change the digest resolved by Compose on a fresh engine.
    $null=Invoke-RowadPackagingCommand $docker @('image','save','--output',$archive,$saveReference) 600
    $requiredDigest=if ($service -eq 'db') { ($postgresImage -split '@')[1] } else { '' }
    $identity=Get-RowadOfflineArchive $archive $saveReference $requiredDigest
    $repository=if ($service -eq 'db') { 'postgres' } else { "rowad/$service" }
    $pinnedReference="$repository@$($identity.referenceDigest)"
    $pinned=@(Invoke-RowadPackagingCommand $docker @('image','inspect',$pinnedReference) | ConvertFrom-Json -AsHashtable)
    if ($pinned.Count -ne 1 -or $pinned[0].Id -cne $data[0].Id) { throw 'Exported digest does not resolve to the built image.' }
    $identity.service=$service; $identity.sourceReference=$reference; $identity.exportReference=$saveReference
    $identity.pinnedReference=$pinnedReference; $identity.imageId=[string]$data[0].Id
    $identity.archive="images/$service.tar"
    return $identity
}

if ($VerifyOnly) {
    if ([string]::IsNullOrWhiteSpace($BundlePath)) { throw 'VerifyOnly requires BundlePath.' }
    $verified = Assert-Manifest $BundlePath
    Write-Output "VERIFIED $($verified.releaseId) $($verified.status)"
    exit 0
}
if ($BundlePath) { throw 'BundlePath is only valid with VerifyOnly.' }
if ($Mode -eq 'Preparation') {
    if ($UseExistingBuild -or $ValidationDockerContext) { throw 'Preparation never reuses build output or a Docker image cache.' }
    . (Join-Path $PSScriptRoot 'Release-Directory.ps1')
    $target=Join-Path $releaseRoot $ReleaseId
    $stage=Join-Path $releaseRoot ('.package-staging-'+$ReleaseId+'-'+[guid]::NewGuid().ToString('N').Substring(0,8))
    Assert-Under $target $releaseRoot
    Assert-Under $stage $releaseRoot
    [void](Get-RowadPackagingPath $repo ('release/'+$ReleaseId))
    if (Test-Path -LiteralPath $target) { throw 'Release ID already exists.' }
    $prepared=New-RowadReleasePreparation $repo $stage $ReleaseId
    $null=Assert-Manifest $stage
    Assert-RowadPackagingSource $prepared.source (Get-RowadPackagingSource $repo)
    # Atomic same-volume publication refuses an existing destination, even if
    # another process created it after the initial release-ID check.
    [IO.Directory]::Move($stage,$target)
    Write-Output "PACKAGED PREPARATION_ONLY_NOT_INSTALLABLE: $target"
    Write-Output "Manifest SHA-256: $(Get-Hash (Join-Path $target 'manifest.json'))"
    exit 0
}
if (-not $ValidationDockerContext) { throw 'Packaging requires ValidationDockerContext for a separate empty Linux/amd64 engine.' }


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
Assert-RowadPackagingSource $buildManifest.source (Get-RowadPackagingSource $repo)
Assert-RowadBuildArtifacts $buildOut $buildManifest
Assert-RowadBuildRecipes $buildOut $buildManifest.source
$null = Assert-RowadRuntimeAssets $repo (Join-Path $buildOut 'backend/rowad-backend.jar') `
    (Join-Path $buildOut 'backend/rowad-renderer.jar') (Join-Path $buildOut 'web')
$null = Invoke-RowadPackagingCommand (Join-Path $PSHOME 'pwsh.exe') @('-NoProfile','-File',
    (Join-Path $PSScriptRoot 'verify-container-hardening.ps1')) 60

$required = @(
    'deployment/compose.yaml',
    'backend/Dockerfile', 'deployment/web.Dockerfile',
    'deployment/build-context.dockerignore', 'deployment/scripts/Packaging-Contract.ps1',
    'docs/packaging.md', 'docs/offline-images.md', 'deployment/scripts/Offline-Images.ps1',
    'deployment/scripts/verify-offline-images.ps1',
    'deployment/nginx/production.conf', 'deployment/maintenance.Dockerfile',
    'deployment/maintenance-entrypoint.sh',
    'deployment/templates/production.env.example',
    'deployment/templates/setup.config.example.json',
    'deployment/templates/backup-repository.config.example.json',
    'deployment/templates/update-run.example.json',
    'deployment/templates/upload-policy.example.properties',
    'deployment/templates/approved-logos.example.txt',
    'deployment/scripts/Initialize-ProductionHostFiles.ps1',
    'deployment/scripts/Production-Configuration.ps1',
    'deployment/templates/runtime.env.example', 'docs/production-configuration.md',
    'deployment/scripts/Container-Hardening.ps1', 'deployment/scripts/verify-container-hardening.ps1',
    'docs/container-hardening.md',
    'deployment/scripts/Production-ComposeValidation.ps1', 'deployment/scripts/validate-production-compose.ps1',
    'docs/production-compose-validation.md',
    'deployment/scripts/Initialize-BackupRepository.ps1',
    'deployment/scripts/setup.ps1',
    'deployment/scripts/Backup-DumpStage.ps1',
    'deployment/scripts/Backup-ResticStage.ps1',
    'deployment/scripts/Backup-LeaseSafety.ps1',
    'deployment/scripts/Build-RecoveryManifest.ps1',
    'deployment/scripts/Restore-Stage.ps1',
    'deployment/scripts/Restore-Host.ps1',
    'deployment/scripts/Restore-NumberSequences.ps1',
    'deployment/scripts/restore-drill.ps1',
    'tests/e2e/playwright.config.mjs',
    'tests/e2e/restore-drill.spec.ts',
    'tests/e2e/package.json',
    'tests/e2e/package-lock.json',
    'tests/evidence/restore-drill/seed-disposable-accounts.sql',
    'tests/evidence/restore-drill/verified-restore.example.json',
    'tests/evidence/restore-drill/restore-drill.config.example.json',
    'tests/evidence/restore-drill/README.md',
    'deployment/scripts/restore-transient-metadata.sql',
    'deployment/scripts/Update-Preflight.ps1',
    'deployment/scripts/update.ps1',
    'deployment/scripts/SameSchema-UpdatePolicy.ps1',
    'deployment/scripts/Update-SameSchemaImages.ps1',
    'deployment/scripts/Backup-Preflight.ps1',
    'deployment/scripts/retention.ps1',
    'deployment/scripts/scheduled-backup.ps1',
    'deployment/scripts/scheduled-restore-drill.ps1',
    'deployment/scripts/Register-BackupSchedule.ps1',
    'deployment/scripts/Measure-BackupDisk.ps1',
    'deployment/scripts/Backup-SnapshotHealth.ps1',
    'deployment/scripts/Verify-BackupSnapshot.ps1',
    'deployment/scripts/Process-BackupCommand.ps1',
    'deployment/scripts/Backup-CommandContract.ps1',
    'deployment/scripts/common.ps1',
    'deployment/scripts/New-ProductionTls.ps1',
    'deployment/scripts/Set-ProductionFirewall.ps1',
    'deployment/scripts/Invoke-MaintenanceTool.ps1',
    'deployment/scripts/Invoke-LocalMaintenanceControl.ps1',
    'docs/KNOWLEDGE_BASE.md', 'docs/network-plan.txt',
    'docs/client-trust-ar.txt', 'docs/install-ar.txt', 'docs/startup-ar.txt',
    'docs/update-ar.txt',
    'docs/backup-repository-ar.txt',
    'docs/recovery-ar.txt',
    'docs/operator-ownership.txt',
    'docs/operator-operations-status.md', 'docs/release-gate.txt',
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
# Retain every versioned template/font/report asset, not a hand-picked subset.
$required += @(Get-ChildItem -LiteralPath (Join-Path $repo 'backend/src/main/resources/documents') -File -Recurse |
    ForEach-Object { Get-Relative $repo $_.FullName })
$required += @(Get-ChildItem -LiteralPath (Join-Path $repo 'frontend/public/assets') -File -Recurse |
    ForEach-Object { Get-Relative $repo $_.FullName })
. (Join-Path $PSScriptRoot 'Release-Directory.ps1')
Assert-RowadReleaseSourceSafety $repo $buildManifest.source
$required += @(Get-RowadReleaseDirectoryInventory $buildManifest.source)
$finalFiles = @('deployment/scripts/start.ps1','deployment/scripts/backup.ps1',
    'deployment/scripts/restore.ps1','docs/operator-backup-restore-ar.txt',
    'docs/evidence/19.01-package-verification.txt')
$sounds = @(Get-ChildItem -LiteralPath (Join-Path $repo 'frontend/public/assets/sounds') -File |
    Where-Object Extension -in '.mp3','.wav','.ogg')
$requiredSoundNames = @('task-new.wav', 'task-completed.wav', 'task-failed.wav')
if ($Mode -eq 'Final') {
    $required += $finalFiles
    $required += @($sounds | ForEach-Object { Get-Relative $repo $_.FullName })
}
$required = @($required | Sort-Object -Unique)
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
    $backupCommands = @($backupAst.FindAll({ param($node) $node -is [Management.Automation.Language.CommandAst] }, $true) | ForEach-Object { $_.GetCommandName() })
    $backupImplemented = @($backupErrors).Count -eq 0 -and
        @($backupAst.ParamBlock.Parameters | Where-Object { $_.Name.VariablePath.UserPath -ceq 'SnapshotOnce' }).Count -eq 1 -and
        'Invoke-RowadBackupDumpStage' -in $backupCommands -and 'Invoke-RowadResticStage' -in $backupCommands -and
        'Invoke-RowadSnapshotHealth' -in $backupCommands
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
foreach ($path in @($jdkRoot,$nodeRoot,$mavenCache,$npmCache)) { Assert-Directory $path }

New-Item -ItemType Directory -Path $stage | Out-Null
Set-Content -LiteralPath (Join-Path $stage '.rowad-generated') -NoNewline -Value $marker
foreach ($directory in @('runtime','inventory','images','handover')) {
    New-Item -ItemType Directory -Path (Join-Path $stage $directory) | Out-Null
}
Get-ChildItem -LiteralPath $buildOut -Force | Copy-Item -Destination (Join-Path $stage 'runtime') -Recurse -Force
$context = Join-Path $stage 'runtime'
# Docker builds from this private verified copy, never the mutable release/out.
Assert-RowadBuildArtifacts $context $buildManifest
Assert-RowadBuildRecipes $context $buildManifest.source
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

Assert-RowadPackagingSource $buildManifest.source (Get-RowadPackagingSource $repo)
foreach ($file in $buildManifest.source.files) { Assert-DistributablePath ([string]$file.path) }
New-RowadSourceArchive (Join-Path $stage 'handover/source-and-lockfiles.zip') $repo $buildManifest.source
$sourceArchivePaths = @(& tar.exe -tf (Join-Path $stage 'handover/source-and-lockfiles.zip'))
Assert-Exit 'inspect source handover archive'
foreach ($entry in $sourceArchivePaths) { Assert-DistributablePath ([string]$entry).Replace('\','/') }
$packagedCommit = (& git -C $repo rev-parse HEAD | Out-String).Trim()
Assert-Exit 'resolve source commit'
if ($packagedCommit -notmatch '^[a-f0-9]{40}$' -or
    $packagedCommit -ne [string]$buildManifest.source.commit) {
    throw 'Packaged source commit differs from the tested build manifest.'
}
if ($Mode -eq 'Final' -and ($buildManifest.source.workingTreeClean -ne $true -or
        (Get-RowadPackagingSource $repo).workingTreeClean -ne $true)) {
    throw 'Final release requires a clean tested source commit.'
}
& git -C $repo bundle create (Join-Path $stage 'handover/source-commit.bundle') HEAD
Assert-Exit 'preserve source commit locally'
Assert-File (Join-Path $stage 'handover/source-commit.bundle')
Invoke-TarZip (Join-Path $stage 'handover/windows-compiler-tools.zip') 'C:\RowadBuildTools' @(
    'temurin-21.0.12.1','node-v24.19.0'
)
Invoke-TarZip (Join-Path $stage 'handover/offline-maven-cache.zip') 'C:\RowadBuildCache\packages' @('maven-repository')
Invoke-TarZip (Join-Path $stage 'handover/offline-npm-cache.zip') 'C:\RowadBuildCache\packages' @('npm-cache/_cacache')

$docker=Find-RowadOfflineDocker
$builderInfo=Invoke-RowadPackagingCommand $docker @('info','--format','{{json .}}') | ConvertFrom-Json -AsHashtable
$validationInfo=Invoke-RowadOfflineDocker $docker $ValidationDockerContext @('info','--format','{{json .}}') | ConvertFrom-Json -AsHashtable
if ($builderInfo.ID -eq $validationInfo.ID) { throw 'Validation context aliases the builder engine. Supply a separate empty engine.' }
# Explicitly retrieve the immutable database source; a developer tag is never a build input.
$null=Invoke-RowadPackagingCommand $docker @('image','pull','--platform','linux/amd64',$postgresImage) 600
$appTag = "rowad/app:$ReleaseId"
$webTag = "rowad/web:$ReleaseId"
$maintenanceTag = "rowad/maintenance:$ReleaseId"
$tags=@{app=$appTag;web=$webTag;maintenance=$maintenanceTag}
$contextHash=Get-Hash (Join-Path $context 'manifest.json')
$preservedMaintenance = $null
if ($PreserveMaintenanceFromBundle) {
    . (Join-Path $PSScriptRoot 'Update-Preflight.ps1')
    $preservedBundle = Get-RowadVerifiedUpdateBundle $PreserveMaintenanceFromBundle
    foreach ($inputPath in @('deployment/maintenance.Dockerfile','deployment/maintenance-entrypoint.sh','maintenance/restic')) {
        $before = Join-Path $preservedBundle.Root ('runtime/' + $inputPath)
        $after = Join-Path $context $inputPath
        if ((Get-Hash $before) -cne (Get-Hash $after)) { throw 'Preserved maintenance image inputs differ from this build.' }
    }
    $preservedMaintenance = @($preservedBundle.Manifest.images | Where-Object service -eq 'maintenance')[0]
    $identity = (Invoke-RowadPackagingCommand $docker @('image','inspect',$preservedMaintenance.pinnedReference,'--format','{{.Id}}')).Trim()
    if ($identity -cne $preservedMaintenance.imageId) { throw 'Verified prior maintenance image is not loaded.' }
    $null = Invoke-RowadPackagingCommand $docker @('image','tag',$identity,$maintenanceTag)
}
foreach ($recipe in Get-RowadPackagingRecipes) {
    if ($recipe.service -eq 'maintenance' -and $preservedMaintenance) { continue }
    & $docker build --pull --platform linux/amd64 -f (Join-Path $context $recipe.staged) `
        --label "com.rowad.source.snapshot=$($buildManifest.source.snapshotSha256)" `
        --label "com.rowad.build.manifest.sha256=$contextHash" -t $tags[$recipe.service] $context
    Assert-Exit "build $($recipe.service) image"
}
Assert-RowadBuildArtifacts $context $buildManifest
$appIdentity=(Invoke-RowadPackagingCommand $docker @('image','inspect',$appTag,'--format','{{.Id}}')).Trim()
$webIdentity=(Invoke-RowadPackagingCommand $docker @('image','inspect',$webTag,'--format','{{.Id}}')).Trim()
$images = @(
    Get-ImageRecord $appTag 'app' $stage
    Get-ImageRecord $webTag 'web' $stage
    Get-ImageRecord $postgresImage 'db' $stage
    Get-ImageRecord $maintenanceTag 'maintenance' $stage
)
$initializer=Get-RowadInitializerRecord $images (Join-Path $stage 'inventory/deployment/compose.yaml')
$importProof=Test-RowadOfflineImport $docker $ValidationDockerContext $stage $images $initializer $builderInfo.ID
# Browser/PDF and asset checks execute against the freshly LOADED archives.
$runtimeVerification=@(Test-RowadPackagedImages $docker $context $buildManifest $appIdentity $webIdentity -DockerContext $ValidationDockerContext)
$importProof.sourceSnapshotSha256=$buildManifest.source.snapshotSha256
$importProof.buildManifestSha256=$contextHash
$importProof | ConvertTo-Json -Depth 16 | Set-Content -LiteralPath (Join-Path $stage 'images/import-verification.json') -Encoding utf8
foreach ($verification in $runtimeVerification) {
    if ($verification.imageId -ne @($images | Where-Object service -eq $verification.service)[0].imageId) {
        throw 'An image changed between runtime verification and export. No release was published.'
    }
    $verification.sourceSnapshotSha256 = $buildManifest.source.snapshotSha256
    $verification.buildManifestSha256 = $contextHash
    $verification | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $stage "images/$($verification.service)-verification.json") -Encoding utf8
}
Assert-RowadPackagingSource $buildManifest.source (Get-RowadPackagingSource $repo)

Write-RowadReleaseChecksums $stage
$artifactFiles = @(Get-ChildItem -LiteralPath $stage -File -Recurse -Force | Sort-Object FullName)
$artifacts = @($artifactFiles | ForEach-Object {
    [ordered]@{ path = Get-Relative $stage $_.FullName; bytes = $_.Length; sha256 = Get-Hash $_.FullName }
})
$inventory = @($required | ForEach-Object { 'inventory/' + $_ }) + @(
    'runtime/manifest.json','runtime/backend/rowad-backend.jar',
    'runtime/backend/rowad-renderer.jar','runtime/web/index.html',
    'runtime/.dockerignore','checksums.sha256','images/app-verification.json','images/web-verification.json','images/import-verification.json',
    'handover/source-and-lockfiles.zip','handover/source-commit.bundle',
    'handover/windows-compiler-tools.zip',
    'handover/offline-maven-cache.zip','handover/offline-npm-cache.zip',
    'images/app.tar','images/web.tar','images/db.tar','images/maintenance.tar'
)
$inventory += @($migrations | ForEach-Object { 'inventory/' + (Get-Relative $repo $_.FullName) })
$manifest = [ordered]@{
    manifestVersion = 2
    releaseId = $ReleaseId
    status = if ($Mode -eq 'Final') { 'FINAL_PENDING_APPROVAL' } else { 'DEVELOPMENT_ONLY_NOT_APPROVED' }
    targetPlatform = 'linux/amd64'
    createdAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    source = $buildManifest.source
    releaseDirectory = New-RowadReleaseDirectoryContract $buildManifest.source $true
    packaging = [ordered]@{contractVersion=1;entryPoint='deployment/scripts/package-release.ps1'
        sourceSnapshotSha256=$buildManifest.source.snapshotSha256;recipes=@(Get-RowadPackagingRecipes)
        runtimeVerification=@('images/app-verification.json','images/web-verification.json')}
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
    offlineImages = @{contractVersion=1;verification='images/import-verification.json';initializer=$initializer}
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
Assert-RowadPackagingSource $buildManifest.source (Get-RowadPackagingSource $repo)
[IO.Directory]::Move($stage,$target)
Write-Output "PACKAGED $($manifest.status): $target"
Write-Output "Manifest: $(Join-Path $target 'manifest.json')"
