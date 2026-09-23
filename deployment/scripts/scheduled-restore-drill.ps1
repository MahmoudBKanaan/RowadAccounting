[CmdletBinding()]
param([Parameter(Mandatory)] [string] $ConfigPath)

$ErrorActionPreference = 'Stop'
try {
    $zone = [TimeZoneInfo]::FindSystemTimeZoneById('Arab Standard Time')
    $local = [TimeZoneInfo]::ConvertTime([DateTimeOffset]::UtcNow, $zone)
    if ($local.Day -ne 1) { exit 0 }
    $drill = Join-Path $PSScriptRoot 'restore-drill.ps1'
    if (-not (Test-Path -LiteralPath $drill -PathType Leaf)) {
        throw 'A tested full restore-drill implementation is not installed.'
    }
    & (Join-Path $PSHOME 'pwsh.exe') -NoProfile -File $drill -ConfigPath $ConfigPath
    if ($LASTEXITCODE -ne 0) { throw 'The monthly full restore drill failed.' }
} catch {
    [Console]::Error.WriteLine("فشل تمرين الاستعادة الشهري: $($_.Exception.Message)")
    exit 1
}
