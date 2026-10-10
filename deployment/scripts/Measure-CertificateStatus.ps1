[CmdletBinding()]
param([Parameter(Mandatory)][string]$ExpectedWindowsIdentity,
      [string]$StatusRoot='C:\RowadData\status', [switch]$DisposableProbe)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'common.ps1')

function ConvertTo-RowadCertificateStatus([object]$Summary,[DateTimeOffset]$MeasuredAt) {
    $record=[ordered]@{schemaVersion=1;measuredAtUtc=$MeasuredAt.ToUniversalTime().ToString('o');state='UNAVAILABLE'}
    try {
    if ($null -eq $Summary -or $Summary.scope -ne 'LOCAL_CERTIFICATE_FILES_ONLY' -or
        $Summary.referenceTimeOverridden) { return $record }
    if ($Summary.state -in @('MISSING','INVALID')) { $record.state=$Summary.state;return $record }
    if ($Summary.state -notin @('OK','SERVER_RENEWAL_DUE','CA_ROLLOVER_DUE','EXPIRED','NOT_YET_VALID')) { return $record }
        $dates=@{serverNotBeforeUtc=$Summary.server.notBeforeUtc;serverNotAfterUtc=$Summary.server.expiresAtUtc;
            caNotBeforeUtc=$Summary.ca.notBeforeUtc;caNotAfterUtc=$Summary.ca.expiresAtUtc}
        foreach ($key in @($dates.Keys)) {
            $parsed=[DateTimeOffset]::MinValue
            if (-not [DateTimeOffset]::TryParse([string]$dates[$key],[Globalization.CultureInfo]::InvariantCulture,
                    [Globalization.DateTimeStyles]::AdjustToUniversal,[ref]$parsed)) { throw 'Invalid certificate date.' }
            $dates[$key]=$parsed.ToUniversalTime().ToString('o')
        }
        if ([DateTimeOffset]$dates.serverNotAfterUtc -le [DateTimeOffset]$dates.serverNotBeforeUtc -or
            [DateTimeOffset]$dates.caNotAfterUtc -le [DateTimeOffset]$dates.caNotBeforeUtc -or
            [DateTimeOffset]$dates.serverNotAfterUtc -gt [DateTimeOffset]$dates.caNotAfterUtc) { throw 'Invalid certificate dates.' }
        $record.state='INSPECTED'
        foreach ($key in $dates.Keys) { $record[$key]=$dates[$key] }
    } catch { $record.state='INVALID' }
    return $record
}

if (-not $IsWindows -or $PSVersionTable.PSVersion.Major -lt 7 -or
    $ExpectedWindowsIdentity -ne [Security.Principal.WindowsIdentity]::GetCurrent().Name) {
    throw 'Use PowerShell 7 under the approved Windows hosting identity.'
}
$directory=Assert-RowadUnsyncedLocalPath -Path $StatusRoot -Label 'Certificate status'
if ($DisposableProbe) {
    $parent=[IO.Path]::GetDirectoryName($directory)
    if ($parent -notmatch '^C:\\RowadBuildCache\\disposable\\operations-166\\[a-f0-9]{32}$' -or
        [IO.Path]::GetFileName($directory) -ne 'status' -or
        -not (Test-Path -LiteralPath (Join-Path $parent 'ROWAD_OPERATIONAL_STATUS166_DISPOSABLE.marker') -PathType Leaf) -or
        (Get-Content -LiteralPath (Join-Path $parent 'ROWAD_OPERATIONAL_STATUS166_DISPOSABLE.marker') -Raw).Trim() -ne 'ROWAD_OPERATIONAL_STATUS166_DISPOSABLE_V1') {
        throw 'Disposable certificate evidence must use the exact marked operations-166 root.'
    }
    New-RowadProtectedDirectory $directory
} elseif (-not $directory.Equals('C:\RowadData\status',[StringComparison]::OrdinalIgnoreCase)) {
    throw 'Only the protected production status directory is accepted.'
}
Assert-RowadProtectedDirectory $directory
try { $summary=& (Join-Path $PSScriptRoot 'Manage-ProductionTls.ps1') -Operation Status }
catch { $summary=$null }
$record=ConvertTo-RowadCertificateStatus $summary ([DateTimeOffset]::UtcNow)
$body=($record.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join "`n"
$bytes=[Text.UTF8Encoding]::new($false).GetBytes($body+"`n")
if ($bytes.Length -gt 768) { throw 'Certificate status exceeds the reader bound.' }
$target=Join-Path $directory 'rowad-certificate-status.properties'
if (Test-Path -LiteralPath $target) { Assert-RowadProtectedFile $target }
$temporary=Join-Path $directory ('certificate-status.'+[guid]::NewGuid().ToString('N')+'.tmp')
try {
    $stream=[IO.FileStream]::new($temporary,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
    try { $stream.Write($bytes,0,$bytes.Length);$stream.Flush($true) } finally { $stream.Dispose() }
    Assert-RowadProtectedFile $temporary
    [IO.File]::Move($temporary,$target,$true)
    Assert-RowadProtectedFile $target
} finally {
    [Array]::Clear($bytes,0,$bytes.Length)
    if (Test-Path -LiteralPath $temporary -PathType Leaf) { Remove-Item -LiteralPath $temporary -Force }
}
Write-Output "Local certificate expiry status published: $($record.state). Served certificate and client trust remain separate."
