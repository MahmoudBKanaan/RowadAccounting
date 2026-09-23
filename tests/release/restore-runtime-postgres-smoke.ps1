[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$base = 'C:\RowadBuildCache\disposable\21-02-postgres-smoke'
$id = [guid]::NewGuid().ToString('N').Substring(0, 12)
$root = Join-Path $base $id
$secret = Join-Path $root 'password.txt'
$sample = Join-Path $root 'sample.txt'
$restored = "rowad_21_02_restored_$id"
$container = "rowad-21-02-smoke-$id"
$image = 'postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'
if ($root -notmatch '^C:\\RowadBuildCache\\disposable\\21-02-postgres-smoke\\[a-f0-9]{12}$' -or
    (Test-Path -LiteralPath $root)) { throw 'Unsafe disposable test root.' }
New-Item -ItemType Directory -Path $root -Force | Out-Null
[IO.File]::WriteAllText((Join-Path $root 'ROWAD_TEST_ONLY.marker'), 'ROWAD_21_02_TEST_V1')
[IO.File]::WriteAllText($secret, [Convert]::ToHexString(
    [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)))
[IO.File]::WriteAllText($sample, 'disposable file mount')
try {
    $sampleMount = "type=bind,src=$sample,dst=/restore/archive.dump,readonly"
    & docker run --rm --pull never --network none --read-only --user 999:999 `
        --cap-drop ALL --mount $sampleMount --entrypoint sh $image `
        -c 'test -r /restore/archive.dump' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Read-only archive bind into isolated DB image failed.' }
    & docker volume create --label rowad.restore.smoke=21-02 --name $restored | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not create test target volume.' }
    $volumeMount = "type=volume,src=$restored,dst=/var/lib/postgresql/data,volume-nocopy"
    & docker run --rm --pull never --network none --user 0:0 --cap-drop ALL `
        --security-opt no-new-privileges --mount $volumeMount --entrypoint sh `
        $image -c 'test -z "$(find /var/lib/postgresql/data -mindepth 1 -print -quit)"' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Empty-volume guard failed.' }
    & docker run --rm --pull never --network none --user 0:0 --cap-drop ALL `
        --cap-add CHOWN --security-opt no-new-privileges --mount $volumeMount `
        --entrypoint chown $image 999:999 /var/lib/postgresql/data | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Volume ownership preparation failed.' }
    $adminMount = "type=bind,src=$secret,dst=/run/secrets/postgres-admin-password,readonly"
    $dbId = @(& docker run --detach --pull never --network none --name $container `
        --user 999:999 --read-only --cap-drop ALL --security-opt no-new-privileges `
        --memory 768m --pids-limit 128 --tmpfs '/tmp:rw,nosuid,nodev,size=64m' `
        --tmpfs '/var/run/postgresql:rw,nosuid,nodev,size=16m,uid=999,gid=999,mode=0770' `
        --env POSTGRES_USER=postgres --env POSTGRES_DB=postgres `
        --env POSTGRES_PASSWORD_FILE=/run/secrets/postgres-admin-password `
        --mount $volumeMount --mount $adminMount $image)
    if ($LASTEXITCODE -ne 0 -or $dbId.Count -ne 1 -or $dbId[0] -notmatch '^[a-f0-9]{64}$') {
        throw 'Isolated PostgreSQL did not start.'
    }
    $ready = $false
    for ($attempt = 0; $attempt -lt 45; $attempt++) {
        & docker exec -u postgres $dbId[0] pg_isready -h 127.0.0.1 -U postgres -d postgres *> $null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Seconds 1
    }
    if (-not $ready) { throw 'Isolated PostgreSQL did not become ready.' }
    $sql = @('CREATE ROLE rowad_migrator LOGIN;',
        'CREATE ROLE rowad_runtime LOGIN;',
        'CREATE ROLE rowad_backup LOGIN;',
        'CREATE DATABASE rowad OWNER rowad_migrator;',
        '\connect rowad',
        'CREATE TABLE restored_smoke(id integer PRIMARY KEY);',
        'INSERT INTO restored_smoke VALUES (7);') -join "`n"
    $sql | & docker exec -i -u postgres $dbId[0] psql -X -q -v ON_ERROR_STOP=1 `
        -U postgres -d postgres | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Role and fixture creation failed.' }
    $value = @(& docker exec -u postgres $dbId[0] psql -X -A -t -v ON_ERROR_STOP=1 `
        -U postgres -d rowad -c 'SELECT id FROM restored_smoke')
    if ($LASTEXITCODE -ne 0 -or $value.Count -ne 1 -or $value[0] -ne '7') {
        throw 'Isolated database fixture could not be read.'
    }
    & docker exec -u postgres $dbId[0] pg_dump --format=custom --no-owner --no-acl `
        --file=/tmp/fixture.dump --dbname=rowad | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Disposable custom-format dump failed.' }
    & docker exec -u postgres $dbId[0] psql -X -q -v ON_ERROR_STOP=1 -U postgres `
        -d rowad -c 'DROP TABLE restored_smoke' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Disposable fixture removal failed.' }
    & docker exec -u postgres $dbId[0] pg_restore --exit-on-error --no-owner --no-acl `
        --role=rowad_migrator --dbname=rowad /tmp/fixture.dump | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Matching-major custom-format restore failed.' }
    $value = @(& docker exec -u postgres $dbId[0] psql -X -A -t -v ON_ERROR_STOP=1 `
        -U postgres -d rowad -c 'SELECT id FROM restored_smoke')
    if ($LASTEXITCODE -ne 0 -or $value.Count -ne 1 -or $value[0] -ne '7') {
        throw 'Restored custom-format fixture differs.'
    }
    Write-Output 'PASS matching PostgreSQL 17 image, empty-volume guard, non-root isolated DB, roles and custom-format restore.'
} finally {
    if ((Test-Path -LiteralPath (Join-Path $root 'ROWAD_TEST_ONLY.marker')) -and
        (Get-Content -LiteralPath (Join-Path $root 'ROWAD_TEST_ONLY.marker') -Raw) -eq
            'ROWAD_21_02_TEST_V1') {
        & docker rm -f $container 2>$null | Out-Null
        & docker volume rm $restored 2>$null | Out-Null
        Remove-Item -LiteralPath $secret -ErrorAction SilentlyContinue
        Remove-Item -LiteralPath $sample -ErrorAction SilentlyContinue
        Remove-Item -LiteralPath (Join-Path $root 'ROWAD_TEST_ONLY.marker')
        Remove-Item -LiteralPath $root
    }
}
