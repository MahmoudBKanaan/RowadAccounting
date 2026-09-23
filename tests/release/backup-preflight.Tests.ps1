[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$backup = Join-Path $repo 'deployment/scripts/backup.ps1'
$root = Join-Path 'C:\RowadBuildCache\disposable\20-02-preflight-probe' ([guid]::NewGuid().ToString('N'))
if (Test-Path -LiteralPath $root) { throw 'Disposable preflight test root already exists.' }

function Protect([string] $Path) {
    if (Test-Path -LiteralPath $Path -PathType Leaf) { return } # inherits the protected parent ACL
    $acl = Get-Acl -LiteralPath $Path
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($rule in @($acl.Access)) { [void]$acl.RemoveAccessRuleAll($rule) }
    $inheritance = if (Test-Path -LiteralPath $Path -PathType Container) {
        [Security.AccessControl.InheritanceFlags]'ContainerInherit, ObjectInherit'
    } else { [Security.AccessControl.InheritanceFlags]::None }
    foreach ($identity in @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
            'NT AUTHORITY\SYSTEM','BUILTIN\Administrators') | Select-Object -Unique) {
        $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($identity,
            'FullControl', $inheritance, [Security.AccessControl.PropagationFlags]::None,
            [Security.AccessControl.AccessControlType]::Allow))
    }
    Set-Acl -LiteralPath $Path -AclObject $acl
}

foreach ($sub in @('','config','secrets','staging','repository')) {
    $path = if ($sub) { Join-Path $root $sub } else { $root }
    [void](New-Item -ItemType Directory -Path $path -Force)
    Protect $path
}
[IO.File]::WriteAllText((Join-Path $root 'ROWAD_DISPOSABLE_PREFLIGHT_TEST.marker'),
    'ROWAD_DISPOSABLE_PREFLIGHT_TEST_V1')
$secret = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
foreach ($name in @('backup-db-password.txt','restic-password.txt')) {
    $path = Join-Path $root "secrets\$name"
    [IO.File]::WriteAllText($path, $secret + "`n")
    Protect $path
}
$secret = $null
$config = [ordered]@{
    expectedWindowsIdentity = [Security.Principal.WindowsIdentity]::GetCurrent().Name
    repositoryPath = Join-Path $root 'repository'
    backupStagingPath = Join-Path $root 'staging'
    backupDbPasswordFile = Join-Path $root 'secrets\backup-db-password.txt'
    resticPasswordFile = Join-Path $root 'secrets\restic-password.txt'
    stagingRequiredBytes = 21474836480
    repositoryRequiredBytes = 88811160064
    untouchedReserveBytes = 50000000000
    disposableProject = 'rowad-preflight-test'
}
$configPath = Join-Path $root 'config\backup-run.json'
function SaveConfig {
    [IO.File]::WriteAllText($configPath, ($config | ConvertTo-Json -Depth 4))
    Protect $configPath
}
SaveConfig
$statusRoot = Join-Path $root 'status'
[void](New-Item -ItemType Directory -Path $statusRoot)
Protect $statusRoot
$lastGood = [DateTimeOffset]::UtcNow.AddHours(-1).ToString('o')
[IO.File]::WriteAllText((Join-Path $statusRoot 'rowad-backup-status.properties'),
    "schemaVersion=1`nbackupState=SUCCEEDED`nlastAttemptAtUtc=$lastGood`nlastSuccessfulAtUtc=$lastGood`nrestoreTestState=NOT_PERFORMED`n")
[IO.File]::WriteAllText((Join-Path $statusRoot 'backup-last-good.json'),
    '{"snapshotId":"known-good-test-snapshot"}')
$lastGoodHash = (Get-FileHash -LiteralPath (Join-Path $statusRoot 'backup-last-good.json') -Algorithm SHA256).Hash

function InvokeProbe([int] $Hold = 0) {
    $output = & pwsh -NoProfile -File $backup -ConfigPath $configPath -PreflightOnly `
        -DisposablePreflightProbe -ProbeHoldSeconds $Hold 2>&1 | Out-String
    return [pscustomobject]@{ ExitCode = $LASTEXITCODE; Output = $output }
}
function AssertState([string] $Expected) {
    $content = Get-Content -LiteralPath (Join-Path $statusRoot 'rowad-backup-status.properties') -Raw
    if ($content -notmatch "(?m)^backupState=$Expected$" -or
        $content -notmatch "(?m)^lastSuccessfulAtUtc=$([regex]::Escape($lastGood))$" -or
        (Get-FileHash -LiteralPath (Join-Path $statusRoot 'backup-last-good.json') -Algorithm SHA256).Hash -ne $lastGoodHash) {
        throw 'Preflight corrupted the previous success or last-good snapshot record.'
    }
}

$config.repositoryRequiredBytes = [long]1TB
SaveConfig
$low = InvokeProbe
if ($low.ExitCode -eq 0 -or $low.Output -notmatch 'Insufficient shared disk space') {
    throw 'Low-space preflight did not fail visibly.'
}
AssertState FAILED
$config.repositoryRequiredBytes = 88811160064
SaveConfig
$config.resticPasswordFile = Join-Path $root 'secrets\missing.txt'
SaveConfig
$credential = InvokeProbe
if ($credential.ExitCode -eq 0 -or $credential.Output -notmatch 'credential is missing') {
    throw 'Missing credential preflight did not fail visibly.'
}
AssertState FAILED
$config.resticPasswordFile = Join-Path $root 'secrets\restic-password.txt'
SaveConfig
$restoreStatus = Join-Path $statusRoot 'restore-last-run.json'
[IO.File]::WriteAllText($restoreStatus, '{"state":"RUNNING"}')
$recovery = InvokeProbe
if ($recovery.ExitCode -eq 0 -or $recovery.Output -notmatch 'recovery or retention operation') {
    throw 'Active recovery preflight did not fail visibly.'
}
AssertState FAILED
Remove-Item -LiteralPath $restoreStatus -Force

$suffix = [guid]::NewGuid().ToString('N').Substring(0, 12)
$dbName = "rowad-preflight-db-$suffix"
$appName = "rowad-preflight-app-$suffix"
$dbId = $null
$appId = $null
function StopDisposableContainers {
    foreach ($id in @($appId,$dbId)) {
        if (-not $id) { continue }
        $labels = (& docker inspect --format '{{index .Config.Labels "com.docker.compose.project"}}' $id | Out-String).Trim()
        if ($labels -eq 'rowad-preflight-test') { & docker rm -f $id | Out-Null }
    }
}
trap { StopDisposableContainers; break }
$dbId = (& docker run -d --pull never --name $dbName `
    --label com.docker.compose.project=rowad-preflight-test `
    --label com.docker.compose.service=db `
    --health-cmd 'pg_isready -h 127.0.0.1 -U postgres -d postgres' `
    --health-interval 2s --health-retries 15 `
    -e POSTGRES_PASSWORD=disposable-preflight-only `
    postgres:17.11-bookworm | Out-String).Trim()
if ($LASTEXITCODE -ne 0) { throw 'Could not start disposable PostgreSQL.' }
$appId = (& docker run -d --pull never --name $appName `
    --label com.docker.compose.project=rowad-preflight-test `
    --label com.docker.compose.service=app `
    --health-cmd true --health-interval 2s --health-retries 15 `
    postgres:17.11-bookworm sleep 120 | Out-String).Trim()
if ($LASTEXITCODE -ne 0) { throw 'Could not start disposable app-health sentinel.' }
$deadline = [DateTimeOffset]::UtcNow.AddSeconds(60)
do {
    $dbHealth = (& docker inspect --format '{{.State.Health.Status}}' $dbId | Out-String).Trim()
    $appHealth = (& docker inspect --format '{{.State.Health.Status}}' $appId | Out-String).Trim()
    if ($dbHealth -eq 'healthy' -and $appHealth -eq 'healthy') { break }
    Start-Sleep -Seconds 1
} while ([DateTimeOffset]::UtcNow -lt $deadline)
if ($dbHealth -ne 'healthy' -or $appHealth -ne 'healthy') {
    throw 'Disposable test containers did not become healthy.'
}

$stdout = Join-Path $root 'first.stdout.txt'
$stderr = Join-Path $root 'first.stderr.txt'
$process = Start-Process -FilePath (Get-Command pwsh).Source -WindowStyle Hidden -PassThru `
    -ArgumentList @('-NoProfile','-File',"`"$backup`"",'-ConfigPath',"`"$configPath`"",
        '-PreflightOnly','-DisposablePreflightProbe','-ProbeHoldSeconds','10') `
    -RedirectStandardOutput $stdout -RedirectStandardError $stderr
try {
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds(20)
    while ([DateTimeOffset]::UtcNow -lt $deadline) {
        $lastRun = Join-Path $statusRoot 'backup-last-run.json'
        if ((Test-Path -LiteralPath $lastRun) -and
            (Get-Content -LiteralPath $lastRun -Raw) -match '"step":"staging-owned"') { break }
        if ($process.HasExited) { break }
        Start-Sleep -Milliseconds 200
    }
    # The first process owns the mutex throughout preflight and its hold.
    $overlap = InvokeProbe
    if ($overlap.ExitCode -eq 0 -or $overlap.Output -notmatch 'owns the host mutex') {
        throw 'Overlapping preflight was not refused by the host mutex.'
    }
    AssertState RUNNING
    if (-not $process.WaitForExit(30000) -or $process.ExitCode -ne 0) {
        throw "First preflight failed: $(Get-Content -LiteralPath $stderr -Raw)"
    }
} finally { $process.Dispose() }
AssertState FAILED
if (@(Get-ChildItem -LiteralPath (Join-Path $root 'staging') -Directory).Count -ne 1) {
    throw 'Successful preflight did not create one unique owned staging directory.'
}
& docker stop $dbId | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Could not stop disposable DB for prerequisite failure test.' }
$databaseDown = InvokeProbe
if ($databaseDown.ExitCode -eq 0 -or $databaseDown.Output -notmatch 'Exactly one running db') {
    throw 'Unavailable database preflight did not fail visibly.'
}
AssertState FAILED
Write-Output "PASS low-space, missing-secret, recovery and database refusal; mutex overlap; healthy preflight; immutable last-good record: $root"
StopDisposableContainers
