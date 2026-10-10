[CmdletBinding()]
param([Parameter(Mandatory)][string]$ResultPath)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$root=Join-Path 'C:\RowadBuildCache\disposable\operations-dispatch' ([guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $root -Force|Out-Null
Set-Content -LiteralPath (Join-Path $root 'ROWAD_DISPOSABLE_DISPATCH.marker') -Value 'CONTRACT_ONLY_NO_INSTALLED_WORKER'
$cases=[Collections.Generic.List[object]]::new()
function Parse([string]$path){$tokens=$null;$errors=$null;$ast=[Management.Automation.Language.Parser]::ParseFile($path,[ref]$tokens,[ref]$errors);if($errors.Count){throw 'Source parse errors.'};return $ast}
$worker=Join-Path $repo 'deployment/scripts/Process-BackupCommand.ps1'
$ast=Parse $worker
$branch=@($ast.FindAll({param($n)$n -is [Management.Automation.Language.IfStatementAst] -and $n.Clauses[0].Item1.Extent.Text -eq "`$action -eq 'BACKUP'"},$true))
if($branch.Count -ne 1){throw 'Cannot identify the exact production dispatch branch.'}
$source=$branch[0].Extent.Text
. (Join-Path $repo 'deployment/scripts/Backup-CommandContract.ps1')
foreach($action in @('BACKUP','RESTORE_VERIFY')){
 $path=Join-Path $root "$action.properties"
 [IO.File]::WriteAllText($path,"schemaVersion=1`nrequestId=$([guid]::NewGuid().ToString('D'))`naction=$action`nrequestedAtUtc=$([DateTimeOffset]::UtcNow.ToString('o'))`n")
 $command=Read-RowadBackupCommand $path
 if($command.action -ne $action){throw 'Parser changed action.'}
}
foreach($action in @('RESTORE_LIVE','RESTORE','DELETE')){
 $path=Join-Path $root "$action.properties"
 [IO.File]::WriteAllText($path,"schemaVersion=1`nrequestId=$([guid]::NewGuid().ToString('D'))`naction=$action`nrequestedAtUtc=$([DateTimeOffset]::UtcNow.ToString('o'))`n")
 $rejected=$false;try{[void](Read-RowadBackupCommand $path)}catch{$rejected=$true}
 if(-not $rejected){throw 'Host parser accepted unsupported action.'}
 $cases.Add(@{name="reject-$action";state='PASS'})
}
$callsFile=Join-Path $root 'dispatch.jsonl'
foreach($name in @('backup.ps1','retention.ps1','Verify-BackupSnapshot.ps1')){
 $mock="param([switch]`$SnapshotOnce,[string]`$ConfigPath)`n@{name='$name';snapshotOnce=`$SnapshotOnce.IsPresent;config=`$ConfigPath}|ConvertTo-Json -Compress|Add-Content -LiteralPath '$callsFile'`nif(Test-Path -LiteralPath '$root\fail-verifier.marker'){exit 7}`nexit 0"
 [IO.File]::WriteAllText((Join-Path $root $name),$mock)
}
foreach($action in @('BACKUP','RESTORE_VERIFY')){
 $dispatch=Join-Path $root "run-$action.ps1"
 [IO.File]::WriteAllText($dispatch,"`$ErrorActionPreference='Stop'`n`$pwsh=Join-Path `$PSHOME 'pwsh.exe'`n`$action='$action'`n`$expected='FIXTURE_CONFIG_NO_CREDENTIALS'`n$source`n")
 & (Join-Path $PSHOME 'pwsh.exe') -NoProfile -NonInteractive -File $dispatch
 if($LASTEXITCODE -ne 0){throw 'Extracted dispatch failed.'}
 $cases.Add(@{name="exact-dispatch-$action";state='PASS';boundaryCallees='fixture stubs'})
}
$calls=@(Get-Content -LiteralPath $callsFile|ForEach-Object{$_|ConvertFrom-Json -AsHashtable})
if(($calls.name -join '|') -ne 'backup.ps1|retention.ps1|Verify-BackupSnapshot.ps1' -or -not $calls[0].snapshotOnce -or $calls[1].snapshotOnce -or $calls[2].snapshotOnce){throw 'Wrong production dispatch or parameters.'}
Set-Content -LiteralPath (Join-Path $root 'fail-verifier.marker') -Value 'fixture-only'
& (Join-Path $PSHOME 'pwsh.exe') -NoProfile -NonInteractive -File (Join-Path $root 'run-RESTORE_VERIFY.ps1') *> (Join-Path $root 'failed-verifier.log')
if($LASTEXITCODE -eq 0){throw 'Failed verifier dispatch succeeded.'}
$cases.Add(@{name='failed-verifier-dispatch';state='PASS'})
# Execute the exact production argument-builder AST, with filesystem checks stubbed
# at the boundary. No installed directory/secret access and no Docker call here.
$tool=Join-Path $repo 'deployment/scripts/Invoke-MaintenanceTool.ps1'
$toolAst=Parse $tool
$addMount=$toolAst.Find({param($n)$n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'Add-Mount'},$true)
Invoke-Expression $addMount.Extent.Text
function Assert-LocalDirectory([string]$path){return $path}
function Assert-LocalFile([string]$path){return 'FIXTURE_PASSWORD_PATH'}
function Assert-RepositoryDirectory([string]$path){return $path}
$text=Get-Content -LiteralPath $tool -Raw
$start=$text.IndexOf('$arguments = [System.Collections.Generic.List[string]]::new()')
$end=$text.IndexOf('if ($DryRun) {',$start)
if($start -lt 0 -or $end -le $start){throw 'Argument builder not identified.'}
$Operation='RestoreStage';$Destination='C:\RowadData\restore-staging\fixture-contract';$RepositoryPath='FIXTURE_REPOSITORY';$ImageReference='fixture@sha256:'+('a'*64);$BackupRunId='';$SnapshotId='b'*64
Invoke-Expression $text.Substring($start,$end-$start)
$mounts=@($arguments|Where-Object{$_ -like 'type=bind,*'})
if($mounts.Count -ne 3 -or @($mounts|Where-Object{$_ -match 'dst=/repository,readonly$'}).Count -ne 1 -or @($mounts|Where-Object{$_ -match 'dst=/restore-stage$'}).Count -ne 1 -or @($mounts|Where-Object{$_ -match 'dst=/run/secrets/restic-password,readonly$'}).Count -ne 1 -or ($arguments -join ' ') -notmatch '--network none' -or ($mounts -join ' ') -match 'dst=/uploads|dst=/staging|backup-db-password') {throw 'RestoreStage argument isolation failed.'}
$cases.Add(@{name='exact-restore-stage-argument-builder';state='PASS';mounts=$mounts;network='none';filesystemBoundaryStubs=$true})
$verify=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/Verify-BackupSnapshot.ps1') -Raw
$health=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/Backup-SnapshotHealth.ps1') -Raw
if($verify -notmatch 'Invoke-RowadSnapshotHealth' -or $verify -notmatch '\-KeepRestored' -or $verify -match 'Restore-Host|Restore-Stage\.ps1|Stop-Rowad|restore-active|maintenance-control' -or $health -notmatch '\$stageRoot = ''C:\\RowadData\\restore-staging''' -or $health -notmatch '\-Operation RestoreStage' -or $health -notmatch 'createdb -U postgres rowad_verify'){throw 'Ordinary restore chain changed.'}
$cases.Add(@{name='ordinary-restore-source-chain';state='PASS';freshStage=$true;freshDatabase=$true;hostReplacementScriptsAbsent=$true})
@{instruction=23;state='PASS';fixtureRoot=$root;cases=@($cases);successfulDispatchCalls=$calls;productionTouched=$false;installedHostWorkerExecuted=$false;dispatchBranchSha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($source))).ToLowerInvariant();sourceHashes=@{worker=(Get-FileHash -LiteralPath $worker -Algorithm SHA256).Hash.ToLowerInvariant();tool=(Get-FileHash -LiteralPath $tool -Algorithm SHA256).Hash.ToLowerInvariant()};scope='Exact source dispatch/argument builder with host boundary stubs; actual restoration tested separately.'}|ConvertTo-Json -Depth 10|Set-Content -LiteralPath $ResultPath
Write-Output "PASS $($cases.Count) host contract/dispatch/isolation checks; protected installed worker NOT RUN."
