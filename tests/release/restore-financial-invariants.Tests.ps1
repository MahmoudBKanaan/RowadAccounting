[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$tokens=$null; $errors=$null
$ast=[Management.Automation.Language.Parser]::ParseFile((Join-Path $repo 'deployment/scripts/Restore-Host.ps1'),[ref]$tokens,[ref]$errors)
if (@($errors).Count) { throw 'Restore-Host source does not parse.' }
$definition=$ast.Find({param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -ceq 'AssertBusinessInvariants'},$true)
if (-not $definition) { throw 'Restore invariant entry point is missing.' }
Invoke-Expression $definition.Extent.Text
$name='rowad-financial-restore-test-'+[guid]::NewGuid().ToString('N').Substring(0,12)
$id=$null
function Sql([string] $Id,[string] $Query) {
    $output=$Query | & docker exec -i $Id psql -X -v ON_ERROR_STOP=1 -U postgres -d postgres -At
    if ($LASTEXITCODE -ne 0) { throw 'Disposable financial recovery SQL failed.' }
    return ($output | Out-String).Trim()
}
function Reject([string] $Message) {
    $caught=$false
    try { AssertBusinessInvariants $id } catch { $caught=$_.Exception.Message -match 'invariants failed' }
    if (-not $caught) { throw "Invalid financial recovery was accepted: $Message" }
}
try {
    $id=(& docker run -d --pull never --network none --name $name --label rowad.disposable=financial-restore-invariants `
        -e POSTGRES_HOST_AUTH_METHOD=trust postgres:17.11-bookworm | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or $id -notmatch '^[a-f0-9]{64}$') { throw 'Disposable PostgreSQL creation failed.' }
    $deadline=[DateTimeOffset]::UtcNow.AddSeconds(60)
    do {
        & docker exec $id pg_isready -U postgres *> $null
        if ($LASTEXITCODE -eq 0) { break }
        Start-Sleep -Seconds 1
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    if ($LASTEXITCODE -ne 0) { throw 'Disposable PostgreSQL startup timed out.' }
    [void](Sql $id @'
CREATE TABLE sales_order(id int,status text,gross_total numeric,net_amount numeric,vat_amount numeric);
CREATE TABLE order_payment(id int,order_id int,gross_amount numeric,net_amount numeric,vat_amount numeric,paid_at timestamptz);
CREATE TABLE order_refund(id int,order_id int,payment_id int,gross_amount numeric,net_amount numeric,vat_amount numeric,refunded_at timestamptz);
CREATE TABLE receipt(id int,payment_id int,order_id int,issued_at timestamptz);
CREATE TABLE production_task(id int,status text,created_by int,assigned_technician_id int,started_at timestamptz,ended_at timestamptz,failure_reason text);
CREATE TABLE task_attachment(task_id int,file_id int,attached_by int);
CREATE TABLE file_object(id int,uploader_id int);
CREATE TABLE complaint(id int,submitted_by int);
CREATE TABLE complaint_attachment(complaint_id int,file_id int,submitted_by int);
INSERT INTO sales_order VALUES (1,'PENDING_PAYMENT',115,100,15),(2,'PARTIALLY_PAID',115,100,15),(3,'PAID',115,100,15),(4,'REFUNDED',115,100,15);
INSERT INTO order_payment VALUES (1,2,57.5,50,7.5,now()),(2,3,57.5,50,7.5,now()),(3,3,57.5,50,7.5,now()),(4,4,57.5,50,7.5,now()),(5,4,57.5,50,7.5,now());
INSERT INTO receipt SELECT id,id,order_id,paid_at+interval '1 second' FROM order_payment;
INSERT INTO order_refund VALUES (1,4,5,115,100,15,now()+interval '2 seconds');
INSERT INTO production_task VALUES (1,'CREATED',1,NULL,NULL,NULL,NULL);
INSERT INTO file_object VALUES (1,1);
INSERT INTO complaint VALUES (1,1);
INSERT INTO complaint_attachment VALUES (1,1,1);
INSERT INTO task_attachment VALUES (1,1,1);
'@)
    AssertBusinessInvariants $id
    [void](Sql $id 'UPDATE order_payment SET gross_amount=60 WHERE id=3;')
    Reject 'over-collected installment total'
    [void](Sql $id 'UPDATE order_payment SET gross_amount=57.5 WHERE id=3; DELETE FROM receipt WHERE payment_id=2;')
    Reject 'missing installment receipt'
    [void](Sql $id "INSERT INTO receipt VALUES (2,2,3,now()+interval '1 second'); UPDATE complaint_attachment SET submitted_by=2;")
    Reject 'complaint attachment ownership mismatch'
    Write-Output 'PASS pending, partial, multi-installment paid/refunded recovery; corrupt totals, missing receipts and complaint ownership rejected.'
} finally {
    if ($id) {
        $label=(& docker inspect --format '{{index .Config.Labels "rowad.disposable"}}' $id 2>$null | Out-String).Trim()
        $actual=(& docker inspect --format '{{.Name}}' $id 2>$null | Out-String).Trim()
        if ($label -ceq 'financial-restore-invariants' -and $actual -ceq "/$name") { & docker rm -f -v $id | Out-Null }
    }
}
