[CmdletBinding()]
param([string] $ResultPath)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$runId=[guid]::NewGuid().ToString('N')
$name='rowad-manual-restore-assets-'+$runId.Substring(0,12)
$id=$null; $checks=[Collections.Generic.List[string]]::new(); $step='initialization'
$image='postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'
function Checked { if($LASTEXITCODE -ne 0) { throw "Disposable manual restore fixture failed: $step" } }
function Sql([string] $Statement) {
    $output=$Statement | & docker exec -i -u postgres $id psql -X -At -v ON_ERROR_STOP=1 -U postgres -d rowad 2>$null | Out-String
    Checked
    return $output.Trim()
}
try {
    $seed=Join-Path $repo 'tests/fixtures/restore-drill/seed-disposable-accounts.sql'
    $seedText=[IO.File]::ReadAllText($seed)
    $id=(& docker run -d --rm --pull never --network none --name $name --label "rowad.manual.restore.test=$runId" --env POSTGRES_HOST_AUTH_METHOD=trust $image|Out-String).Trim()
    Checked
    $ready=$false
    for($attempt=0;$attempt -lt 60;$attempt++) {
        & docker exec -u postgres $id sh -c 'test "$(cat /proc/1/comm)" = postgres && pg_isready -U postgres -d postgres' *> $null
        if($LASTEXITCODE -eq 0) { $ready=$true; break }
        Start-Sleep -Seconds 1
    }
    if(-not $ready) { throw 'Disposable database failed readiness.' }
    $step='create isolated roles'
    & docker exec -u postgres $id psql -X -q -v ON_ERROR_STOP=1 -d postgres -c 'CREATE ROLE rowad_migrator LOGIN; CREATE ROLE rowad_runtime LOGIN; CREATE ROLE rowad_backup LOGIN;' *> $null
    Checked
    $step='create isolated database'
    & docker exec -u postgres $id createdb -U postgres -O rowad_migrator rowad *> $null
    Checked
    [void](Sql 'ALTER SCHEMA public OWNER TO rowad_migrator;')
    $migrations=@(Get-ChildItem -LiteralPath (Join-Path $repo 'backend/src/main/resources/db/migration') -File -Filter '*.sql' | Sort-Object { [int]($_.Name -replace '^V([0-9]+)__.*$','$1') })
    foreach($file in $migrations) {
        $step=$file.Name
        ("SET ROLE rowad_migrator;`n"+[IO.File]::ReadAllText($file.FullName)) | & docker exec -i -u postgres $id psql -X -q --single-transaction -v ON_ERROR_STOP=1 -d rowad *> $null
        Checked
    }
    $checks.Add('Actual current migration SQL initialized a disposable database')
    $seedText | & docker exec -i -u postgres $id psql -X -q -v ON_ERROR_STOP=1 -d rowad *> $null
    if($LASTEXITCODE -eq 0) { throw 'Fixture without isolated project guard was accepted.' }
    if((Sql 'SELECT count(*) FROM app_user') -cne '0') { throw 'Rejected fixture wrote users.' }
    $checks.Add('Missing isolated project guard rejects before account insertion')
    ("SET rowad.restore_drill_project='rowad';`n"+$seedText) | & docker exec -i -u postgres $id psql -X -q -v ON_ERROR_STOP=1 -d rowad *> $null
    if($LASTEXITCODE -eq 0) { throw 'Production project was accepted by fixture.' }
    $checks.Add('Production project guard rejected')
    [void](Sql ("SET rowad.restore_drill_project='rowad-restore-fixture';`n"+$seedText))
    if((Sql "SELECT count(*) FROM app_user WHERE normalized_username LIKE 'restore_drill_%' AND active AND NOT must_change_password") -cne '4') { throw 'Four fixture accounts were not provisioned.' }
    if((Sql "SELECT count(*) FROM user_role ur JOIN app_user u ON u.id=ur.user_id JOIN app_role r ON r.id=ur.role_id WHERE (u.username,r.code) IN (('restore_drill_manager','SYSTEM_MANAGER'),('restore_drill_employee','EMPLOYEE'),('restore_drill_cashier','CASHIER'),('restore_drill_technician','TECHNICIAN'))") -cne '4') { throw 'Fixture role mappings differ.' }
    $checks.Add('Four isolated accounts and exact current role mappings provisioned')
    ("SET rowad.restore_drill_project='rowad-restore-fixture';`n"+$seedText) | & docker exec -i -u postgres $id psql -X -q -v ON_ERROR_STOP=1 -d rowad *> $null
    if($LASTEXITCODE -eq 0 -or (Sql 'SELECT count(*) FROM app_user') -cne '4') { throw 'Collision handling overwrote or duplicated retained users.' }
    $checks.Add('Repeat provisioning rejects without changing retained accounts')
    $package=Join-Path $repo 'deployment/scripts/package-release.ps1'
    $tokens=$null; $errors=$null
    $ast=[Management.Automation.Language.Parser]::ParseFile($package,[ref]$tokens,[ref]$errors)
    if($errors.Count) { throw 'Packaging script has parse errors.' }
    $assignment=$ast.Find({param($n) $n -is [Management.Automation.Language.AssignmentStatementAst] -and $n.Left.Extent.Text -eq '$required'},$true)
    $inventory=@($assignment.Right.FindAll({param($n) $n -is [Management.Automation.Language.StringConstantExpressionAst]},$true) | ForEach-Object Value)
    foreach($relative in $inventory) { if(-not(Test-Path -LiteralPath (Join-Path $repo $relative) -PathType Leaf)) { throw "Missing base release inventory: $relative" } }
    if($inventory -cnotcontains 'tests/fixtures/restore-drill/seed-disposable-accounts.sql') { throw 'Guarded seed missing from release inventory.' }
    $checks.Add('Every base release inventory file exists including guarded restore seed')
    $checker=$ast.Find({param($n) $n -is [Management.Automation.Language.IfStatementAst] -and $n.Extent.Text.StartsWith('if (Test-Path -LiteralPath $backupPath -PathType Leaf)')},$true)
    if(-not $checker) { throw 'Backup capability guard is missing.' }
    $backupPath=Join-Path $repo 'deployment/scripts/backup.ps1'
    $backupImplemented=$false
    Invoke-Expression $checker.Extent.Text
    if(-not $backupImplemented) { throw 'Actual snapshot implementation rejected by packaging.' }
    $checks.Add('Real snapshot implementation accepted despite inactive unsupported-mode messages')
    $result=@{state='PASS_SCOPED_MANUAL_RESTORE_ASSETS';checks=@($checks.ToArray());tests=$checks.Count;failures=0;
        migrationsApplied=$migrations.Count;productionTouched=$false;fullProductionRestoreQualified=$false;
        seedSha256=(Get-FileHash -LiteralPath $seed -Algorithm SHA256).Hash.ToLowerInvariant()}
    if($ResultPath) { [IO.File]::WriteAllText($ResultPath,($result|ConvertTo-Json -Depth 8),[Text.UTF8Encoding]::new($false)) }
    Write-Output "PASS $($checks.Count) manual restore asset checks; actual current migration SQL and fixture insertion executed in disposable PostgreSQL."
} finally {
    if($id) {
        $owned=(& docker inspect --format '{{index .Config.Labels "rowad.manual.restore.test"}}' $id|Out-String).Trim()
        if($LASTEXITCODE -ne 0 -or $owned -cne $runId) { throw 'Disposable cleanup ownership differs.' }
        & docker rm -f $id *> $null
        Checked
    }
}
