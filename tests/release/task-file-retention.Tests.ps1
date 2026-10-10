[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop';$PSNativeCommandUseErrorActionPreference=$false
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$run=[guid]::NewGuid().ToString('N');$root=Join-Path 'C:\RowadBuildCache\disposable\task-file-retention' $run
$cluster=Join-Path $root 'cluster';$pg='C:\RowadBuildTools\postgresql-17.11\pgsql\bin'
$jdk='C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1'
$mutex=[Threading.Mutex]::new($false,'Global\RowadDisposableTestCluster0205');$locked=$false;$started=$false
$keys=@('JAVA_HOME','Path','ROWAD_DB_URL','ROWAD_DB_MIGRATION_USER','ROWAD_DB_MIGRATION_PASSWORD','ROWAD_DB_RUNTIME_USER','ROWAD_DB_RUNTIME_PASSWORD','ROWAD_TEST_CLUSTER_DIR','ROWAD_UPLOAD_ROOT')
$saved=@{};foreach($key in $keys){$saved[$key]=[Environment]::GetEnvironmentVariable($key,'Process')}
function Sql($database,$sql) {
    $answer=& (Join-Path $pg 'psql.exe') -X -At -v ON_ERROR_STOP=1 -h 127.0.0.1 -p 55435 -U postgres -d $database -c $sql | Out-String
    if($LASTEXITCODE -ne 0){throw 'Fixture SQL failed'};$answer.Trim()
}
function Hash($path){(Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()}
function SourceInventory {
    $inventory=[ordered]@{}
    foreach($directory in @('backend/src/main','backend/src/test','frontend/src')){
        foreach($file in Get-ChildItem -LiteralPath (Join-Path $repo $directory) -File -Recurse){
            $inventory[[IO.Path]::GetRelativePath($repo,$file.FullName).Replace('\','/')]=Hash $file.FullName
        }
    }
    foreach($relative in @('deployment/compose.yaml','deployment/maintenance-entrypoint.sh','deployment/scripts/Recovery-FileInventory.ps1','deployment/scripts/Restore-Host.ps1','deployment/scripts/Restore-DrillScope.ps1')){
        $inventory[$relative]=Hash (Join-Path $repo $relative)
    };$inventory
}
$record=$null
try {
    try{$locked=$mutex.WaitOne(60000)}catch [Threading.AbandonedMutexException]{$locked=$true}
    if(-not $locked){throw 'Disposable PostgreSQL port belongs to another runner'}
    $walk=$root;while($walk){if((Test-Path -LiteralPath $walk) -and ((Get-Item -LiteralPath $walk -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked fixture path'};$walk=[IO.Path]::GetDirectoryName($walk)}
    if(Test-Path -LiteralPath $root){throw 'Fixture is not fresh'}
    $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,55435);try{$listener.Start()}finally{$listener.Stop()}
    New-Item -ItemType Directory -Path $root,(Join-Path $root 'uploads') -Force|Out-Null
    Set-Content -LiteralPath (Join-Path $root 'ROWAD_RETENTION_FIXTURE.marker') -Value $run
    $before=SourceInventory;$before|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $root 'source-before.json')
    & (Join-Path $pg 'initdb.exe') -D $cluster -U postgres -A trust -E UTF8 --no-instructions *> (Join-Path $root 'initdb.log')
    if($LASTEXITCODE -ne 0){throw 'initdb failed'}
    Set-Content -LiteralPath (Join-Path $cluster 'ROWAD_TEST_ONLY.marker') -Value 'ROWAD_DISPOSABLE_TEST_CLUSTER_0205'
    $launcher=Start-Process -FilePath (Join-Path $pg 'pg_ctl.exe') -ArgumentList @('-D',$cluster,'-o','"-h 127.0.0.1 -p 55435"','-l',(Join-Path $root 'postgres.log'),'-w','start') -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $root 'start.log') -RedirectStandardError (Join-Path $root 'start-error.log')
    $launcher.WaitForExit();if($launcher.ExitCode -ne 0){throw 'Test PostgreSQL start failed'};$started=$true
    if([IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory')) -ne [IO.Path]::GetFullPath($cluster)){throw 'Wrong physical cluster'}
    [void](Sql postgres 'CREATE ROLE rowad_migrator LOGIN;CREATE ROLE rowad_runtime LOGIN;GRANT pg_read_all_settings TO rowad_migrator')
    [void](Sql postgres 'CREATE DATABASE rowad_test_0205 OWNER rowad_migrator')
    [void](Sql rowad_test_0205 'GRANT USAGE ON SCHEMA public TO rowad_runtime')
    $env:JAVA_HOME=$jdk;$env:Path=(Join-Path $jdk 'bin')+';'+$env:Path
    $env:ROWAD_DB_URL='jdbc:postgresql://127.0.0.1:55435/rowad_test_0205'
    $env:ROWAD_DB_MIGRATION_USER='rowad_migrator';$env:ROWAD_DB_RUNTIME_USER='rowad_runtime'
    $env:ROWAD_DB_MIGRATION_PASSWORD='disposable-trust-only';$env:ROWAD_DB_RUNTIME_PASSWORD='disposable-trust-only'
    $env:ROWAD_TEST_CLUSTER_DIR=$cluster;$env:ROWAD_UPLOAD_ROOT=Join-Path $root 'uploads'
    $target=[IO.Path]::GetFullPath((Join-Path $repo 'backend/target'));$preserved=Join-Path $root 'prior-backend-target'
    if([IO.Path]::GetDirectoryName($target) -ne (Join-Path $repo 'backend') -or -not $preserved.StartsWith($root+'\',[StringComparison]::OrdinalIgnoreCase)){throw 'Unsafe target preservation'}
    if(Test-Path -LiteralPath $target){if((Get-Item -LiteralPath $target -Force).Attributes -band [IO.FileAttributes]::ReparsePoint){throw 'Linked target'};Move-Item -LiteralPath $target -Destination $preserved}
    Push-Location (Join-Path $repo 'backend')
    try{& .\mvnw.cmd -o -B -ntp '-Dmaven.repo.local=C:\RowadBuildCache\packages\maven-repository' '-Dsurefire.runOrder=alphabetical' '-Dtest=TaskFileRetentionIntegrationTests,TaskAttachmentBindingIntegrationTests,FileDownloadIntegrationTests,FileFinalizationIntegrationTests,TemporaryUploadIntegrationTests' test *> (Join-Path $root 'maven.log');$mavenExit=$LASTEXITCODE}finally{Pop-Location}
    $reports=@();$total=0;$bad=0;$skipped=0
    foreach($file in Get-ChildItem -LiteralPath (Join-Path $target 'surefire-reports') -Filter 'TEST-*.xml' -File -ErrorAction SilentlyContinue){
        [xml]$xml=Get-Content -LiteralPath $file.FullName -Raw;$suite=$xml.testsuite
        $total+=[int]$suite.tests;$bad+=[int]$suite.failures+[int]$suite.errors;$skipped+=[int]$suite.skipped
        $reports+=@{name=$suite.name;tests=[int]$suite.tests;failures=[int]$suite.failures;errors=[int]$suite.errors;skipped=[int]$suite.skipped;sha256=Hash $file.FullName;cases=@($suite.testcase|ForEach-Object{@{name=$_.name;state=$(if($_.SelectSingleNode('failure') -or $_.SelectSingleNode('error')){'FAIL'}elseif($_.SelectSingleNode('skipped')){'SKIPPED'}else{'PASS'})}})}
        Copy-Item -LiteralPath $file.FullName -Destination $root
    }
    $after=SourceInventory;$unchanged=$before.Count -eq $after.Count
    foreach($path in $before.Keys){if($before[$path] -ne $after[$path]){$unchanged=$false}}
    $complete=$reports.Count -eq 5 -and @($reports|Where-Object {$_.name -eq 'com.rowad.tasks.files.TaskFileRetentionIntegrationTests' -and $_.tests -eq 8}).Count -eq 1
    $record=[ordered]@{state=$(if($mavenExit -eq 0 -and $bad -eq 0 -and $skipped -eq 0 -and $complete -and $unchanged){'PASS'}else{'FAIL'});runId=$run;fixtureRoot=$root;executedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');tests=$total;failuresOrErrors=$bad;skipped=$skipped;completeSuites=$complete;sourceUnchanged=$unchanged;sourceInventorySha256=Hash (Join-Path $root 'source-before.json');runnerSha256=Hash $PSCommandPath;mavenExit=$mavenExit;reports=$reports;productionTouched=$false;productionActivation='NOT_INSTALLED';fullReleaseAcceptance='NOT_RUN'}
} finally {
    if($started){
        if([IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory')) -ne [IO.Path]::GetFullPath($cluster) -or (Get-Content -LiteralPath (Join-Path $root 'ROWAD_RETENTION_FIXTURE.marker') -Raw).Trim() -ne $run){throw 'Cannot stop unowned cluster'}
        & (Join-Path $pg 'pg_ctl.exe') -D $cluster -m fast -w stop *> (Join-Path $root 'stop.log')
        if($LASTEXITCODE -ne 0){throw 'Owned fixture stop failed'};if($record){$record.databaseStopped=$true}
    }
    foreach($key in $keys){[Environment]::SetEnvironmentVariable($key,$saved[$key],'Process')}
    if($locked){$mutex.ReleaseMutex()};$mutex.Dispose()
}
if($record){$record|ConvertTo-Json -Depth 10|Set-Content -LiteralPath (Join-Path $root 'result.json');if($ResultPath){$record|ConvertTo-Json -Depth 10|Set-Content -LiteralPath $ResultPath};Write-Output "$($record.state): $($record.tests) tests; $root"}
if(-not $record -or $record.state -ne 'PASS'){exit 1}
