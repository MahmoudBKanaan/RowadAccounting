# Shared by the guarded builder, release packager and isolated contract tests.
# Dot-sourcing defines functions only; it never builds or starts containers.
Set-StrictMode -Version Latest

function Get-RowadPackagingRecipes {
    return @(
        @{ service='app'; source='backend/Dockerfile'; staged='deployment/app.Dockerfile' }
        @{ service='web'; source='deployment/web.Dockerfile'; staged='deployment/web.Dockerfile' }
        @{ service='maintenance'; source='deployment/maintenance.Dockerfile'; staged='deployment/maintenance.Dockerfile' }
    )
}

function Invoke-RowadPackagingCommand {
    param([string] $Executable, [string[]] $Arguments, [int] $TimeoutSeconds=60,
        [AllowNull()] [string] $InputText=$null)
    $info = [Diagnostics.ProcessStartInfo]::new()
    $info.FileName=$Executable; $info.UseShellExecute=$false; $info.CreateNoWindow=$true
    $info.RedirectStandardOutput=$true; $info.RedirectStandardError=$true
    $info.RedirectStandardInput=$true
    $info.StandardOutputEncoding=[Text.UTF8Encoding]::new($false)
    $info.StandardErrorEncoding=[Text.UTF8Encoding]::new($false)
    $info.StandardInputEncoding=[Text.UTF8Encoding]::new($false)
    foreach ($argument in $Arguments) { [void]$info.ArgumentList.Add($argument) }
    $child = [Diagnostics.Process]::new(); $child.StartInfo=$info
    $started=$false
    try {
        [void]$child.Start()
        $started=$true
        $stdout=$child.StandardOutput.ReadToEndAsync(); $stderr=$child.StandardError.ReadToEndAsync()
        $write=$child.StandardInput.WriteAsync([string]$InputText)
        if (-not $write.Wait([TimeSpan]::FromSeconds($TimeoutSeconds))) { throw 'Packaging command input timed out.' }
        $child.StandardInput.Close()
        if (-not $child.WaitForExit($TimeoutSeconds * 1000)) { throw 'Packaging command timed out.' }
        if (-not [Threading.Tasks.Task]::WaitAll([Threading.Tasks.Task[]]@($stdout,$stderr), 5000)) {
            throw 'Packaging command output timed out.'
        }
        if ($child.ExitCode -ne 0) {
            throw "Packaging command failed ($Executable, exit $($child.ExitCode)): $($stderr.Result.Trim())"
        }
        return $stdout.Result
    } finally {
        if ($started -and -not $child.HasExited) { $child.Kill($true); [void]$child.WaitForExit(5000) }
        $child.Dispose()
    }
}

function Get-RowadPackagingHash([string] $Path) {
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Get-RowadPackagingPath([string] $Root, [string] $Relative) {
    if (-not $Relative -or $Relative.StartsWith('/') -or $Relative.Contains('\') -or
        $Relative -match '[:\x00-\x1f]' -or $Relative -match '(^|/)(\.|\.\.)(/|$)') {
        throw "Invalid packaging path: $Relative"
    }
    $rootPath=[IO.Path]::GetFullPath($Root).TrimEnd([IO.Path]::DirectorySeparatorChar)
    $path=[IO.Path]::GetFullPath((Join-Path $rootPath $Relative))
    if (-not $path.StartsWith($rootPath + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Packaging path escapes its root: $Relative"
    }
    $cursor=$path
    while ($cursor -and $cursor.Length -ge $rootPath.Length) {
        if ((Test-Path -LiteralPath $cursor) -and
            ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw "Linked packaging input: $Relative"
        }
        if ($cursor -eq $rootPath) { break }
        $cursor=Split-Path -Parent $cursor
    }
    return $path
}

function Get-RowadSourceDigest([object[]] $Files) {
    $text=[Text.StringBuilder]::new()
    $seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($file in $Files) {
        $path=[string]$file.path
        if (-not $path -or $path.StartsWith('/') -or $path.Contains('\') -or $path -match '[:\x00-\x1f]' -or
            $path -match '(^|/)(\.|\.\.)(/|$)' -or -not $seen.Add($path) -or
            $file.sha256 -notmatch '^[a-f0-9]{64}$' -or [long]$file.bytes -lt 0) {
            throw 'Invalid tested-source file inventory.'
        }
        [void]$text.Append("$($file.path)`0$($file.bytes)`0$($file.sha256)`n")
    }
    return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData(
        [Text.Encoding]::UTF8.GetBytes($text.ToString()))).ToLowerInvariant()
}

function Get-RowadPackagingSource([string] $Repo) {
    $git=Get-Command git -CommandType Application -ErrorAction Stop
    $commit=(Invoke-RowadPackagingCommand $git.Source @('-C',$Repo,'rev-parse','HEAD')).Trim()
    $listing=Invoke-RowadPackagingCommand $git.Source @('-C',$Repo,'ls-files','--cached','--others','--exclude-standard','-z')
    [string[]]$paths=@($listing.Split([char]0, [StringSplitOptions]::RemoveEmptyEntries) | Select-Object -Unique)
    [Array]::Sort($paths, [StringComparer]::Ordinal)
    $files=@(foreach ($relative in $paths) {
        $path=Get-RowadPackagingPath $Repo $relative
        # A deleted tracked file is absent from this snapshot. Restoring it or
        # adding any new non-ignored input changes the snapshot digest.
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { continue }
        if ($relative -match '(?i)^(output/|META-INF/|\.codex/|release/[^/]+/)' -or
            $relative -match '(?i)(^|/)(secrets|pgdata|node_modules|target|dist)/' -or
            $relative -match '(?i)\.(pem|key|pfx|p12|dump|bak|sqlite3?)$') {
            throw "Runtime or secret input cannot be packaged as source: $relative"
        }
        @{path=$relative;bytes=(Get-Item -LiteralPath $path).Length;sha256=(Get-RowadPackagingHash $path)}
    })
    if (-not $files.Count) { throw 'Tested-source snapshot is empty.' }
    $dirty=Invoke-RowadPackagingCommand $git.Source @('-C',$Repo,'status','--porcelain','--untracked-files=normal')
    return @{ commit=$commit; workingTreeClean=[string]::IsNullOrWhiteSpace($dirty)
        snapshotVersion=1; snapshotSha256=(Get-RowadSourceDigest $files); files=$files }
}

function Assert-RowadPackagingSource([hashtable] $Expected, [hashtable] $Actual) {
    if (-not $Expected.ContainsKey('snapshotVersion') -or $Expected.snapshotVersion -ne 1 -or
        @($Expected.files).Count -eq 0 -or
        $Expected.snapshotSha256 -ne (Get-RowadSourceDigest $Expected.files)) {
        throw 'Build has no valid tested-source snapshot. Run the canonical guarded build again.'
    }
    if ($Expected.commit -ne $Actual.commit -or $Expected.snapshotSha256 -ne $Actual.snapshotSha256) {
        throw 'Source changed since testing. Run the canonical guarded build again; stale build reuse is refused.'
    }
}

function Get-RowadZipEntryBytes([IO.Compression.ZipArchive] $Archive, [string] $Name) {
    $entry=$Archive.GetEntry($Name)
    if ($null -eq $entry) { throw "Required JAR entry missing: $Name" }
    $stream=$entry.Open(); $buffer=[IO.MemoryStream]::new()
    try { $stream.CopyTo($buffer); return ,$buffer.ToArray() }
    finally { $stream.Dispose(); $buffer.Dispose() }
}

function Assert-RowadZipSource([IO.Compression.ZipArchive] $Archive, [string] $Entry, [string] $Source) {
    $bytes=Get-RowadZipEntryBytes $Archive $Entry
    $hash=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
    if ($hash -ne (Get-RowadPackagingHash $Source)) { throw "Packaged JAR resource differs from tested source: $Entry" }
}

function Assert-RowadRuntimeAssets([string] $Repo, [string] $BackendJar, [string] $RendererJar, [string] $Web) {
    $app=[IO.Compression.ZipFile]::OpenRead($BackendJar)
    $renderer=[IO.Compression.ZipFile]::OpenRead($RendererJar)
    try {
        foreach ($file in Get-ChildItem -LiteralPath (Join-Path $Repo 'backend/src/main/resources/documents') -File -Recurse) {
            $relative=[IO.Path]::GetRelativePath((Join-Path $Repo 'backend/src/main/resources'),$file.FullName).Replace('\','/')
            Assert-RowadZipSource $app ('BOOT-INF/classes/' + $relative) $file.FullName
        }
        foreach ($required in @('documents/templates/v1/Almarai-Regular.ttf','documents/templates/v1/Almarai-Bold.ttf',
            'documents/templates/v1/OFL.txt','documents/templates/v1/print.css',
            'documents/invoice/v2/print.css','documents/receipt/v2/print.css','documents/reports/print.css')) {
            Assert-RowadZipSource $app ('BOOT-INF/classes/' + $required) (Join-Path $Repo ('backend/src/main/resources/' + $required))
        }
        $pom=[xml](Get-Content -LiteralPath (Join-Path $Repo 'backend/pom.xml') -Raw)
        $version=[string]$pom.project.properties.'playwright.version'
        if (-not $version -or -not $app.GetEntry("BOOT-INF/lib/playwright-$version.jar")) {
            throw 'Backend does not contain the source-pinned Playwright library.'
        }
        [void](Get-RowadZipEntryBytes $renderer 'com/microsoft/playwright/Playwright.class')
        $properties=[Text.Encoding]::UTF8.GetString((Get-RowadZipEntryBytes $renderer 'META-INF/maven/com.microsoft.playwright/playwright/pom.properties'))
        $main=[Text.Encoding]::UTF8.GetString((Get-RowadZipEntryBytes $renderer 'META-INF/MANIFEST.MF'))
        if ($properties -notmatch ('(?m)^version=' + [regex]::Escape($version) + '\s*$') -or
            $main -notmatch '(?m)^Main-Class: com\.rowad\.documents\.render\.LocalPdfRenderProcess\s*$' -or
            @($renderer.Entries | Where-Object FullName -like 'BOOT-INF/*').Count -ne 0) {
            throw 'Renderer must be a standalone JAR with the same pinned Playwright version as the app.'
        }
        foreach ($name in @('LocalPdfRenderProcess','TrustedSnapshotHtmlPolicy')) {
            $entry="com/rowad/documents/render/$name.class"
            $parent=Get-RowadZipEntryBytes $app ('BOOT-INF/classes/' + $entry)
            $child=Get-RowadZipEntryBytes $renderer $entry
            if ([Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($parent)) -ne
                [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($child))) {
                throw "Renderer class differs from the tested application: $name"
            }
        }
        $resourceCount=@($app.Entries | Where-Object FullName -like 'BOOT-INF/classes/documents/*').Count
    } finally { $app.Dispose(); $renderer.Dispose() }
    foreach ($required in @('index.html','assets/fonts/Almarai-Regular.ttf','assets/fonts/Almarai-Bold.ttf',
        'assets/fonts/OFL.txt','assets/sounds/task-new.wav','assets/sounds/task-completed.wav','assets/sounds/task-failed.wav')) {
        if (-not (Test-Path -LiteralPath (Get-RowadPackagingPath $Web $required) -PathType Leaf)) {
            throw "Required frontend runtime asset missing: $required"
        }
        if ($required.StartsWith('assets/') -and
            -not (Test-Path -LiteralPath (Get-RowadPackagingPath (Join-Path $Repo 'frontend/public') $required) -PathType Leaf)) {
            throw "Required frontend source asset missing: $required"
        }
    }
    foreach ($file in Get-ChildItem -LiteralPath (Join-Path $Repo 'frontend/public') -File -Recurse) {
        $relative=[IO.Path]::GetRelativePath((Join-Path $Repo 'frontend/public'),$file.FullName).Replace('\','/')
        $packaged=Get-RowadPackagingPath $Web $relative
        if (-not (Test-Path -LiteralPath $packaged -PathType Leaf) -or
            (Get-RowadPackagingHash $packaged) -ne (Get-RowadPackagingHash $file.FullName)) {
            throw "Frontend public asset differs from tested source: $relative"
        }
    }
    return @{playwrightVersion=$version;documentResources=$resourceCount}
}

function Assert-RowadBuildArtifacts([string] $Root, [hashtable] $Manifest) {
    $seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($file in $Manifest.artifacts) {
        $path=Get-RowadPackagingPath $Root ([string]$file.path)
        if (-not $seen.Add([string]$file.path) -or -not (Test-Path -LiteralPath $path -PathType Leaf) -or
            (Get-Item -LiteralPath $path).Length -ne [long]$file.bytes -or
            (Get-RowadPackagingHash $path) -ne $file.sha256) { throw "Build output checksum/size mismatch: $($file.path)" }
    }
    $actual=@(Get-ChildItem -LiteralPath $Root -File -Recurse -Force |
        ForEach-Object { [IO.Path]::GetRelativePath($Root,$_.FullName).Replace('\','/') } |
        Where-Object { $_ -ne 'manifest.json' })
    if ($actual.Count -ne $seen.Count -or @($actual | Where-Object { -not $seen.Contains($_) }).Count) {
        throw 'Build output contains unmanifested or missing files.'
    }
}

function Assert-RowadBuildRecipes([string] $Root, [hashtable] $Source) {
    $files=@{}; foreach ($file in $Source.files) { $files[[string]$file.path]=$file }
    $recipes=@(Get-RowadPackagingRecipes) + @(@{source='deployment/build-context.dockerignore';staged='.dockerignore'})
    foreach ($recipe in $recipes) {
        $path=Get-RowadPackagingPath $Root $recipe.staged
        if (-not $files.ContainsKey($recipe.source) -or
            (Get-RowadPackagingHash $path) -ne $files[$recipe.source].sha256) {
            throw "Staged Docker recipe differs from tested source: $($recipe.source)"
        }
    }
}

function New-RowadSourceArchive([string] $Path, [string] $Repo, [hashtable] $Source) {
    $zip=[IO.Compression.ZipFile]::Open($Path,[IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($file in $Source.files) {
            $inputFile=Get-RowadPackagingPath $Repo ([string]$file.path)
            [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,$inputFile,
                [string]$file.path,[IO.Compression.CompressionLevel]::Fastest)
        }
    } finally { $zip.Dispose() }
    Assert-RowadSourceArchive $Path $Source
}

function Assert-RowadSourceArchive([string] $Path, [hashtable] $Source) {
    $zip=[IO.Compression.ZipFile]::OpenRead($Path)
    try {
        $expected=@{}; foreach ($file in $Source.files) { $expected[[string]$file.path]=$file }
        $seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
        foreach ($entry in $zip.Entries) {
            $name=$entry.FullName.Replace('\','/')
            if ($name.EndsWith('/')) { continue }
            if (-not $expected.ContainsKey($name) -or -not $seen.Add($name)) { throw "Unbound source archive file: $name" }
            $bytes=Get-RowadZipEntryBytes $zip $entry.FullName
            $hash=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
            if ($bytes.Length -ne $expected[$name].bytes -or $hash -ne $expected[$name].sha256) {
                throw "Source archive differs from tested source: $name"
            }
        }
        if ($seen.Count -ne $expected.Count) { throw 'Source archive omits tested source files.' }
    } finally { $zip.Dispose() }
}

function ConvertTo-RowadShellLiteral([string] $Value) {
    return "'" + $Value.Replace("'", "'\''") + "'"
}

function Invoke-RowadImageProbe {
    param([string] $Docker,[string] $Service,[string[]] $Arguments,[int] $TimeoutSeconds,
        [AllowNull()] [string] $InputText=$null,[string] $DockerContext='')
    $globalArgs=if ($DockerContext) { @('--context',$DockerContext) } else { @() }
    $name='rowad-package-' + $Service + '-' + [guid]::NewGuid().ToString('N')
    try {
        return Invoke-RowadPackagingCommand $Docker ($globalArgs + @('run','--name',$name) + $Arguments) $TimeoutSeconds $InputText
    } finally {
        # Killing a stalled CLI does not stop its daemon-side container. Clean
        # up only this uniquely named, disposable probe, even after timeouts.
        try {
            $remaining=(Invoke-RowadPackagingCommand $Docker ($globalArgs + @('container','ls','--all',
                '--filter',"name=^/$name$",'--format','{{.Names}}')) 15).Trim()
            if ($remaining) {
                if ($remaining -ne $name) { throw 'Unexpected probe name.' }
                $null=Invoke-RowadPackagingCommand $Docker ($globalArgs + @('container','rm','--force',$name)) 15
            }
        }
        catch { Write-Warning "Inspect disposable probe $name; automatic cleanup could not be confirmed." }
    }
}

function Test-RowadPackagedImages {
    param([string] $Docker, [string] $Context, [hashtable] $BuildManifest,
        [string] $AppImage, [string] $WebImage,[string] $DockerContext='')
    if ($AppImage -notmatch '^sha256:[a-f0-9]{64}$' -or $WebImage -notmatch '^sha256:[a-f0-9]{64}$') {
        throw 'Runtime probes require immutable locally inspected image IDs.'
    }
    $base=@('--rm','--pull','never','--network','none','--read-only','--cap-drop','ALL',
        '--security-opt','no-new-privileges:true')
    $jar=[IO.Compression.ZipFile]::OpenRead((Join-Path $Context 'backend/rowad-backend.jar'))
    try { $font=[Convert]::ToBase64String((Get-RowadZipEntryBytes $jar 'BOOT-INF/classes/documents/templates/v1/Almarai-Regular.ttf')) }
    finally { $jar.Dispose() }
    $html='<!doctype html><html lang="ar" dir="rtl"><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src ''none''; font-src data:; style-src ''unsafe-inline''"><style>' +
        '@font-face{font-family:Almarai;src:url(data:font/ttf;base64,' + $font + ')}@page{size:A4;margin:15mm}body{font-family:Almarai}</style></head><body><p>رواد اختبار التغليف 114</p></body></html>'
    $appHash=Get-RowadPackagingHash (Join-Path $Context 'backend/rowad-backend.jar')
    $rendererHash=Get-RowadPackagingHash (Join-Path $Context 'backend/rowad-renderer.jar')
    $script=@'
set -euo pipefail
printf '%s  %s\n' '__APP_HASH__' /opt/rowad/rowad-backend.jar '__RENDERER_HASH__' /opt/rowad/rowad-renderer.jar | sha256sum -c >/dev/null
test -d "$PLAYWRIGHT_DRIVER_DIR"
browser="$(find "$PLAYWRIGHT_BROWSERS_PATH" -type f \( -name headless_shell -o -name chrome-headless-shell \) -executable -print -quit)"
test -n "$browser"
printf 'browserSha256=%s\n' "$(sha256sum "$browser" | cut -d ' ' -f 1)"
"$browser" --version
output="$(mktemp -u /tmp/rowad-package-XXXXXX.pdf)"
trap 'rm -f "$output"' EXIT
java -Xms32m -Xmx128m -jar /opt/rowad/rowad-renderer.jar "$output"
test "$(head -c 5 "$output")" = '%PDF-'
test -s "$output"
printf 'ROWAD_APP_RUNTIME_OK\n'
'@
    $script=$script.Replace('__APP_HASH__',$appHash).Replace('__RENDERER_HASH__',$rendererHash).Replace("`r`n","`n")
    $appOutput=Invoke-RowadImageProbe $Docker 'app' ($base + @('-i','--user','10001:10001',
        '--tmpfs','/tmp:rw,nosuid,nodev,size=256m','--shm-size','256m','--entrypoint','bash',$AppImage,'-ec',$script)) 150 $html $DockerContext
    if ($appOutput -notmatch '(?m)^ROWAD_APP_RUNTIME_OK\s*$' -or
        $appOutput -notmatch '(?m)^browserSha256=([a-f0-9]{64})\s*$') {
        throw 'Packaged app failed its offline browser/PDF smoke test.'
    }
    $browserHash=[regex]::Match($appOutput,'(?m)^browserSha256=([a-f0-9]{64})\s*$').Groups[1].Value
    $checks=[Text.StringBuilder]::new()
    $assetCount=0
    foreach ($file in $BuildManifest.artifacts) {
        if ($file.path.StartsWith('web/')) {
            $relative=$file.path.Substring(4)
            [void](Get-RowadPackagingPath $Context ([string]$file.path))
            [void]$checks.AppendLine("printf '%s  %s\n' '$($file.sha256)' $(ConvertTo-RowadShellLiteral ('/usr/share/nginx/html/' + $relative)) | sha256sum -c >/dev/null")
            $assetCount++
        }
    }
    if (-not $assetCount) { throw 'No frontend assets were bound to the image test.' }
    $proxyHash=Get-RowadPackagingHash (Join-Path $Context 'deployment/production.conf')
    [void]$checks.AppendLine("printf '%s  %s\n' '$proxyHash' /etc/nginx/conf.d/default.conf | sha256sum -c >/dev/null")
    [void]$checks.AppendLine("printf 'ROWAD_WEB_RUNTIME_OK\n'")
    $webOutput=Invoke-RowadImageProbe $Docker 'web' ($base + @('--user','101:101','--entrypoint','sh',
        $WebImage,'-ec',("set -eu`n" + $checks.ToString().Replace("`r`n","`n")))) 60 $null $DockerContext
    if ($webOutput -notmatch '(?m)^ROWAD_WEB_RUNTIME_OK\s*$') { throw 'Packaged web assets failed offline image verification.' }
    return @(
        @{service='app';imageId=$AppImage;status='PASS';network='none';browserSha256=$browserHash;pdfRendered=$true
            backendSha256=$appHash;rendererSha256=$rendererHash}
        @{service='web';imageId=$WebImage;status='PASS';network='none';verifiedAssetCount=$assetCount;proxySha256=$proxyHash}
    )
}
