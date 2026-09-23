[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$root = Join-Path 'C:\RowadBuildCache\disposable\21-01-restore-stage' ([guid]::NewGuid().ToString('N'))
$source = Join-Path $root 'source'
$repository = Join-Path $root 'repository'
$stage = Join-Path $root 'stage'
[void](New-Item -ItemType Directory -Path $source,$repository,$stage -Force)
[IO.File]::WriteAllText((Join-Path $root 'ROWAD_DISPOSABLE_RESTORE_TEST.marker'),
    'ROWAD_DISPOSABLE_RESTORE_TEST_V1')
$password = Join-Path $root 'password.txt'
[IO.File]::WriteAllText($password,
    [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(48)))
$payload = Join-Path $source 'surviving.txt'
[IO.File]::WriteAllText($payload, 'surviving source remains unchanged')
$image = 'rowad/maintenance:18-07-local'
$repoMount = "type=bind,src=$repository,dst=/repository"
$secretMount = "type=bind,src=$password,dst=/run/secrets/restic-password,readonly"
$sourceMount = "type=bind,src=$source,dst=/source,readonly"
& docker run --rm --pull never --network none --user 0:0 --entrypoint restic `
    --mount $repoMount --mount $secretMount $image `
    -r /repository --password-file /run/secrets/restic-password init | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Disposable repository initialization failed.' }
$backup = @(& docker run --rm --pull never --network none --user 0:0 --entrypoint restic `
    --mount $repoMount --mount $secretMount --mount $sourceMount $image `
    -r /repository --password-file /run/secrets/restic-password `
    backup --json /source/surviving.txt)
if ($LASTEXITCODE -ne 0) { throw 'Disposable snapshot failed.' }
$summary = @($backup | ForEach-Object { if ($_ -match '^\s*\{') {
    $_ | ConvertFrom-Json -AsHashtable
} } | Where-Object message_type -eq 'summary')
if ($summary.Count -ne 1 -or $summary[0].snapshot_id -notmatch '^[a-f0-9]{64}$') {
    throw 'Disposable snapshot identity was not completed.'
}
$id = [string]$summary[0].snapshot_id
$entry = Join-Path $repo 'deployment/maintenance-entrypoint.sh'
$mounts = @('--mount',$repoMount,'--mount',$secretMount,
    '--mount',"type=bind,src=$stage,dst=/restore-stage",
    '--mount',"type=bind,src=$entry,dst=/entrypoint.sh,readonly")
& docker run --rm --pull never --network none --user 0:0 @mounts `
    --entrypoint /bin/sh $image /entrypoint.sh restore-stage $id | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Isolated restic restore failed.' }
$restored = Join-Path $stage 'source\surviving.txt'
if (-not (Test-Path -LiteralPath $restored -PathType Leaf) -or
    (Get-Content -LiteralPath $restored -Raw) -ne
        (Get-Content -LiteralPath $payload -Raw)) {
    throw 'Staged content differs from the untouched survivor.'
}
& docker run --rm --pull never --network none --user 0:0 @mounts `
    --entrypoint /bin/sh $image /entrypoint.sh restore-stage $id 2>$null | Out-Null
if ($LASTEXITCODE -eq 0) { throw 'A populated staging target was accepted twice.' }
foreach ($candidate in @('C:\RowadData','C:\RowadData\uploads',
        'C:\RowadData\backup-staging\live')) {
    try {
        & (Join-Path $repo 'deployment/scripts/restore.ps1') `
            -ConfigPath 'C:\RowadData\config\backup-run.json' -SnapshotId $id `
            -Destination $candidate -ConfirmSnapshotId $id -ConfirmDestination $candidate
        throw 'Live or ambiguous restore target was accepted.'
    } catch {
        if ($_.Exception.Message -eq 'Live or ambiguous restore target was accepted.') { throw }
    }
}
Write-Output "PASS isolated restore, untouched source and live-target rejection: $root"
