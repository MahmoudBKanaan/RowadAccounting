# Dot-source only. No Docker or production mutation occurs here.
function Assert-RowadUpdateLocalPath([string] $Path, [string] $Label) {
    if (-not [IO.Path]::IsPathFullyQualified($Path) -or $Path -notmatch '^[A-Za-z]:\\' -or
        $Path -match '(?i)(onedrive|dropbox|google drive|icloud|\\\\)') {
        throw "$Label must be an absolute local non-cloud Windows path."
    }
    $full = [IO.Path]::GetFullPath($Path).TrimEnd('\')
    if ($full -ceq [IO.Path]::GetPathRoot($Path).TrimEnd('\')) {
        throw "$Label cannot be a drive root."
    }
    $cursor = $full
    while ($cursor -and (Test-Path -LiteralPath $cursor)) {
        if ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw "$Label traverses a reparse point."
        }
        $parent = Split-Path -Parent $cursor
        if (-not $parent -or $parent -eq $cursor) { break }
        $cursor = $parent
    }
    return $full
}

function Get-RowadVerifiedUpdateBundle([string] $BundlePath) {
    $root = Assert-RowadUpdateLocalPath $BundlePath 'Release bundle'
    if (-not (Test-Path -LiteralPath $root -PathType Container)) { throw 'Release bundle is missing.' }
    $manifestPath = Join-Path $root 'manifest.json'
    if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { throw 'Release manifest is missing.' }
    if ((Get-Item -LiteralPath $manifestPath -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'Release manifest cannot be a linked file.'
    }
    $manifestHash = (Get-FileHash -LiteralPath $manifestPath -Algorithm SHA256).Hash.ToLowerInvariant()
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable
    if (@(Get-ChildItem -LiteralPath $root -Directory -Recurse -Force |
        Where-Object { $_.Attributes -band [IO.FileAttributes]::ReparsePoint }).Count -ne 0) {
        throw 'Release contains a linked directory.'
    }
    if ($manifest.manifestVersion -ne 2 -or $manifest.status -ne 'FINAL_PENDING_APPROVAL' -or
        $manifest.targetPlatform -ne 'linux/amd64' -or @($manifest.missingFinal).Count -ne 0 -or
        $manifest.businessDataIncluded -ne $false -or $manifest.productionSecretsIncluded -ne $false -or
        $manifest.dataBackup -ne $false -or $manifest.releaseId -notmatch '^[A-Za-z0-9][A-Za-z0-9._-]{1,63}$') {
        throw 'Release is not a complete final-format offline bundle.'
    }
    $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($item in $manifest.artifacts) {
        $relative = [string]$item.path
        if (-not $relative -or $relative.StartsWith('/') -or $relative.Contains('\') -or
            $relative -match '[:\x00-\x1f]|(^|/)\.\.?(/|$)' -or -not $seen.Add($relative)) {
            throw 'Release contains an invalid or duplicate artifact path.'
        }
        $file = [IO.Path]::GetFullPath((Join-Path $root ($relative.Replace('/', '\'))))
        if (-not $file.StartsWith($root + '\', [StringComparison]::OrdinalIgnoreCase) -or
            -not (Test-Path -LiteralPath $file -PathType Leaf) -or
            ((Get-Item -LiteralPath $file -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) -or
            (Get-Item -LiteralPath $file).Length -ne [long]$item.bytes -or
            (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant() -ne [string]$item.sha256) {
            throw "Release artifact failed integrity verification: $relative"
        }
    }
    foreach ($required in $manifest.requiredInventory) {
        if (-not $seen.Contains([string]$required)) { throw 'Release required inventory is incomplete.' }
    }
    $actual = @(Get-ChildItem -LiteralPath $root -File -Recurse -Force | ForEach-Object {
        if ($_.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Release contains a linked artifact.' }
        [IO.Path]::GetRelativePath($root, $_.FullName).Replace('\','/')
    } | Where-Object { $_ -ne 'manifest.json' })
    if ($actual.Count -ne $seen.Count -or @($actual | Where-Object { -not $seen.Contains($_) }).Count) {
        throw 'Release contains unmanifested or missing files.'
    }
    $itemsByPath = @{}
    foreach ($item in $manifest.artifacts) { $itemsByPath[[string]$item.path] = $item }
    $images = @($manifest.images)
    if ($images.Count -ne 4 -or @($images.service | Select-Object -Unique).Count -ne 4) {
        throw 'Release must contain exactly four distinct images.'
    }
    foreach ($image in $images) {
        $archiveEntry = $itemsByPath[[string]$image.archive]
        if (-not $archiveEntry) { throw "Release image archive is unlisted: $($image.service)" }
        if ($image.service -notin @('app','web','db','maintenance') -or
            $image.platform -ne 'linux/amd64' -or
            $image.imageId -notmatch '^sha256:[a-f0-9]{64}$' -or
            $image.pinnedReference -notmatch '^[a-z0-9][a-z0-9./:_-]*@sha256:[a-f0-9]{64}$' -or
            $image.archive -ne "images/$($image.service).tar" -or
            -not $seen.Contains([string]$image.archive) -or
            $image.archiveSha256 -cne $archiveEntry.sha256 -or
            [long]$image.archiveBytes -ne [long]$archiveEntry.bytes) {
            throw "Release image inventory is invalid: $($image.service)"
        }
    }
    if ($manifest.ContainsKey('offlineImages')) {
        foreach ($helper in @('Packaging-Contract.ps1','Offline-Images.ps1')) {
            . (Join-Path $PSScriptRoot $helper)
        }
        Assert-RowadOfflineProof $manifest $root (Join-Path $root 'inventory/deployment/compose.yaml')
    }
    return [pscustomobject]@{ Root = $root; Hash = $manifestHash; Manifest = $manifest }
}

function ConvertTo-RowadMigrationVersion([string] $Path) {
    $value = [regex]::Match($Path, '/V([0-9_.]+)__').Groups[1].Value.Replace('_','.')
    if (-not $value -or $value -notmatch '^[0-9]+(\.[0-9]+){0,3}$') {
        throw 'Migration version is not a supported numeric sequence.'
    }
    if ($value -notmatch '\.') { $value += '.0' }
    return [version]$value
}

function Assert-RowadUpdatePair($Current, $Candidate) {
    $old = $Current.Manifest
    $new = $Candidate.Manifest
    if ($old.releaseId -eq $new.releaseId -or $Current.Hash -eq $Candidate.Hash) {
        throw 'Candidate is not a distinct new release.'
    }
    $oldDb = @($old.images | Where-Object service -eq 'db')
    $newDb = @($new.images | Where-Object service -eq 'db')
    if ($oldDb.Count -ne 1 -or $newDb.Count -ne 1 -or
        $oldDb[0].pinnedReference -cne $newDb[0].pinnedReference -or
        $oldDb[0].imageId -cne $newDb[0].imageId) {
        throw 'Database image changed; PostgreSQL upgrades require a separate reviewed procedure.'
    }
    # Callers pass bundle objects from Get-RowadVerifiedUpdateBundle; use the
    # artifact inventory itself, never a migration filename inferred from SQL.
    $oldFiles = @{}
    foreach ($entry in $old.artifacts) { $oldFiles[[string]$entry.path] = [string]$entry.sha256 }
    $newFiles = @{}
    foreach ($entry in $new.artifacts) { $newFiles[[string]$entry.path] = [string]$entry.sha256 }
    $prefix = 'inventory/backend/src/main/resources/db/migration/'
    $oldMigrations = @($oldFiles.Keys | Where-Object { $_.StartsWith($prefix) -and $_ -match '/V[0-9_.]+__[^/]+\.sql$' })
    $newMigrations = @($newFiles.Keys | Where-Object { $_.StartsWith($prefix) -and $_ -match '/V[0-9_.]+__[^/]+\.sql$' })
    if ($oldMigrations.Count -eq 0 -or $newMigrations.Count -lt $oldMigrations.Count) {
        throw 'Candidate migration inventory is incomplete.'
    }
    foreach ($path in $oldMigrations) {
        if (-not $newFiles.ContainsKey($path) -or $newFiles[$path] -cne $oldFiles[$path]) {
            throw "Released migration changed or disappeared: $path"
        }
    }
    $oldVersions = @($oldMigrations | ForEach-Object { ConvertTo-RowadMigrationVersion $_ })
    $highestOld = @($oldVersions | Sort-Object -Descending)[0]
    $newVersionKeys = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($path in $newMigrations) {
        $version = ConvertTo-RowadMigrationVersion $path
        if (-not $newVersionKeys.Add($version.ToString())) {
            throw 'Candidate has duplicate migration versions.'
        }
        if (-not $oldFiles.ContainsKey($path) -and $version -le $highestOld) {
            throw 'Candidate adds an out-of-order migration at or below the installed history.'
        }
    }
    $oldKb = 'inventory/docs/KNOWLEDGE_BASE.md'
    if (-not $oldFiles.ContainsKey($oldKb) -or -not $newFiles.ContainsKey($oldKb) -or
        $oldFiles[$oldKb] -cne $newFiles[$oldKb]) {
        throw 'Frozen KB changed; obtain and record an explicit source decision before upgrading.'
    }
    return [pscustomobject]@{ CurrentReleaseId = $old.releaseId
        CandidateReleaseId = $new.releaseId
        ExistingMigrationCount = $oldMigrations.Count
        CandidateMigrationCount = $newMigrations.Count
        DatabaseImage = $oldDb[0].pinnedReference }
}
