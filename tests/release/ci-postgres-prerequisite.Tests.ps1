[CmdletBinding()]
param([Parameter(Mandatory)][string]$FixtureRoot,[string]$HistoricalWorkflowPath,[string]$ResultPath)
$ErrorActionPreference='Stop';$PSNativeCommandUseErrorActionPreference=$false
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$FixtureRoot=[IO.Path]::GetFullPath($FixtureRoot)
if($FixtureRoot -notmatch '^C:\\RowadBuildCache\\disposable\\ci-postgres\\[a-f0-9]{32}$' -or (Get-Content -LiteralPath (Join-Path $FixtureRoot 'ROWAD_CI_POSTGRES_QUALIFICATION.marker') -Raw).Trim() -ne 'ROWAD_CI_POSTGRES_QUALIFICATION_ONLY_V1'){throw 'Owned CI prerequisite qualification fixture required.'}
$installer=Join-Path $repo 'deployment/scripts/Install-CiPostgres.ps1'
$receipt=Get-Content -LiteralPath (Join-Path $FixtureRoot 'tools/postgres-install.json') -Raw|ConvertFrom-Json -AsHashtable
$pgBin=[string]$receipt.pgBin;$archive=Join-Path $FixtureRoot ('tools/'+$receipt.archiveFile)
$results=[Collections.Generic.List[object]]::new();$cluster=Join-Path $FixtureRoot 'cluster';$started=$false
$saved=@{};foreach($key in @('GITHUB_ENV','PGBIN','ROWAD_CI_PG_BIN')){$saved[$key]=[Environment]::GetEnvironmentVariable($key,'Process')}
function Sha([string]$Path){(Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()}
function Checked([string]$Step){if($LASTEXITCODE -ne 0){throw "$Step failed (exit $LASTEXITCODE)."}}
function Pass([string]$Name){$results.Add(@{name=$Name;state='PASS'});Write-Output "PASS $Name"}
function Reject([string]$Name,[scriptblock]$Action,[string]$Pattern){
 $before=Get-Content -LiteralPath $env:GITHUB_ENV -Raw;$oldBin=$env:PGBIN;$oldCiBin=$env:ROWAD_CI_PG_BIN
 try{& $Action|Out-Null;throw 'Expected rejection did not occur.'}catch{if($_.Exception.Message -notmatch $Pattern){throw};$message=$_.Exception.Message}
 if((Get-Content -LiteralPath $env:GITHUB_ENV -Raw) -cne $before -or $env:PGBIN -cne $oldBin -or $env:ROWAD_CI_PG_BIN -cne $oldCiBin){throw 'Failed provisioning changed environment exports.'}
 $results.Add(@{name=$Name;state='PASS';rejection=$message});Write-Output "PASS $Name"
}
function Assert-CiWorkflow([string]$Text){
 if($Text -notmatch '(?ms)^  full-suite:\s*\r?\n(?<job>.*)$'){throw 'Full-suite CI job missing.'}
 $job=$Matches.job;$install=$job.IndexOf('& ./deployment/scripts/Install-CiPostgres.ps1');$suite=$job.IndexOf('& ./deployment/scripts/test.ps1 -FreshDatabase -ConnectedDependencies')
 if($install -lt 0 -or $suite -le $install){throw 'CI must provision PostgreSQL before the database suite.'}
 if($job -notmatch '\$env:ROWAD_CI_PG_BIN\s*=\s*\$env:PGBIN' -or $job -notmatch 'pg_config\.exe.*--version'){throw 'Provisioned PG path/version guard is not consumed.'}
}
function Sql([string]$Database,[string]$Query){$value=& (Join-Path $pgBin 'psql.exe') -X -w -At -v ON_ERROR_STOP=1 -h 127.0.0.1 -p $port -U postgres -d $Database -c $Query|Out-String;Checked 'Owned CI test SQL';$value.Trim()}
try{
 $declared=Get-Content -LiteralPath (Join-Path $repo 'deployment/build-toolchain.json') -Raw|ConvertFrom-Json
 if($receipt.postgresVersion -ne '17.11' -or $declared.postgres -ne '17.11' -or (Sha $archive) -ne $receipt.archiveSha256 -or $receipt.archiveSha256 -ne (@($declared.archives|Where-Object directory -eq postgres)[0]).sha256 -or $receipt.tools.Count -ne 7 -or $receipt.serviceInstalled -or $receipt.databaseCreated){throw 'Provisioned receipt does not match declared tested toolset.'}
 foreach($tool in $receipt.tools.Keys){if((Sha (Join-Path $pgBin ($tool+'.exe'))) -ne $receipt.tools[$tool].sha256){throw 'Provisioned tool changed.'}}
 Pass 'Exact archive and all seven native tools verified'
 $actualEnv=[IO.File]::ReadAllText((Join-Path $FixtureRoot 'github-env'))
 if($actualEnv -cne "PGBIN=$pgBin`nROWAD_CI_PG_BIN=$pgBin`n"){throw 'GitHub environment file does not export the validated path.'}
 Pass 'PGBIN and ROWAD_CI_PG_BIN exported for subsequent steps'
 Assert-CiWorkflow (Get-Content -LiteralPath (Join-Path $repo '.github/workflows/ci.yml') -Raw);Pass 'Current CI provisions before consuming PostgreSQL'
 $env:GITHUB_ENV=Join-Path $FixtureRoot 'negative-github-env';[IO.File]::WriteAllText($env:GITHUB_ENV,"UNCHANGED=1`n")
 $env:PGBIN='unusable-inherited-pg';$env:ROWAD_CI_PG_BIN='unusable-inherited-pg'
 if($HistoricalWorkflowPath){Reject 'Original undeclared-prerequisite workflow fails regression' {Assert-CiWorkflow (Get-Content -LiteralPath $HistoricalWorkflowPath -Raw)} 'must provision PostgreSQL'}
 $corrupt=Join-Path $FixtureRoot 'corrupt.zip';[IO.File]::WriteAllText($corrupt,'not the pinned PostgreSQL archive')
 Reject 'Checksum mismatch refuses extraction and environment export' {& $installer -ArchivePath $corrupt -Destination (Join-Path $FixtureRoot 'bad-checksum')} 'SHA-256 mismatch'
 if(Test-Path -LiteralPath (Join-Path $FixtureRoot 'bad-checksum/pgsql')){throw 'Corrupt archive was extracted.'}
 $existing=Join-Path $FixtureRoot 'existing';New-Item -ItemType Directory -Path $existing|Out-Null;Set-Content -LiteralPath (Join-Path $existing 'sentinel') -Value 'KEEP';$sentinelHash=Sha (Join-Path $existing 'sentinel')
 Reject 'Existing installation refuses replacement' {& $installer -ArchivePath $archive -Destination $existing} 'destination must be fresh'
 if((Sha (Join-Path $existing 'sentinel')) -ne $sentinelHash){throw 'Existing destination changed.'}
 $target=Join-Path $FixtureRoot 'owned-junction-target';New-Item -ItemType Directory -Path $target|Out-Null
 $link=Join-Path $FixtureRoot 'linked-parent';New-Item -ItemType Junction -Path $link -Target $target|Out-Null
 Reject 'Linked destination parent refused' {& $installer -ArchivePath $archive -Destination (Join-Path $link 'tools')} 'Linked PostgreSQL tool destination parent'
 $wrongRepo=Join-Path $FixtureRoot 'wrong-version-repo';New-Item -ItemType Directory -Path (Join-Path $wrongRepo 'deployment/scripts') -Force|Out-Null
 Copy-Item -LiteralPath $installer -Destination (Join-Path $wrongRepo 'deployment/scripts/Install-CiPostgres.ps1')
 $wrong=Get-Content -LiteralPath (Join-Path $repo 'deployment/build-toolchain.json') -Raw|ConvertFrom-Json -AsHashtable;$wrong.postgres='17.12'
 [IO.File]::WriteAllText((Join-Path $wrongRepo 'deployment/build-toolchain.json'),($wrong|ConvertTo-Json -Depth 8))
 Reject 'Native version mismatch refuses environment export' {& (Join-Path $wrongRepo 'deployment/scripts/Install-CiPostgres.ps1') -ArchivePath $archive -Destination (Join-Path $FixtureRoot 'wrong-version-tools')} 'tool version mismatch'
 $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0);try{$listener.Start();$port=$listener.LocalEndpoint.Port}finally{$listener.Stop()}
 & (Join-Path $pgBin 'initdb.exe') -D $cluster -U postgres -A trust -E UTF8 --no-instructions *> (Join-Path $FixtureRoot 'initdb.log');Checked 'Fresh CI smoke initdb'
 Set-Content -LiteralPath (Join-Path $cluster 'ROWAD_CI_TEST_ONLY.marker') -Value 'ROWAD_CI_PREREQUISITE_SMOKE_ONLY_V1'
 $launcher=Start-Process -FilePath (Join-Path $pgBin 'pg_ctl.exe') -ArgumentList @('-D',$cluster,'-o',("`"-h 127.0.0.1 -p $port`""),'-l',(Join-Path $FixtureRoot 'postgres.log'),'-w','start') -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $FixtureRoot 'start.log') -RedirectStandardError (Join-Path $FixtureRoot 'start-error.log')
 $launcher.WaitForExit();if($launcher.ExitCode -ne 0){throw 'Fresh CI smoke PostgreSQL failed to start.'};$started=$true
 if([IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory')) -ne [IO.Path]::GetFullPath($cluster) -or (Sql postgres 'SHOW server_version') -ne '17.11'){throw 'Wrong physical CI smoke cluster/version.'}
 Pass 'Fresh loopback PostgreSQL 17.11 initializes and starts'
 [void](Sql postgres 'CREATE DATABASE ci_source');[void](Sql ci_source "CREATE TABLE prerequisite_probe(id integer PRIMARY KEY, value text NOT NULL); INSERT INTO prerequisite_probe VALUES(1,'verified ci toolset');")
 $dump=Join-Path $FixtureRoot 'probe.dump'
 & (Join-Path $pgBin 'pg_dump.exe') -w -h 127.0.0.1 -p $port -U postgres -d ci_source -Fc -f $dump;Checked 'Actual pinned pg_dump'
 [void](Sql postgres 'CREATE DATABASE ci_restored')
 & (Join-Path $pgBin 'pg_restore.exe') -w -h 127.0.0.1 -p $port -U postgres -d ci_restored --exit-on-error --no-owner $dump;Checked 'Actual pinned pg_restore'
 if((Sql ci_restored "SELECT id::text||'|'||value FROM prerequisite_probe") -ne '1|verified ci toolset'){throw 'CI prerequisite archive restore differs.'}
 Pass 'psql pg_dump and pg_restore round trip on fresh databases'
}finally{
 if($started){if([IO.Path]::GetFullPath((Sql postgres 'SHOW data_directory')) -ne [IO.Path]::GetFullPath($cluster) -or (Get-Content -LiteralPath (Join-Path $cluster 'ROWAD_CI_TEST_ONLY.marker') -Raw).Trim() -ne 'ROWAD_CI_PREREQUISITE_SMOKE_ONLY_V1'){throw 'Refuse to stop an unowned database.'}; & (Join-Path $pgBin 'pg_ctl.exe') -D $cluster -m fast -w stop *> (Join-Path $FixtureRoot 'stop.log');Checked 'Stop owned CI smoke cluster'}
 foreach($key in $saved.Keys){[Environment]::SetEnvironmentVariable($key,$saved[$key],'Process')}
}
& (Join-Path $pgBin 'pg_ctl.exe') -D $cluster status *> $null;if($LASTEXITCODE -ne 3){throw 'CI smoke server is still running.'}
Pass 'Owned CI smoke PostgreSQL is stopped'
$result=@{instruction=28;state='PASS_CI_POSTGRES_PREREQUISITE';fixtureRoot=$FixtureRoot;tests=$results.Count;failures=0;results=@($results.ToArray());receiptSha256=(Sha (Join-Path $FixtureRoot 'tools/postgres-install.json'));installerSha256=(Sha $installer);workflowSha256=(Sha (Join-Path $repo '.github/workflows/ci.yml'));testSha256=(Sha $PSCommandPath);postgresVersion='17.11';archiveSha256=$receipt.archiveSha256;databaseStopped=$true;productionTouched=$false;hostedGitHubExecution='NOT RUN';fullAcceptance='NOT RUN';launch='NOT APPROVED'}
if(-not $ResultPath){$ResultPath=Join-Path $FixtureRoot 'result.json'}
[IO.File]::WriteAllText($ResultPath,($result|ConvertTo-Json -Depth 10),[Text.UTF8Encoding]::new($false))
Write-Output "PASS $($results.Count) CI PostgreSQL prerequisite checks; retained fixture $FixtureRoot"
