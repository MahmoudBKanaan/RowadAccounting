[CmdletBinding()]
param([Parameter(Mandatory)] [string] $ConfigPath)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')

try {
    $zone = [TimeZoneInfo]::FindSystemTimeZoneById('Arab Standard Time')
    $local = [TimeZoneInfo]::ConvertTime([DateTimeOffset]::UtcNow, $zone)
    if ($local.Hour -lt 3) { exit 0 }
    $status = Read-RowadBackupStatus -Root 'C:\RowadData'
    $alreadyBackedUp = $false
    if ($status.backupState -eq 'SUCCEEDED' -and
        $status.lastSuccessfulVerificationLevel -eq 'SNAPSHOT_SANITY_CHECKED' -and
        $status.lastSuccessfulCutoffUtc) {
        $cutoff = [DateTimeOffset]::Parse([string]$status.lastSuccessfulCutoffUtc)
        $alreadyBackedUp = [TimeZoneInfo]::ConvertTime($cutoff, $zone).Date -eq $local.Date
    }
    $engineDeadline = [DateTimeOffset]::UtcNow.AddMinutes(30)
    do {
        & docker info --format '{{.ServerVersion}}' 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { break }
        Start-Sleep -Seconds 30
    } while ([DateTimeOffset]::UtcNow -lt $engineDeadline)
    if ($LASTEXITCODE -ne 0) { throw 'Docker engine did not become available within 30 minutes.' }
    $pwsh = Join-Path $PSHOME 'pwsh.exe'
    if (-not $alreadyBackedUp) {
        & $pwsh -NoProfile -File (Join-Path $PSScriptRoot 'backup.ps1') `
            -SnapshotOnce -ConfigPath $ConfigPath
        if ($LASTEXITCODE -ne 0) { throw 'Backup failed; protected host run logs contain the details.' }
    }
    & $pwsh -NoProfile -File (Join-Path $PSScriptRoot 'retention.ps1') `
        -ConfigPath $ConfigPath
    if ($LASTEXITCODE -ne 0) { throw 'Backup succeeded, but protected retention failed.' }
} catch {
    [Console]::Error.WriteLine("فشل تشغيل النسخ المجدول: $($_.Exception.Message)")
    exit 1
}
