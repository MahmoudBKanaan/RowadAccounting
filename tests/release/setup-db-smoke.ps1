[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$suffix = [guid]::NewGuid().ToString('N').Substring(0, 12)
$container = "rowad-setup-smoke-$suffix"
$volume = "rowad_setup_smoke_$suffix"
$image = 'postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'
$createdVolume = $false
try {
    & docker volume create --label rowad.disposable=19-02-setup-smoke --name $volume | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Disposable volume creation failed.' }
    $createdVolume = $true
    & docker run -d --pull never --name $container --network none `
        -e POSTGRES_PASSWORD=test-only-setup-smoke `
        -v "${volume}:/var/lib/postgresql/data" $image | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Disposable PostgreSQL start failed.' }
    $ready = $false
    for ($attempt = 0; $attempt -lt 40; $attempt++) {
        & docker exec $container pg_isready -U postgres -d postgres | Out-Null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Seconds 2
    }
    if (-not $ready) { throw 'Disposable PostgreSQL did not become ready.' }
    $sql = @(
        "CREATE ROLE rowad_migrator LOGIN PASSWORD 'test-migrator';",
        "CREATE ROLE rowad_runtime LOGIN PASSWORD 'test-runtime';",
        'CREATE DATABASE rowad OWNER rowad_migrator;',
        'REVOKE ALL ON DATABASE rowad FROM PUBLIC;',
        'GRANT CONNECT ON DATABASE rowad TO rowad_runtime;',
        '\connect rowad',
        'GRANT USAGE ON SCHEMA public TO rowad_runtime;',
        'CREATE TABLE setup_smoke (id integer primary key);',
        'INSERT INTO setup_smoke VALUES (1);'
    ) -join "`n"
    $sql | & docker exec -i $container psql -X -v ON_ERROR_STOP=1 -U postgres -d postgres | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Disposable setup SQL failed.' }
    $result = (& docker exec $container psql -X -U postgres -d rowad -Atqc `
        'SELECT count(*) FROM setup_smoke' | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or $result -ne '1') { throw 'Disposable first-run data was not saved.' }
    & docker rm -f $container | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Disposable container stop failed.' }
    & docker run -d --pull never --name $container --network none `
        -e POSTGRES_PASSWORD=test-only-setup-smoke `
        -v "${volume}:/var/lib/postgresql/data" $image | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Disposable PostgreSQL recreate failed.' }
    $ready = $false
    for ($attempt = 0; $attempt -lt 40; $attempt++) {
        & docker exec $container pg_isready -U postgres -d rowad | Out-Null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Seconds 2
    }
    if (-not $ready) { throw 'Recreated disposable PostgreSQL did not become ready.' }
    $result = (& docker exec $container psql -X -U postgres -d rowad -Atqc `
        'SELECT count(*) FROM setup_smoke' | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or $result -ne '1') { throw 'Recreated container lost saved test data.' }
    Write-Output 'PASS disposable role/database SQL and preserved record after container recreation.'
} finally {
    $existingContainer = (& docker ps -a --filter "name=^/$container$" --format '{{.Names}}' | Out-String).Trim()
    if ($existingContainer -eq $container) { & docker rm -f $container | Out-Null }
    if ($createdVolume) {
        $label = (& docker volume inspect $volume --format '{{ index .Labels "rowad.disposable" }}' | Out-String).Trim()
        if ($label -eq '19-02-setup-smoke' -and $volume -match '^rowad_setup_smoke_[a-f0-9]{12}$') {
            & docker volume rm $volume | Out-Null
        }
    }
}
