[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$entry = Join-Path $repo 'deployment/scripts/restore.ps1'
$helper = Join-Path $repo 'deployment/scripts/Restore-RuntimeStage.ps1'
foreach ($path in @($entry,$helper)) {
    $tokens = $null; $errors = $null
    [System.Management.Automation.Language.Parser]::ParseFile(
        $path, [ref]$tokens, [ref]$errors) | Out-Null
    if ($errors.Count -ne 0) { throw "PowerShell parser rejected $path" }
}
$id = 'a' * 64
function Assert-Rejected([string] $Destination, [string] $Confirmation,
        [string] $SnapshotConfirmation) {
    try {
        & $entry -RestoreRuntime -ConfigPath 'C:\RowadData\config\backup-run.json' `
            -SnapshotId $id -Destination $Destination `
            -ConfirmSnapshotId $SnapshotConfirmation `
            -ConfirmDestination $Confirmation | Out-Null
        throw 'An unsafe restore target was accepted.'
    } catch {
        if ($_.Exception.Message -eq 'An unsafe restore target was accepted.') { throw }
    }
}
Assert-Rejected 'C:\RowadData' 'C:\RowadData' $id
Assert-Rejected 'C:\RowadData\uploads' 'C:\RowadData\uploads' $id
Assert-Rejected 'C:\RowadData\restore-staging\candidate1' `
    'C:\RowadData\restore-staging\candidate2' $id
Assert-Rejected 'C:\RowadData\restore-staging\candidate1' `
    'C:\RowadData\restore-staging\candidate1' ('b' * 64)
Write-Output 'PASS restore-runtime parsing and unsafe/mismatched target rejection; no Docker or production data touched.'
