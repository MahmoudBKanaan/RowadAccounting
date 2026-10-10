[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$kb = Join-Path $root 'docs/KNOWLEDGE_BASE.md'
$matrix = Join-Path $root 'tests/acceptance-matrix.txt'
# The legacy 65-row TSV remains historical; it cannot qualify the current matrix.

$source = @{}
foreach ($line in [IO.File]::ReadAllLines($kb, [Text.Encoding]::UTF8)) {
    if ($line -match '^\|\s*((?:AT|NFR)\d{2})\s*\|\s*(.*?)\s*\|$') {
        if ($source.ContainsKey($Matches[1])) { throw "Duplicate KB ID: $($Matches[1])" }
        $source[$Matches[1]] = $Matches[2]
    }
}
$expected = @(1..68 | ForEach-Object { 'AT{0:D2}' -f $_ }) +
            @(1..15 | ForEach-Object { 'NFR{0:D2}' -f $_ })
if ($source.Count -ne 83) { throw "KB has $($source.Count) source checks, expected 83." }

$found = @{}
foreach ($line in [IO.File]::ReadAllLines($matrix, [Text.Encoding]::UTF8)) {
    if ($line -notmatch '^((?:AT|NFR)\d{2}) \| ') { continue }
    $parts = $line -split ' \| ', 5
    $id = $parts[0]
    if ($parts.Count -ne 5 -or $found.ContainsKey($id)) { throw "Malformed or duplicate matrix row: $id" }
    if (-not $source.ContainsKey($id) -or $parts[1] -cne $source[$id]) {
        throw "Source wording differs from KB: $id"
    }
    if ([string]::IsNullOrWhiteSpace($parts[2]) -or
        [string]::IsNullOrWhiteSpace($parts[3])) {
        throw "No execution asset or procedure: $id"
    }
    if ($parts[4] -ne 'NOT RUN') { throw "Unqualified candidate must remain NOT RUN: $id" }
    $found[$id] = $true
}
foreach ($id in $expected) {
    if (-not $found.ContainsKey($id)) { throw "Missing matrix check: $id" }
}
if ($found.Count -ne 83) { throw "Matrix has $($found.Count) checks, expected 83." }
Write-Host 'PASS: all 68 AT and 15 NFR outcomes match the adopted KB; each has an asset/procedure and remains NOT RUN. Historical TSV is separate; this is documentation validation, not executed production acceptance.'
