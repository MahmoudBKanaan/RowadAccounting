[CmdletBinding()]
param(
    [switch] $InjectTestFailure
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Packaging-Contract.ps1')
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$releaseRoot = Join-Path $repo 'release'
$output = Join-Path $releaseRoot 'out'
$runId = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
$staging = Join-Path $releaseRoot ".build-staging-$runId"
$previous = Join-Path $releaseRoot ".build-previous-$runId"
$buildEvidence = Join-Path $repo "tests/evidence/build-$runId"
$jdk = 'C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1'
$node = 'C:\RowadBuildTools\node-v24.19.0\node-v24.19.0-win-x64'
$npm = Join-Path $node 'npm.cmd'
$mavenRepo = 'C:\RowadBuildCache\packages\maven-repository'
$resticLinux = 'C:\RowadBuildCache\packages\restic-0.19.1-linux-amd64\restic'
$resticWindows = 'C:\RowadBuildCache\packages\restic-0.19.1-windows-amd64\restic_0.19.1_windows_amd64.exe'
$postgresWindowsBin = 'C:\RowadBuildTools\postgresql-17.11\pgsql\bin'
# Current versioned baseline includes the approved September catalogue,
# order-linked task and complaint-lifecycle amendments.
$expectedKbHash = 'e52c5c7189c86767837c7ddb2e34954c0d93a671b085f6ea4996603da9d95398'
$markerText = 'ROWAD_GENERATED_BUILD_OUTPUT_V1'
$failed = $false
$failureReason = ''
$transcriptStarted = $false

function Get-Sha256([string] $path) {
    return (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Assert-Success([string] $step) {
    if ($LASTEXITCODE -ne 0) { throw "$step failed with exit code $LASTEXITCODE" }
}

function Assert-GeneratedDirectory([string] $path) {
    $releasePath = [IO.Path]::GetFullPath($releaseRoot).TrimEnd('\') + '\'
    $fullPath = [IO.Path]::GetFullPath($path)
    if (-not $fullPath.StartsWith($releasePath, [StringComparison]::OrdinalIgnoreCase) -or
        $fullPath -eq [IO.Path]::GetFullPath($releaseRoot)) {
        throw 'Refusing a build output path outside the release subdirectory.'
    }
    if ((Get-Item -LiteralPath $path).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'Refusing a linked build output directory.'
    }
    $marker = Join-Path $path '.rowad-generated'
    if (-not (Test-Path -LiteralPath $marker) -or
        (Get-Content -LiteralPath $marker -Raw).Trim() -ne $markerText) {
        throw 'Refusing to replace an unmarked build output directory.'
    }
}

function Get-RelativePath([string] $base, [string] $path) {
    return [IO.Path]::GetRelativePath($base, $path).Replace('\', '/')
}

function Get-ResolvedNpmPackages([string] $lockPath) {
    $lock = Get-Content -LiteralPath $lockPath -Raw | ConvertFrom-Json -AsHashtable
    return @($lock.packages.Keys | Where-Object { $_ -ne '' } | Sort-Object | ForEach-Object {
        $package = $lock.packages[$_]
        [ordered]@{ path = $_; version = $package.version; integrity = $package.integrity }
    })
}

New-Item -ItemType Directory -Path $buildEvidence -Force | Out-Null
try {
    Start-Transcript -Path (Join-Path $buildEvidence 'build.log') | Out-Null
    $transcriptStarted = $true
    foreach ($tool in @((Join-Path $jdk 'bin/java.exe'), (Join-Path $node 'node.exe'),
                      $npm, (Join-Path $repo 'backend/mvnw.cmd'), $resticLinux,
                      $resticWindows, (Join-Path $postgresWindowsBin 'pg_dump.exe'),
                      (Join-Path $postgresWindowsBin 'pg_restore.exe'))) {
        if (-not (Test-Path -LiteralPath $tool)) { throw "Missing pinned build tool: $tool" }
    }
    if ((Get-Sha256 $resticLinux) -ne '20d4142678d0d95ec11a4759def1b73fd9190abc9ca19e4b62d067c0b387e639' -or
        (Get-Sha256 $resticWindows) -ne 'b0dd1fd21eea5d8fe1325f55f7118213c21f36de8a261e04c0624a5ab9fd7830') {
        throw 'Cached restic binary checksum differs from the approved 0.19.1 release.'
    }
    $env:JAVA_HOME = $jdk
    $env:Path = "$(Join-Path $jdk 'bin');$node;" + $env:Path
    $kbHash = Get-Sha256 (Join-Path $repo 'docs/KNOWLEDGE_BASE.md')
    if ($kbHash -ne $expectedKbHash) { throw 'Frozen KB checksum differs from the approved baseline.' }
    if (-not (Test-Path -LiteralPath (Join-Path $repo 'frontend/package-lock.json')) -or
        -not (Test-Path -LiteralPath (Join-Path $repo 'tests/e2e/package-lock.json'))) {
        throw 'One or more required npm lockfiles are missing.'
    }
    # Bind the tests, compiler inputs, recipes and all handover files to one
    # byte-for-byte source state, including non-ignored uncommitted inputs.
    $testedSource = Get-RowadPackagingSource $repo

    $previousTests = @(Get-ChildItem -LiteralPath (Join-Path $repo 'tests/evidence') -Directory |
        Where-Object Name -match '^\d{8}-\d{6}-')
    $testArguments = @('-NoProfile', '-File', (Join-Path $repo 'deployment/scripts/test.ps1'),
        '-FreshDatabase')
    if ($InjectTestFailure) { $testArguments += '-InjectFrontendFailure' }
    & (Join-Path $PSHOME 'pwsh.exe') @testArguments
    Assert-Success 'offline backend/frontend/browser test runner'
    $newTests = @(Get-ChildItem -LiteralPath (Join-Path $repo 'tests/evidence') -Directory |
        Where-Object { $_.Name -match '^\d{8}-\d{6}-' -and $_.Name -notin $previousTests.Name })
    if ($newTests.Count -ne 1) { throw 'Could not identify the exact passing test evidence directory.' }
    $testEvidence = $newTests[0].FullName
    if ((Get-Content -LiteralPath (Join-Path $testEvidence 'summary.txt') -Raw) -notmatch '^Status: PASSED') {
        throw 'Test runner did not produce a passing summary.'
    }
    Assert-RowadPackagingSource $testedSource (Get-RowadPackagingSource $repo)

    # test.ps1 already runs clean test followed by an offline package. Running
    # package a second time would shade the previous helper into itself.
    $jar = Join-Path $repo 'backend/target/rowad-backend-0.0.1-SNAPSHOT.jar'
    $rendererJar = Join-Path $repo 'backend/target/rowad-backend-0.0.1-SNAPSHOT-renderer.jar'
    $web = Join-Path $repo 'frontend/dist'
    if (-not (Test-Path -LiteralPath $jar) -or
        -not (Test-Path -LiteralPath $rendererJar) -or
        -not (Test-Path -LiteralPath (Join-Path $web 'index.html'))) {
        throw 'Expected backend, local renderer helper or frontend bundle is missing.'
    }
    $runtimeCheck = Assert-RowadRuntimeAssets $repo $jar $rendererJar $web

    $rendererArchive = [IO.Compression.ZipFile]::OpenRead($rendererJar)
    try {
        $rendererEntries = @($rendererArchive.Entries | ForEach-Object FullName)
        if ('com/rowad/documents/render/LocalPdfRenderProcess.class' -notin $rendererEntries -or
            'com/microsoft/playwright/Playwright.class' -notin $rendererEntries -or
            @($rendererEntries | Where-Object { $_ -like 'BOOT-INF/*' }).Count -ne 0) {
            throw 'Renderer helper is missing its entry point/Playwright or contains a nested app.'
        }
    } finally { $rendererArchive.Dispose() }

    $jarArchive = [IO.Compression.ZipFile]::OpenRead($jar)
    try {
        $libraries = @($jarArchive.Entries | Where-Object FullName -like 'BOOT-INF/lib/*.jar' |
            ForEach-Object { [IO.Path]::GetFileName($_.FullName) } | Sort-Object)
        if ($libraries.Count -eq 0) { throw 'Backend JAR has no embedded runtime libraries.' }
        $migrations = @(Get-ChildItem -LiteralPath (Join-Path $repo 'backend/src/main/resources/db/migration') -File |
            Where-Object Name -match '^V([0-9_.]+)__.*\.sql$' | ForEach-Object {
                $match = [regex]::Match($_.Name, '^V([0-9_.]+)__.*\.sql$')
                $embedded = "BOOT-INF/classes/db/migration/$($_.Name)"
                if (-not ($jarArchive.Entries | Where-Object FullName -eq $embedded)) {
                    throw "Missing embedded migration: $($_.Name)"
                }
                [ordered]@{
                    version = $match.Groups[1].Value
                    file = $_.Name
                    sha256 = Get-Sha256 $_.FullName
                }
            })
        if ($migrations.Count -eq 0) { throw 'No Flyway migration was packaged.' }
    } finally { $jarArchive.Dispose() }

    if (Test-Path -LiteralPath $staging) { throw 'Generated staging path unexpectedly exists.' }
    New-Item -ItemType Directory -Path (Join-Path $staging 'backend'),
        (Join-Path $staging 'web'), (Join-Path $staging 'evidence'),
        (Join-Path $staging 'deployment'), (Join-Path $staging 'maintenance'),
        (Join-Path $staging 'maintenance/windows-pg17-bin') -Force | Out-Null
    Set-Content -LiteralPath (Join-Path $staging '.rowad-generated') -Value $markerText
    Copy-Item -LiteralPath $jar -Destination (Join-Path $staging 'backend/rowad-backend.jar')
    Copy-Item -LiteralPath $rendererJar -Destination (Join-Path $staging 'backend/rowad-renderer.jar')
    foreach ($recipe in Get-RowadPackagingRecipes) {
        Copy-Item -LiteralPath (Join-Path $repo $recipe.source) -Destination (Join-Path $staging $recipe.staged)
    }
    Copy-Item -LiteralPath (Join-Path $repo 'deployment/build-context.dockerignore') -Destination (Join-Path $staging '.dockerignore')
    Copy-Item -LiteralPath (Join-Path $repo 'deployment/app/README.txt') `
        -Destination (Join-Path $staging 'deployment/app.README.txt')
    Copy-Item -LiteralPath (Join-Path $repo 'deployment/nginx/production.conf') `
        -Destination (Join-Path $staging 'deployment/production.conf')
    Copy-Item -LiteralPath (Join-Path $repo 'deployment/maintenance-entrypoint.sh') `
        -Destination (Join-Path $staging 'deployment/maintenance-entrypoint.sh')
    Copy-Item -LiteralPath (Join-Path $repo 'deployment/scripts/Invoke-MaintenanceTool.ps1') `
        -Destination (Join-Path $staging 'deployment/Invoke-MaintenanceTool.ps1')
    Copy-Item -LiteralPath (Join-Path $repo 'deployment/scripts/Invoke-LocalMaintenanceControl.ps1') `
        -Destination (Join-Path $staging 'deployment/Invoke-LocalMaintenanceControl.ps1')
    Copy-Item -LiteralPath (Join-Path $repo 'deployment/scripts/backup.ps1') `
        -Destination (Join-Path $staging 'deployment/backup.ps1')
    Copy-Item -LiteralPath (Join-Path $repo 'deployment/scripts/Initialize-BackupRepository.ps1') `
        -Destination (Join-Path $staging 'deployment/Initialize-BackupRepository.ps1')
    Copy-Item -LiteralPath $resticLinux -Destination (Join-Path $staging 'maintenance/restic')
    Copy-Item -LiteralPath $resticWindows -Destination (Join-Path $staging 'maintenance/restic.exe')
    Copy-Item -LiteralPath (Join-Path $node 'node.exe') -Destination (Join-Path $staging 'maintenance/node.exe')
    Get-ChildItem -LiteralPath $postgresWindowsBin -File | Copy-Item `
        -Destination (Join-Path $staging 'maintenance/windows-pg17-bin')
    Get-ChildItem -LiteralPath $web -Force | Copy-Item -Destination (Join-Path $staging 'web') -Recurse -Force
    Copy-Item -LiteralPath (Join-Path $testEvidence 'summary.txt') -Destination (Join-Path $staging 'evidence/summary.txt')

    $template = Get-Content -LiteralPath (Join-Path $releaseRoot 'manifest.template.json') -Raw |
        ConvertFrom-Json -AsHashtable
    Assert-RowadPackagingSource $testedSource (Get-RowadPackagingSource $repo)
    $template.source = $testedSource
    $template.source.knowledgeBaseSha256 = $kbHash
    $template.tools.java = (& (Join-Path $jdk 'bin/java.exe') -version 2>&1 | Select-Object -First 1).ToString()
    Push-Location (Join-Path $repo 'backend')
    try {
        $mavenVersionLines = @(& .\mvnw.cmd -version)
        Assert-Success 'read pinned Maven version'
        $template.tools.maven = $mavenVersionLines[0].ToString()
    } finally { Pop-Location }
    $template.tools.node = (& (Join-Path $node 'node.exe') --version | Out-String).Trim()
    $template.tools.npm = (& $npm --version | Out-String).Trim()
    $template.dependencies.backendEmbeddedLibraries = $libraries
    $template.dependencies.frontendPackages = Get-ResolvedNpmPackages (Join-Path $repo 'frontend/package-lock.json')
    $template.dependencies.browserTestPackages = Get-ResolvedNpmPackages (Join-Path $repo 'tests/e2e/package-lock.json')
    $template.schema.migrations = @($migrations)
    $template.schema.latestVersion = (@($migrations | Sort-Object {
        (($_.version -split '[._]') | ForEach-Object { '{0:D8}' -f [int]$_ }) -join '.'
    })[-1]).version

    $template.developmentBaseImages = @((Get-Content -LiteralPath (Join-Path $repo 'deployment/compose.dev.yaml')) |
        ForEach-Object {
            if ($_ -match '^\s+image:\s*(?<reference>[^\s]+)') {
                [ordered]@{ reference = $Matches.reference; platform = 'linux/amd64'; exported = $false }
            }
        })
    if ($template.developmentBaseImages.Count -ne 3) {
        throw 'Expected exactly three pinned development base-image references.'
    }
    foreach ($image in $template.developmentBaseImages) {
        if ($image.reference -notmatch '@sha256:[0-9a-f]{64}$') {
            throw 'An image reference is not digest-pinned.'
        }
    }

    $webAssets = Join-Path $staging 'web/assets'
    $template.runtimeAssets.fonts = @(Get-ChildItem -LiteralPath $webAssets -File -Recurse |
        Where-Object Extension -in '.ttf', '.otf', '.woff', '.woff2' |
        ForEach-Object { Get-RelativePath $staging $_.FullName } | Sort-Object)
    $template.runtimeAssets.sounds = @(Get-ChildItem -LiteralPath $webAssets -File -Recurse |
        Where-Object Extension -in '.mp3', '.wav', '.ogg' |
        ForEach-Object { Get-RelativePath $staging $_.FullName } | Sort-Object)
    $template.runtimeAssets.logos = @(Get-ChildItem -LiteralPath (Join-Path $webAssets 'logos') -File -ErrorAction SilentlyContinue |
        Where-Object Extension -in '.svg', '.png', '.webp' |
        ForEach-Object { Get-RelativePath $staging $_.FullName } | Sort-Object)
    $template.runtimeAssets.rendererHelperJar = 'backend/rowad-renderer.jar'
    $template.runtimeAssets.rendererVersion = 'Playwright Java ' + $runtimeCheck.playwrightVersion
    $template.runtimeAssets.documentResources = $runtimeCheck.documentResources
    $template.packaging = @{contractVersion=1;entryPoint='deployment/scripts/package-release.ps1'
        recipes=@(Get-RowadPackagingRecipes);sourceSnapshotSha256=$testedSource.snapshotSha256
        imageRuntimeVerification='NOT_RUN_BUILD_ONLY'}
    $template.maintenanceTools = [ordered]@{
        postgresMajor = 17
        postgresClientVersion = '17.11'
        resticVersion = '0.19.1'
        linuxImageBuildContext = 'deployment/maintenance.Dockerfile'
        linuxRestic = 'maintenance/restic'
        windowsRestic = 'maintenance/restic.exe'
        windowsPostgresBin = 'maintenance/windows-pg17-bin'
        imageBuiltAndExported = $false
    }
    $template.runtimeAssets.gaps = @(
        if ($template.runtimeAssets.sounds.Count -eq 0) { 'Approved notification sounds not supplied/implemented.' }
        if ($template.runtimeAssets.logos.Count -eq 0) { 'Approved updated company logos not supplied.' }
        'Linux Chromium image and native renderer dependencies not built or verified on this host.'
        'Production app/web images and offline image archives not built/exported.'
        'Maintenance image not built/exported; offline build context and Windows recovery tools are packaged.'
    )
    if ($template.runtimeAssets.fonts.Count -eq 0) { throw 'Local frontend fonts were not packaged.' }
    $template.testEvidence = @(Get-ChildItem -LiteralPath (Join-Path $staging 'evidence') -File |
        ForEach-Object { Get-RelativePath $staging $_.FullName } | Sort-Object)
    $template.artifacts = @(Get-ChildItem -LiteralPath $staging -File -Recurse -Force |
        Sort-Object FullName | ForEach-Object {
            [ordered]@{
                path = Get-RelativePath $staging $_.FullName
                bytes = $_.Length
                sha256 = Get-Sha256 $_.FullName
            }
        })
    $manifestPath = Join-Path $staging 'manifest.json'
    $template | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $manifestPath -Encoding utf8
    $manifestCheck = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable
    if ($manifestCheck.artifacts.Count -lt 5 -or $manifestCheck.status -ne 'BUILD_ONLY_NOT_APPROVED') {
        throw 'Generated manifest is incomplete or misstates approval.'
    }
    Assert-RowadBuildArtifacts $staging $manifestCheck
    Assert-RowadBuildRecipes $staging $testedSource
    Assert-RowadPackagingSource $testedSource (Get-RowadPackagingSource $repo)

    if (Test-Path -LiteralPath $output) {
        Assert-GeneratedDirectory $output
        Move-Item -LiteralPath $output -Destination $previous
    }
    try {
        Move-Item -LiteralPath $staging -Destination $output
    } catch {
        if (Test-Path -LiteralPath $previous) {
            Move-Item -LiteralPath $previous -Destination $output
        }
        throw
    }
    if (Test-Path -LiteralPath $previous) {
        Assert-GeneratedDirectory $previous
        Remove-Item -LiteralPath $previous -Recurse -Force
    }
    Write-Output "BUILD_ONLY bundle: $output"
    Write-Output "Manifest: $(Join-Path $output 'manifest.json')"
} catch {
    $failed = $true
    $failureReason = $_.Exception.Message
    [Console]::Error.WriteLine($failureReason)
} finally {
    $status = if ($failed) { 'FAILED' } else { 'PASSED_BUILD_ONLY' }
    Set-Content -LiteralPath (Join-Path $buildEvidence 'summary.txt') -Value @(
        "Status: $status",
        "Output: $output",
        "Reason: $failureReason",
        "Build evidence: $buildEvidence"
    )
    if ($transcriptStarted) { Stop-Transcript | Out-Null }
    Write-Output "$status — build evidence: $buildEvidence"
}
if ($failed) { exit 1 }
exit 0
