#Requires -Version 7.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $CandidateBundlePath,
    [Parameter(Mandatory)] [ValidatePattern('^[a-f0-9]{64}$')] [string] $ApprovedManifestSha256,
    [Parameter(Mandatory)] [ValidatePattern('^[a-f0-9]{64}$')] [string] $ExpectedCurrentManifestSha256,
    [switch] $Apply
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Update-Preflight.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')
. (Join-Path $PSScriptRoot 'SameSchema-UpdatePolicy.ps1')
$configPath = 'C:\RowadData\config\setup.config.json'
$markerPath = 'C:\RowadData\config\installation.json'
$activePath = 'C:\RowadData\status\image-update-active.json'
$compose = 'C:\RowadData\config\release\compose.yaml'
$envPath = 'C:\RowadData\config\release\production.env'
$backupPath = 'C:\RowadData\config\backup-run.json'
$policyPath = 'C:\RowadData\config\recovery-policy.json'
$mutex = $null
$taskActions = @{}
$taskEnabled = @{}
$tasksPaused = $false
$switchEntered = $false
$script:rowadUpdateToken = $null
$script:rowadUpdatePrepared = $false

function Docker-Checked([string[]] $Arguments) {
    $result = & docker @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'A Docker update operation failed; inspect protected host evidence.' }
    return $result
}
function Compose-Checked([string[]] $Arguments) {
    Docker-Checked (@('compose','--project-name','rowad','--env-file',$envPath,'-f',$compose) + $Arguments) | Out-Null
}
function App-Id {
    $ids = @(Docker-Checked @('ps','--filter','label=com.docker.compose.project=rowad',
        '--filter','label=com.docker.compose.service=app','--format','{{.ID}}'))
    if ($ids.Count -ne 1 -or $ids[0] -notmatch '^[a-f0-9]{12,64}$') { throw 'Expected one application writer.' }
    return [string]$ids[0]
}
function Control([string] $Operation, [hashtable] $Body = @{}) {
    & (Join-Path $PSScriptRoot 'Invoke-LocalMaintenanceControl.ps1') -ContainerId (App-Id) -Operation $Operation -Body $Body
}
function Set-UpdateTaskActions([string] $Bundle) {
    foreach ($name in $definitions.Keys) {
        $extra = if ($name -eq 'Rowad Weekly Repository Check') { ' -CheckOnly' } else { '' }
        $script = Join-Path $Bundle ('inventory\deployment\scripts\' + $definitions[$name])
        $arguments = '-NoProfile -NonInteractive -File "' + $script + '" -ConfigPath "' + $backupPath + '"' + $extra
        $action = New-ScheduledTaskAction -Execute (Join-Path $PSHOME 'pwsh.exe') -Argument $arguments `
            -WorkingDirectory (Join-Path $Bundle 'inventory\deployment\scripts')
        Set-ScheduledTask -TaskPath '\Rowad\' -TaskName $name -Action $action | Out-Null
    }
}
function Await-App($Manifest) {
    $expected = [string]@($Manifest.images | Where-Object service -eq 'app')[0].imageId
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds(150)
    do {
        $id = App-Id
        $observed = (Docker-Checked @('inspect','--format','{{.Image}}|{{.State.Running}}',$id) | Out-String).Trim()
        if ($observed -cne "$expected|true") { throw 'Running application identity differs from the selected release.' }
        try {
            $state = Control 'Status'
            if ($state.phase -eq 'QUIESCED' -and $script:rowadUpdateToken) {
                Control 'Release' @{token=$script:rowadUpdateToken;confirmedNoBackupReader=$true} | Out-Null
                $script:rowadUpdateToken = $null
                $script:rowadUpdatePrepared = $false
            } elseif ($state.phase -ne 'IDLE') { throw 'Application maintenance state requires review.' }
            $health = (Docker-Checked @('exec',$id,'curl','--fail','--silent','--max-time','5',
                'http://127.0.0.1:9090/actuator/health/readiness') | Out-String).Trim() | ConvertFrom-Json
            if ($health.status -eq 'UP') { return }
        } catch { }
        Start-Sleep -Seconds 2
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    throw 'Application readiness was not proven; keep staff access closed.'
}

try {
    $mutex = Enter-RowadMaintenanceMutex
    if ((Docker-Checked @('context','show') | Out-String).Trim() -cne 'desktop-linux' -or
        $env:DOCKER_HOST -or $env:DOCKER_CONTEXT) { throw 'Use the approved local Docker context without overrides.' }
    foreach ($path in @($configPath,$markerPath,$compose,$envPath,$backupPath,$policyPath)) { Assert-RowadProtectedFile $path }
    if (Test-Path -LiteralPath $activePath) { throw 'An unresolved image update requires operator review.' }
    if (Test-Path -LiteralPath 'C:\RowadData\status\restore-active.json') { throw 'An active restore blocks image updates.' }
    $config = Get-Content -LiteralPath $configPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    $marker = Get-Content -LiteralPath $markerPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    $current = Get-RowadVerifiedUpdateBundle ([string]$config.bundlePath)
    $candidate = Get-RowadVerifiedUpdateBundle $CandidateBundlePath
    if ($current.Hash -cne $ExpectedCurrentManifestSha256 -or $candidate.Hash -cne $ApprovedManifestSha256 -or
        $marker.releaseManifestSha256 -cne $current.Hash -or $config.approvedManifestSha256 -cne $current.Hash -or
        $marker.releaseId -cne $current.Manifest.releaseId -or $config.hostDataRoot -cne 'C:\RowadData') {
        throw 'Installed/candidate identities differ from this approved update.'
    }
    if ([IO.Path]::GetFullPath($PSCommandPath) -cne
        (Join-Path $candidate.Root 'inventory\deployment\scripts\Update-SameSchemaImages.ps1')) {
        throw 'Run the verified candidate-bundled same-schema updater.'
    }
    Assert-RowadSameSchemaPair $current.Manifest $candidate.Manifest
    Assert-RowadProtectedDirectory $candidate.Root
    $policy = Get-Content -LiteralPath $policyPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    if ($policy.schemaVersion -ne 1 -or $policy.restoreTestMode -notin @('Manual','Monthly') -or
        $policy.releaseManifestSha256 -cne $current.Hash -or $policy.expectedWindowsIdentity -cne $identity.Name) {
        throw 'Recovery policy differs from the current approved release/account.'
    }
    $definitions = @{'Rowad Daily Backup'='scheduled-backup.ps1';'Rowad Weekly Repository Check'='retention.ps1';
        'Rowad Backup Disk Measurement'='Measure-BackupDisk.ps1';'Rowad Backup Command Worker'='Process-BackupCommand.ps1'}
    if ($policy.restoreTestMode -eq 'Monthly') { $definitions['Rowad Monthly Restore Drill']='scheduled-restore-drill.ps1' }
    foreach ($name in $definitions.Keys) {
        $task = Get-ScheduledTask -TaskPath '\Rowad\' -TaskName $name -ErrorAction Stop
        $extra = if ($name -eq 'Rowad Weekly Repository Check') { ' -CheckOnly' } else { '' }
        $oldScript = Join-Path $current.Root ('inventory\deployment\scripts\' + $definitions[$name])
        $expectedArguments = '-NoProfile -NonInteractive -File "' + $oldScript + '" -ConfigPath "' + $backupPath + '"' + $extra
        $principalSid = if ($task.Principal.UserId -match '^S-1-') { $task.Principal.UserId } else {
            ([Security.Principal.NTAccount]::new([string]$task.Principal.UserId)).Translate([Security.Principal.SecurityIdentifier]).Value
        }
        if ($task.State -eq 'Running' -or @($task.Actions).Count -ne 1 -or
            $task.Actions[0].Arguments -cne $expectedArguments -or
            $task.Actions[0].Execute -cne (Join-Path $PSHOME 'pwsh.exe') -or
            $task.Actions[0].WorkingDirectory -cne (Join-Path $current.Root 'inventory\deployment\scripts') -or
            $principalSid -cne $identity.User.Value -or $task.Principal.LogonType -ne 'Interactive' -or
            $task.Principal.RunLevel -ne 'Limited') { throw 'An operational task is running or differs from the installed release/account.' }
        $taskActions[$name] = @($task.Actions); $taskEnabled[$name] = $task.State -ne 'Disabled'
    }
    if ((Get-FileHash -LiteralPath $compose).Hash -cne
        (Get-FileHash -LiteralPath (Join-Path $candidate.Root 'inventory\deployment\compose.yaml')).Hash) {
        throw 'Installed Compose differs from the same-schema candidate.'
    }
    foreach ($image in $candidate.Manifest.images) {
        $identity = (Docker-Checked @('image','inspect','--format','{{.Id}}|{{.Os}}/{{.Architecture}}',
            [string]$image.pinnedReference) | Out-String).Trim()
        if ($identity -cne "$($image.imageId)|linux/amd64") { throw 'Candidate offline images are missing or mismatched.' }
    }
    foreach ($service in @('app','web','db')) {
        $expected = [string]@($current.Manifest.images | Where-Object service -eq $service)[0].imageId
        $identity = (Docker-Checked @('inspect','--format','{{.Image}}|{{.State.Health.Status}}',"rowad-$service-1") | Out-String).Trim()
        if ($identity -cne "$expected|healthy") { throw 'Current running deployment is not the recorded healthy release.' }
    }
    $schema = (Docker-Checked @('exec','rowad-db-1','psql','-X','-U','postgres','-d','rowad','-Atqc',
        'SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1') | Out-String).Trim()
    if ($schema -cne [string]$marker.schemaVersion) { throw 'Live schema differs from the installed marker.' }
    $state = Control 'Status'
    if ($state.phase -ne 'IDLE' -or $state.blocked) { throw 'Existing maintenance must finish before this update.' }
    $status = Read-RowadBackupStatus 'C:\RowadData'
    $age = if ($status.lastSuccessfulAtUtc) { ([DateTimeOffset]::UtcNow - [DateTimeOffset]::Parse($status.lastSuccessfulAtUtc)).TotalHours } else { -1 }
    if ($status.backupState -ne 'SUCCEEDED' -or $status.lastSuccessfulVerificationLevel -ne 'SNAPSHOT_SANITY_CHECKED' -or $age -lt 0 -or $age -gt 2) {
        throw 'A verified successful snapshot within the last two hours is required.'
    }
    if (-not $Apply) { Write-Output 'SAME_SCHEMA_PREFLIGHT_PASSED'; return }
    $run = Join-Path 'C:\RowadData\runs' ('image-update-' + [guid]::NewGuid().ToString('N'))
    New-RowadProtectedDirectory $run
    $protectedFiles = @($configPath,$markerPath,$envPath,$backupPath,$policyPath,'C:\RowadData\config\release\manifest.json')
    foreach ($path in $protectedFiles) { Copy-Item -LiteralPath $path -Destination (Join-Path $run ([IO.Path]::GetFileName($path))) }
    Write-RowadAtomicJson $activePath @{state='PREPARING';runDirectory=$run;pid=$PID;
        processStartTicks=(Get-Process -Id $PID).StartTime.ToUniversalTime().Ticks;
        currentManifestSha256=$current.Hash;candidateManifestSha256=$candidate.Hash;
        snapshotId=$status.lastSuccessfulSnapshotId;startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')}
    $tasksPaused = $true
    foreach ($name in $definitions.Keys) {
        Export-ScheduledTask -TaskPath '\Rowad\' -TaskName $name | Set-Content -LiteralPath (Join-Path $run ($name + '.xml'))
        Disable-ScheduledTask -TaskPath '\Rowad\' -TaskName $name | Out-Null
        if ((Get-ScheduledTask -TaskPath '\Rowad\' -TaskName $name).State -eq 'Running') {
            throw 'An operational task started before it could be paused; review the active update record.'
        }
    }
    $close = {
        Compose-Checked @('stop','--timeout','30','web')
        if (-not $script:rowadUpdatePrepared) {
            if (-not $script:rowadUpdateToken) {
                $lease = Control 'Prepare' @{ownerId=('image-update-' + [IO.Path]::GetFileName($run))}
                $script:rowadUpdateToken = [string]$lease.token
            }
            if ($script:rowadUpdateToken -notmatch '^[a-fA-F0-9-]{36}$') { throw 'Invalid maintenance lease response.' }
            $state = Control 'Status'
            if ($state.phase -eq 'PREPARING') { Control 'Quiesce' @{token=$script:rowadUpdateToken} | Out-Null }
            elseif ($state.phase -ne 'QUIESCED') { throw 'Existing update lease is not ready for an image switch.' }
            Control 'Heartbeat' @{token=$script:rowadUpdateToken} | Out-Null
            $script:rowadUpdatePrepared = $true
        }
    }
    $install = {
        Compose-Checked @('stop','--timeout','45','app')
        $text = [IO.File]::ReadAllText($envPath)
        foreach ($service in @('app','web')) {
            $image = @($candidate.Manifest.images | Where-Object service -eq $service)[0]
            $name = 'ROWAD_' + $service.ToUpperInvariant() + '_DIGEST'
            if ([regex]::Matches($text,"(?m)^$name=[a-f0-9]{64}\r?$").Count -ne 1) { throw 'Installed image environment is ambiguous.' }
            $text = [regex]::Replace($text,"(?m)^$name=[a-f0-9]{64}\r?$",$name + '=' + $image.imageId.Substring(7))
        }
        [IO.File]::WriteAllText($envPath,$text,[Text.UTF8Encoding]::new($false))
        $config.bundlePath = $candidate.Root; $config.approvedManifestSha256 = $candidate.Hash
        Write-RowadAtomicJson $configPath $config
        $marker.releaseId = $candidate.Manifest.releaseId; $marker.releaseManifestSha256 = $candidate.Hash
        Write-RowadAtomicJson $markerPath $marker
        $backup = Get-Content -LiteralPath $backupPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
        $backup.releaseBundlePath = $candidate.Root; Write-RowadAtomicJson $backupPath $backup
        $policy.releaseManifestSha256 = $candidate.Hash; $policy.restoreTestProven = $false
        $policy.recordedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        Write-RowadAtomicJson $policyPath $policy
        Set-UpdateTaskActions $candidate.Root
        Copy-Item -LiteralPath (Join-Path $candidate.Root 'manifest.json') -Destination 'C:\RowadData\config\release\manifest.json' -Force
        Compose-Checked @('up','--detach','--no-deps','--pull','never','app')
    }
    $verify = { Await-App $candidate.Manifest }
    $rollback = {
        Compose-Checked @('stop','--timeout','45','app')
        foreach ($path in $protectedFiles) { Copy-Item -LiteralPath (Join-Path $run ([IO.Path]::GetFileName($path))) -Destination $path -Force }
        foreach ($name in $taskActions.Keys) { Set-ScheduledTask -TaskPath '\Rowad\' -TaskName $name -Action $taskActions[$name] | Out-Null }
        Compose-Checked @('up','--detach','--no-deps','--pull','never','app')
    }
    $verifyRollback = { Await-App $current.Manifest }
    $open = {
        Compose-Checked @('up','--detach','--no-deps','--pull','never','web')
        $deadline = [DateTimeOffset]::UtcNow.AddSeconds(45)
        do {
            try {
                $response = Invoke-WebRequest -Uri 'https://192.168.1.3/' -NoProxy -TimeoutSec 5
                $csrf = Invoke-RestMethod -Uri 'https://192.168.1.3/api/v1/auth/csrf' -NoProxy -TimeoutSec 5
                if ($response.StatusCode -eq 200 -and $csrf.headerName -eq 'X-CSRF-TOKEN' -and $csrf.token) { return }
            } catch { }
            Start-Sleep -Seconds 2
        } while ([DateTimeOffset]::UtcNow -lt $deadline)
        throw 'Normal LAN TLS verification failed.'
    }
    $record = { param($phase)
        Write-RowadAtomicJson (Join-Path $run 'result.json') @{state=$phase;currentManifestSha256=$current.Hash;
            candidateManifestSha256=$candidate.Hash;snapshotId=$status.lastSuccessfulSnapshotId;
            schemaUnchanged=$true;atUtc=[DateTimeOffset]::UtcNow.ToString('o')}
        if ($phase -in @('SUCCEEDED','ROLLED_BACK')) {
            foreach ($name in $taskEnabled.Keys) {
                if ($taskEnabled[$name]) { Enable-ScheduledTask -TaskPath '\Rowad\' -TaskName $name | Out-Null }
            }
            Remove-Item -LiteralPath $activePath -Force
        }
    }
    $switchEntered = $true
    Invoke-RowadSameSchemaSwitch -Close $close -Install $install -Verify $verify -Rollback $rollback `
        -VerifyRollback $verifyRollback -Open $open -Record $record
    Write-Output ('SAME_SCHEMA_UPDATE_SUCCEEDED: ' + $run)
} finally {
    if ($tasksPaused -and -not $switchEntered) {
        # No service or protected release configuration has been changed yet.
        foreach ($name in $taskEnabled.Keys) {
            if ($taskEnabled[$name]) { Enable-ScheduledTask -TaskPath '\Rowad\' -TaskName $name | Out-Null }
        }
        Write-RowadAtomicJson (Join-Path $run 'result.json') @{state='ABORTED_BEFORE_SWITCH';schemaUnchanged=$true;
            atUtc=[DateTimeOffset]::UtcNow.ToString('o')}
        if (Test-Path -LiteralPath $activePath) { Remove-Item -LiteralPath $activePath -Force }
    }
    Exit-RowadMaintenanceMutex $mutex
}
