# Dot-source from the scheduled wrapper; scheduling stays on Riyadh time.
function Get-RowadDailyBackupDecision {
    param([Parameter(Mandatory)] [Collections.IDictionary] $Status,
          [DateTimeOffset] $Now = [DateTimeOffset]::UtcNow)
    $zone = [TimeZoneInfo]::FindSystemTimeZoneById('Arab Standard Time')
    $local = [TimeZoneInfo]::ConvertTime($Now, $zone)
    $due = [DateTime]::SpecifyKind($local.Date.AddHours(3), [DateTimeKind]::Unspecified)
    if ($local.DateTime -lt $due) { $due = $due.AddDays(-1) }
    $dueUtc = [DateTimeOffset]::new($due, $zone.GetUtcOffset($due)).ToUniversalTime()
    $covered = $false
    if ($Status['backupState'] -eq 'SUCCEEDED' -and
        $Status['lastSuccessfulVerificationLevel'] -eq 'SNAPSHOT_SANITY_CHECKED' -and
        $Status['lastSuccessfulSnapshotId'] -match '^[a-f0-9]{64}$') {
        $cutoff = [DateTimeOffset]::MinValue
        if (-not [DateTimeOffset]::TryParse([string]$Status['lastSuccessfulCutoffUtc'],
                [Globalization.CultureInfo]::InvariantCulture,
                [Globalization.DateTimeStyles]::AdjustToUniversal, [ref]$cutoff) -or $cutoff -gt $Now) {
            throw 'Scheduled backup success cutoff is invalid or in the future.'
        }
        $covered = $cutoff -ge $dueUtc
    }
    return [ordered]@{
        observedAtUtc = $Now.ToUniversalTime().ToString('o')
        dueAtRiyadh = [DateTimeOffset]::new($due, $zone.GetUtcOffset($due)).ToString('o')
        dueAtUtc = $dueUtc.ToString('o')
        needsBackup = -not $covered
        reason = if ($covered) { 'LATEST_DUE_RECOVERY_POINT_COVERED' } else { 'LATEST_DUE_RECOVERY_POINT_MISSING_OR_FAILED' }
    }
}

function Assert-RowadNewScheduledRecoveryPoint {
    param([Collections.IDictionary]$Previous, [Collections.IDictionary]$Current)
    if ($Current['backupState'] -ne 'SUCCEEDED' -or
        $Current['lastSuccessfulVerificationLevel'] -ne 'SNAPSHOT_SANITY_CHECKED' -or
        $Current['lastSuccessfulSnapshotId'] -notmatch '^[a-f0-9]{64}$' -or
        $Current['lastSuccessfulSnapshotId'] -eq $Previous['lastSuccessfulSnapshotId']) {
        throw 'Scheduled retention requires a newly published verified snapshot from this backup cycle.'
    }
}

function Wait-RowadScheduledDocker {
    # At most 60 thirty-second sleeps; bounded probes also make failure testable.
    for ($probe = 0; $probe -lt 61; $probe++) {
        & docker info --format '{{.ServerVersion}}' 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { return }
        if ($probe -lt 60) { Start-Sleep -Seconds 30 }
    }
    throw 'Docker engine did not become available after the 30-minute retry window.'
}
