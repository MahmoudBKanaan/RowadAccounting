# Dot-source after common.ps1. The host mutex must be held for writes and checks.
function Get-RowadBackupLeasePath([string] $Root = 'C:\RowadData') {
    $status = Join-Path $Root 'status'
    Assert-RowadProtectedDirectory $status
    return (Join-Path $status 'backup-active-lease.json')
}

function Write-RowadBackupLeaseRecord([object] $Run, [hashtable] $Record) {
    $Record.updatedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    Write-RowadAtomicJson -Path (Join-Path $Run.RunDirectory 'backup-lease.json') -Value $Record
    Write-RowadAtomicJson -Path (Get-RowadBackupLeasePath) -Value $Record
}

function Get-RowadBackupReaderContainers([string] $RunId) {
    if ($RunId -notmatch '^[a-f0-9]{32}$') { throw 'Invalid backup run identity.' }
    # Include created/exited containers: a daemon may still be starting a submitted run.
    $result = @(& docker ps -a --filter "label=rowad.backup.run-id=$RunId" --format '{{.ID}}')
    if ($LASTEXITCODE -ne 0) { throw 'تعذر فحص Docker؛ تبقى الكتابة محظورة حتى يتأكد المشغل من توقف قارئ النسخ.' }
    foreach ($item in $result) {
        if ($item -notmatch '^[a-f0-9]{12,64}$') { throw 'Unexpected Docker reader identity.' }
    }
    return @($result)
}

function Test-RowadBackupHostProcess([hashtable] $Record) {
    $process = Get-Process -Id ([int]$Record.hostPid) -ErrorAction SilentlyContinue
    if (-not $process) { return $false }
    try { return $process.StartTime.ToUniversalTime().Ticks -eq [long]$Record.hostProcessStartTicks }
    catch { throw 'تعذر التحقق من عملية النسخ الاحتياطي؛ تبقى الكتابة محظورة.' }
}

function Assert-RowadBackupReaderStopped([hashtable] $Record, [switch] $CheckHostProcess) {
    if ($Record.runId -notmatch '^[a-f0-9]{32}$' -or
        $Record.ownerId -notmatch '^windows-backup-[a-f0-9]{32}$') {
        throw 'Backup lease ownership record is invalid.'
    }
    if ($CheckHostProcess -and (Test-RowadBackupHostProcess $Record)) {
        throw 'عملية النسخ الاحتياطي الأصلية ما زالت تعمل؛ تبقى الكتابة محظورة.'
    }
    if (@(Get-RowadBackupReaderContainers $Record.runId).Count -ne 0) {
        throw 'قارئ النسخ الاحتياطي ما زال يعمل؛ تبقى الكتابة محظورة.'
    }
}
