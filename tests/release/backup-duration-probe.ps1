[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$root = Join-Path 'C:\RowadBuildCache\disposable\20-09-duration-probe' ([guid]::NewGuid().ToString('N'))
$source = Join-Path $root 'source'
$repository = Join-Path $root 'repository'
[void](New-Item -ItemType Directory -Path $source,$repository -Force)
[IO.File]::WriteAllText((Join-Path $root 'ROWAD_DISPOSABLE_DURATION_TEST.marker'),
    'ROWAD_DISPOSABLE_DURATION_TEST_V1')
$password = Join-Path $root 'password.txt'
[IO.File]::WriteAllText($password,
    [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(48)))
$repoMount = "type=bind,src=$repository,dst=/repository"
$sourceMount = "type=bind,src=$source,dst=/source,readonly"
$passwordMount = "type=bind,src=$password,dst=/run/secrets/restic-password,readonly"
$image = 'rowad/maintenance:18-07-local'
function InvokeRestic([string[]] $ResticArgs) {
    $output = @(& docker run --rm --pull never --network none --user 0:0 `
        --entrypoint restic --mount $repoMount --mount $sourceMount --mount $passwordMount `
        $image -r /repository --password-file /run/secrets/restic-password @ResticArgs)
    if ($LASTEXITCODE -ne 0) { throw "restic $($ResticArgs[0]) failed" }
    return $output
}
function WriteRandom([string] $Path, [int] $Megabytes) {
    $chunk = [byte[]]::new(1024 * 1024)
    $stream = [IO.File]::Open($Path, [IO.FileMode]::CreateNew,
        [IO.FileAccess]::Write, [IO.FileShare]::None)
    try {
        for ($index = 0; $index -lt $Megabytes; $index++) {
            [Security.Cryptography.RandomNumberGenerator]::Fill($chunk)
            $stream.Write($chunk)
        }
        $stream.Flush($true)
    } finally { $stream.Dispose(); [Array]::Clear($chunk, 0, $chunk.Length) }
}
function RepositoryBytes {
    $sum = (Get-ChildItem -LiteralPath $repository -Recurse -File |
        Measure-Object -Property Length -Sum).Sum
    return [long]$sum
}
InvokeRestic @('init') | Out-Null
WriteRandom (Join-Path $source 'design-a.bin') 48
WriteRandom (Join-Path $source 'design-b.bin') 48
$watch = [Diagnostics.Stopwatch]::StartNew()
InvokeRestic @('backup','--tag','rowad-production','/source') | Out-Null
$watch.Stop()
$initialSeconds = [Math]::Round($watch.Elapsed.TotalSeconds, 3)
$initialBytes = RepositoryBytes
$patch = [byte[]]::new(8 * 1024 * 1024)
[Security.Cryptography.RandomNumberGenerator]::Fill($patch)
$design = [IO.File]::Open((Join-Path $source 'design-b.bin'), [IO.FileMode]::Open,
    [IO.FileAccess]::Write, [IO.FileShare]::None)
try { $design.Position = 20 * 1024 * 1024; $design.Write($patch); $design.Flush($true) }
finally { $design.Dispose(); [Array]::Clear($patch, 0, $patch.Length) }
$watch.Restart()
InvokeRestic @('backup','--tag','rowad-production','/source') | Out-Null
$watch.Stop()
$incrementalSeconds = [Math]::Round($watch.Elapsed.TotalSeconds, 3)
$incrementalBytes = RepositoryBytes
$beforeRetention = $incrementalBytes
$entry = Join-Path $repo 'deployment/maintenance-entrypoint.sh'
& docker run --rm --pull never --network none --user 0:0 `
    --mount $repoMount --mount $passwordMount `
    --mount "type=bind,src=$entry,dst=/entrypoint.sh,readonly" `
    --entrypoint /bin/sh $image /entrypoint.sh retention-apply | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Disposable retention failed.' }
& docker run --rm --pull never --network none --user 0:0 `
    --mount $repoMount --mount $passwordMount `
    --mount "type=bind,src=$entry,dst=/entrypoint.sh,readonly" `
    --entrypoint /bin/sh $image /entrypoint.sh prune | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Disposable prune failed.' }
$afterRetention = RepositoryBytes
$evidence = [ordered]@{
    profile = 'synthetic incompressible design-file proxy; not production data'
    sourceMiB = 96
    changedMiB = 8
    initialSnapshotSeconds = $initialSeconds
    incrementalSnapshotSeconds = $incrementalSeconds
    repositoryBytesAfterInitial = $initialBytes
    repositoryBytesAfterIncremental = $incrementalBytes
    incrementalGrowthBytes = $incrementalBytes - $initialBytes
    repositoryBytesAfterRetention = $afterRetention
    retentionReclaimedBytes = $beforeRetention - $afterRetention
    productionWritePauseMeasured = $false
    disposableRoot = $root
}
$evidencePath = Join-Path $repo 'tests/evidence/backup/duration-probe.json'
$evidence | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $evidencePath -Encoding utf8
Write-Output ($evidence | ConvertTo-Json -Compress)
