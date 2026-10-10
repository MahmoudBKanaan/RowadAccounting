[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$audit = Join-Path $PSScriptRoot 'Invoke-ReleaseGateAudit.ps1'
. (Join-Path $repo 'deployment/scripts/Release-TestEvidence.ps1')
$scratch = Join-Path $env:TEMP ('rowad-release-audit-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $scratch | Out-Null
try {
    $progress = Join-Path $scratch 'progress.txt'
    $criteria = Join-Path $scratch 'criteria.tsv'
    $gate = Join-Path $scratch 'gate.txt'
    $manifest = Join-Path $scratch 'manifest.json'
    $kb = Join-Path $scratch 'KNOWLEDGE_BASE.md'
    Copy-Item -LiteralPath (Join-Path $repo 'docs/KNOWLEDGE_BASE.md') -Destination $kb
    Set-Content -LiteralPath $progress -Value '00.01 [x] Complete'
    Set-Content -LiteralPath $gate -Value @('  [PASS] All gates', 'Overall status: APPROVED')
    @{
        releaseId = 'fixture-final'
        status = 'FINAL_PENDING_APPROVAL'
        source = @{ commit = 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'; workingTreeClean = $true }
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
    foreach ($id in @((1..68 | ForEach-Object { 'AT{0:D2}' -f $_ }) +
            (1..15 | ForEach-Object { 'NFR{0:D2}' -f $_ }))) {
        $evidencePath = Join-Path $evidenceDir "$id.json"
        Set-Content -LiteralPath $evidencePath -Value '{}'
        $rows.Add("$id`taaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa`tapp@sha256:abc`tweb@sha256:def`t21`ttest-host`tPASS`tevidence/$id.json")
    }
    Set-Content -LiteralPath $criteria -Value $rows
    # Synthetic complete-gate evidence exercises the audit contract; no release is qualified.
    $candidate = Get-Content -LiteralPath $manifest -Raw | ConvertFrom-Json -AsHashtable
    $candidate.source.releaseRef = 'refs/tags/audit-fixture'
    $candidate.source.knowledgeBaseSha256 = Get-ReleaseEvidenceHash $kb
    foreach($image in $candidate.images){$image.imageId='sha256:'+('d'*64);$image.archiveSha256='e'*64}
    foreach($name in @('db','maintenance')){$candidate.images+=@(@{service=$name;imageId=('sha256:'+('d'*64));archiveSha256=('e'*64);pinnedReference=($name+'@sha256:'+('d'*64))})}
    $proofRoot=Join-Path $scratch 'evidence/complete-test-gate'
    New-Item -ItemType Directory -Path $proofRoot -Force|Out-Null
    Set-Content -LiteralPath (Join-Path $proofRoot 'source-inputs.json') -Value '[]'
    Set-Content -LiteralPath (Join-Path $proofRoot 'command.log') -Value 'SYNTHETIC AUDIT FIXTURE ONLY'
    New-Item -ItemType Directory -Path (Join-Path $proofRoot 'results')|Out-Null
    @{result='PASS';backendClasses=1;browserCases=1;missingBackendClasses=@();uncovered=@();failed=@()}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $proofRoot 'results/test-coverage.json')
    $proofFiles=@(foreach($name in @('source-inputs.json','command.log','results/test-coverage.json')){$f=Join-Path $proofRoot $name;@{path=$name;bytes=(Get-Item -LiteralPath $f).Length;sha256=Get-ReleaseEvidenceHash $f}})
    $proof=@{schemaVersion=1;result='PASS';source=@{commit=$candidate.source.commit;tree=('b'*40);ref=$candidate.source.releaseRef;refCommit=$candidate.source.commit;knowledgeBaseSha256=$candidate.source.knowledgeBaseSha256;workingTreeClean=$true;unchanged=$true;manifestSha256=$proofFiles[0].sha256};environment=@{os='Windows fixture';powershell='7.6.5';java='21.0.12.1';node='v24.19.0';npm='11.17.0';postgres='PostgreSQL 17.11';maven='Apache Maven 3.9.16';docker='fixture Docker';restic='fixture restic';edge='fixture browser';chromium='fixture browser'};images=$candidate.images;files=$proofFiles;steps=@(Get-CompleteReleaseTestNames|ForEach-Object{@{name=$_;result='PASS';exitCode=0;command=@('pwsh','fixture.ps1');workingDirectory=$scratch;log='command.log';startedAtUtc='2026-10-05T00:00:00Z';completedAtUtc='2026-10-05T00:01:00Z'}})}
    $proofPath=Join-Path $proofRoot 'qualification.json'
    $proof|ConvertTo-Json -Depth 15|Set-Content -LiteralPath $proofPath
    $candidate.testGate=@{schemaVersion=1;path='evidence/complete-test-gate/qualification.json';sha256=Get-ReleaseEvidenceHash $proofPath}
    $candidate|ConvertTo-Json -Depth 12|Set-Content -LiteralPath $manifest
    $args = @('-Repo', $scratch, '-ProgressPath', $progress, '-CriteriaPath', $criteria, '-GatePath', $gate,
        '-CandidateManifestPath', $manifest, '-KnowledgeBasePath', $kb)
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or $result.result -ne 'PASS' -or $result.acceptanceRows -ne 83 -or $result.expectedAcceptanceRows -ne 83) {
        throw 'Complete fixture was not accepted.'
    }
    $savedGate = $candidate.testGate
    $candidate.Remove('testGate')
    $candidate|ConvertTo-Json -Depth 12|Set-Content -LiteralPath $manifest
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -eq 0 -or @($result.failures|Where-Object {$_ -match 'Complete release branch/tag test gate failed'}).Count -ne 1) { throw 'Final audit accepted missing complete test gate.' }
    $candidate.testGate=$savedGate
    $candidate|ConvertTo-Json -Depth 12|Set-Content -LiteralPath $manifest
    Add-Content -LiteralPath (Join-Path $proofRoot 'command.log') -Value 'tampered'
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -eq 0 -or @($result.failures|Where-Object {$_ -match 'Complete release branch/tag test gate failed'}).Count -ne 1) { throw 'Final audit accepted tampered command evidence.' }
    Set-Content -LiteralPath (Join-Path $proofRoot 'command.log') -Value 'SYNTHETIC AUDIT FIXTURE ONLY'
    Add-Content -LiteralPath $progress -Value '21.08 [~] Open'
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or $result.result -ne 'PASS') {
        throw 'Historical progress flags were imposed as current feature demands.'
    }
    Set-Content -LiteralPath $progress -Value '00.01 [x] Complete'
    $currentRows = @($rows)
    Set-Content -LiteralPath $criteria -Value @($rows | Where-Object { $_ -notmatch '^AT(?:5[1-9]|6[0-8])\t' })
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -eq 0 -or $result.result -ne 'BLOCKED' -or $result.acceptanceRows -ne 65 -or
        @($result.failures | Where-Object { $_ -match 'exactly one AT' }).Count -ne 18) {
        throw 'Historical incomplete 65-row evidence was accepted.'
    }
    Set-Content -LiteralPath $criteria -Value $currentRows
    Add-Content -LiteralPath $criteria -Value $currentRows[1]
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -eq 0 -or @($result.failures | Where-Object { $_ -match 'exactly one AT01' }).Count -ne 1) { throw 'Duplicate evidence was accepted.' }
    $rows[1] = "AT01`taaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa`tapp@sha256:abc`tweb@sha256:def`t21`ttest-host`tUNRUN`t"
    Set-Content -LiteralPath $criteria -Value $rows
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -eq 0 -or
        @($result.failures | Where-Object { $_ -match 'AT01' }).Count -ne 1) {
        throw 'Unrun acceptance criterion was accepted.'
    }
    $rows[1] = "AT01`taaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa`tapp@sha256:other`tweb@sha256:def`t21`ttest-host`tPASS`tevidence/AT01.json"
    Set-Content -LiteralPath $criteria -Value $rows
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -eq 0 -or
        @($result.failures | Where-Object { $_ -match 'AT01 belongs to a different candidate' }).Count -ne 1) {
        throw 'Evidence from another candidate was accepted.'
    }
    $rows[1] = $currentRows[1]
    Set-Content -LiteralPath $criteria -Value $rows
    Remove-Item -LiteralPath (Join-Path $evidenceDir 'AT68.json')
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -eq 0 -or @($result.failures | Where-Object { $_ -match 'AT68 lacks a local evidence' }).Count -ne 1) { throw 'Missing added-criterion evidence was accepted.' }
    Set-Content -LiteralPath (Join-Path $evidenceDir 'AT68.json') -Value '{}'
    Set-Content -LiteralPath $kb -Value '| AT01 | Incomplete KB |'
    $result = & pwsh -NoProfile -File $audit @args | ConvertFrom-Json
    if ($LASTEXITCODE -eq 0 -or @($result.failures | Where-Object { $_ -match 'Knowledge base must define' }).Count -ne 1) { throw 'Incomplete KB baseline was accepted.' }
    Write-Output 'PASS ten release audit cases: complete 83-row fixture, complete-gate presence/integrity, historical-progress independence, 65-row/duplicate/NOT RUN/foreign-candidate/missing-evidence/incomplete-KB rejection.'
} finally {
    $resolvedScratch=[IO.Path]::GetFullPath($scratch)
    $tempPrefix=[IO.Path]::GetFullPath($env:TEMP).TrimEnd('\')+'\'
    if (-not $resolvedScratch.StartsWith($tempPrefix,[StringComparison]::OrdinalIgnoreCase) -or [IO.Path]::GetFileName($resolvedScratch) -notmatch '^rowad-release-audit-[a-f0-9]{32}$') { throw 'Unsafe audit fixture cleanup target.' }
    if (Test-Path -LiteralPath $resolvedScratch) { Remove-Item -LiteralPath $resolvedScratch -Recurse -Force }
}
