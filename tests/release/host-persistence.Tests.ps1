[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
$root=Join-Path 'C:\RowadBuildCache\disposable' ('rowad-host-persistence-'+[guid]::NewGuid().ToString('N'))
New-RowadProtectedDirectory $root
$checks=[Collections.Generic.List[object]]::new()
$record=@{schemaVersion=1;instruction=141;result='RUNNING';scope='NATIVE_COMPOSE_AND_PROTECTED_TEMPORARY_FILE_FIXTURES';fixtureRoot=$root;productionTouched=$false;launchApproved=$false;installedAcceptance='NOT RUN';startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')}
function Check([string]$CheckName,[scriptblock]$Action) { & $Action; $checks.Add(@{name=$CheckName;result='PASS'}); Write-Output "PASS $CheckName" }
function Reject([scriptblock]$Action) { $failed=$false;try {& $Action} catch {$failed=$true};if(-not $failed){throw 'Unsafe persistence was accepted.'} }
function Clone { $json|ConvertFrom-Json -AsHashtable }
$saved=@{}
$variables=@{
 ROWAD_APP_REPOSITORY='rowad/app';ROWAD_APP_DIGEST=('a'*64);ROWAD_WEB_REPOSITORY='rowad/web';ROWAD_WEB_DIGEST=('b'*64)
 ROWAD_HOST_IP='192.168.1.3';ROWAD_HTTPS_PORT='443'
 ROWAD_HOST_UPLOAD_ROOT=(Join-Path $root 'uploads');ROWAD_HOST_REPORT_TEMP_ROOT=(Join-Path $root 'reports-temp')
 ROWAD_CONFIG_ROOT=(Join-Path $root 'config');ROWAD_SECRET_ROOT=(Join-Path $root 'secrets')
 ROWAD_HOST_LOG_ROOT=(Join-Path $root 'logs');ROWAD_HOST_STATUS_ROOT=(Join-Path $root 'status')
 ROWAD_HOST_BACKUP_COMMAND_ROOT=(Join-Path $root 'backup-commands');ROWAD_APP_ENV_FILE=(Join-Path $root 'secrets/app.env')
}
$inputPaths=@('deployment/compose.yaml','deployment/scripts/common.ps1','deployment/scripts/setup.ps1','deployment/scripts/start.ps1',
 'deployment/scripts/Initialize-ProductionHostFiles.ps1','deployment/scripts/Build-RecoveryManifest.ps1','deployment/scripts/Release-TestEvidence.ps1',
 'backend/src/main/resources/logback-spring.xml')
$before=@($inputPaths|ForEach-Object {@{path=$_;sha256=(Get-FileHash -LiteralPath (Join-Path $repo $_)).Hash.ToLowerInvariant()}})
try {
 foreach($directory in @('uploads','uploads/final','uploads/staging','uploads/multipart-temp','reports-temp','config','config/release','config/pki-public',
  'secrets','secrets/tls-server','logs','status','runs','backup-staging','backup-commands')){New-RowadProtectedDirectory (Join-Path $root $directory)}
 foreach($file in @('config/upload-policy.properties','config/approved-logos.txt','config/release/compose.yaml','config/release/production.env',
  'config/release/manifest.json','config/pki-public/rowad-local-ca.crt','config/pki-public/issuance.json','secrets/app.env',
  'secrets/postgres-admin-password.txt','secrets/tls-server/fullchain.pem','secrets/tls-server/privkey.pem')){
  [IO.File]::WriteAllText((Join-Path $root $file),'synthetic non-secret fixture')
 }
 $configuration=@{hostDataRoot=$root;releaseId='synthetic';reservedIp='192.168.1.3'}
 Check 'canonical setup saved in protected host config' {Save-RowadSetupConfiguration -Configuration $configuration -Root $root;Assert-RowadProtectedFile (Join-Path $root 'config/setup.json')}
 $setupHash=(Get-FileHash -LiteralPath (Join-Path $root 'config/setup.json')).Hash
 Check 'matching setup is idempotent without rewriting bytes' {Save-RowadSetupConfiguration -Configuration @{reservedIp='192.168.1.3';releaseId='synthetic';hostDataRoot=$root} -Root $root;if((Get-FileHash -LiteralPath (Join-Path $root 'config/setup.json')).Hash -ne $setupHash){throw 'Setup bytes changed.'}}
 Check 'conflicting setup refuses overwrite' {Reject {Save-RowadSetupConfiguration -Configuration @{releaseId='another'} -Root $root};if((Get-FileHash -LiteralPath (Join-Path $root 'config/setup.json')).Hash -ne $setupHash){throw 'Conflict changed setup bytes.'}}
 Check 'protected local persistence files and ACLs pass' {Assert-RowadHostPersistenceFiles -Root $root}
 [IO.File]::WriteAllText((Join-Path $root 'status/fixture.properties'),'synthetic status')
 [IO.File]::WriteAllText((Join-Path $root 'backup-commands/request.pending'),'synthetic command fixture')
 [IO.File]::WriteAllText((Join-Path $root 'logs/app.log'),'synthetic operational log')
 Check 'existing status command and log files retain protected file ACLs' {Assert-RowadHostPersistenceFiles -Root $root}
 $testFile=Join-Path $root 'secrets/tls-server/privkey.pem'
 $bytes=[IO.File]::ReadAllBytes($testFile)
 # Rename a single known fixture file in the same temporary directory only.
 Move-Item -LiteralPath $testFile -Destination ($testFile+'.held')
 try {Check 'missing required TLS key refuses startup storage' {Reject {Assert-RowadHostPersistenceFiles -Root $root}}}
 finally {Move-Item -LiteralPath ($testFile+'.held') -Destination $testFile}
 $status=Join-Path $root 'status'
 # Change only the fixture DACL, without attempting to write an audit SACL.
 $statusAcl=[Security.AccessControl.DirectorySecurity]::new()
 $statusAcl.SetSecurityDescriptorSddlForm((Get-Acl -LiteralPath $status).GetSecurityDescriptorSddlForm([Security.AccessControl.AccessControlSections]::Access),[Security.AccessControl.AccessControlSections]::Access)
 $badAcl=[Security.AccessControl.DirectorySecurity]::new()
 $badAcl.SetSecurityDescriptorSddlForm($statusAcl.GetSecurityDescriptorSddlForm([Security.AccessControl.AccessControlSections]::Access),[Security.AccessControl.AccessControlSections]::Access)
 $badAcl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new([Security.Principal.SecurityIdentifier]::new('S-1-1-0'),'Read','Allow'))
 # This non-elevated runner cannot install the broad DACL. Supply that DACL
 # to the real production checker; all other ACL reads remain native.
 $script:simulatedStatusAcl=$true
 function Get-Acl([string]$LiteralPath) {
  if($script:simulatedStatusAcl -and $LiteralPath -eq $status){return $badAcl}
  Microsoft.PowerShell.Security\Get-Acl -LiteralPath $LiteralPath
 }
 try {Check 'simulated broad status directory ACL refuses startup storage' {Reject {Assert-RowadHostPersistenceFiles -Root $root}}}
 finally {$script:simulatedStatusAcl=$false}
 $record.aclFaultInjection='Simulated broad status DACL; native attempt required unavailable SeSecurityPrivilege. Other fixture ACL reads are native.'
 $junction=Join-Path $root 'linked-root'
 New-Item -ItemType Junction -Path $junction -Target $root|Out-Null
 Check 'junction host root refuses redirected storage' {Reject {Assert-RowadHostPersistenceFiles -Root $junction}}
 foreach($name in @($variables.Keys)+@('COMPOSE_PROJECT_NAME','COMPOSE_FILE','COMPOSE_PROFILES','COMPOSE_ENV_FILES')){
  $saved[$name]=[Environment]::GetEnvironmentVariable($name,'Process');[Environment]::SetEnvironmentVariable($name,$null,'Process')
 }
 foreach($name in $variables.Keys){[Environment]::SetEnvironmentVariable($name,$variables[$name],'Process')}
 $empty=Join-Path $root 'empty.env';[IO.File]::WriteAllText($empty,'')
 $arguments=@('compose','--project-directory',$root,'--env-file',$empty,'-f',(Join-Path $repo 'deployment/compose.yaml'),'config','--no-env-resolution','--format','json')
 $json=(& docker @arguments 2> (Join-Path $root 'compose.stderr.log')|Out-String);$code=$LASTEXITCODE
 $record.command=@('docker')+$arguments;$record.exitCode=$code
 if($code -ne 0){throw 'Native production Compose rendering failed.'}
 [IO.File]::WriteAllText((Join-Path $root 'compose.json'),$json)
 Check 'native Compose has every intended protected host mapping' {Assert-RowadHostPersistenceModel -Model (Clone) -Root $root}
 $baseline=Clone
 foreach($service in @('app','web')){
  foreach($mount in @($baseline.services[$service].volumes)){
   foreach($fault in @('missing','redirected','access changed','auto-create')){
    $copy=Clone;$target=$mount.target
    $entry=@($copy.services[$service].volumes|Where-Object target -CEQ $target)[0]
    switch($fault){
     'missing' {$copy.services[$service].volumes=@($copy.services[$service].volumes|Where-Object target -CNE $target)}
     'redirected' {$entry.source=Join-Path $root 'wrong-path'}
     'access changed' {$entry.read_only=-not [bool]$entry['read_only']}
     'auto-create' {$entry.bind.create_host_path=$true}
    }
    Check "reject $service $target $fault" {Reject {Assert-RowadHostPersistenceModel -Model $copy -Root $root}}
   }
  }
 }
 Check 'nested mount cannot hide finalized uploads' {$copy=Clone;$copy.services.app.volumes+=@(@{type='volume';source='disposable';target='/var/lib/rowad/uploads/final'});Reject {Assert-RowadHostPersistenceModel -Model $copy -Root $root}}
 Check 'tmpfs cannot replace finalized files' {$copy=Clone;$copy.services.app.tmpfs+=@('/var/lib/rowad/uploads/final:rw');Reject {Assert-RowadHostPersistenceModel -Model $copy -Root $root}}
 foreach($key in @('ROWAD_UPLOAD_ROOT','ROWAD_MULTIPART_TEMP_ROOT','ROWAD_REPORT_TEMP_ROOT','ROWAD_LOG_DIR','ROWAD_BACKUP_COMMAND_ROOT','ROWAD_BACKUP_STATUS_MANIFEST')){
  Check "reject redirected $key" {$copy=Clone;$copy.services.app.environment[$key]='/tmp/disposable';Reject {Assert-RowadHostPersistenceModel -Model $copy -Root $root}}
 }
 Check 'protected app environment source cannot drift' {$copy=Clone;$copy.services.app.env_file[0].path=Join-Path $root 'other.env';Reject {Assert-RowadHostPersistenceModel -Model $copy -Root $root}}
 Check 'app environment cannot become optional' {$copy=Clone;$copy.services.app.env_file[0].required=$false;Reject {Assert-RowadHostPersistenceModel -Model $copy -Root $root}}
 Check 'database secret source cannot drift' {$copy=Clone;$copy.secrets.postgres_admin_password.file=Join-Path $root 'other.secret';Reject {Assert-RowadHostPersistenceModel -Model $copy -Root $root}}
 Check 'container writable root cannot replace protected storage' {$copy=Clone;$copy.services.app.read_only=$false;Reject {Assert-RowadHostPersistenceModel -Model $copy -Root $root}}
 Check 'setup and start validate persistence before starting containers' {
  $setup=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/setup.ps1') -Raw
  $start=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/start.ps1') -Raw
  $positions=@($setup.IndexOf('Assert-RowadHostPersistenceFiles -Root $hostRoot'),$setup.IndexOf('New-RowadFirstInstallPostgresVolume -HostRoot $hostRoot'),
   $setup.IndexOf('Save-RowadSetupConfiguration -Configuration $config'),$setup.IndexOf('if ($PreflightOnly)'),
   $start.IndexOf('Assert-RowadHostPersistenceFiles'),$start.IndexOf("@('up','-d'"))
  if(@($positions|Where-Object {$_ -lt 0}).Count -or $positions[0] -gt $positions[1] -or
   $positions[2] -lt $positions[3] -or $positions[4] -gt $positions[5] -or
   -not $setup.Contains('config --no-env-resolution --format json') -or
   -not $start.Contains("@('config','--no-env-resolution','--format','json')")){throw 'Guard order or protected env rendering changed.'}
 }
 Check 'required recovery configuration includes canonical setup' {
  $build=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/Build-RecoveryManifest.ps1') -Raw
  if(-not $build.Contains("@('config','setup.json')")){throw 'Canonical setup is omitted from recovery.'}
  . (Join-Path $repo 'deployment/scripts/Release-TestEvidence.ps1')
  if('host-persistence' -notin @(Get-CompleteReleaseTestNames)){throw 'Persistence regression module is not mandatory.'}
 }
 Check 'real recovery staging copies and hashes canonical setup bytes' {
  $builderPath=Join-Path $repo 'deployment/scripts/Build-RecoveryManifest.ps1'
  $tokens=$null;$parseErrors=$null
  $ast=[Management.Automation.Language.Parser]::ParseFile($builderPath,[ref]$tokens,[ref]$parseErrors)
  if($parseErrors.Count){throw 'Recovery builder does not parse.'}
  foreach($functionName in @('Get-Sha','Assert-PlainFile')){
   $definition=$ast.Find({param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq $functionName},$true)
   . ([scriptblock]::Create($definition.Extent.Text))
  }
  $stagingLoop=$ast.Find({param($node) $node -is [Management.Automation.Language.ForEachStatementAst] -and $node.Extent.Text.Contains("@('config','setup.json')")},$true)
  if(-not $stagingLoop){throw 'Protected recovery staging loop absent.'}
  $config=Join-Path $root 'config';$secrets=Join-Path $root 'secrets'
  foreach($directory in @('secrets/pki-ca')){New-RowadProtectedDirectory (Join-Path $root $directory)}
  foreach($file in @('config/backup-repository-path.txt','config/backup-run.json','config/installation.json',
   'secrets/backup-db-password.txt','secrets/backup-repository-password.txt','secrets/pki-ca/rowad-local-ca.pfx')){
   [IO.File]::WriteAllText((Join-Path $root $file),'synthetic recovery fixture')
  }
  $syncPolicy=Join-Path $root 'config/synchronization-roots.json'
  [IO.File]::WriteAllText($syncPolicy,'{"schemaVersion":1,"roots":[]}')
  $secureStage=Join-Path $root 'secure-stage';New-RowadProtectedDirectory $secureStage
  $id='synthetic';$include=[Collections.Generic.List[string]]::new();$hashes=[Collections.Generic.List[object]]::new()
  . ([scriptblock]::Create($stagingLoop.Extent.Text))
  $setupEntry=@($hashes|Where-Object path -eq 'config/setup.json')
  if($setupEntry.Count -ne 1 -or $setupEntry[0].sha256 -ne $setupHash.ToLowerInvariant() -or
   -not $include.Contains('/staging/synthetic/secure-config/config/setup.json')){throw 'Canonical setup recovery bytes are unbound.'}
  $syncEntry=@($hashes|Where-Object path -eq 'config/synchronization-roots.json')
  if($syncEntry.Count -ne 1 -or $syncEntry[0].sha256 -ne (Get-FileHash -LiteralPath $syncPolicy).Hash.ToLowerInvariant()) {throw 'Additional synchronization roots omitted from protected recovery.'}
 }
 Check 'real recovery staging refuses a missing canonical setup' {
  $builder=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/Build-RecoveryManifest.ps1') -Raw
  $tokens=$null;$parseErrors=$null;$ast=[Management.Automation.Language.Parser]::ParseInput($builder,[ref]$tokens,[ref]$parseErrors)
  $stagingLoop=$ast.Find({param($node) $node -is [Management.Automation.Language.ForEachStatementAst] -and $node.Extent.Text.Contains("@('config','setup.json')")},$true)
  $plainFile=$ast.Find({param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq 'Assert-PlainFile'},$true)
  . ([scriptblock]::Create($plainFile.Extent.Text))
  $config=Join-Path $root 'missing-config';$secrets=Join-Path $root 'secrets'
  $secureStage=Join-Path $root 'missing-secure-stage';New-RowadProtectedDirectory $secureStage
  $include=[Collections.Generic.List[string]]::new();$hashes=[Collections.Generic.List[object]]::new();$id='missing'
  Reject {. ([scriptblock]::Create($stagingLoop.Extent.Text))}
 }
 Check 'complete release collector accepts the retained disposable fixture' {
  $driverPath=Join-Path $repo 'deployment/scripts/Invoke-CompleteReleaseTests.ps1'
  $tokens=$null;$parseErrors=$null;$ast=[Management.Automation.Language.Parser]::ParseFile($driverPath,[ref]$tokens,[ref]$parseErrors)
  $collector=$ast.Find({param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq 'Collect'},$true)
  if(-not $collector -or $parseErrors.Count){throw 'Release collector unavailable.'}
  . (Join-Path $repo 'deployment/scripts/Release-TestEvidence.ps1')
  . ([scriptblock]::Create($collector.Extent.Text))
  $out=$root+'-collector';New-RowadProtectedDirectory $out
  Collect $root 'host-persistence'
  if(-not (Test-Path -LiteralPath (Join-Path $out 'raw/host-persistence/compose.json'))){throw 'Native Compose fixture evidence was not collected.'}
 }
 Check 'verified source bytes remained unchanged' {foreach($file in $before){if((Get-FileHash -LiteralPath (Join-Path $repo $file.path)).Hash.ToLowerInvariant() -ne $file.sha256){throw "Source changed: $($file.path)"}}}
 $record.result='PASS'
} catch {$record.result='FAIL';$record.error=$_.Exception.Message;throw}
finally {
 foreach($name in $saved.Keys){[Environment]::SetEnvironmentVariable($name,$saved[$name],'Process')}
 $record.source=$before;$record.checks=$checks.ToArray();$record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
 $record|ConvertTo-Json -Depth 12|Set-Content -LiteralPath (Join-Path $root 'result.json')
 if($ResultPath){Copy-Item -LiteralPath (Join-Path $root 'result.json') -Destination $ResultPath}
}
Write-Output "PASS $($checks.Count) host persistence checks; installed acceptance NOT RUN. Evidence: $root"
