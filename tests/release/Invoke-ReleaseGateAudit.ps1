[CmdletBinding()]
param(
    [string] $Repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..')),
    [string] $ProgressPath,
    [string] $CriteriaPath,
    [string] $GatePath,
    [string] $CandidateManifestPath,
    [string] $KnowledgeBasePath,
    [string] $OutputPath
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../../deployment/scripts/Release-TestEvidence.ps1')
if (-not $ProgressPath) { $ProgressPath = Join-Path $Repo 'docs/progress.txt' }
if (-not $CriteriaPath) { $CriteriaPath = Join-Path $Repo 'tests/evidence/RELEASE-UNASSIGNED/criteria.tsv' }
if (-not $GatePath) { $GatePath = Join-Path $Repo 'docs/release-gate.txt' }
if (-not $KnowledgeBasePath) { $KnowledgeBasePath = Join-Path $Repo 'docs/KNOWLEDGE_BASE.md' }

$failures = [Collections.Generic.List[string]]::new()
$expected = @((1..68 | ForEach-Object { 'AT{0:D2}' -f $_ }) +
    (1..15 | ForEach-Object { 'NFR{0:D2}' -f $_ }))
$kbIds = if (Test-Path -LiteralPath $KnowledgeBasePath -PathType Leaf) {
    @(Get-Content -LiteralPath $KnowledgeBasePath | ForEach-Object {
        if ($_ -match '^\|\s*((?:AT|NFR)\d{2})\s*\|') { $Matches[1] }
    })
} else { @() }
if ($kbIds.Count -ne $expected.Count -or
    @($kbIds | Select-Object -Unique).Count -ne $expected.Count -or
    @($expected | Where-Object { $_ -notin $kbIds }).Count -ne 0) {
    $failures.Add('Knowledge base must define all 68 AT and 15 NFR current acceptance criteria exactly once.')
}
if (-not $CandidateManifestPath) {
    $failures.Add('No exact final candidate manifest was supplied.')
} elseif (-not (Test-Path -LiteralPath $CandidateManifestPath -PathType Leaf)) {
    $failures.Add("Candidate manifest missing: $CandidateManifestPath")
} else {
    $candidate = Get-Content -LiteralPath $CandidateManifestPath -Raw | ConvertFrom-Json -AsHashtable
    if ($candidate.status -ne 'FINAL_PENDING_APPROVAL' -or
        $candidate.source.workingTreeClean -ne $true -or
        @($candidate.missingFinal).Count -ne 0) {
        $failures.Add('Candidate is not a clean, complete final-format package.')
    }
    $appImage = @($candidate.images | Where-Object service -eq 'app')
    $webImage = @($candidate.images | Where-Object service -eq 'web')
    $versions = @($candidate.requiredInventory | ForEach-Object {
        if ($_ -match '^inventory/backend/src/main/resources/db/migration/V(\d+)__') { [int]$Matches[1] }
    })
    if ($appImage.Count -ne 1 -or $webImage.Count -ne 1 -or $versions.Count -eq 0) {
        $failures.Add('Candidate lacks app/web image identities or schema inventory.')
    } else {
        $candidateSchema = ($versions | Measure-Object -Maximum).Maximum.ToString()
    }
    try {
        if ($candidate.testGate.schemaVersion -ne 1 -or $candidate.testGate.path -ne 'evidence/complete-test-gate/qualification.json') {
            throw 'Missing complete test gate reference.'
        }
        $bundleRoot = [IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($CandidateManifestPath))
        $testEvidence = Resolve-ReleaseEvidenceFile $bundleRoot $candidate.testGate.path
        if ((Get-ReleaseEvidenceHash $testEvidence) -ne $candidate.testGate.sha256) { throw 'Qualification checksum differs.' }
        $null = Assert-CompleteReleaseTestEvidence ([IO.Path]::GetDirectoryName($testEvidence)) $candidate
    } catch { $failures.Add('Complete release branch/tag test gate failed: ' + $_.Exception.Message) }
}
foreach ($path in @($ProgressPath, $CriteriaPath, $GatePath)) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        $failures.Add("Missing gate input: $path")
    }
}
if (@(@($ProgressPath, $CriteriaPath, $GatePath) |
        Where-Object { -not (Test-Path -LiteralPath $_ -PathType Leaf) }).Count -eq 0) {
    $progress = @(Get-Content -LiteralPath $ProgressPath | ForEach-Object {
        if ($_ -match '^\s*(\d{2})\.(\d{2})\s+\[([^\]]+)\]') {
            [pscustomobject]@{ Section = [int]$Matches[1]; Id = "$($Matches[1]).$($Matches[2])"; Status = $Matches[3] }
        }
    })
    if ($progress.Count -eq 0) { $failures.Add('Progress inventory contains no numbered items.') }
    # Historical progress flags are informational, not current feature demands.
    # Current acceptance and sign-offs below determine the release result.

    $criteria = @(Import-Csv -LiteralPath $CriteriaPath -Delimiter "`t")
    foreach ($id in $expected) {
        $rows = @($criteria | Where-Object criterion_id -eq $id)
        if ($rows.Count -ne 1) {
            $failures.Add("Acceptance ledger must contain exactly one $id row.")
        } elseif ($rows[0].result -ne 'PASS' -or
            [string]::IsNullOrWhiteSpace($rows[0].evidence_path) -or
            [string]::IsNullOrWhiteSpace($rows[0].release_commit) -or
            [string]::IsNullOrWhiteSpace($rows[0].host) -or
            [string]::IsNullOrWhiteSpace($rows[0].app_image_digest) -or
            [string]::IsNullOrWhiteSpace($rows[0].web_image_digest) -or
            [string]::IsNullOrWhiteSpace($rows[0].schema_version)) {
            $failures.Add("Acceptance criterion $id lacks a release-bound PASS and evidence.")
        } elseif ($candidate -and $appImage.Count -eq 1 -and $webImage.Count -eq 1 -and $versions.Count -gt 0 -and
            ($rows[0].release_commit -ne $candidate.source.commit -or
             $rows[0].app_image_digest -ne $appImage[0].pinnedReference -or
             $rows[0].web_image_digest -ne $webImage[0].pinnedReference -or
             $rows[0].schema_version -ne $candidateSchema)) {
            $failures.Add("Acceptance criterion $id belongs to a different candidate.")
        } else {
            $relativeEvidence = [string]$rows[0].evidence_path
            $evidence = [IO.Path]::GetFullPath((Join-Path $Repo $relativeEvidence))
            $prefix = [IO.Path]::GetFullPath($Repo).TrimEnd('\') + '\'
            if (-not $evidence.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase) -or
                -not (Test-Path -LiteralPath $evidence -PathType Leaf)) {
                $failures.Add("Acceptance criterion $id lacks a local evidence file.")
            }
        }
    }
    foreach ($row in $criteria | Where-Object { $_.criterion_id -notin $expected }) {
        $failures.Add("Unknown acceptance criterion: $($row.criterion_id)")
    }

    $gate = Get-Content -LiteralPath $GatePath -Raw
    if ($gate -notmatch '(?m)^Overall status:\s*APPROVED\s*$') {
        $failures.Add('Release gate does not say Overall status: APPROVED.')
    }
    if ($gate -match '(?m)^\s*\[(?!PASS\])[^\]]+\]') {
        $failures.Add('Release gate contains a requirement or sign-off other than PASS.')
    }
}

$audit = [ordered]@{
    schemaVersion = 2
    auditedAtUtc = (Get-Date).ToUniversalTime().ToString('o')
    result = if ($failures.Count -eq 0) { 'PASS' } else { 'BLOCKED' }
    openProgressItems = if ($progress) { @($progress | Where-Object { $_.Section -le 21 -and $_.Status -ne 'x' }).Count } else { $null }
    acceptanceRows = if ($criteria) { $criteria.Count } else { $null }
    expectedAcceptanceRows = $expected.Count
    progressIsHistorical = $true
    candidateReleaseId = if ($candidate) { $candidate.releaseId } else { $null }
    failures = @($failures)
}
$json = $audit | ConvertTo-Json -Depth 5
if ($OutputPath) { Set-Content -LiteralPath $OutputPath -Value $json -Encoding utf8 }
Write-Output $json
if ($failures.Count -ne 0) { exit 1 }
