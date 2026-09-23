$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot '../../deployment/scripts/Update-Preflight.ps1')

$base = 'C:\RowadBuildCache\disposable\21-07-update-tests'
$case = Join-Path $base ([guid]::NewGuid().ToString('N'))
if (-not $case.StartsWith($base + '\', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Unsafe disposable update test path.'
}
[void](New-Item -ItemType Directory -Path $case -Force)
$marker = Join-Path $case 'ROWAD_DISPOSABLE_UPDATE_TEST.marker'
[IO.File]::WriteAllText($marker, 'ROWAD_DISPOSABLE_UPDATE_TEST_V1')

function New-FixtureBundle([string] $Name, [string] $MigrationOne,
        [string] $KnowledgeBase, [char] $DatabaseImage, [switch] $ExtraMigration,
        [string] $ExtraMigrationName = 'V002__addition.sql') {
    $root = Join-Path $case $Name
    [void](New-Item -ItemType Directory -Path $root)
    $contents = [ordered]@{
        'inventory/docs/KNOWLEDGE_BASE.md' = $KnowledgeBase
        'inventory/backend/src/main/resources/db/migration/V001__baseline.sql' = $MigrationOne
    }
    if ($ExtraMigration) {
        $contents["inventory/backend/src/main/resources/db/migration/$ExtraMigrationName"] = 'CREATE TABLE update_probe(id bigint);'
    }
    foreach ($service in @('app','web','db','maintenance')) {
        $contents["images/$service.tar"] = "fixture archive $Name $service"
    }
    $artifacts = @()
    foreach ($entry in $contents.GetEnumerator()) {
        $path = Join-Path $root ($entry.Key.Replace('/','\'))
        [void](New-Item -ItemType Directory -Path (Split-Path -Parent $path) -Force)
        [IO.File]::WriteAllText($path, [string]$entry.Value)
        $artifacts += @{ path = $entry.Key; bytes = (Get-Item -LiteralPath $path).Length
            sha256 = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() }
    }
    $images = @()
    foreach ($service in @('app','web','db','maintenance')) {
        $archive = @($artifacts | Where-Object path -eq "images/$service.tar")[0]
        $digit = if ($service -eq 'db') { $DatabaseImage } else {
            @{ app = 'a'; web = 'b'; maintenance = 'c' }[$service]
        }
        $identity = 'sha256:' + ([string]$digit * 64)
        $images += @{ service = $service; imageId = $identity
            pinnedReference = "rowad/$service@$identity"; platform = 'linux/amd64'
            archive = $archive.path; archiveSha256 = $archive.sha256; archiveBytes = $archive.bytes }
    }
    $manifest = @{ manifestVersion = 2; status = 'FINAL_PENDING_APPROVAL'
        releaseId = $Name; targetPlatform = 'linux/amd64'; missingFinal = @()
        businessDataIncluded = $false; productionSecretsIncluded = $false; dataBackup = $false
        images = $images; artifacts = $artifacts; requiredInventory = @($contents.Keys) }
    [IO.File]::WriteAllText((Join-Path $root 'manifest.json'),
        ($manifest | ConvertTo-Json -Depth 12))
    return $root
}
function Assert-Rejected([scriptblock] $Check, [string] $Name) {
    try { & $Check | Out-Null }
    catch { Write-Output "PASS rejected $Name"; return }
    throw "Unsafe update condition accepted: $Name"
}

try {
    $oldPath = New-FixtureBundle -Name 'release-old' -MigrationOne 'CREATE TABLE original(id bigint);' `
        -KnowledgeBase 'frozen KB' -DatabaseImage 'd'
    $newPath = New-FixtureBundle -Name 'release-new' -MigrationOne 'CREATE TABLE original(id bigint);' `
        -KnowledgeBase 'frozen KB' -DatabaseImage 'd' -ExtraMigration
    $old = Get-RowadVerifiedUpdateBundle $oldPath
    $new = Get-RowadVerifiedUpdateBundle $newPath
    $pair = Assert-RowadUpdatePair $old $new
    if ($pair.ExistingMigrationCount -ne 1 -or $pair.CandidateMigrationCount -ne 2) {
        throw 'Valid append-only migration pair was not recognized.'
    }
    Write-Output 'PASS verified old/new bundle pair and append-only migration'

    $changed = New-FixtureBundle -Name 'release-changed' -MigrationOne 'DROP TABLE original;' `
        -KnowledgeBase 'frozen KB' -DatabaseImage 'd'
    Assert-Rejected { Assert-RowadUpdatePair $old (Get-RowadVerifiedUpdateBundle $changed) } 'released migration change'
    $outOfOrder = New-FixtureBundle -Name 'release-out-of-order' -MigrationOne 'CREATE TABLE original(id bigint);' -KnowledgeBase 'frozen KB' -DatabaseImage 'd' -ExtraMigration -ExtraMigrationName 'V000__late_backfill.sql'
    Assert-Rejected { Assert-RowadUpdatePair $old (Get-RowadVerifiedUpdateBundle $outOfOrder) } 'out-of-order migration'
    $newDb = New-FixtureBundle -Name 'release-db-change' -MigrationOne 'CREATE TABLE original(id bigint);' `
        -KnowledgeBase 'frozen KB' -DatabaseImage 'e'
    Assert-Rejected { Assert-RowadUpdatePair $old (Get-RowadVerifiedUpdateBundle $newDb) } 'PostgreSQL image change'
    $changedKb = New-FixtureBundle -Name 'release-kb-change' -MigrationOne 'CREATE TABLE original(id bigint);' `
        -KnowledgeBase 'different KB' -DatabaseImage 'd'
    Assert-Rejected { Assert-RowadUpdatePair $old (Get-RowadVerifiedUpdateBundle $changedKb) } 'frozen KB change'
    [IO.File]::AppendAllText((Join-Path $newPath 'images/app.tar'), 'tamper')
    Assert-Rejected { Get-RowadVerifiedUpdateBundle $newPath } 'tampered image archive'
    Assert-Rejected { & (Join-Path $PSScriptRoot '../../deployment/scripts/update.ps1') `
        -ConfigPath 'C:\missing-update-config.json' -Action Apply } 'production activation request'
    Write-Output 'PASS 21.07 disposable preflight safety tests; no Docker or production state touched'
} finally {
    if ($case.StartsWith($base + '\', [StringComparison]::OrdinalIgnoreCase) -and
        (Test-Path -LiteralPath $marker -PathType Leaf) -and
        (Get-Content -LiteralPath $marker -Raw) -ceq 'ROWAD_DISPOSABLE_UPDATE_TEST_V1') {
        Remove-Item -LiteralPath $case -Recurse -Force
    }
}
