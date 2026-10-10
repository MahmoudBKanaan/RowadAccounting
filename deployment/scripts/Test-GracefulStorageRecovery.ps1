#Requires -Version 7.6
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$ResultPath,
    [Parameter(Mandatory)][ValidatePattern('^postgres@sha256:[a-f0-9]{64}$')][string]$PostgresImage,
    [string]$AlpineImage='alpine@sha256:294b683cb724975bec92580e1e685676bd4b50bda910ddb8c51d4cabeaec77e6'
)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
if(Test-Path -LiteralPath $ResultPath){throw 'Use a fresh evidence result path.'}
if($AlpineImage -notmatch '^alpine@sha256:[a-f0-9]{64}$'){throw 'Cached Alpine digest required.'}
$runId=[guid]::NewGuid().ToString('N')
$prefix='rowad-graceful-127-'+$runId
$label='rowad.rehearsal127='+$runId
$root='C:\RowadBuildCache\disposable\graceful-127-'+$runId
$source=$prefix+'-source'; $restored=$prefix+'-restored'; $writer=$prefix+'-writer'
$sourceVolume=$prefix+'-db'; $restoreVolume=$prefix+'-restore'; $filesVolume=$prefix+'-files'; $restoredFilesVolume=$prefix+'-restored-files'
$volumes=@($sourceVolume,$restoreVolume,$filesVolume,$restoredFilesVolume)
$containers=[Collections.Generic.List[string]]::new()
$record=[ordered]@{instruction=127; runId=$runId; startedAt=(Get-Date).ToString('o'); fixtureRoot=$root; postgresImage=$PostgresImage; alpineImage=$AlpineImage; status='RUNNING'; scope='DISPOSABLE_GENERIC_POSTGRES_AND_FILE_WRITER_ONLY'; physicalPowerLossTested=$false; windowsShutdownTested=$false; productionAppShutdownTested=$false; commands=[Collections.Generic.List[object]]::new(); checks=[Collections.Generic.List[object]]::new(); cleanup='NOT_RUN'}
function Save-Record {$record | ConvertTo-Json -Depth 18 | Set-Content -LiteralPath $ResultPath -Encoding utf8}
function D([string]$Name,[string[]]$Arguments,[int]$Timeout=45000){
    $info=[Diagnostics.ProcessStartInfo]::new(); $info.FileName='docker.exe'; $info.UseShellExecute=$false; $info.CreateNoWindow=$true; $info.RedirectStandardOutput=$true; $info.RedirectStandardError=$true
    foreach($arg in (@('--context','desktop-linux')+$Arguments)){$info.ArgumentList.Add($arg)}
    $p=[Diagnostics.Process]::new(); $p.StartInfo=$info
    try{
        [void]$p.Start(); $out=$p.StandardOutput.ReadToEndAsync(); $err=$p.StandardError.ReadToEndAsync()
        if(-not $p.WaitForExit($Timeout)){$p.Kill(); throw "$Name exceeded its command deadline."}
        $stdout=$out.GetAwaiter().GetResult().Trim(); $stderr=$err.GetAwaiter().GetResult().Trim()
        $record.commands.Add([ordered]@{name=$Name; at=(Get-Date).ToString('o'); arguments=$Arguments; exitCode=$p.ExitCode; stdout=$stdout; stderr=$stderr}); Save-Record
        if($p.ExitCode -ne 0){throw "$Name failed: $stderr"}; return $stdout
    }finally{$p.Dispose()}
}
function Check([string]$Name,[bool]$Pass){$record.checks.Add([ordered]@{name=$Name; passed=$Pass}); Save-Record; if(-not $Pass){throw "Failed: $Name"}}
function Helper([string]$Name,[string[]]$Mounts,[string]$Script,[string[]]$Extra=@()){
    D $Name (@('run','--rm','--pull','never','--platform','linux/amd64','--label',$label,'--network','none','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges:true','--memory','64m','--memory-swap','64m','--cpus','0.5','--pids-limit','32')+$Extra+$Mounts+@($AlpineImage,'sh','-ec',$Script))
}
function Start-Database([string]$Name,[string]$Volume){
    $containers.Add($Name)
    [void](D ('start-'+$Name) @('run','-d','--name',$Name,'--label',$label,'--pull','never','--platform','linux/amd64','--network','none','--user','999:999','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges:true','--memory','384m','--memory-swap','384m','--cpus','1','--pids-limit','64','--tmpfs','/tmp:rw,nosuid,nodev,size=64m','--tmpfs','/var/run/postgresql:rw,nosuid,nodev,size=16m,uid=999,gid=999,mode=0770','--mount',"type=volume,source=$Volume,target=/var/lib/postgresql/data,volume-nocopy",'--mount',"type=bind,source=$root,target=/rehearsal",'-e','POSTGRES_HOST_AUTH_METHOD=trust','-e','POSTGRES_DB=rehearsal',$PostgresImage,'postgres','-c','listen_addresses=','-c','shared_buffers=64MB','-c','max_connections=10','-c','fsync=on','-c','synchronous_commit=on','-c','full_page_writes=on'))
    [void](D ('ready-'+$Name) @('exec',$Name,'sh','-ec','i=0; until test "$(cat /proc/1/comm)" = postgres && pg_isready -U postgres -d rehearsal; do i=$((i+1)); test "$i" -lt 35; sleep 1; done') 40000)
}
function SQL([string]$Name,[string]$Sql){D ('sql-'+$Name) @('exec',$Name,'psql','-X','-v','ON_ERROR_STOP=1','-A','-t','-U','postgres','-d','rehearsal','-c',$Sql)}
function Stop-Clean([string]$Name){
    $watch=[Diagnostics.Stopwatch]::StartNew()
    [void](D ('clean-stop-'+$Name) @('stop','--time','30',$Name) 35000)
    $state=D ('state-'+$Name) @('inspect',$Name,'--format','{{json .State}}') | ConvertFrom-Json
    $log=D ('logs-'+$Name) @('logs',$Name)
    $log=$log+"`n"+$record.commands[$record.commands.Count-1].stderr
    $watch.Stop()
    $record[('stop-'+$Name)]=[ordered]@{elapsedSeconds=$watch.Elapsed.TotalSeconds; state=$state}
    Check ('clean-exit-'+$Name) ($state.ExitCode -eq 0 -and -not $state.OOMKilled -and -not $state.Running)
    Check ('shutdown-log-'+$Name) ($log -match 'database system is shut down')
}
New-Item -ItemType Directory -Path $root | Out-Null
Save-Record
try{
    $endpoint=D endpoint @('context','inspect','desktop-linux','--format','{{json .Endpoints.docker.Host}}') | ConvertFrom-Json
    Check localEngine ($endpoint -eq 'npipe:////./pipe/dockerDesktopLinuxEngine')
    foreach($image in @($PostgresImage,$AlpineImage)){
        $img=D cachedImage @('image','inspect',$image,'--format','{{json .}}') | ConvertFrom-Json
        Check ('linuxAmd64-'+$img.Id) ($img.Os -eq 'linux' -and $img.Architecture -eq 'amd64')
    }
    $record.preexistingContainers=D preexistingContainers @('ps','-aq','--no-trunc')
    $record.preexistingVolumes=D preexistingVolumes @('volume','ls','--format','{{.Name}}')
    foreach($volume in $volumes){[void](D createVolume @('volume','create','--label',$label,$volume))}
    foreach($volume in @($sourceVolume,$restoreVolume)){
        [void](Helper prepareVolume @('--mount',"type=volume,source=$volume,target=/data,volume-nocopy") 'chmod 700 /data; chown 999:999 /data' @('--cap-add','CHOWN'))
    }
    $bytes=[byte[]]::new(262144); [Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
    [IO.File]::WriteAllBytes((Join-Path $root 'sample.bin'),$bytes)
    $hash=(Get-FileHash -LiteralPath (Join-Path $root 'sample.bin')).Hash.ToLowerInvariant()
    $record.sampleSha256=$hash
    $containers.Add($writer)
    [void](D startFileWriter @('run','-d','--init','--name',$writer,'--label',$label,'--pull','never','--platform','linux/amd64','--network','none','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges:true','--memory','64m','--memory-swap','64m','--cpus','0.5','--pids-limit','32','--mount',"type=volume,source=$filesVolume,target=/data,volume-nocopy",'--mount',"type=bind,source=$root,target=/input,readonly",$AlpineImage,'sh','-ec','cp /input/sample.bin /data/sample.bin; sync; echo READY; trap ''printf clean-shutdown > /data/shutdown.marker; sync; exit 0'' TERM; while :; do sleep 1; done'))
    [void](D writerReady @('exec',$writer,'sh','-ec','i=0; until test -s /data/sample.bin; do i=$((i+1)); test "$i" -lt 10; sleep 1; done'))
    Start-Database $source $sourceVolume
    $record.postgresVersion=SQL $source 'SHOW server_version'
    Check postgresVersion ($record.postgresVersion -match '^17\.11')
    [void](SQL $source "CREATE TABLE rehearsal_items(id integer PRIMARY KEY, payload text NOT NULL); INSERT INTO rehearsal_items SELECT n, md5(n::text) FROM generate_series(1,100) n; CREATE TABLE rehearsal_file(sha256 text PRIMARY KEY); INSERT INTO rehearsal_file VALUES('$hash');")
    $factsSql="SELECT count(*) || '|' || md5(string_agg(id::text || ':' || payload, ',' ORDER BY id)) || '|' || (SELECT sha256 FROM rehearsal_file) FROM rehearsal_items"
    $record.databaseFacts=SQL $source $factsSql
    Check durableSettings ((SQL $source "SELECT current_setting('fsync') || '|' || current_setting('synchronous_commit') || '|' || current_setting('full_page_writes')") -eq 'on|on|on')
    # Stop the synthetic writer before snapshotting: no concurrent fixture writes.
    [void](D gracefulWriterStop @('stop','--signal','SIGTERM','--time','15',$writer) 20000)
    $writerState=D writerState @('inspect',$writer,'--format','{{json .State}}') | ConvertFrom-Json
    Check writerHandledTerm ($writerState.ExitCode -eq 0 -and -not $writerState.OOMKilled)
    [void](D dump @('exec',$source,'pg_dump','-U','postgres','-d','rehearsal','--format=custom','--file=/rehearsal/database.dump'))
    [void](Helper backupFiles @('--mount',"type=volume,source=$filesVolume,target=/data,readonly",'--mount',"type=bind,source=$root,target=/backup") 'test "$(cat /data/shutdown.marker)" = clean-shutdown; tar -cf /backup/files.tar -C /data sample.bin shutdown.marker; sync')
    Check backupArtifacts ((Get-Item -LiteralPath (Join-Path $root 'database.dump')).Length -gt 0 -and (Get-Item -LiteralPath (Join-Path $root 'files.tar')).Length -gt 0)
    Stop-Clean $source
    $control=D cleanClusterState @('run','--rm','--pull','never','--platform','linux/amd64','--label',$label,'--network','none','--user','999:999','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges:true','--memory','64m','--pids-limit','32','--mount',"type=volume,source=$sourceVolume,target=/var/lib/postgresql/data,readonly",'--entrypoint','/usr/lib/postgresql/17/bin/pg_controldata',$PostgresImage,'/var/lib/postgresql/data')
    Check cleanDatabaseControlState ($control -match 'Database cluster state:\s+shut down')
    [void](D restartSource @('start',$source))
    [void](D sourceRestartReady @('exec',$source,'sh','-ec','i=0; until pg_isready -U postgres -d rehearsal; do i=$((i+1)); test "$i" -lt 20; sleep 1; done'))
    Check sourceRestartFacts ((SQL $source $factsSql) -eq $record.databaseFacts)
    Start-Database $restored $restoreVolume
    [void](D restoreDatabase @('exec',$restored,'pg_restore','-U','postgres','-d','rehearsal','--single-transaction','--exit-on-error','--no-owner','/rehearsal/database.dump'))
    Check freshVolumeDatabaseFacts ((SQL $restored $factsSql) -eq $record.databaseFacts)
    $fileResult=Helper restoreFiles @('--mount',"type=volume,source=$restoredFilesVolume,target=/data,volume-nocopy",'--mount',"type=bind,source=$root,target=/backup,readonly") 'tar -xf /backup/files.tar -C /data; test "$(cat /data/shutdown.marker)" = clean-shutdown; sha256sum /data/sample.bin'
    Check freshVolumeFileHash ($fileResult.StartsWith($hash+' '))
    Stop-Clean $source
    Stop-Clean $restored
    $record.backupHashes=@(Get-FileHash -LiteralPath (Join-Path $root 'database.dump'),(Join-Path $root 'files.tar'),(Join-Path $root 'sample.bin') | Select-Object Path,Hash)
    $record.status='PASS'
}catch{$record.status='FAIL'; $record.error=$_.Exception.Message; throw}
finally{
    try{
        $ownedNames=D cleanupContainerList @('ps','-a','--filter',('label='+$label),'--format','{{.Names}}')
        foreach($name in @($ownedNames -split '[\r\n]+' | Where-Object {$_})){
            if($name -notin $containers){throw 'Unexpected container in fixture ownership set.'}
            $owned=D cleanupContainerOwner @('inspect',$name,'--format',('{{ index .Config.Labels "rowad.rehearsal127" }}'))
            if($owned -ne $runId){throw 'Container cleanup ownership mismatch.'}
            [void](D cleanupContainer @('rm','-f',$name))
        }
        $ownedVolumes=D cleanupVolumeList @('volume','ls','--filter',('label='+$label),'--format','{{.Name}}')
        foreach($volume in @($ownedVolumes -split '[\r\n]+' | Where-Object {$_})){
            if($volume -notin $volumes){throw 'Unexpected volume in fixture ownership set.'}
            $owned=D cleanupVolumeOwner @('volume','inspect',$volume,'--format','{{ index .Labels "rowad.rehearsal127" }}')
            if($owned -ne $runId){throw 'Volume cleanup ownership mismatch.'}
            [void](D cleanupVolume @('volume','rm',$volume))
        }
        $remainingContainers=D remainingOwnedContainers @('ps','-aq','--filter',('label='+$label))
        $remainingVolumes=D remainingOwnedVolumes @('volume','ls','-q','--filter',('label='+$label))
        Check ownedRuntimeRemoved ([string]::IsNullOrWhiteSpace($remainingContainers) -and [string]::IsNullOrWhiteSpace($remainingVolumes))
        $record.cleanup='PASS'
    }catch{$record.cleanup='FAIL'; $record.cleanupError=$_.Exception.Message; $record.status='FAIL'}
    $record.completedAt=(Get-Date).ToString('o'); Save-Record
}
if($record.status -ne 'PASS'){throw 'Rehearsal failed.'}
Write-Output ("PASS: $($record.checks.Count) disposable checks; cleanup=$($record.cleanup)")
