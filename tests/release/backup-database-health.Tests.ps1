[CmdletBinding()]
param([string] $ResultPath)
$ErrorActionPreference = 'Stop'
$image = 'postgres@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'
$root = 'C:\RowadBuildCache\disposable\backup-db-health-' + [guid]::NewGuid().ToString('N')
$name = 'rowad-backup-health-source-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
$id = $null
$cases = [Collections.Generic.List[object]]::new()
try {
    New-Item -ItemType Directory -Path $root -Force | Out-Null
    . (Join-Path $PSScriptRoot '..\..\deployment\scripts\Backup-SnapshotHealth.ps1')
    $id = [string]((& docker run -d --rm --pull never --network none --name $name `
        --label rowad.disposable=recovery-completeness-source `
        --env POSTGRES_HOST_AUTH_METHOD=trust $image | Out-String).Trim())
    if ($LASTEXITCODE -ne 0 -or $id -notmatch '^[a-f0-9]{64}$') { throw 'Disposable source failed.' }
    $ready = $false
    for ($i = 0; $i -lt 60; $i++) {
        & docker exec -u postgres $id sh -c 'test "$(cat /proc/1/comm)" = postgres && pg_isready -U postgres -d postgres' *> $null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Seconds 1
    }
    if (-not $ready) { throw 'Disposable source did not become ready.' }
    $sql = "CREATE TABLE flyway_schema_history(installed_rank int,version text,success boolean);" +
        "INSERT INTO flyway_schema_history VALUES(1,'46',true);" +
        "CREATE TABLE company_settings(id int); INSERT INTO company_settings VALUES(1);" +
        "CREATE TABLE invoice(id int); INSERT INTO invoice VALUES(1),(2);" +
        "CREATE TABLE receipt(id int); INSERT INTO receipt VALUES(1);" +
        "CREATE TABLE file_object(id uuid PRIMARY KEY,storage_key uuid UNIQUE NOT NULL,byte_size bigint,sha256 text);" +
        "CREATE TABLE task_attachment(file_id uuid NOT NULL REFERENCES file_object(id));" +
        "CREATE TABLE complaint_attachment(file_id uuid UNIQUE NOT NULL REFERENCES file_object(id));" +
        "INSERT INTO file_object VALUES ('11111111-1111-1111-1111-111111111111','aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa',7,repeat('b',64))," +
        "('22222222-2222-2222-2222-222222222222','bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb',9,repeat('c',64))," +
        "('99999999-9999-9999-9999-999999999999','cccccccc-cccc-cccc-cccc-cccccccccccc',11,repeat('d',64));" +
        "INSERT INTO task_attachment VALUES ('11111111-1111-1111-1111-111111111111'),('11111111-1111-1111-1111-111111111111');" +
        "INSERT INTO complaint_attachment VALUES ('11111111-1111-1111-1111-111111111111'),('22222222-2222-2222-2222-222222222222');"
    & docker exec -u postgres $id psql -X -v ON_ERROR_STOP=1 -d postgres -c $sql | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Disposable data setup failed.' }
    & docker exec -u postgres $id pg_dump -Fc -U postgres -d postgres -f /tmp/test.dump | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Disposable dump failed.' }
    $dump = Join-Path $root 'test.dump'
    & docker cp "${id}:/tmp/test.dump" $dump | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Disposable dump copy failed.' }
    $manifest = @{ schemaVersion=2; inventory=@{schemaVersion=2;csvSchemaVersion=2;indexSchemaVersion=2;includeListSchemaVersion=1}
        finalizedFiles=@{referenceSchemaVersion=2;referenceTypes=@('task_attachment','complaint_attachment');uniqueCount=2;uniqueStorageKeyCount=2;attachmentReferenceCount=4;referenceCounts=@{task_attachment=2;complaint_attachment=2}} }
    $records = @(
        @{schemaVersion=2;fileId='11111111-1111-1111-1111-111111111111';storageKey='aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';bytes=7;sha256=('b'*64);referenceCounts=@{task_attachment=2;complaint_attachment=1}},
        @{schemaVersion=2;fileId='22222222-2222-2222-2222-222222222222';storageKey='bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb';bytes=9;sha256=('c'*64);referenceCounts=@{task_attachment=0;complaint_attachment=1}})
    Test-RowadIsolatedDatabaseArchive -Dump $dump -ImageReference $image -RunId 'disposable-health-test' `
        -ExpectedFacts '46|1|2|1' -Manifest $manifest -Records $records
    $cases.Add(@{name='actual-dump-independent-mixed-identities';state='PASS'})
    foreach ($nameCase in @('wrong-core-count','coherent-task-only-omission','same-count-wrong-file-identity','same-count-wrong-storage-key','same-count-wrong-file-hash')) {
        $m = ($manifest | ConvertTo-Json -Depth 10) | ConvertFrom-Json -AsHashtable
        $r = @(($records | ConvertTo-Json -Depth 10) | ConvertFrom-Json -AsHashtable)
        $facts='46|1|2|1'; $errorPattern='Independent restored database*'
        switch ($nameCase) {
            'wrong-core-count' { $facts='46|1|3|1'; $errorPattern='Isolated restored database schema or core counts differ*' }
            'coherent-task-only-omission' {
                # An internally consistent task-only inventory must not qualify v2.
                $r=@($r[0]); $r[0].referenceCounts.complaint_attachment=0
                $m.finalizedFiles.uniqueCount=1; $m.finalizedFiles.uniqueStorageKeyCount=1
                $m.finalizedFiles.attachmentReferenceCount=2; $m.finalizedFiles.referenceCounts.complaint_attachment=0
            }
            'same-count-wrong-file-identity' { $r[1].fileId='99999999-9999-9999-9999-999999999999' }
            'same-count-wrong-storage-key' { $r[1].storageKey='cccccccc-cccc-cccc-cccc-cccccccccccc' }
            'same-count-wrong-file-hash' { $r[1].sha256='d'*64 }
        }
        $rejected=$false
        try {
            Test-RowadIsolatedDatabaseArchive -Dump $dump -ImageReference $image -RunId 'disposable-health-test' `
                -ExpectedFacts $facts -Manifest $m -Records $r
        } catch { if ($_.Exception.Message -like $errorPattern) { $rejected=$true } else { throw } }
        if (-not $rejected) { throw "Incomplete or incorrect restored inventory was accepted: $nameCase" }
        $cases.Add(@{name=$nameCase;state='PASS';rejected=$true})
    }
    $left = @(& docker ps -a --filter 'label=rowad.backup.health=disposable-health-test' --format '{{.ID}}')
    if ($LASTEXITCODE -ne 0 -or $left.Count -ne 0) { throw 'Isolated health container was not removed.' }
    if ($ResultPath) {
        @{state='PASS';cases=@($cases);productionTouched=$false;dumpSha256=(Get-FileHash -LiteralPath $dump -Algorithm SHA256).Hash.ToLowerInvariant();checkedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')} |
            ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $ResultPath -Encoding utf8
    }
    Write-Output 'PASS actual isolated archive restore, independent identities and coherent omission/same-count substitutions rejected; health containers removed.'
} finally {
    if ($id) {
        $identity = (& docker inspect --format '{{.Name}}|{{index .Config.Labels "rowad.disposable"}}' $id | Out-String).Trim()
        if ($identity -ne "/$name|recovery-completeness-source") { throw 'Disposable source container identity changed.' }
        & docker rm -f -v $id | Out-Null
    }
    # Retain the small disposable dump fixture and test evidence for review.
}
