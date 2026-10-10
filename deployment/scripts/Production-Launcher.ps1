# Functions only: dot-sourcing this file never starts a process or changes data.
Set-StrictMode -Version Latest

function Stop-RowadProduction([string] $Message) {
    throw "ROWAD_PRODUCTION: $Message"
}

function Invoke-RowadProductionProcess {
    param([string] $FilePath, [string[]] $Arguments, [int] $TimeoutSeconds = 30)
    $info = [Diagnostics.ProcessStartInfo]::new()
    $info.FileName = $FilePath
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    foreach ($argument in $Arguments) { [void]$info.ArgumentList.Add($argument) }
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $info
    $elapsed = [Diagnostics.Stopwatch]::StartNew()
    try {
        if (-not $process.Start()) { throw 'Process did not start.' }
        # Drain both pipes concurrently so a verbose child cannot deadlock.
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit($TimeoutSeconds * 1000)) {
            try { $process.Kill($true) } catch { }
            if (-not $process.WaitForExit(5000)) { throw 'Timed-out child could not be stopped.' }
            return @{ ExitCode = -1; TimedOut = $true; Output = ''; ErrorOutput = '' }
        }
        $remaining = [Math]::Max(0, ($TimeoutSeconds * 1000) - [int]$elapsed.ElapsedMilliseconds)
        if (-not [Threading.Tasks.Task]::WaitAll([Threading.Tasks.Task[]]@($stdout, $stderr), $remaining)) {
            return @{ ExitCode = -1; TimedOut = $true; Output = ''; ErrorOutput = '' }
        }
        return @{ ExitCode = $process.ExitCode; TimedOut = $false
            Output = $stdout.GetAwaiter().GetResult(); ErrorOutput = $stderr.GetAwaiter().GetResult() }
    } finally { $process.Dispose() }
}

function Assert-RowadProductionLocalPath([string] $Path, [string] $Label) {
    if (-not [IO.Path]::IsPathFullyQualified($Path) -or $Path -notmatch '^[A-Za-z]:\\' -or
        $Path -match '(?i)(onedrive|dropbox|google drive|icloud)' -or $Path -match '[\r\n]') {
        Stop-RowadProduction "$Label must be an absolute local Windows path outside cloud synchronization."
    }
    $full = [IO.Path]::GetFullPath($Path).TrimEnd('\')
    $cursor = $full
    while ($cursor) {
        if ((Test-Path -LiteralPath $cursor) -and
            ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            Stop-RowadProduction "$Label contains a filesystem link. Use the installed protected location."
        }
        $parent = Split-Path -Parent $cursor
        if (-not $parent -or $parent -eq $cursor) { break }
        $cursor = $parent
    }
    return $full
}

function Assert-RowadProductionProtectedFile([string] $Path, [string] $Label) {
    [void](Assert-RowadProductionLocalPath $Path $Label)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        Stop-RowadProduction "$Label is missing: $Path. Complete the guarded production installation first."
    }
    $allowed = @([Security.Principal.WindowsIdentity]::GetCurrent().User.Value,
        'S-1-5-18', 'S-1-5-32-544')
    foreach ($target in @($Path, (Split-Path -Parent $Path))) {
        foreach ($rule in (Get-Acl -LiteralPath $target).Access) {
            $sid = $rule.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value
            if ($rule.AccessControlType -ne 'Allow' -or $sid -notin $allowed) {
                Stop-RowadProduction "$Label has unexpected Windows access permissions. Ask the hosting operator to correct them."
            }
        }
    }
}

function Get-RowadProductionArtifactPath([string] $Bundle, [string] $Relative) {
    if (-not $Relative -or $Relative.StartsWith('/') -or $Relative.Contains('\') -or
        $Relative -match '[:\x00-\x1f]' -or $Relative -match '(^|/)(\.|\.\.)(/|$)') {
        Stop-RowadProduction 'The approved release contains an invalid artifact path.'
    }
    $candidate = Assert-RowadProductionLocalPath (Join-Path $Bundle $Relative) 'Release artifact'
    if (-not $candidate.StartsWith($Bundle.TrimEnd('\') + '\', [StringComparison]::OrdinalIgnoreCase)) {
        Stop-RowadProduction 'A release artifact escapes its installed directory.'
    }
    return $candidate
}

function Get-RowadProductionInstallation([string] $ConfigPath) {
    if (Test-Path -LiteralPath 'C:\RowadData\status\image-update-active.json') {
        Stop-RowadProduction 'An unresolved image update requires protected host operator review before startup.'
    }
    $configFile = Assert-RowadProductionLocalPath $ConfigPath 'Production configuration'
    Assert-RowadProductionProtectedFile $configFile 'Production configuration'
    $config = Get-Content -LiteralPath $configFile -Raw | ConvertFrom-Json -AsHashtable
    if ($config.hostDataRoot -ne 'C:\RowadData' -or $config.reservedIp -ne '192.168.1.3' -or
        [int]$config.httpsPort -ne 443 -or $config.approvedManifestSha256 -notmatch '^[a-fA-F0-9]{64}$') {
        Stop-RowadProduction 'Production configuration does not match the installed host, IP, HTTPS port or approved release hash.'
    }
    $bundle = Assert-RowadProductionLocalPath ([string]$config.bundlePath) 'Release bundle'
    $manifestFile = Join-Path $bundle 'manifest.json'
    Assert-RowadProductionProtectedFile $manifestFile 'Release manifest'
    $hash = (Get-FileHash -LiteralPath $manifestFile -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($hash -ne ([string]$config.approvedManifestSha256).ToLowerInvariant()) {
        Stop-RowadProduction 'Release manifest checksum differs from the independently approved configuration.'
    }
    $manifest = Get-Content -LiteralPath $manifestFile -Raw | ConvertFrom-Json -AsHashtable
    if ($manifest.manifestVersion -ne 2 -or $manifest.status -ne 'FINAL_PENDING_APPROVAL' -or
        $manifest.targetPlatform -ne 'linux/amd64' -or @($manifest.missingFinal).Count -ne 0 -or
        $manifest.businessDataIncluded -ne $false -or $manifest.productionSecretsIncluded -ne $false) {
        Stop-RowadProduction 'The installed bundle is incomplete or is not a final-format production release.'
    }
    $markerFile = 'C:\RowadData\config\installation.json'
    Assert-RowadProductionProtectedFile $markerFile 'Production installation record'
    $marker = Get-Content -LiteralPath $markerFile -Raw | ConvertFrom-Json -AsHashtable
    if ($marker.releaseManifestSha256 -ne $hash -or $marker.releaseId -ne $manifest.releaseId -or
        $marker.hostDataRoot -ne $config.hostDataRoot -or $marker.reservedIp -ne $config.reservedIp) {
        Stop-RowadProduction 'The installed data and release identities disagree. Ask the host operator to review the installation.'
    }
    $artifacts = @{}
    foreach ($item in $manifest.artifacts) {
        $relative = [string]$item.path
        $candidate = Get-RowadProductionArtifactPath $bundle $relative
        if ($artifacts.ContainsKey($relative) -or $item.sha256 -notmatch '^[a-f0-9]{64}$' -or
            -not (Test-Path -LiteralPath $candidate -PathType Leaf) -or
            (Get-Item -LiteralPath $candidate).Length -ne [long]$item.bytes -or
            (Get-FileHash -LiteralPath $candidate -Algorithm SHA256).Hash.ToLowerInvariant() -ne $item.sha256) {
            Stop-RowadProduction 'An installed release artifact is missing, duplicated, or has changed. Restore the verified release bundle.'
        }
        $artifacts[$relative] = $candidate
    }
    foreach ($required in @($manifest.requiredInventory) + @(
        'inventory/deployment/scripts/start.ps1', 'inventory/deployment/scripts/common.ps1',
        'inventory/deployment/scripts/Invoke-LocalMaintenanceControl.ps1', 'inventory/deployment/compose.yaml')) {
        if (-not $artifacts.ContainsKey([string]$required)) {
            Stop-RowadProduction 'The release is missing a required production startup artifact.'
        }
    }
    $images = @($manifest.images)
    if ($images.Count -ne 4 -or @($images.service | Sort-Object -Unique).Count -ne 4) {
        Stop-RowadProduction 'Production requires four distinct release images: db, app, web and maintenance.'
    }
    foreach ($image in $images) {
        if ($image.service -notin @('db','app','web','maintenance') -or $image.platform -ne 'linux/amd64' -or
            $image.imageId -notmatch '^sha256:[a-f0-9]{64}$' -or
            $image.pinnedReference -notmatch '^[a-z0-9./:-]+@sha256:[a-f0-9]{64}$' -or
            $image.archive -ne "images/$($image.service).tar" -or
            -not $artifacts.ContainsKey([string]$image.archive) -or
            $image.archiveSha256 -ne $manifest.artifacts.Where({ $_.path -eq $image.archive })[0].sha256 -or
            [long]$image.archiveBytes -ne (Get-Item -LiteralPath $artifacts[$image.archive]).Length) {
            Stop-RowadProduction 'A production image record does not match the verified offline archive.'
        }
    }
    if ($manifest.ContainsKey('offlineImages')) {
        foreach ($helper in @('Packaging-Contract.ps1','Offline-Images.ps1')) {
            . (Join-Path $PSScriptRoot $helper)
        }
        Assert-RowadOfflineProof $manifest $bundle (Join-Path $bundle 'inventory/deployment/compose.yaml')
    }
    foreach ($file in @('C:\RowadData\config\release\compose.yaml', 'C:\RowadData\config\release\production.env')) {
        [void](Assert-RowadProductionLocalPath $file 'Installed configuration')
        Assert-RowadProductionProtectedFile $file 'Installed configuration'
    }
    if ((Get-FileHash 'C:\RowadData\config\release\compose.yaml').Hash -ne
        (Get-FileHash -LiteralPath $artifacts['inventory/deployment/compose.yaml']).Hash) {
        Stop-RowadProduction 'Installed Compose differs from the verified release.'
    }
    if (Test-Path -LiteralPath 'C:\RowadData\status\restore-active.json') {
        Stop-RowadProduction 'Recovery is active. The host operator must finish or cancel recovery before startup.'
    }
    return @{ ConfigPath = $configFile; Bundle = $bundle; Manifest = $manifest
        Artifacts = $artifacts; Url = 'https://192.168.1.3/' }
}

function Find-RowadProductionDocker {
    $command = Get-Command docker.exe -CommandType Application -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    $candidate = Join-Path $env:ProgramFiles 'Docker\Docker\resources\bin\docker.exe'
    if (Test-Path -LiteralPath $candidate -PathType Leaf) { return $candidate }
    Stop-RowadProduction 'Docker Desktop is not installed or its CLI is missing. Install the approved Docker Desktop release first.'
}

function Wait-RowadProductionEngine([string] $Docker, [int] $TimeoutSeconds, [switch] $CheckOnly) {
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($TimeoutSeconds)
    $started = $false
    do {
        $remaining = [int][Math]::Ceiling(($deadline - [DateTimeOffset]::UtcNow).TotalSeconds)
        if ($remaining -le 0) { break }
        $result = Invoke-RowadProductionProcess $Docker @('info','--format','{{.OSType}}/{{.Architecture}}') ([Math]::Min(10,$remaining))
        if ($result.ExitCode -eq 0) {
            if ($result.Output.Trim() -notin @('linux/x86_64','linux/amd64')) {
                Stop-RowadProduction 'Docker is using the wrong engine. Select Linux containers (amd64) in Docker Desktop and retry.'
            }
            return
        }
        if ($CheckOnly) { Stop-RowadProduction 'Docker engine is unavailable. Check-only mode did not start Docker Desktop.' }
        if (-not $started) {
            $desktop = Join-Path $env:ProgramFiles 'Docker\Docker\Docker Desktop.exe'
            if (-not (Test-Path -LiteralPath $desktop -PathType Leaf)) {
                Stop-RowadProduction 'Docker engine is unavailable and Docker Desktop could not be found.'
            }
            Write-Host 'Starting Docker Desktop and waiting for its Linux engine...'
            Start-Process -FilePath $desktop -WindowStyle Hidden | Out-Null
            $started = $true
        }
        Start-Sleep -Seconds 3
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    Stop-RowadProduction 'Docker Desktop did not become ready before the timeout. Check Docker/WSL diagnostics and retry; existing data was preserved.'
}

function Assert-RowadProductionImages([string] $Docker, [hashtable] $Installation, [switch] $CheckOnly) {
    foreach ($image in $Installation.Manifest.images) {
        $arguments = @('image','inspect',[string]$image.pinnedReference,'--format','{{.Id}}|{{.Os}}/{{.Architecture}}')
        $result = Invoke-RowadProductionProcess $Docker $arguments 20
        if ($result.ExitCode -ne 0) {
            if ($CheckOnly) { Stop-RowadProduction "Local $($image.service) image is missing; normal startup can load its verified offline archive." }
            Write-Host "Loading the verified local $($image.service) image..."
            $loaded = Invoke-RowadProductionProcess $Docker @('image','load','--input',
                [string]$Installation.Artifacts[$image.archive]) 300
            if ($loaded.ExitCode -ne 0) { Stop-RowadProduction "Loading the offline $($image.service) image failed or timed out." }
            $result = Invoke-RowadProductionProcess $Docker $arguments 20
        }
        if ($result.ExitCode -ne 0 -or $result.Output.Trim() -ne "$($image.imageId)|linux/amd64") {
            Stop-RowadProduction "The local $($image.service) image does not resolve to its approved identity. Ask the release operator to repair the offline image references."
        }
    }
}

function Get-RowadProductionBackupIssues([hashtable] $Installation, [switch] $CheckOnly) {
    $issues = [Collections.Generic.List[string]]::new()
    try {
    $definitions = @{
        'Rowad Daily Backup' = 'scheduled-backup.ps1'
        'Rowad Weekly Repository Check' = 'retention.ps1'
        'Rowad Monthly Restore Drill' = 'scheduled-restore-drill.ps1'
        'Rowad Backup Disk Measurement' = 'Measure-BackupDisk.ps1'
        'Rowad Backup Command Worker' = 'Process-BackupCommand.ps1'
    }
    if (-not (Get-Command Get-ScheduledTask -ErrorAction SilentlyContinue)) {
        $issues.Add('Windows ScheduledTasks is unavailable; the backup schedule could not be checked.')
        return $issues.ToArray()
    }
    $backupConfig = 'C:\RowadData\config\backup-run.json'
    if (-not (Test-Path -LiteralPath $backupConfig -PathType Leaf)) {
        $issues.Add('Protected backup-run.json is missing; configure backups with the installed operator scripts.')
        return $issues.ToArray()
    }
    Assert-RowadProductionProtectedFile $backupConfig 'Backup configuration'
    $settings = Get-Content -LiteralPath $backupConfig -Raw | ConvertFrom-Json -AsHashtable
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    if ($settings.expectedWindowsIdentity -ne $identity.Name -or $settings.releaseBundlePath -ne $Installation.Bundle) {
        $issues.Add('Backup configuration uses a different host account or release. The operator must reconcile it.')
        return $issues.ToArray()
    }
    $recoveryPolicy = 'C:\RowadData\config\recovery-policy.json'
    if (Test-Path -LiteralPath $recoveryPolicy -PathType Leaf) {
        Assert-RowadProductionProtectedFile $recoveryPolicy 'Recovery policy'
        $policy = Get-Content -LiteralPath $recoveryPolicy -Raw | ConvertFrom-Json -AsHashtable
        $releaseHash = (Get-FileHash -LiteralPath (Join-Path $Installation.Bundle 'manifest.json') -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($policy.schemaVersion -ne 1 -or $policy.expectedWindowsIdentity -ne $identity.Name -or
            $policy.releaseManifestSha256 -ne $releaseHash -or $policy.restoreTestMode -notin @('Manual','Monthly')) {
            $issues.Add('Recovery policy does not match the verified release/account.'); return $issues.ToArray()
        }
        if ($policy.restoreTestMode -eq 'Manual') { $definitions.Remove('Rowad Monthly Restore Drill') }
    }
    $monitorTargets = @{}
    foreach ($name in $definitions.Keys) {
        try { $task = Get-ScheduledTask -TaskPath '\Rowad\' -TaskName $name -ErrorAction Stop }
        catch { $issues.Add("Scheduled task is missing or inaccessible: $name."); continue }
        if ($task.State -eq 'Disabled') { $issues.Add("Scheduled task is disabled: $name."); continue }
        $relative = 'inventory/deployment/scripts/' + $definitions[$name]
        $scriptFile = Join-Path $Installation.Bundle $relative
        $actions = @($task.Actions)
        $extra = if ($name -eq 'Rowad Weekly Repository Check') { ' -CheckOnly' } else { '' }
        $expectedArguments = '-NoProfile -NonInteractive -File "' + $scriptFile.Replace('/', '\') +
            '" -ConfigPath "' + $backupConfig + '"' + $extra
        try {
            if ($task.Principal.UserId -match '^S-1-') { $principalSid = $task.Principal.UserId }
            else {
                $principalSid = ([Security.Principal.NTAccount]::new([string]$task.Principal.UserId)).Translate(
                    [Security.Principal.SecurityIdentifier]).Value
            }
        } catch { $principalSid = '' }
        if (-not $Installation.Artifacts.ContainsKey($relative) -or $actions.Count -ne 1 -or
            $actions[0].Execute -ne (Join-Path $PSHOME 'pwsh.exe') -or
            $actions[0].Arguments -ne $expectedArguments -or $principalSid -ne $identity.User.Value -or
            $actions[0].WorkingDirectory -ne (Join-Path $Installation.Bundle 'inventory\deployment\scripts') -or
            $task.Principal.LogonType -ne 'Interactive' -or $task.Principal.RunLevel -ne 'Limited' -or
            @($task.Triggers).Count -eq 0) {
            $issues.Add("Scheduled task does not match this verified release/account: $name."); continue
        }
        # Only kick the already registered, verified monitoring workers. Daily
        # backup/retention/recovery tasks keep their operator-approved schedules.
        if ($name -in @('Rowad Backup Disk Measurement','Rowad Backup Command Worker')) {
            $minimumTime = [DateTimeOffset]::UtcNow.AddMinutes(-2)
            if ($CheckOnly -and $name -eq 'Rowad Backup Disk Measurement') {
                $minimumTime = [DateTimeOffset]::UtcNow.AddMinutes(-30)
            }
            if (-not $CheckOnly -and $task.State -ne 'Running') {
                $minimumTime = [DateTimeOffset]::UtcNow.AddSeconds(-2)
                try { Start-ScheduledTask -InputObject $task -ErrorAction Stop }
                catch { $issues.Add("Could not start monitoring task: $name."); continue }
            }
            $monitorTargets[$name] = $minimumTime
        }
    }
    # Scheduling a worker is not proof it ran. Wait for its protected status
    # record, with one shared deadline rather than an unbounded wait per task.
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds(30)
    do {
        foreach ($name in @($monitorTargets.Keys)) {
            $isDisk = $name -eq 'Rowad Backup Disk Measurement'
            $statusFile = if ($isDisk) { 'C:\RowadData\status\rowad-backup-disk.properties' }
                else { 'C:\RowadData\status\rowad-backup-worker.properties' }
            try {
                $task = Get-ScheduledTask -TaskPath '\Rowad\' -TaskName $name -ErrorAction Stop
                $taskInfo = Get-ScheduledTaskInfo -InputObject $task -ErrorAction Stop
                if ($task.State -ne 'Running' -and $taskInfo.LastRunTime -ge $monitorTargets[$name].LocalDateTime -and
                    $taskInfo.LastTaskResult -ne 0) {
                    $issues.Add("Monitoring task reported a failure; inspect its task history: $name.")
                    $monitorTargets.Remove($name)
                    continue
                }
                Assert-RowadProductionProtectedFile $statusFile 'Backup worker status'
                $record = Get-Content -LiteralPath $statusFile -Raw | ConvertFrom-StringData
                $timeKey = if ($isDisk) { 'measuredAtUtc' } else { 'checkedAtUtc' }
                $checkedAt = [DateTimeOffset]::Parse($record[$timeKey], [Globalization.CultureInfo]::InvariantCulture)
                if ($record.schemaVersion -eq '1' -and $checkedAt -ge $monitorTargets[$name] -and
                    $checkedAt -le [DateTimeOffset]::UtcNow.AddMinutes(1)) {
                    $monitorTargets.Remove($name)
                }
            } catch { } # Missing, malformed or stale records remain pending.
        }
        if ($CheckOnly -or -not $monitorTargets.Count -or [DateTimeOffset]::UtcNow -ge $deadline) { break }
        Start-Sleep -Seconds 1
    } while ($true)
    foreach ($name in $monitorTargets.Keys) { $issues.Add("No fresh verified status from monitoring task: $name.") }
    } catch {
        $issues.Add('Backup configuration or scheduled-task verification failed. Ask the backup operator to inspect the protected configuration and task history.')
    }
    return $issues.ToArray()
}

function Start-RowadProduction {
    param([string] $ConfigPath, [int] $DockerTimeoutSeconds = 180,
        [int] $StartupTimeoutSeconds = 900, [switch] $NoBrowser, [switch] $CheckOnly)
    if (-not $IsWindows -or -not [Environment]::Is64BitOperatingSystem -or
        -not [Environment]::Is64BitProcess) {
        Stop-RowadProduction 'Production startup requires Windows x64 and 64-bit PowerShell 7.'
    }
    $mutex = [Threading.Mutex]::new($false, 'Global\RowadProductionLauncher')
    $owned = $false
    $originalPath = $env:Path
    try {
        try { $owned = $mutex.WaitOne(0) }
        catch [Threading.AbandonedMutexException] { $owned = $true }
        if (-not $owned) { Stop-RowadProduction 'Another production launcher is already running. Wait for it to finish.' }
        Write-Host 'Verifying protected production configuration and the complete offline release...'
        $installation = Get-RowadProductionInstallation $ConfigPath
        $docker = Find-RowadProductionDocker
        # Child scripts use docker by name; include the resolved installation
        # only in this process and its children, never in the machine PATH.
        $env:Path = (Split-Path -Parent $docker) + ';' + $env:Path
        Wait-RowadProductionEngine $docker $DockerTimeoutSeconds -CheckOnly:$CheckOnly
        $compose = Invoke-RowadProductionProcess $docker @('compose','version','--short') 15
        if ($compose.ExitCode -ne 0) { Stop-RowadProduction 'Docker Compose is unavailable. Repair the approved Docker Desktop installation.' }
        $volume = Invoke-RowadProductionProcess $docker @('volume','inspect','rowad_pgdata','--format','{{.Name}}') 15
        if ($volume.ExitCode -ne 0 -or $volume.Output.Trim() -ne 'rowad_pgdata') {
            Stop-RowadProduction 'The production database volume rowad_pgdata is missing. Use the recovery procedure; normal startup will not initialize an empty database.'
        }
        Assert-RowadProductionImages $docker $installation -CheckOnly:$CheckOnly
        if ($CheckOnly) {
            $issues = @(Get-RowadProductionBackupIssues $installation -CheckOnly)
            foreach ($issue in $issues) { Write-Warning $issue }
            Write-Host 'Static installation, Docker, volume and image checks passed. No services started; runtime health and HTTPS are not qualified by this check.'
            if ($issues.Count) { return 2 }; return 0
        }
        Write-Host 'Starting PostgreSQL, the production backend and HTTPS frontend; waiting for business readiness...'
        $start = $installation.Artifacts['inventory/deployment/scripts/start.ps1']
        $started = Invoke-RowadProductionProcess (Join-Path $PSHOME 'pwsh.exe') @(
            '-NoLogo','-NoProfile','-NonInteractive','-File',$start,'-ConfigPath',$installation.ConfigPath) $StartupTimeoutSeconds
        if ($started.ExitCode -ne 0) {
            # Native output stays private; it may contain protected host details.
            Stop-RowadProduction 'The guarded production startup failed or timed out. Inspect the installed start.ps1 diagnostics and protected service logs. No automatic reset or recovery was attempted.'
        }
        $composeArguments = @('compose','--env-file','C:\RowadData\config\release\production.env',
            '-f','C:\RowadData\config\release\compose.yaml')
        $profile = Invoke-RowadProductionProcess $docker ($composeArguments + @('exec','-T','app','printenv','SPRING_PROFILES_ACTIVE')) 15
        if ($profile.ExitCode -ne 0 -or $profile.Output.Trim() -ne 'prod') {
            Stop-RowadProduction 'The running backend did not confirm the prod profile. Do not use the application until the installed configuration is corrected.'
        }
        Write-Host 'Checking trusted HTTPS and the proxied backend...'
        try {
            $page = Invoke-WebRequest -Uri $installation.Url -NoProxy -TimeoutSec 15
            $csrf = Invoke-RestMethod -Uri ($installation.Url + 'api/v1/auth/csrf') -NoProxy -TimeoutSec 15
            if ($page.StatusCode -ne 200 -or $csrf.headerName -ne 'X-CSRF-TOKEN' -or -not $csrf.token) { throw 'Not ready.' }
        } catch {
            Stop-RowadProduction 'HTTPS/frontend/API verification failed. Check LAN IP, certificate trust and the app proxy; install the approved public CA through the operator procedure if needed.'
        }
        $issues = @(Get-RowadProductionBackupIssues $installation)
        foreach ($issue in $issues) { Write-Warning $issue }
        Write-Host "Application ready: $($installation.Url) (prod; database, migrations, business readiness, HTTPS and API checked)."
        if (-not $NoBrowser) {
            try { Start-Process -FilePath $installation.Url | Out-Null }
            catch { Write-Warning "Could not open a browser. Open $($installation.Url) manually." }
        }
        if ($issues.Count) { return 2 }; return 0
    } finally {
        $env:Path = $originalPath
        if ($owned) { $mutex.ReleaseMutex() }
        $mutex.Dispose()
    }
}
