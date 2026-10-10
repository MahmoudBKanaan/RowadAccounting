function Read-RowadBackupCommand([string] $Path, [DateTimeOffset] $Now = [DateTimeOffset]::UtcNow,
        [string[]] $AllowedActions = @('BACKUP','RESTORE_VERIFY')) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf) -or
        (Get-Item -LiteralPath $Path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint -or
        (Get-Item -LiteralPath $Path).Length -gt 512) {
        throw 'Backup command request is missing, linked or oversized.'
    }
    $fields = @{}
    foreach ($line in [IO.File]::ReadAllLines($Path, [Text.Encoding]::UTF8)) {
        if ($line -notmatch '^([A-Za-z][A-Za-z0-9]*)=([^=\r\n]+)$' -or
            $Matches[1] -notin @('schemaVersion','requestId','action','requestedAtUtc') -or
            $fields.ContainsKey($Matches[1])) { throw 'Backup command request is malformed.' }
        $fields[$Matches[1]] = $Matches[2]
    }
    $requestId = [guid]::Empty
    $requestedAt = [DateTimeOffset]::MinValue
    if ($fields.Count -ne 4 -or $fields.schemaVersion -ne '1' -or
        -not [guid]::TryParseExact([string]$fields.requestId, 'D', [ref]$requestId) -or
        $fields.action -notin $AllowedActions -or
        -not [DateTimeOffset]::TryParse([string]$fields.requestedAtUtc,
            [Globalization.CultureInfo]::InvariantCulture,
            [Globalization.DateTimeStyles]::AssumeUniversal, [ref]$requestedAt) -or
        $requestedAt -gt $Now.AddMinutes(2) -or $requestedAt -lt $Now.AddHours(-24)) {
        throw 'Backup command fields or age are invalid.'
    }
    return [pscustomobject]@{ id = $requestId.ToString('D'); action = [string]$fields.action }
}
