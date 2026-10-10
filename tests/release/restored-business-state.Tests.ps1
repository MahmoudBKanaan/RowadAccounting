[CmdletBinding()]
param([string] $ResultPath, [string] $MigratedArchivePath, [string] $MigratedArchiveSha256)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$helper=Join-Path $repo 'deployment/scripts/Restore-BusinessState.ps1'
$hostScript=Join-Path $repo 'deployment/scripts/Restore-Host.ps1'
$fixture=Join-Path $PSScriptRoot 'fixtures/restored-business-state.sql'
$runId=[guid]::NewGuid().ToString('N')
$root=Join-Path 'C:\RowadBuildCache\disposable\restored-business-state' $runId
$image='postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'
$name='rowad-restore-business-'+$runId.Substring(0,12)
$dbId=$null
$verifiedDatabase=$null
$cases=[Collections.Generic.List[object]]::new()
function Checked([string] $Step) { if($LASTEXITCODE -ne 0) { throw "$Step failed." } }
function Query([string] $Database,[string] $Statement) {
    $out=& docker exec -u postgres $dbId psql -X -A -t -v ON_ERROR_STOP=1 -U postgres -d $Database -c $Statement | Out-String
    Checked 'Disposable business-state query'
    return $out.Trim()
}
function Sql([string] $Id,[string] $Statement) {
    if($Id -ne $dbId -or $verifiedDatabase -notmatch '^restored_case_[0-9]{4}$') { throw 'Validator attempted an unowned/source database.' }
    return Query $verifiedDatabase $Statement
}
function Id([int] $Value) { return ('00000000-0000-0000-0000-{0:D12}' -f $Value) }
function Fingerprint([string] $Database) {
    # Entire retained rows, independently of all production invariant queries.
    # This includes historical notes/actors, tombstones, JSON/HTML and PDF bytes.
    $tables=@('app_user','app_role','user_role','role_permission','manager_bootstrap',
      'sales_order','order_line','order_payment','order_refund','invoice','receipt','brand_asset',
      'production_task','task_order_line','task_order_line_claim','application_option',
      'task_line_application_option','file_object','task_attachment','complaint','complaint_attachment','order_review_event')
    $pairs=foreach($table in $tables) {
        "'$table',(SELECT coalesce(jsonb_agg(to_jsonb(t) ORDER BY to_jsonb(t)::text),'[]'::jsonb) FROM $table t)"
    }
    return Query $Database ("SELECT encode(sha256(convert_to(jsonb_build_object("+($pairs -join ',')+")::text,'UTF8')),'hex')")
}
try {
    if(Test-Path -LiteralPath $root) { throw 'Disposable fixture already exists.' }
    [void](New-Item -ItemType Directory -Path (Join-Path $root 'cases') -Force)
    [IO.File]::WriteAllText((Join-Path $root 'ROWAD_DISPOSABLE.marker'),$runId)
    Copy-Item -LiteralPath $fixture -Destination (Join-Path $root 'fixture.sql')
    . $helper
    $tokens=$null; $errors=$null
    $ast=[Management.Automation.Language.Parser]::ParseFile($hostScript,[ref]$tokens,[ref]$errors)
    if($errors.Count) { throw 'Restore-Host failed syntax validation.' }
    $definition=$ast.Find({param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'AssertBusinessInvariants'},$true).Extent.Text
    [IO.File]::WriteAllText((Join-Path $root 'financial-validator-function.ps1'),$definition)
    Invoke-Expression $definition
    $dbId=(& docker run -d --pull never --network none --name $name --label "rowad.restore.business=$runId" --env POSTGRES_HOST_AUTH_METHOD=trust $image | Out-String).Trim()
    Checked 'Create disposable PostgreSQL'
    if($dbId -notmatch '^[a-f0-9]{64}$') { throw 'Invalid disposable container identity.' }
    $ready=$false
    for($i=0;$i -lt 60;$i++) {
        & docker exec -u postgres $dbId sh -c 'test "$(cat /proc/1/comm)" = postgres && pg_isready -U postgres -d postgres' *> $null
        if($LASTEXITCODE -eq 0) { $ready=$true; break }
        Start-Sleep -Seconds 1
    }
    if(-not $ready) { throw 'PostgreSQL did not become ready.' }
    & docker cp $fixture "${dbId}:/tmp/fixture.sql"
    Checked 'Copy fixture schema and seeds'
    $samples=@(
      @{name='multiple-protected-managers-historical-actors-and-labels-tombstone-installments';accept=$true;change=''},
      @{name='single-active-protected-manager';accept=$true;change="UPDATE app_user SET active=false WHERE id='$(Id 3)';"},
      @{name='complaint-attachments-optional';accept=$true;change='DELETE FROM complaint_attachment;'},
      @{name='current-investigation-matches-history';accept=$true;change="UPDATE sales_order SET review_status='INVESTIGATING',review_note='Required proof',reviewed_at='2026-09-01T00:02:00Z' WHERE id='$(Id 100)'; DELETE FROM order_review_event WHERE id='$(Id 701)';"},
      @{name='accepted-review-optional-note-null';accept=$true;change="UPDATE sales_order SET review_note=NULL WHERE id='$(Id 100)'; UPDATE order_review_event SET note=NULL WHERE id='$(Id 701)';"},
      @{name='review-reset-history-retained-after-configured-edit';accept=$true;change="UPDATE sales_order SET manual_review_required=false,review_status='NONE' WHERE id='$(Id 110)'; UPDATE order_line SET manual_price_used=false WHERE id='$(Id 210)';"},
      @{name='historical-links-retained-after-installment-refund';accept=$true;change="UPDATE sales_order SET status='REFUNDED' WHERE id='$(Id 100)'; INSERT INTO order_refund VALUES ('$(Id 500)','$(Id 100)','$(Id 301)',100,15,115,'2026-09-01T04:00:00Z');"},
      @{name='ready-document-original-bytes-and-digest';accept=$true;change="UPDATE receipt SET render_state='READY',pdf_bytes=decode('255044462d73796e746865746963','hex'),pdf_sha256=encode(sha256(decode('255044462d73796e746865746963','hex')),'hex'),rendered_at=issued_at+interval '1 minute';"},
      @{name='retained-logo-snapshot-version';accept=$true;change="INSERT INTO brand_asset VALUES ('$(Id 950)',2,encode(sha256(decode('010203','hex')),'hex'),decode('010203','hex')); UPDATE invoice SET logo_asset_id='$(Id 950)',logo_version=2,snapshot_json=jsonb_set(snapshot_json,'{assets}',(snapshot_json->'assets')||jsonb_build_object('logoAssetId','$(Id 950)','logoVersion',2,'logoSha256',encode(sha256(decode('010203','hex')),'hex')));"},
      @{name='pristine-before-bootstrap-no-fake-business-rows';accept=$true;change='TRUNCATE app_user,user_role,sales_order,order_line,order_payment,order_refund,invoice,receipt,brand_asset,production_task,task_order_line,task_order_line_claim,task_line_application_option,file_object,task_attachment,complaint,complaint_attachment,order_review_event; UPDATE manager_bootstrap SET consumed_at=NULL,manager_user_id=NULL;'},
      @{name='accepted-complaint-null-required-reply';group='complaints';change="UPDATE complaint SET decision_reply=NULL WHERE id='$(Id 811)';"},
      @{name='rejected-complaint-blank-required-reply';group='complaints';change="UPDATE complaint SET decision_reply='  ' WHERE id='$(Id 812)';"},
      @{name='pending-complaint-decision-metadata';group='complaints';change="UPDATE complaint SET decision_reply='Unexpected' WHERE id='$(Id 810)';"},
      @{name='complaint-decision-missing-actor';group='complaints';change="UPDATE complaint SET decided_by='$(Id 999)' WHERE id='$(Id 811)';"},
      @{name='complaint-decision-before-submission';group='complaints';change="UPDATE complaint SET decided_at=created_at-interval '1 second' WHERE id='$(Id 811)';"},
      @{name='complaint-missing-submitter';group='complaints';change="UPDATE complaint SET submitted_by='$(Id 999)' WHERE id='$(Id 810)';"},
      @{name='complaint-file-missing';group='complaintFiles';change="DELETE FROM file_object WHERE id='$(Id 801)';"},
      @{name='complaint-file-foreign-uploader';group='complaintFiles';change="UPDATE file_object SET uploader_id='$(Id 2)' WHERE id='$(Id 801)';"},
      @{name='complaint-file-foreign-submitter';group='complaintFiles';change="UPDATE complaint_attachment SET submitted_by='$(Id 2)';"},
      @{name='complaint-file-duplicate-reference';group='complaintFiles';change='INSERT INTO complaint_attachment SELECT * FROM complaint_attachment;'},
      @{name='complaint-file-invalid-checksum';group='complaintFiles';change="UPDATE file_object SET sha256='not-a-checksum' WHERE id='$(Id 801)';"},
      @{name='linked-task-missing-permanent-claim';group='taskClaims';change="DELETE FROM task_order_line_claim WHERE order_line_id='$(Id 200)';"},
      @{name='linked-task-claimed-by-other-task';group='taskClaims';change="UPDATE task_order_line_claim SET first_task_id='$(Id 602)' WHERE order_line_id='$(Id 200)';"},
      @{name='tombstone-order-line-missing';group='taskClaims';change="INSERT INTO task_order_line_claim VALUES ('$(Id 999)','$(Id 601)');"},
      @{name='linked-task-foreign-order-creator';group='taskClaims';change="UPDATE production_task SET created_by='$(Id 2)' WHERE id='$(Id 600)';"},
      @{name='linked-task-unpaid-order';group='taskClaims';change="UPDATE sales_order SET status='PENDING_PAYMENT' WHERE id='$(Id 100)';"},
      @{name='linked-task-bad-deadline';group='taskClaims';change="UPDATE production_task SET delivery_deadline_at=delivery_deadline_at+interval '1 hour' WHERE id='$(Id 600)';"},
      @{name='task-links-cross-orders';group='taskClaims';change="INSERT INTO task_order_line VALUES ('$(Id 600)','$(Id 220)',2); UPDATE task_order_line_claim SET first_task_id='$(Id 600)' WHERE order_line_id='$(Id 220)';"},
      @{name='task-attachment-foreign-line';group='taskResources';change="UPDATE task_attachment SET order_line_id='$(Id 220)';"},
      @{name='task-option-unlinked-line';group='taskResources';change="UPDATE task_line_application_option SET order_line_id='$(Id 220)';"},
      @{name='task-option-missing-definition';group='taskResources';change='DELETE FROM application_option;'},
      @{name='task-option-blank-snapshot-label';group='taskResources';change="UPDATE task_line_application_option SET label_snapshot=' ';"},
      @{name='payment-document-whole-order-instead-of-installment';group='documents';change="UPDATE receipt SET snapshot_json=jsonb_set(snapshot_json,'{paidGross}',to_jsonb('115.00'::text)) WHERE id='$(Id 400)';"},
      @{name='payment-document-wrong-net';group='documents';change="UPDATE receipt SET snapshot_json=jsonb_set(snapshot_json,'{paidNet}',to_jsonb('49.00'::text)) WHERE id='$(Id 400)';"},
      @{name='document-foreign-order-snapshot';group='documents';change="UPDATE invoice SET snapshot_json=jsonb_set(snapshot_json,'{order,id}',to_jsonb('$(Id 120)'::text));"},
      @{name='document-changed-line-snapshot';group='documents';change="UPDATE invoice SET snapshot_json=jsonb_set(snapshot_json,'{order,lines,0,nameAr}',to_jsonb('Wrong name'::text));"},
      @{name='document-empty-html';group='documents';change="UPDATE invoice SET snapshot_html='  ';"},
      @{name='document-buyer-name-mismatch';group='documents';change="UPDATE invoice SET snapshot_json=jsonb_set(snapshot_json,'{order,buyer,name}',to_jsonb('Wrong buyer'::text));"},
      @{name='document-buyer-phone-mismatch';group='documents';change="UPDATE invoice SET snapshot_json=jsonb_set(snapshot_json,'{order,buyer,phone}',to_jsonb('0599999999'::text));"},
      @{name='document-line-quantity-mismatch';group='documents';change="UPDATE invoice SET snapshot_json=jsonb_set(snapshot_json,'{order,lines,0,quantity}',to_jsonb('2.000'::text));"},
      @{name='document-line-price-mismatch';group='documents';change="UPDATE invoice SET snapshot_json=jsonb_set(snapshot_json,'{order,lines,0,appliedUnitGross}',to_jsonb('110.00'::text));"},
      @{name='document-discount-snapshot-mismatch';group='documents';change="UPDATE invoice SET snapshot_json=jsonb_set(snapshot_json,'{order,totals,discount}',to_jsonb('5.00'::text));"},
      @{name='modern-buyer-identity-field-missing';group='documents';change="UPDATE receipt SET snapshot_json=snapshot_json#-'{order,buyer,billingType}' WHERE id='$(Id 400)';"},
      @{name='document-ready-missing-original-pdf';group='documents';change="UPDATE invoice SET render_state='READY';"},
      @{name='document-original-pdf-digest-mismatch';group='documents';change="UPDATE invoice SET render_state='READY',pdf_bytes=decode('010203','hex'),pdf_sha256=repeat('a',64),rendered_at=issued_at;"},
      @{name='document-pending-has-rendered-bytes';group='documents';change="UPDATE invoice SET pdf_bytes=decode('010203','hex');"},
      @{name='document-missing-retained-logo';group='documents';change="UPDATE invoice SET logo_asset_id='$(Id 950)',logo_version=1;"},
      @{name='installment-cumulative-total-wrong';group='documents';change="UPDATE receipt SET snapshot_json=jsonb_set(snapshot_json,'{totalPaid}',to_jsonb('60.00'::text)) WHERE id='$(Id 400)';"},
      @{name='modern-installment-remaining-balance-missing';group='documents';change="UPDATE receipt SET snapshot_json=snapshot_json-'remainingBalance' WHERE id='$(Id 400)';"},
      @{name='full-preview-incorrect-document-kind';group='documents';change="UPDATE receipt SET snapshot_json=jsonb_set(snapshot_json,'{paymentDocumentKind}',to_jsonb('INSTALLMENT_RECEIPT'::text)) WHERE id='$(Id 401)';"},
      @{name='invoice-pointer-wrong-order';group='documents';change="UPDATE sales_order SET invoice_id='$(Id 900)' WHERE id='$(Id 120)';"},
      @{name='accepted-review-missing-decision-history';group='priceReviews';change="DELETE FROM order_review_event WHERE id='$(Id 701)';"},
      @{name='review-latest-decision-actor-mismatch';group='priceReviews';change="UPDATE order_review_event SET actor_id='$(Id 1)' WHERE id='$(Id 701)';"},
      @{name='review-latest-decision-note-mismatch';group='priceReviews';change="UPDATE order_review_event SET note='Changed' WHERE id='$(Id 701)';"},
      @{name='review-latest-decision-time-mismatch';group='priceReviews';change="UPDATE order_review_event SET created_at=created_at+interval '1 second' WHERE id='$(Id 701)';"},
      @{name='review-investigation-missing-required-note';group='priceReviews';change="UPDATE order_review_event SET note=NULL WHERE id='$(Id 700)';"},
      @{name='review-history-missing-actor';group='priceReviews';change="UPDATE order_review_event SET actor_id='$(Id 999)' WHERE id='$(Id 700)';"},
      @{name='review-history-future-order-version';group='priceReviews';change="UPDATE order_review_event SET order_version=999 WHERE id='$(Id 700)';"},
      @{name='pending-review-without-historical-reset';group='priceReviews';change="DELETE FROM order_review_event WHERE id='$(Id 711)';"},
      @{name='manual-price-required-review-flag-missing';group='priceReviews';change="UPDATE sales_order SET manual_review_required=false,review_status='NONE',review_note=NULL,reviewed_by=NULL,reviewed_at=NULL WHERE id='$(Id 100)';"},
      @{name='no-active-protected-manager';group='managers';change="UPDATE app_user SET active=false WHERE id IN ('$(Id 2)','$(Id 3)');"},
      @{name='no-protected-manager-membership';group='managers';change='DELETE FROM user_role;'},
      @{name='manager-role-not-protected';group='managers';change='UPDATE app_role SET protected=false;'},
      @{name='manager-users-manage-grant-missing';group='managers';change="DELETE FROM role_permission WHERE permission_key='users.manage';"},
      @{name='manager-roles-manage-grant-missing';group='managers';change="DELETE FROM role_permission WHERE permission_key='roles.manage';"}
    )
    $ordinal=0
    foreach($sample in $samples) {
        $ordinal++
        $prefix=('case-{0:D4}' -f $ordinal)
        $target=('restored_case_{0:D4}' -f $ordinal)
        & docker exec -u postgres $dbId createdb -U postgres rowad_source
        Checked 'Create unique source fixture'
        & docker exec -u postgres $dbId psql -X -q -v ON_ERROR_STOP=1 -U postgres -d rowad_source -f /tmp/fixture.sql *> $null
        Checked 'Seed business source fixture'
        $change=$sample.change+" INSERT INTO restore_fixture_identity VALUES ('$runId','$($sample.name)');"
        [IO.File]::WriteAllText((Join-Path $root "cases/$prefix.sql"),$change)
        [void](Query rowad_source $change)
        $original=Fingerprint rowad_source
        & docker exec -u postgres $dbId pg_dump -Fc --no-owner -U postgres -d rowad_source -f /tmp/case.dump
        Checked 'Archive business source fixture'
        $archive=Join-Path $root "cases/$prefix.dump"
        & docker cp "${dbId}:/tmp/case.dump" $archive *> $null
        Checked 'Retain case archive'
        & docker exec -u postgres $dbId dropdb -U postgres rowad_source
        Checked 'Make source database unavailable before verification'
        & docker exec -u postgres $dbId createdb -U postgres $target
        Checked 'Create unique restored database'
        if((Query $target "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'") -ne '0') { throw 'Target is not empty.' }
        & docker exec -u postgres $dbId pg_restore --single-transaction --exit-on-error --no-owner -U postgres -d $target /tmp/case.dump
        Checked 'Restore business source archive'
        if((Query $target "SELECT run_id||'|'||scenario||'|'||current_database() FROM restore_fixture_identity") -ne "$runId|$($sample.name)|$target") { throw 'Restored identity mismatch.' }
        $restored=Fingerprint $target
        if($original -ne $restored) { throw 'Restored business rows differ from the source archive.' }
        $script:verifiedDatabase=$target
        $script:observedFacts=$null
        $accepted=$true; $message=$null
        try {
            [void](Assert-RowadRestoredBusinessState -Query {
                param($q)
                $raw=Sql $dbId $q
                $script:observedFacts=$raw|ConvertFrom-Json -AsHashtable
                return $raw
            })
        } catch {
            if($_.Exception.Message -notlike 'Restored business-state invariants failed:*') { throw }
            $accepted=$false; $message=$_.Exception.Message
        }
        $expected=$sample.ContainsKey('accept') -and $sample.accept
        if($accepted -ne $expected) { throw "Unexpected verifier outcome for $($sample.name): $message" }
        if(-not $expected -and ($script:observedFacts[$sample.group] -le 0)) { throw 'Expected domain was not rejected.' }
        if($expected) { AssertBusinessInvariants $dbId }
        $cases.Add(@{name=$sample.name;state='PASS';expected=$(if($expected){'ACCEPT'}else{'REJECT'});
          expectedErrorGroup=$(if($expected){$null}else{$sample.group});facts=$script:observedFacts;rejection=$message;
          phase='RESTORED';sourceUnavailableBeforeVerification=$true;targetDatabase=$target;
          targetFreshAndEmptyBeforeRestore=$true;restoredIdentityVerified=$true;sourceBusinessRowsSha256=$original;
          restoredBusinessRowsSha256=$restored;archivePath=$archive;archiveSha256=(Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant()})
        Write-Host ("PASS {0:D2}/{1} {2}" -f $ordinal,$samples.Count,$sample.name)
    }
    $migratedSmoke=$null
    if($MigratedArchivePath) {
        $boundArchive=[IO.Path]::GetFullPath($MigratedArchivePath)
        if($MigratedArchiveSha256 -notmatch '^[a-f0-9]{64}$' -or
            (Get-FileHash -LiteralPath $boundArchive -Algorithm SHA256).Hash.ToLowerInvariant() -ne $MigratedArchiveSha256) {
            throw 'Migrated source archive binding is invalid.'
        }
        [void](Query postgres 'CREATE ROLE rowad_migrator LOGIN; CREATE ROLE rowad_runtime LOGIN; CREATE ROLE rowad_backup LOGIN; GRANT pg_read_all_data TO rowad_backup;')
        & docker exec -u postgres $dbId createdb -U postgres -O rowad_migrator restored_case_9999
        Checked 'Create fresh migrated-schema target'
        if((Query restored_case_9999 "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'") -ne '0') { throw 'Migrated target is not empty.' }
        & docker cp $boundArchive "${dbId}:/tmp/migrated.dump" *> $null
        Checked 'Copy bound migrated archive'
        & docker exec -u postgres $dbId pg_restore --single-transaction --exit-on-error --no-owner --role=rowad_migrator -U postgres -d restored_case_9999 /tmp/migrated.dump
        Checked 'Restore actual V46 archive'
        $script:verifiedDatabase='restored_case_9999'
        $migration=Query $verifiedDatabase "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1"
        if($migration -ne '46') { throw 'Migrated archive version differs from V46.' }
        $facts=Assert-RowadRestoredBusinessState -Query {param($q) Sql $dbId $q}
        AssertBusinessInvariants $dbId
        $counts=Query $verifiedDatabase "SELECT json_build_object('complaints',(SELECT count(*) FROM complaint),'complaintAttachments',(SELECT count(*) FROM complaint_attachment),'taskAttachments',(SELECT count(*) FROM task_attachment),'orders',(SELECT count(*) FROM sales_order),'activeProtectedManagers',(SELECT count(*) FROM app_user u JOIN user_role ur ON ur.user_id=u.id JOIN app_role r ON r.id=ur.role_id WHERE u.active AND r.protected AND r.code='SYSTEM_MANAGER'))::text"
        Copy-Item -LiteralPath $boundArchive -Destination (Join-Path $root 'migrated-v46.dump')
        $migratedSmoke=@{state='PASS';archivePath=(Join-Path $root 'migrated-v46.dump');archiveSha256=$MigratedArchiveSha256;
          migrationVersion=$migration;targetDatabase=$verifiedDatabase;targetFreshAndEmptyBeforeRestore=$true;
          facts=$facts;businessCounts=($counts|ConvertFrom-Json -AsHashtable);scope='Actual V46 schema/ACL and complaint fixture compatibility; document/task/review rich-data cases remain representative relaxed-schema fixtures.'}
        Write-Host 'PASS actual V46 complaint-only archive restored and current-schema validators accepted.'
    }
    $result=@{instruction=15;state='PASS';runId=$runId;checkedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');
      fixtureRoot=$root;containerId=$dbId;image=$image;databaseNetwork='none';databasePortPublished=$false;
      helperSha256=(Get-FileHash -LiteralPath $helper -Algorithm SHA256).Hash.ToLowerInvariant();
      hostScriptSha256=(Get-FileHash -LiteralPath $hostScript -Algorithm SHA256).Hash.ToLowerInvariant();
      fixtureSha256=(Get-FileHash -LiteralPath $fixture -Algorithm SHA256).Hash.ToLowerInvariant();
      restoreCount=$cases.Count;validAccepted=@($cases|Where-Object expected -eq 'ACCEPT').Count;
      invalidRejected=@($cases|Where-Object expected -eq 'REJECT').Count;cases=@($cases.ToArray());productionTouched=$false;
      migratedSchemaCompatibility=$migratedSmoke;
      fullMigratedApplicationQualification='NOT RUN';installedHostRecoveryQualification='NOT RUN'}
    $json=$result|ConvertTo-Json -Depth 12
    [IO.File]::WriteAllText((Join-Path $root 'result.json'),$json)
    if($ResultPath) { [IO.File]::WriteAllText([IO.Path]::GetFullPath($ResultPath),$json) }
    Write-Host "PASS $($cases.Count) real fresh archive restores; production untouched."
} finally {
    if($dbId) {
        $label=(& docker inspect --format '{{ index .Config.Labels "rowad.restore.business" }}' $dbId | Out-String).Trim()
        if($LASTEXITCODE -ne 0 -or $label -ne $runId) { throw 'Disposable cleanup ownership check failed.' }
        & docker rm -f -v $dbId *> $null
        Checked 'Remove owned disposable database and volume'
    }
}
