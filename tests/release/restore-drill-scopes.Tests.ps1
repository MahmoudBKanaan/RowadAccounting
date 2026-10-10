[CmdletBinding()]
param([string] $ResultPath)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/Restore-DrillScope.ps1')
. (Join-Path $repo 'deployment/scripts/Restore-BusinessState.ps1')
. (Join-Path $repo 'deployment/scripts/Recovery-FileInventory.ps1')
$runId=[guid]::NewGuid().ToString('N')
$root=Join-Path 'C:\RowadBuildCache\disposable\restore-drill-scopes' $runId
$image='postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'
$dbId=$null
$base='C:\RowadBuildCache\disposable\20-05-recovery-probe'
$results=[Collections.Generic.List[object]]::new()
$restores=[Collections.Generic.List[object]]::new()
$target=$null
function Checked([string] $Step) { if($LASTEXITCODE -ne 0) { throw "$Step failed." } }
function Query([string] $Database,[string] $Statement) {
    $out=& docker exec -u postgres $dbId psql -X -At -v ON_ERROR_STOP=1 -U postgres -d $Database -c $Statement|Out-String
    Checked 'Disposable recovery-scope SQL'
    return $out.Trim()
}
function ExpectReject([string] $Name,[scriptblock] $Action) {
    $rejected=$false
    try { & $Action|Out-Null } catch { $rejected=$true }
    if(-not $rejected) { throw "Invalid recovery scope case accepted: $Name" }
    $results.Add(@{name=$Name;state='PASS';expected='REJECT'})
}
function Clone($Value) { return $Value|ConvertTo-Json -Depth 25|ConvertFrom-Json -AsHashtable -DateKind String }
try {
    if(Test-Path -LiteralPath $root) { throw 'Disposable scope fixture already exists.' }
    [void](New-Item -ItemType Directory -Path $root)
    [IO.File]::WriteAllText((Join-Path $root 'ROWAD_DISPOSABLE.marker'),$runId)
    # Import the protected synthetic bundle factory only, never its test entry.
    $tokens=$null;$errors=$null
    $ast=[Management.Automation.Language.Parser]::ParseFile((Join-Path $repo 'tests/release/recovery-manifest.Tests.ps1'),[ref]$tokens,[ref]$errors)
    if($errors.Count) { throw 'Bundle fixture factory did not parse.' }
    foreach($name in @('Protect','Mk','Put','Sha','Fixture')) {
        Invoke-Expression $ast.Find({param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq $name},$true).Extent.Text
    }
    $dbId=(& docker run -d --pull never --network none --name ('rowad-scope-'+$runId.Substring(0,12)) --label "rowad.restore.scope=$runId" --env POSTGRES_HOST_AUTH_METHOD=trust $image|Out-String).Trim()
    Checked 'Create disposable PostgreSQL'
    $ready=$false
    for($i=0;$i -lt 60;$i++) {
        & docker exec -u postgres $dbId sh -c 'test "$(cat /proc/1/comm)" = postgres && pg_isready -U postgres -d postgres' *> $null
        if($LASTEXITCODE -eq 0) { $ready=$true;break }
        Start-Sleep -Seconds 1
    }
    if(-not $ready) { throw 'PostgreSQL did not become ready.' }
    [void](Query postgres 'CREATE ROLE rowad_migrator LOGIN; CREATE ROLE rowad_runtime LOGIN; CREATE ROLE rowad_backup LOGIN; GRANT pg_read_all_data TO rowad_backup;')
    $migrations=@(Get-ChildItem -LiteralPath (Join-Path $repo 'backend/src/main/resources/db/migration') -Filter '*.sql' -File|Sort-Object { [int]($_.BaseName -replace '^V([0-9]+)__.*$','$1') })
    if($migrations.Count -eq 0) { throw 'No executable migrations found.' }
    for($i=0;$i -lt $migrations.Count;$i++) {
        if($migrations[$i].Name -notmatch '^V([0-9]+)__' -or [int]$Matches[1] -ne $i+1) {
            throw 'Executable migration chain is incomplete or ambiguous.'
        }
    }
    $latestMigration = [string]$migrations.Count
    $migrationHashes=@{}
    & docker exec $dbId mkdir /tmp/migrations
    Checked 'Create migration fixture folder'
    foreach($migration in $migrations) {
        $migrationHashes[$migration.Name]=Sha $migration.FullName
        & docker cp $migration.FullName "${dbId}:/tmp/migrations/$($migration.Name)" *> $null
        Checked 'Copy exact uploaded migration'
    }
    $ordinal=0
    foreach($scenario in @("pristine-v$latestMigration-empty-before-bootstrap","configured-v$latestMigration-empty-one-manager",'representative-relaxed-schema-rich','sparse-complaint-file-zero-documents')) {
        $ordinal++
        & docker exec -u postgres $dbId createdb -U postgres -O rowad_migrator rowad_source
        Checked 'Create source fixture'
        [void](Query rowad_source 'ALTER SCHEMA public OWNER TO rowad_migrator;')
        if($ordinal -le 2) {
            # Actual current migration SQL executes in transaction order. The
            # facts below are bundle-fixture metadata, not a Flyway runner proof.
            foreach($migration in $migrations) {
                $sql="SET ROLE rowad_migrator;`n"+[IO.File]::ReadAllText($migration.FullName)
                $sql|& docker exec -i -u postgres $dbId psql -X -q --single-transaction -v ON_ERROR_STOP=1 -U postgres -d rowad_source *> (Join-Path $root 'migration-last.log')
                Checked "Apply $($migration.Name) to empty fixture"
            }
            if($ordinal -eq 2) {
                [void](Query rowad_source "INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,active,must_change_password) VALUES ('00000000-0000-0000-0000-000000000002','configured_manager','configured_manager','Configured manager','test-only-unused-hash',true,false); INSERT INTO user_role(id,user_id,role_id) SELECT gen_random_uuid(),'00000000-0000-0000-0000-000000000002',id FROM app_role WHERE code='SYSTEM_MANAGER'; UPDATE manager_bootstrap SET consumed_at=CURRENT_TIMESTAMP,manager_user_id='00000000-0000-0000-0000-000000000002' WHERE singleton_id=1;")
            }
        } else {
            & docker cp (Join-Path $PSScriptRoot 'fixtures/restored-business-state.sql') "${dbId}:/tmp/rich.sql" *> $null
            Checked 'Copy rich representative column fixture'
            & docker exec -u postgres $dbId psql -X -q -v ON_ERROR_STOP=1 -U postgres -d rowad_source -f /tmp/rich.sql *> $null
            Checked 'Seed rich representative source only'
            [void](Query rowad_source "ALTER TABLE file_object ADD COLUMN storage_key uuid; UPDATE file_object SET storage_key=id; UPDATE invoice SET render_state='READY',pdf_bytes=decode('255044462d73796e746865746963','hex'),pdf_sha256=encode(sha256(decode('255044462d73796e746865746963','hex')),'hex'),rendered_at=issued_at; UPDATE receipt SET render_state='READY',pdf_bytes=decode('255044462d73796e746865746963','hex'),pdf_sha256=encode(sha256(decode('255044462d73796e746865746963','hex')),'hex'),rendered_at=issued_at;")
            if($ordinal -eq 4) {
                [void](Query rowad_source 'TRUNCATE invoice,receipt,order_payment,order_refund,sales_order,order_line,production_task,task_attachment,task_order_line,task_order_line_claim,task_line_application_option,order_review_event; DELETE FROM file_object WHERE id NOT IN (SELECT file_id FROM complaint_attachment);')
            }
        }
        $fixture=Fixture $false $false $true
        $sourceQuery={param($q) Query rowad_source $q}
        $sourceCounts=Get-RowadRecoveryBusinessCounts -Query $sourceQuery
        $sourceFingerprint=Get-RowadRecoveryBusinessFingerprint -Query $sourceQuery
        $records=@((Query rowad_source @'
SELECT row_to_json(r)::text FROM (SELECT f.id AS "fileId",f.storage_key AS "storageKey",
 (SELECT count(*) FROM task_attachment a WHERE a.file_id=f.id) AS "taskCount",
 (SELECT count(*) FROM complaint_attachment a WHERE a.file_id=f.id) AS "complaintCount"
 FROM file_object f WHERE EXISTS(SELECT 1 FROM task_attachment a WHERE a.file_id=f.id)
 OR EXISTS(SELECT 1 FROM complaint_attachment a WHERE a.file_id=f.id) ORDER BY f.id) r
'@) -split '\r?\n'|Where-Object {$_}|ForEach-Object {$_|ConvertFrom-Json -AsHashtable -DateKind String})
        $csv=[Collections.Generic.List[string]]::new()
        $csv.Add('file_id,storage_key,byte_size,sha256,attachment_count,task_attachment_count,complaint_attachment_count')
        foreach($record in $records) {
            $blob=Join-Path $fixture.Root "uploads/final/$($record.storageKey)/blob"
            Mk (Split-Path -Parent $blob)
            Put $blob ("synthetic-$($record.fileId)")
            $bytes=(Get-Item -LiteralPath $blob).Length;$digest=Sha $blob
            [void](Query rowad_source "UPDATE file_object SET byte_size=$bytes,sha256='$digest' WHERE id='$($record.fileId)';")
            $csv.Add("$($record.fileId),$($record.storageKey),$bytes,$digest,$([long]$record.taskCount+[long]$record.complaintCount),$($record.taskCount),$($record.complaintCount)")
        }
        $sourceFingerprint=Get-RowadRecoveryBusinessFingerprint -Query $sourceQuery
        Put (Join-Path $fixture.Root 'references.csv') (($csv -join "`n")+"`n")
        $facts=Get-Content -LiteralPath (Join-Path $fixture.Root 'database-facts.json') -Raw|ConvertFrom-Json -AsHashtable -DateKind String
        $facts.companySettingsCount=if($ordinal -le 2){1}else{1}
        $facts.brandAssetCount=0
        $facts.invoiceCount=$sourceCounts.invoices;$facts.receiptCount=$sourceCounts.receipts
        $facts.invoicePdfCount=$sourceCounts.invoicePdfs;$facts.receiptPdfCount=$sourceCounts.receiptPdfs
        $facts.referencedFileCount=$sourceCounts.referencedFiles;$facts.referencedStorageKeyCount=$sourceCounts.referencedFiles
        $facts.attachmentReferenceCount=[long]$sourceCounts.taskAttachments+[long]$sourceCounts.complaintAttachments
        $facts.referenceCounts=@{task_attachment=$sourceCounts.taskAttachments;complaint_attachment=$sourceCounts.complaintAttachments}
        Put (Join-Path $fixture.Root 'database-facts.json') ($facts|ConvertTo-Json -Depth 8)
        & docker exec -u postgres $dbId pg_dump -Fc --no-owner -U postgres -d rowad_source -f /tmp/source.dump
        Checked 'Dump actual source fixture'
        $archive=Join-Path $base "$($fixture.Id).dump"
        & docker cp "${dbId}:/tmp/source.dump" $archive *> $null
        Checked 'Retain actual custom-format archive'
        $list=& docker exec -u postgres $dbId pg_restore --list /tmp/source.dump|Out-String
        Checked 'List actual archive'
        Put (Join-Path $base "$($fixture.Id).list") $list
        $dumpRecord=Get-Content -LiteralPath (Join-Path $base "$($fixture.Id).recovery.json") -Raw|ConvertFrom-Json -AsHashtable -DateKind String
        $dumpRecord.dumpSha256=Sha $archive;$dumpRecord.listSha256=Sha (Join-Path $base "$($fixture.Id).list")
        Put (Join-Path $base "$($fixture.Id).recovery.json") ($dumpRecord|ConvertTo-Json)
        & pwsh -NoProfile -File (Join-Path $repo 'deployment/scripts/Build-RecoveryManifest.ps1') -GenerationDirectory $fixture.Root -UploadRoot (Join-Path $fixture.Root 'uploads') -ConfigRoot (Join-Path $fixture.Root 'config') -SecretRoot (Join-Path $fixture.Root 'secrets') -ReleaseBundle (Join-Path $fixture.Root 'release') -ApprovedReleaseManifestSha256 $fixture.ApprovedHash -DisposableProbe *> (Join-Path $root "builder-$ordinal.log")
        Checked 'Build coordinated production recovery manifest'
        $manifest=Get-Content -LiteralPath (Join-Path $fixture.Root 'recovery-manifest.json') -Raw|ConvertFrom-Json -AsHashtable -DateKind String
        & docker exec -u postgres $dbId dropdb -U postgres rowad_source
        Checked 'Make source unavailable before recovery checks'
        $target="restored_scope_$ordinal"
        & docker exec -u postgres $dbId createdb -U postgres -O rowad_migrator $target
        Checked 'Create fresh isolated destination'
        if((Query $target "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'") -ne '0') { throw 'Restore destination is not empty.' }
        & docker exec -u postgres $dbId pg_restore --single-transaction --exit-on-error --no-owner -U postgres -d $target /tmp/source.dump
        Checked 'Restore into empty destination'
        $queryRestored={param($q) Query $target $q}
        $inventory=Assert-RowadRecoveryFileInventory -Manifest $manifest -ResolveFile {param($p)
            if($p -match '^/staging/') { return Join-Path $base $p.Substring('/staging/'.Length).Replace('/','\') }
            if($p -match '^/uploads/') { return Join-Path $fixture.Root $p.TrimStart('/').Replace('/','\') }
            throw 'Unexpected fixture inventory path.'
        }
        [void](Assert-RowadRestoredFileReferences -Query $queryRestored -Manifest $manifest -Records $inventory.Records)
        [void](Assert-RowadRestoredBusinessState -Query $queryRestored)
        $counts=Get-RowadRecoveryBusinessCounts -Query $queryRestored
        $verified=@{referencedFileHashCount=$counts.referencedFiles;documentHashCount=([long]$counts.invoicePdfs+[long]$counts.receiptPdfs);
          existing=@{invoice=@{id='00000000-0000-0000-0000-000000000900';sha256=('a'*64)};receipt=@{id='00000000-0000-0000-0000-000000000400';sha256=('b'*64)};file=@{id='00000000-0000-0000-0000-000000000800';sha256=('c'*64)}}}
        $scopeFacts=Assert-RowadRestoreDrillCounts -Scope SNAPSHOT_RECOVERY -Counts $counts -Manifest $manifest -Verified $verified
        $before=Get-RowadRecoveryBusinessFingerprint -Query $queryRestored
        $script:representativeInvoked=$false;$script:snapshotInvoked=$false
        Invoke-RowadScopedRestoreWorkflow -Scope SNAPSHOT_RECOVERY -SnapshotRecovery {$script:snapshotInvoked=$true} -Representative {throw 'Empty/snapshot scope entered mutating workflow.'}
        $after=Get-RowadRecoveryBusinessFingerprint -Query $queryRestored
        if(-not $script:snapshotInvoked -or $sourceFingerprint -ne $before -or $before -ne $after) { throw 'Snapshot scope changed retained business rows.' }
        if($ordinal -eq 3) {
            $representativeCounts=Clone $counts
            [void](Assert-RowadRestoreDrillCounts -Scope REPRESENTATIVE -Counts $counts -Manifest $manifest -Verified $verified)
            Invoke-RowadScopedRestoreWorkflow -Scope REPRESENTATIVE -SnapshotRecovery {throw 'Representative scope entered snapshot-only workflow.'} -Representative {$script:representativeInvoked=$true}
            if(-not $script:representativeInvoked) { throw 'Representative dispatch did not run.' }
        } else { ExpectReject "$scenario-cannot-masquerade-as-representative" {Assert-RowadRestoreDrillCounts -Scope REPRESENTATIVE -Counts $counts -Manifest $manifest -Verified $verified} }
        $wrongVerified=Clone $verified;$wrongVerified.documentHashCount=[long]$verified.documentHashCount+1
        ExpectReject "$scenario-wrong-independent-document-count" {Assert-RowadRestoreDrillCounts -Scope SNAPSHOT_RECOVERY -Counts $counts -Manifest $manifest -Verified $wrongVerified}
        $wrongManifest=Clone $manifest;$wrongManifest.finalizedFiles.uniqueCount=[long]$manifest.finalizedFiles.uniqueCount+1
        ExpectReject "$scenario-wrong-manifest-file-count" {Assert-RowadRestoreDrillCounts -Scope SNAPSHOT_RECOVERY -Counts $counts -Manifest $wrongManifest -Verified $verified}
        $wrongVerified=Clone $verified;$wrongVerified.referencedFileHashCount=-1
        ExpectReject "$scenario-negative-file-count" {Assert-RowadRestoreDrillCounts -Scope SNAPSHOT_RECOVERY -Counts $counts -Manifest $manifest -Verified $wrongVerified}
        $restores.Add(@{name=$scenario;state='PASS';schema=$(if($ordinal -le 2){"V1-V$latestMigration SQL applied with actual constraints/ACLs"}else{'Representative relaxed column fixture'});
          fixtureRoot=$fixture.Root;archivePath=$archive;archiveSha256=(Sha $archive);sourceUnavailableBeforeVerification=$true;
          targetDatabase=$target;targetFreshAndEmptyBeforeRestore=$true;scopeFacts=$scopeFacts;sourceBusinessFingerprint=$sourceFingerprint;
          restoredBusinessFingerprintBefore=$before;restoredBusinessFingerprintAfter=$after;businessRowsUnchanged=$true;
          representativeWorkflowNeverInvokedForSnapshotScope=$true;sourceUserCount=(Query $target 'SELECT count(*) FROM app_user')})
        Write-Host "PASS fresh restored $scenario; counts and retained rows unchanged."
    }
    ExpectReject 'unknown-scope-fails-closed' {Get-RowadRestoreDrillScope @{qualificationScope='UNKNOWN'}}
    $invalid=Clone $verified;$invalid.documentHashCount=0.5
    ExpectReject 'fractional-count-is-not-a-valid-zero' {Assert-RowadRestoreDrillCounts -Scope SNAPSHOT_RECOVERY -Counts $counts -Manifest $manifest -Verified $invalid}
    $record=@{schemaVersion=2;state='PASSED';qualificationScope='SNAPSHOT_RECOVERY';snapshotId=('b'*64);cutoffUtc='2026-09-01T00:00:00Z';
      releaseId='fixture-release';releaseManifestSha256=('a'*64);migrationVersion='46';elapsedSeconds=10;businessWritesPerformed=$false;
      businessFingerprintBefore=('c'*64);businessFingerprintAfter=('c'*64);businessCounts=(Clone $counts);workflowSha256=('9'*64);referencedFileHashCount=$counts.referencedFiles;documentHashCount=([long]$counts.invoicePdfs+[long]$counts.receiptPdfs)}
    $qual=Clone $record;$qual.resultSha256=('d'*64)
    Assert-RowadRestoreQualification -Qualification $qual -Result $record -ResultSha256 ('d'*64) -WorkflowSha256 ('9'*64) -Scope SNAPSHOT_RECOVERY -ReleaseId fixture-release -ReleaseManifestSha256 ('a'*64) -MigrationVersion 46
    $results.Add(@{name='snapshot-only-qualified-result-accepted';state='PASS';expected='ACCEPT'})
    ExpectReject 'snapshot-only-cannot-qualify-representative-release' {Assert-RowadRestoreQualification -Qualification $qual -Result $record -ResultSha256 ('d'*64) -WorkflowSha256 ('9'*64) -Scope REPRESENTATIVE -ReleaseId fixture-release -ReleaseManifestSha256 ('a'*64) -MigrationVersion 46}
    $bad=Clone $record;$bad.businessWritesPerformed=$true
    ExpectReject 'snapshot-only-with-business-writes-rejected' {Assert-RowadRestoreQualification -Qualification $qual -Result $bad -ResultSha256 ('d'*64) -WorkflowSha256 ('9'*64) -Scope SNAPSHOT_RECOVERY -ReleaseId fixture-release -ReleaseManifestSha256 ('a'*64) -MigrationVersion 46}
    $bad=Clone $record;$bad.businessFingerprintAfter=('e'*64)
    ExpectReject 'snapshot-only-with-changed-business-rows-rejected' {Assert-RowadRestoreQualification -Qualification $qual -Result $bad -ResultSha256 ('d'*64) -WorkflowSha256 ('9'*64) -Scope SNAPSHOT_RECOVERY -ReleaseId fixture-release -ReleaseManifestSha256 ('a'*64) -MigrationVersion 46}
    ExpectReject 'qualification-result-hash-mismatch-rejected' {Assert-RowadRestoreQualification -Qualification $qual -Result $record -ResultSha256 ('e'*64) -WorkflowSha256 ('9'*64) -Scope SNAPSHOT_RECOVERY -ReleaseId fixture-release -ReleaseManifestSha256 ('a'*64) -MigrationVersion 46}
    ExpectReject 'different-release-representative-evidence-rejected' {Assert-RowadRestoreQualification -Qualification $qual -Result $record -ResultSha256 ('d'*64) -WorkflowSha256 ('9'*64) -Scope SNAPSHOT_RECOVERY -ReleaseId another-release -ReleaseManifestSha256 ('a'*64) -MigrationVersion 46}
    $rep=Clone $record;$rep.snapshotId=('e'*64);$rep.cutoffUtc='2026-08-31T00:00:00Z';$rep.qualificationScope='REPRESENTATIVE';$rep.businessWritesPerformed=$true;$rep.businessCounts=$representativeCounts;$rep.referencedFileHashCount=$representativeCounts.referencedFiles;$rep.documentHashCount=[long]$representativeCounts.invoicePdfs+[long]$representativeCounts.receiptPdfs
    $repQual=Clone $rep;$repQual.resultSha256=('f'*64)
    Assert-RowadRestoreQualification -Qualification $repQual -Result $rep -ResultSha256 ('f'*64) -WorkflowSha256 ('9'*64) -Scope REPRESENTATIVE -ReleaseId fixture-release -ReleaseManifestSha256 ('a'*64) -MigrationVersion 46
    $results.Add(@{name='separate-representative-same-release-other-snapshot-accepted';state='PASS';expected='ACCEPT';representativeSnapshotId=$rep.snapshotId;snapshotRecoveryId=$record.snapshotId;representativeCutoffUtc=$rep.cutoffUtc;snapshotRecoveryCutoffUtc=$record.cutoffUtc})
    $fakeRepresentative=Clone $record;$fakeRepresentative.qualificationScope='REPRESENTATIVE';$fakeRepresentative.businessWritesPerformed=$true
    $fakeQualification=Clone $fakeRepresentative;$fakeQualification.resultSha256=('f'*64)
    ExpectReject 'sparse-evidence-relabelled-as-representative-rejected' {Assert-RowadRestoreQualification -Qualification $fakeQualification -Result $fakeRepresentative -ResultSha256 ('f'*64) -WorkflowSha256 ('9'*64) -Scope REPRESENTATIVE -ReleaseId fixture-release -ReleaseManifestSha256 ('a'*64) -MigrationVersion 46}
    $badDuration=Clone $record;$badDuration.elapsedSeconds=$true
    ExpectReject 'boolean-duration-is-not-a-measurement' {Assert-RowadRestoreQualification -Qualification $qual -Result $badDuration -ResultSha256 ('d'*64) -WorkflowSha256 ('9'*64) -Scope SNAPSHOT_RECOVERY -ReleaseId fixture-release -ReleaseManifestSha256 ('a'*64) -MigrationVersion 46}
    ExpectReject 'changed-workflow-evidence-rejected' {Assert-RowadRestoreQualification -Qualification $qual -Result $record -ResultSha256 ('d'*64) -WorkflowSha256 ('8'*64) -Scope SNAPSHOT_RECOVERY -ReleaseId fixture-release -ReleaseManifestSha256 ('a'*64) -MigrationVersion 46}
    $old=Clone $repQual;$old.schemaVersion=1
    ExpectReject 'unscoped-historical-qualification-not-current-proof' {Assert-RowadRestoreQualification -Qualification $old -Result $rep -ResultSha256 ('f'*64) -WorkflowSha256 ('9'*64) -Scope REPRESENTATIVE -ReleaseId fixture-release -ReleaseManifestSha256 ('a'*64) -MigrationVersion 46}
    $result=@{instruction=16;state='PASS';checkedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');runId=$runId;fixtureRoot=$root;
      containerId=$dbId;databaseNetwork='none';databasePortPublished=$false;image=$image;freshArchiveRestores=@($restores.ToArray());
      scopeAndQualificationChecks=@($results.ToArray());migrationSourceSha256=$migrationHashes;
      helperSha256=(Sha (Join-Path $repo 'deployment/scripts/Restore-DrillScope.ps1'));productionTouched=$false;
      actualFlywayRunner='NOT RUN (current migration SQL applied directly in disposable schema)';
      fullRepresentativeBrowserWorkflow='NOT RUN';installedHostDrill='NOT RUN';offlineBundleMetadata='SYNTHETIC FIXTURE'}
    $json=$result|ConvertTo-Json -Depth 20
    Put (Join-Path $root 'result.json') $json
    if($ResultPath) { Put ([IO.Path]::GetFullPath($ResultPath)) $json }
    Write-Host "PASS $($restores.Count) fresh archive restores and $($results.Count) scope/qualification checks; production untouched."
} finally {
    if($dbId) {
        $label=(& docker inspect --format '{{ index .Config.Labels "rowad.restore.scope" }}' $dbId|Out-String).Trim()
        if($LASTEXITCODE -ne 0 -or $label -ne $runId) { throw 'Disposable cleanup ownership mismatch.' }
        & docker rm -f -v $dbId *> $null
        Checked 'Remove owned disposable container and anonymous volume'
    }
}
