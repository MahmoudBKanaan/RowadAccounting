[CmdletBinding()]
param([Parameter(Mandatory)] [string] $ConfigPath)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Backup-CommandContract.ps1')

$expected = 'C:\RowadData\config\backup-run.json'
if (-not [IO.Path]::GetFullPath($ConfigPath).Equals($expected,
        [StringComparison]::OrdinalIgnoreCase) -or
    -not [IO.Path]::GetFullPath($PSScriptRoot).StartsWith(
        'C:\RowadApp\releases\', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Backup commands require the protected config and approved installed release.'
}
Assert-RowadProtectedFile $expected
$config = Get-Content -LiteralPath $expected -Raw | ConvertFrom-Json -AsHashtable
if ($config.expectedWindowsIdentity -ne [Security.Principal.WindowsIdentity]::GetCurrent().Name) {
    throw 'Backup command worker requires the approved hosting/backup account.'
}
$directory = 'C:\RowadData\backup-commands'
Assert-RowadProtectedDirectory $directory
$heartbeat = 'C:\RowadData\status\rowad-backup-worker.properties'
Assert-RowadProtectedDirectory 'C:\RowadData\status'
$heartbeatTemp = $heartbeat + '.' + [guid]::NewGuid().ToString('N') + '.tmp'
try {
    [IO.File]::WriteAllText($heartbeatTemp,
        "schemaVersion=1`ncheckedAtUtc=$([DateTimeOffset]::UtcNow.ToString('o'))`n",
        [Text.UTF8Encoding]::new($false))
    [IO.File]::Move($heartbeatTemp, $heartbeat, $true)
} finally {
    if (Test-Path -LiteralPath $heartbeatTemp -PathType Leaf) {
        Remove-Item -LiteralPath $heartbeatTemp -Force
    }
}
$pending = Join-Path $directory 'request.pending'
$processing = Join-Path $directory 'request.processing'
if (Test-Path -LiteralPath $processing) {
    throw 'A prior command is still processing or was interrupted; manual review is required.'
}
if (-not (Test-Path -LiteralPath $pending -PathType Leaf)) { return }
if ((Get-Item -LiteralPath $pending -Force).Attributes -band [IO.FileAttributes]::ReparsePoint -or
    (Get-Item -LiteralPath $pending).Length -gt 512) {
    throw 'Backup command request is unsafe or oversized.'
}
[IO.File]::Move($pending, $processing)
$id = $null
$action = $null
$finalized = $false
$status = 'C:\RowadData\status\rowad-backup-command.properties'
function Write-CommandResult([string] $state) {
    Assert-RowadProtectedDirectory 'C:\RowadData\status'
    $at = [DateTimeOffset]::UtcNow.ToString('o')
    $body = "schemaVersion=1`nrequestId=$id`naction=$action`nstate=$state`natUtc=$at`n"
    $temp = $status + '.' + [guid]::NewGuid().ToString('N') + '.tmp'
    try {
        $bytes = [Text.UTF8Encoding]::new($false).GetBytes($body)
        $stream = [IO.FileStream]::new($temp, [IO.FileMode]::CreateNew,
            [IO.FileAccess]::Write, [IO.FileShare]::None)
        try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) }
        finally { $stream.Dispose(); [Array]::Clear($bytes, 0, $bytes.Length) }
        [IO.File]::Move($temp, $status, $true)
    } finally {
        if (Test-Path -LiteralPath $temp -PathType Leaf) { Remove-Item -LiteralPath $temp -Force }
    }
}
try {
    $request = Read-RowadBackupCommand $processing
    $id = $request.id
    $action = $request.action
    Write-CommandResult 'RUNNING'
    $pwsh = Join-Path $PSHOME 'pwsh.exe'
    if ($action -eq 'BACKUP') {
        & $pwsh -NoProfile -NonInteractive -File (Join-Path $PSScriptRoot 'backup.ps1') `
            -SnapshotOnce -ConfigPath $expected | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Backup candidate failed verification.' }
        & $pwsh -NoProfile -NonInteractive -File (Join-Path $PSScriptRoot 'retention.ps1') `
            -ConfigPath $expected | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Backup succeeded but retention failed.' }
    } else {
        & $pwsh -NoProfile -NonInteractive -File (Join-Path $PSScriptRoot 'Verify-BackupSnapshot.ps1') `
            -ConfigPath $expected | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Isolated restore verification failed.' }
    }
    Write-CommandResult 'SUCCEEDED'
    $finalized = $true
} catch {
    $failure = $_
    if ($id -and $action) {
        try { Write-CommandResult 'FAILED'; $finalized = $true }
        catch { Write-Warning 'Could not publish backup command failure; keep request for review.'; throw }
    }
    throw $failure
} finally {
    if ($finalized -and (Test-Path -LiteralPath $processing -PathType Leaf)) {
        Remove-Item -LiteralPath $processing -Force
    }
}
