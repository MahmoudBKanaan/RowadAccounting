[CmdletBinding()]
param([switch] $Recover, [switch] $DisposableBarrierProbe)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')
. (Join-Path $PSScriptRoot 'Backup-LeaseSafety.ps1')

$mutex = Enter-RowadMaintenanceMutex -AllowAbandonedForRecovery
try {
    $leasePath = Get-RowadBackupLeasePath
    if (-not (Test-Path -LiteralPath $leasePath -PathType Leaf)) {
        throw 'لا يوجد سجل جلسة نسخ احتياطي على المضيف؛ يلزم فحص يدوي قبل تحرير أي حظر كتابة.'
    }
    $record = Get-Content -LiteralPath $leasePath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    if ($record.schemaVersion -ne 1 -or $record.state -eq 'RECOVERED') {
        Write-Output 'لا توجد جلسة نسخ احتياطي متقطعة تحتاج إلى استعادة.'
        return
    }
    if ($record.runId -notmatch '^[a-f0-9]{32}$' -or
        $record.appContainerId -notmatch '^[a-f0-9]{12,64}$' -or
        $record.ownerId -notmatch '^windows-backup-[a-f0-9]{32}$') {
        throw 'سجل ملكية النسخ الاحتياطي غير صالح؛ تبقى الكتابة محظورة.'
    }
    if ($DisposableBarrierProbe -and
        ($record.operation -ne 'backup-barrier-probe' -or
         (Get-Content -LiteralPath 'C:\RowadBuildCache\disposable\20-03-barrier-probe\ROWAD_DISPOSABLE_BARRIER_TEST.marker' -Raw).Trim() -ne 'ROWAD_DISPOSABLE_BARRIER_TEST_V1')) {
        throw 'Disposable recovery requires the exact marked barrier probe.'
    }
    $expectedRun = Join-Path 'C:\RowadData\runs' ("$($record.operation)-$($record.runId)")
    if ($record.operation -notin @('backup','backup-dump','backup-recovery-set','backup-barrier-probe') -or
        -not [IO.Path]::GetFullPath([string]$record.runDirectory).Equals(
            [IO.Path]::GetFullPath($expectedRun), [StringComparison]::OrdinalIgnoreCase)) {
        throw 'مسار سجل النسخ الاحتياطي غير موثوق؛ تبقى الكتابة محظورة.'
    }
    Assert-RowadProtectedDirectory 'C:\RowadData'
    Assert-RowadProtectedDirectory 'C:\RowadData\runs'
    Assert-RowadProtectedDirectory $record.runDirectory
    $runStatusPath = Join-Path $record.runDirectory 'status.json'
    $runStatus = if (Test-Path -LiteralPath $runStatusPath -PathType Leaf) {
        Get-Content -LiteralPath $runStatusPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    } else { $null }
    if ($record.state -eq 'RELEASED' -and $runStatus -and $runStatus.state -ne 'RUNNING') {
        Write-Output 'جلسة النسخ الاحتياطي محررة وحالة المحاولة نهائية.'
        return
    }
    Assert-RowadBackupReaderStopped $record -CheckHostProcess

    $project = if ($DisposableBarrierProbe) { 'rowad-barrier-test' } else { 'rowad' }
    $apps = @(& docker ps --filter "label=com.docker.compose.project=$project" `
        --filter 'label=com.docker.compose.service=app' --format '{{.ID}}')
    if ($LASTEXITCODE -ne 0 -or $apps.Count -ne 1 -or $apps[0] -notmatch '^[a-f0-9]{12,64}$') {
        throw 'تعذر إثبات وجود تطبيق واحد للوصول إلى جلسة الصيانة؛ تبقى الكتابة محظورة.'
    }
    $control = Join-Path $PSScriptRoot 'Invoke-LocalMaintenanceControl.ps1'
    $status = & $control -ContainerId $apps[0] -Operation Status
    if ($status.phase -eq 'IDLE' -and $status.blocked -eq $false) {
        # A process may have died after a successful release but before host status publication.
    } elseif ($status.blocked -ne $true -or $status.ownerId -ne $record.ownerId -or
        $status.phase -eq 'IDLE') {
        throw 'لا تطابق جلسة الصيانة التطبيق وسجل المضيف؛ تبقى الكتابة محظورة.'
    } else {
        $expiry = [DateTimeOffset]::MinValue
        if (-not [DateTimeOffset]::TryParse([string]$status.leaseExpiresAt,
                [Globalization.CultureInfo]::InvariantCulture,
                [Globalization.DateTimeStyles]::AssumeUniversal -bor
                [Globalization.DateTimeStyles]::AdjustToUniversal, [ref]$expiry) -or
            $expiry -ge [DateTimeOffset]::UtcNow) {
            throw 'نبض جلسة النسخ لم ينته بعد؛ تبقى الكتابة محظورة حتى فحص جديد.'
        }
    }
    if (-not $Recover) {
        Write-Output 'فحص آمن: العملية والقارئ متوقفان، والجلسة متقطعة. شغّل -Recover لتحرير الحظر عبر قناة الصيانة المحلية.'
        return
    }
    if ($status.blocked) {
        & $control -ContainerId $apps[0] -Operation Recover `
            -Body @{ confirmedNoBackupReader = $true; reason = 'INTERRUPTED_BACKUP_READER_STOPPED' } | Out-Null
    }
    if ($runStatus -and $runStatus.state -eq 'RUNNING') {
        $runStatus.state = 'FAILED'; $runStatus.step = 'interrupted-recovered'
        $runStatus.exitCode = 1; $runStatus.updatedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        Write-RowadAtomicJson -Path $runStatusPath -Value $runStatus
        Write-RowadAtomicJson -Path (Join-Path 'C:\RowadData\status' "$($record.operation)-last-run.json") -Value $runStatus
    }
    $backupStatus = Read-RowadBackupStatus -Root 'C:\RowadData'
    if ($backupStatus.backupState -eq 'RUNNING') {
        Write-RowadBackupAttempt -Root 'C:\RowadData' -Previous $backupStatus `
            -State FAILED -AttemptAtUtc $backupStatus.lastAttemptAtUtc
    }
    $record.state = 'RECOVERED'
    $record.updatedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    Write-RowadAtomicJson -Path (Join-Path $record.runDirectory 'backup-lease.json') -Value $record
    Write-RowadAtomicJson -Path $leasePath -Value $record
    Write-Output 'تم إنهاء جلسة الصيانة المتقطعة بعد إثبات توقف القارئ. بقيت أدلة المحاولة الفاشلة محفوظة، ولم يتغير آخر نسخ ناجح.'
} finally {
    Exit-RowadMaintenanceMutex $mutex
}
