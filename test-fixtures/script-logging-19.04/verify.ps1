[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\..\deployment\scripts\common.ps1')

$root = 'C:\RowadBuildCache\disposable\19-04-script-test'
if (-not (Test-Path -LiteralPath $root -PathType Container)) {
    [void](New-Item -ItemType Directory -Path $root -Force)
}
New-RowadProtectedDirectory $root
$marker = Join-Path $root 'ROWAD_DISPOSABLE_SCRIPT_TEST.marker'
if (-not (Test-Path -LiteralPath $marker)) {
    [IO.File]::WriteAllText($marker, "ROWAD_DISPOSABLE_SCRIPT_TEST_V1`n")
}
$pwsh = (Get-Command pwsh.exe -ErrorAction Stop).Source

$failed = Start-RowadScriptRun -Operation failure-test -Root $root -DisposableTest
try {
    Invoke-RowadExternal -Run $failed -Step intentional-failure -Executable $pwsh `
        -Arguments @('-NoProfile','-Command','[Console]::Error.WriteLine("SENSITIVE_TEST_SENTINEL"); exit 17')
    throw 'A nonzero external command was falsely accepted.'
} catch {
    if (-not $failed.Failed) { throw }
}
$failedState = Get-Content -LiteralPath $failed.StatusPath -Raw | ConvertFrom-Json
if ($failedState.state -ne 'FAILED' -or $failedState.exitCode -ne 17) {
    throw 'The failed command did not publish its nonzero result.'
}
try {
    Write-RowadRunState -Run $failed -State SUCCEEDED -Step false-success
    throw 'Failed run was falsely promoted to success.'
} catch {
    if ($_.Exception.Message -eq 'Failed run was falsely promoted to success.') { throw }
}
$direct = Start-RowadScriptRun -Operation direct-exit-test -Root $root -DisposableTest
try {
    Assert-RowadLastExit -Run $direct -Step failed-native -ExitCode 23
    throw 'A direct native exit was falsely accepted.'
} catch {
    if (-not $direct.Failed) { throw }
}
if ((Get-Content -LiteralPath $direct.StatusPath -Raw | ConvertFrom-Json).exitCode -ne 23) {
    throw 'Direct native exit was not persisted.'
}

$binary = Start-RowadScriptRun -Operation binary-test -Root $root -DisposableTest
$output = Join-Path $binary.RunDirectory 'bytes.bin.partial'
Invoke-RowadExternal -Run $binary -Step write-binary -Executable $pwsh `
    -Arguments @('-NoProfile','-Command',
        '[Console]::OpenStandardOutput().Write([byte[]]@(0,255,10,13,128,65))') `
    -BinaryOutputPath $output -ApprovedBinaryRoot $binary.RunDirectory
Write-RowadRunState -Run $binary -State SUCCEEDED -Step binary-verified
if (-not ([Linq.Enumerable]::SequenceEqual([byte[]](Get-Content -LiteralPath $output -AsByteStream -Raw),
        [byte[]]@(0,255,10,13,128,65)))) {
    throw 'Binary stdout was modified by text transcoding.'
}
$visible = (Get-Content -LiteralPath (Join-Path $failed.RunDirectory 'status.json') -Raw) +
    (Get-Content -LiteralPath $failed.StatusPath -Raw)
if ($visible.Contains('SENSITIVE_TEST_SENTINEL')) { throw 'Sensitive command output leaked to status.' }
$forged = [pscustomobject]@{
    Operation = $binary.Operation
    RunId = $binary.RunId
    RunDirectory = $root
    Completed = $true
    Failed = $false
}
try {
    Remove-RowadOwnedRunDirectory -Run $forged
    throw 'Broad cleanup target was accepted.'
} catch {
    if ($_.Exception.Message -eq 'Broad cleanup target was accepted.') { throw }
}
if (-not (Test-Path -LiteralPath $output -PathType Leaf)) { throw 'Rejected cleanup removed a run file.' }
Write-Output 'PASS: child/direct nonzero exits failed closed; false success rejected; binary bytes preserved; command output absent from protected status; broad cleanup refused.'
