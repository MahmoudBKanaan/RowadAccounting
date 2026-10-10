# Test-only contract. Inputs are the hash-verified candidate source inventory.
function Get-RowadQualificationMigrationVersion([object[]] $Inputs) {
    $versions = @($Inputs | Where-Object {
        $_.relative -like 'backend/src/main/resources/db/migration/V*'
    } | ForEach-Object {
        if ([string]$_.relative -cnotmatch '^backend/src/main/resources/db/migration/V([1-9][0-9]*)__[^/]+\.sql$') {
            throw 'Unsupported candidate migration filename.'
        }
        [int]$Matches[1]
    } | Sort-Object)
    if ($versions.Count -eq 0) { throw 'Candidate migration inventory is empty.' }
    for ($index = 0; $index -lt $versions.Count; $index++) {
        if ($versions[$index] -ne $index + 1) {
            throw 'Candidate migration versions must be unique and contiguous from V1.'
        }
    }
    return [string]$versions[-1]
}
