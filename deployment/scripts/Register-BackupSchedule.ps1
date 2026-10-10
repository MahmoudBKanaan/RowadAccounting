[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $ConfigPath,
    [switch] $ValidateOnly,
    [switch] $ManualRestoreChecks
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')

if ((Get-TimeZone).Id -ne 'Arab Standard Time') {
    throw 'Set the Windows host timezone to Arab Standard Time (Asia/Riyadh) before scheduling.'
}
if ([IO.Path]::GetFullPath($ConfigPath) -ne 'C:\RowadData\config\backup-run.json') {
    throw 'Scheduling requires the approved protected production config.'
}
$configFull = Assert-RowadLocalBackupPath $ConfigPath 'Backup run config'
$scriptRoot = Assert-RowadLocalBackupPath $PSScriptRoot 'Installed scripts'
if (-not $scriptRoot.StartsWith('C:\RowadApp\releases\', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Schedule only scripts installed in a local approved release bundle.'
}
Assert-RowadProtectedFile $configFull
$config = Get-Content -LiteralPath $configFull -Raw | ConvertFrom-Json -AsHashtable
$identity = [Security.Principal.WindowsIdentity]::GetCurrent().Name
if ($config.expectedWindowsIdentity -ne $identity) {
    throw 'Log in as the tested hosting/backup account before registering tasks.'
}
$repository = Assert-RowadLocalBackupPath ([string]$config.repositoryPath) 'Repository'
$desktop = Assert-RowadLocalBackupPath ([Environment]::GetFolderPath('DesktopDirectory')) 'Desktop'
if ($repository -ne (Join-Path $desktop 'نسخ_رواد_الاحتياطية') -or
    -not (Test-Path -LiteralPath $repository -PathType Container) -or
    -not (Test-Path -LiteralPath 'C:\RowadData\config\backup-repository-path.txt' -PathType Leaf) -or
    (Get-Content -LiteralPath 'C:\RowadData\config\backup-repository-path.txt' -Raw).Trim() -ne $repository) {
    throw 'The approved local backup repository is not ready.'
}
Assert-RowadProtectedDirectory $repository
foreach ($field in @('backupDbPasswordFile','resticPasswordFile')) {
    $secret = Assert-RowadLocalBackupPath ([string]$config[$field]) $field
    if (-not (Test-Path -LiteralPath $secret -PathType Leaf)) {
        throw "Required protected credential $field is missing."
    }
    Assert-RowadProtectedFile $secret
    $stream = [IO.File]::OpenRead($secret)
    $stream.Dispose()
}
& docker info --format '{{.ServerVersion}}' 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Docker engine is not available in the registering account context.' }
foreach ($name in @('backup.ps1','scheduled-backup.ps1','retention.ps1',
        'scheduled-restore-drill.ps1','restore-drill.ps1','Measure-BackupDisk.ps1',
        'Backup-SnapshotHealth.ps1','Verify-BackupSnapshot.ps1','Process-BackupCommand.ps1',
        'Backup-CommandContract.ps1')) {
    if (-not (Test-Path -LiteralPath (Join-Path $scriptRoot $name) -PathType Leaf)) {
        throw "The installed and tested release is missing $name. No tasks registered."
    }
}
if (-not $ManualRestoreChecks) {
    $qualification = 'C:\RowadData\status\restore-drill-qualified.json'
    Assert-RowadProtectedDirectory (Split-Path -Parent $qualification)
    if (-not (Test-Path -LiteralPath $qualification -PathType Leaf)) {
        throw 'A completed full restore drill is required before the monthly task can be registered.'
    }
    Assert-RowadProtectedFile $qualification
    $drill = Get-Content -LiteralPath $qualification -Raw | ConvertFrom-Json -AsHashtable
    if ($drill.state -ne 'PASSED' -or $drill.schemaVersion -ne 1) {
        throw 'Full restore drill qualification is not valid.'
    }
}
$pwsh = Join-Path $PSHOME 'pwsh.exe'
if (-not (Test-Path -LiteralPath $pwsh -PathType Leaf)) { throw 'PowerShell 7 is missing.' }
$names = @('Rowad Daily Backup','Rowad Weekly Repository Check',
    'Rowad Monthly Restore Drill','Rowad Backup Disk Measurement',
    'Rowad Backup Command Worker')
foreach ($name in $names) {
    if ($ManualRestoreChecks -and $name -eq 'Rowad Monthly Restore Drill') { continue }
    if (Get-ScheduledTask -TaskPath '\Rowad\' -TaskName $name -ErrorAction SilentlyContinue) {
        throw "Existing scheduled task $name requires explicit operator review; no replacement was made."
    }
}
if ($ValidateOnly) {
    Write-Output 'SCHEDULE VALIDATED. No Windows tasks were registered.'
    return
}

& (Join-Path $scriptRoot 'Measure-BackupDisk.ps1') -ConfigPath $configFull

$principal = New-ScheduledTaskPrincipal -UserId $identity -LogonType Interactive -RunLevel Limited
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew `
    -RestartCount 3 -RestartInterval (New-TimeSpan -Hours 1) `
    -ExecutionTimeLimit (New-TimeSpan -Hours 8) -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries
$quotedConfig = '"' + $configFull + '"'
function New-RowadAction([string] $scriptName, [string] $extra = '') {
    $scriptPath = Join-Path $scriptRoot $scriptName
    $arguments = '-NoProfile -NonInteractive -File "' + $scriptPath + '" -ConfigPath ' +
        $quotedConfig + $extra
    New-ScheduledTaskAction -Execute $pwsh -Argument $arguments -WorkingDirectory $scriptRoot
}
$daily = New-ScheduledTaskTrigger -Daily -At ([datetime]::Today.AddHours(3))
$logon = New-ScheduledTaskTrigger -AtLogOn -User $identity
$weekly = New-ScheduledTaskTrigger -Weekly -DaysOfWeek Sunday -At ([datetime]::Today.AddHours(4))
$monthlyGate = New-ScheduledTaskTrigger -Daily -At ([datetime]::Today.AddHours(5))
$diskCheck = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) `
    -RepetitionInterval (New-TimeSpan -Minutes 15)
$commandCheck = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) `
    -RepetitionInterval (New-TimeSpan -Minutes 1)
$definitions = @(
    @{ name=$names[0]; action=(New-RowadAction 'scheduled-backup.ps1'); triggers=@($daily,$logon) },
    @{ name=$names[1]; action=(New-RowadAction 'retention.ps1' ' -CheckOnly'); triggers=@($weekly) },
    @{ name=$names[2]; action=(New-RowadAction 'scheduled-restore-drill.ps1'); triggers=@($monthlyGate) },
    @{ name=$names[3]; action=(New-RowadAction 'Measure-BackupDisk.ps1'); triggers=@($diskCheck,$logon) },
    @{ name=$names[4]; action=(New-RowadAction 'Process-BackupCommand.ps1'); triggers=@($commandCheck,$logon) }
)
$created = [Collections.Generic.List[string]]::new()
try {
    foreach ($definition in $definitions) {
        if ($ManualRestoreChecks -and $definition.name -eq 'Rowad Monthly Restore Drill') { continue }
        Register-ScheduledTask -TaskPath '\Rowad\' -TaskName $definition.name `
            -Action $definition.action -Trigger $definition.triggers `
            -Principal $principal -Settings $settings | Out-Null
        $created.Add($definition.name)
    }
} catch {
    foreach ($name in $created) {
        try { Unregister-ScheduledTask -TaskPath '\Rowad\' -TaskName $name -Confirm:$false }
        catch { Write-Warning "Remove only newly registered partial task $name after review." }
    }
    throw
}
Write-RowadAtomicJson -Path 'C:\RowadData\config\recovery-policy.json' -Value @{
    schemaVersion=1; restoreTestMode=$(if ($ManualRestoreChecks) { 'Manual' } else { 'Monthly' })
    expectedWindowsIdentity=$identity
    releaseManifestSha256=(Get-FileHash -LiteralPath (Join-Path $config.releaseBundlePath 'manifest.json') -Algorithm SHA256).Hash.ToLowerInvariant()
    recordedAtUtc=[DateTimeOffset]::UtcNow.ToString('o'); restoreTestProven=$false
}
Write-Output 'Tasks registered for interactive hosting-account sessions. Run and inspect each task in its actual context before treating scheduling as verified.'
