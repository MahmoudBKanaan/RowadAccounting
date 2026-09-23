[CmdletBinding()]
param([Parameter(Mandatory)][string]$ControlToken)
$ErrorActionPreference='Stop'
$database='rowad_load_2204'
$origin='https://127.0.0.1:55445'
$root='C:\RowadBuildCache\disposable\22-04-backup-probe'
$uploads='C:\RowadBuildCache\disposable\22-04-load-uploads'
$pg='C:\RowadBuildTools\postgresql-17.11\pgsql\bin'
if ($ControlToken.Length -lt 32 -or -not $root.ToLowerInvariant().Contains('disposable')) {
    throw 'Disposable backup probe configuration invalid'
}
if ((& (Join-Path $pg 'psql.exe') -X -At -h 127.0.0.1 -p 55435 -U postgres -d $database -c 'select current_database()') -ne $database) {
    throw 'Refusing a non-disposable database'
}
$run=Join-Path $root ([DateTimeOffset]::UtcNow.ToString('yyyyMMddTHHmmssZ'))
New-Item -ItemType Directory -Path $run -Force | Out-Null
$headers=@{'X-Rowad-Maintenance-Key'=$ControlToken}
function Call-Control([string]$path,[object]$body) {
    $params=@{Uri="$origin/internal/maintenance/$path";Method='Post';Headers=$headers;
        ContentType='application/json';SkipCertificateCheck=$true;
        Body=($body|ConvertTo-Json -Compress);ErrorAction='Stop'}
    Invoke-RestMethod @params
}
$lease=$null
$readerFinished=$false
$result=[ordered]@{kind='disposable-coherent-copy-probe';database=$database;
    startedAt=[DateTimeOffset]::UtcNow.ToString('o');runDirectory=$run;
    officialSnapshot=$false;resticRepository=$false}
try {
    $prepared=Call-Control 'prepare' @{ownerId='load-22-04-probe'}
    $lease=$prepared.token
    $blockedAt=[DateTimeOffset]::UtcNow
    $result.blockedAt=$blockedAt.ToString('o')
    $quiesced=Call-Control 'quiesce' @{token=$lease}
    if ($quiesced.phase -ne 'QUIESCED' -or -not $quiesced.blocked) {throw 'Maintenance did not quiesce'}
    $phase=Call-Control 'phase' @{token=$lease;phase='SNAPSHOTTING'}
    if ($phase.phase -ne 'SNAPSHOTTING') {throw 'Maintenance did not enter snapshot phase'}
    $dump=Join-Path $run 'database.dump'
    & (Join-Path $pg 'pg_dump.exe') -Fc -h 127.0.0.1 -p 55435 -U postgres -d $database -f $dump
    if ($LASTEXITCODE -ne 0) {throw "pg_dump failed: $LASTEXITCODE"}
    Call-Control 'heartbeat' @{token=$lease} | Out-Null
    $archive=Join-Path $run 'final-files.tar'
    & tar.exe -cf $archive -C $uploads final
    if ($LASTEXITCODE -ne 0) {throw "final-file archive failed: $LASTEXITCODE"}
    $readerFinished=$true
    Call-Control 'heartbeat' @{token=$lease} | Out-Null
    $phase=Call-Control 'phase' @{token=$lease;phase='VERIFYING'}
    if ($phase.phase -ne 'VERIFYING') {throw 'Maintenance did not enter verify phase'}
    $dumpList=& (Join-Path $pg 'pg_restore.exe') --list $dump
    if ($LASTEXITCODE -ne 0 -or $dumpList.Count -lt 10) {throw 'Dump listing verification failed'}
    $archiveList=@(& tar.exe -tf $archive)
    if ($LASTEXITCODE -ne 0) {throw 'Archive listing verification failed'}
    $files=@(Get-ChildItem -LiteralPath (Join-Path $uploads 'final') -Recurse -File)
    $result.fileCount=$files.Count
    $result.fileBytes=[long](($files|Measure-Object Length -Sum).Sum)
    $result.archiveBlobCount=@($archiveList|Where-Object {$_ -match '/blob$'}).Count
    if ($result.archiveBlobCount -ne $result.fileCount) {throw 'Archived file count mismatch'}
    $result.dumpBytes=(Get-Item -LiteralPath $dump).Length
    $result.archiveBytes=(Get-Item -LiteralPath $archive).Length
    $result.dumpSha256=(Get-FileHash -LiteralPath $dump -Algorithm SHA256).Hash.ToLowerInvariant()
    $result.archiveSha256=(Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant()
    $result.verified=$true
} finally {
    if ($lease -and $readerFinished) {
        Call-Control 'release' @{token=$lease;confirmedNoBackupReader=$true} | Out-Null
        $result.releasedAt=[DateTimeOffset]::UtcNow.ToString('o')
        $result.writePauseMs=[long](([DateTimeOffset]::Parse($result.releasedAt)-$blockedAt).TotalMilliseconds)
    } elseif ($lease) {
        $result.recoveryRequired='Reader completion could not be proven; writes remain blocked'
    }
    $result.finishedAt=[DateTimeOffset]::UtcNow.ToString('o')
    $evidence=Join-Path $PSScriptRoot '..\evidence\performance\backup-probe.json'
    $result|ConvertTo-Json -Depth 5|Set-Content -LiteralPath $evidence -Encoding utf8
    $result|ConvertTo-Json -Depth 5
}
