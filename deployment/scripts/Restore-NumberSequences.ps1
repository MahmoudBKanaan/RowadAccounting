# Sequence reconciliation for a separate, write-blocked restore database.
# Dot-source after common.ps1. This module never clears maintenance state.
$script:RowadNumberKinds = [ordered]@{
    order = @{ sequence = 'order_number_seq'; table = 'sales_order'; first = 0L }
    invoice = @{ sequence = 'invoice_number_seq'; table = 'invoice'; first = 1L }
    receipt = @{ sequence = 'receipt_number_seq'; table = 'receipt'; first = 1L }
    task = @{ sequence = 'task_number_seq'; table = 'production_task'; first = 1L }
}

function Invoke-RowadRestoreSql([string] $ContainerId, [string] $DatabaseName, [string] $Sql) {
    if ($ContainerId -notmatch '^[a-f0-9]{12,64}$' -or
        $DatabaseName -notmatch '^[a-z][a-z0-9_]{0,62}$') {
        throw 'Invalid restore database identity.'
    }
    $result = @(& docker exec -u postgres $ContainerId psql -X -A -t `
        -v ON_ERROR_STOP=1 -F '|' -d $DatabaseName -c $Sql)
    if ($LASTEXITCODE -ne 0) { throw 'تعذر فحص قاعدة الاستعادة؛ تبقى أرقام الإنشاء محظورة.' }
    return @($result)
}

function Get-RowadNumberState([string] $ContainerId, [string] $DatabaseName) {
    $states = [ordered]@{}
    foreach ($kind in $script:RowadNumberKinds.Keys) {
        $spec = $script:RowadNumberKinds[$kind]
        $seq = $spec.sequence
        $table = $spec.table
        $first = [long]$spec.first
        $contract = @(Invoke-RowadRestoreSql $ContainerId $DatabaseName `
            "SELECT count(*) FROM pg_sequences WHERE schemaname=current_schema() AND sequencename='$seq' AND data_type='bigint'::regtype AND start_value=$first AND min_value=$first AND max_value=99999999 AND increment_by=1 AND NOT cycle AND cache_size=1")
        if ($contract.Count -ne 1 -or $contract[0] -ne '1') {
            throw "Sequence contract differs for $kind; creation remains blocked."
        }
        $row = @(Invoke-RowadRestoreSql $ContainerId $DatabaseName `
            "SELECT s.last_value,s.is_called,COALESCE((SELECT max(number_value) FROM $table),$($first - 1)) FROM $seq s")
        if ($row.Count -ne 1) { throw "Sequence state unavailable for $kind." }
        $parts = $row[0] -split '\|'
        if ($parts.Count -ne 3 -or $parts[1] -notin @('t','f')) {
            throw "Sequence state malformed for $kind."
        }
        $last = 0L; $rowMax = 0L
        if (-not [long]::TryParse($parts[0], [ref]$last) -or
            -not [long]::TryParse($parts[2], [ref]$rowMax) -or
            $last -lt $first -or $last -gt 99999999 -or
            $rowMax -lt ($first - 1) -or $rowMax -gt 99999999) {
            throw "Sequence bounds invalid for $kind."
        }
        $allocated = if ($parts[1] -eq 't') { $last } else { $first - 1 }
        $states[$kind] = [ordered]@{
            sequenceAllocatedHighWater = $allocated
            rowHighWater = $rowMax
            effectiveHighWater = [math]::Max($allocated, $rowMax)
        }
    }
    return $states
}

function Assert-RowadRestoreTarget([string] $ContainerId, [switch] $DisposableTest) {
    $row = @(& docker inspect --format '{{ index .Config.Labels "com.docker.compose.project" }}|{{ index .Config.Labels "com.docker.compose.service" }}|{{ .State.Running }}' $ContainerId)
    if ($LASTEXITCODE -ne 0 -or $row.Count -ne 1 -or
        $row[0] -notmatch '^(rowad-restore-[a-z0-9-]{1,40})\|db\|true$') {
        throw 'Only a running, separate rowad-restore-* database container is allowed.'
    }
    $project = $Matches[1]
    if ($DisposableTest) {
        $marker = 'C:\RowadBuildCache\disposable\21-04-sequence-probe\ROWAD_DISPOSABLE_SEQUENCE_TEST.marker'
        if ($project -ne 'rowad-restore-sequence-test' -or
            -not (Test-Path -LiteralPath $marker -PathType Leaf) -or
            (Get-Content -LiteralPath $marker -Raw).Trim() -ne 'ROWAD_DISPOSABLE_SEQUENCE_TEST_V1') {
            throw 'The exact marked disposable restore project is required.'
        }
    } elseif ($project -eq 'rowad-restore-sequence-test') {
        throw 'Use the explicit disposable switch for the test restore project.'
    }
    $apps = @(& docker ps --filter "label=com.docker.compose.project=$project" `
        --filter 'label=com.docker.compose.service=app' --format '{{.ID}}')
    if ($LASTEXITCODE -ne 0 -or $apps.Count -ne 0) {
        throw 'The isolated restore app must be stopped before reconciling sequences.'
    }
    return $project
}

function Assert-RowadRestoreDecision([hashtable] $Decision, [string] $SnapshotId,
        [string] $CutoffUtc) {
    if ($Decision.schemaVersion -ne 1 -or $Decision.snapshotId -ne $SnapshotId -or
        $Decision.cutoffUtc -ne $CutoffUtc -or
        $Decision.mode -notin @('COMPLETE_EVIDENCE','MANUAL_RESERVATION') -or
        $Decision.approvedBy -notmatch '^[\p{L}0-9 ._@-]{3,100}$' -or
        [string]::IsNullOrWhiteSpace([string]$Decision.rationale) -or
        $Decision.rationale.Length -gt 1000) {
        throw 'Operator allocation decision is missing or does not identify this snapshot.'
    }
    $cutoff = [DateTimeOffset]::MinValue; $windowEnd = [DateTimeOffset]::MinValue
    if (-not [DateTimeOffset]::TryParse($CutoffUtc,
            [Globalization.CultureInfo]::InvariantCulture,
            [Globalization.DateTimeStyles]::AssumeUniversal -bor
            [Globalization.DateTimeStyles]::AdjustToUniversal, [ref]$cutoff) -or
        -not [DateTimeOffset]::TryParse([string]$Decision.unrecoverableWindowEndUtc,
            [Globalization.CultureInfo]::InvariantCulture,
            [Globalization.DateTimeStyles]::AssumeUniversal -bor
            [Globalization.DateTimeStyles]::AdjustToUniversal, [ref]$windowEnd) -or
        $windowEnd -lt $cutoff) {
        throw 'The unrecoverable time window is invalid.'
    }
    if ($Decision.reservedHighWater -isnot [System.Collections.IDictionary] -or
        $Decision.knownExternalHighWater -isnot [System.Collections.IDictionary] -or
        $Decision.evidenceReferences -isnot [System.Collections.IDictionary]) {
        throw 'All four number decisions and evidence references are required.'
    }
    foreach ($kind in $script:RowadNumberKinds.Keys) {
        $first = [long]$script:RowadNumberKinds[$kind].first
        if (-not $Decision.reservedHighWater.Contains($kind) -or
            $Decision.reservedHighWater[$kind] -isnot [long] -and
            $Decision.reservedHighWater[$kind] -isnot [int] -or
            [long]$Decision.reservedHighWater[$kind] -lt ($first - 1) -or
            [long]$Decision.reservedHighWater[$kind] -gt 99999999) {
            throw "Explicit reserved high-water mark missing or invalid for $kind."
        }
        if ($Decision.mode -eq 'COMPLETE_EVIDENCE' -and
            (-not $Decision.knownExternalHighWater.Contains($kind) -or
             $Decision.knownExternalHighWater[$kind] -isnot [long] -and
             $Decision.knownExternalHighWater[$kind] -isnot [int])) {
            throw "Complete evidence must name an external high-water mark for $kind."
        }
    }
    if ($Decision.mode -eq 'MANUAL_RESERVATION' -and
        $Decision.rationale.Length -lt 20) {
        throw 'Manual reservation requires a concrete operator rationale.'
    }
}
