[CmdletBinding()]
param([Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{32}$')][string] $RunId,
    [Parameter(Mandatory)][string] $ConfirmRunId,
    [Parameter(Mandatory)][ValidateSet('restore-stage','restore-runtime','restore-host')][string] $Operation)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Recovery-Failure.ps1')
if ($ConfirmRunId -cne $RunId) { throw 'Confirm the exact recovery run ID.' }
$directory = Join-Path 'C:\RowadData\runs' "$Operation-$RunId"
Assert-RowadProtectedDirectory $directory
$statusPath = Join-Path $directory 'status.json'
$ownerPath = Join-Path $directory 'recovery-owner.json'
Assert-RowadProtectedFile $statusPath; Assert-RowadProtectedFile $ownerPath
$status = Get-Content -LiteralPath $statusPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
$owner = Get-Content -LiteralPath $ownerPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
if ($status.runId -ne $RunId -or $status.state -ne 'RUNNING' -or
    $status.operation -ne $Operation -or $owner.schemaVersion -ne 1) {
    throw 'Only a recorded unfinished recovery run can be reviewed.'
}
Assert-RowadRecoveryOwnerEnded -Owner $owner
$latest = Join-Path 'C:\RowadData\status' "$Operation-last-run.json"
if (Test-Path -LiteralPath $latest) {
    Assert-RowadProtectedFile $latest
    $last = Get-Content -LiteralPath $latest -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    if ($last.runId -ne $RunId) { $latest = $statusPath }
} else { $latest = $statusPath }
$run = [pscustomobject]@{ Operation=$status.operation; RunId=$RunId; RunDirectory=$directory
    StatusPath=$latest; StartedAtUtc=$status.startedAtUtc; Failed=$false; Completed=$false }
Write-RowadRecoveryFailure -Run $run -ErrorRecord ([Management.Automation.ErrorRecord]::new(
    [InvalidOperationException]::new('Recorded recovery owner ended.'), 'Interrupted', 'OperationStopped', $null)) `
    -Step recovery-owner-interrupted -Interrupted
Write-Output 'Interrupted recovery recorded. Barriers, leases, volumes and writer state were preserved; verify native workers before any retry.'
