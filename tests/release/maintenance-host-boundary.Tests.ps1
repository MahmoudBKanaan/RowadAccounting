[CmdletBinding()]
param([Parameter(Mandatory)][string]$FixtureRoot,[Parameter(Mandatory)][string]$ResultPath)
$ErrorActionPreference='Stop';$PSNativeCommandUseErrorActionPreference=$false
if(-not $IsWindows -or $PSVersionTable.PSVersion.Major -lt 7){throw 'Windows PowerShell 7 required.'}
$root=[IO.Path]::GetFullPath($FixtureRoot);$id=Split-Path $root -Leaf
if((Split-Path $root -Parent) -ne 'C:\RowadBuildCache\disposable\maintenance-boundary' -or $id -notmatch '^[a-f0-9]{32}$' -or (Get-Content -LiteralPath (Join-Path $root 'ROWAD_MAINTENANCE_BOUNDARY.marker') -Raw).Trim() -ne $id){throw 'Exact owned fixture required.'}
$source=Join-Path $root 'source';$hostRoot=Join-Path $root 'host-boundary';if(Test-Path -LiteralPath $hostRoot){throw 'Fresh host-contract destination required.'}
. (Join-Path $source 'deployment/scripts/common.ps1');New-RowadProtectedDirectory $hostRoot
$cases=[Collections.Generic.List[object]]::new();$nativeCommands=[Collections.Generic.List[object]]::new();$pwsh=Join-Path $PSHOME 'pwsh.exe'
function Case([string]$caseName,[scriptblock]$body){& $body;$cases.Add(@{name=$caseName;state='PASS'})}
function Reject([scriptblock]$body){$rejected=$false;try{& $body|Out-Null}catch{$rejected=$true};if(-not $rejected){throw 'Expected boundary rejection did not occur.'}}
function Native([string]$name,[string]$exe,[string[]]$arguments,[int]$expected=0){$log=Join-Path $hostRoot ($name+'.log');& $exe @arguments *> $log;$code=$LASTEXITCODE;$nativeCommands.Add(@{name=$name;command=@($exe)+$arguments;nativeExit=$code;expectedExit=$expected;log=$log});if($code -ne $expected){throw "Native boundary probe failed: $name exit=$code expected=$expected"}}
function Ast([string]$path){$tokens=$null;$errors=$null;$ast=[Management.Automation.Language.Parser]::ParseFile($path,[ref]$tokens,[ref]$errors);if($errors.Count){throw 'Trusted source parse failed.'};return $ast}
. (Join-Path $source 'deployment/scripts/Backup-CommandContract.ps1')
$now=[DateTimeOffset]::UtcNow;$requestId=[guid]::NewGuid().ToString('D');$request=Join-Path $hostRoot 'request.processing'
$valid="schemaVersion=1`nrequestId=$requestId`naction=BACKUP`nrequestedAtUtc=$($now.ToString('o'))`n"
foreach($action in @('BACKUP','RESTORE_VERIFY')){Case "finite-parser-$action" {[IO.File]::WriteAllText($request,$valid.Replace('action=BACKUP',"action=$action"));$r=Read-RowadBackupCommand $request $now;if($r.action -ne $action -or $r.id -ne $requestId){throw 'Finite action changed.'}}}
$attacks=@(
 @{name='shell-semicolon';text=$valid.Replace('action=BACKUP','action=BACKUP; calc.exe')},
 @{name='shell-pipe';text=$valid.Replace('action=BACKUP','action=BACKUP | powershell.exe')},
 @{name='shell-expression';text=$valid.Replace('action=BACKUP','action=$(calc.exe)')},
 @{name='encoded-command';text=$valid.Replace('action=BACKUP','action=powershell -EncodedCommand AAAA')},
 @{name='live-restore';text=$valid.Replace('action=BACKUP','action=RESTORE_LIVE')},
 @{name='delete';text=$valid.Replace('action=BACKUP','action=DELETE')},
 @{name='arbitrary-run';text=$valid.Replace('action=BACKUP','action=RUN_COMMAND')},
 @{name='extra-script';text=$valid+"scriptPath=C:/attacker.ps1`n"},
 @{name='extra-argv';text=$valid+"arguments=-Command calc.exe`n"},
 @{name='extra-live-destination';text=$valid+"destination=C:/RowadData/live`n"},
 @{name='extra-config';text=$valid+"configPath=C:/attacker.json`n"},
 @{name='extra-repository';text=$valid+"repositoryPath=C:/private`n"},
 @{name='duplicate-action';text=$valid+"action=RESTORE_VERIFY`n"},
 @{name='duplicate-id';text=$valid+"requestId=$requestId`n"},
 @{name='newline-injection';text=$valid.Replace('action=BACKUP',"action=BACKUP`ncalc.exe")},
 @{name='schema';text=$valid.Replace('schemaVersion=1','schemaVersion=2')},
 @{name='bad-id';text=$valid.Replace($requestId,'../../calc.exe')},
 @{name='bad-date';text=$valid.Replace($now.ToString('o'),'$(calc.exe)')},
 @{name='future';text=$valid.Replace($now.ToString('o'),$now.AddMinutes(3).ToString('o'))},
 @{name='stale';text=$valid.Replace($now.ToString('o'),$now.AddHours(-25).ToString('o'))},
 @{name='oversized';text=$valid+('x'*513)},
 @{name='missing-action';text=$valid.Replace("action=BACKUP`n",'')}
)
foreach($attack in $attacks){Case ('reject-'+$attack.name) {[IO.File]::WriteAllText($request,$attack.text);Reject {Read-RowadBackupCommand $request $now}}}
Case 'missing-file-rejected' {Reject {Read-RowadBackupCommand (Join-Path $hostRoot 'never-created') $now}}

# Extract the exact trusted worker branch. Only its fixed callee files are stubs.
$worker=Join-Path $source 'deployment/scripts/Process-BackupCommand.ps1';$ast=Ast $worker
$branch=@($ast.FindAll({param($n)$n -is [Management.Automation.Language.IfStatementAst] -and $n.Clauses[0].Item1.Extent.Text -eq "`$action -eq 'BACKUP'"},$true));if($branch.Count -ne 1){throw 'Exact dispatch branch not identified.'}
$dispatch=$branch[0].Extent.Text;$stub=Join-Path $hostRoot 'fixed-callee-stubs';New-Item -ItemType Directory -Path $stub|Out-Null;$calls=Join-Path $stub 'calls.jsonl'
foreach($name in @('backup.ps1','retention.ps1','Verify-BackupSnapshot.ps1')){
 $body="param([switch]`$SnapshotOnce,[string]`$ConfigPath)`n@{name='$name';snapshotOnce=`$SnapshotOnce.IsPresent;config=`$ConfigPath}|ConvertTo-Json -Compress|Add-Content -LiteralPath '$calls'`nif(Test-Path -LiteralPath '$stub\fail-$name.marker'){exit 7}`nexit 0`n"
 [IO.File]::WriteAllText((Join-Path $stub $name),$body)
}
foreach($action in @('BACKUP','RESTORE_VERIFY')){
 $child=Join-Path $stub "dispatch-$action.ps1";[IO.File]::WriteAllText($child,"`$ErrorActionPreference='Stop'`n`$PSNativeCommandUseErrorActionPreference=`$false`n`$pwsh=Join-Path `$PSHOME 'pwsh.exe'`n`$action='$action'`n`$expected='FIXTURE_ONLY_FIXED_CONFIG'`n$dispatch`n")
 Case "fixed-dispatch-$action" {Native "dispatch-$action" $pwsh @('-NoProfile','-NonInteractive','-File',$child)}
}
Case 'fixed-callees-and-config-only' {$observed=@(Get-Content -LiteralPath $calls|ForEach-Object{$_|ConvertFrom-Json -AsHashtable});if(($observed.name -join '|') -ne 'backup.ps1|retention.ps1|Verify-BackupSnapshot.ps1' -or -not $observed[0].snapshotOnce -or $observed[1].snapshotOnce -or $observed[2].snapshotOnce -or @($observed|Where-Object config -ne 'FIXTURE_ONLY_FIXED_CONFIG').Count){throw 'Dispatch accepted an arbitrary callee/config.'}}
foreach($name in @('backup.ps1','retention.ps1','Verify-BackupSnapshot.ps1')){
 Case "failing-fixed-callee-$name" {$marker=Join-Path $stub "fail-$name.marker";Set-Content -LiteralPath $marker -Value 'OWNED_STUB';$action=if($name -eq 'Verify-BackupSnapshot.ps1'){'RESTORE_VERIFY'}else{'BACKUP'};try{Native "fail-$name" $pwsh @('-NoProfile','-NonInteractive','-File',(Join-Path $stub "dispatch-$action.ps1")) 1}finally{Remove-Item -LiteralPath $marker -Force}}
}
Case 'installed-worker-guard-refuses-fixture-config' {$config=Join-Path $hostRoot 'not-installed-config.json';Set-Content -LiteralPath $config -Value '{}';Native 'actual-worker-location-guard' $pwsh @('-NoProfile','-NonInteractive','-File',$worker,'-ConfigPath',$config) 1}

# Execute the actual operator helper with a Docker boundary stub. It may supply
# only its finite loopback routes; no real host/container command is run here.
$helper=Join-Path $source 'deployment/scripts/Invoke-LocalMaintenanceControl.ps1';$global:rowad47DockerCalls=[Collections.Generic.List[object]]::new();$global:rowad47FakeExit=0
function docker {$global:rowad47DockerCalls.Add(@{arguments=@($args);input=@($input)});$global:LASTEXITCODE=$global:rowad47FakeExit;if($global:rowad47FakeExit -eq 0){'{"phase":"IDLE"}'}}
$fakeContainer='a'*64;$lease='11111111-1111-1111-1111-111111111111'
foreach($op in @('Status','Summary','Prepare','Quiesce','Heartbeat','Snapshotting','Verifying','Release','Recover')){
 Case "operator-helper-$op" {$body=switch($op){'Prepare'{@{ownerId='s47-fixed-fixture'}}'Release'{@{token=$lease;confirmedNoBackupReader=$true}}'Recover'{@{confirmedNoBackupReader=$true;reason='ISOLATED_TEST'}}{$_ -in @('Status','Summary')}{@{}}default{@{token=$lease}}};$null=& $helper -ContainerId $fakeContainer -Operation $op -Body $body;$last=$global:rowad47DockerCalls[$global:rowad47DockerCalls.Count-1];if(($last.arguments|Select-Object -First 5) -join '|' -ne "exec|-i|$fakeContainer|bash|-c" -or $last.arguments[5] -notmatch 'url="http://127.0.0.1:8080/internal/maintenance' -or $last.arguments[5] -notmatch 'ROWAD_MAINTENANCE_CONTROL_TOKEN' -or $last.arguments[5] -match 'docker.sock|eval |bash -c \$'){throw 'Operator helper expanded arbitrary control execution.'}}
}
Case 'operator-helper-bounds' {
 $prior=$global:rowad47DockerCalls.Count
 foreach($spec in @(@{ContainerId='abc;calc';Operation='Status'},@{ContainerId=$fakeContainer;Operation='RUN_COMMAND'},@{ContainerId=$fakeContainer;Operation='Status';Body=@{unexpected='x'}},@{ContainerId=$fakeContainer;Operation='Prepare';Body=@{ownerId='owner; calc.exe'}},@{ContainerId=$fakeContainer;Operation='Prepare';Body=@{ownerId='fixed';command='calc'}},@{ContainerId=$fakeContainer;Operation='Quiesce';Body=@{token='calc'}},@{ContainerId=$fakeContainer;Operation='Heartbeat';Body=@{token=$lease;command='calc'}},@{ContainerId=$fakeContainer;Operation='Release';Body=@{token=$lease;confirmedNoBackupReader=$false}},@{ContainerId=$fakeContainer;Operation='Recover';Body=@{confirmedNoBackupReader=$true;reason='calc.exe'}})){Reject {& $helper @spec}}
 if($global:rowad47DockerCalls.Count -ne $prior){throw 'Invalid helper payload reached execution boundary.'}
}
Case 'operator-helper-native-failure-propagates' {$global:rowad47FakeExit=7;try{Reject {& $helper -ContainerId $fakeContainer -Operation Status}}finally{$global:rowad47FakeExit=0}}
Remove-Item Function:docker

Case 'protected-fixture-secret-acl-accepted' {$file=Join-Path $hostRoot 'fixture-secret.txt';[IO.File]::WriteAllText($file,'INERT_FIXTURE_ONLY');Assert-RowadProtectedFile $file}
Case 'broad-secret-file-acl-rejected' {$file=Join-Path $hostRoot 'fixture-secret.txt';$prior=Get-Acl -LiteralPath $file;$bad=Get-Acl -LiteralPath $file;$sid=[Security.Principal.SecurityIdentifier]::new('S-1-1-0');$rule=[Security.AccessControl.FileSystemAccessRule]::new($sid,'Read','Allow');$bad.AddAccessRule($rule);try{Set-Acl -LiteralPath $file -AclObject $bad;Reject {Assert-RowadProtectedFile $file}}finally{Set-Acl -LiteralPath $file -AclObject $prior};Remove-Item -LiteralPath $file -Force}
Case 'six-source-secret-generations-are-distinct-and-96-hex' {$init=Ast (Join-Path $source 'deployment/scripts/Initialize-ProductionHostFiles.ps1');$fn=$init.Find({param($n)$n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'New-RandomSecret'},$true);. ([scriptblock]::Create($fn.Extent.Text));$values=@(1..6|ForEach-Object{New-RandomSecret});if(@($values|Select-Object -Unique).Count -ne 6 -or @($values|Where-Object{$_ -notmatch '^[A-F0-9]{96}$'}).Count){throw 'Credential generator failed.'};$values=$null}

# Render, inspect and retain Compose configuration; never up/start any service.
$composeEnv=Join-Path $hostRoot 'compose-inert.env';$emptyEnv=Join-Path $hostRoot 'empty-app.env';[IO.File]::WriteAllText($emptyEnv,'')
$envValues=@{ROWAD_APP_REPOSITORY='rowad-fixture/app';ROWAD_APP_DIGEST=('a'*64);ROWAD_WEB_REPOSITORY='rowad-fixture/web';ROWAD_WEB_DIGEST=('b'*64);ROWAD_APP_ENV_FILE=$emptyEnv;ROWAD_HOST_UPLOAD_ROOT=(Join-Path $hostRoot 'uploads');ROWAD_HOST_REPORT_TEMP_ROOT=(Join-Path $hostRoot 'reports');ROWAD_CONFIG_ROOT=(Join-Path $hostRoot 'config');ROWAD_HOST_STATUS_ROOT=(Join-Path $hostRoot 'status');ROWAD_HOST_BACKUP_COMMAND_ROOT=(Join-Path $hostRoot 'commands');ROWAD_HOST_LOG_ROOT=(Join-Path $hostRoot 'logs');ROWAD_SECRET_ROOT=(Join-Path $hostRoot 'secrets');ROWAD_HOST_IP='127.0.0.1';ROWAD_HTTPS_PORT='443'}
[IO.File]::WriteAllText($composeEnv,(@($envValues.GetEnumerator()|Sort-Object Key|ForEach-Object{"$($_.Key)=$($_.Value.Replace('\','/'))"}) -join "`n")+"`n")
Native 'production-compose-render' 'docker.exe' @('compose','--env-file',$composeEnv,'-f',(Join-Path $source 'deployment/compose.yaml'),'config','--format','json')
$render=Get-Content -LiteralPath (Join-Path $hostRoot 'production-compose-render.log') -Raw|ConvertFrom-Json -AsHashtable
Case 'production-compose-no-docker-socket-or-host-network' {foreach($s in $render.services.Values){if(($s.ContainsKey('network_mode') -and $s.network_mode -eq 'host') -or ($s.ContainsKey('privileged') -and $s.privileged -eq $true) -or ($s.ContainsKey('environment') -and $s.environment.ContainsKey('DOCKER_HOST'))){throw 'Host execution/network authority configured.'};foreach($m in $s.volumes){if($m.type -eq 'npipe' -or ($m.source+' '+$m.target) -match '(?i)docker[._-]?(sock|engine)|/var/run/docker|/run/docker'){throw 'Docker socket mounted.'}}}}
Case 'production-compose-only-proxy-publishes-a-port' {if($render.services.app.ContainsKey('ports') -or $render.services.db.ContainsKey('ports') -or $render.services.web.ports.Count -ne 1 -or $render.services.web.ports[0].target -ne 8443){throw 'Backend/management exposed.'}}
Case 'production-compose-web-has-only-readonly-tls' {$v=$render.services.web.volumes;if($v.Count -ne 1 -or $v[0].target -ne '/etc/rowad/tls' -or -not $v[0].read_only){throw 'Proxy mounts include application authority.'}}
Case 'production-compose-app-handoff-and-status-are-separate' {$a=$render.services.app.volumes;$command=@($a|Where-Object target -eq '/var/lib/rowad/backup-commands');$status=@($a|Where-Object target -eq '/var/lib/rowad/status');if($command.Count -ne 1 -or ($command[0].ContainsKey('read_only') -and $command[0].read_only) -or $status.Count -ne 1 -or -not $status[0].read_only -or @($a|Where-Object{$_.target -match '(?i)C:/RowadApp|/repository|/restore-stage|/run/secrets'}).Count){throw 'Handoff widened to host secrets/release/restore authority.'}}
@{instruction=47;state='PASS';fixtureRoot=$root;cases=@($cases.ToArray());caseCount=$cases.Count;nativeCommands=@($nativeCommands.ToArray());hostDispatchCallees='inert fixed-name stubs';installedWorkerExecuted=$false;actualWorkerEarlyLocationGuardExecuted=$true;actualBackupOrRestoreExecuted=$false;operatorHelperDockerBoundary='stub';productionComposeRenderedOnly=$true;productionTouched=$false;launchApproved=$false;scope='Real Windows parser/ACL/config/helper checks; exact dispatch source with inert callees. Actual HTTP/container controls tested separately.'}|ConvertTo-Json -Depth 20|Set-Content -LiteralPath $ResultPath -Encoding utf8
Write-Output "PASS $($cases.Count) finite host boundary checks. Installed host operations NOT RUN."
