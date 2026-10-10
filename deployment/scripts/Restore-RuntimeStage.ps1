[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $ConfigPath,
    [Parameter(Mandatory)] [ValidatePattern('^[a-f0-9]{64}$')] [string] $SnapshotId,
    [Parameter(Mandatory)] [string] $Destination,
    [Parameter(Mandatory)] [string] $ConfirmSnapshotId,
    [Parameter(Mandatory)] [string] $ConfirmDestination
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Recovery-FileInventory.ps1')
. (Join-Path $PSScriptRoot 'Restore-BusinessState.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')
. (Join-Path $PSScriptRoot 'Recovery-Failure.ps1')

function Assert-ExactFile([string] $Path, [string] $Sha, [long] $Bytes = -1) {
    if ($Sha -notmatch '^[a-f0-9]{64}$' -or
        -not (Test-Path -LiteralPath $Path -PathType Leaf) -or
        (Get-Item -LiteralPath $Path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint -or
        ($Bytes -ge 0 -and (Get-Item -LiteralPath $Path).Length -ne $Bytes) -or
        (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() -ne $Sha) {
        throw 'A staged recovery or release file differs from its approved hash.'
    }
}
function Assert-Command([string] $Step) {
    if ($LASTEXITCODE -ne 0) {
        $failure = [InvalidOperationException]::new('Recovery native step failed; the isolated restore remains closed.')
        $failure.Data['RowadNativeExitCode'] = $LASTEXITCODE
        throw $failure
    }
}
function Get-StageFile([string] $Relative) {
    if ($Relative -match '(^|[\\/])\.\.?(?:[\\/]|$)|:|^[\\/]' -or
        $Relative -notmatch '^[A-Za-z0-9._/\\-]+$') {
        throw 'Unsafe staged recovery path.'
    }
    $path = [IO.Path]::GetFullPath((Join-Path $target ($Relative.Replace('/','\'))))
    if (-not $path.StartsWith($target + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Staged recovery path escaped its isolated root.'
    }
    $cursor = Split-Path -Parent $path
    while ($cursor -and $cursor.StartsWith($target, [StringComparison]::OrdinalIgnoreCase)) {
        if ((Test-Path -LiteralPath $cursor) -and
            ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Staged recovery path traverses a reparse point.'
        }
        if ($cursor -eq $target) { break }
        $cursor = Split-Path -Parent $cursor
    }
    return $path
}
function Copy-Protected([string] $Source, [string] $Target, [string] $Sha, [long] $Bytes) {
    Assert-ExactFile $Source $Sha $Bytes
    $parent = Split-Path -Parent $Target
    $root = Join-Path $target 'runtime'
    $parts = [Collections.Generic.List[string]]::new()
    $cursor = $parent
    while ($cursor -and -not $cursor.Equals($target, [StringComparison]::OrdinalIgnoreCase)) {
        $parts.Insert(0, $cursor)
        $cursor = Split-Path -Parent $cursor
    }
    if (-not $cursor.Equals($target, [StringComparison]::OrdinalIgnoreCase) -or
        -not $parent.StartsWith($root + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Protected output escaped the isolated runtime root.'
    }
    foreach ($directory in $parts) { New-RowadProtectedDirectory $directory }
    if (Test-Path -LiteralPath $Target) { throw 'Refusing to overwrite a restored runtime file.' }
    [IO.File]::Copy($Source, $Target, $false)
    Assert-RowadProtectedFile $Target
    Assert-ExactFile $Target $Sha $Bytes
}
function Set-IsolatedAcl([string] $Path, [bool] $Directory) {
    $full = [IO.Path]::GetFullPath($Path)
    if (-not $full.StartsWith($target + '\uploads\',
            [StringComparison]::OrdinalIgnoreCase) -and
        -not $full.Equals((Join-Path $target 'uploads'),
            [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Permission repair escaped the isolated uploads root.'
    }
    if (-not (Test-Path -LiteralPath $full -PathType $(if ($Directory) { 'Container' } else { 'Leaf' })) -or
        (Get-Item -LiteralPath $full -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'Restored upload path is missing or linked.'
    }
    $acl = Get-Acl -LiteralPath $full
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($entry in @($acl.Access)) { [void]$acl.RemoveAccessRuleAll($entry) }
    $inherit = if ($Directory) { 'ContainerInherit,ObjectInherit' } else { 'None' }
    foreach ($identity in @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
            'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators') | Select-Object -Unique) {
        $rule = [Security.AccessControl.FileSystemAccessRule]::new(
            $identity, 'FullControl', $inherit, 'None', 'Allow')
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $full -AclObject $acl
    if ($Directory) { Assert-RowadProtectedDirectory $full }
    else { Assert-RowadProtectedFile $full }
}

$run = $null; $mutex = $null; $recoveryStep = 'preflight'
try {
    $run = Start-RowadRecoveryRun -Operation restore-runtime
if ($ConfirmSnapshotId -cne $SnapshotId) { throw 'Confirm the exact snapshot ID.' }
$target = [IO.Path]::GetFullPath($Destination).TrimEnd('\')
if (-not $target.Equals([IO.Path]::GetFullPath($ConfirmDestination).TrimEnd('\'),
        [StringComparison]::OrdinalIgnoreCase) -or
    $target -notmatch '^C:\\RowadData\\restore-staging\\[A-Za-z0-9][A-Za-z0-9_-]{7,63}$' -or
    [IO.Path]::GetFullPath($ConfigPath) -ne 'C:\RowadData\config\backup-run.json') {
    throw 'Use the exact staged destination and protected production backup config.'
}
[void](Assert-RowadLocalBackupPath $target 'Restore destination')
Assert-RowadProtectedDirectory $target
Assert-RowadProtectedFile $ConfigPath
$config = Get-Content -LiteralPath $ConfigPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
if ($config.expectedWindowsIdentity -ne [Security.Principal.WindowsIdentity]::GetCurrent().Name) {
    throw 'Restore requires the approved host/backup account.'
}
Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'recovery-context.json') -Value @{
    schemaVersion=1; snapshotId=$SnapshotId; destination=$target
    liveSourceMayBeReplaced=$false; retryRequiresOperatorReview=$true
}
$mutex = Enter-RowadMaintenanceMutex
    $recoveryStep = 'validate-recovery-selection'
    $identityMarker = Assert-RowadInstallationIdentity -Mode Configuration
    $activePath = 'C:\RowadData\status\restore-active.json'
    Assert-RowadProtectedFile $activePath
    $active = Get-Content -LiteralPath $activePath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    if ($active.schemaVersion -ne 1 -or $active.state -ne 'STAGED' -or
        $active.snapshotId -ne $SnapshotId -or $active.destination -ne $target -or
        $active.appWriterMustRemainStopped -ne $true -or
        $active.runId -notmatch '^[a-f0-9]{32}$' -or
        $active.newDatabaseVolume -notmatch '^rowad_restore_[a-f0-9]{12}_[a-f0-9]{8}$') {
        throw 'No matching write-blocked restore selection exists.'
    }
    $apps = @(& docker ps --filter 'label=com.docker.compose.project=rowad' `
        --filter 'label=com.docker.compose.service=app' --format '{{.ID}}')
    Assert-Command 'Inspect surviving app writers'
    if ($apps.Count -ne 0) { throw 'A surviving application writer is running.' }
    $selectionPath = "C:\RowadData\runs\restore-stage-$($active.runId)\restore-selection.json"
    Assert-RowadProtectedFile $selectionPath
    $selection = Get-Content -LiteralPath $selectionPath -Raw |
        ConvertFrom-Json -AsHashtable -DateKind String
    if ($selection.state -ne 'STAGED' -or $selection.snapshotId -ne $SnapshotId -or
        $selection.destination -ne $target -or
        $selection.newDatabaseVolume -ne $active.newDatabaseVolume -or
        $selection.cutoverPerformed -ne $false -or
        $selection.generationId -notmatch '^dump-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{8}$') {
        throw 'Staged restore selection differs from the active lease.'
    }
    $generation = [string]$selection.generationId
    $bundle = Assert-RowadLocalBackupPath ([string]$config.releaseBundlePath) 'Release bundle'
    if (-not (Test-Path -LiteralPath $bundle -PathType Container) -or
        (Get-Item -LiteralPath $bundle -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'Matching offline release bundle is missing or linked.'
    }
    $releasePath = Join-Path $bundle 'manifest.json'
    Assert-ExactFile $releasePath ([string]$selection.releaseManifestSha256)
    $release = Get-Content -LiteralPath $releasePath -Raw | ConvertFrom-Json -AsHashtable
    if ($release.manifestVersion -ne 2 -or $release.status -ne 'FINAL_PENDING_APPROVAL' -or
        $release.targetPlatform -ne 'linux/amd64' -or
        $release.releaseId -ne $selection.releaseId -or @($release.images).Count -ne 4) {
        throw 'Selected offline release identity is not complete.'
    }
    $manifestPath = Get-StageFile "staging/$generation/recovery-manifest.json"
    $manifest = Get-Content -LiteralPath $manifestPath -Raw |
        ConvertFrom-Json -AsHashtable -DateKind String
    Assert-RowadRecoveryInstallationIdentity -Manifest $manifest -Marker $identityMarker
    $dump = Get-StageFile "staging/$generation.dump"
    Assert-ExactFile $dump ([string]$manifest.database.dumpSha256) ([long]$manifest.database.dumpBytes)
    if ($manifest.schemaVersion -ne 2 -or $manifest.generationId -ne $generation -or
        $manifest.sourceCutoffUtc -ne $selection.sourceCutoffUtc -or
        $manifest.offlineRelease.manifestSha256 -ne $selection.releaseManifestSha256 -or
        $manifest.database.migrationVersion -notmatch '^[0-9]+$' -or
        $manifest.finalizedFiles.uniqueCount -lt 0 -or
        $manifest.protectedConfiguration.Count -lt 10) {
        throw 'Recovery manifest is incomplete or differs from the staged selection.'
    }
    $verifiedInventory = Assert-RowadRecoveryFileInventory -Manifest $manifest -ResolveFile { param($p) Get-StageFile $p.TrimStart('/') }
    $runtimeManifest = Join-Path $bundle 'runtime\manifest.json'
    $runtimeArtifact = @($release.artifacts | Where-Object path -eq 'runtime/manifest.json')
    if ($runtimeArtifact.Count -ne 1) { throw 'Runtime release manifest is not inventoried.' }
    Assert-ExactFile $runtimeManifest ([string]$runtimeArtifact[0].sha256) `
        ([long]$runtimeArtifact[0].bytes)
    $runtime = Get-Content -LiteralPath $runtimeManifest -Raw | ConvertFrom-Json -AsHashtable
    if ([string]$runtime.schema.latestVersion -ne [string]$manifest.database.migrationVersion) {
        throw 'Release and restored schema versions differ; no migration is allowed.'
    }
    $imageMap = @{}
    foreach ($image in $release.images) {
        if ($image.service -notin @('app','web','db','maintenance') -or
            $imageMap.ContainsKey([string]$image.service) -or
            $image.archive -ne "images/$($image.service).tar" -or
            $image.platform -ne 'linux/amd64' -or
            $image.imageId -notmatch '^sha256:[a-f0-9]{64}$' -or
            $image.pinnedReference -notmatch '@sha256:[a-f0-9]{64}$') {
            throw 'Offline image identity is invalid.'
        }
        $archive = Join-Path $bundle ($image.archive.Replace('/','\'))
        Assert-ExactFile $archive ([string]$image.archiveSha256) ([long]$image.archiveBytes)
        $recorded = @($manifest.offlineRelease.imageIdentities |
            Where-Object service -eq $image.service)
        if ($recorded.Count -ne 1 -or
            $recorded[0].pinnedReference -ne $image.pinnedReference -or
            $recorded[0].archiveSha256 -ne $image.archiveSha256) {
            throw 'Recovery image differs from its release archive.'
        }
        $imageMap[[string]$image.service] = $image
    }
    if ($imageMap.Count -ne 4) { throw 'Release image set is incomplete.' }
    $dumpRecordPath = Get-StageFile "staging/$generation.recovery.json"
    Assert-ExactFile $dumpRecordPath ([string]$manifest.database.dumpStageRecordSha256)
    $dumpRecord = Get-Content -LiteralPath $dumpRecordPath -Raw |
        ConvertFrom-Json -AsHashtable -DateKind String
    if ([string]$dumpRecord.databaseMajor -ne '17' -or
        [string]$dumpRecord.migrationVersion -ne [string]$manifest.database.migrationVersion -or
        $dumpRecord.dumpSha256 -ne $manifest.database.dumpSha256) {
        throw 'Dump client major, schema or archive checksum differs.'
    }
    $volume = [string]$active.newDatabaseVolume
    $volumeLabel = @(& docker volume inspect --format `
        '{{ index .Labels "rowad.restore.snapshot" }}' $volume)
    Assert-Command 'Inspect isolated restore volume'
    if ($volumeLabel.Count -ne 1 -or $volumeLabel[0] -ne $SnapshotId -or
        $volume -eq 'rowad_pgdata') {
        throw 'Restore database volume is not the selected isolated target.'
    }
    $published = Read-RowadBackupStatus -Root 'C:\RowadData'
    if ($published.lastSuccessfulSnapshotId -ne $SnapshotId -or
        $published.lastSuccessfulGenerationId -ne $generation) {
        throw 'Published recovery point changed after staging.'
    }
    Write-RowadRunState -Run $run -State RUNNING -Step validated-isolated-inputs

    # Import only the four hash-checked offline archives. No pull, build or app start.
    foreach ($image in $release.images) {
        $archive = Join-Path $bundle ($image.archive.Replace('/','\'))
        & docker image load --input $archive | Out-Null
        Assert-Command "Load $($image.service) image"
        $loaded = @(& docker image inspect $image.pinnedReference | ConvertFrom-Json)
        Assert-Command "Inspect $($image.service) image"
        if ($loaded.Count -ne 1 -or $loaded[0].Id -ne $image.imageId -or
            $loaded[0].Os -ne 'linux' -or $loaded[0].Architecture -ne 'amd64') {
            throw 'Loaded image differs from the approved offline archive.'
        }
    }
    Write-RowadRunState -Run $run -State RUNNING -Step offline-images-loaded

    # Copy only manifest-listed protected files into this isolated destination.
    $runtimeRoot = Join-Path $target 'runtime'
    if (Test-Path -LiteralPath $runtimeRoot) { throw 'Runtime restore output already exists.' }
    New-RowadProtectedDirectory $runtimeRoot
    $copied = 0
    foreach ($entry in $manifest.protectedConfiguration) {
        $relative = [string]$entry.path
        if ($relative -notmatch '^(config|secrets)/[A-Za-z0-9._/-]+$' -or
            $relative -match '(^|/)\.\.?(?:/|$)') {
            throw 'Unsafe protected configuration inventory entry.'
        }
        $source = Get-StageFile "staging/$generation/secure-config/$relative"
        $destination = Join-Path $runtimeRoot ($relative.Replace('/','\'))
        Copy-Protected $source $destination ([string]$entry.sha256) ([long]$entry.bytes)
        $copied++
    }
    $indexPath = Get-StageFile "staging/$generation/file-references.jsonl"
    Assert-ExactFile $indexPath ([string]$manifest.finalizedFiles.indexSha256)
    $uploadsRoot = Get-StageFile 'uploads/final'
    if ($manifest.finalizedFiles.uniqueCount -gt 0) {
        Set-IsolatedAcl (Join-Path $target 'uploads') $true
        Set-IsolatedAcl $uploadsRoot $true
    }
    $files = 0L
    foreach ($line in [IO.File]::ReadLines($indexPath)) {
        $reference = $line | ConvertFrom-Json -AsHashtable
        if ($reference.storageKey -notmatch '^[a-f0-9-]{36}$') {
            throw 'Restored file reference has an unsafe storage key.'
        }
        $blob = Get-StageFile "uploads/final/$($reference.storageKey)/blob"
        Assert-ExactFile $blob ([string]$reference.sha256) ([long]$reference.bytes)
        Set-IsolatedAcl (Split-Path -Parent $blob) $true
        Set-IsolatedAcl $blob $false
        $files++
    }
    if ($files -ne [long]$manifest.finalizedFiles.uniqueCount) {
        throw 'Finalized upload count differs from the recovery manifest.'
    }
    $adminSecret = Join-Path $runtimeRoot 'secrets\postgres-admin-password.txt'
    $backupSecret = Join-Path $runtimeRoot 'secrets\backup-db-password.txt'
    $appEnv = Join-Path $runtimeRoot 'secrets\app.env'
    foreach ($secret in @($adminSecret,$backupSecret,$appEnv)) { Assert-RowadProtectedFile $secret }
    $passwordText = [IO.File]::ReadAllText($appEnv)
    $migrationPassword = [regex]::Match($passwordText,
        '(?m)^ROWAD_DB_MIGRATION_PASSWORD=([^\r\n]+)$').Groups[1].Value
    $runtimePassword = [regex]::Match($passwordText,
        '(?m)^ROWAD_DB_RUNTIME_PASSWORD=([^\r\n]+)$').Groups[1].Value
    $backupPassword = [IO.File]::ReadAllText($backupSecret).Trim()
    if (@($migrationPassword,$runtimePassword,$backupPassword |
            Where-Object { $_ -notmatch '^[A-Za-z0-9!@#%+=_.-]{12,128}$' }).Count -ne 0) {
        throw 'Staged database role credentials are missing or unsafe.'
    }
    $passwordText = $null
    $dbImage = [string]$imageMap.db.pinnedReference
    $containerName = 'rowad-restore-' + $SnapshotId.Substring(0,12) + '-db'
    $existing = @(& docker ps -a --filter "name=^/$containerName$" --format '{{.ID}}')
    Assert-Command 'Inspect isolated database container name'
    if ($existing.Count -ne 0) { throw 'Isolated restore container already exists; inspect it before retrying.' }
    $mountVolume = "type=volume,src=$volume,dst=/var/lib/postgresql/data,volume-nocopy"
    & docker run --rm --pull never --network none --user 0:0 --cap-drop ALL `
        --log-driver json-file --log-opt max-size=10m --log-opt max-file=3 `
        --security-opt no-new-privileges --mount $mountVolume --entrypoint sh `
        $dbImage -c 'test -z "$(find /var/lib/postgresql/data -mindepth 1 -print -quit)"' | Out-Null
    Assert-Command 'Require empty isolated database volume'
    & docker run --rm --pull never --network none --user 0:0 --cap-drop ALL `
        --log-driver json-file --log-opt max-size=10m --log-opt max-file=3 `
        --cap-add CHOWN --security-opt no-new-privileges --mount $mountVolume `
        --entrypoint chown $dbImage 999:999 /var/lib/postgresql/data | Out-Null
    Assert-Command 'Prepare isolated database volume ownership'
    $adminMount = "type=bind,src=$adminSecret,dst=/run/secrets/postgres-admin-password,readonly"
    $dbId = @(& docker run --detach --pull never --network none `
        --log-driver json-file --log-opt max-size=10m --log-opt max-file=3 `
        --name $containerName --label "com.docker.compose.project=rowad-restore-$($SnapshotId.Substring(0,12))" `
        --label 'com.docker.compose.service=db' --label "rowad.restore.snapshot=$SnapshotId" `
        --user 999:999 --read-only --cap-drop ALL --security-opt no-new-privileges `
        --memory 768m --pids-limit 128 --tmpfs '/tmp:rw,nosuid,nodev,size=64m' `
        --tmpfs '/var/run/postgresql:rw,nosuid,nodev,size=16m,uid=999,gid=999,mode=0770' `
        --env POSTGRES_USER=postgres --env POSTGRES_DB=postgres `
        --env POSTGRES_PASSWORD_FILE=/run/secrets/postgres-admin-password `
        --mount $mountVolume --mount $adminMount $dbImage)
    Assert-Command 'Start isolated database container'
    if ($dbId.Count -ne 1 -or $dbId[0] -notmatch '^[a-f0-9]{64}$') {
        throw 'Isolated database container identity is unavailable.'
    }
    $dbId = $dbId[0]
    $ready = $false
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        & docker exec -u postgres $dbId pg_isready -h 127.0.0.1 -U postgres -d postgres *> $null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Seconds 1
    }
    if (-not $ready) { throw 'Isolated PostgreSQL did not become ready; live data remains untouched.' }
    $sql = @(
        "CREATE ROLE rowad_migrator LOGIN PASSWORD '$($migrationPassword.Replace("'", "''"))';"
        "CREATE ROLE rowad_runtime LOGIN PASSWORD '$($runtimePassword.Replace("'", "''"))';"
        "CREATE ROLE rowad_backup LOGIN PASSWORD '$($backupPassword.Replace("'", "''"))';"
        'GRANT pg_read_all_data TO rowad_backup;'
        'CREATE DATABASE rowad OWNER rowad_migrator;'
        'REVOKE ALL ON DATABASE rowad FROM PUBLIC;'
        'GRANT CONNECT ON DATABASE rowad TO rowad_runtime, rowad_backup;'
        '\connect rowad'
        'GRANT USAGE ON SCHEMA public TO rowad_runtime;'
    ) -join "`n"
    $sql | & docker exec -i -u postgres $dbId psql -X -q -v ON_ERROR_STOP=1 `
        -U postgres -d postgres | Out-Null
    $sql = $null; $migrationPassword = $null; $runtimePassword = $null; $backupPassword = $null
    Assert-Command 'Initialize restored database roles'
    & docker exec -u postgres $dbId pg_restore --version | Out-Null
    Assert-Command 'Check matching PostgreSQL restore client'
    $recoveryStep = 'restore-database-archive'
    Invoke-RowadArchiveRestore -Archive $dump -ContainerId $dbId
    $recoveryStep = 'verify-restored-database'
    $facts = @(& docker exec -u postgres $dbId psql -X -A -t -v ON_ERROR_STOP=1 `
        -U postgres -d rowad -F '|' -c `
        "SELECT (SELECT version FROM flyway_schema_history WHERE success=true ORDER BY installed_rank DESC LIMIT 1),(SELECT count(*) FROM flyway_schema_history WHERE success=false),(SELECT count(*) FROM company_settings),(SELECT count(*) FROM brand_asset),(SELECT count(*) FROM invoice),(SELECT count(*) FROM receipt)")
    Assert-Command 'Verify restored database facts'
    $expected = @([string]$manifest.database.migrationVersion,'0',
        [string]$manifest.database.companySettingsCount,
        [string]$manifest.database.brandAssetCount,
        [string]$manifest.database.invoiceCount,
        [string]$manifest.database.receiptCount) -join '|'
    if ($facts.Count -ne 1 -or $facts[0] -ne $expected) {
        throw 'Restored database schema or business counts differ from the recovery manifest.'
    }
    $queryRestored = { param($q)
        $output = & docker exec -u postgres $dbId psql -X -A -t -v ON_ERROR_STOP=1 -U postgres -d rowad -c $q | Out-String
        Assert-Command 'Independently reconstruct restored file references'
        return $output.Trim()
    }
    [void](Assert-RowadRestoredFileReferences -Query $queryRestored -Manifest $manifest -Records $verifiedInventory.Records)
    [void](Assert-RowadRestoredBusinessState -Query $queryRestored)
    # The database must remain inaccessible to the app until transient metadata,
    # independent hashes/invariants and number reconciliation are completed.
    & docker exec -u postgres $dbId psql -X -q -v ON_ERROR_STOP=1 -U postgres -d rowad `
        -c "UPDATE maintenance_state SET phase='RECOVERY',business_writes_blocked=true,lease_token=gen_random_uuid(),owner_id='windows-restore-runtime',heartbeat_at=clock_timestamp(),lease_expires_at=clock_timestamp()+interval '5 minutes',updated_at=clock_timestamp(),version=version+1 WHERE singleton_id=1" | Out-Null
    Assert-Command 'Block restored business writes'
    $record = [ordered]@{
        schemaVersion = 1; state = 'RUNTIME_RESTORED'; snapshotId = $SnapshotId
        sourceCutoffUtc = $selection.sourceCutoffUtc; generationId = $generation
        destination = $target; newDatabaseVolume = $volume; dbContainerId = $dbId
        releaseId = $release.releaseId; releaseManifestSha256 = $selection.releaseManifestSha256
        migrationVersion = [string]$manifest.database.migrationVersion
        protectedConfigFiles = $copied; verifiedFinalizedFiles = $files
        appStarted = $false; businessWritesBlocked = $true; cutoverPerformed = $false
        completedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    }
    Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'restore-runtime.json') -Value $record
    Write-RowadAtomicJson -Path $activePath -Value @{
        schemaVersion = 1; state = 'RUNTIME_RESTORED'; snapshotId = $SnapshotId
        destination = $target; runId = $active.runId
        runtimeRunId = $run.RunId; appWriterMustRemainStopped = $true
        newDatabaseVolume = $volume; dbContainerId = $dbId
        completedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    }
    Write-RowadRunState -Run $run -State VERIFIED -Step isolated-runtime-restored
    Write-Output 'تمت استعادة قاعدة وملفات معزولة؛ بقي التطبيق مغلقاً والكتابة محظورة. يلزم فحص الاستعادة وتسوية الأرقام قبل أي تحويل.'
} catch {
    if ($run) {
        try { Write-RowadRecoveryFailure -Run $run -ErrorRecord $_ -Step $recoveryStep }
        catch { Write-Warning 'Could not persist protected recovery failure diagnostics.' }
    }
    throw
} finally {
    Exit-RowadMaintenanceMutex $mutex
}
