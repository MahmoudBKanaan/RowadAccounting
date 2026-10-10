[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $ConfigPath,
    [ValidateSet('PreflightOnly','StageImages','Apply')] [string] $Action = 'PreflightOnly'
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'Backup-Preflight.ps1')
. (Join-Path $PSScriptRoot 'Update-Preflight.ps1')

# There is no tested atomic cutover/restore-to-new-volume implementation yet.
# An activation request must fail before touching Docker or business storage.
if ($Action -eq 'Apply') {
    throw 'ROWAD_UPDATE_BLOCKED: activation and rollback are not implemented or proven. Keep the current schema/image/data pairing; see docs/update-ar.txt.'
}
$updateMutex = $null
try {
$updateMutex = Enter-RowadMaintenanceMutex
if ($PSVersionTable.PSVersion.Major -lt 7 -or -not [Environment]::Is64BitProcess) {
    throw 'Windows x64 and PowerShell 7 are required.'
}
$configFile = Assert-RowadUpdateLocalPath $ConfigPath 'Update configuration'
if ($configFile -cne 'C:\RowadData\config\update-run.json') {
    throw 'Use the protected C:\RowadData\config\update-run.json configuration only.'
}
Assert-RowadProtectedFile $configFile
$config = Get-Content -LiteralPath $configFile -Raw | ConvertFrom-Json -AsHashtable
$allowedKeys = @('expectedWindowsIdentity','currentBundlePath','candidateBundlePath',
    'expectedCurrentManifestSha256','approvedCandidateManifestSha256','expectedSnapshotId')
if (@($config.Keys | Where-Object { $_ -notin $allowedKeys }).Count -ne 0 -or
    @($allowedKeys | Where-Object { -not $config.ContainsKey($_) }).Count -ne 0) {
    throw 'Update configuration has missing or unexpected fields.'
}
if ($config.expectedWindowsIdentity -cne [Security.Principal.WindowsIdentity]::GetCurrent().Name) {
    throw 'The approved Windows hosting account is required.'
}
foreach ($key in @('expectedCurrentManifestSha256','approvedCandidateManifestSha256','expectedSnapshotId')) {
    if ([string]$config[$key] -cnotmatch '^[a-f0-9]{64}$') { throw "Invalid update approval field: $key" }
}
if (Test-Path -LiteralPath 'C:\RowadData\status\restore-active.json' -PathType Leaf) {
    throw 'A restore selection is active; update preparation is blocked.'
}
$markerPath = 'C:\RowadData\config\installation.json'
Assert-RowadProtectedFile $markerPath
$marker = Get-Content -LiteralPath $markerPath -Raw | ConvertFrom-Json -AsHashtable
$null = Assert-RowadInstallationIdentity -Mode Running
$current = Get-RowadVerifiedUpdateBundle ([string]$config.currentBundlePath)
$candidate = Get-RowadVerifiedUpdateBundle ([string]$config.candidateBundlePath)
if ($current.Hash -cne [string]$config.expectedCurrentManifestSha256 -or
    $candidate.Hash -cne [string]$config.approvedCandidateManifestSha256 -or
    $marker.releaseManifestSha256 -cne $current.Hash -or
    $marker.releaseId -cne $current.Manifest.releaseId -or
    $marker.hostDataRoot -cne 'C:\RowadData') {
    throw 'Installed release and independently approved bundle hashes do not agree.'
}
$pair = Assert-RowadUpdatePair $current $candidate
$approvedScript = [IO.Path]::GetFullPath((Join-Path $candidate.Root 'inventory\deployment\scripts\update.ps1'))
if (-not [IO.Path]::GetFullPath($PSCommandPath).Equals(
        $approvedScript, [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Run update.ps1 from the approved candidate bundle, not an editable source copy.'
}
foreach ($required in @('inventory/deployment/scripts/update.ps1',
        'inventory/deployment/scripts/Update-Preflight.ps1',
        'inventory/deployment/scripts/Backup-Preflight.ps1',
        'inventory/deployment/compose.yaml',
        'runtime/manifest.json','images/app.tar','images/web.tar','images/db.tar',
        'images/maintenance.tar')) {
    if ($required -notin @($candidate.Manifest.requiredInventory)) {
        throw "Candidate offline bundle is missing required update inventory: $required"
    }
}
$status = Read-RowadBackupStatus -Root 'C:\RowadData'
if ($status.backupState -ne 'SUCCEEDED' -or
    $status.lastSuccessfulVerificationLevel -ne 'SNAPSHOT_SANITY_CHECKED' -or
    $status.lastSuccessfulSnapshotId -cne [string]$config.expectedSnapshotId -or
    $status.restoreTestState -ne 'PASSED') {
    throw 'The exact pre-update backup and a passing restore drill are required.'
}
$age = [DateTimeOffset]::UtcNow - [DateTimeOffset]::Parse($status.lastSuccessfulAtUtc)
if ($age.TotalMinutes -lt 0 -or $age.TotalHours -gt 2) {
    throw 'Pre-update backup is older than two hours; capture and approve a fresh snapshot.'
}
$engine = (& docker info --format '{{.OSType}}/{{.Architecture}}' | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $engine -notin @('linux/x86_64','linux/amd64')) {
    throw 'Docker Linux amd64 engine is unavailable.'
}
$volume = (& docker volume inspect rowad_pgdata --format '{{.Name}}' | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $volume -cne 'rowad_pgdata') {
    throw 'The existing production PostgreSQL volume is unavailable.'
}
$containers = @{}
foreach ($service in @('db','app','web')) {
    $ids = @(& docker ps --no-trunc --filter 'label=com.docker.compose.project=rowad' --filter "label=com.docker.compose.service=$service" --format '{{.ID}}')
    if ($LASTEXITCODE -ne 0 -or $ids.Count -ne 1 -or $ids[0] -notmatch '^[a-f0-9]{12,64}$') {
        throw "Expected one running production $service container."
    }
    $containers[$service] = $ids[0]
    $identity = (& docker inspect --format '{{.Image}}|{{.State.Running}}' $ids[0] | Out-String).Trim()
    $expected = @($current.Manifest.images | Where-Object service -eq $service)[0].imageId
    if ($LASTEXITCODE -ne 0 -or $identity -cne "$expected|true") {
        throw "Running $service image differs from the installed release."
    }
}
$schema = (& docker exec $containers.db psql -X -U postgres -d rowad -Atqc 'SELECT version FROM flyway_schema_history WHERE success=true ORDER BY installed_rank DESC LIMIT 1' | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $schema -cne [string]$marker.schemaVersion) {
    throw 'Live schema differs from the installed release marker.'
}
$failed = (& docker exec $containers.db psql -X -U postgres -d rowad -Atqc 'SELECT count(*) FROM flyway_schema_history WHERE success=false' | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $failed -cne '0') {
    throw 'Flyway has a failed migration; update preparation is blocked.'
}
if ($Action -eq 'PreflightOnly') {
    Write-Output "PREFLIGHT PASS: $($pair.CurrentReleaseId) -> $($pair.CandidateReleaseId); snapshot $($status.lastSuccessfulSnapshotId). No image, container, database, or file data changed. Activation remains blocked."
    return
}

# Importing immutable, checksum-verified archives changes only the local image
# cache. It does not start containers, touch rowad_pgdata or switch the release.
foreach ($service in @('app','web','maintenance')) {
    $image = @($candidate.Manifest.images | Where-Object service -eq $service)[0]
    $archive = Join-Path $candidate.Root ($image.archive.Replace('/', '\'))
    & docker image load --input $archive | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "Offline image import failed: $service" }
    $inspection = (& docker image inspect $image.pinnedReference --format '{{.Id}}|{{.Os}}/{{.Architecture}}' | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or $inspection -cne "$($image.imageId)|linux/amd64") {
        throw "Imported image does not match the approved candidate: $service"
    }
}
Write-Output "STAGED: $($pair.CandidateReleaseId) images verified in the local cache. Current services and data were not switched; activation remains blocked."
} finally {
    Exit-RowadMaintenanceMutex $updateMutex
}
