$ErrorActionPreference = 'Stop'
$image = 'postgres@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'
$root = 'C:\RowadBuildCache\disposable\backup-db-health-' + [guid]::NewGuid().ToString('N')
$name = 'rowad-backup-health-source-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
$id = $null
try {
    New-Item -ItemType Directory -Path $root -Force | Out-Null
    . (Join-Path $PSScriptRoot '..\..\deployment\scripts\Backup-SnapshotHealth.ps1')
    $id = [string]((& docker run -d --rm --pull never --network none --name $name `
        --env POSTGRES_HOST_AUTH_METHOD=trust $image | Out-String).Trim())
    if ($LASTEXITCODE -ne 0 -or $id -notmatch '^[a-f0-9]{64}$') { throw 'Disposable source failed.' }
    $ready = $false
    for ($i = 0; $i -lt 60; $i++) {
        & docker exec -u postgres $id pg_isready -U postgres -d postgres *> $null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Seconds 1
    }
    if (-not $ready) { throw 'Disposable source did not become ready.' }
    $sql = "CREATE TABLE flyway_schema_history(installed_rank int,version text,success boolean);" +
        "INSERT INTO flyway_schema_history VALUES(1,'37',true);" +
        "CREATE TABLE company_settings(id int); INSERT INTO company_settings VALUES(1);" +
        "CREATE TABLE invoice(id int); INSERT INTO invoice VALUES(1),(2);" +
        "CREATE TABLE receipt(id int); INSERT INTO receipt VALUES(1);"
    & docker exec -u postgres $id psql -X -v ON_ERROR_STOP=1 -d postgres -c $sql | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Disposable data setup failed.' }
    & docker exec -u postgres $id pg_dump -Fc -U postgres -d postgres -f /tmp/test.dump | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Disposable dump failed.' }
    $dump = Join-Path $root 'test.dump'
    & docker cp "${id}:/tmp/test.dump" $dump | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Disposable dump copy failed.' }
    Test-RowadIsolatedDatabaseArchive -Dump $dump -ImageReference $image `
        -RunId 'disposable-health-test' -ExpectedFacts '37|1|2|1'
    $rejected = $false
    try {
        Test-RowadIsolatedDatabaseArchive -Dump $dump -ImageReference $image `
            -RunId 'disposable-health-test' -ExpectedFacts '37|1|3|1'
    } catch {
        if ($_.Exception.Message -match 'core counts differ') { $rejected = $true }
        else { throw }
    }
    if (-not $rejected) { throw 'Incorrect restored database counts were accepted.' }
    $left = @(& docker ps -a --filter 'label=rowad.backup.health=disposable-health-test' --format '{{.ID}}')
    if ($LASTEXITCODE -ne 0 -or $left.Count -ne 0) { throw 'Isolated health container was not removed.' }
    Write-Output 'PASS disposable archive restored in isolation, core facts checked, mismatch rejected, containers removed.'
} finally {
    if ($id) { & docker rm -f $id *> $null }
    $resolved = [IO.Path]::GetFullPath($root).TrimEnd('\')
    if ($resolved -match '^C:\\RowadBuildCache\\disposable\\backup-db-health-[a-f0-9]{32}$' -and
        (Test-Path -LiteralPath $resolved -PathType Container)) {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
