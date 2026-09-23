[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$kb = Join-Path $root 'docs/KNOWLEDGE_BASE.md'
$matrix = Join-Path $root 'tests/acceptance-matrix.txt'
$ledger = Join-Path $root 'tests/evidence/RELEASE-UNASSIGNED/criteria.tsv'

$source = @{}
foreach ($line in [IO.File]::ReadAllLines($kb, [Text.Encoding]::UTF8)) {
    if ($line -match '^\|\s*((?:AT|NFR)\d{2})\s*\|\s*(.*?)\s*\|$') {
        if ($source.ContainsKey($Matches[1])) { throw "Duplicate KB ID: $($Matches[1])" }
        $source[$Matches[1]] = $Matches[2]
    }
}
$expected = @(1..50 | ForEach-Object { 'AT{0:D2}' -f $_ }) +
            @(1..15 | ForEach-Object { 'NFR{0:D2}' -f $_ })
if ($source.Count -ne 65) { throw "KB has $($source.Count) source checks, expected 65." }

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
    if ($parts[4] -ne 'UNRUN') { throw "Template must remain UNRUN: $id" }
    $found[$id] = $true
}
foreach ($id in $expected) {
    if (-not $found.ContainsKey($id)) { throw "Missing matrix check: $id" }
}
if ($found.Count -ne 65) { throw "Matrix has $($found.Count) checks, expected 65." }

$ledgerLines = [IO.File]::ReadAllLines($ledger, [Text.Encoding]::UTF8)
if ($ledgerLines.Count -ne 66) { throw "Ledger has $($ledgerLines.Count - 1) checks, expected 65." }
$ledgerIds = @{}
foreach ($line in $ledgerLines | Select-Object -Skip 1) {
    $cells = $line.Split([char]9)
    if ($cells.Count -ne 11 -or -not $found.ContainsKey($cells[0]) -or
        $ledgerIds.ContainsKey($cells[0])) {
        throw "Malformed, unknown or duplicate ledger row: $line"
    }
    if ($cells[8] -ne 'UNRUN' -or -not [string]::IsNullOrWhiteSpace($cells[9])) {
        throw "Unassigned ledger must not claim execution: $($cells[0])"
    }
    $ledgerIds[$cells[0]] = $true
}
Write-Host 'PASS: all 50 AT and 15 NFR outcomes match the KB exactly; each has a procedure and unrun evidence row.'
