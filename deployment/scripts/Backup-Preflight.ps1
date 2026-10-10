# Dot-source only after common.ps1. This performs no dump, snapshot or retention.
function Assert-RowadLocalBackupPath([string] $Path, [string] $Label) {
    if (-not [IO.Path]::IsPathFullyQualified($Path) -or $Path -notmatch '^[A-Za-z]:\\' -or
        $Path -match '(?i)(onedrive|dropbox|google drive|icloud|\\\\)') {
        throw "$Label must be a local absolute non-cloud path."
    }
    $full = [IO.Path]::GetFullPath($Path).TrimEnd('\')
    $null = Assert-RowadUnsyncedLocalPath -Path $full -Label $Label
    $cursor = $full
    while ($cursor -and (Test-Path -LiteralPath $cursor)) {
        if ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw "$Label traverses a reparse point."
        }
        $parent = Split-Path -Parent $cursor
        if (-not $parent -or $parent -eq $cursor) { break }
        $cursor = $parent
    }
    $drive = [IO.DriveInfo]::new([IO.Path]::GetPathRoot($full))
    if (-not $drive.IsReady -or $drive.DriveType -ne [IO.DriveType]::Fixed -or
        $drive.DriveFormat -ne 'NTFS') { throw "$Label requires a ready local NTFS fixed disk." }
    return $full
}

function Read-RowadBackupStatus([string] $Root) {
    $path = Join-Path $Root 'status\rowad-backup-status.properties'
    $value = [ordered]@{}
    if (-not (Test-Path -LiteralPath $path)) {
        $value.backupState = 'NEVER'
        $value.restoreTestState = 'NOT_PERFORMED'
        return $value
    }
    if ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint -or
        (Get-Item -LiteralPath $path).Length -gt 2048) {
        throw 'Existing backup status manifest is unsafe or oversized.'
    }
    foreach ($line in [IO.File]::ReadAllLines($path, [Text.Encoding]::UTF8)) {
        if (-not $line) { continue }
        if ($line -notmatch '^([A-Za-z][A-Za-z0-9]*)=(.+)$' -or
            $Matches[1] -notin @('schemaVersion','backupState','lastAttemptAtUtc',
                'lastSuccessfulAtUtc','lastSuccessfulSnapshotId','lastSuccessfulGenerationId',
                'lastSuccessfulCutoffUtc','lastSuccessfulVerificationLevel',
                'restoreTestState','lastRestoreTestAtUtc',
                'lastRestoreTestDurationSeconds','lastRestoreTestCutoffUtc',
                'lastRestoreTestOperator','nextRestoreTestAtUtc','nextRestoreTestOwner') -or
            $value.Contains($Matches[1])) { throw 'Existing backup status manifest is invalid.' }
        $value[$Matches[1]] = $Matches[2]
    }
    if ($value.schemaVersion -ne '1' -or
        $value.backupState -notin @('NEVER','RUNNING','FAILED','SUCCEEDED') -or
        $value.restoreTestState -notin @('NOT_PERFORMED','PASSED','FAILED')) {
        throw 'Existing backup status manifest is invalid.'
    }
    foreach ($key in @('lastAttemptAtUtc','lastSuccessfulAtUtc',
            'lastSuccessfulCutoffUtc','lastRestoreTestAtUtc',
            'lastRestoreTestCutoffUtc','nextRestoreTestAtUtc')) {
        if ($value.Contains($key)) {
            $parsed = [DateTimeOffset]::MinValue
            if (-not [DateTimeOffset]::TryParseExact($value[$key], 'o',
                    [Globalization.CultureInfo]::InvariantCulture,
                    [Globalization.DateTimeStyles]::AssumeUniversal, [ref]$parsed) -or
                $parsed.Offset -ne [TimeSpan]::Zero) { throw 'Existing backup status time is invalid.' }
        }
    }
    if (($value.backupState -ne 'NEVER' -and -not $value.Contains('lastAttemptAtUtc')) -or
        ($value.backupState -eq 'SUCCEEDED' -and -not $value.Contains('lastSuccessfulAtUtc')) -or
        ($value.restoreTestState -ne 'NOT_PERFORMED' -and -not $value.Contains('lastRestoreTestAtUtc'))) {
        throw 'Existing backup status manifest is incomplete.'
    }
    $drillKeys = @('lastRestoreTestDurationSeconds','lastRestoreTestCutoffUtc',
        'lastRestoreTestOperator','nextRestoreTestAtUtc','nextRestoreTestOwner')
    if (@($drillKeys | Where-Object { $value.Contains($_) }).Count -gt 0) {
        if ($value.restoreTestState -ne 'PASSED' -or
            @($drillKeys | Where-Object { -not $value.Contains($_) }).Count -gt 0 -or
            $value.lastRestoreTestDurationSeconds -notmatch '^[1-9][0-9]{0,5}$' -or
            [long]$value.lastRestoreTestDurationSeconds -gt 604800 -or
            $value.lastRestoreTestOperator -notmatch '^[\p{L}0-9 ._@-]{3,100}$' -or
            $value.nextRestoreTestOwner -notmatch '^[\p{L}0-9 ._@-]{3,100}$' -or
            [DateTimeOffset]::Parse($value.lastRestoreTestCutoffUtc) -gt
                [DateTimeOffset]::Parse($value.lastRestoreTestAtUtc) -or
            [DateTimeOffset]::Parse($value.nextRestoreTestAtUtc) -le
                [DateTimeOffset]::Parse($value.lastRestoreTestAtUtc) -or
            [DateTimeOffset]::Parse($value.nextRestoreTestAtUtc) -gt
                [DateTimeOffset]::Parse($value.lastRestoreTestAtUtc).AddDays(35)) {
            throw 'Existing restore-drill detail is invalid.'
        }
    }
    $hasSnapshot = $value.Contains('lastSuccessfulSnapshotId') -or
        $value.Contains('lastSuccessfulGenerationId') -or
        $value.Contains('lastSuccessfulCutoffUtc') -or
        $value.Contains('lastSuccessfulVerificationLevel')
    if ($hasSnapshot -and (-not $value.Contains('lastSuccessfulAtUtc') -or
        $value.lastSuccessfulSnapshotId -notmatch '^[a-f0-9]{64}$' -or
        $value.lastSuccessfulGenerationId -notmatch '^dump-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{8}$' -or
        -not $value.Contains('lastSuccessfulCutoffUtc') -or
        $value.lastSuccessfulVerificationLevel -ne 'SNAPSHOT_SANITY_CHECKED')) {
        throw 'Existing backup snapshot identity is incomplete.'
    }
    return $value
}

function Write-RowadBackupAttempt([string] $Root, [object] $Previous,
        [ValidateSet('RUNNING','FAILED')] [string] $State, [string] $AttemptAtUtc) {
    $status = Join-Path $Root 'status'
    Assert-RowadProtectedDirectory $status
    $lines = [Collections.Generic.List[string]]::new()
    $lines.Add('schemaVersion=1')
    $lines.Add("backupState=$State")
    $lines.Add("lastAttemptAtUtc=$AttemptAtUtc")
    if ($Previous.Contains('lastSuccessfulAtUtc')) {
        $lines.Add("lastSuccessfulAtUtc=$($Previous.lastSuccessfulAtUtc)")
    }
    foreach ($key in @('lastSuccessfulSnapshotId','lastSuccessfulGenerationId',
            'lastSuccessfulCutoffUtc','lastSuccessfulVerificationLevel')) {
        if ($Previous.Contains($key)) { $lines.Add("$key=$($Previous[$key])") }
    }
    $lines.Add("restoreTestState=$($Previous.restoreTestState)")
    if ($Previous.Contains('lastRestoreTestAtUtc')) {
        $lines.Add("lastRestoreTestAtUtc=$($Previous.lastRestoreTestAtUtc)")
    }
    foreach ($key in @('lastRestoreTestDurationSeconds','lastRestoreTestCutoffUtc',
            'lastRestoreTestOperator','nextRestoreTestAtUtc','nextRestoreTestOwner')) {
        if ($Previous.Contains($key)) { $lines.Add("$key=$($Previous[$key])") }
    }
    $path = Join-Path $status 'rowad-backup-status.properties'
    $temporary = Join-Path $status ('rowad-backup-status.' + [guid]::NewGuid().ToString('N') + '.tmp')
    try {
        $bytes = [Text.UTF8Encoding]::new($false).GetBytes(($lines -join "`n") + "`n")
        $stream = [IO.FileStream]::new($temporary, [IO.FileMode]::CreateNew,
            [IO.FileAccess]::Write, [IO.FileShare]::None)
        try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) }
        finally { $stream.Dispose(); [Array]::Clear($bytes, 0, $bytes.Length) }
        [IO.File]::Move($temporary, $path, $true)
    } finally {
        if (Test-Path -LiteralPath $temporary -PathType Leaf) {
            Remove-Item -LiteralPath $temporary -Force
        }
    }
}

function Write-RowadRestoreTestResult([string] $Root, [object] $Previous,
        [ValidateSet('PASSED','FAILED')] [string] $Result, [string] $AtUtc,
        [long] $DurationSeconds = 0, [string] $CutoffUtc = '',
        [string] $Operator = '', [string] $NextOwner = '',
        [string] $NextAtUtc = '') {
    $status = Join-Path $Root 'status'
    Assert-RowadProtectedDirectory $status
    if ($Previous.backupState -ne 'SUCCEEDED' -or
        -not $Previous.Contains('lastSuccessfulSnapshotId')) {
        throw 'A completed published snapshot is required for restore-test status.'
    }
    if ($Result -eq 'PASSED') {
        if ($DurationSeconds -lt 1 -or $DurationSeconds -gt 604800 -or
            $CutoffUtc -ne $Previous.lastSuccessfulCutoffUtc -or
            $Operator -notmatch '^[\p{L}0-9 ._@-]{3,100}$' -or
            $NextOwner -notmatch '^[\p{L}0-9 ._@-]{3,100}$' -or
            [DateTimeOffset]::Parse($CutoffUtc) -gt [DateTimeOffset]::Parse($AtUtc) -or
            [DateTimeOffset]::Parse($NextAtUtc) -le [DateTimeOffset]::Parse($AtUtc) -or
            [DateTimeOffset]::Parse($NextAtUtc) -gt [DateTimeOffset]::Parse($AtUtc).AddDays(35)) {
            throw 'A passing restore drill requires measured time, cutoff and next named monthly owner/date.'
        }
    }
    $lines = [Collections.Generic.List[string]]::new()
    $lines.Add('schemaVersion=1')
    foreach ($key in @('backupState','lastAttemptAtUtc','lastSuccessfulAtUtc',
            'lastSuccessfulSnapshotId','lastSuccessfulGenerationId',
            'lastSuccessfulCutoffUtc','lastSuccessfulVerificationLevel')) {
        if ($Previous.Contains($key)) { $lines.Add("$key=$($Previous[$key])") }
    }
    $lines.Add("restoreTestState=$Result")
    $lines.Add("lastRestoreTestAtUtc=$AtUtc")
    if ($Result -eq 'PASSED') {
        $lines.Add("lastRestoreTestDurationSeconds=$DurationSeconds")
        $lines.Add("lastRestoreTestCutoffUtc=$CutoffUtc")
        $lines.Add("lastRestoreTestOperator=$Operator")
        $lines.Add("nextRestoreTestAtUtc=$NextAtUtc")
        $lines.Add("nextRestoreTestOwner=$NextOwner")
    }
    $path = Join-Path $status 'rowad-backup-status.properties'
    $temporary = Join-Path $status ('rowad-backup-status.' + [guid]::NewGuid().ToString('N') + '.tmp')
    $bytes = [Text.UTF8Encoding]::new($false).GetBytes(($lines -join "`n") + "`n")
    try {
        $stream = [IO.FileStream]::new($temporary, [IO.FileMode]::CreateNew,
            [IO.FileAccess]::Write, [IO.FileShare]::None)
        try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) }
        finally { $stream.Dispose() }
        [IO.File]::Move($temporary, $path, $true)
    } finally {
        [Array]::Clear($bytes, 0, $bytes.Length)
        if (Test-Path -LiteralPath $temporary -PathType Leaf) {
            Remove-Item -LiteralPath $temporary -Force
        }
    }
}

function Write-RowadBackupSuccess([string] $Root, [object] $Previous,
        [string] $AttemptAtUtc, [string] $CompletedAtUtc, [string] $CutoffAtUtc,
        [string] $GenerationId, [string] $SnapshotId, [string] $HealthEvidencePath) {
    if ($SnapshotId -notmatch '^[a-f0-9]{64}$' -or
        $GenerationId -notmatch '^dump-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{8}$') {
        throw 'Successful backup requires an exact snapshot and generation identity.'
    }
    $attempt = [DateTimeOffset]::MinValue
    $completed = [DateTimeOffset]::MinValue
    $cutoff = [DateTimeOffset]::MinValue
    foreach ($pair in @(@($AttemptAtUtc,[ref]$attempt),@($CompletedAtUtc,[ref]$completed),
            @($CutoffAtUtc,[ref]$cutoff))) {
        if (-not [DateTimeOffset]::TryParse([string]$pair[0],
                [Globalization.CultureInfo]::InvariantCulture,
                [Globalization.DateTimeStyles]::AdjustToUniversal, $pair[1])) {
            throw 'Successful backup time is invalid.'
        }
    }
    if ($attempt -gt $completed -or $cutoff -gt $completed -or
        $completed -gt [DateTimeOffset]::UtcNow.AddMinutes(2)) {
        throw 'Successful backup cutoff/completion order is invalid.'
    }
    if (-not $HealthEvidencePath -or
        [IO.Path]::GetFileName($HealthEvidencePath) -ne 'snapshot-health.json' -or
        -not (Test-Path -LiteralPath $HealthEvidencePath -PathType Leaf) -or
        (Get-Item -LiteralPath $HealthEvidencePath).Length -gt 2048) {
        throw 'A bounded full snapshot-restore health record is required before publication.'
    }
    Assert-RowadProtectedFile $HealthEvidencePath
    $health = Get-Content -LiteralPath $HealthEvidencePath -Raw | ConvertFrom-Json -AsHashtable
    if ($health.schemaVersion -ne 2 -or $health.recoveryManifestVersion -ne 2 -or $health.state -ne 'VERIFIED' -or
        $health.snapshotId -ne $SnapshotId -or $health.generationId -ne $GenerationId -or
        $health.verification -ne 'RESTIC_CHECK_FULL_RESTORE_HASHES_AND_INDEPENDENT_DB_FILE_IDENTITIES' -or
        $health['archiveMetadataVerified'] -isnot [bool] -or -not $health['archiveMetadataVerified'] -or
        [long]$health.checkedFileCount -lt 1 -or
        (@($health.referenceTypes | Sort-Object) -join ',') -ne 'complaint_attachment,task_attachment' -or
        $health.referenceCounts.task_attachment -lt 0 -or $health.referenceCounts.complaint_attachment -lt 0 -or
        $health.sourceCutoffUtc -ne $CutoffAtUtc) {
        throw 'Restored snapshot health evidence does not match this backup.'
    }
    $status = Join-Path $Root 'status'
    Assert-RowadProtectedDirectory $status
    $current = Read-RowadBackupStatus -Root $Root
    if ($current.backupState -ne 'RUNNING' -or
        $current.lastAttemptAtUtc -ne $AttemptAtUtc) {
        throw 'Backup attempt status changed before success could be published.'
    }
    $lines = [Collections.Generic.List[string]]::new()
    $lines.Add('schemaVersion=1')
    $lines.Add('backupState=SUCCEEDED')
    $lines.Add("lastAttemptAtUtc=$($attempt.ToString('o'))")
    $lines.Add("lastSuccessfulAtUtc=$($completed.ToString('o'))")
    $lines.Add("lastSuccessfulSnapshotId=$SnapshotId")
    $lines.Add("lastSuccessfulGenerationId=$GenerationId")
    $lines.Add("lastSuccessfulCutoffUtc=$($cutoff.ToString('o'))")
    $lines.Add('lastSuccessfulVerificationLevel=SNAPSHOT_SANITY_CHECKED')
    # A drill for the previous snapshot never qualifies a newly published one.
    $lines.Add('restoreTestState=NOT_PERFORMED')
    $path = Join-Path $status 'rowad-backup-status.properties'
    $temporary = Join-Path $status ('rowad-backup-status.' + [guid]::NewGuid().ToString('N') + '.tmp')
    try {
        $bytes = [Text.UTF8Encoding]::new($false).GetBytes(($lines -join "`n") + "`n")
        $stream = [IO.FileStream]::new($temporary, [IO.FileMode]::CreateNew,
            [IO.FileAccess]::Write, [IO.FileShare]::None)
        try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) }
        finally { $stream.Dispose(); [Array]::Clear($bytes, 0, $bytes.Length) }
        [IO.File]::Move($temporary, $path, $true)
    } finally {
        if (Test-Path -LiteralPath $temporary -PathType Leaf) {
            Remove-Item -LiteralPath $temporary -Force
        }
    }
}

function Invoke-RowadBackupPreflight([string] $ConfigPath, [object] $Run,
        [switch] $DisposableTest) {
    $root = if ($DisposableTest) { Split-Path -Parent (Split-Path -Parent $ConfigPath) } else { 'C:\RowadData' }
    $configFull = Assert-RowadLocalBackupPath $ConfigPath 'Backup run config'
    if (-not $DisposableTest -and $configFull -ne 'C:\RowadData\config\backup-run.json') {
        throw 'Production backup run config must be C:\RowadData\config\backup-run.json.'
    }
    if (-not (Test-Path -LiteralPath $configFull -PathType Leaf)) { throw 'Protected backup run config is missing.' }
    $configParent = Split-Path -Parent $configFull
    Assert-RowadProtectedDirectory $configParent
    $config = Get-Content -LiteralPath $configFull -Raw | ConvertFrom-Json -AsHashtable
    $required = @('expectedWindowsIdentity','repositoryPath','backupStagingPath',
        'backupDbPasswordFile','resticPasswordFile',
        'stagingRequiredBytes','repositoryRequiredBytes','untouchedReserveBytes')
    if ($DisposableTest) { $required += 'disposableProject' }
    $allowed = @($required) + @('releaseBundlePath')
    if (@($config.Keys | Where-Object { $_ -notin $allowed }).Count -gt 0 -or
        @($required | Where-Object { -not $config.ContainsKey($_) -or
            [string]::IsNullOrWhiteSpace([string]$config[$_]) }).Count -gt 0) {
        throw 'Backup run config has missing or unknown fields.'
    }
    if ([string]$config.expectedWindowsIdentity -ne
        [Security.Principal.WindowsIdentity]::GetCurrent().Name) {
        throw 'Backup run requires the approved Windows hosting/backup identity.'
    }
    $repository = Assert-RowadLocalBackupPath ([string]$config.repositoryPath) 'Repository'
    $staging = Assert-RowadLocalBackupPath ([string]$config.backupStagingPath) 'Staging'
    $dbSecret = Assert-RowadLocalBackupPath ([string]$config.backupDbPasswordFile) 'Database secret'
    $resticSecret = Assert-RowadLocalBackupPath ([string]$config.resticPasswordFile) 'Repository secret'
    if ($DisposableTest) {
        $root = Assert-RowadLocalBackupPath $root 'Disposable root'
        foreach ($path in @($repository,$staging,$dbSecret,$resticSecret)) {
            if (-not $path.StartsWith($root + '\', [StringComparison]::OrdinalIgnoreCase)) {
                throw 'Disposable preflight path escaped its marked root.'
            }
        }
    } else {
        $repository = Assert-RowadDesktopBackupRoot -Path $repository -ExpectedWindowsIdentity ([string]$config.expectedWindowsIdentity)
        if ($staging -ne 'C:\RowadData\backup-staging' -or
            $dbSecret -ne 'C:\RowadData\secrets\backup-db-password.txt' -or
            $resticSecret -ne 'C:\RowadData\secrets\backup-repository-password.txt') {
            throw 'Backup run paths violate the approved production layout.'
        }
        $approval = 'C:\RowadData\config\backup-repository-path.txt'
        if (-not (Test-Path -LiteralPath $approval -PathType Leaf) -or
            (Get-Content -LiteralPath $approval -Raw).Trim() -ne $repository) {
            throw 'Approved local repository record is missing or mismatched.'
        }
    }
    foreach ($path in @($repository,$staging)) { Assert-RowadProtectedDirectory $path }
    foreach ($operation in @('restore','prune','retention')) {
        $otherStatus = Join-Path $root "status\$operation-last-run.json"
        if (Test-Path -LiteralPath $otherStatus -PathType Leaf) {
            if ((Get-Item -LiteralPath $otherStatus -Force).Attributes -band
                [IO.FileAttributes]::ReparsePoint) {
                throw 'A recovery/retention status path is unsafe.'
            }
            $other = Get-Content -LiteralPath $otherStatus -Raw | ConvertFrom-Json
            if ($other.state -eq 'RUNNING') {
                throw 'A recovery or retention operation is running or needs crash review.'
            }
        }
    }
    foreach ($path in @($dbSecret,$resticSecret)) {
        if (-not (Test-Path -LiteralPath $path -PathType Leaf) -or
            (Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint -or
            (Get-Item -LiteralPath $path).Length -gt 512) {
            throw 'Required protected backup credential is missing or unsafe.'
        }
        Assert-RowadProtectedDirectory (Split-Path -Parent $path)
        $allowed = @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
            'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators')
        foreach ($entry in (Get-Acl -LiteralPath $path).Access) {
            if ($entry.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow -or
                $entry.IdentityReference.Value -notin $allowed) {
                throw 'Required backup credential has an unsafe ACL.'
            }
        }
        if ((Get-Content -LiteralPath $path -Raw).Trim() -notmatch '^[A-Fa-f0-9]{96}$') {
            throw 'Required backup credential has an invalid generated-secret shape.'
        }
    }
    foreach ($field in @('stagingRequiredBytes','repositoryRequiredBytes','untouchedReserveBytes')) {
        $parsed = [long]0
        if (-not [long]::TryParse([string]$config[$field], [ref]$parsed) -or $parsed -lt 0) {
            throw "Invalid $field capacity budget."
        }
    }
    if ([long]$config.stagingRequiredBytes -lt 21474836480 -or
        [long]$config.repositoryRequiredBytes -lt 88811160064 -or
        [long]$config.untouchedReserveBytes -lt 50000000000) {
        throw 'Backup capacity budgets cannot be below the approved storage envelope.'
    }
    $stagingStorage = Get-RowadPathStorage $staging
    $repositoryStorage = Get-RowadPathStorage $repository
    $reserve = [long]$config.untouchedReserveBytes
    $stagingNeed = [long]$config.stagingRequiredBytes
    $repositoryNeed = [long]$config.repositoryRequiredBytes
    if ($stagingStorage.volumeId -eq $repositoryStorage.volumeId) {
        if ($stagingStorage.freeBytes -lt ($stagingNeed + $repositoryNeed + $reserve)) {
            throw 'Insufficient shared disk space for staging, repository growth and untouched reserve.'
        }
    } elseif ($stagingStorage.freeBytes -lt ($stagingNeed + $reserve) -or
        $repositoryStorage.freeBytes -lt ($repositoryNeed + $reserve)) {
        throw 'Insufficient staging or repository disk space after untouched reserve.'
    }
    Write-Verbose ('Storage failure domain: ' + (Compare-RowadStorageFailureDomain $stagingStorage $repositoryStorage))
    Write-RowadRunState -Run $Run -State RUNNING -Step capacity-checked
    $docker = Get-Command docker -CommandType Application -ErrorAction SilentlyContinue |
        Select-Object -First 1
    if (-not $docker) { throw 'Docker CLI is unavailable.' }
    & $docker.Source info --format '{{.ServerVersion}}' | Out-Null
    Assert-RowadLastExit -Run $Run -Step docker-available -ExitCode $LASTEXITCODE
    $project = if ($DisposableTest) { [string]$config.disposableProject } else { 'rowad' }
    if ($DisposableTest -and $project -notin @('rowad-preflight-test','rowad-shape')) {
        throw 'Unexpected disposable Docker project.'
    }
    foreach ($service in @('db','app')) {
        $found = @(& $docker.Source ps --filter "label=com.docker.compose.project=$project" `
            --filter "label=com.docker.compose.service=$service" --format '{{.ID}}')
        Assert-RowadLastExit -Run $Run -Step ("find-" + $service) -ExitCode $LASTEXITCODE
        if ($found.Count -ne 1 -or $found[0] -notmatch '^[a-f0-9]{12,64}$') {
            throw "Exactly one running $service container is required."
        }
        $container = [string]$found[0]
        $inspect = (& $docker.Source inspect --format '{{index .Config.Labels "com.docker.compose.project"}}|{{index .Config.Labels "com.docker.compose.service"}}|{{.State.Running}}|{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' $container | Out-String).Trim()
        Assert-RowadLastExit -Run $Run -Step ("inspect-" + $service) -ExitCode $LASTEXITCODE
        if ($inspect -ne "$project|$service|true|healthy") {
            throw "Docker $service is not the expected running healthy service."
        }
        if ($service -eq 'db') { $databaseContainer = $container }
        if ($service -eq 'app') { $applicationContainer = $container }
    }
    & $docker.Source exec $databaseContainer pg_isready -h 127.0.0.1 -U postgres -d postgres | Out-Null
    Assert-RowadLastExit -Run $Run -Step database-ready -ExitCode $LASTEXITCODE
    if (-not $DisposableTest) {
        $null = Assert-RowadInstallationIdentity -Mode Running
        $control = Join-Path $PSScriptRoot 'Invoke-LocalMaintenanceControl.ps1'
        $lease = & $control -ContainerId $applicationContainer -Operation Status
        if ($lease.phase -ne 'IDLE' -or $lease.blocked -ne $false) {
            throw 'An application maintenance/recovery lease is already active.'
        }
        Write-RowadRunState -Run $Run -State RUNNING -Step maintenance-idle
    }
    Write-RowadRunState -Run $Run -State RUNNING -Step database-healthy
    return $staging
}
