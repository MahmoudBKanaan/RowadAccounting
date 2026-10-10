# Snapshot recovery never provisions accounts or performs business transactions.
# Representative release qualification is a separate, explicitly named scope.
function Get-RowadRestoreDrillScope([System.Collections.IDictionary] $Config) {
    $scope=if($Config.Contains('qualificationScope')) { [string]$Config.qualificationScope } else { 'REPRESENTATIVE' }
    if($scope -cnotin @('REPRESENTATIVE','SNAPSHOT_RECOVERY')) { throw 'Choose REPRESENTATIVE or SNAPSHOT_RECOVERY qualificationScope.' }
    return $scope
}
function Get-RowadRecoveryBusinessCounts([scriptblock] $Query) {
    $raw=& $Query @'
SELECT json_build_object(
 'orders',(SELECT count(*) FROM sales_order),'payments',(SELECT count(*) FROM order_payment),
 'refunds',(SELECT count(*) FROM order_refund),'tasks',(SELECT count(*) FROM production_task),
 'complaints',(SELECT count(*) FROM complaint),'reviewEvents',(SELECT count(*) FROM order_review_event),
 'taskLineClaims',(SELECT count(*) FROM task_order_line_claim),'fileObjects',(SELECT count(*) FROM file_object),
 'invoices',(SELECT count(*) FROM invoice),'receipts',(SELECT count(*) FROM receipt),
 'invoicePdfs',(SELECT count(*) FROM invoice WHERE pdf_bytes IS NOT NULL),
 'receiptPdfs',(SELECT count(*) FROM receipt WHERE pdf_bytes IS NOT NULL),
 'referencedFiles',(SELECT count(*) FROM file_object f WHERE (to_jsonb(f)->>'purged_at') IS NULL AND
       (EXISTS(SELECT 1 FROM task_attachment t WHERE t.file_id=f.id)
       OR EXISTS(SELECT 1 FROM complaint_attachment c WHERE c.file_id=f.id))),
 'taskAttachments',(SELECT count(*) FROM task_attachment a JOIN file_object f ON f.id=a.file_id
       WHERE (to_jsonb(f)->>'purged_at') IS NULL),'complaintAttachments',(SELECT count(*) FROM complaint_attachment)
)::text
'@
    $counts=$raw|ConvertFrom-Json -AsHashtable
    if($counts.Count -ne 15) { throw 'Restored business count coverage is incomplete.' }
    foreach($v in $counts.Values) {
        if(($v -isnot [int] -and $v -isnot [long]) -or $v -lt 0) { throw 'Restored business counts must be nonnegative integers.' }
    }
    return $counts
}
function Assert-RowadRestoreDrillCounts {
    param([string] $Scope, [System.Collections.IDictionary] $Counts,
          [System.Collections.IDictionary] $Manifest, [System.Collections.IDictionary] $Verified)
    [void](Get-RowadRestoreDrillScope @{qualificationScope=$Scope})
    foreach($pair in @(@('invoices','invoiceCount'),@('receipts','receiptCount'),
                      @('invoicePdfs','invoicePdfInDumpCount'),@('receiptPdfs','receiptPdfInDumpCount'))) {
        $actual=$Counts[$pair[0]]; $expected=$Manifest.database[$pair[1]]
        if(($actual -isnot [int] -and $actual -isnot [long]) -or $actual -lt 0 -or
           ($expected -isnot [int] -and $expected -isnot [long]) -or $expected -lt 0 -or $actual -ne $expected) {
            throw 'Restored document counts differ from the selected recovery manifest.'
        }
    }
    foreach($pair in @(@('referencedFiles',$Manifest.finalizedFiles.uniqueCount),
                      @('taskAttachments',$Manifest.finalizedFiles.referenceCounts.task_attachment),
                      @('complaintAttachments',$Manifest.finalizedFiles.referenceCounts.complaint_attachment))) {
        $actual=$Counts[$pair[0]]; $expected=$pair[1]
        if(($actual -isnot [int] -and $actual -isnot [long]) -or $actual -lt 0 -or
           ($expected -isnot [int] -and $expected -isnot [long]) -or $expected -lt 0 -or $actual -ne $expected) {
            throw 'Restored file counts differ from the selected recovery manifest.'
        }
    }
    $pdfCount=[long]$Counts.invoicePdfs+[long]$Counts.receiptPdfs
    foreach($pair in @(@('referencedFileHashCount',[long]$Counts.referencedFiles),@('documentHashCount',$pdfCount))) {
        $verifiedCount=$Verified[$pair[0]]
        if(($verifiedCount -isnot [int] -and $verifiedCount -isnot [long]) -or $verifiedCount -lt 0 -or $verifiedCount -ne $pair[1]) {
            throw 'Independent verified hash counts differ from the actual restored inventory.'
        }
    }
    if($Scope -eq 'REPRESENTATIVE') {
        if($Counts.referencedFiles -lt 1 -or $Counts.invoicePdfs -lt 1 -or $Counts.receiptPdfs -lt 1) {
            throw 'Representative qualification requires existing file/invoice/receipt samples. Use SNAPSHOT_RECOVERY for empty or sparse snapshots; do not seed production transactions.'
        }
        foreach($kind in @('invoice','receipt','file')) {
            $sample=if($Verified.Contains('existing') -and $Verified.existing -is [System.Collections.IDictionary]) { $Verified.existing[$kind] } else { $null }
            if(-not $sample -or $sample.id -notmatch '^[a-f0-9-]{36}$' -or $sample.sha256 -notmatch '^[a-f0-9]{64}$') {
                throw "Verified restored $kind representative sample is missing."
            }
        }
    }
    $businessSum=0L
    foreach($key in @('orders','payments','refunds','tasks','complaints','reviewEvents','taskLineClaims','fileObjects','invoices','receipts')) {
        $v=$Counts[$key]
        if(($v -isnot [int] -and $v -isnot [long]) -or $v -lt 0) { throw 'Restored business counts are incomplete.' }
        $businessSum+=[long]$v
    }
    return @{qualificationScope=$Scope;sourceBusinessState=$(if($businessSum -eq 0){'EMPTY'}else{'POPULATED'});
             businessCounts=$Counts;referencedFileHashCount=[long]$Counts.referencedFiles;documentHashCount=$pdfCount}
}
function Get-RowadRecoveryBusinessFingerprint([scriptblock] $Query) {
    $tables=@('app_user','user_role','manager_bootstrap','sales_order','order_line','order_payment','order_refund',
        'production_task','task_order_line','task_order_line_claim','task_attachment','task_line_application_option',
        'file_object','complaint','complaint_attachment','order_review_event','invoice','receipt')
    $parts=foreach($table in $tables) {
        "'$table',(SELECT coalesce(jsonb_agg(to_jsonb(r) ORDER BY to_jsonb(r)::text),'[]'::jsonb) FROM $table r)"
    }
    $value=& $Query ("SELECT encode(sha256(convert_to(jsonb_build_object("+($parts -join ',')+")::text,'UTF8')),'hex')")
    if($value -notmatch '^[a-f0-9]{64}$') { throw 'Restored business fingerprint is invalid.' }
    return $value
}
function Invoke-RowadScopedRestoreWorkflow {
    param([string] $Scope, [scriptblock] $SnapshotRecovery, [scriptblock] $Representative)
    [void](Get-RowadRestoreDrillScope @{qualificationScope=$Scope})
    if($Scope -eq 'SNAPSHOT_RECOVERY') { & $SnapshotRecovery } else { & $Representative }
}
function Assert-RowadRestoreQualification {
    param([System.Collections.IDictionary] $Qualification, [System.Collections.IDictionary] $Result,
          [string] $ResultSha256, [string] $WorkflowSha256, [string] $Scope, [string] $ReleaseId,
          [string] $ReleaseManifestSha256, [string] $MigrationVersion)
    [void](Get-RowadRestoreDrillScope @{qualificationScope=$Scope})
    if($ReleaseId -notmatch '^[A-Za-z0-9._-]{1,128}$' -or $ReleaseManifestSha256 -notmatch '^[a-f0-9]{64}$' -or
       $MigrationVersion -notmatch '^[0-9]+([._][0-9]+)*$') { throw 'Restore qualification release/schema identity is invalid.' }
    if(($Result.elapsedSeconds -isnot [int] -and $Result.elapsedSeconds -isnot [long] -and
        $Result.elapsedSeconds -isnot [double] -and $Result.elapsedSeconds -isnot [decimal]) -or
        [double]::IsNaN([double]$Result.elapsedSeconds) -or [double]::IsInfinity([double]$Result.elapsedSeconds)) {
        throw 'Restore qualification duration must be a finite measured number.'
    }
    if($Qualification.schemaVersion -ne 2 -or $Result.schemaVersion -ne 2 -or
       $Qualification.state -ne 'PASSED' -or $Result.state -ne 'PASSED' -or
       $Qualification.qualificationScope -cne $Scope -or $Result.qualificationScope -cne $Scope -or
       $ResultSha256 -notmatch '^[a-f0-9]{64}$' -or $Qualification.resultSha256 -cne $ResultSha256 -or
       $Result.elapsedSeconds -le 0 -or $Result.elapsedSeconds -gt 7200) {
        throw 'Matching scoped restore qualification and hash-bound result are required.'
    }
    foreach($record in @($Qualification,$Result)) {
        if($record.releaseId -cne $ReleaseId -or $record.releaseManifestSha256 -cne $ReleaseManifestSha256 -or
           $record.migrationVersion -cne $MigrationVersion -or $record.snapshotId -notmatch '^[a-f0-9]{64}$') {
            throw 'Restore qualification differs from the recovered release identity.'
        }
    }
    if($Qualification.snapshotId -cne $Result.snapshotId -or $Qualification.cutoffUtc -cne $Result.cutoffUtc) {
        throw 'Restore qualification/result snapshot and cutoff differ.'
    }
    $counts=$Result.businessCounts
    if($counts -isnot [System.Collections.IDictionary] -or $counts.Count -ne 15 -or
       $WorkflowSha256 -notmatch '^[a-f0-9]{64}$' -or $Result.workflowSha256 -cne $WorkflowSha256) {
        throw 'Scoped recovery result has incomplete or changed inventory/workflow evidence.'
    }
    foreach($key in @('orders','payments','refunds','tasks','complaints','reviewEvents','taskLineClaims','fileObjects',
        'invoices','receipts','invoicePdfs','receiptPdfs','referencedFiles','taskAttachments','complaintAttachments')) {
        $value=$counts[$key]
        if(($value -isnot [int] -and $value -isnot [long]) -or $value -lt 0) { throw 'Scoped recovery inventory counts are invalid.' }
    }
    foreach($pair in @(@('referencedFileHashCount',[long]$counts.referencedFiles),
        @('documentHashCount',([long]$counts.invoicePdfs+[long]$counts.receiptPdfs)))) {
        $value=$Result[$pair[0]]
        if(($value -isnot [int] -and $value -isnot [long]) -or $value -ne $pair[1]) { throw 'Scoped recovery hash counts do not reconcile.' }
    }
    if($Scope -eq 'REPRESENTATIVE' -and ($counts.referencedFiles -lt 1 -or $counts.invoicePdfs -lt 1 -or
        $counts.receiptPdfs -lt 1 -or $Result.businessWritesPerformed -ne $true)) {
        throw 'Representative release qualification cannot be inferred from an empty/sparse snapshot-only result.'
    }
    if($Scope -eq 'SNAPSHOT_RECOVERY' -and ($Result.businessWritesPerformed -ne $false -or
        $Result.businessFingerprintBefore -notmatch '^[a-f0-9]{64}$' -or
        $Result.businessFingerprintBefore -cne $Result.businessFingerprintAfter)) {
        throw 'Snapshot-only recovery must preserve business rows without transaction seeding.'
    }
}
