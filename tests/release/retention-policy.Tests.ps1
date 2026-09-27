[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$root = Join-Path 'C:\RowadBuildCache\disposable\20-08-retention-probe' ([guid]::NewGuid().ToString('N'))
$repository = Join-Path $root 'repository'
$source = Join-Path $root 'source'
[void](New-Item -ItemType Directory -Path $repository,$source -Force)
[IO.File]::WriteAllText((Join-Path $root 'ROWAD_DISPOSABLE_RETENTION_TEST.marker'),
    'ROWAD_DISPOSABLE_RETENTION_TEST_V1')
$password = Join-Path $root 'password.txt'
[IO.File]::WriteAllText($password,
    [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(48)))
$entry = Join-Path $repo 'deployment/maintenance-entrypoint.sh'
$image = 'rowad/maintenance:18-07-local'
function InvokeRestic([string[]] $ResticArgs) {
    $result = @(& docker run --rm --pull never --network none `
        --mount "type=bind,src=$repository,dst=/repository" `
        --mount "type=bind,src=$source,dst=/source,readonly" `
        --mount "type=bind,src=$password,dst=/run/secrets/restic-password,readonly" `
        --entrypoint restic $image --repo /repository `
        --password-file /run/secrets/restic-password @ResticArgs)
    if ($LASTEXITCODE -ne 0) { throw "restic $($ResticArgs[0]) failed" }
    return $result
}
InvokeRestic @('init') | Out-Null
for ($number = 1; $number -le 5; $number++) {
    [IO.File]::WriteAllText((Join-Path $source 'record.txt'), "generation $number")
    InvokeRestic @('backup','--tag','rowad-production','--tag',"rowad-dump-$number",
        '/source/record.txt') | Out-Null
}
$productionBefore = @(InvokeRestic @('snapshots','--json','--tag','rowad-production') |
    ConvertFrom-Json -AsHashtable)
if ($productionBefore.Count -ne 5) { throw 'Fixture needs five production snapshots.' }
$latest = @($productionBefore | Sort-Object { [DateTimeOffset]::Parse([string]$_.time) }) |
    Select-Object -Last 1
$latestTwo = @($productionBefore | Sort-Object { [DateTimeOffset]::Parse([string]$_.time) } |
    Select-Object -Last 2 | ForEach-Object id)
[IO.File]::WriteAllText((Join-Path $source 'record.txt'), 'unrelated')
InvokeRestic @('backup','--tag','unrelated','/source/record.txt') | Out-Null
function InvokePolicy([string] $Operation) {
    $result = @(& docker run --rm --pull never --network none `
        --mount "type=bind,src=$repository,dst=/repository" `
        --mount "type=bind,src=$password,dst=/run/secrets/restic-password,readonly" `
        --mount "type=bind,src=$entry,dst=/entrypoint.sh,readonly" `
        --entrypoint /bin/sh $image /entrypoint.sh $Operation)
    if ($LASTEXITCODE -ne 0) { throw "$Operation failed" }
    return $result
}
InvokePolicy 'retention-preview' | Out-Null
$previewIds = @(InvokeRestic @('snapshots','--json') | ConvertFrom-Json -AsHashtable |
    ForEach-Object id)
if ($previewIds.Count -ne 6) { throw 'Dry-run changed repository snapshots.' }
InvokePolicy 'retention-apply' | Out-Null
InvokePolicy 'prune' | Out-Null
$productionAfter = @(InvokeRestic @('snapshots','--json','--tag','rowad-production') |
    ConvertFrom-Json -AsHashtable)
$allAfter = @(InvokeRestic @('snapshots','--json') | ConvertFrom-Json -AsHashtable)
if (@($productionAfter | Where-Object id -eq $latest.id).Count -ne 1 -or
    @($productionAfter | Where-Object { $_.id -in $latestTwo }).Count -ne 2 -or
    $productionAfter.Count -ge $productionBefore.Count -or
    @($allAfter | Where-Object { 'unrelated' -in $_.tags }).Count -ne 1) {
    throw 'Retention did not prune older generations safely.'
}
Write-Output "PASS restic policy retained latest production and unrelated snapshot: $root"
