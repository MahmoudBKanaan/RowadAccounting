[CmdletBinding()]
param([string] $ResultPath, [ValidateSet(12,13,14)] [int] $Instruction = 14)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$scriptFile = Join-Path $repo 'deployment/scripts/Restore-Host.ps1'
$runId = [guid]::NewGuid().ToString('N')
$name = 'rowad-restore-finance-' + $runId.Substring(0,12)
$root = Join-Path 'C:\RowadBuildCache\disposable\restore-financial-invariants' $runId
$image = 'postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'
$dbId = $null
$verifiedDatabase = 'rowad'
$cases = [Collections.Generic.List[object]]::new()
function Checked([string] $Step) { if ($LASTEXITCODE -ne 0) { throw "$Step failed." } }
function Query([string] $Database,[string] $Query) {
    $output = & docker exec -u postgres $dbId psql -X -A -t -v ON_ERROR_STOP=1 -U postgres -d $Database -c $Query | Out-String
    Checked 'Disposable financial query'
    return $output.Trim()
}
function Sql([string] $Id,[string] $Query) {
    if ($Id -ne $dbId) { throw 'Validator attempted a different database container.' }
    if ($verifiedDatabase -notmatch '^rowad(?:_restored_[0-9]{4})?$') { throw 'Validator attempted a source or unowned database.' }
    return Query $verifiedDatabase $Query
}
function Id([int] $Value) { return ('00000000-0000-0000-0000-{0:D12}' -f $Value) }
function Definition([string] $Path) {
    $tokens=$null; $errors=$null
    $ast=[Management.Automation.Language.Parser]::ParseFile($Path,[ref]$tokens,[ref]$errors)
    if ($errors.Count) { throw 'Restore host script did not parse.' }
    $function=$ast.Find({param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq 'AssertBusinessInvariants'},$true)
    if (-not $function) { throw 'Production business validator is missing.' }
    return $function.Extent.Text
}
function KeepOrder([int] $Value) {
    $id=Id $Value
    return "DELETE FROM receipt WHERE order_id<>'$id'; DELETE FROM order_refund WHERE order_id<>'$id'; DELETE FROM order_payment WHERE order_id<>'$id'; DELETE FROM sales_order WHERE id<>'$id';"
}
function FinancialRows([string] $Database) {
    # Independent diagnostic/golden assertions, separate from the production
    # validator's CTEs. NUMERIC text preserves exact cents in retained evidence.
    return Query $Database @'
SELECT o.id||'|'||o.status||'|'||
 (SELECT count(*) FROM order_payment p WHERE p.order_id=o.id)||'|'||
 (SELECT count(*) FROM receipt r WHERE r.order_id=o.id)||'|'||
 coalesce((SELECT sum(gross_amount) FROM order_payment p WHERE p.order_id=o.id),0)::numeric(16,2)||'|'||
 coalesce((SELECT sum(net_amount) FROM order_payment p WHERE p.order_id=o.id),0)::numeric(16,2)||'|'||
 coalesce((SELECT sum(vat_amount) FROM order_payment p WHERE p.order_id=o.id),0)::numeric(16,2)||'|'||
 (o.gross_total-coalesce((SELECT sum(gross_amount) FROM order_payment p WHERE p.order_id=o.id),0))::numeric(16,2)||'|'||
 (SELECT count(*) FROM order_refund f WHERE f.order_id=o.id)||'|'||
 coalesce((SELECT sum(gross_amount) FROM order_refund f WHERE f.order_id=o.id),0)::numeric(16,2)||'|'||
 coalesce((SELECT sum(net_amount) FROM order_refund f WHERE f.order_id=o.id),0)::numeric(16,2)||'|'||
 coalesce((SELECT sum(vat_amount) FROM order_refund f WHERE f.order_id=o.id),0)::numeric(16,2)
FROM sales_order o ORDER BY o.id
'@
}
try {
    if (Test-Path -LiteralPath $root) { throw 'Disposable financial fixture already exists.' }
    [void](New-Item -ItemType Directory -Path $root -Force)
    [void](New-Item -ItemType Directory -Path (Join-Path $root 'cases'))
    [IO.File]::WriteAllText((Join-Path $root 'ROWAD_DISPOSABLE.marker'),$runId)
    # Import exactly this function, never execute Restore-Host's entry point.
    $definition=Definition $scriptFile
    Invoke-Expression $definition
    $dbId=(& docker run -d --pull never --network none --name $name --label "rowad.restore.finance=$runId" `
        --env POSTGRES_HOST_AUTH_METHOD=trust $image | Out-String).Trim()
    Checked 'Create disposable PostgreSQL'
    if ($dbId -notmatch '^[a-f0-9]{64}$') { throw 'Disposable container identity is invalid.' }
    $ready=$false
    for($i=0;$i -lt 60;$i++) {
        & docker exec -u postgres $dbId sh -c 'test "$(cat /proc/1/comm)" = postgres && pg_isready -U postgres -d postgres' *> $null
        if ($LASTEXITCODE -eq 0) { $ready=$true; break }
        Start-Sleep -Seconds 1
    }
    if (-not $ready) { throw 'Disposable PostgreSQL never became ready.' }
    & docker exec -u postgres $dbId createdb -U postgres rowad_source
    Checked 'Create fixture source database'
    # Representative current column types, deliberately without financial FK,
    # uniqueness/check/trigger guards so corrupt snapshots can reach the verifier.
    $schema=@'
CREATE TABLE sales_order(id uuid PRIMARY KEY,status text,net_amount numeric(16,2),vat_amount numeric(16,2),gross_total numeric(16,2));
CREATE TABLE order_payment(id uuid PRIMARY KEY,order_id uuid,confirmed_by uuid,paid_at timestamptz,net_amount numeric(16,2),vat_amount numeric(16,2),gross_amount numeric(16,2));
CREATE TABLE receipt(id uuid PRIMARY KEY,payment_id uuid,order_id uuid,issued_by uuid,issued_at timestamptz);
CREATE TABLE order_refund(id uuid PRIMARY KEY,order_id uuid,payment_id uuid,net_amount numeric(16,2),vat_amount numeric(16,2),gross_amount numeric(16,2),refunded_at timestamptz);
CREATE TABLE production_task(id uuid PRIMARY KEY,status text,created_by uuid,assigned_technician_id uuid,started_at timestamptz,ended_at timestamptz,failure_reason text);
CREATE TABLE file_object(id uuid PRIMARY KEY,uploader_id uuid);
CREATE TABLE task_attachment(task_id uuid,file_id uuid,attached_by uuid);
CREATE TABLE restore_fixture_identity(run_id text NOT NULL,scenario text NOT NULL);
'@
    [void](Query rowad_source $schema)
    $seed=[Collections.Generic.List[string]]::new()
    $actor=Id 900
    foreach($order in @(@(1,'PENDING_PAYMENT'),@(2,'PARTIALLY_PAID'),@(3,'PAID'),@(4,'REFUNDED'),@(5,'PAID'),@(6,'REFUNDED'))) {
        $seed.Add("INSERT INTO sales_order VALUES ('$(Id $order[0])','$($order[1])',100,15,115);")
    }
    $seed.Add("INSERT INTO sales_order VALUES ('$(Id 7)','PAID',0.03,0.01,0.04);")
    foreach($payment in @(
        @(101,2,0.01,0.00,0.01,1),@(102,2,9.99,1.50,11.49,2),
        @(201,3,50.00,7.50,57.50,1),@(202,3,50.00,7.50,57.50,2),
        @(301,4,17.39,2.61,20.00,1),@(302,4,82.61,12.39,95.00,2),
        @(401,5,100.00,15.00,115.00,1),@(501,6,100.00,15.00,115.00,1),
        @(601,7,0.01,0.00,0.01,1),@(602,7,0.01,0.00,0.01,2),
        @(603,7,0.00,0.01,0.01,3),@(604,7,0.01,0.00,0.01,4))) {
        $values=($payment[2..4]|ForEach-Object{([decimal]$_).ToString('0.00',[Globalization.CultureInfo]::InvariantCulture)}) -join ','
        $seed.Add("INSERT INTO order_payment VALUES ('$(Id $payment[0])','$(Id $payment[1])','$actor','2026-09-01T00:00:00Z'::timestamptz+interval '$($payment[5]) minutes',$values);")
    }
    $seed.Add('INSERT INTO receipt SELECT gen_random_uuid(),id,order_id,confirmed_by,paid_at+interval ''1 second'' FROM order_payment;')
    $seed.Add("INSERT INTO order_refund VALUES ('$(Id 801)','$(Id 4)','$(Id 302)',100,15,115,'2026-09-01T00:05:00Z'),('$(Id 802)','$(Id 6)','$(Id 501)',100,15,115,'2026-09-01T00:05:00Z');")
    $seed.Add("INSERT INTO production_task VALUES ('$(Id 2001)','CREATED','$actor',NULL,NULL,NULL,NULL),('$(Id 2002)','IN_PROGRESS','$actor','$actor','2026-09-01T00:00:00Z',NULL,NULL),('$(Id 2003)','COMPLETED','$actor','$actor','2026-09-01T00:00:00Z','2026-09-01T00:01:00Z',NULL),('$(Id 2004)','FAILED','$actor','$actor','2026-09-01T00:00:00Z','2026-09-01T00:01:00Z','Synthetic failure');")
    $seed.Add("INSERT INTO file_object VALUES ('$(Id 3001)','$actor'); INSERT INTO task_attachment VALUES ('$(Id 2001)','$(Id 3001)','$actor');")
    $seed.Add("INSERT INTO restore_fixture_identity VALUES ('$runId','mixed-baseline');")
    $baseline=$seed -join "`n"
    [IO.File]::WriteAllText((Join-Path $root 'schema.sql'),$schema)
    [IO.File]::WriteAllText((Join-Path $root 'baseline.sql'),$baseline)
    [void](Query rowad_source $baseline)
    & docker exec -u postgres $dbId pg_dump -Fc --no-owner -U postgres -d rowad_source -f /tmp/financial.dump
    Checked 'Dump representative financial source'
    & docker cp "${dbId}:/tmp/financial.dump" (Join-Path $root 'financial.dump')
    Checked 'Retain financial test archive'
    & docker exec -u postgres $dbId createdb -U postgres rowad
    Checked 'Create fresh restore database'
    if ((Query rowad "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'") -ne '0') { throw 'Restore target is not empty.' }
    & docker exec -u postgres $dbId pg_restore --single-transaction --exit-on-error --no-owner -U postgres -d rowad /tmp/financial.dump
    Checked 'Restore representative financial archive'
    if ((Query rowad "SELECT run_id||'|'||scenario||'|'||current_database() FROM restore_fixture_identity") -ne "$runId|mixed-baseline|rowad") { throw 'Mixed restored identity differs from the archive.' }
    AssertBusinessInvariants $dbId
    $cases.Add(@{name='fresh-archive-restore-all-four-states-cent-rounding-and-tasks';state='PASS';expected='ACCEPT';
        phase='RESTORED';targetDatabase='rowad';targetFreshAndEmptyBeforeRestore=$true;restoredIdentityVerified=$true;
        archivePath=(Join-Path $root 'financial.dump');archiveSha256=(Get-FileHash -LiteralPath (Join-Path $root 'financial.dump') -Algorithm SHA256).Hash.ToLowerInvariant();restoredFinancialRows=(FinancialRows rowad)})
    # Demonstrate the actual superseded guard rejects this valid installment data.
    $before=Join-Path $repo '../../production-records/provenance/instruction-12-before/deployment/scripts/Restore-Host.ps1'
    $legacyRejected=$false
    $legacyComparison='NOT RUN (superseded guard unavailable in this checkout)'
    if (Test-Path -LiteralPath $before) {
        $legacy=(Definition $before).Replace('function AssertBusinessInvariants(', 'function AssertLegacyBusinessInvariants(')
        Invoke-Expression $legacy
        $rejected=$false
        try { AssertLegacyBusinessInvariants $dbId } catch {
            if ($_.Exception.Message -notlike 'Restored financial/task identity invariants failed*') { throw }
            $rejected=$true
        }
        if (-not $rejected) { throw 'Superseded guard did not reproduce the original defect.' }
        $legacyRejected=$true
        $legacyComparison='PASS'
    }
    $severalInstallments=(KeepOrder 2)+"UPDATE order_payment SET net_amount=17.39,vat_amount=2.61,gross_amount=20 WHERE id='$(Id 101)'; UPDATE order_payment SET net_amount=26.09,vat_amount=3.91,gross_amount=30 WHERE id='$(Id 102)'; INSERT INTO order_payment VALUES ('$(Id 103)','$(Id 2)','$actor','2026-09-01T00:03:00Z',34.78,5.22,40); INSERT INTO receipt VALUES ('$(Id 9002)','$(Id 103)','$(Id 2)','$actor','2026-09-01T00:03:01Z');"
    $samples=@(
        @{name='empty-business-database';accept=$true;change='TRUNCATE sales_order,order_payment,receipt,order_refund,production_task,file_object,task_attachment;'},
        @{name='pending-with-no-financial-events';accept=$true;change=(KeepOrder 1)},
        @{name='partial-with-two-installments';accept=$true;change=(KeepOrder 2)},
        @{name='tiny-single-partial-installment';accept=$true;change=((KeepOrder 2)+"DELETE FROM receipt WHERE payment_id='$(Id 102)'; DELETE FROM order_payment WHERE id='$(Id 102)';")},
        @{name='partial-with-several-installments';accept=$true;change=$severalInstallments},
        @{name='fully-paid-with-four-installments';accept=$true;change=($severalInstallments+"UPDATE sales_order SET status='PAID' WHERE id='$(Id 2)'; INSERT INTO order_payment VALUES ('$(Id 104)','$(Id 2)','$actor','2026-09-01T00:04:00Z',21.74,3.26,25); INSERT INTO receipt VALUES ('$(Id 9003)','$(Id 104)','$(Id 2)','$actor','2026-09-01T00:04:01Z');")},
        @{name='paid-with-two-installments';accept=$true;change=(KeepOrder 3)},
        @{name='aggregate-refund-linked-to-final-installment';accept=$true;change=(KeepOrder 4)},
        @{name='three-installments-one-full-refund-one-designated-payment';accept=$true;change=((KeepOrder 4)+"UPDATE order_payment SET net_amount=34.78,vat_amount=5.22,gross_amount=40 WHERE id='$(Id 302)'; INSERT INTO order_payment VALUES ('$(Id 303)','$(Id 4)','$actor','2026-09-01T00:03:00Z',47.83,7.17,55); INSERT INTO receipt VALUES ('$(Id 9001)','$(Id 303)','$(Id 4)','$actor','2026-09-01T00:03:01Z'); UPDATE order_refund SET payment_id='$(Id 303)' WHERE id='$(Id 801)';")},
        @{name='designated-same-order-link-independent-of-aggregate';accept=$true;change=((KeepOrder 4)+"UPDATE order_refund SET payment_id='$(Id 301)' WHERE id='$(Id 801)';")},
        @{name='full-cent-order-refund-linked-to-zero-net-installment';accept=$true;change=((KeepOrder 7)+"UPDATE sales_order SET status='REFUNDED' WHERE id='$(Id 7)'; INSERT INTO order_refund VALUES ('$(Id 805)','$(Id 7)','$(Id 603)',0.03,0.01,0.04,'2026-09-01T00:05:00Z');")},
        @{name='single-full-payment';accept=$true;change=(KeepOrder 5)},
        @{name='single-full-payment-and-refund';accept=$true;change=(KeepOrder 6)},
        @{name='cent-allocations-zero-net-or-vat';accept=$true;change=(KeepOrder 7)},
        @{name='cent-rounded-partial-before-final-balancing-cent';accept=$true;change=((KeepOrder 7)+"DELETE FROM receipt WHERE payment_id='$(Id 604)'; DELETE FROM order_payment WHERE id='$(Id 604)'; UPDATE sales_order SET status='PARTIALLY_PAID' WHERE id='$(Id 7)';")},
        @{name='cent-rounding-drift-same-full-gross';accept=$false;change=((KeepOrder 7)+"UPDATE order_payment SET net_amount=0,vat_amount=0.01 WHERE id='$(Id 604)';")},
        @{name='pending-with-payments';accept=$false;change="UPDATE sales_order SET status='PENDING_PAYMENT' WHERE id='$(Id 2)';"},
        @{name='partial-with-no-payments';accept=$false;change="DELETE FROM receipt WHERE order_id='$(Id 2)'; DELETE FROM order_payment WHERE order_id='$(Id 2)';"},
        @{name='partial-at-full-balance';accept=$false;change="UPDATE sales_order SET status='PARTIALLY_PAID' WHERE id='$(Id 3)';"},
        @{name='paid-with-partial-balance';accept=$false;change="UPDATE sales_order SET status='PAID' WHERE id='$(Id 2)';"},
        @{name='paid-with-no-payments';accept=$false;change="UPDATE sales_order SET status='PAID' WHERE id='$(Id 1)';"},
        @{name='refunded-with-no-refund';accept=$false;change="DELETE FROM order_refund WHERE id='$(Id 801)';"},
        @{name='paid-with-refund';accept=$false;change="UPDATE sales_order SET status='PAID' WHERE id='$(Id 4)';"},
        @{name='partial-with-refund';accept=$false;change="UPDATE sales_order SET status='PARTIALLY_PAID',net_amount=200,vat_amount=30,gross_total=230 WHERE id='$(Id 4)';"},
        @{name='refunded-with-partial-original-collection';accept=$false;change="UPDATE sales_order SET status='REFUNDED' WHERE id='$(Id 2)'; INSERT INTO order_refund VALUES ('$(Id 803)','$(Id 2)','$(Id 102)',10,1.5,11.5,'2026-09-01T00:05:00Z');"},
        @{name='refund-only-final-installment-amount';accept=$false;change="UPDATE order_refund SET net_amount=82.61,vat_amount=12.39,gross_amount=95 WHERE id='$(Id 801)';"},
        @{name='same-gross-refund-wrong-net-vat';accept=$false;change="UPDATE order_refund SET net_amount=99,vat_amount=16 WHERE id='$(Id 801)';"},
        @{name='refund-only-non-designated-installment-amount';accept=$false;change="UPDATE order_refund SET net_amount=17.39,vat_amount=2.61,gross_amount=20 WHERE id='$(Id 801)';"},
        @{name='full-refund-null-designated-payment';accept=$false;change="UPDATE order_refund SET payment_id=NULL WHERE id='$(Id 801)';"},
        @{name='refund-linked-to-other-order';accept=$false;change="UPDATE order_refund SET payment_id='$(Id 202)' WHERE id='$(Id 801)';"},
        @{name='refund-linked-to-missing-payment';accept=$false;change="UPDATE order_refund SET payment_id='$(Id 999)' WHERE id='$(Id 801)';"},
        @{name='refund-before-last-payment';accept=$false;change="UPDATE order_refund SET refunded_at='2026-09-01T00:01:30Z' WHERE id='$(Id 801)';"},
        @{name='multiple-full-refunds';accept=$false;change="INSERT INTO order_refund SELECT '$(Id 804)',order_id,payment_id,net_amount,vat_amount,gross_amount,refunded_at FROM order_refund WHERE id='$(Id 801)';"},
        @{name='aggregate-overpayment';accept=$false;change="UPDATE order_payment SET net_amount=51,gross_amount=58.5 WHERE id='$(Id 201)';"},
        @{name='same-gross-wrong-aggregate-net-vat';accept=$false;change="UPDATE order_payment SET net_amount=51,vat_amount=6.5 WHERE id='$(Id 201)';"},
        @{name='partial-net-allocation-exceeds-original';accept=$false;change="DELETE FROM receipt WHERE payment_id='$(Id 102)'; DELETE FROM order_payment WHERE id='$(Id 102)'; UPDATE order_payment SET net_amount=100.01,vat_amount=9.99,gross_amount=110 WHERE id='$(Id 101)';"},
        @{name='partial-vat-allocation-exceeds-original';accept=$false;change="DELETE FROM receipt WHERE payment_id='$(Id 102)'; DELETE FROM order_payment WHERE id='$(Id 102)'; UPDATE order_payment SET net_amount=1,vat_amount=16,gross_amount=17 WHERE id='$(Id 101)';"},
        @{name='missing-one-installment-receipt';accept=$false;change="DELETE FROM receipt WHERE payment_id='$(Id 201)';"},
        @{name='duplicate-installment-receipt';accept=$false;change="INSERT INTO receipt SELECT '$(Id 8001)',payment_id,order_id,issued_by,issued_at FROM receipt WHERE payment_id='$(Id 201)';"},
        @{name='receipt-linked-to-other-order';accept=$false;change="UPDATE receipt SET order_id='$(Id 2)' WHERE payment_id='$(Id 201)';"},
        @{name='receipt-actor-differs-from-payment';accept=$false;change="UPDATE receipt SET issued_by='$(Id 901)' WHERE payment_id='$(Id 201)';"},
        @{name='receipt-before-payment';accept=$false;change="UPDATE receipt SET issued_at='2026-08-31T23:59:00Z' WHERE payment_id='$(Id 201)';"},
        @{name='orphan-receipt';accept=$false;change="INSERT INTO receipt VALUES ('$(Id 8001)','$(Id 999)','$(Id 1)','$actor','2026-09-01T00:00:00Z');"},
        @{name='orphan-payment';accept=$false;change="UPDATE order_payment SET order_id='$(Id 999)' WHERE id='$(Id 101)'; UPDATE receipt SET order_id='$(Id 999)' WHERE payment_id='$(Id 101)';"},
        @{name='orphan-refund';accept=$false;change="UPDATE order_refund SET order_id='$(Id 999)' WHERE id='$(Id 801)';"},
        @{name='zero-amount-installment';accept=$false;change="UPDATE order_payment SET net_amount=0,vat_amount=0,gross_amount=0 WHERE id='$(Id 101)';"},
        @{name='installment-gross-differs-from-components';accept=$false;change="UPDATE order_payment SET gross_amount=0.02 WHERE id='$(Id 101)';"},
        @{name='negative-payment-component';accept=$false;change="UPDATE order_payment SET net_amount=-1,vat_amount=1.01 WHERE id='$(Id 101)';"},
        @{name='null-payment-component';accept=$false;change="UPDATE order_payment SET net_amount=NULL WHERE id='$(Id 101)';"},
        @{name='unknown-financial-state';accept=$false;change="UPDATE sales_order SET status='UNKNOWN' WHERE id='$(Id 1)';"},
        @{name='existing-task-lifecycle-guard';accept=$false;change="UPDATE production_task SET assigned_technician_id=NULL WHERE id='$(Id 2002)';"},
        @{name='existing-task-file-attribution-guard';accept=$false;change="UPDATE task_attachment SET attached_by='$(Id 901)';"}
    )
    $golden=@{
        'pending-with-no-financial-events'="$(Id 1)|PENDING_PAYMENT|0|0|0.00|0.00|0.00|115.00|0|0.00|0.00|0.00"
        'tiny-single-partial-installment'="$(Id 2)|PARTIALLY_PAID|1|1|0.01|0.01|0.00|114.99|0|0.00|0.00|0.00"
        'partial-with-two-installments'="$(Id 2)|PARTIALLY_PAID|2|2|11.50|10.00|1.50|103.50|0|0.00|0.00|0.00"
        'partial-with-several-installments'="$(Id 2)|PARTIALLY_PAID|3|3|90.00|78.26|11.74|25.00|0|0.00|0.00|0.00"
        'fully-paid-with-four-installments'="$(Id 2)|PAID|4|4|115.00|100.00|15.00|0.00|0|0.00|0.00|0.00"
        'paid-with-two-installments'="$(Id 3)|PAID|2|2|115.00|100.00|15.00|0.00|0|0.00|0.00|0.00"
        'aggregate-refund-linked-to-final-installment'="$(Id 4)|REFUNDED|2|2|115.00|100.00|15.00|0.00|1|115.00|100.00|15.00"
        'three-installments-one-full-refund-one-designated-payment'="$(Id 4)|REFUNDED|3|3|115.00|100.00|15.00|0.00|1|115.00|100.00|15.00"
        'single-full-payment'="$(Id 5)|PAID|1|1|115.00|100.00|15.00|0.00|0|0.00|0.00|0.00"
        'single-full-payment-and-refund'="$(Id 6)|REFUNDED|1|1|115.00|100.00|15.00|0.00|1|115.00|100.00|15.00"
        'cent-allocations-zero-net-or-vat'="$(Id 7)|PAID|4|4|0.04|0.03|0.01|0.00|0|0.00|0.00|0.00"
        'cent-rounded-partial-before-final-balancing-cent'="$(Id 7)|PARTIALLY_PAID|3|3|0.03|0.02|0.01|0.01|0|0.00|0.00|0.00"
        'cent-rounding-drift-same-full-gross'="$(Id 7)|PAID|4|4|0.04|0.02|0.02|0.00|0|0.00|0.00|0.00"
    }
    $caseIndex=0
    foreach($sample in $samples) {
        $caseIndex++
        # Build each valid/invalid state in the source only, then verify the
        # unmodified archive restoration in a unique previously empty target.
        $sourceSql="TRUNCATE sales_order,order_payment,receipt,order_refund,production_task,file_object,task_attachment,restore_fixture_identity;`n"+$baseline+"`n"+$sample.change+"`nUPDATE restore_fixture_identity SET scenario='$($sample.name)';"
        [void](Query rowad_source $sourceSql)
        $archivePath=Join-Path $root ('cases/case-{0:D4}.dump' -f $caseIndex)
        [IO.File]::WriteAllText((Join-Path $root ('cases/case-{0:D4}.sql' -f $caseIndex)),$sourceSql)
        & docker exec -u postgres $dbId pg_dump -Fc --no-owner -U postgres -d rowad_source -f /tmp/scenario.dump
        Checked 'Archive financial scenario'
        & docker cp "${dbId}:/tmp/scenario.dump" $archivePath
        Checked 'Retain scenario archive'
        $verifiedDatabase='rowad_restored_{0:D4}' -f $caseIndex
        & docker exec -u postgres $dbId createdb -U postgres $verifiedDatabase
        Checked 'Create unique scenario restore database'
        if((Query $verifiedDatabase "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'") -ne '0'){throw 'Scenario restore target is not empty.'}
        & docker exec -u postgres $dbId pg_restore --single-transaction --exit-on-error --no-owner -U postgres -d $verifiedDatabase /tmp/scenario.dump
        Checked 'Restore scenario archive into fresh target'
        $identity=Query $verifiedDatabase "SELECT run_id||'|'||scenario||'|'||current_database() FROM restore_fixture_identity"
        if($identity -ne "$runId|$($sample.name)|$verifiedDatabase"){throw 'Restored scenario/database identity mismatch.'}
        $financialRows=FinancialRows $verifiedDatabase
        if($golden.ContainsKey($sample.name) -and $financialRows -ne $golden[$sample.name]){throw "Restored financial state differs from independent expected amounts: $($sample.name)"}
        $rejected=$false
        try { AssertBusinessInvariants $dbId } catch {
            if ($_.Exception.Message -notlike 'Restored financial/task identity invariants failed*') { throw }
            $rejected=$true
        }
        if($rejected -eq $sample.accept) { throw "Unexpected production validator result: $($sample.name)" }
        $cases.Add(@{name=$sample.name;state='PASS';expected=$(if($sample.accept){'ACCEPT'}else{'REJECT'});change=$sample.change;
            phase='RESTORED';targetDatabase=$verifiedDatabase;targetFreshAndEmptyBeforeRestore=$true;restoredIdentityVerified=$true;
            archivePath=$archivePath;archiveSha256=(Get-FileHash -LiteralPath $archivePath -Algorithm SHA256).Hash.ToLowerInvariant();
            restoredFinancialRows=$financialRows;independentExpectedFinancialRow=$(if($golden.ContainsKey($sample.name)){$golden[$sample.name]}else{$null})})
    }
    [IO.File]::WriteAllText((Join-Path $root 'validator-function.ps1'),$definition)
    $result=@{instruction=$Instruction;state='PASS';checkedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');productionTouched=$false;
        fixtureRoot=$root;runId=$runId;containerId=$dbId;databaseNetwork='none';databasePortPublished=$false;
        targetFreshAndEmptyBeforeRestore=$true;archiveRestore='PASS';everyCaseRestoredIntoUniqueFreshDatabase=$true;restoreCount=$cases.Count;
        goldenFinancialStateAssertions=$golden.Count;supersededGuardRejectsValidInstallments=$legacyRejected;legacyComparisonState=$legacyComparison;
        schemaScope='Representative current column types; relaxed financial constraints permit deliberate corrupt-snapshot tests. Not full application migration qualification.';
        validatorSha256=(Get-FileHash -LiteralPath $scriptFile -Algorithm SHA256).Hash.ToLowerInvariant();
        archiveSha256=(Get-FileHash -LiteralPath (Join-Path $root 'financial.dump') -Algorithm SHA256).Hash.ToLowerInvariant();cases=@($cases)}
    $result|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $root 'result.json') -Encoding utf8
    if($ResultPath){$result|ConvertTo-Json -Depth 8|Set-Content -LiteralPath $ResultPath -Encoding utf8}
    Write-Output "PASS $($cases.Count) actual PostgreSQL archive-restored production-validator cases; each target is fresh, independent expected cents match and invalid states are rejected."
} finally {
    if($dbId) {
        $identity=(& docker inspect --format '{{.Name}}|{{index .Config.Labels "rowad.restore.finance"}}' $dbId | Out-String).Trim()
        if($identity -ne "/$name|$runId"){throw 'Disposable financial container identity changed.'}
        & docker rm -f -v $dbId|Out-Null
        Checked 'Clean up owned disposable financial container and anonymous volume'
    }
    # Retain small synthetic archive, SQL and result evidence; no filesystem deletion.
}
