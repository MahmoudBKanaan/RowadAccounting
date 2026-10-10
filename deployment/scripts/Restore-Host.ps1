[CmdletBinding(DefaultParameterSetName = 'Prepare')]
param(
    [Parameter(Mandatory)] [ValidatePattern('^[a-f0-9]{64}$')] [string] $SnapshotId,
    [Parameter(Mandatory)] [string] $Destination,
    [Parameter(ParameterSetName = 'Prepare', Mandatory)] [switch] $Prepare,
    [Parameter(ParameterSetName = 'Prepare', Mandatory)] [string] $DecisionPath,
    [Parameter(ParameterSetName = 'Prepare', Mandatory)] [string] $RecoveryRecordPath,
    [Parameter(ParameterSetName = 'Activate', Mandatory)] [switch] $Activate,
    [Parameter(ParameterSetName = 'Activate', Mandatory)] [string] $ManagerName,
    [Parameter(ParameterSetName = 'Activate', Mandatory)] [string] $AcknowledgedCutoffUtc,
    [Parameter(ParameterSetName = 'Activate', Mandatory)] [string] $StartupConfigPath,
    [Parameter(ParameterSetName = 'Activate')] [switch] $RetryIncompleteTarget
)

# Manual missing-volume recovery. Every destructive operation is restricted to a
# freshly labeled restore volume or an absent production volume. No test business
# transactions are ever copied into the production database.
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Recovery-FileInventory.ps1')
. (Join-Path $PSScriptRoot 'Restore-BusinessState.ps1')
. (Join-Path $PSScriptRoot 'Restore-DrillScope.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')
. (Join-Path $PSScriptRoot 'Recovery-Failure.ps1')
. (Join-Path $PSScriptRoot 'Restore-NumberSequences.ps1')

$root = 'C:\RowadData'
$run = $null; $mutex = $null; $recoveryStep = 'preflight'
try {
    $run = Start-RowadRecoveryRun -Operation restore-host
$destinationFull = [IO.Path]::GetFullPath($Destination).TrimEnd('\')
$activePath = Join-Path $root 'status\restore-active.json'
$preparedPath = Join-Path $root 'status\restore-host-prepared.json'
$activationPath = Join-Path $root 'status\restore-host-activation.json'
$targetPath = Join-Path $root 'status\restore-host-target.json'
$compose = Join-Path $root 'config\release\compose.yaml'
$envFile = Join-Path $root 'config\release\production.env'
$project = 'rowad-restore-' + $SnapshotId.Substring(0, 12)
$override = Join-Path $destinationFull 'restore-compose.yaml'
$started = [DateTimeOffset]::UtcNow

function Say([string] $Message) {
    Write-Output ('[' + [DateTimeOffset]::UtcNow.ToString('u') + '] ' + $Message)
}
function Docker([string[]] $Arguments) {
    $result = @(& docker @Arguments 2>&1)
    if ($LASTEXITCODE -ne 0) {
        $failure = [InvalidOperationException]::new('Docker recovery step failed; inspect the protected recovery record.')
        $failure.Data['RowadNativeExitCode'] = $LASTEXITCODE
        throw $failure
    }
    return $result
}
function Compose([string[]] $Arguments) {
    return Docker (@('compose','--env-file',$envFile,'-p',$project,
        '-f',$compose,'-f',$override) + $Arguments)
}
function Sql([string] $DbId, [string] $Query) {
    return [string]((Docker @('exec','-u','postgres',$DbId,'psql','-X','-A','-t',
        '-v','ON_ERROR_STOP=1','-d','rowad','-c',$Query) | Out-String).Trim())
}
function DbId() {
    $id = [string]((Compose @('ps','-q','db') | Out-String).Trim())
    if ($id -notmatch '^[a-f0-9]{12,64}$') { throw 'Isolated restored DB is missing.' }
    $label = [string]((Docker @('inspect','--format',
        '{{ index .Config.Labels "com.docker.compose.project" }}|{{ index .Config.Labels "com.docker.compose.service" }}',$id) | Out-String).Trim())
    if ($label -ne "$project|db") { throw 'Isolated DB label differs from the selected recovery project.' }
    return $id
}
function WaitDb([string] $Id) {
    $deadline = [DateTimeOffset]::UtcNow.AddMinutes(4)
    while ([DateTimeOffset]::UtcNow -lt $deadline) {
        $health = [string]((Docker @('inspect','--format','{{.State.Health.Status}}',$Id) | Out-String).Trim())
        if ($health -eq 'healthy') { return }
        Start-Sleep -Seconds 3
    }
    throw 'Restored PostgreSQL did not become healthy.'
}
function AssertVolume([string] $Name) {
    if ($Name -notmatch ('^rowad_restore_' + $SnapshotId.Substring(0,12) + '_[a-f0-9]{8}$')) {
        throw 'The selected restore volume name is unexpected.'
    }
    $label = [string]((Docker @('volume','inspect','--format',
        '{{ index .Labels "rowad.restore.snapshot" }}',$Name) | Out-String).Trim())
    if ($label -ne $SnapshotId) { throw 'Restore volume does not carry the exact snapshot label.' }
}
function AssertHostSpace([long] $Required) {
    $drive = [IO.DriveInfo]::new('C:\')
    if (-not $drive.IsReady -or $drive.DriveType -ne [IO.DriveType]::Fixed -or
        $drive.AvailableFreeSpace -lt ($Required + 50000000000L)) {
        throw 'Local disk reserve is insufficient; do not restore or fill the host disk.'
    }
}
function EnsureOfflineImages([string] $Bundle) {
    $manifestPath = Join-Path $Bundle 'manifest.json'
    $installed = Join-Path $root 'config\installation.json'
    Assert-RowadProtectedFile $installed
    $installation = Get-Content -LiteralPath $installed -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    $sha = (Get-FileHash -LiteralPath $manifestPath -Algorithm SHA256).Hash.ToLowerInvariant()
    $release = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    if ($sha -ne $installation.releaseManifestSha256 -or
        $release.status -ne 'FINAL_PENDING_APPROVAL' -or
        @($release.images).Count -ne 4) {
        throw 'Offline release identity is not the approved complete installation.'
    }
    foreach ($image in $release.images) {
        if ($image.service -notin @('db','app','web','maintenance') -or
            $image.pinnedReference -notmatch '@sha256:[a-f0-9]{64}$' -or
            $image.archive -ne "images/$($image.service).tar") {
            throw 'Offline image inventory is invalid.'
        }
        $archive = Join-Path $Bundle ($image.archive.Replace('/','\'))
        if (-not (Test-Path -LiteralPath $archive -PathType Leaf) -or
            (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant() -ne
                $image.archiveSha256) {
            throw "Offline $($image.service) archive is missing or changed."
        }
        $local = @(& docker image inspect $image.pinnedReference --format '{{.Id}}' 2>$null)
        if ($LASTEXITCODE -ne 0) {
            Say "Load the approved local $($image.service) image from the bundle."
            Docker @('image','load','--input',$archive) | Out-Null
            $local = @(& docker image inspect $image.pinnedReference --format '{{.Id}}' 2>$null)
        }
        if ($LASTEXITCODE -ne 0 -or $local.Count -ne 1 -or
            $local[0] -ne $image.imageId) {
            throw "Local $($image.service) image differs from the approved bundle."
        }
    }
}
function AssertCounts([string] $Id, [object] $Manifest) {
    Assert-RowadRecoveryFileVersions $Manifest
    $retained = "(to_jsonb(f)->>'purged_at') IS NULL"
    $parents = '(EXISTS (SELECT 1 FROM task_attachment t WHERE t.file_id=f.id) OR EXISTS (SELECT 1 FROM complaint_attachment c WHERE c.file_id=f.id))'
    $taskLinks = "(SELECT count(*) FROM task_attachment a JOIN file_object f ON f.id=a.file_id WHERE $retained)"
    $query = "SELECT (SELECT count(*) FROM company_settings)||'|'||(SELECT count(*) FROM brand_asset)||'|'||(SELECT count(*) FROM invoice)||'|'||(SELECT count(*) FROM invoice WHERE pdf_bytes IS NOT NULL)||'|'||(SELECT count(*) FROM receipt)||'|'||(SELECT count(*) FROM receipt WHERE pdf_bytes IS NOT NULL)||'|'||(SELECT count(*) FROM file_object f WHERE $retained AND $parents)||'|'||($taskLinks+(SELECT count(*) FROM complaint_attachment))"
    $query += "||'|'||(SELECT count(DISTINCT f.storage_key) FROM file_object f WHERE $retained AND $parents)||'|'||$taskLinks||'|'||(SELECT count(*) FROM complaint_attachment)"
    $row = Sql $Id $query
    $expected = @([long]$Manifest.database.companySettingsCount,
        [long]$Manifest.database.brandAssetCount,[long]$Manifest.database.invoiceCount,
        [long]$Manifest.database.invoicePdfInDumpCount,[long]$Manifest.database.receiptCount,
        [long]$Manifest.database.receiptPdfInDumpCount,
        [long]$Manifest.finalizedFiles.uniqueCount,
        [long]$Manifest.finalizedFiles.attachmentReferenceCount)
    $expected += @([long]$Manifest.finalizedFiles.uniqueStorageKeyCount,
            [long]$Manifest.finalizedFiles.referenceCounts.task_attachment,
            [long]$Manifest.finalizedFiles.referenceCounts.complaint_attachment)
    $expected = $expected -join '|'
    if ($row -ne $expected) { throw "Restored business counts differ from the snapshot manifest ($row)." }
    $pdfErrors = Sql $Id "SELECT (SELECT count(*) FROM invoice WHERE pdf_bytes IS NOT NULL AND pdf_sha256 <> encode(sha256(pdf_bytes),'hex')) + (SELECT count(*) FROM receipt WHERE pdf_bytes IS NOT NULL AND pdf_sha256 <> encode(sha256(pdf_bytes),'hex'))"
    if ($pdfErrors -ne '0') { throw 'A restored PDF hash differs from its stored digest.' }
    $migration = Sql $Id 'SELECT version FROM flyway_schema_history WHERE success=true ORDER BY installed_rank DESC LIMIT 1'
    if ($migration -ne [string]$Manifest.database.migrationVersion -or
        (Sql $Id 'SELECT count(*) FROM flyway_schema_history WHERE success=false') -ne '0') {
        throw 'Restored migration history differs from the matching release.'
    }
    return $row
}
function AssertBusinessInvariants([string] $Id) {
    # Aggregate before checking state: receipt/refund joins must not multiply
    # installment amounts. V42 permits cent allocations with zero net or VAT.
    $query = @'
WITH payment_totals AS (
 SELECT order_id, count(*) AS payment_count,
        coalesce(sum(net_amount),0) AS paid_net,
        coalesce(sum(vat_amount),0) AS paid_vat,
        coalesce(sum(gross_amount),0) AS paid_gross,
        max(paid_at) AS latest_payment_at
 FROM order_payment GROUP BY order_id
), refund_totals AS (
 SELECT order_id, count(*) AS refund_count
 FROM order_refund GROUP BY order_id
)
SELECT
 (SELECT count(*) FROM sales_order o
    LEFT JOIN payment_totals p ON p.order_id=o.id
    LEFT JOIN refund_totals f ON f.order_id=o.id
   WHERE o.status IS NULL OR o.status NOT IN
          ('PENDING_PAYMENT','PARTIALLY_PAID','PAID','REFUNDED')
      OR o.net_amount IS NULL OR o.vat_amount IS NULL OR o.gross_total IS NULL
      OR o.net_amount<=0 OR o.vat_amount<0 OR o.gross_total<=0
      OR o.gross_total IS DISTINCT FROM o.net_amount+o.vat_amount
      OR coalesce(p.paid_net,0)>o.net_amount
      OR coalesce(p.paid_vat,0)>o.vat_amount
      OR coalesce(p.paid_gross,0)>o.gross_total
      OR (o.status='PENDING_PAYMENT' AND
          (coalesce(p.payment_count,0)<>0 OR coalesce(f.refund_count,0)<>0))
      OR (o.status='PARTIALLY_PAID' AND
          (coalesce(p.payment_count,0)=0 OR coalesce(p.paid_gross,0)<=0
           OR p.paid_gross>=o.gross_total OR coalesce(f.refund_count,0)<>0))
      OR (o.status IN ('PAID','REFUNDED') AND
          (coalesce(p.payment_count,0)=0
           OR p.paid_net IS DISTINCT FROM o.net_amount
           OR p.paid_vat IS DISTINCT FROM o.vat_amount
           OR p.paid_gross IS DISTINCT FROM o.gross_total
           OR (o.status='PAID' AND coalesce(f.refund_count,0)<>0)
           OR (o.status='REFUNDED' AND coalesce(f.refund_count,0)<>1))))
 + (SELECT count(*) FROM order_payment p
    LEFT JOIN sales_order o ON o.id=p.order_id
   WHERE o.id IS NULL OR p.confirmed_by IS NULL OR p.paid_at IS NULL
      OR p.net_amount IS NULL OR p.vat_amount IS NULL OR p.gross_amount IS NULL
      OR p.net_amount<0 OR p.vat_amount<0 OR p.gross_amount<=0
      OR p.gross_amount IS DISTINCT FROM p.net_amount+p.vat_amount
      OR (SELECT count(*) FROM receipt r WHERE r.payment_id=p.id)<>1)
 + (SELECT count(*) FROM receipt r
    LEFT JOIN order_payment p ON p.id=r.payment_id
    LEFT JOIN sales_order o ON o.id=r.order_id
   WHERE p.id IS NULL OR o.id IS NULL
      OR r.order_id IS DISTINCT FROM p.order_id
      OR r.issued_by IS DISTINCT FROM p.confirmed_by
      OR r.issued_at IS NULL OR r.issued_at<p.paid_at)
 + (SELECT count(*) FROM order_refund f
    LEFT JOIN sales_order o ON o.id=f.order_id
    LEFT JOIN payment_totals totals ON totals.order_id=f.order_id
   WHERE o.id IS NULL OR o.status IS DISTINCT FROM 'REFUNDED'
      -- Amounts belong to the whole refunded order and collection, never to
      -- each installment or just the payment designated by the refund link.
      OR f.net_amount IS DISTINCT FROM o.net_amount
      OR f.vat_amount IS DISTINCT FROM o.vat_amount
      OR f.gross_amount IS DISTINCT FROM o.gross_total
      OR f.net_amount IS DISTINCT FROM totals.paid_net
      OR f.vat_amount IS DISTINCT FROM totals.paid_vat
      OR f.gross_amount IS DISTINCT FROM totals.paid_gross
      -- Validate the designated payment independently, without joining all
      -- installments into the refund comparison. V42 requires same-order membership.
      OR NOT EXISTS (SELECT 1 FROM order_payment designated
                     WHERE designated.id=f.payment_id AND designated.order_id=f.order_id)
      OR f.refunded_at IS NULL OR f.refunded_at<totals.latest_payment_at)
 + (SELECT count(*) FROM production_task t
   WHERE (t.status='CREATED' AND (t.assigned_technician_id IS NOT NULL
          OR t.started_at IS NOT NULL OR t.ended_at IS NOT NULL))
      OR (t.status='IN_PROGRESS' AND (t.assigned_technician_id IS NULL
          OR t.started_at IS NULL OR t.ended_at IS NOT NULL))
      OR (t.status IN ('COMPLETED','FAILED') AND
          (t.assigned_technician_id IS NULL OR t.started_at IS NULL
           OR t.ended_at IS NULL))
      OR (t.status='FAILED' AND nullif(btrim(t.failure_reason),'') IS NULL))
 + (SELECT count(*) FROM task_attachment a
    LEFT JOIN production_task t ON t.id=a.task_id
    LEFT JOIN file_object f ON f.id=a.file_id
   WHERE t.id IS NULL OR f.id IS NULL OR a.attached_by<>t.created_by
      OR a.attached_by<>f.uploader_id)
'@
    $violations = Sql $Id $query
    if ($violations -ne '0') {
        throw "Restored financial/task identity invariants failed ($violations violations)."
    }
}
function AssertReferences([string] $Id, [string] $Generation, [object] $Manifest) {
    $inventory = Assert-RowadRecoveryFileInventory -Manifest $Manifest -ResolveFile {
        param($p)
        if ($p -notmatch '^/(staging|uploads)/[A-Za-z0-9._/-]+$' -or $p -match '(^|/)\.\.?(/|$)') { throw 'Unsafe restored inventory path.' }
        $path = [IO.Path]::GetFullPath((Join-Path $destinationFull $p.TrimStart('/').Replace('/','\')))
        if (-not $path.StartsWith($destinationFull + '\',[StringComparison]::OrdinalIgnoreCase)) { throw 'Restored inventory escaped its target.' }
        $cursor=$path
        while ($cursor.StartsWith($destinationFull + '\',[StringComparison]::OrdinalIgnoreCase)) {
            if ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Linked restored inventory path.' }
            $cursor=Split-Path -Parent $cursor
        }
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw 'Missing restored inventory file.' }
        return $path
    }
    return Assert-RowadRestoredFileReferences -Query { param($q) Sql $Id $q } -Manifest $Manifest -Records $inventory.Records
}
function Hydrate([string] $Id, [string] $Generation, [string] $NetworkProject) {
    $appEnv = Join-Path $root 'secrets\app.env'
    Assert-RowadProtectedFile $appEnv
    $environment = [IO.File]::ReadAllText($appEnv)
    $migrationPassword = [regex]::Match($environment,
        '(?m)^ROWAD_DB_MIGRATION_PASSWORD=([^\r\n]+)$').Groups[1].Value
    $runtimePassword = [regex]::Match($environment,
        '(?m)^ROWAD_DB_RUNTIME_PASSWORD=([^\r\n]+)$').Groups[1].Value
    $backupPasswordPath = Join-Path $root 'secrets\backup-db-password.txt'
    Assert-RowadProtectedFile $backupPasswordPath
    $backupPassword = [IO.File]::ReadAllText($backupPasswordPath).Trim()
    if (@(@($migrationPassword,$runtimePassword,$backupPassword) |
            Where-Object { $_ -notmatch '^[A-Za-z0-9!@#%+=_.-]{12,128}$' }).Count -ne 0) {
        throw 'Protected database-role secrets are incomplete or unsafe.'
    }
    $sql = @(
        "CREATE ROLE rowad_migrator LOGIN PASSWORD '$($migrationPassword.Replace("'","''"))';",
        "CREATE ROLE rowad_runtime LOGIN PASSWORD '$($runtimePassword.Replace("'","''"))';",
        "CREATE ROLE rowad_backup LOGIN PASSWORD '$($backupPassword.Replace("'","''"))';",
        'GRANT pg_read_all_data TO rowad_backup;',
        'CREATE DATABASE rowad OWNER rowad_migrator;',
        'REVOKE ALL ON DATABASE rowad FROM PUBLIC;',
        'GRANT CONNECT ON DATABASE rowad TO rowad_runtime;',
        'GRANT CONNECT ON DATABASE rowad TO rowad_backup;',
        '\connect rowad',
        'GRANT USAGE ON SCHEMA public TO rowad_runtime;'
    ) -join "`n"
    try {
        $sql | & docker exec -i -u postgres $Id psql -X -v ON_ERROR_STOP=1 -d postgres | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Could not initialize restored database roles.' }
    } finally {
        $sql = $null; $environment = $null; $migrationPassword = $null
        $runtimePassword = $null; $backupPassword = $null
    }
    $dump = Join-Path $destinationFull "staging\$Generation.dump"
    $maintenance = @($manifest.offlineRelease.imageIdentities |
        Where-Object service -eq 'maintenance')
    if ($maintenance.Count -ne 1 -or
        $maintenance[0].pinnedReference -notmatch '^rowad/maintenance@sha256:[a-f0-9]{64}$') {
        throw 'The pinned PostgreSQL 17 maintenance image is missing from the snapshot manifest.'
    }
    Invoke-RowadArchiveRestore -Archive $dump -ContainerId $Id
    $transient = Join-Path $destinationFull "staging\$Generation\restore-transient-metadata.sql"
    Get-Content -LiteralPath $transient -Raw | & docker exec -i -u postgres $Id `
        psql -X -v ON_ERROR_STOP=1 -d rowad | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not clear excluded transient metadata in the restored copy.' }
    if ((Sql $Id "SELECT phase||'|'||business_writes_blocked FROM maintenance_state WHERE singleton_id=1") -ne
        'RECOVERY|t') {
        throw 'Restored copy did not enter the write-blocked verification phase.'
    }
}

if ($destinationFull -notmatch '^C:\\RowadData\\restore-staging\\[A-Za-z0-9][A-Za-z0-9_-]{7,63}$' -or
    $ManagerName -and $ManagerName -notmatch '^[\p{L}0-9 ._@-]{3,100}$') {
    throw 'Use a direct protected restore-staging child and a named manager.'
}
[void](Assert-RowadLocalBackupPath $destinationFull 'Restore destination')
$backupConfigPath = Join-Path $root 'config\backup-run.json'
Assert-RowadProtectedFile $backupConfigPath
$backupConfig = Get-Content -LiteralPath $backupConfigPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
$approvedBundle = Assert-RowadLocalBackupPath ([string]$backupConfig.releaseBundlePath) 'Approved release bundle'
$approvedScript = Join-Path $approvedBundle 'inventory\deployment\scripts\Restore-Host.ps1'
if (-not [IO.Path]::GetFullPath($PSCommandPath).Equals(
        [IO.Path]::GetFullPath($approvedScript),[StringComparison]::OrdinalIgnoreCase)) {
    throw 'Run the manual restore script from the approved local offline bundle.'
}
EnsureOfflineImages $approvedBundle
if ($Prepare) {
    $record = Assert-RowadLocalBackupPath $RecoveryRecordPath 'Controlled recovery secret record'
    if (-not $record.StartsWith('C:\RowadRecovery\',
            [StringComparison]::OrdinalIgnoreCase)) {
        throw 'The independent recovery secret record must be under C:\RowadRecovery.'
    }
    Assert-RowadProtectedFile $record
    $hostSecret = Join-Path $root 'secrets\backup-repository-password.txt'
    if (-not (Test-Path -LiteralPath $hostSecret -PathType Leaf)) {
        Assert-RowadProtectedDirectory (Split-Path -Parent $hostSecret)
        Copy-Item -LiteralPath $record -Destination $hostSecret
        Say 'Restored the missing host repository password from its controlled independent record.'
    }
    Assert-RowadProtectedFile $hostSecret
    if ((Get-FileHash -LiteralPath $record -Algorithm SHA256).Hash -ne
        (Get-FileHash -LiteralPath $hostSecret -Algorithm SHA256).Hash) {
        throw 'The host repository password differs from the controlled recovery record.'
    }
    $published = Read-RowadBackupStatus -Root $root
    $expectedDecision = Join-Path $root "recovery-decisions\$SnapshotId.json"
    if ($published.lastSuccessfulSnapshotId -ne $SnapshotId -or
        -not [IO.Path]::GetFullPath($DecisionPath).Equals($expectedDecision,
            [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Use the published snapshot and its protected exact-snapshot number decision.'
    }
    Assert-RowadProtectedFile $DecisionPath
    $earlyDecision = Get-Content -LiteralPath $DecisionPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    Assert-RowadRestoreDecision $earlyDecision $SnapshotId $published.lastSuccessfulCutoffUtc
    if (Test-Path -LiteralPath $preparedPath -PathType Leaf) {
        throw 'A prepared recovery already exists. Review its evidence and proceed to the independent drill or activation.'
    }
    if (-not (Test-Path -LiteralPath $activePath -PathType Leaf)) {
        Say '01/06 Verify the published snapshot and stop the live writer in guarded staging.'
        & (Join-Path $PSScriptRoot 'Restore-Stage.ps1') -ConfigPath `
            (Join-Path $root 'config\backup-run.json') -SnapshotId $SnapshotId `
            -Destination $destinationFull -ConfirmSnapshotId $SnapshotId `
            -ConfirmDestination $destinationFull
        if ($LASTEXITCODE -ne 0) { throw 'Restore staging failed.' }
    }
}

Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'recovery-context.json') -Value @{
    schemaVersion=1; snapshotId=$SnapshotId; destination=$destinationFull
    liveSourceMayBeReplaced=$false; retryRequiresOperatorReview=$true
}
$mutex = Enter-RowadMaintenanceMutex
    $recoveryStep = 'validate-recovery-selection'
    $identityMarker = Assert-RowadInstallationIdentity -Mode Configuration
    if (-not (Test-Path -LiteralPath $activePath -PathType Leaf)) {
        throw 'The guarded stage has not established an active restore.'
    }
    $active = Get-Content -LiteralPath $activePath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    if ($active.snapshotId -ne $SnapshotId -or $active.destination -ne $destinationFull -or
        $active.state -notin @('STAGED','PREPARED') -or
        ($Activate -and $active.state -ne 'PREPARED')) {
        throw 'Active restore identity or state differs; no automatic takeover is allowed.'
    }
    $selectionPath = Join-Path $root "runs\restore-stage-$($active.runId)\restore-selection.json"
    $selection = Get-Content -LiteralPath $selectionPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    if ($selection.snapshotId -ne $SnapshotId -or $selection.destination -ne $destinationFull -or
        $selection.state -ne 'STAGED') { throw 'Verified restore selection is missing or changed.' }
    $volume = [string]$selection.newDatabaseVolume
    AssertVolume $volume
    $generation = [string]$selection.generationId
    $manifestPath = Join-Path $destinationFull "staging\$generation\recovery-manifest.json"
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    Assert-RowadRecoveryInstallationIdentity -Manifest $manifest -Marker $identityMarker
    Assert-RowadRecoveryFileVersions $manifest
    if ($manifest.generationId -ne $generation -or
        $manifest.sourceCutoffUtc -ne $selection.sourceCutoffUtc -or
        (Get-FileHash -LiteralPath $manifestPath -Algorithm SHA256).Hash.ToLowerInvariant() -ne
            $selection.recoveryManifestSha256) {
        throw 'Staged recovery manifest does not match the selection.'
    }
    if ($Prepare) {
        Say '02/06 Verify disk reserve, local bundle and isolated database volume.'
        AssertHostSpace ([long]$manifest.database.dumpBytes * 3)
        $bundle = [string]$manifest.offlineRelease.localBundlePath
        if ((Get-FileHash -LiteralPath (Join-Path $bundle 'manifest.json') -Algorithm SHA256).Hash.ToLowerInvariant() -ne
            $selection.releaseManifestSha256) { throw 'Offline release bundle changed after staging.' }
        $decision = Get-Content -LiteralPath $DecisionPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
        Assert-RowadRestoreDecision $decision $SnapshotId $selection.sourceCutoffUtc
        $expectedDecision = Join-Path $root "recovery-decisions\$SnapshotId.json"
        if (-not [IO.Path]::GetFullPath($DecisionPath).Equals($expectedDecision,
                [StringComparison]::OrdinalIgnoreCase)) { throw 'Use the protected exact-snapshot number decision.' }
        [IO.File]::WriteAllText($override,
            "volumes:`n  rowad_pgdata:`n    name: $volume`n    external: true`n")
        $rendered = (Compose @('config','--format','json') | Out-String) | ConvertFrom-Json -AsHashtable -DateKind String
        if ($rendered.name -ne $project -or $rendered.volumes.rowad_pgdata.name -ne $volume) {
            throw 'Isolated Compose database volume differs from the selected volume.'
        }
        Say '03/06 Rebuild only the labeled isolated database from the staged dump.'
        Compose @('down') | Out-Null
        AssertVolume $volume
        Docker @('volume','rm',$volume) | Out-Null
        Docker @('volume','create','--driver','local','--label',"rowad.restore.snapshot=$SnapshotId",
            '--name',$volume) | Out-Null
        Compose @('up','-d','--no-build','--pull','never','db') | Out-Null
        $db = DbId
        WaitDb $db
        Hydrate $db $generation $project
        Say '04/06 Compare counts, PDF hashes, files and migration level.'
        $counts = AssertCounts $db $manifest
        AssertBusinessInvariants $db
        [void](Assert-RowadRestoredBusinessState -Query { param($q) Sql $db $q })
        $files = AssertReferences $db $generation $manifest
        Say "Verified counts $counts and $files referenced file hashes at cutoff $($selection.sourceCutoffUtc)."
        Say '05/06 Reconcile four number sequences under the protected decision.'
        $before = Get-RowadNumberState $db 'rowad'
        $targets = [ordered]@{}
        foreach ($kind in $script:RowadNumberKinds.Keys) {
            $first = [long]$script:RowadNumberKinds[$kind].first
            $external = if ($null -ne $decision.knownExternalHighWater[$kind]) {
                [long]$decision.knownExternalHighWater[$kind] } else { $first - 1 }
            if ($external -gt ($first - 1) -and
                [string]::IsNullOrWhiteSpace([string]$decision.evidenceReferences[$kind])) {
                throw "External number evidence reference is missing for $kind."
            }
            if ($decision.mode -eq 'COMPLETE_EVIDENCE' -and $external -eq ($first - 1)) {
                throw "Complete allocation evidence is missing for $kind."
            }
            $minimum = [math]::Max([long]$before[$kind].effectiveHighWater,$external)
            $targetNumber = [long]$decision.reservedHighWater[$kind]
            if ($targetNumber -lt $minimum) { throw "The $kind reservation is below known allocations." }
            $seq = $script:RowadNumberKinds[$kind].sequence
            $called = if ($targetNumber -lt $first) { 'false' } else { 'true' }
            $value = [math]::Max($targetNumber,$first)
            [void](Sql $db "SELECT setval('$seq'::regclass,$value,$called)")
            $targets[$kind] = $targetNumber
        }
        $after = Get-RowadNumberState $db 'rowad'
        foreach ($kind in $targets.Keys) {
            if ([long]$after[$kind].effectiveHighWater -lt [long]$targets[$kind]) {
                throw "Restored $kind sequence did not reach its reserved ceiling."
            }
        }
        $phase = Sql $db "UPDATE maintenance_state SET phase='RECOVERY',business_writes_blocked=true,lease_token=gen_random_uuid(),owner_id='windows-restore-host',heartbeat_at=clock_timestamp(),lease_expires_at=clock_timestamp()+interval '5 minutes',updated_at=clock_timestamp(),version=version+1 WHERE singleton_id=1 RETURNING phase"
        if ($phase -ne 'RECOVERY') { throw 'Could not keep the restored copy write blocked.' }
        Write-RowadAtomicJson -Path $preparedPath -Value @{
            schemaVersion = 1; state = 'PREPARED'; snapshotId = $SnapshotId
            sourceCutoffUtc = $selection.sourceCutoffUtc; destination = $destinationFull
            project = $project; dbVolume = $volume; dbContainerId = $db
            generationId = $generation; releaseManifestSha256 = $selection.releaseManifestSha256
            counts = $counts; referencedFileHashCount = $files; sequenceTargets = $targets
            decisionSha256 = (Get-FileHash -LiteralPath $DecisionPath -Algorithm SHA256).Hash.ToLowerInvariant()
            preparedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        }
        Write-RowadAtomicJson -Path $activePath -Value @{
            schemaVersion = 1; state = 'PREPARED'; snapshotId = $SnapshotId
            destination = $destinationFull; runId = $active.runId
            appWriterMustRemainStopped = $true; newDatabaseVolume = $volume
            preparedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        }
        Write-RowadRunState -Run $run -State VERIFIED -Step isolated-restore-prepared
        Say '06/06 Isolated restoration is prepared. Run the independent full drill before activation.'
    } else {
        Say '01/05 Check the prepared restore, independent drill and exact manager cutoff acknowledgment.'
        Assert-RowadProtectedFile $preparedPath
        $prepared = Get-Content -LiteralPath $preparedPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
        if ($prepared.state -ne 'PREPARED' -or $prepared.snapshotId -ne $SnapshotId -or
            $prepared.destination -ne $destinationFull -or $prepared.dbVolume -ne $volume -or
            $AcknowledgedCutoffUtc -ne $prepared.sourceCutoffUtc) {
            throw 'Prepared restore or exact manager-acknowledged cutoff differs.'
        }
        $qualifiedPath = Join-Path $root 'status\restore-drill-qualified.json'
        Assert-RowadProtectedFile $qualifiedPath
        $qualified = Get-Content -LiteralPath $qualifiedPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
        if ($qualified.evidenceDirectory -notmatch '^C:\\RowadData\\runs\\restore-drill-[a-f0-9]{32}$') {
            throw 'The independent drill evidence location is invalid.'
        }
        $drillResultPath = Join-Path $qualified.evidenceDirectory 'restore-drill-result.json'
        Assert-RowadProtectedFile $drillResultPath
        $drillResult = Get-Content -LiteralPath $drillResultPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
        $representativeWorkflowPath = Join-Path $qualified.evidenceDirectory 'workflow.json'
        Assert-RowadProtectedFile $representativeWorkflowPath
        $backupStatus = Read-RowadBackupStatus -Root $root
        # Representative qualification belongs to the release, while recovery
        # verification belongs to this exact snapshot. An empty snapshot needs
        # no fabricated file/invoice/receipt just to reuse release qualification.
        Assert-RowadRestoreQualification -Qualification $qualified -Result $drillResult `
            -ResultSha256 (Get-FileHash -LiteralPath $drillResultPath -Algorithm SHA256).Hash.ToLowerInvariant() `
            -WorkflowSha256 (Get-FileHash -LiteralPath $representativeWorkflowPath -Algorithm SHA256).Hash.ToLowerInvariant() `
            -Scope REPRESENTATIVE -ReleaseId $manifest.offlineRelease.releaseId `
            -ReleaseManifestSha256 $selection.releaseManifestSha256 -MigrationVersion ([string]$manifest.database.migrationVersion)
        $snapshotQualified = $qualified
        $snapshotResult = $drillResult
        if ($qualified.snapshotId -ne $SnapshotId -or $qualified.cutoffUtc -ne $prepared.sourceCutoffUtc) {
            $snapshotPath = Join-Path $root 'status\restore-snapshot-qualified.json'
            Assert-RowadProtectedFile $snapshotPath
            $snapshotQualified = Get-Content -LiteralPath $snapshotPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
            if ($snapshotQualified.evidenceDirectory -notmatch '^C:\\RowadData\\runs\\restore-drill-[a-f0-9]{32}$') {
                throw 'The snapshot-only recovery evidence location is invalid.'
            }
            $snapshotResultPath = Join-Path $snapshotQualified.evidenceDirectory 'restore-drill-result.json'
            Assert-RowadProtectedFile $snapshotResultPath
            $snapshotResult = Get-Content -LiteralPath $snapshotResultPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
            $snapshotWorkflowPath = Join-Path $snapshotQualified.evidenceDirectory 'workflow.json'
            Assert-RowadProtectedFile $snapshotWorkflowPath
            Assert-RowadRestoreQualification -Qualification $snapshotQualified -Result $snapshotResult `
                -ResultSha256 (Get-FileHash -LiteralPath $snapshotResultPath -Algorithm SHA256).Hash.ToLowerInvariant() `
                -WorkflowSha256 (Get-FileHash -LiteralPath $snapshotWorkflowPath -Algorithm SHA256).Hash.ToLowerInvariant() `
                -Scope SNAPSHOT_RECOVERY -ReleaseId $manifest.offlineRelease.releaseId `
                -ReleaseManifestSha256 $selection.releaseManifestSha256 -MigrationVersion ([string]$manifest.database.migrationVersion)
        }
        if ($snapshotQualified.snapshotId -ne $SnapshotId -or
            $snapshotQualified.cutoffUtc -ne $prepared.sourceCutoffUtc -or
            $snapshotResult.snapshotId -ne $SnapshotId -or $snapshotResult.cutoffUtc -ne $prepared.sourceCutoffUtc -or
            $backupStatus.restoreTestState -ne 'PASSED' -or
            $backupStatus.lastRestoreTestCutoffUtc -ne $prepared.sourceCutoffUtc) {
            throw 'A matching independent snapshot recovery check has not passed.'
        }
        $startupFull = Assert-RowadLocalBackupPath $StartupConfigPath 'Startup config'
        if (-not $startupFull.StartsWith('C:\RowadData\config\',
                [StringComparison]::OrdinalIgnoreCase)) {
            throw 'Startup configuration must be a protected file under C:\RowadData\config.'
        }
        Assert-RowadProtectedFile $StartupConfigPath
        $existing = @(& docker volume inspect --format '{{.Name}}' rowad_pgdata 2>$null)
        $volumeExists = $LASTEXITCODE -eq 0
        if ($volumeExists) {
            if (-not $RetryIncompleteTarget -or $existing.Count -ne 1 -or
                $existing[0] -ne 'rowad_pgdata' -or
                (Test-Path -LiteralPath $activationPath -PathType Leaf)) {
                throw 'Production database volume exists. Refuse to overwrite a surviving copy.'
            }
            Assert-RowadProtectedFile $targetPath
            $target = Get-Content -LiteralPath $targetPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
            if ($target.state -ne 'INCOMPLETE' -or $target.snapshotId -ne $SnapshotId -or
                $target.destination -ne $destinationFull -or $active.state -ne 'PREPARED') {
                throw 'The target was not recorded as an unopened incomplete restore; manual review is required.'
            }
            $label = [string]((Docker @('volume','inspect','--format',
                '{{ index .Labels "rowad.recovered.snapshot" }}','rowad_pgdata') | Out-String).Trim())
            $runningProduction = @(& docker ps --filter 'label=com.docker.compose.project=rowad' `
                --format '{{.ID}}')
            if ($label -ne $SnapshotId -or $LASTEXITCODE -ne 0 -or
                $runningProduction.Count -ne 0) {
                throw 'Existing production volume is not an idle incomplete copy of this snapshot.'
            }
            Say 'Removing only the labeled incomplete target; the staged source and restic snapshot remain intact.'
            Docker @('compose','--env-file',$envFile,'-f',$compose,'down') | Out-Null
            Docker @('volume','rm','rowad_pgdata') | Out-Null
        }
        AssertHostSpace ([long]$manifest.database.dumpBytes * 3)
        [void](AssertCounts (DbId) $manifest)
        AssertBusinessInvariants (DbId)
        [void](Assert-RowadRestoredBusinessState -Query { param($q) Sql (DbId) $q })
        [void](AssertReferences (DbId) $generation $manifest)
        Say '02/05 Create a new empty production volume; hydrate it directly from the verified snapshot dump.'
        AssertVolume $volume
        Write-RowadAtomicJson -Path $targetPath -Value @{
            schemaVersion = 1; state = 'INCOMPLETE'; snapshotId = $SnapshotId
            destination = $destinationFull; startedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        }
        Docker @('volume','create','--driver','local','--label',"rowad.recovered.snapshot=$SnapshotId",
            '--label',"rowad.installation-id=$($identityMarker.identity.installationId)",
            '--name','rowad_pgdata') | Out-Null
        $createdLabel = [string]((Docker @('volume','inspect','--format',
            '{{ index .Labels "rowad.recovered.snapshot" }}','rowad_pgdata') | Out-String).Trim())
        if ($createdLabel -ne $SnapshotId) {
            throw 'Production volume creation raced with another writer; refuse to hydrate it.'
        }
        $production = @('compose','-p','rowad','--env-file',$envFile,'-f',$compose)
        Docker ($production + @('up','-d','--no-build','--pull','never','db')) | Out-Null
        $liveDb = [string]((Docker ($production + @('ps','-q','db')) | Out-String).Trim())
        WaitDb $liveDb
        Hydrate $liveDb $generation 'rowad'
        foreach ($kind in $prepared.sequenceTargets.Keys) {
            $seq = $script:RowadNumberKinds[$kind].sequence
            $first = [long]$script:RowadNumberKinds[$kind].first
            $targetNumber = [long]$prepared.sequenceTargets[$kind]
            $called = if ($targetNumber -lt $first) { 'false' } else { 'true' }
            [void](Sql $liveDb "SELECT setval('$seq'::regclass,$([math]::Max($targetNumber,$first)),$called)")
        }
        $blocked = Sql $liveDb "UPDATE maintenance_state SET phase='RECOVERY',business_writes_blocked=true,lease_token=gen_random_uuid(),owner_id='windows-restore-host',heartbeat_at=clock_timestamp(),lease_expires_at=clock_timestamp()+interval '5 minutes',updated_at=clock_timestamp(),version=version+1 WHERE singleton_id=1 RETURNING phase"
        if ($blocked -ne 'RECOVERY') { throw 'New production database could not enter blocked recovery mode.' }
        Say '03/05 Copy only missing finalized files; reject any existing hash mismatch.'
        $index = Join-Path $destinationFull "staging\$generation\file-references.jsonl"
        foreach ($line in [IO.File]::ReadLines($index)) {
            $ref = $line | ConvertFrom-Json -AsHashtable -DateKind String
            $sourceFile = Join-Path $destinationFull "uploads\final\$($ref.storageKey)\blob"
            $targetDir = Join-Path $root "uploads\final\$($ref.storageKey)"
            $targetFile = Join-Path $targetDir 'blob'
            if (-not (Test-Path -LiteralPath $targetDir)) { New-RowadProtectedDirectory $targetDir }
            if (-not (Test-Path -LiteralPath $targetFile)) {
                Copy-Item -LiteralPath $sourceFile -Destination $targetFile
            }
            if ((Get-FileHash -LiteralPath $targetFile -Algorithm SHA256).Hash.ToLowerInvariant() -ne
                $ref.sha256) { throw 'A live finalized file conflicts with the restored snapshot.' }
        }
        $managerAck = [ordered]@{ schemaVersion = 1; manager = $ManagerName
            snapshotId = $SnapshotId; acknowledgedCutoffUtc = $AcknowledgedCutoffUtc
            acknowledgedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
            possibleLaterDataLoss = $true }
        Write-RowadAtomicJson -Path (Join-Path $root 'status\restore-manager-ack.json') -Value $managerAck
        Say '04/05 Verify copied DB and file hashes before allowing any production writer.'
        [void](AssertCounts $liveDb $manifest)
        [void](AssertReferences $liveDb $generation $manifest)
        AssertBusinessInvariants $liveDb
        [void](Assert-RowadRestoredBusinessState -Query { param($q) Sql $liveDb $q })
        $liveNumbers = Get-RowadNumberState $liveDb 'rowad'
        foreach ($kind in $prepared.sequenceTargets.Keys) {
            if ([long]$liveNumbers[$kind].effectiveHighWater -lt
                [long]$prepared.sequenceTargets[$kind]) {
                throw 'Cold-copied production sequence state differs from the prepared restore.'
            }
        }
        Write-RowadAtomicJson -Path $targetPath -Value @{
            schemaVersion = 1; state = 'OPENING'; snapshotId = $SnapshotId
            destination = $destinationFull; startedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        }
        # Only this acknowledged, independently verified recovery may rebind a
        # changed cluster/volume. Ordinary start/upgrade never refresh identity.
        Write-RowadAtomicJson -Path (Join-Path $root ('status/installation-before-recovery-' + [guid]::NewGuid().ToString('N') + '.json')) -Value $identityMarker
        $identityMarker.identity = New-RowadInstallationIdentity -Root $root `
            -ExpectedSchemaVersion $identityMarker.schemaVersion -InstallationId $identityMarker.identity.installationId
        $identityMarker.lastIdentityRecoverySnapshot = $SnapshotId
        Write-RowadAtomicJson -Path (Join-Path $root 'config/installation.json') -Value $identityMarker
        $null = Assert-RowadInstallationIdentity -Mode Running
        $recoveryStep = 'activation-startup-acceptance'
        $accessDirectory = Join-Path $root 'status\access-gate'
        New-RowadProtectedDirectory $accessDirectory
        $accessGate = Join-Path $accessDirectory 'access.closed'
        Write-RowadAtomicJson -Path $accessGate -Value @{ schemaVersion=1; snapshotId=$SnapshotId; state='CLOSED_PENDING_ACCEPTANCE' }
        $idle = Sql $liveDb "UPDATE maintenance_state SET phase='IDLE',business_writes_blocked=false,lease_token=NULL,owner_id=NULL,heartbeat_at=NULL,lease_expires_at=NULL,updated_at=clock_timestamp(),version=version+1 WHERE singleton_id=1 AND phase='RECOVERY' AND business_writes_blocked=true RETURNING phase"
        if ($idle -ne 'IDLE') { throw 'Recovery write barrier could not be released after verification.' }
        Remove-Item -LiteralPath $activePath -Force
        try {
            $bundle = [string]$manifest.offlineRelease.localBundlePath
            & (Join-Path $bundle 'inventory\deployment\scripts\start.ps1') -ConfigPath $StartupConfigPath -RecoveryAccessHeld
            if ($LASTEXITCODE -ne 0) { throw 'Production startup check failed.' }
        } catch {
            Invoke-RowadRecoveryContainment -Run $run -StopWriter {
                Docker ($production + @('stop','web','app'))
            } -BlockDatabase {
                $phase = Sql $liveDb "UPDATE maintenance_state SET phase='RECOVERY',business_writes_blocked=true,lease_token=gen_random_uuid(),owner_id='windows-restore-host',heartbeat_at=clock_timestamp(),lease_expires_at=clock_timestamp()+interval '5 minutes',updated_at=clock_timestamp(),version=version+1 WHERE singleton_id=1 RETURNING phase"
                if ($phase -ne 'RECOVERY') { throw 'Database barrier was not confirmed.' }
            }
            Write-RowadAtomicJson -Path $activePath -Value @{
                schemaVersion = 1; state = 'ACTIVATION_FAILED'; snapshotId = $SnapshotId
                destination = $destinationFull; runId = $active.runId
                newDatabaseVolume = $volume; appWriterMustRemainStopped = $true }
            throw
        }
        Write-RowadAtomicJson -Path $activationPath -Value @{
            schemaVersion = 1; state = 'OPENED'; snapshotId = $SnapshotId
            cutoffUtc = $prepared.sourceCutoffUtc; manager = $ManagerName
            openedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
            noTestTransactionsCopied = $true; sourceVolume = $volume
            productionVolume = 'rowad_pgdata'
        }
        Write-RowadAtomicJson -Path $targetPath -Value @{
            schemaVersion = 1; state = 'OPENED'; snapshotId = $SnapshotId
            destination = $destinationFull; openedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        }
        Assert-RowadProtectedFile $accessGate
        Remove-Item -LiteralPath $accessGate -Force
        Write-RowadRunState -Run $run -State VERIFIED -Step manager-acknowledged-recovery-opened
        Say '05/05 Recovery opened after manager cutoff acknowledgment. Preserve the old evidence and snapshot.'
    }
} catch {
    if ($run) {
        try { Write-RowadRecoveryFailure -Run $run -ErrorRecord $_ -Step $recoveryStep }
        catch { Write-Warning 'Could not persist protected recovery failure diagnostics.' }
    }
    throw
} finally {
    Exit-RowadMaintenanceMutex $mutex
}
