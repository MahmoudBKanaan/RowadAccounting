#Requires -Version 7.2
[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/Packaging-Contract.ps1')
$tempParent=[IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')
$root=Join-Path $tempParent ('rowad-packaging-tests-' + [guid]::NewGuid().ToString('N'))
$source=Join-Path $root 'source with spaces'
$context=Join-Path $root 'context'
$git=(Get-Command git -CommandType Application -ErrorAction Stop).Source
$pwsh=Join-Path $PSHOME 'pwsh.exe'
function Assert([bool] $Value,[string] $Message) { if (-not $Value) { throw "FAIL: $Message" } }
function Reject([scriptblock] $Action,[string] $Expected) {
    $caught=$null
    try { & $Action | Out-Null } catch { $caught=$_.Exception.Message }
    Assert ($null -ne $caught -and $caught.Contains($Expected)) "Expected '$Expected', got '$caught'"
}
function Put([string] $Base,[string] $Relative,[string] $Value) {
    $path=Join-Path $Base $Relative
    [void](New-Item -ItemType Directory -Path (Split-Path -Parent $path) -Force)
    [IO.File]::WriteAllText($path,$Value,[Text.UTF8Encoding]::new($false))
}
function Write-Jar([string] $Path,[hashtable] $Entries) {
    $stream=[IO.File]::Open($Path,[IO.FileMode]::Create)
    $zip=[IO.Compression.ZipArchive]::new($stream,[IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($name in $Entries.Keys) {
            $entry=$zip.CreateEntry($name); $output=$entry.Open()
            try { $bytes=[byte[]]$Entries[$name]; $output.Write($bytes,0,$bytes.Length) }
            finally { $output.Dispose() }
        }
    } finally { $zip.Dispose(); $stream.Dispose() }
}
function Manifest-Artifacts([string] $Base) {
    return @(Get-ChildItem -LiteralPath $Base -File -Recurse -Force |
        ForEach-Object {
            $relative=[IO.Path]::GetRelativePath($Base,$_.FullName).Replace('\','/')
            if ($relative -ne 'manifest.json') { @{path=$relative;bytes=$_.Length;sha256=(Get-RowadPackagingHash $_.FullName)} }
        })
}
try {
    [void](New-Item -ItemType Directory -Path $source,$context)
    foreach ($file in @('build.ps1','package-release.ps1','Packaging-Contract.ps1','test.ps1')) {
        $tokens=$null; $errors=$null
        [void][Management.Automation.Language.Parser]::ParseFile((Join-Path $repo "deployment/scripts/$file"),[ref]$tokens,[ref]$errors)
        Assert ($errors.Count -eq 0) "PowerShell syntax: $file"
    }
    $recipes=@(Get-RowadPackagingRecipes)
    $actual=@(Get-ChildItem -LiteralPath (Join-Path $repo 'backend'),(Join-Path $repo 'deployment') -File -Recurse |
        Where-Object { $_.Name -eq 'Dockerfile' -or $_.Name.EndsWith('.Dockerfile') } |
        ForEach-Object { [IO.Path]::GetRelativePath($repo,$_.FullName).Replace('\','/') } | Sort-Object)
    Assert (($actual -join '|') -eq (($recipes.source | Sort-Object) -join '|')) 'Exactly the three canonical image recipes exist.'

    Put $source '.gitignore' "release/*/`n*.zip`nignored-output/`n"
    Put $source 'backend/pom.xml' '<project><properties><playwright.version>1.63.0</playwright.version></properties></project>'
    $resources=@('templates/v1/Almarai-Regular.ttf','templates/v1/Almarai-Bold.ttf','templates/v1/OFL.txt',
        'templates/v1/print.css','invoice/v2/print.css','receipt/v2/print.css','reports/print.css','reports/report.properties')
    foreach ($path in $resources) { Put $source ('backend/src/main/resources/documents/' + $path) ("tested resource: $path") }
    $public=@('assets/fonts/Almarai-Regular.ttf','assets/fonts/Almarai-Bold.ttf','assets/fonts/OFL.txt',
        'assets/sounds/task-new.wav','assets/sounds/task-completed.wav','assets/sounds/task-failed.wav','assets/logos/logo.png')
    foreach ($path in $public) { Put $source ('frontend/public/' + $path) ("tested public: $path"); Put (Join-Path $context 'web') $path ("tested public: $path") }
    Put $context 'web/index.html' '<html lang="ar" dir="rtl">fixture</html>'
    foreach ($recipe in $recipes) {
        Put $source $recipe.source (Get-Content -LiteralPath (Join-Path $repo $recipe.source) -Raw)
        Put $context $recipe.staged (Get-Content -LiteralPath (Join-Path $repo $recipe.source) -Raw)
    }
    Put $source 'deployment/build-context.dockerignore' (Get-Content -LiteralPath (Join-Path $repo 'deployment/build-context.dockerignore') -Raw)
    Put $context '.dockerignore' (Get-Content -LiteralPath (Join-Path $repo 'deployment/build-context.dockerignore') -Raw)
    Put $context 'deployment/production.conf' 'tested proxy fixture'
    foreach ($file in @('Packaging-Contract.ps1','Offline-Images.ps1','Release-Directory.ps1','package-release.ps1')) {
        Put $source "deployment/scripts/$file" (Get-Content -LiteralPath (Join-Path $repo "deployment/scripts/$file") -Raw)
    }
    $null=Invoke-RowadPackagingCommand $git @('-C',$source,'init','--quiet')
    $null=Invoke-RowadPackagingCommand $git @('-C',$source,'add','.')
    $null=Invoke-RowadPackagingCommand $git @('-C',$source,'-c','user.name=Rowad fixture','-c','user.email=fixture@example.invalid',
        '-c','commit.gpgsign=false','commit','--quiet','-m','Disposable packaging fixture')
    $snapshot=Get-RowadPackagingSource $source
    Assert-RowadPackagingSource $snapshot (Get-RowadPackagingSource $source)
    Assert-RowadBuildRecipes $context $snapshot
    Put $source 'ignored-output/transient.txt' 'not source'
    Put $source 'release/production-candidate/generated.txt' 'a final ID is output, too'
    Assert-RowadPackagingSource $snapshot (Get-RowadPackagingSource $source)
    $fontPath=Join-Path $source 'backend/src/main/resources/documents/templates/v1/Almarai-Regular.ttf'
    $original=[IO.File]::ReadAllText($fontPath)
    [IO.File]::WriteAllText($fontPath,'changed without a commit')
    $changed=Get-RowadPackagingSource $source
    Assert ($snapshot.commit -eq $changed.commit) 'Fixture changes keep HEAD unchanged.'
    Reject { Assert-RowadPackagingSource $snapshot $changed } 'Source changed since testing'
    [IO.File]::WriteAllText($fontPath,$original)
    Put $source 'frontend/public/new-asset.txt' 'new untracked source'
    Reject { Assert-RowadPackagingSource $snapshot (Get-RowadPackagingSource $source) } 'Source changed since testing'
    Remove-Item -LiteralPath (Join-Path $source 'frontend/public/new-asset.txt')
    Remove-Item -LiteralPath $fontPath
    Reject { Assert-RowadPackagingSource $snapshot (Get-RowadPackagingSource $source) } 'Source changed since testing'
    [IO.File]::WriteAllText($fontPath,$original)
    Reject { Assert-RowadPackagingSource @{commit=$snapshot.commit} $snapshot } 'no valid tested-source snapshot'
    Write-Host 'PASS source additions/deletions/changes at the same commit, ignored outputs, legacy build rejection and canonical recipes.'

    $zip=Join-Path $root 'source.zip'
    New-RowadSourceArchive $zip $source $snapshot
    Assert-RowadSourceArchive $zip $snapshot
    [IO.File]::WriteAllText($fontPath,'changed while archiving')
    Reject { New-RowadSourceArchive (Join-Path $root 'changed-source.zip') $source $snapshot } 'Source archive differs'
    [IO.File]::WriteAllText($fontPath,$original)
    Put $context 'deployment/app.Dockerfile' 'a competing stale recipe'
    Reject { Assert-RowadBuildRecipes $context $snapshot } 'Staged Docker recipe differs'
    Put $context 'deployment/app.Dockerfile' (Get-Content -LiteralPath (Join-Path $repo 'backend/Dockerfile') -Raw)
    Write-Host 'PASS source archive byte verification and stale staged recipe rejection.'

    [void](New-Item -ItemType Directory -Path (Join-Path $context 'backend'))
    $appEntries=@{}; $rendererEntries=@{}
    foreach ($path in $resources) {
        $name='documents/' + $path
        $appEntries['BOOT-INF/classes/' + $name]=[IO.File]::ReadAllBytes((Join-Path $source ('backend/src/main/resources/' + $name)))
    }
    $appEntries['BOOT-INF/lib/playwright-1.63.0.jar']=[Text.Encoding]::UTF8.GetBytes('fixture library')
    foreach ($class in @('LocalPdfRenderProcess','TrustedSnapshotHtmlPolicy')) {
        $name="com/rowad/documents/render/$class.class"
        $bytes=[Text.Encoding]::UTF8.GetBytes("same compiled $class fixture")
        $appEntries['BOOT-INF/classes/' + $name]=$bytes; $rendererEntries[$name]=$bytes
    }
    $rendererEntries['com/microsoft/playwright/Playwright.class']=[Text.Encoding]::UTF8.GetBytes('fixture')
    $rendererEntries['META-INF/maven/com.microsoft.playwright/playwright/pom.properties']=[Text.Encoding]::UTF8.GetBytes("version=1.63.0`n")
    $rendererEntries['META-INF/MANIFEST.MF']=[Text.Encoding]::UTF8.GetBytes("Manifest-Version: 1.0`nMain-Class: com.rowad.documents.render.LocalPdfRenderProcess`n")
    $app=Join-Path $context 'backend/rowad-backend.jar'; $renderer=Join-Path $context 'backend/rowad-renderer.jar'
    Write-Jar $app $appEntries; Write-Jar $renderer $rendererEntries
    $check=Assert-RowadRuntimeAssets $source $app $renderer (Join-Path $context 'web')
    Assert ($check.playwrightVersion -eq '1.63.0' -and $check.documentResources -eq $resources.Count) 'Complete paired artifacts pass.'
    $bad=$appEntries.Clone(); $bad.Remove('BOOT-INF/classes/documents/templates/v1/Almarai-Bold.ttf'); Write-Jar $app $bad
    Reject { Assert-RowadRuntimeAssets $source $app $renderer (Join-Path $context 'web') } 'Required JAR entry missing'
    $bad=$appEntries.Clone(); $bad['BOOT-INF/classes/documents/invoice/v2/print.css']=[Text.Encoding]::UTF8.GetBytes('stale template'); Write-Jar $app $bad
    Reject { Assert-RowadRuntimeAssets $source $app $renderer (Join-Path $context 'web') } 'differs from tested source'
    Write-Jar $app $appEntries
    $bad=$rendererEntries.Clone(); $bad['com/rowad/documents/render/LocalPdfRenderProcess.class']=[byte[]]@(1,2,3); Write-Jar $renderer $bad
    Reject { Assert-RowadRuntimeAssets $source $app $renderer (Join-Path $context 'web') } 'Renderer class differs'
    $bad=$rendererEntries.Clone(); $bad['BOOT-INF/classes/nested-app.class']=[byte[]]@(1); Write-Jar $renderer $bad
    Reject { Assert-RowadRuntimeAssets $source $app $renderer (Join-Path $context 'web') } 'standalone JAR'
    $bad=$rendererEntries.Clone(); $bad['META-INF/maven/com.microsoft.playwright/playwright/pom.properties']=[Text.Encoding]::UTF8.GetBytes("version=0.0.0`n"); Write-Jar $renderer $bad
    Reject { Assert-RowadRuntimeAssets $source $app $renderer (Join-Path $context 'web') } 'same pinned Playwright version'
    Write-Jar $renderer $rendererEntries
    Remove-Item -LiteralPath (Join-Path $context 'web/assets/sounds/task-new.wav')
    Reject { Assert-RowadRuntimeAssets $source $app $renderer (Join-Path $context 'web') } 'Required frontend runtime asset missing'
    Put $context 'web/assets/sounds/task-new.wav' 'stale sound'
    Reject { Assert-RowadRuntimeAssets $source $app $renderer (Join-Path $context 'web') } 'public asset differs'
    Put $context 'web/assets/sounds/task-new.wav' 'tested public: assets/sounds/task-new.wav'
    Write-Host 'PASS missing fonts/sounds, stale templates/assets, renderer class identity/isolation and Playwright version mismatch.'

    $build=@{artifacts=@(Manifest-Artifacts $context);source=$snapshot}
    Assert-RowadBuildArtifacts $context $build
    Put $context 'unexpected.txt' 'unlisted'
    Reject { Assert-RowadBuildArtifacts $context $build } 'unmanifested or missing files'
    Remove-Item -LiteralPath (Join-Path $context 'unexpected.txt')
    & {
        . (Join-Path $repo 'deployment/scripts/Packaging-Contract.ps1')
        $script:commands=[Collections.Generic.List[object]]::new()
        $script:cleanups=[Collections.Generic.List[string]]::new(); $script:smokeFailure=$false
        $script:probeName=''
        $script:alreadyRemoved=$false
        function Invoke-RowadPackagingCommand {
            param($Executable,$Arguments,$TimeoutSeconds,$InputText)
            if ($Arguments[0] -eq 'container') {
                if ($Arguments[1] -eq 'ls') { if ($script:alreadyRemoved) { return '' }; return $script:probeName }
                $script:cleanups.Add($Arguments[-1]); return ''
            }
            $script:probeName=$Arguments[2]
            $script:commands.Add(@{arguments=$Arguments;input=$InputText})
            if ($script:smokeFailure) { throw 'fixture renderer cannot launch' }
            if ($Arguments -contains $AppImage) { return ('browserSha256=' + ('a' * 64) + "`nChromium fixture`nROWAD_APP_RUNTIME_OK`n") }
            return "ROWAD_WEB_RUNTIME_OK`n"
        }
        $AppImage='sha256:' + ('a' * 64); $WebImage='sha256:' + ('c' * 64)
        $results=@(Test-RowadPackagedImages 'mock-docker' $context $build $AppImage $WebImage)
        Assert ($results.Count -eq 2 -and $results[0].pdfRendered -eq $true) 'Successful image smoke results are recorded.'
        Assert ($results[0].imageId -eq $AppImage -and $script:cleanups.Count -eq 2 -and
            @($script:cleanups | Select-Object -Unique).Count -eq 2) 'Proofs use immutable image IDs and each unique probe is cleaned up.'
        Assert ($script:commands.Count -eq 2 -and @($script:commands | Where-Object { $_.arguments -notcontains 'none' -or $_.arguments -notcontains '--read-only' -or $_.arguments -notcontains 'never' }).Count -eq 0) 'Both image checks prohibit networking, pulls and writable root.'
        Assert ($script:commands[0].arguments -contains '-i' -and $script:commands[0].input.Contains('data:font/ttf;base64,') -and $script:commands[0].input.Contains('رواد')) 'PDF test receives Arabic HTML with the packaged font through stdin.'
        Assert (($script:commands[1].arguments[-1] -split 'sha256sum -c').Count -eq ($results[1].verifiedAssetCount + 2)) 'Web test checks every asset plus the proxy.'
        Reject { Test-RowadPackagedImages 'mock-docker' $context $build 'rowad/app:mutable-tag' $WebImage } 'immutable locally inspected image IDs'
        $script:alreadyRemoved=$true; $script:cleanups.Clear()
        $null=Test-RowadPackagedImages 'mock-docker' $context $build $AppImage $WebImage
        Assert ($script:cleanups.Count -eq 0) 'Successful --rm auto-removal does not attempt a redundant delete.'
        $script:alreadyRemoved=$false
        $script:smokeFailure=$true; $script:commands.Clear(); $script:cleanups.Clear()
        Reject { Test-RowadPackagedImages 'mock-docker' $context $build $AppImage $WebImage } 'renderer cannot launch'
        Assert ($script:commands.Count -eq 1 -and $script:cleanups.Count -eq 1) 'A failed PDF smoke stops packaging and cleans up its probe.'
    }
    Write-Host 'PASS exact context inventory and required network-disabled image checks/failure propagation (simulated Docker).'

    # A synthetic development package exercises the actual VerifyOnly path.
    # It certifies validator behavior only; its images/JARs are fixtures.
    $bundle=Join-Path $root 'synthetic-bundle'
    [void](New-Item -ItemType Directory -Path $bundle)
    $build | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath (Join-Path $context 'manifest.json')
    Copy-Item -LiteralPath $context -Destination (Join-Path $bundle 'runtime') -Recurse
    [void](New-Item -ItemType Directory -Path (Join-Path $bundle 'handover'))
    Copy-Item -LiteralPath $zip -Destination (Join-Path $bundle 'handover/source-and-lockfiles.zip')
    $buildHash=Get-RowadPackagingHash (Join-Path $bundle 'runtime/manifest.json')
    $proof=@{service='app';status='PASS';network='none';imageId=('sha256:' + ('a' * 64))
        sourceSnapshotSha256=$snapshot.snapshotSha256;buildManifestSha256=$buildHash
        pdfRendered=$true;browserSha256=('b' * 64);backendSha256=(Get-RowadPackagingHash $app);rendererSha256=(Get-RowadPackagingHash $renderer)}
    Put $bundle 'images/app-verification.json' ($proof | ConvertTo-Json)
    Put $bundle 'images/web-verification.json' (@{service='web';status='PASS';network='none';imageId=('sha256:' + ('c' * 64))
        sourceSnapshotSha256=$snapshot.snapshotSha256;buildManifestSha256=$buildHash
        verifiedAssetCount=@($build.artifacts | Where-Object { $_.path.StartsWith('web/') }).Count
        proxySha256=(Get-RowadPackagingHash (Join-Path $context 'deployment/production.conf'))} | ConvertTo-Json)
    $release=@{manifestVersion=2;status='DEVELOPMENT_ONLY_NOT_APPROVED';releaseId='synthetic-fixture';source=$snapshot
        artifacts=@();requiredInventory=@('runtime/manifest.json','images/app-verification.json','images/web-verification.json');missingFinal=@()
        buildManifestSha256=$buildHash;images=@(@{service='app';imageId=('sha256:' + ('a' * 64))},@{service='web';imageId=('sha256:' + ('c' * 64))})
        packaging=@{contractVersion=1;entryPoint='deployment/scripts/package-release.ps1';sourceSnapshotSha256=$snapshot.snapshotSha256
            recipes=$recipes;runtimeVerification=@('images/app-verification.json','images/web-verification.json')}}
    function Save-Release {
        $release.artifacts=@(Manifest-Artifacts $bundle)
        $release | ConvertTo-Json -Depth 14 | Set-Content -LiteralPath (Join-Path $bundle 'manifest.json')
    }
    Save-Release
    $verified=Invoke-RowadPackagingCommand $pwsh @('-NoProfile','-File',(Join-Path $repo 'deployment/scripts/package-release.ps1'),'-VerifyOnly','-BundlePath',$bundle) 30
    Assert ($verified.Contains('VERIFIED synthetic-fixture')) 'Bound development fixture verifies.'
    $proof.imageId='sha256:wrong-image'; Put $bundle 'images/app-verification.json' ($proof | ConvertTo-Json); Save-Release
    Reject { Invoke-RowadPackagingCommand $pwsh @('-NoProfile','-File',(Join-Path $repo 'deployment/scripts/package-release.ps1'),'-VerifyOnly','-BundlePath',$bundle) 30 } 'different build/image'
    $proof.imageId='sha256:' + ('a' * 64); Put $bundle 'images/app-verification.json' ($proof | ConvertTo-Json)
    $release.packaging.recipes=@(@{service='app';source='deployment/app/Dockerfile';staged='deployment/app.Dockerfile'},$recipes[1],$recipes[2]); Save-Release
    Reject { Invoke-RowadPackagingCommand $pwsh @('-NoProfile','-File',(Join-Path $repo 'deployment/scripts/package-release.ps1'),'-VerifyOnly','-BundlePath',$bundle) 30 } 'competing image recipe'
    $release.status='FINAL_PENDING_APPROVAL'; $release.packaging.recipes=$recipes; Save-Release
    Reject { Invoke-RowadPackagingCommand $pwsh @('-NoProfile','-File',(Join-Path $repo 'deployment/scripts/package-release.ps1'),'-VerifyOnly','-BundlePath',$bundle) 30 } 'requires offline image import verification'
    $release.Remove('packaging'); Save-Release
    Reject { Invoke-RowadPackagingCommand $pwsh @('-NoProfile','-File',(Join-Path $repo 'deployment/scripts/package-release.ps1'),'-VerifyOnly','-BundlePath',$bundle) 30 } 'requires the canonical tested-source'
    Write-Host 'PASS actual verifier checks image proof binding, canonical recipes and mandatory packaging contract.'

    # Exercise the real entry point: a stale build must fail before tools,
    # archives or Docker are touched, even when the commit still matches.
    $out=Join-Path $source 'release/out'
    Put $out '.rowad-generated' 'ROWAD_GENERATED_BUILD_OUTPUT_V1'
    $legacy=@{status='BUILD_ONLY_NOT_APPROVED';source=$snapshot;artifacts=@(Manifest-Artifacts $out)}
    $legacy | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath (Join-Path $out 'manifest.json')
    [IO.File]::WriteAllText($fontPath,'stale at identical HEAD')
    Reject { Invoke-RowadPackagingCommand $pwsh @('-NoProfile','-File',(Join-Path $source 'deployment/scripts/package-release.ps1'),
        '-UseExistingBuild','-ReleaseId','dev-stale-fixture','-ValidationDockerContext','fixture-validation') 30 } 'Source changed since testing'
    Assert (-not (Test-Path -LiteralPath (Join-Path $source 'release/dev-stale-fixture'))) 'Rejected reuse publishes no bundle.'
    Write-Host 'PASS real packaging entry point rejects stale UseExistingBuild before Docker.'
    Write-Host 'PASS instruction 114 contract regressions. No production data or Docker engine was used.'
} finally {
    $resolved=[IO.Path]::GetFullPath($root)
    if ($resolved.StartsWith($tempParent + '\rowad-packaging-tests-',[StringComparison]::OrdinalIgnoreCase) -and
        (Test-Path -LiteralPath $resolved)) { Remove-Item -LiteralPath $resolved -Recurse -Force }
}
