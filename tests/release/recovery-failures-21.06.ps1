[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$base = 'C:\RowadBuildCache\disposable\21-06-recovery'
$id = [guid]::NewGuid().ToString('N')
$root = Join-Path $base $id
$project = 'rowad-recovery-' + $id.Substring(0,8)
$composeFile = Join-Path $repo 'deployment\compose.dev.yaml'
$node = 'C:\RowadBuildTools\node-v24.19.0\node-v24.19.0-win-x64\node.exe'
$probe = Join-Path $repo 'tests\e2e\recovery-21.06.mjs'
$envFile = Join-Path $root '.env'
$statePath = Join-Path $root 'state.json'
$evidencePath = Join-Path $root 'evidence.json'
$source = Join-Path $root 'recovery-source'
$repository = Join-Path $root 'Desktop-backup-test-only'
$restored = Join-Path $root 'restored'
$passwordFile = Join-Path $root 'restic-password.txt'
$startupOverride = Join-Path $root 'app-override.yaml'
$activeOverride = $startupOverride
$maintenanceImage = 'rowad/maintenance:18-07-local'
$appImage = 'rowad/app:dev-20260923-validated-2'
$dbImage = 'postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'
$started = [DateTimeOffset]::UtcNow.ToString('o')
$evidence = [ordered]@{ instruction = '21.06'; project = $project; root = $root;
    startedAtUtc = $started; testOnly = $true; classes = @(); result = 'RUNNING' }

function Invoke-DockerChecked([string[]] $Arguments) {
    $output = @(& docker @Arguments 2>&1)
    if ($LASTEXITCODE -ne 0) { throw "Docker command failed: $($Arguments[0..([Math]::Min(2,$Arguments.Count-1))] -join ' '): $($output -join ' ')" }
    return $output
}
function Compose([string[]] $Arguments, [string] $Override = '') {
    if (-not $Override) { $Override = $startupOverride }
    $args = @('compose','--env-file',$envFile,'-p',$project,'-f',$composeFile)
    if ($Override) { $args += @('-f',$Override) }
    Invoke-DockerChecked ($args + $Arguments)
}
function Container([string] $Service, [string] $Override = '') {
    $cid = [string]((Compose @('ps','-q',$Service) $Override | Out-String).Trim())
    if ($cid -notmatch '^[a-f0-9]{12,64}$') { throw "Missing disposable $Service container" }
    $label = [string]((Invoke-DockerChecked @('inspect','--format','{{ index .Config.Labels "com.docker.compose.project" }}',$cid) | Out-String).Trim())
    if ($label -ne $project) { throw "Container project label mismatch: $Service" }
    return $cid
}
function Sql([string] $Query, [string] $Override = '') {
    $cid = Container 'db' $Override
    return [string]((Invoke-DockerChecked @('exec',$cid,'psql','-U','rowad_migrator','-d','rowad_dev',
        '-At','-v','ON_ERROR_STOP=1','-c',$Query) | Out-String).Trim())
}
function WaitHealthy([string] $Service, [string] $Override = '') {
    $deadline = [DateTimeOffset]::UtcNow.AddMinutes(3)
    while ([DateTimeOffset]::UtcNow -lt $deadline) {
        try {
            $cid = Container $Service $Override
            $health = [string]((Invoke-DockerChecked @('inspect','--format','{{.State.Health.Status}}',$cid) | Out-String).Trim())
            if ($health -eq 'healthy') { return }
        } catch { }
        Start-Sleep -Seconds 2
    }
    throw "$Service did not become healthy"
}
function AssertDisposableVolume([string] $Name, [string] $Component) {
    if ($Name -notmatch '^rowad-recovery-[a-f0-9]{8}_(pgdata|uploads)$' -or
        -not $Name.StartsWith("${project}_",[StringComparison]::Ordinal)) {
        throw "Unexpected volume name: $Name"
    }
    $label = [string]((Invoke-DockerChecked @('volume','inspect','--format',
        '{{ index .Labels "com.docker.compose.project" }}|{{ index .Labels "com.docker.compose.volume" }}',$Name) | Out-String).Trim())
    if ($label -ne "$project|$Component") { throw "Disposable volume label mismatch: $Name ($label)" }
}
function RunProbe([string] $Phase, [string] $Override = '', [string] $LogName = '') {
    if (-not $Override) { $Override = $startupOverride }
    $env:ROWAD_RECOVERY_PROJECT = $project
    $env:ROWAD_RECOVERY_COMPOSE = $composeFile
    $env:ROWAD_RECOVERY_OVERRIDE = $Override
    $env:ROWAD_RECOVERY_ENV_FILE = $envFile
    $output = @(& $node $probe $Phase $statePath 2>&1)
    if ($LASTEXITCODE -ne 0) { throw "$Phase browser probe failed: $($output -join [Environment]::NewLine)" }
    if (-not $LogName) { $LogName = $Phase }
    $output | Set-Content -LiteralPath (Join-Path $root "$LogName.log") -Encoding utf8
    return $output
}
function SaveEvidence() {
    $evidence | ConvertTo-Json -Depth 9 | Set-Content -LiteralPath $evidencePath -Encoding utf8
}

if (-not (Test-Path -LiteralPath $node -PathType Leaf) -or
    -not (Test-Path -LiteralPath $probe -PathType Leaf) -or
    -not (Test-Path -LiteralPath (Join-Path $repo 'backend\target\rowad-backend-0.0.1-SNAPSHOT.jar') -PathType Leaf) -or
    -not (Test-Path -LiteralPath (Join-Path $repo 'frontend\dist\index.html') -PathType Leaf)) {
    throw 'Prepared local Node, browser probe, backend JAR and web build are required.'
}
foreach ($image in @($appImage,$maintenanceImage,$dbImage)) { Invoke-DockerChecked @('image','inspect',$image) | Out-Null }
$evidence.appImage = $appImage
$evidence.appImageId = [string]((Invoke-DockerChecked @('image','inspect','--format','{{.Id}}',$appImage) | Out-String).Trim())
if ((Invoke-DockerChecked @('ps','--format','{{.Names}}') | Out-String) -match 'rowad-recovery-') {
    throw 'Another recovery test appears active; refuse shared port and deletion.'
}
if (Test-Path -LiteralPath $root) { throw 'Fresh disposable root already exists.' }
New-Item -ItemType Directory -Path $root,$source,$repository,$restored | Out-Null
[IO.File]::WriteAllText((Join-Path $root 'ROWAD_DISPOSABLE_RECOVERY_21_06.marker'), 'ROWAD_DISPOSABLE_RECOVERY_21_06_V1')
& (Join-Path $repo 'deployment\scripts\New-DevCertificate.ps1') -OutputDirectory (Join-Path $root 'cert') | Out-Null
$random = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
$envContent = @(
    "ROWAD_DEV_ADMIN_PASSWORD=$random",
    "ROWAD_DEV_MIGRATION_PASSWORD=$random",
    "ROWAD_DEV_RUNTIME_PASSWORD=$random",
    "ROWAD_DEV_CERT_DIR=$(Join-Path $root 'cert')"
) -join "`n"
[IO.File]::WriteAllText($envFile,$envContent + "`n")
[IO.File]::WriteAllText($passwordFile,
    [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(48)))
Copy-Item -LiteralPath (Join-Path $repo 'deployment\scripts\dev-app-health.sh') `
    -Destination (Join-Path $root 'dev-app-health.sh')
$appOverride = @"
services:
  app:
    image: $appImage
    volumes: !override
      - type: bind
        source: C:/RowadBuildCache/disposable/21-06-recovery/$id/dev-app-health.sh
        target: /opt/rowad/dev-app-health.sh
        read_only: true
      - type: volume
        source: uploads
        target: /var/lib/rowad/uploads
"@
[IO.File]::WriteAllText($startupOverride,$appOverride)
SaveEvidence
try {
    Compose @('up','-d','--no-build','--pull','never','db') | Out-Null
    WaitHealthy 'db'
    Compose @('create','app') | Out-Null
    $testUploads = "${project}_uploads"
    AssertDisposableVolume $testUploads 'uploads'
    Invoke-DockerChecked @('run','--rm','--pull','never','--network','none','--user','0:0',
        '--mount',"type=volume,src=$testUploads,dst=/uploads",$dbImage,
        'chown','10001:10001','/uploads') | Out-Null
    Compose @('up','-d','--no-build','--pull','never','app','web') | Out-Null
    WaitHealthy 'app'
    $db = Container 'db'
    Invoke-DockerChecked @('cp',(Join-Path $repo 'tests\e2e\fixtures\real-auth-seed.sql'),"${db}:/tmp/rowad-recovery-seed.sql") | Out-Null
    Invoke-DockerChecked @('exec',$db,'psql','-U','rowad_migrator','-d','rowad_dev','-v','ON_ERROR_STOP=1',
        '-f','/tmp/rowad-recovery-seed.sql') | Out-Null
    RunProbe 'seed' | Out-Null
    $state = Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json

    # AT44: container recreation retains the original external DB and upload volumes.
    $oldDbVolume = "${project}_pgdata"
    $oldUploadVolume = "${project}_uploads"
    AssertDisposableVolume $oldDbVolume 'pgdata'
    AssertDisposableVolume $oldUploadVolume 'uploads'
    $dbBefore = Sql 'SELECT count(*) FROM sales_order'
    Compose @('up','-d','--no-build','--pull','never','--force-recreate') | Out-Null
    WaitHealthy 'db'; WaitHealthy 'app'
    RunProbe 'verify' '' 'verify-container' | Out-Null
    if ((Sql 'SELECT count(*) FROM sales_order') -ne $dbBefore) { throw 'Container recreation changed order count.' }
    $evidence.classes += [ordered]@{ name = 'AT44-container-only'; outcome = 'PASS';
        dbVolume = $oldDbVolume; uploadVolume = $oldUploadVolume; orderCount = $dbBefore;
        fileSha256 = $state.file.sha256; pdfSha256 = $state.pdf.sha256 }
    SaveEvidence

    # AT50: the trigger sleeps inside each transaction. The probe observes PgSleep
    # before killing the exact test app/DB container and checks rollback after restart.
    RunProbe 'crash' | Out-Null
    $evidence.classes += [ordered]@{ name = 'AT50-controlled-crashes'; outcome = 'PASS';
        interrupted = @('app/payment','db/refund','app/claim','app/partial-upload');
        finding = 'pending changes rolled back; no receipt, refund, assignee or valid partial-blob reference survived' }
    SaveEvidence

    # Take a coherent test-only recovery point with app/web stopped. This is not
    # the real Desktop backup or a production scheduled-backup acceptance result.
    Compose @('stop','app','web') | Out-Null
    $db = Container 'db'
    Invoke-DockerChecked @('exec',$db,'pg_dump','-U','rowad_migrator','-d','rowad_dev',
        '-Fc','-f','/tmp/rowad-21-06.dump') | Out-Null
    Invoke-DockerChecked @('cp',"${db}:/tmp/rowad-21-06.dump",(Join-Path $source 'rowad.dump')) | Out-Null
    $dumpList = Invoke-DockerChecked @('exec',$db,'pg_restore','--list','/tmp/rowad-21-06.dump')
    if (@($dumpList).Count -lt 30) { throw 'Disposable database dump is not credible.' }
    $sourceMount = "type=bind,src=$source,dst=/backup"
    Invoke-DockerChecked @('run','--rm','--pull','never','--network','none','--user','0:0',
        '--mount',"type=volume,src=$oldUploadVolume,dst=/uploads,readonly",
        '--mount',$sourceMount,$dbImage,'sh','-c','tar -cf /backup/uploads.tar -C /uploads .') | Out-Null
    $countsBefore = Sql "SELECT (SELECT count(*) FROM sales_order)||'|'||(SELECT count(*) FROM invoice)||'|'||(SELECT count(*) FROM receipt)||'|'||(SELECT count(*) FROM production_task)||'|'||(SELECT count(*) FROM file_object)||'|'||(SELECT count(*) FROM task_attachment)"
    $numbersBefore = Sql "SELECT (SELECT last_value FROM order_number_seq)||'|'||(SELECT last_value FROM invoice_number_seq)||'|'||(SELECT last_value FROM receipt_number_seq)||'|'||(SELECT last_value FROM task_number_seq)"
    $manifest = [ordered]@{ sourceCutoffUtc = [DateTimeOffset]::UtcNow.ToString('o');
        counts = $countsBefore; sequenceValues = $numbersBefore;
        dumpSha256 = (Get-FileHash -LiteralPath (Join-Path $source 'rowad.dump') -Algorithm SHA256).Hash;
        uploadsSha256 = (Get-FileHash -LiteralPath (Join-Path $source 'uploads.tar') -Algorithm SHA256).Hash;
        sourceProject = $project; productionBackup = $false }
    $manifest | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $source 'manifest.json') -Encoding utf8
    $repoMount = "type=bind,src=$repository,dst=/repository"
    $passMount = "type=bind,src=$passwordFile,dst=/run/secrets/restic-password,readonly"
    Invoke-DockerChecked @('run','--rm','--pull','never','--network','none','--user','0:0',
        '--entrypoint','restic','--mount',$repoMount,'--mount',$passMount,$maintenanceImage,
        '-r','/repository','--password-file','/run/secrets/restic-password','init') | Out-Null
    $backupOutput = Invoke-DockerChecked @('run','--rm','--pull','never','--network','none','--user','0:0',
        '--entrypoint','restic','--mount',$repoMount,'--mount',$passMount,
        '--mount',"type=bind,src=$source,dst=/source,readonly",$maintenanceImage,
        '-r','/repository','--password-file','/run/secrets/restic-password',
        'backup','--json','--tag','rowad-21-06-test','/source')
    $snapshot = @($backupOutput | Where-Object { $_ -match '^\s*\{' } |
        ForEach-Object { $_ | ConvertFrom-Json } | Where-Object message_type -eq 'summary')
    if ($snapshot.Count -ne 1 -or $snapshot[0].snapshot_id -notmatch '^[a-f0-9]{64}$') {
        throw 'Restic did not publish one verified disposable snapshot.'
    }
    $snapshotId = [string]$snapshot[0].snapshot_id
    Invoke-DockerChecked @('run','--rm','--pull','never','--network','none','--user','0:0',
        '--entrypoint','restic','--mount',$repoMount,'--mount',$passMount,
        '--mount',"type=bind,src=$restored,dst=/restore",$maintenanceImage,
        '-r','/repository','--password-file','/run/secrets/restic-password',
        'restore',$snapshotId,'--target','/restore') | Out-Null
    $restoredSource = Join-Path $restored 'source'
    foreach ($file in @('rowad.dump','uploads.tar')) {
        $originalHash = (Get-FileHash -LiteralPath (Join-Path $source $file) -Algorithm SHA256).Hash
        $restoredHash = (Get-FileHash -LiteralPath (Join-Path $restoredSource $file) -Algorithm SHA256).Hash
        if ($originalHash -ne $restoredHash) { throw "Restic restore changed $file" }
    }

    # Explicit loss of only the marked test containers and volumes. No `down -v`
    # is used, and a fresh differently named pair receives the restored bytes.
    Compose @('down') | Out-Null
    AssertDisposableVolume $oldDbVolume 'pgdata'
    AssertDisposableVolume $oldUploadVolume 'uploads'
    Invoke-DockerChecked @('volume','rm',$oldDbVolume,$oldUploadVolume) | Out-Null
    $newDbVolume = "${project}_restored_pgdata"
    $newUploadVolume = "${project}_restored_uploads"
    $override = Join-Path $root 'restored-volumes.yaml'
    [IO.File]::WriteAllText($override,$appOverride +
        "`nvolumes:`n  pgdata:`n    name: $newDbVolume`n  uploads:`n    name: $newUploadVolume`n")
    $activeOverride = $override
    Compose @('up','-d','--no-build','--pull','never','db') $override | Out-Null
    WaitHealthy 'db' $override
    $newDb = Container 'db' $override
    Invoke-DockerChecked @('cp',(Join-Path $restoredSource 'rowad.dump'),"${newDb}:/tmp/rowad-21-06.dump") | Out-Null
    Invoke-DockerChecked @('exec',$newDb,'pg_restore','-U','rowad_migrator','-d','rowad_dev',
        '--no-owner','--clean','--if-exists','/tmp/rowad-21-06.dump') | Out-Null
    Invoke-DockerChecked @('volume','create',$newUploadVolume) | Out-Null
    Invoke-DockerChecked @('run','--rm','--pull','never','--network','none','--user','0:0',
        '--mount',"type=volume,src=$newUploadVolume,dst=/uploads",
        '--mount',"type=bind,src=$restoredSource,dst=/backup,readonly",$dbImage,
        'sh','-c','tar -xf /backup/uploads.tar -C /uploads && chown -R 10001:10001 /uploads') | Out-Null
    $countsAfter = Sql "SELECT (SELECT count(*) FROM sales_order)||'|'||(SELECT count(*) FROM invoice)||'|'||(SELECT count(*) FROM receipt)||'|'||(SELECT count(*) FROM production_task)||'|'||(SELECT count(*) FROM file_object)||'|'||(SELECT count(*) FROM task_attachment)" $override
    $numbersAfter = Sql "SELECT (SELECT last_value FROM order_number_seq)||'|'||(SELECT last_value FROM invoice_number_seq)||'|'||(SELECT last_value FROM receipt_number_seq)||'|'||(SELECT last_value FROM task_number_seq)" $override
    if ($countsAfter -ne $countsBefore -or $numbersAfter -ne $numbersBefore) {
        throw 'Restored counts or sequence high-water values differ.'
    }
    Compose @('up','-d','--no-build','--pull','never','app','web') $override | Out-Null
    WaitHealthy 'app' $override
    RunProbe 'verify' $override 'verify-restored' | Out-Null
    $numberOutput = RunProbe 'number' $override
    $numberResult = @($numberOutput | Where-Object { $_ -match '^\{"phase":"number"' } |
        ForEach-Object { $_ | ConvertFrom-Json })
    if ($numberResult.Count -ne 1 -or $numberResult[0].result -ne 'all four namespaces advanced without reuse') {
        throw 'Post-restore numbering probe did not produce a complete result.'
    }
    $evidence.classes += [ordered]@{ name = 'AT45-disposable-volume-restore'; outcome = 'PASS_TEST_ONLY';
        snapshotId = $snapshotId; lostVolumes = @($oldDbVolume,$oldUploadVolume);
        newVolumes = @($newDbVolume,$newUploadVolume); counts = $countsAfter;
        sequences = $numbersAfter; dumpSha256 = $manifest.dumpSha256;
        uploadsArchiveSha256 = $manifest.uploadsSha256;
        postRestoreAllocated = $numberResult[0].newlyAllocated;
        note = 'Local disposable restic repository; actual Desktop scheduled backup still unverified' }
    $evidence.result = 'PASS_DISPOSABLE_CLASSES_ONLY'
    SaveEvidence
} catch {
    $evidence.result = 'FAILED'
    $evidence.error = $_.Exception.Message
    SaveEvidence
    throw
} finally {
    $evidence.finishedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    if ($evidence.result -eq 'PASS_DISPOSABLE_CLASSES_ONLY') {
        try {
            Compose @('down') $activeOverride | Out-Null
            $evidence.containersStopped = $true
        } catch {
            $evidence.containersStopped = $false
            $evidence.cleanupError = $_.Exception.Message
        }
    }
    SaveEvidence
    Write-Output "Recovery test evidence: $evidencePath"
    Write-Output "Disposable project: $project. Restored test volumes are retained for inspection."
}
