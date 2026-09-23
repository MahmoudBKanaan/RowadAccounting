[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$audit = Join-Path $PSScriptRoot 'Invoke-ReleaseGateAudit.ps1'
$scratch = Join-Path $env:TEMP ('rowad-release-audit-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $scratch | Out-Null
try {
    $progress = Join-Path $scratch 'progress.txt'
    $criteria = Join-Path $scratch 'criteria.tsv'
    $gate = Join-Path $scratch 'gate.txt'
    $manifest = Join-Path $scratch 'manifest.json'
    Set-Content -LiteralPath $progress -Value '00.01 [x] Complete'
    Set-Content -LiteralPath $gate -Value @('  [PASS] All gates', 'Overall status: APPROVED')
    @{
        releaseId = 'fixture-final'
        status = 'FINAL_PENDING_APPROVAL'
        source = @{ commit = 'abc123'; workingTreeClean = $true }
        missingFinal = @()
        images = @(
            @{ service = 'app'; pinnedReference = 'app@sha256:abc' },
            @{ service = 'web'; pinnedReference = 'web@sha256:def' })
        requiredInventory = @('inventory/backend/src/main/resources/db/migration/V21__schema.sql')
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $manifest
    $rows = [Collections.Generic.List[string]]::new()
    $rows.Add("criterion_id`trelease_commit`tapp_image_digest`tweb_image_digest`tschema_version`thost`tresult`tevidence_path")
    $evidenceDir = Join-Path $scratch 'evidence'
    New-Item -ItemType Directory -Path $evidenceDir | Out-Null
    foreach ($id in @((1..50 | ForEach-Object { 'AT{0:D2}' -f $_ }) +
            (1..15 | ForEach-Object { 'NFR{0:D2}' -f $_ }))) {
        $evidencePath = Join-Path $evidenceDir "$id.json"
        Set-Content -LiteralPath $evidencePath -Value '{}'
        $rows.Add("$id`tabc123`tapp@sha256:abc`tweb@sha256:def`t21`ttest-host`tPASS`tevidence/$id.json")
    }
    Set-Content -LiteralPath $criteria -Value $rows
    $args = @('-Repo', $scratch, '-ProgressPath', $progress, '-CriteriaPath', $criteria, '-GatePath', $gate,
        '-CandidateManifestPath', $manifest)
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or $result.result -ne 'PASS' -or $result.acceptanceRows -ne 65) {
        throw 'Complete fixture was not accepted.'
    }
    Add-Content -LiteralPath $progress -Value '21.08 [~] Open'
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -eq 0 -or $result.result -ne 'BLOCKED' -or
        @($result.failures | Where-Object { $_ -match '21.08' }).Count -ne 1) {
        throw 'Open integration item was accepted.'
    }
    Set-Content -LiteralPath $progress -Value '00.01 [x] Complete'
    $rows[1] = "AT01`tabc123`tapp@sha256:abc`tweb@sha256:def`t21`ttest-host`tUNRUN`t"
    Set-Content -LiteralPath $criteria -Value $rows
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -eq 0 -or
        @($result.failures | Where-Object { $_ -match 'AT01' }).Count -ne 1) {
        throw 'Unrun acceptance criterion was accepted.'
    }
    $rows[1] = "AT01`tabc123`tapp@sha256:other`tweb@sha256:def`t21`ttest-host`tPASS`tevidence/AT01.json"
    Set-Content -LiteralPath $criteria -Value $rows
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -eq 0 -or
        @($result.failures | Where-Object { $_ -match 'AT01 belongs to a different candidate' }).Count -ne 1) {
        throw 'Evidence from another candidate was accepted.'
    }
    Write-Output 'PASS release audit accepts complete fixture and rejects open criteria/items.'
} finally {
    if (Test-Path -LiteralPath $scratch) { Remove-Item -LiteralPath $scratch -Recurse -Force }
}
