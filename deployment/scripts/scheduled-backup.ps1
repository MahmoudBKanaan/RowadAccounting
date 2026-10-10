[CmdletBinding()]
param([Parameter(Mandatory)] [string] $ConfigPath)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')
. (Join-Path $PSScriptRoot 'Backup-SchedulePolicy.ps1')

$run = $null
$failureCode = 'STATUS_UNAVAILABLE'
try {
    $run = Start-RowadScriptRun -Operation scheduled-backup
    $status = Read-RowadBackupStatus -Root 'C:\RowadData'
    $decision = Get-RowadDailyBackupDecision -Status $status
    Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'schedule-decision.json') -Value $decision
    $failureCode = 'DOCKER_UNAVAILABLE'
    Wait-RowadScheduledDocker
    Write-RowadRunState -Run $run -State RUNNING -Step docker-ready
    $pwsh = Join-Path $PSHOME 'pwsh.exe'
    if ($decision.needsBackup) {
        $failureCode = 'BACKUP_FAILED'
        & $pwsh -NoProfile -NonInteractive -File (Join-Path $PSScriptRoot 'backup.ps1') `
            -SnapshotOnce -ConfigPath $ConfigPath
        Assert-RowadLastExit -Run $run -Step daily-snapshot -ExitCode $LASTEXITCODE
        $failureCode = 'NEW_POINT_NOT_VERIFIED'
        $published = Read-RowadBackupStatus -Root 'C:\RowadData'
        Assert-RowadNewScheduledRecoveryPoint -Previous $status -Current $published
        $failureCode = 'RETENTION_FAILED'
        & $pwsh -NoProfile -NonInteractive -File (Join-Path $PSScriptRoot 'retention.ps1') `
            -ConfigPath $ConfigPath
        Assert-RowadLastExit -Run $run -Step daily-retention -ExitCode $LASTEXITCODE
    }
    Write-RowadRunState -Run $run -State SUCCEEDED -Step daily-cycle-complete
} catch {
    if ($run -and -not $run.Completed) {
        try { Write-RowadRunState -Run $run -State FAILED -Step scheduled-backup-failed -ExitCode 1 -FailureCode $failureCode }
        catch { Write-Warning 'Could not write protected scheduled backup failure status.' }
    }
    [Console]::Error.WriteLine("فشل تشغيل النسخ المجدول: $($_.Exception.Message)")
    exit 1
}
