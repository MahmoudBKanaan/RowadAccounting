[CmdletBinding()]
param([string]$ResultPath,[switch]$UpgradeCopies,[switch]$StartupResilience,[switch]$RoleSeparation,[switch]$ProductionStartup,[switch]$CommercialLocks,[switch]$NumberAllocation,[switch]$ProductionScale,[switch]$PermissionMatrix,[switch]$CredentialSessions,[switch]$StaleSessions,[switch]$TechnicianConfidentiality,[switch]$ReuseVerifiedHostTools)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
if(-not $IsWindows -or -not [Environment]::Is64BitProcess -or $PSVersionTable.PSVersion.Major -lt 7){throw 'Windows x64 PowerShell 7 required.'}
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$catalog=Get-Content -LiteralPath (Join-Path $repo 'docs/dependency-inputs.json') -Raw|ConvertFrom-Json -AsHashtable
if($catalog.instruction -ne 26 -or $catalog.softwareInputsVerified -ne $true){throw 'Verified connected input catalog required.'}
$vault=[IO.Path]::GetFullPath([string]$catalog.inputRoot)
if(@(@($UpgradeCopies,$StartupResilience,$RoleSeparation,$ProductionStartup,$CommercialLocks,$NumberAllocation,$ProductionScale,$PermissionMatrix,$CredentialSessions,$StaleSessions,$TechnicianConfidentiality)|Where-Object{$_}).Count -gt 1){throw 'Select exactly one qualification mode.'}
$scope=if($UpgradeCopies){'database-upgrade-copies'}elseif($StartupResilience){'migration-startup-resilience'}elseif($RoleSeparation){'database-role-separation'}elseif($ProductionStartup){'production-startup-policy'}elseif($CommercialLocks){'commercial-locks'}elseif($NumberAllocation){'number-allocation-recovery'}elseif($ProductionScale){'production-scale-integrity'}elseif($PermissionMatrix){'permission-matrix'}elseif($CredentialSessions){'credential-session-lifecycle'}elseif($StaleSessions){'stale-session-authorization'}elseif($TechnicianConfidentiality){'technician-confidentiality'}else{'fresh-migration-chain'}
if($ReuseVerifiedHostTools -and -not $TechnicianConfidentiality){throw 'Shared verified tool mode is confined to technician qualification.'}
$id=[guid]::NewGuid().ToString('N');$root=Join-Path (Join-Path 'C:\RowadBuildCache\disposable' $scope) $id
function NoLinks([string]$Path){$walk=[IO.Path]::GetFullPath($Path);while($walk){if(([IO.File]::Exists($walk) -or [IO.Directory]::Exists($walk)) -and ([IO.File]::GetAttributes($walk) -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked input or fixture path refused.'};$walk=[IO.Path]::GetDirectoryName($walk)}}
NoLinks $root;NoLinks $vault
if(Test-Path -LiteralPath $root){throw 'Fresh fixture already exists.'}
New-Item -ItemType Directory -Path $root|Out-Null
Set-Content -LiteralPath (Join-Path $root 'ROWAD_FRESH_MIGRATION.marker') -Value $id
$source=Join-Path $root 'source';$steps=[Collections.Generic.List[object]]::new();$checks=[Collections.Generic.List[string]]::new()
$allReports=[Collections.Generic.List[object]]::new()
$record=@{schemaVersion=1;instruction=33;result='RUNNING';fixtureRoot=$root;runId=$id;steps=@();checks=@();productionTouched=$false;launchApproved=$false;startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')}
if($UpgradeCopies){$record.instruction=34;$record.qualification='data-bearing historical whole-database copies';$record.realDeploymentCopies=$false}
if($StartupResilience){$record.instruction=35;$record.qualification='native migration interruption, retry and application readiness';$record.realDeploymentCopies=$false}
if($RoleSeparation){$record.instruction=36;$record.qualification='separate database roles, runtime boundaries and limited-role backup/restore';$record.realDeploymentCopies=$false}
if($ProductionStartup){$record.instruction=37;$record.qualification='production profile Flyway, Hibernate validation and disabled startup initializers';$record.realDeploymentCopies=$false}
if($CommercialLocks){$record.instruction=38;$record.qualification='real HTTPS API and runtime SQL commercial/review/deletion guards';$record.realDeploymentCopies=$false}
if($NumberAllocation){$record.instruction=39;$record.qualification='four independent business number namespaces, native recovery and concurrency';$record.realDeploymentCopies=$false}
if($ProductionScale){$record.instruction=40;$record.qualification='agreed synthetic 100000 orders and 50000 tasks: dates, decimals, foreign keys, deletion and measured queries';$record.realDeploymentCopies=$false}
if($PermissionMatrix){$record.instruction=41;$record.qualification='executable 24-principal HTTPS permission and record scope matrix';$record.realDeploymentCopies=$false}
if($CredentialSessions){$record.instruction=42;$record.qualification='real HTTPS bootstrap, credential, throttle and JDBC session lifecycle';$record.realDeploymentCopies=$false}
if($StaleSessions){$record.instruction=44;$record.qualification='real HTTPS stale-session, current-grant download and all nine keyed-command replays';$record.realDeploymentCopies=$false}
if($TechnicianConfidentiality){$record.instruction=45;$record.qualification='real HTTPS technician financial data boundaries and independently delegated ALL reports';$record.realDeploymentCopies=$false}
$keys=@('JAVA_HOME','Path','MAVEN_SKIP_RC','MAVEN_USER_HOME','MAVEN_CONFIG','MAVEN_OPTS','MAVEN_ARGS','MAVEN_DEBUG_OPTS')
$keys+=@('ROWAD_TECHNICIAN_CONFIDENTIALITY_RUN_ID','ROWAD_TECHNICIAN_CONFIDENTIALITY_ROOT','ROWAD_STALE_SESSION_RUN_ID','ROWAD_STALE_SESSION_ROOT','ROWAD_CREDENTIAL_SESSION_RUN_ID','ROWAD_CREDENTIAL_SESSION_ROOT','ROWAD_CREDENTIAL_PWSH','ROWAD_PERMISSION_MATRIX_RUN_ID','ROWAD_PERMISSION_MATRIX_ROOT','ROWAD_PRODUCTION_SCALE_RUN_ID','ROWAD_PRODUCTION_SCALE_ROOT','ROWAD_NUMBER_ALLOCATION_RUN_ID','ROWAD_NUMBER_ALLOCATION_ROOT','ROWAD_NUMBER_PGBIN','ROWAD_NUMBER_PWSH','ROWAD_COMMERCIAL_LOCKS_RUN_ID','ROWAD_COMMERCIAL_LOCKS_ROOT','ROWAD_PRODUCTION_STARTUP_RUN_ID','ROWAD_ROLE_SEPARATION_RUN_ID','ROWAD_ROLE_PGBIN','ROWAD_STARTUP_RESILIENCE_RUN_ID','ROWAD_UPGRADE_MATRIX_RUN_ID','ROWAD_UPGRADE_PGBIN','ROWAD_DB_URL','ROWAD_DB_MIGRATION_USER','ROWAD_DB_RUNTIME_USER','ROWAD_DB_MIGRATION_PASSWORD','ROWAD_DB_RUNTIME_PASSWORD','ROWAD_TEST_CLUSTER_DIR','ROWAD_UPLOAD_ROOT','ROWAD_TEST_EVIDENCE_DIR')
$keys+=@([Environment]::GetEnvironmentVariables('Process').Keys|Where-Object{[string]$_ -like 'ROWAD_*' -or [string]$_ -like 'PG*'})
$saved=@{};foreach($key in $keys|Sort-Object -Unique){$saved[$key]=[Environment]::GetEnvironmentVariable($key,'Process')}
$mutex=[Threading.Mutex]::new($false,'Global\RowadDisposableTestCluster0205');$locked=$false;$started=$false
function Sha([string]$Path){
 # Windows may briefly retain inherited native log handles after pg_ctl stop.
 # Retry only sharing/lock violations; never turn a missing/failed hash into success.
 for($attempt=0;;$attempt++){
  try{return (Get-FileHash -LiteralPath $Path -Algorithm SHA256 -ErrorAction Stop).Hash.ToLowerInvariant()}
  catch{if($_.Exception -isnot [IO.IOException] -or (($_.Exception.HResult -band 0xffff) -notin 32,33) -or $attempt -ge 20){throw};Start-Sleep -Milliseconds 250}
 }
}
function Save {$record.steps=@($steps.ToArray());$record.checks=@($checks.ToArray());$record|ConvertTo-Json -Depth 30|Set-Content -LiteralPath (Join-Path $root 'result.json') -Encoding utf8}
function Check([bool]$Condition,[string]$Name){if(-not $Condition){throw "Verification failed: $Name"};$checks.Add($Name)}
$catalogFiles=@{};foreach($file in $catalog.files){$catalogFiles[[string]$file.relative]=$file}
function Verified([string]$Relative){
 if(-not $catalogFiles.ContainsKey($Relative)){throw "Uncatalogued dependency: $Relative"}
 $path=Join-Path $vault $Relative;NoLinks $path;$item=$catalogFiles[$Relative]
 if((Get-Item -LiteralPath $path).Length -ne [long]$item.bytes -or (Sha $path) -ne $item.sha256){throw "Dependency checksum mismatch: $Relative"}
 $path
}
function Inputs {
 $paths=@(Get-ChildItem -LiteralPath (Join-Path $repo 'backend') -File -Force -Recurse|Where-Object{[IO.Path]::GetRelativePath($repo,$_.FullName).Replace('\','/') -notmatch '(^|/)(target|\.git)(/|$)'})
 foreach($relative in @('deployment/build-toolchain.json','docs/KNOWLEDGE_BASE.md','docs/dependency-inputs.json','tests/release/fresh-migration-chain.Tests.ps1','tests/release/fresh-migration-inventory.sql','tests/release/database-upgrade-copies.Tests.ps1','tests/release/migration-startup-resilience.Tests.ps1','tests/release/database-role-separation.Tests.ps1','tests/release/production-startup-policy.Tests.ps1','tests/release/commercial-locks.Tests.ps1','tests/release/number-allocation-recovery.Tests.ps1','tests/release/production-scale-integrity.Tests.ps1','tests/release/permission-matrix.Tests.ps1','tests/release/credential-session-lifecycle.Tests.ps1','tests/release/stale-session-authorization.Tests.ps1','tests/release/technician-confidentiality.Tests.ps1','tests/release/number-sequence-state-probe.ps1','deployment/scripts/Restore-NumberSequences.ps1','deployment/compose.yaml','deployment/scripts/setup.ps1','deployment/scripts/Restore-Host.ps1','deployment/scripts/Restore-RuntimeStage.ps1','deployment/maintenance-entrypoint.sh')){$paths+=Get-Item -LiteralPath (Join-Path $repo $relative)}
 foreach($file in $paths){NoLinks $file.FullName;if($file.Name -eq '.env' -or $file.Extension -in '.key','.pem','.pfx','.dump','.bak'){throw 'Protected build input refused.'};@{relative=[IO.Path]::GetRelativePath($repo,$file.FullName).Replace('\','/');sha256=Sha $file.FullName;bytes=$file.Length}}
}
function Run([string]$Name,[string]$Exe,[string[]]$Arguments,[string]$Directory=$root){
 $entry=@{name=$Name;command=@($Exe)+$Arguments;workingDirectory=$Directory;startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');exitCode=$null;result='RUNNING';log=Join-Path $root ($Name+'.log')};$steps.Add($entry);Save
 Push-Location $Directory
 try{& $Exe @Arguments *> $entry.log;$entry.exitCode=$LASTEXITCODE;if($null -eq $entry.exitCode -or $entry.exitCode -ne 0){throw "$Name failed: native exit $($entry.exitCode)"};$entry.result='PASS'}
 catch{$entry.result='FAIL';throw}
 finally{Pop-Location;$entry.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');if(Test-Path -LiteralPath $entry.log){$entry.logSha256=Sha $entry.log};Save}
 Write-Host "PASS $Name"
}
function Sql([string]$Name,[string]$Query,[string]$Database='rowad_test_0205'){
 $file=Join-Path $root ($Name+'-query.txt');[IO.File]::WriteAllText($file,$Query,[Text.UTF8Encoding]::new($false))
 Run $Name (Join-Path $pgBin 'psql.exe') @('-X','-q','-A','-t','-v','ON_ERROR_STOP=1','-h','127.0.0.1','-p','55435','-U','postgres','-d',$Database,'-f',$file)
 $output=Get-Content -LiteralPath (Join-Path $root ($Name+'.log')) -Raw
 if([string]::IsNullOrEmpty($output)){return [string]::Empty}
 $output.Trim()
}
function CollectReports([string]$Phase){
 $destination=Join-Path $root ($Phase+'-junit');New-Item -ItemType Directory -Path $destination|Out-Null
 foreach($file in Get-ChildItem -LiteralPath (Join-Path $source 'backend/target/surefire-reports') -File -Filter 'TEST-*.xml'){
  Copy-Item -LiteralPath $file.FullName -Destination $destination
  [xml]$xml=Get-Content -LiteralPath $file.FullName -Raw
  $allReports.Add(@{phase=$Phase;name=[string]$xml.testsuite.name;tests=[int]$xml.testsuite.tests;failures=[int]$xml.testsuite.failures;errors=[int]$xml.testsuite.errors;skipped=[int]$xml.testsuite.skipped;path=Join-Path $destination $file.Name;sha256=Sha $file.FullName})
 }
}
function Read-JavaQualification([string]$Path) {
 $propertiesDocument = [xml]([IO.File]::ReadAllText($Path))
 $facts=@{}
 foreach($entry in $propertiesDocument.properties.entry){$facts[[string]$entry.key]=[string]$entry.'#text'}
 $facts.evidencePath=$Path;$facts.sha256=Sha $Path
 return $facts
}
function AssertHistory($History){
 if(@($History).Count -ne $migrations.Count){throw 'Missing or extra Flyway history.'}
 for($i=0;$i -lt $migrations.Count;$i++){$h=$History[$i];$m=$migrations[$i];if($h.version -ne [string]$m.version -or $h.installed_rank -ne $i+1 -or $h.script -ne $m.script -or $h.type -ne 'SQL' -or $h.success -ne $true -or $null -eq $h.checksum){throw 'Failed, duplicate, reordered or mismatched migration history.'}}
}
function AssertInventory($Inventory){
 AssertHistory $Inventory.history
 Check ($Inventory.serverVersion -eq '17.11' -and $Inventory.database -eq 'rowad_test_0205') 'Actual native PostgreSQL 17.11 and fixed disposable database'
 Check ((@($Inventory.tables|Where-Object owner -ne 'rowad_migrator')).Count -eq 0) 'Every application/history table owned by migrator'
 foreach($kind in @('tables','functions','indexes','triggers','sequences')){
  $names=@($expected[$kind]);$actual=if($kind -eq 'sequences'){@($Inventory[$kind].sequencename)}else{@($Inventory[$kind].name)}
  Check ((@($names|Where-Object{$_ -notin $actual})).Count -eq 0) "All source-declared $kind installed"
 }
 Check ($Inventory.tables.Count -eq $expected.tables.Count+1 -and $Inventory.functions.Count -eq $expected.functions.Count -and $Inventory.triggers.Count -eq $expected.triggers.Count) 'Exact tables plus Flyway history, functions and non-internal triggers'
 foreach($function in $Inventory.functions){Check (($function.body.Replace("`r`n","`n").Trim()) -ceq $expected.bodies[$function.name]) "Latest function body: $($function.name)"}
 Check ((@($Inventory.indexes|Where-Object{-not $_.valid -or -not $_.ready -or -not $_.live})).Count -eq 0) 'No invalid, unready or dead indexes'
 Check ((@($Inventory.constraints|Where-Object{-not $_.validated})).Count -eq 0) 'All constraints validated, including V37 review constraints'
 Check ((@($Inventory.triggers|Where-Object enabled -ne 'O')).Count -eq 0) 'All business triggers enabled for ordinary writes'
 foreach($name in @('sales_order_totals_match_lines','order_line_totals_match_order','sales_order_finance_consistent','invoice_finance_consistent','payment_finance_consistent','refund_finance_consistent','receipt_finance_consistent','production_task_design_required','task_attachment_design_required','sales_order_review_match','order_line_review_match')){
  Check ((@($Inventory.triggers|Where-Object{$_.name -eq $name -and $_.deferrable -and $_.initiallyDeferred})).Count -eq 1) "Deferred reconciliation trigger: $name"
 }
 Check (-not $Inventory.runtimeSchemaCreate -and -not $Inventory.runtimeMigratorMember) 'Runtime cannot create schema objects or assume migration role'
 Check ((@($Inventory.roles|Where-Object{$_.rolsuper -or $_.rolcreaterole -or $_.rolcreatedb -or $_.rolreplication -or $_.rolbypassrls -or -not $_.rolcanlogin})).Count -eq 0) 'Application database logins have no elevated cluster privileges'
 Check ((@($Inventory.runtimePrivileges|Where-Object{$_.truncate -or $_.references -or $_.trigger})).Count -eq 0) 'Runtime has no table TRUNCATE, REFERENCES or TRIGGER grants'
 Check ((@($Inventory.runtimePrivileges|Where-Object{$_.table -eq 'flyway_schema_history' -and ($_.select -or $_.insert -or $_.update -or $_.delete)})).Count -eq 0) 'Runtime cannot read or mutate Flyway history'
 foreach($table in @('order_payment','order_refund','invoice','receipt','task_order_line_claim','order_review_event')){Check ((@($Inventory.runtimePrivileges|Where-Object{$_.table -eq $table -and ($_.update -or $_.delete)})).Count -eq 0) "Immutable history table grants: $table"}
 Check ((@($Inventory.runtimePrivileges|Where-Object{$_.table -eq 'file_object' -and $_.select -and $_.insert -and $_.delete -and -not $_.update})).Count -eq 1) 'Verified file metadata has no table-wide UPDATE; unused-file cleanup DELETE retained'
 foreach($table in @('complaint','complaint_attachment','task_order_line','task_line_application_option')){Check ((@($Inventory.runtimePrivileges|Where-Object{$_.table -eq $table -and $_.select -and $_.insert})).Count -eq 1) "Current business table grants: $table"}
 Check ((@($Inventory.columnGrants|Where-Object{$_.table_name -eq 'invoice' -and $_.column_name -eq 'snapshot_json' -and $_.privilege_type -eq 'UPDATE'})).Count -eq 0) 'Runtime cannot update financial JSON snapshots'
 Check ((@($Inventory.constraints|Where-Object name -in 'order_payment_order_id_key','receipt_order_id_key')).Count -eq 0) 'Obsolete one-payment/order uniqueness removed by V42'
 Check ((@($Inventory.constraints|Where-Object{$_.table -eq 'receipt' -and $_.type -eq 'u' -and $_.definition -match '^UNIQUE \(payment_id\)$'})).Count -eq 1) 'One receipt per payment retained'
 Check ((@($Inventory.constraints|Where-Object{$_.name -eq 'complaint_decision_complete' -and $_.definition -match 'decision_reply IS NOT NULL'})).Count -eq 1) 'V46 decision reply null protection installed'
 Check ((@($Inventory.constraints|Where-Object{$_.name -eq 'sales_order_status_check' -and $_.definition -match 'PARTIALLY_PAID'})).Count -eq 1) 'Installment payment status constraint installed'
}
Save
try{
 foreach($key in $saved.Keys){if($key -like 'ROWAD_*' -or $key -like 'PG*'){[Environment]::SetEnvironmentVariable($key,$null,'Process')}}
 $before=@(Inputs|Sort-Object relative);$before|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $root 'source-inputs.json')
 foreach($file in $before){$destination=Join-Path $source $file.relative;New-Item -ItemType Directory -Path ([IO.Path]::GetDirectoryName($destination)) -Force|Out-Null;Copy-Item -LiteralPath (Join-Path $repo $file.relative) -Destination $destination;Check ((Sha $destination) -eq $file.sha256) "Copied working-tree input: $($file.relative)"}
 $record.source=@{embeddedBaselineHead='f766f2a707ce336fdc6f4cc8cf7593511aab155a';uploadedArchiveSha256='cdb41bb3be09b41318f7539f4c80d923cecd49071af139110ae7e822e21ccc43';sourceManifestSha256=Sha (Join-Path $root 'source-inputs.json');workingTreeCopied=$true;sourceCopy=$source}
 $head=& git.exe -C $repo rev-parse HEAD;if($LASTEXITCODE -ne 0){throw 'Git source identity unavailable'};$record.source.actualHead=([string]$head).Trim()
 $status=& git.exe -C $repo status --porcelain=v1;if($LASTEXITCODE -ne 0){throw 'Git status unavailable'};$record.source.workingTreeClean=@($status).Count -eq 0
 $toolchain=Get-Content -LiteralPath (Join-Path $source 'deployment/build-toolchain.json') -Raw|ConvertFrom-Json
 if($ReuseVerifiedHostTools){
  # Verify every extracted vendor file against the pinned archive, including exact inventory.
  # This avoids duplicate vendor tool trees on a constrained qualification host; no reserve is lowered.
  $shared=@{java='C:\RowadBuildTools\temurin-21.0.12.1';postgres='C:\RowadBuildTools\postgresql-17.11'}
  $measured=[Collections.Generic.List[object]]::new()
  foreach($kind in @('java','postgres')){
   $archive=@($toolchain.archives|Where-Object directory -eq $kind)[0];$zip=Verified ('tool-archives/'+$archive.file);Check ((Sha $zip) -eq $archive.sha256) "Declared shared $kind archive pin"
   $destination=[IO.Path]::GetFullPath($shared[$kind]);NoLinks $destination
   $opened=[IO.Compression.ZipFile]::OpenRead($zip);$count=0
   try{foreach($entry in $opened.Entries){if($entry.FullName.EndsWith('/')){continue};$relative=$entry.FullName.Replace('/','\');$target=[IO.Path]::GetFullPath((Join-Path $destination $relative));if(-not $target.StartsWith($destination+'\',[StringComparison]::OrdinalIgnoreCase)){throw 'Tool archive entry escapes verified root'};NoLinks $target
    $stream=$entry.Open();try{$expectedSha=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($stream)).ToLowerInvariant()}finally{$stream.Dispose()}
    if((Get-Item -LiteralPath $target).Length -ne $entry.Length -or (Sha $target) -ne $expectedSha){throw "Shared tool differs from vendor archive: $relative"}
    $measured.Add(@{kind=$kind;path=$target;bytes=$entry.Length;sha256=$expectedSha});$count++
   }}finally{$opened.Dispose()}
   if(@(Get-ChildItem -LiteralPath $destination -File -Force -Recurse).Count -ne $count){throw 'Shared tool inventory contains missing or additional files'}
  }
  $manifest=Join-Path $root 'verified-shared-tools.json';$measured.ToArray()|ConvertTo-Json -Depth 5|Set-Content -LiteralPath $manifest
  $record.sharedTools=@{verifiedAgainstPinnedArchives=$true;fileCount=$measured.Count;path=$manifest;sha256=Sha $manifest}
  $jdk=Join-Path $shared.java 'jdk-21.0.12.1+1';$pgBin=Join-Path $shared.postgres 'pgsql/bin'
 }else{
 foreach($kind in @('java','postgres')){$archive=@($toolchain.archives|Where-Object directory -eq $kind)[0];$zip=Verified ('tool-archives/'+$archive.file);Check ((Sha $zip) -eq $archive.sha256) "Declared $kind archive pin";$destination=Join-Path $root "tools/$kind";New-Item -ItemType Directory -Path $destination|Out-Null;[IO.Compression.ZipFile]::ExtractToDirectory($zip,$destination)}
 $jdk=Join-Path $root 'tools/java/jdk-21.0.12.1+1';$pgBin=Join-Path $root 'tools/postgres/pgsql/bin'
 }
 $env:JAVA_HOME=$jdk;$env:Path=(Join-Path $jdk 'bin')+';'+$env:Path
 $env:MAVEN_SKIP_RC='true';$env:MAVEN_CONFIG='';$env:MAVEN_OPTS='';$env:MAVEN_ARGS='';$env:MAVEN_DEBUG_OPTS=''
 Run 'java-version' (Join-Path $jdk 'bin/java.exe') @('--version');Run 'postgres-version' (Join-Path $pgBin 'postgres.exe') @('--version');Run 'powershell-version' (Join-Path $PSHOME 'pwsh.exe') @('-NoProfile','-Command','$PSVersionTable | ConvertTo-Json')
 Check ((Get-Content -LiteralPath (Join-Path $root 'java-version.log') -Raw) -match '21\.0\.12\.1') 'Executed Java matches source toolchain'
 Check ((Get-Content -LiteralPath (Join-Path $root 'postgres-version.log') -Raw).Trim() -eq 'postgres (PostgreSQL) 17.11') 'Executed PostgreSQL matches source toolchain'
 $mavenRepo=Join-Path $root 'maven-repository';$entries=@($catalog.files|Where-Object relative -like 'licensed-maven-repository/*');Check ($entries.Count -eq 1142) 'Complete licensed Maven dependency closure'
 foreach($entry in $entries){$original=Verified $entry.relative;$destination=Join-Path $mavenRepo $entry.relative.Substring('licensed-maven-repository/'.Length);[void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($destination));[IO.File]::Copy($original,$destination);if((Sha $destination) -ne $entry.sha256){throw 'Copied dependency mismatch'}}
 $properties=@{};foreach($line in Get-Content -LiteralPath (Join-Path $source 'backend/.mvn/wrapper/maven-wrapper.properties')){if($line -match '^([^=#]+)=(.*)$'){$properties[$Matches[1]]=$Matches[2]}}
 $distribution=Verified 'maven-wrapper/apache-maven-3.9.16-bin.zip';Check ((Sha $distribution) -eq $properties.distributionSha256Sum -and (Sha (Join-Path $source 'backend/.mvn/wrapper/maven-wrapper.jar')) -eq $properties.wrapperSha256Sum) 'Uploaded wrapper and distribution hashes preserved'
 $env:MAVEN_USER_HOME=Join-Path $root 'wrapper-home';$cache=Join-Path $env:MAVEN_USER_HOME 'wrapper/dists/apache-maven-3.9.16-bin/4200fbc6';New-Item -ItemType Directory -Path $cache -Force|Out-Null;Copy-Item -LiteralPath $distribution -Destination (Join-Path $cache 'apache-maven-3.9.16-bin.zip');[IO.Compression.ZipFile]::ExtractToDirectory($distribution,$cache)
 $wrapper=Join-Path $source 'backend/mvnw.cmd';Run 'uploaded-wrapper-version' $wrapper @('--version') (Join-Path $source 'backend');Check ((Get-Content -LiteralPath (Join-Path $root 'uploaded-wrapper-version.log') -Raw) -match 'Apache Maven 3\.9\.16') 'Actual uploaded Maven wrapper distribution'
 $settings=Join-Path $root 'maven-settings.xml';[IO.File]::WriteAllText($settings,'<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0"/>')
 $migrations=@(Get-ChildItem -LiteralPath (Join-Path $source 'backend/src/main/resources/db/migration') -File -Filter 'V*.sql'|ForEach-Object{if($_.Name -notmatch '^V([1-9][0-9]*)__.+\.sql$'){throw 'Unrecognized versioned migration'};@{version=[int]$Matches[1];script=$_.Name;sha256=Sha $_.FullName;path=$_.FullName}}|Sort-Object version)
 Check ($migrations.Count -eq 47 -and (@($migrations.version|Sort-Object -Unique)).Count -eq 47 -and (($migrations.version -join ',') -eq ((1..47) -join ','))) 'Exactly one source migration for every version V1 through V47'
 $migrations|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $root 'migrations.json')
 $expected=@{tables=@();functions=@();indexes=@();triggers=@();sequences=@();bodies=@{}}
 foreach($migration in $migrations){$sql=Get-Content -LiteralPath $migration.path -Raw
  foreach($pair in @(@('tables','(?im)^CREATE TABLE\s+(\w+)'),@('indexes','(?im)^CREATE (?:UNIQUE )?INDEX\s+(\w+)'),@('triggers','(?im)^CREATE (?:CONSTRAINT )?TRIGGER\s+(\w+)'),@('sequences','(?im)^CREATE SEQUENCE\s+(\w+)'))){foreach($match in [regex]::Matches($sql,$pair[1])){$expected[$pair[0]]+= $match.Groups[1].Value.ToLowerInvariant()}}
  foreach($match in [regex]::Matches($sql,'(?is)CREATE (?:OR REPLACE )?FUNCTION\s+(\w+)\s*\(\s*\)\s*RETURNS\s+TRIGGER\s+LANGUAGE\s+plpgsql\s+AS\s+\$\$(.*?)\$\$\s*;')){$name=$match.Groups[1].Value.ToLowerInvariant();$expected.bodies[$name]=$match.Groups[2].Value.Replace("`r`n","`n").Trim()}
 }
 $expected.functions=@($expected.bodies.Keys|Sort-Object);$expected|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $root 'expected-objects.json')
 try{$locked=$mutex.WaitOne(0)}catch [Threading.AbandonedMutexException]{$locked=$true};if(-not $locked){throw 'Another runner owns the disposable test port'}
 $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,55435);try{$listener.Start()}finally{$listener.Stop()}
 $cluster=Join-Path $root 'cluster';Run 'postgres-initdb' (Join-Path $pgBin 'initdb.exe') @('-D',$cluster,'-U','postgres','-A','trust','-E','UTF8','--no-instructions')
 Set-Content -LiteralPath (Join-Path $cluster 'ROWAD_TEST_ONLY.marker') -Value 'ROWAD_DISPOSABLE_TEST_CLUSTER_0205'
 $startArguments=@('-D',$cluster,'-o','"-h 127.0.0.1 -p 55435"','-l',(Join-Path $root 'postgres.log'),'-w','start')
 $startEntry=@{name='postgres-start';command=@((Join-Path $pgBin 'pg_ctl.exe'))+$startArguments;workingDirectory=$root;startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');result='RUNNING';exitCode=$null;log=Join-Path $root 'start.log';errorLog=Join-Path $root 'start-error.log'};$steps.Add($startEntry);Save
 $launcher=Start-Process -FilePath (Join-Path $pgBin 'pg_ctl.exe') -ArgumentList $startArguments -WorkingDirectory $root -WindowStyle Hidden -PassThru -RedirectStandardOutput $startEntry.log -RedirectStandardError $startEntry.errorLog
 $launcher.WaitForExit();$startEntry.exitCode=$launcher.ExitCode;$started=$launcher.ExitCode -eq 0
 $startEntry.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');$startEntry.result=if($started){'PASS'}else{'FAIL'};Save
 # PostgreSQL inherits startup log handles on Windows; hash them after shutdown.
 if(-not $started){throw 'Fresh PostgreSQL startup failed'}
 Check ([IO.Path]::GetFullPath((Sql 'physical-cluster-identity' 'SHOW data_directory;' 'postgres')) -eq [IO.Path]::GetFullPath($cluster)) 'Physical running server is the owned fresh cluster'
 [void](Sql 'create-migration-runtime-roles' 'CREATE ROLE rowad_migrator LOGIN; CREATE ROLE rowad_runtime LOGIN; GRANT pg_read_all_settings TO rowad_migrator;' 'postgres')
 if($RoleSeparation -or $NumberAllocation){[void](Sql 'create-separate-backup-role' 'CREATE ROLE rowad_backup LOGIN; GRANT pg_read_all_data TO rowad_backup;' 'postgres')}
 [void](Sql 'create-fresh-database' 'CREATE DATABASE rowad_test_0205 OWNER rowad_migrator;' 'postgres');[void](Sql 'runtime-schema-usage' 'GRANT USAGE ON SCHEMA public TO rowad_runtime;')
 if($RoleSeparation){[void](Sql 'production-equivalent-connect-policy' 'REVOKE ALL ON DATABASE rowad_test_0205 FROM PUBLIC; GRANT CONNECT ON DATABASE rowad_test_0205 TO rowad_runtime,rowad_backup;' 'postgres')}
 Check ((Sql 'empty-before-first-startup' "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND c.relkind IN ('r','v','m','S','p');") -eq '0') 'Brand-new database has no user tables, views or sequences before Flyway'
 $env:ROWAD_DB_URL='jdbc:postgresql://127.0.0.1:55435/rowad_test_0205';$env:ROWAD_DB_MIGRATION_USER='rowad_migrator';$env:ROWAD_DB_RUNTIME_USER='rowad_runtime';$env:ROWAD_DB_MIGRATION_PASSWORD='disposable-trust-only';$env:ROWAD_DB_RUNTIME_PASSWORD='disposable-trust-only';$env:ROWAD_TEST_CLUSTER_DIR=$cluster;$env:ROWAD_UPLOAD_ROOT=Join-Path $root 'uploads';$env:ROWAD_TEST_EVIDENCE_DIR=Join-Path $root 'database-evidence';New-Item -ItemType Directory -Path $env:ROWAD_TEST_EVIDENCE_DIR|Out-Null
 $baseArgs=@('-o','-B','-ntp','-s',$settings,"-Dmaven.repo.local=$mavenRepo")
 if($TechnicianConfidentiality){
  $env:ROWAD_TECHNICIAN_CONFIDENTIALITY_RUN_ID=$id;$env:ROWAD_TECHNICIAN_CONFIDENTIALITY_ROOT=$root
  Run 'isolated-loopback-tls' (Join-Path $jdk 'bin/keytool.exe') @('-genkeypair','-noprompt','-alias','technician-test','-keyalg','RSA','-keysize','2048','-validity','2','-dname','CN=127.0.0.1','-ext','SAN=IP:127.0.0.1,DNS:localhost','-storetype','PKCS12','-keystore',(Join-Path $root 'loopback.p12'),'-storepass','Manager-TLS-Test-2026!','-keypass','Manager-TLS-Test-2026!')
  try{Run 'technician-confidentiality-real-https' $wrapper ($baseArgs+@('-Dtest=TechnicianConfidentialityApiTests','clean','test')) (Join-Path $source 'backend')}
  finally{
   if(Test-Path -LiteralPath (Join-Path $source 'backend/target/surefire-reports')){CollectReports 'technician-confidentiality'}
   $record.reports=@($allReports.ToArray());$record.uniqueTestCases=($allReports.ToArray()|Measure-Object tests -Sum).Sum
   $record.testFailures=($allReports.ToArray()|Measure-Object failures -Sum).Sum;$record.testErrors=($allReports.ToArray()|Measure-Object errors -Sum).Sum;$record.testSkips=($allReports.ToArray()|Measure-Object skipped -Sum).Sum
   $cases=@(Get-ChildItem -LiteralPath (Join-Path $env:ROWAD_TEST_EVIDENCE_DIR 'technician-confidentiality') -File -Filter '*-case.json' -ErrorAction SilentlyContinue|ForEach-Object{$facts=Get-Content -LiteralPath $_.FullName -Raw|ConvertFrom-Json -AsHashtable;@{name=$_.BaseName;state=$facts.state;path=$_.FullName;sha256=Sha $_.FullName}})
   $record.technicianCases=$cases;$record.failingCases=@($cases|Where-Object state -ne 'PASS')
   $currentInputs=@(Inputs|Sort-Object relative);$record.source.unchanged=($before|ConvertTo-Json -Depth 5 -Compress) -ceq ($currentInputs|ConvertTo-Json -Depth 5 -Compress);$record.h2Substitution=$false;Save
  }
  Check ($allReports.Count -eq 1 -and $record.uniqueTestCases -eq 26 -and -not ($record.testFailures -or $record.testErrors -or $record.testSkips)) 'Twenty-six actual technician confidentiality cases pass without skips'
  Check ($cases.Count -eq 26 -and $record.failingCases.Count -eq 0) 'Every technician task, file, dashboard, error, SSE and report case has passing evidence'
  Check $record.source.unchanged 'Current working-tree inputs unchanged during technician confidentiality qualification'
  $record.result='PASS';$record.database=$cluster
 }elseif($StaleSessions){
  $env:ROWAD_STALE_SESSION_RUN_ID=$id;$env:ROWAD_STALE_SESSION_ROOT=$root
  Run 'isolated-loopback-tls' (Join-Path $jdk 'bin/keytool.exe') @('-genkeypair','-noprompt','-alias','stale-session-test','-keyalg','RSA','-keysize','2048','-validity','2','-dname','CN=127.0.0.1','-ext','SAN=IP:127.0.0.1,DNS:localhost','-storetype','PKCS12','-keystore',(Join-Path $root 'loopback.p12'),'-storepass','Manager-TLS-Test-2026!','-keypass','Manager-TLS-Test-2026!')
  try{Run 'stale-session-real-https' $wrapper ($baseArgs+@('-Dtest=StaleSessionAuthorizationApiTests','clean','test')) (Join-Path $source 'backend')}
  finally{
   if(Test-Path -LiteralPath (Join-Path $source 'backend/target/surefire-reports')){CollectReports 'stale-session-authorization'}
   $record.reports=@($allReports.ToArray());$record.uniqueTestCases=($allReports.ToArray()|Measure-Object tests -Sum).Sum
   $record.testFailures=($allReports.ToArray()|Measure-Object failures -Sum).Sum;$record.testErrors=($allReports.ToArray()|Measure-Object errors -Sum).Sum;$record.testSkips=($allReports.ToArray()|Measure-Object skipped -Sum).Sum
   $cases=@(Get-ChildItem -LiteralPath (Join-Path $env:ROWAD_TEST_EVIDENCE_DIR 'stale-session-authorization') -File -Filter '*-case.json' -ErrorAction SilentlyContinue|ForEach-Object{$facts=Get-Content -LiteralPath $_.FullName -Raw|ConvertFrom-Json -AsHashtable;@{name=$_.BaseName;state=$facts.state;path=$_.FullName;sha256=Sha $_.FullName}})
   $record.staleSessionCases=$cases;$record.failingCases=@($cases|Where-Object state -ne 'PASS')
   $currentInputs=@(Inputs|Sort-Object relative);$record.source.unchanged=($before|ConvertTo-Json -Depth 5 -Compress) -ceq ($currentInputs|ConvertTo-Json -Depth 5 -Compress);$record.h2Substitution=$false;Save
  }
  Check ($allReports.Count -eq 1 -and $record.uniqueTestCases -eq 17 -and -not ($record.testFailures -or $record.testErrors -or $record.testSkips)) 'Seventeen actual stale-session and current-authorization cases pass without skips'
  Check ($cases.Count -eq 17 -and $record.failingCases.Count -eq 0) 'Every stale-session, download and replay case has passing evidence'
  Check $record.source.unchanged 'Current working-tree inputs unchanged during stale-session qualification'
  $record.result='PASS';$record.database=$cluster
 }elseif($CredentialSessions){
  $env:ROWAD_CREDENTIAL_SESSION_RUN_ID=$id;$env:ROWAD_CREDENTIAL_SESSION_ROOT=$root;$env:ROWAD_CREDENTIAL_PWSH=(Get-Process -Id $PID).Path
  Run 'isolated-loopback-tls' (Join-Path $jdk 'bin/keytool.exe') @('-genkeypair','-noprompt','-alias','credential-test','-keyalg','RSA','-keysize','2048','-validity','2','-dname','CN=127.0.0.1','-ext','SAN=IP:127.0.0.1,DNS:localhost','-storetype','PKCS12','-keystore',(Join-Path $root 'loopback.p12'),'-storepass','Manager-TLS-Test-2026!','-keypass','Manager-TLS-Test-2026!')
  try{Run 'credential-session-real-https' $wrapper ($baseArgs+@('-Dtest=CredentialSessionLifecycleApiTests','clean','test')) (Join-Path $source 'backend')}
  finally{
   if(Test-Path -LiteralPath (Join-Path $source 'backend/target/surefire-reports')){CollectReports 'credential-session-lifecycle'}
   $record.reports=@($allReports.ToArray());$record.uniqueTestCases=($allReports.ToArray()|Measure-Object tests -Sum).Sum
   $record.testFailures=($allReports.ToArray()|Measure-Object failures -Sum).Sum;$record.testErrors=($allReports.ToArray()|Measure-Object errors -Sum).Sum;$record.testSkips=($allReports.ToArray()|Measure-Object skipped -Sum).Sum
   $cases=@(Get-ChildItem -LiteralPath (Join-Path $env:ROWAD_TEST_EVIDENCE_DIR 'credential-session-lifecycle') -File -Filter '*-case.json' -ErrorAction SilentlyContinue|ForEach-Object{$facts=Get-Content -LiteralPath $_.FullName -Raw|ConvertFrom-Json -AsHashtable;@{name=$_.BaseName;state=$facts.state;path=$_.FullName;sha256=Sha $_.FullName}})
   $record.credentialCases=$cases;$record.failingCases=@($cases|Where-Object state -ne 'PASS')
   $currentInputs=@(Inputs|Sort-Object relative);$record.source.unchanged=($before|ConvertTo-Json -Depth 5 -Compress) -ceq ($currentInputs|ConvertTo-Json -Depth 5 -Compress);$record.h2Substitution=$false;Save
  }
  Check ($allReports.Count -eq 1 -and $record.uniqueTestCases -eq 21 -and -not ($record.testFailures -or $record.testErrors -or $record.testSkips)) 'Twenty-one actual credential and JDBC session lifecycle cases pass without skips'
  Check ($cases.Count -eq 21 -and $record.failingCases.Count -eq 0) 'Every credential and session boundary case has passing evidence'
  Check $record.source.unchanged 'Current working-tree inputs unchanged during credential/session qualification'
  $record.result='PASS';$record.database=$cluster
 }elseif($PermissionMatrix){
  $env:ROWAD_PERMISSION_MATRIX_RUN_ID=$id;$env:ROWAD_PERMISSION_MATRIX_ROOT=$root
  Run 'isolated-loopback-tls' (Join-Path $jdk 'bin/keytool.exe') @('-genkeypair','-noprompt','-alias','permission-test','-keyalg','RSA','-keysize','2048','-validity','2','-dname','CN=127.0.0.1','-ext','SAN=IP:127.0.0.1,DNS:localhost','-storetype','PKCS12','-keystore',(Join-Path $root 'loopback.p12'),'-storepass','Manager-TLS-Test-2026!','-keypass','Manager-TLS-Test-2026!')
  try{Run 'permission-matrix-real-https' $wrapper ($baseArgs+@('-Dtest=PermissionMatrixApiTests','clean','test')) (Join-Path $source 'backend')}
  finally{
   if(Test-Path -LiteralPath (Join-Path $source 'backend/target/surefire-reports')){CollectReports 'permission-matrix'}
   $record.reports=@($allReports.ToArray());$record.uniqueTestCases=($allReports.ToArray()|Measure-Object tests -Sum).Sum
   $record.testFailures=($allReports.ToArray()|Measure-Object failures -Sum).Sum;$record.testErrors=($allReports.ToArray()|Measure-Object errors -Sum).Sum;$record.testSkips=($allReports.ToArray()|Measure-Object skipped -Sum).Sum
   $cases=@(Get-ChildItem -LiteralPath (Join-Path $env:ROWAD_TEST_EVIDENCE_DIR 'permission-matrix') -File -Filter '*-case.json' -ErrorAction SilentlyContinue|ForEach-Object{$facts=Get-Content -LiteralPath $_.FullName -Raw|ConvertFrom-Json -AsHashtable;@{name=$_.BaseName;state=$facts.state;path=$_.FullName;sha256=Sha $_.FullName}})
   $record.permissionCases=$cases;$record.failingCases=@($cases|Where-Object state -ne 'PASS')
   $currentInputs=@(Inputs|Sort-Object relative);$record.source.unchanged=($before|ConvertTo-Json -Depth 5 -Compress) -ceq ($currentInputs|ConvertTo-Json -Depth 5 -Compress);$record.h2Substitution=$false;Save
  }
  Check ($allReports.Count -eq 1 -and $record.uniqueTestCases -eq 75 -and -not ($record.testFailures -or $record.testErrors -or $record.testSkips)) 'Seventy-five actual HTTPS permission matrix cases pass without skips'
  Check ($cases.Count -eq 75 -and $record.failingCases.Count -eq 0) 'Every matrix and session boundary case has passing evidence'
  Check $record.source.unchanged 'Current working-tree inputs unchanged during permission matrix qualification'
  $record.result='PASS';$record.database=$cluster
 }elseif($ProductionScale){
  $env:ROWAD_PRODUCTION_SCALE_RUN_ID=$id;$env:ROWAD_PRODUCTION_SCALE_ROOT=$root
  try{Run 'production-scale-integrity-and-measured-plans' $wrapper ($baseArgs+@('-Dtest=ProductionScaleIntegrityTests','clean','test')) (Join-Path $source 'backend')}
  finally{
   if(Test-Path -LiteralPath (Join-Path $source 'backend/target/surefire-reports')){CollectReports 'production-scale-integrity'}
   $record.reports=@($allReports.ToArray());$record.uniqueTestCases=($allReports.ToArray()|Measure-Object tests -Sum).Sum
   $record.testFailures=($allReports.ToArray()|Measure-Object failures -Sum).Sum;$record.testErrors=($allReports.ToArray()|Measure-Object errors -Sum).Sum;$record.testSkips=($allReports.ToArray()|Measure-Object skipped -Sum).Sum
   $caseDir=Join-Path $env:ROWAD_TEST_EVIDENCE_DIR 'production-scale-integrity'
   $cases=@(Get-ChildItem -LiteralPath $caseDir -File -Filter '*-case.json' -ErrorAction SilentlyContinue|ForEach-Object{$facts=Get-Content -LiteralPath $_.FullName -Raw|ConvertFrom-Json -AsHashtable;@{name=$_.BaseName;state=$facts.state;path=$_.FullName;sha256=Sha $_.FullName}})
   $plans=@(Get-ChildItem -LiteralPath $caseDir -File -Filter 'plan-*.json' -ErrorAction SilentlyContinue|ForEach-Object{@{name=$_.BaseName;path=$_.FullName;sha256=Sha $_.FullName}})
   $record.scaleCases=$cases;$record.queryPlans=$plans;$record.failingCases=@($cases|Where-Object state -ne 'PASS')
   $currentInputs=@(Inputs|Sort-Object relative);$record.source.unchanged=($before|ConvertTo-Json -Depth 5 -Compress) -ceq ($currentInputs|ConvertTo-Json -Depth 5 -Compress);$record.h2Substitution=$false;Save
  }
  Check ($allReports.Count -eq 1 -and $record.uniqueTestCases -eq 8 -and -not ($record.testFailures -or $record.testErrors -or $record.testSkips)) 'Eight actual production-scale integrity cases pass without skips'
  Check ($cases.Count -eq 8 -and $record.failingCases.Count -eq 0 -and $plans.Count -eq 22) 'Eight passing case records and twenty-two measured source query plans are present'
  Check $record.source.unchanged 'Current working-tree inputs unchanged during scale qualification'
  $record.result='PASS';$record.database=$cluster
 }elseif($NumberAllocation){
  $env:ROWAD_NUMBER_ALLOCATION_RUN_ID=$id;$env:ROWAD_NUMBER_ALLOCATION_ROOT=$root;$env:ROWAD_NUMBER_PGBIN=$pgBin;$env:ROWAD_NUMBER_PWSH=(Get-Process -Id $PID).Path
  Run 'isolated-loopback-tls' (Join-Path $jdk 'bin/keytool.exe') @('-genkeypair','-noprompt','-alias','numbers-test','-keyalg','RSA','-keysize','2048','-validity','2','-dname','CN=127.0.0.1','-ext','SAN=IP:127.0.0.1,DNS:localhost','-storetype','PKCS12','-keystore',(Join-Path $root 'loopback.p12'),'-storepass','Manager-TLS-Test-2026!','-keypass','Manager-TLS-Test-2026!')
  try{Run 'number-allocation-concurrency-and-recovery' $wrapper ($baseArgs+@('-Dtest=NumberAllocationRecoveryTests','clean','test')) (Join-Path $source 'backend')}
  finally{
   if(Test-Path -LiteralPath (Join-Path $source 'backend/target/surefire-reports')){CollectReports 'number-allocation-recovery'}
   $record.reports=@($allReports.ToArray());$record.uniqueTestCases=($allReports.ToArray()|Measure-Object tests -Sum).Sum
   $record.testFailures=($allReports.ToArray()|Measure-Object failures -Sum).Sum;$record.testErrors=($allReports.ToArray()|Measure-Object errors -Sum).Sum;$record.testSkips=($allReports.ToArray()|Measure-Object skipped -Sum).Sum
   $cases=@(Get-ChildItem -LiteralPath (Join-Path $env:ROWAD_TEST_EVIDENCE_DIR 'number-allocation-recovery') -File -Filter '*.json' -ErrorAction SilentlyContinue|ForEach-Object{$facts=Get-Content -LiteralPath $_.FullName -Raw|ConvertFrom-Json -AsHashtable;@{name=$_.BaseName;state=$facts.state;path=$_.FullName;sha256=Sha $_.FullName}})
   $record.numberCases=$cases;$record.failingCases=@($cases|Where-Object state -ne 'PASS')
   $currentInputs=@(Inputs|Sort-Object relative);$record.source.unchanged=($before|ConvertTo-Json -Depth 5 -Compress) -ceq ($currentInputs|ConvertTo-Json -Depth 5 -Compress);$record.h2Substitution=$false;Save
  }
  Check ($allReports.Count -eq 1 -and $record.uniqueTestCases -eq 11 -and -not ($record.testFailures -or $record.testErrors -or $record.testSkips)) 'Eleven actual number allocation, concurrency, duplicate and fresh recovery tests pass without skips'
  Check ($cases.Count -eq 12 -and $record.failingCases.Count -eq 0) 'All twelve number qualification records, including committed restored business continuation, are present and passing'
  Check $record.source.unchanged 'Current working-tree inputs unchanged during number qualification'
  $record.result='PASS';$record.database=$cluster
 }elseif($CommercialLocks){
  $env:ROWAD_COMMERCIAL_LOCKS_RUN_ID=$id;$env:ROWAD_COMMERCIAL_LOCKS_ROOT=$root
  Run 'isolated-loopback-tls' (Join-Path $jdk 'bin/keytool.exe') @('-genkeypair','-noprompt','-alias','commercial-test','-keyalg','RSA','-keysize','2048','-validity','2','-dname','CN=127.0.0.1','-ext','SAN=IP:127.0.0.1,DNS:localhost','-storetype','PKCS12','-keystore',(Join-Path $root 'loopback.p12'),'-storepass','Manager-TLS-Test-2026!','-keypass','Manager-TLS-Test-2026!')
  try{Run 'commercial-locks-api-and-runtime-sql' $wrapper ($baseArgs+@('-Dtest=CommercialLocksApiTests','clean','test')) (Join-Path $source 'backend')}
  finally{
   if(Test-Path -LiteralPath (Join-Path $source 'backend/target/surefire-reports')){CollectReports 'commercial-locks'}
   $record.reports=@($allReports.ToArray());$record.uniqueTestCases=($allReports.ToArray()|Measure-Object tests -Sum).Sum
   $record.testFailures=($allReports.ToArray()|Measure-Object failures -Sum).Sum;$record.testErrors=($allReports.ToArray()|Measure-Object errors -Sum).Sum;$record.testSkips=($allReports.ToArray()|Measure-Object skipped -Sum).Sum
   $cases=@(Get-ChildItem -LiteralPath (Join-Path $env:ROWAD_TEST_EVIDENCE_DIR 'commercial-locks') -File -Filter '*-after.json' -ErrorAction SilentlyContinue|ForEach-Object{$facts=Get-Content -LiteralPath $_.FullName -Raw|ConvertFrom-Json -AsHashtable;@{name=$facts.name;state=$facts.state;path=$_.FullName;sha256=Sha $_.FullName}})
   $record.commercialCases=$cases;$record.failingCases=@($cases|Where-Object state -ne 'PASS')
   $currentInputs=@(Inputs|Sort-Object relative);$record.source.unchanged=($before|ConvertTo-Json -Depth 5 -Compress) -ceq ($currentInputs|ConvertTo-Json -Depth 5 -Compress);$record.h2Substitution=$false;Save
  }
  Check ($allReports.Count -eq 1 -and $record.uniqueTestCases -eq 12 -and -not ($record.testFailures -or $record.testErrors -or $record.testSkips)) 'Twelve actual commercial/review/history/recorded-payment guard cases pass without skips'
  Check ($cases.Count -eq 10 -and $record.failingCases.Count -eq 0) 'Six committed lock states and four recorded-installment ordering cases have passing evidence'
  Check $record.source.unchanged 'Working-tree application/config/compose/migration inputs unchanged during commercial qualification'
  $record.result='PASS';$record.database=$cluster
 }elseif($ProductionStartup){
  $env:ROWAD_PRODUCTION_STARTUP_RUN_ID=$id
  try{Run 'production-profile-startup-policy' $wrapper ($baseArgs+@('-Dtest=ProductionStartupPolicyTests','clean','test')) (Join-Path $source 'backend')}
  finally{
   if(Test-Path -LiteralPath (Join-Path $source 'backend/target/surefire-reports')){CollectReports 'production-startup'}
   $record.reports=@($allReports.ToArray());$record.uniqueTestCases=($allReports.ToArray()|Measure-Object tests -Sum).Sum
   $record.testFailures=($allReports.ToArray()|Measure-Object failures -Sum).Sum;$record.testErrors=($allReports.ToArray()|Measure-Object errors -Sum).Sum;$record.testSkips=($allReports.ToArray()|Measure-Object skipped -Sum).Sum
   $qualification=Join-Path $env:ROWAD_TEST_EVIDENCE_DIR 'production-startup/qualification.xml'
   if(Test-Path -LiteralPath $qualification){$facts=Read-JavaQualification $qualification;$record.productionStartupQualification=$facts;$record.productionStartupQualificationSha256=Sha $qualification}
   $currentInputs=@(Inputs|Sort-Object relative);$record.source.unchanged=($before|ConvertTo-Json -Depth 5 -Compress) -ceq ($currentInputs|ConvertTo-Json -Depth 5 -Compress);$record.h2Substitution=$false;Save
  }
  Check ($allReports.Count -eq 1 -and $record.uniqueTestCases -eq 5 -and -not ($record.testFailures -or $record.testErrors -or $record.testSkips)) 'Five actual prod-profile initialization and schema-policy cases pass without skips'
  Check ($facts.result -eq 'PASS' -and $facts.passedCases -eq '5' -and $facts.composeProfile -eq 'prod') 'Effective Flyway/Hibernate/SQL/session production startup policy passes'
  Check $record.source.unchanged 'Working-tree application/config/compose/migration inputs unchanged during qualification'
  $record.result='PASS';$record.database=$cluster
 }elseif($RoleSeparation){
  $env:ROWAD_ROLE_SEPARATION_RUN_ID=$id;$env:ROWAD_ROLE_PGBIN=$pgBin
  try{Run 'database-role-separation-and-financial-constraints' $wrapper ($baseArgs+@('-Dtest=DatabaseRoleSeparationTests,DatabaseIntegrityTests','clean','test')) (Join-Path $source 'backend')}
  finally{
   if(Test-Path -LiteralPath (Join-Path $source 'backend/target/surefire-reports')){CollectReports 'role-separation'}
   $record.reports=@($allReports.ToArray());$record.uniqueTestCases=($allReports.ToArray()|Measure-Object tests -Sum).Sum
   $record.testFailures=($allReports.ToArray()|Measure-Object failures -Sum).Sum;$record.testErrors=($allReports.ToArray()|Measure-Object errors -Sum).Sum;$record.testSkips=($allReports.ToArray()|Measure-Object skipped -Sum).Sum
   $qualification=Join-Path $env:ROWAD_TEST_EVIDENCE_DIR 'role-separation/qualification.xml'
   if(Test-Path -LiteralPath $qualification){$facts=Read-JavaQualification $qualification;$record.roleQualification=$facts;$record.roleQualificationSha256=Sha $qualification}
   $currentInputs=@(Inputs|Sort-Object relative);$record.source.unchanged=($before|ConvertTo-Json -Depth 5 -Compress) -ceq ($currentInputs|ConvertTo-Json -Depth 5 -Compress);$record.h2Substitution=$false;Save
  }
  Check ($allReports.Count -eq 2 -and $record.uniqueTestCases -eq 12 -and -not ($record.testFailures -or $record.testErrors -or $record.testSkips)) 'Seven role/comparison cases and five direct-runtime financial constraint cases actually pass without skips'
  Check ($facts.result -eq 'PASS' -and $facts.ownedCleanup -eq 'PASS' -and $facts.sourceUnchanged -eq 'true') 'Database role, backup/restore and owned cleanup qualification passes'
  Check $record.source.unchanged 'Working-tree role/setup/recovery inputs and migrations unchanged during qualification'
  $record.result='PASS';$record.database=$cluster
 }elseif($StartupResilience){
  $env:ROWAD_STARTUP_RESILIENCE_RUN_ID=$id
  try{Run 'migration-startup-resilience' $wrapper ($baseArgs+@('-Dtest=MigrationStartupResilienceTests','clean','test')) (Join-Path $source 'backend')}
  finally{
   if(Test-Path -LiteralPath (Join-Path $source 'backend/target/surefire-reports')){CollectReports 'startup-resilience'}
   $cases=@(Get-ChildItem -LiteralPath $env:ROWAD_TEST_EVIDENCE_DIR -File -Recurse -Filter 'qualification.xml'|ForEach-Object{
    Read-JavaQualification $_.FullName
   })
   $record.startupCases=$cases;$record.reports=@($allReports.ToArray())
   $record.uniqueTestCases=($allReports.ToArray()|Measure-Object tests -Sum).Sum
   $record.testFailures=($allReports.ToArray()|Measure-Object failures -Sum).Sum;$record.testErrors=($allReports.ToArray()|Measure-Object errors -Sum).Sum;$record.testSkips=($allReports.ToArray()|Measure-Object skipped -Sum).Sum
   $record.passingCases=@($cases|Where-Object result -eq 'PASS'|ForEach-Object{[int]$_.case}|Sort-Object)
   $record.failingCases=@($cases|Where-Object result -eq 'FAIL'|ForEach-Object{[int]$_.case}|Sort-Object)
   $record.ownedApplicationsAndDatabasesCleaned=@($cases|Where-Object ownedCleanup -ne 'PASS').Count -eq 0 -and $cases.Count -eq 9
   $currentInputs=@(Inputs|Sort-Object relative);$record.source.unchanged=($before|ConvertTo-Json -Depth 5 -Compress) -ceq ($currentInputs|ConvertTo-Json -Depth 5 -Compress)
   $record.h2Substitution=$false;Save
  }
  Check ($cases.Count -eq 9 -and $record.failingCases.Count -eq 0 -and $record.ownedApplicationsAndDatabasesCleaned) 'All nine migration/startup/readiness cases pass and clean up'
  Check ($allReports.Count -eq 1 -and $allReports[0].tests -eq 9 -and -not ($allReports[0].failures -or $allReports[0].errors -or $allReports[0].skipped)) 'All resilience cases actually executed without failures or skips'
  Check $record.source.unchanged 'Working-tree source and all migration bytes unchanged during resilience qualification'
  $record.result='PASS';$record.database=$cluster
 }elseif($UpgradeCopies){
  $env:ROWAD_UPGRADE_MATRIX_RUN_ID=$id;$env:ROWAD_UPGRADE_PGBIN=$pgBin
  try{Run 'whole-database-upgrade-matrix' $wrapper ($baseArgs+@('-Dtest=DatabaseUpgradeCopiesTests','clean','test')) (Join-Path $source 'backend')}
  finally{
   if(Test-Path -LiteralPath (Join-Path $source 'backend/target/surefire-reports')){CollectReports 'upgrade-matrix'}
   $cases=@(Get-ChildItem -LiteralPath $env:ROWAD_TEST_EVIDENCE_DIR -File -Recurse -Filter 'qualification.xml'|ForEach-Object{
    Read-JavaQualification $_.FullName
   })
   $record.upgradeCases=$cases;$record.reports=@($allReports.ToArray());$record.sourceVersions=@(1..46);$record.targetVersion=47
   $record.uniqueTestCases=($allReports.ToArray()|Measure-Object tests -Sum).Sum
   $record.testFailures=($allReports.ToArray()|Measure-Object failures -Sum).Sum;$record.testErrors=($allReports.ToArray()|Measure-Object errors -Sum).Sum;$record.testSkips=($allReports.ToArray()|Measure-Object skipped -Sum).Sum
   $record.passingVersions=@($cases|Where-Object result -eq 'PASS'|ForEach-Object{[int]$_.sourceVersion}|Sort-Object)
   $record.failingVersions=@($cases|Where-Object result -eq 'FAIL'|ForEach-Object{[int]$_.sourceVersion}|Sort-Object)
   $record.sourceUnchanged=@($cases|Where-Object sourceUnchanged -ne 'true').Count -eq 0 -and $cases.Count -eq 46
   $currentInputs=@(Inputs|Sort-Object relative);$record.source.unchanged=($before|ConvertTo-Json -Depth 5 -Compress) -ceq ($currentInputs|ConvertTo-Json -Depth 5 -Compress)
   $record.h2Substitution=$false;Save
  }
  Check ($cases.Count -eq 46 -and $record.failingVersions.Count -eq 0 -and $record.sourceUnchanged) 'Every V1-V46 whole-database copy upgrades and preserves its donor'
  Check ($allReports.Count -eq 1 -and $allReports[0].tests -eq 46 -and -not ($allReports[0].failures -or $allReports[0].errors -or $allReports[0].skipped)) 'All 46 upgrade cases actually executed without failures or skips'
  $after=@(Inputs|Sort-Object relative);Check (($before|ConvertTo-Json -Depth 5 -Compress) -ceq ($after|ConvertTo-Json -Depth 5 -Compress)) 'Working-tree source and all migration bytes unchanged during upgrade qualification'
  $record.result='PASS';$record.uniqueTestCases=46;$record.flywayValidation=$true;$record.database=$cluster
 }else{
 Run 'fresh-flyway-hibernate-seed-tests' $wrapper ($baseArgs+@('-Dtest=RowadApplicationTests,CompleteSchemaTests','clean','test')) (Join-Path $source 'backend')
 CollectReports 'fresh-startup'
 $inventoryQuery=Get-Content -LiteralPath (Join-Path $source 'tests/release/fresh-migration-inventory.sql') -Raw
 $freshJson=Sql 'fresh-schema-inventory' $inventoryQuery;$fresh=$freshJson|ConvertFrom-Json -AsHashtable;[IO.File]::WriteAllText((Join-Path $root 'fresh-schema-inventory.json'),$freshJson);AssertInventory $fresh
 Check ((@($fresh.businessCounts.Values|Where-Object{$_ -ne 0})).Count -eq 0 -and $null -eq $fresh.managerBootstrap.consumed_at -and $null -eq $fresh.managerBootstrap.manager_user_id) 'Fresh seeds contain no users or invented business transactions; bootstrap unconsumed'
 Check ($fresh.permissions.Count -eq 28 -and $fresh.appRoles.Count -eq 4 -and $fresh.rolePermissions.Count -eq 38 -and $fresh.applicationOptions.Count -eq 7) 'Current permission, role, grant and application-option seed cardinalities'
 Check ((@($fresh.appRoles|Where-Object{$_.code -eq 'SYSTEM_MANAGER' -and $_.protected})).Count -eq 1) 'Protected SYSTEM_MANAGER role seeded without a maximum-one user assignment'
 # Independently compare all workbook VAT-inclusive prices with the uploaded V22 rows.
 $workbookSql=Get-Content -LiteralPath (Join-Path $source 'backend/src/main/resources/db/migration/V22__workbook_catalogue.sql') -Raw
 $prices=[regex]::Matches($workbookSql,",([0-9]+\.[0-9]{2}),TRUE,'(AA[0-9]{2})'")
 Check ($prices.Count -eq 58 -and (@($fresh.catalogItems|Where-Object source_code)).Count -eq 58) 'All 58 configured workbook product prices present'
 foreach($price in $prices){$item=@($fresh.catalogItems|Where-Object source_code -eq $price.Groups[2].Value);Check ($item.Count -eq 1 -and [decimal]$item[0].gross_price -eq [decimal]$price.Groups[1].Value -and $item[0].active) "Configured VAT-inclusive price preserved: $($price.Groups[2].Value)"}
 Check ((@($fresh.catalogItems|Where-Object{-not $_.source_code -and -not $_.active -and $null -eq $_.gross_price})).Count -eq 30 -and (@($fresh.catalogCategories|Where-Object code -like 'WORKBOOK_*')).Count -eq 12) 'Thirty unpriced starter items and twelve workbook categories retained'
 $thickness=@($fresh.catalogOptions|Where-Object group_key -eq 'ACRYLIC_THICKNESS'|Sort-Object position)
 Check ($thickness.Count -eq 3 -and [decimal]$thickness[0].price_value -eq 100 -and [decimal]$thickness[1].price_value -eq 170 -and [decimal]$thickness[2].price_value -eq 200 -and (@($thickness|Where-Object price_rule -ne 'PERCENT')).Count -eq 0) 'V41 acrylic thickness price options installed'
 $controls=[Collections.Generic.List[string]]::new()
 foreach($control in @('missing','duplicate','failed','script','checksum-null')){$bad=@($fresh.history|ForEach-Object{$_.Clone()});switch($control){'missing'{$bad=@($bad|Select-Object -Skip 1)}'duplicate'{$bad[1].version=$bad[0].version}'failed'{$bad[0].success=$false}'script'{$bad[0].script='V999__wrong.sql'}'checksum-null'{$bad[0].checksum=$null}};$rejected=$false;try{AssertHistory $bad}catch{$rejected=$true};Check $rejected "History verifier rejects $control control";$controls.Add($control)}
 $controls|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $root 'history-negative-controls.json')
 $classes=@('IdentityMigrationTests','CatalogOrderMigrationTests','FinancialMigrationTests','TaskAttachmentMigrationTests','OperationalStateMigrationTests','DatabaseIntegrityTests','TaskIntegrityTests','PaymentIntegrationTests','RefundIntegrationTests','TaskOrderLinkIntegrationTests','ComplaintIntegrationTests','OrderReviewIntegrationTests')
 Run 'database-constraint-and-current-feature-tests' $wrapper ($baseArgs+@("-Dtest=$($classes -join ',')",'test')) (Join-Path $source 'backend')
 CollectReports 'constraint-regression'
 # A separate wrapper invocation validates checksums and Hibernate mappings again.
 Run 'idempotent-startup-validation' $wrapper ($baseArgs+@('-Dtest=RowadApplicationTests','test')) (Join-Path $source 'backend')
 CollectReports 'repeat-startup'
 $postJson=Sql 'post-tests-schema-inventory' $inventoryQuery;$post=$postJson|ConvertFrom-Json -AsHashtable;[IO.File]::WriteAllText((Join-Path $root 'post-tests-schema-inventory.json'),$postJson);AssertInventory $post
 Check (($fresh.history|ConvertTo-Json -Depth 6 -Compress) -ceq ($post.history|ConvertTo-Json -Depth 6 -Compress)) 'Repeat startups leave Flyway history unchanged, with no failed or duplicate versions'
 Run 'schema-only-dump' (Join-Path $pgBin 'pg_dump.exe') @('-h','127.0.0.1','-p','55435','-U','postgres','-d','rowad_test_0205','--schema-only','--schema=public','--file',(Join-Path $root 'schema-only.txt'))
 $reports=@($allReports.ToArray());$distinctReports=@($reports|Group-Object name|ForEach-Object{$_.Group[0]})
 Check ($distinctReports.Count -eq 14 -and (@($reports|Where-Object{$_.failures -or $_.errors -or $_.skipped})).Count -eq 0) 'All fourteen selected integration classes actually executed without failures or skips'
 $after=@(Inputs|Sort-Object relative);Check (($before|ConvertTo-Json -Depth 5 -Compress) -ceq ($after|ConvertTo-Json -Depth 5 -Compress)) 'Working-tree source and all 47 migration bytes unchanged during qualification'
 $record.result='PASS';$record.migrations=47;$record.freshDatabase=$true;$record.h2Substitution=$false;$record.reports=$reports;$record.uniqueTestClasses=$distinctReports.Count;$record.uniqueTestCases=($distinctReports|Measure-Object tests -Sum).Sum;$record.objectCounts=@{tables=$fresh.tables.Count;functions=$fresh.functions.Count;indexes=$fresh.indexes.Count;constraints=$fresh.constraints.Count;triggers=$fresh.triggers.Count;sequences=$fresh.sequences.Count};$record.hibernateSchemaValidation=$true;$record.flywayValidation=$true;$record.database=$cluster
 }
}catch{$record.result='FAIL';$record.failure=$_.Exception.Message;throw}
finally{
 try{if($started){Check ((Get-Content -LiteralPath (Join-Path $root 'ROWAD_FRESH_MIGRATION.marker') -Raw).Trim() -eq $id -and [IO.Path]::GetFullPath((Sql 'stop-physical-identity' 'SHOW data_directory;' 'postgres')) -eq [IO.Path]::GetFullPath($cluster)) 'Only the physically owned marked cluster may be stopped';Run 'postgres-stop' (Join-Path $pgBin 'pg_ctl.exe') @('-D',$cluster,'-m','fast','-t','300','-w','stop');$record.databaseStopped=$true;$startEntry.logSha256=Sha $startEntry.log;$startEntry.errorLogSha256=Sha $startEntry.errorLog}}
 catch{$record.result='FAIL';$record.stopFailure=$_.Exception.Message;throw}
 finally{foreach($key in $saved.Keys){[Environment]::SetEnvironmentVariable($key,$saved[$key],'Process')};if($locked){$mutex.ReleaseMutex()};$mutex.Dispose();$record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');Save;if($ResultPath){[IO.File]::WriteAllText([IO.Path]::GetFullPath($ResultPath),(Get-Content -LiteralPath (Join-Path $root 'result.json') -Raw))}}
}
Write-Output "PASS $scope V1-V47 qualification; evidence $root"
