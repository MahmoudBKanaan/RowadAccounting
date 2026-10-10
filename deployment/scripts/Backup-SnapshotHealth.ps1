. (Join-Path $PSScriptRoot 'Recovery-FileInventory.ps1')
# Dot-source after common.ps1. Restore every snapshot byte into an isolated host
# directory and compare the recovery manifest before publishing a new winner.
function Assert-RowadSnapshotArchiveIntegrity {
    param([Parameter(Mandatory)] [object] $Manifest,
          [Parameter(Mandatory)] [scriptblock] $ResolveFile)
    $g = [string]$Manifest.generationId
    if ($Manifest.schemaVersion -ne 2 -or $g -notmatch '^dump-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{8}$' -or
        $Manifest.restoreTransientMetadata.script -ne 'restore-transient-metadata.sql') {
        throw 'Restored archive integrity metadata is invalid.'
    }
    foreach ($pair in @(@("/staging/$g.dump",$Manifest.database.dumpSha256),
            @("/staging/$g.list",$Manifest.database.listSha256),
            @("/staging/$g.metadata",$Manifest.database.metadataSha256),
            @("/staging/$g.recovery.json",$Manifest.database.dumpStageRecordSha256),
            @("/staging/$g/file-references.jsonl",$Manifest.finalizedFiles.indexSha256),
            @("/staging/$g/restore-transient-metadata.sql",$Manifest.restoreTransientMetadata.sha256))) {
        $file = & $ResolveFile $pair[0]
        if ($pair[1] -notmatch '^[a-f0-9]{64}$' -or
            (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant() -ne $pair[1]) {
            throw 'Restored database archive or recovery metadata failed its SHA-256 check.'
        }
    }
    $dump = & $ResolveFile "/staging/$g.dump"
    if ((Get-Item -LiteralPath $dump).Length -ne [long]$Manifest.database.dumpBytes) {
        throw 'Restored database archive length differs from its manifest.'
    }
    $header = [byte[]]::new(5)
    $stream = [IO.File]::OpenRead($dump)
    try {
        if ($stream.Read($header, 0, 5) -ne 5 -or [Text.Encoding]::ASCII.GetString($header) -ne 'PGDMP') {
            throw 'Restored database archive has no PostgreSQL custom-format header.'
        }
    } finally { $stream.Dispose() }
    return $dump
}

function Test-RowadIsolatedDatabaseArchive {
    param(
        [Parameter(Mandatory)] [string] $Dump,
        [Parameter(Mandatory)] [string] $ImageReference,
        [Parameter(Mandatory)] [string] $RunId,
        [Parameter(Mandatory)] [string] $ExpectedFacts,
        [Parameter(Mandatory)] [object] $Manifest,
        [Parameter(Mandatory)] [AllowEmptyCollection()] [object[]] $Records
    )
    if ($ImageReference -notmatch '^postgres@sha256:[a-f0-9]{64}$' -or
        $RunId -notmatch '^[a-z0-9-]{8,100}$' -or
        -not (Test-Path -LiteralPath $Dump -PathType Leaf)) {
        throw 'Isolated database health inputs are invalid.'
    }
    $healthName = 'rowad-backup-health-' + [guid]::NewGuid().ToString('N').Substring(0, 16)
    $healthId = $null
    try {
        $started = @(& docker run -d --rm --pull never --network none `
            --log-driver json-file --log-opt max-size=10m --log-opt max-file=3 `
            --memory 768m --pids-limit 128 --security-opt no-new-privileges `
            --name $healthName --label "rowad.backup.health=$RunId" `
            --env POSTGRES_HOST_AUTH_METHOD=trust `
            --mount "type=bind,src=$Dump,dst=/restore.dump,readonly" $ImageReference)
        if ($LASTEXITCODE -ne 0 -or $started.Count -ne 1 -or
            $started[0] -notmatch '^[a-f0-9]{64}$') {
            throw 'Could not start the isolated PostgreSQL restore check.'
        }
        $healthId = [string]$started[0]
        $deadline = [DateTimeOffset]::UtcNow.AddMinutes(2)
        do {
            # The official image starts a temporary server during initdb. Wait
            # until PID 1 is the final postgres process before accepting readiness.
            & docker exec -u postgres $healthId sh -c 'test "$(cat /proc/1/comm)" = postgres && pg_isready -U postgres -d postgres' *> $null
            if ($LASTEXITCODE -eq 0) { break }
            Start-Sleep -Seconds 2
        } while ([DateTimeOffset]::UtcNow -lt $deadline)
        if ($LASTEXITCODE -ne 0) { throw 'Isolated PostgreSQL did not become healthy.' }
        & docker exec -u postgres $healthId psql -X -v ON_ERROR_STOP=1 -d postgres `
            -c 'CREATE ROLE rowad_migrator; CREATE ROLE rowad_runtime; CREATE ROLE rowad_backup;' | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Could not prepare isolated restore roles.' }
        & docker exec -u postgres $healthId createdb -U postgres rowad_verify | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Could not create isolated restore database.' }
        & docker exec -u postgres $healthId pg_restore --single-transaction --exit-on-error `
            --no-owner -U postgres -d rowad_verify /restore.dump | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Database archive could not be restored in isolation.' }
        $sql = "SELECT (SELECT version FROM flyway_schema_history WHERE success=true " +
            "ORDER BY installed_rank DESC LIMIT 1)||'|'||(SELECT count(*) FROM company_settings)" +
            "||'|'||(SELECT count(*) FROM invoice)||'|'||(SELECT count(*) FROM receipt)"
        $facts = [string]((& docker exec -u postgres $healthId psql -X -A -t -v ON_ERROR_STOP=1 `
            -d rowad_verify -c $sql | Out-String).Trim())
        if ($LASTEXITCODE -ne 0 -or $facts -ne $ExpectedFacts) {
            throw 'Isolated restored database schema or core counts differ from the recovery manifest.'
        }
        $query = { param($sql)
            $output = & docker exec -u postgres $healthId psql -X -A -t -v ON_ERROR_STOP=1 -d rowad_verify -c $sql | Out-String
            if ($LASTEXITCODE -ne 0) { throw 'Independent restored file query failed.' }
            return $output.Trim()
        }
        [void](Assert-RowadRestoredFileReferences -Query $query -Manifest $Manifest -Records $Records)
    } finally {
        # The generated name is unique; inspect by name even if docker run returned an
        # unexpected response after creating the container.
        $identity = @(& docker inspect --format `
            '{{ index .Config.Labels "rowad.backup.health" }}|{{ .Name }}|{{ .Id }}' $healthName 2>$null)
        if ($LASTEXITCODE -eq 0) {
            if ($identity.Count -ne 1 -or $identity[0] -notmatch
                "^$([regex]::Escape($RunId))\|/$([regex]::Escape($healthName))\|[a-f0-9]{64}$") {
                throw 'Isolated health container identity changed; operator cleanup is required.'
            }
            & docker rm -f $healthName | Out-Null
            if ($LASTEXITCODE -ne 0) { throw 'Could not remove isolated health container.' }
        } elseif ($healthId) {
            throw 'Isolated health container disappeared before verified cleanup.'
        }
    }
}

function Invoke-RowadSnapshotHealth {
    param(
        [Parameter(Mandatory)] [string] $SnapshotId,
        [Parameter(Mandatory)] [string] $Generation,
        [Parameter(Mandatory)] [string] $RepositoryPath,
        [Parameter(Mandatory)] [string] $ImageReference,
        [Parameter(Mandatory)] [object] $Run,
        [switch] $KeepRestored
    )
    if ($SnapshotId -notmatch '^[a-f0-9]{64}$' -or
        $Generation -notmatch '^dump-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{8}$') {
        throw 'Snapshot health requires an exact snapshot and generation.'
    }
    $stageRoot = 'C:\RowadData\restore-staging'
    New-RowadProtectedDirectory $stageRoot
    $destination = Join-Path $stageRoot ('verify-' + $SnapshotId.Substring(0, 12) + '-' +
        [guid]::NewGuid().ToString('N').Substring(0, 8))
    if (Test-Path -LiteralPath $destination) { throw 'Isolated verification destination exists.' }
    New-RowadProtectedDirectory $destination
    $tool = Join-Path $PSScriptRoot 'Invoke-MaintenanceTool.ps1'
    try {
        & $tool -Operation Check -ImageReference $ImageReference -RepositoryPath $RepositoryPath | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Repository check failed.' }
        & $tool -Operation RestoreStage -ImageReference $ImageReference -RepositoryPath $RepositoryPath `
            -SnapshotId $SnapshotId -Destination $destination | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'The candidate snapshot could not be restored.' }

        function RestoredFile([string] $relative) {
            if ($relative -notmatch '^/(staging|uploads)/[A-Za-z0-9._/-]+$' -or
                $relative -match '(^|/)\.\.?(/|$)|:|\\') {
                throw 'Snapshot inventory contains an unsafe path.'
            }
            $file = [IO.Path]::GetFullPath((Join-Path $destination $relative.TrimStart('/').Replace('/','\')))
            if (-not $file.StartsWith($destination + '\', [StringComparison]::OrdinalIgnoreCase)) {
                throw 'Restored file escaped its isolated destination.'
            }
            $cursor = $file
            while ($cursor.StartsWith($destination, [StringComparison]::OrdinalIgnoreCase)) {
                if ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
                    throw 'Restored file traverses a reparse point.'
                }
                if ($cursor -eq $destination) { break }
                $cursor = Split-Path -Parent $cursor
            }
            if (-not (Test-Path -LiteralPath $file -PathType Leaf)) {
                throw 'Snapshot inventory contains a missing file.'
            }
            return $file
        }
        function Sha([string] $path) {
            return (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
        }
        $manifestPath = RestoredFile "/staging/$Generation/recovery-manifest.json"
        $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
        if ($manifest.schemaVersion -ne 2 -or $manifest.generationId -ne $Generation -or
            $manifest.database.dumpSha256 -notmatch '^[a-f0-9]{64}$') {
            throw 'Restored recovery manifest does not match the candidate generation.'
        }
        $inventory = Assert-RowadRecoveryFileInventory -Manifest $manifest -ResolveFile { param($p) RestoredFile $p }
        $included = @([IO.File]::ReadAllLines((RestoredFile "/staging/$Generation/include-files.txt"),
            [Text.Encoding]::UTF8) | Where-Object { $_ -ne '' })
        $unique = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        foreach ($relative in $included) {
            if (-not $unique.Add($relative)) { throw 'Duplicate snapshot inventory entry.' }
            [void](RestoredFile $relative)
        }
        $listed = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        $listing = @(& $tool -Operation SnapshotFiles -ImageReference $ImageReference `
            -RepositoryPath $RepositoryPath -SnapshotId $SnapshotId)
        if ($LASTEXITCODE -ne 0) { throw 'Restored snapshot file listing failed.' }
        foreach ($line in $listing) {
            $entry = $line | ConvertFrom-Json -AsHashtable -DateKind String
            if ($entry.struct_type -eq 'snapshot') { continue }
            if ($entry.struct_type -ne 'node' -or $entry.type -notin @('file','dir')) {
                throw 'Snapshot contains an unsupported recovery object.'
            }
            if ($entry.type -eq 'file' -and -not $listed.Add([string]$entry.path)) {
                throw 'Snapshot listing contains a duplicate file.'
            }
        }
        if ($listed.Count -ne $unique.Count) {
            throw 'Snapshot listing differs from the restored recovery inventory.'
        }
        foreach ($relative in $unique) {
            if (-not $listed.Contains($relative)) {
                throw 'Snapshot listing omitted a restored recovery file.'
            }
        }
        $dump = Assert-RowadSnapshotArchiveIntegrity -Manifest $manifest -ResolveFile { param($p) RestoredFile $p }
        $count = 0
        foreach ($line in [IO.File]::ReadLines((RestoredFile "/staging/$Generation/file-references.jsonl"))) {
            $reference = $line | ConvertFrom-Json -AsHashtable -DateKind String
            if ($reference.storageKey -notmatch '^[a-f0-9-]{36}$' -or
                $reference.sha256 -notmatch '^[a-f0-9]{64}$') {
                throw 'Restored referenced file index is invalid.'
            }
            $blob = RestoredFile "/uploads/final/$($reference.storageKey)/blob"
            if ((Get-Item -LiteralPath $blob).Length -ne [long]$reference.bytes -or
                (Sha $blob) -ne $reference.sha256) {
                throw 'A restored referenced file failed its SHA-256 check.'
            }
            $count++
        }
        if ($count -ne [long]$manifest.finalizedFiles.uniqueCount) {
            throw 'Restored referenced file count differs from the recovery manifest.'
        }
        foreach ($entry in $manifest.protectedConfiguration) {
            $file = RestoredFile "/staging/$Generation/secure-config/$($entry.path)"
            if ((Get-Item -LiteralPath $file).Length -ne [long]$entry.bytes -or
                (Sha $file) -ne $entry.sha256) {
                throw 'Restored protected configuration failed its SHA-256 check.'
            }
        }
        $databaseImage = @($manifest.offlineRelease.imageIdentities |
            Where-Object service -eq 'db')
        if ($databaseImage.Count -ne 1 -or
            $databaseImage[0].pinnedReference -notmatch '^postgres@sha256:[a-f0-9]{64}$') {
            throw 'Restored recovery manifest lacks one pinned PostgreSQL image.'
        }
        Test-RowadIsolatedDatabaseArchive -Dump $dump `
            -ImageReference $databaseImage[0].pinnedReference -RunId $Run.RunId `
            -ExpectedFacts "$($manifest.database.migrationVersion)|$($manifest.database.companySettingsCount)|$($manifest.database.invoiceCount)|$($manifest.database.receiptCount)" `
            -Manifest $manifest -Records $inventory.Records
        Write-RowadAtomicJson -Path (Join-Path $Run.RunDirectory 'snapshot-health.json') -Value @{
            schemaVersion = 2; state = 'VERIFIED'; recoveryManifestVersion = 2; snapshotId = $SnapshotId
            generationId = $Generation; sourceCutoffUtc = $manifest.sourceCutoffUtc
            checkedFileCount = $unique.Count; referencedFileCount = $count
            referenceTypes = $manifest.finalizedFiles.referenceTypes; referenceCounts = $manifest.finalizedFiles.referenceCounts
            archiveMetadataVerified = $true
            verification = 'RESTIC_CHECK_FULL_RESTORE_HASHES_AND_INDEPENDENT_DB_FILE_IDENTITIES'
            verifiedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
            isolatedCopyRetained = [bool]$KeepRestored
        }
        return $destination
    } finally {
        if (-not $KeepRestored -and (Test-Path -LiteralPath $destination -PathType Container)) {
            $resolved = [IO.Path]::GetFullPath((Resolve-Path -LiteralPath $destination).Path).TrimEnd('\')
            if ($resolved -notmatch '^C:\\RowadData\\restore-staging\\verify-[a-f0-9]{12}-[a-f0-9]{8}$') {
                throw 'Refusing unsafe verification cleanup target.'
            }
            Remove-Item -LiteralPath $resolved -Recurse -Force
        }
    }
}
