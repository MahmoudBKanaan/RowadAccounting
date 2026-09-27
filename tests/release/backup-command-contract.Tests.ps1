[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/Backup-CommandContract.ps1')
$root = Join-Path 'C:\RowadBuildCache\disposable\backup-command-contract' ([guid]::NewGuid().ToString('N'))
[void](New-Item -ItemType Directory -Path $root -Force)
$file = Join-Path $root 'request.processing'
$now = [DateTimeOffset]::Parse('2026-09-27T12:00:00Z')
$id = [guid]::NewGuid().ToString('D')
function Put([string] $text) { [IO.File]::WriteAllText($file, $text) }
function Reject([string] $label, [string] $text) {
    Put $text
    try {
        [void](Read-RowadBackupCommand $file $now)
        throw "Invalid host command was accepted: $label"
    } catch {
        if ($_.Exception.Message -eq "Invalid host command was accepted: $label") { throw }
    }
}
$valid = "schemaVersion=1`nrequestId=$id`naction=BACKUP`nrequestedAtUtc=2026-09-27T11:59:00Z`n"
Put $valid
$command = Read-RowadBackupCommand $file $now
if ($command.id -ne $id -or $command.action -ne 'BACKUP') { throw 'Valid backup request changed.' }
Put $valid.Replace('action=BACKUP','action=RESTORE_VERIFY')
if ((Read-RowadBackupCommand $file $now).action -ne 'RESTORE_VERIFY') {
    throw 'Valid isolated restore request was rejected.'
}
Reject duplicate ($valid + "action=BACKUP`n")
Reject extra ($valid + "repositoryPath=C:\private`n")
Reject action ($valid.Replace('action=BACKUP','action=DELETE'))
Reject id ($valid.Replace($id,'bad-id'))
Reject stale ($valid.Replace('2026-09-27T11:59:00Z','2026-09-26T10:00:00Z'))
Reject oversized ($valid + ('x' * 513))
Write-Output 'PASS bounded backup command accepts only fresh fixed actions.'
