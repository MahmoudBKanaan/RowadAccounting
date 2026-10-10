[CmdletBinding()]
param([string] $ResultPath)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
. (Join-Path $repo 'deployment/scripts/Recovery-Failure.ps1')
$id = [guid]::NewGuid().ToString('N')
$root = Join-Path 'C:\RowadBuildCache\disposable\19-04-script-test' $id
if (Test-Path -LiteralPath $root) { throw 'Fresh recovery fixture already exists.' }
New-RowadProtectedDirectory $root
Set-Content -LiteralPath (Join-Path $root 'ROWAD_DISPOSABLE_SCRIPT_TEST.marker') -Value 'ROWAD_DISPOSABLE_SCRIPT_TEST_V1'
$results = [Collections.Generic.List[object]]::new()
$container = $null; $completed = $false; $child = $null
function Check([string] $Name, [bool] $Passed) {
    $results.Add(@{name=$Name;passed=$Passed})
    if (-not $Passed) { throw "Regression failed: $Name" }
}
function Native([string[]] $Arguments) {
    $result = @(& docker @Arguments 2>&1)
    if ($LASTEXITCODE -ne 0) { throw 'Disposable Docker fixture command failed.' }
    return ($result -join "`n").Trim()
}
function Query([string] $Database, [string] $Sql) {
    Native @('exec','-u','postgres',$container,'psql','-X','-At','-v','ON_ERROR_STOP=1','-d',$Database,'-c',$Sql)
}
try {
    $run = Start-RowadRecoveryRun -Operation restore-stage -Root $root -DisposableTest
    $failure = [InvalidOperationException]::new('SENTINEL_SECRET_MUST_NEVER_APPEAR')
    $failure.Data['RowadNativeExitCode'] = 73
    $errorRecord = [Management.Automation.ErrorRecord]::new($failure,'Native','OperationStopped',$null)
    Write-RowadRecoveryFailure -Run $run -ErrorRecord $errorRecord -Step restore-isolated-snapshot
    $record = Get-Content (Join-Path $run.RunDirectory 'recovery-failure.json') -Raw | ConvertFrom-Json
    Check 'native exit and failed step are durable' ($record.nativeExitCode -eq 73 -and $record.step -eq 'restore-isolated-snapshot')
    Check 'protected failure record does not persist exception secrets' (-not ((Get-Content (Join-Path $run.RunDirectory 'recovery-failure.json') -Raw).Contains('SENTINEL_SECRET')))
    Assert-RowadProtectedFile (Join-Path $run.RunDirectory 'recovery-failure.json')
    Check 'failed recovery cannot become successful' $run.Failed
    $promoted=$false
    try { Write-RowadRunState -Run $run -State VERIFIED -Step forbidden; $promoted=$true } catch { }
    Check 'failure promotion is rejected' (-not $promoted)

    $run = Start-RowadRecoveryRun -Operation restore-host -Root $root -DisposableTest
    $script:databaseAttempted=$false
    Invoke-RowadRecoveryContainment -Run $run -StopWriter { throw 'Injected stop failure' } -BlockDatabase { $script:databaseAttempted=$true }
    $record=Get-Content (Join-Path $run.RunDirectory 'recovery-containment.json') -Raw|ConvertFrom-Json
    Check 'writer stop failure still attempts independent database block' ($script:databaseAttempted -and -not $record.writerStopConfirmed -and $record.databaseBlockConfirmed)
    Invoke-RowadRecoveryContainment -Run $run -StopWriter { } -BlockDatabase { throw 'Injected database failure' }
    $record=Get-Content (Join-Path $run.RunDirectory 'recovery-containment.json') -Raw|ConvertFrom-Json
    Check 'database block failure is separately durable' ($record.writerStopConfirmed -and -not $record.databaseBlockConfirmed -and $record.operatorReviewRequired)

    $owner=Get-Content (Join-Path $run.RunDirectory 'recovery-owner.json') -Raw|ConvertFrom-Json
    $rejected=$false;try{Assert-RowadRecoveryOwnerEnded $owner}catch{$rejected=$true}
    Check 'interruption review refuses a live recorded owner' $rejected
    $childScript=Join-Path $root 'interrupted-owner.ps1'
    $scripts=Join-Path $repo 'deployment/scripts'
    @"
. '$scripts\common.ps1'
. '$scripts\Recovery-Failure.ps1'
`$run = Start-RowadRecoveryRun -Operation restore-runtime -Root '$root' -DisposableTest
[IO.File]::WriteAllText('$root\child-run-path.txt',`$run.RunDirectory)
Start-Sleep -Seconds 60
"@ | Set-Content -LiteralPath $childScript
    $child=Start-Process 'C:\Program Files\PowerShell\7\pwsh.exe' -ArgumentList @('-NoProfile','-File',$childScript) -WindowStyle Hidden -PassThru
    $deadline=[DateTimeOffset]::UtcNow.AddSeconds(10)
    while(-not(Test-Path (Join-Path $root 'child-run-path.txt')) -and [DateTimeOffset]::UtcNow -lt $deadline){Start-Sleep -Milliseconds 50}
    Check 'actual child recovery owner published a protected run' (Test-Path (Join-Path $root 'child-run-path.txt'))
    $child.Kill();$child.WaitForExit()
    $directory=Get-Content (Join-Path $root 'child-run-path.txt') -Raw
    $status=Get-Content (Join-Path $directory 'status.json') -Raw|ConvertFrom-Json
    $owner=Get-Content (Join-Path $directory 'recovery-owner.json') -Raw|ConvertFrom-Json
    Assert-RowadRecoveryOwnerEnded $owner
    $interrupted=[pscustomobject]@{Operation=$status.operation;RunId=$status.runId;RunDirectory=$directory;StatusPath=(Join-Path $root 'status/restore-runtime-last-run.json');StartedAtUtc=$status.startedAtUtc;Failed=$false;Completed=$false}
    Write-RowadRecoveryFailure -Run $interrupted -ErrorRecord $errorRecord -Step recovery-owner-interrupted -Interrupted
    $record=Get-Content (Join-Path $directory 'recovery-failure.json') -Raw|ConvertFrom-Json
    Check 'ended owner is durably interrupted without automatic cleanup' ($record.code -eq 'RECOVERY_INTERRUPTED' -and -not $record.automaticCleanupPerformed)

    # Execute each real top-level guarded body with an early invalid confirmation.
    # Only the run destination is redirected to the marked fixture; Docker must
    # never be reached by these refusal cases.
    function Start-RowadRecoveryRun { param($Operation) Start-RowadScriptRun -Operation $Operation -Root $root -DisposableTest }
    foreach($name in @('Restore-Stage.ps1','Restore-RuntimeStage.ps1','Restore-Host.ps1')) {
        $source=Join-Path $scripts $name;$tokens=$null;$parseErrors=$null
        $ast=[Management.Automation.Language.Parser]::ParseFile($source,[ref]$tokens,[ref]$parseErrors)
        Check "$name parses" ($parseErrors.Count -eq 0)
        $body=$ast.EndBlock.Statements | Where-Object { $_ -is [Management.Automation.Language.TryStatementAst] } | Select-Object -Last 1
        $SnapshotId='a'*64;$ConfirmSnapshotId='b'*64;$run=$null;$mutex=$null;$recoveryStep='preflight';$refused=$false
        $Destination=$null # Host must record invalid-path refusal before any host effects.
        try{. ([ScriptBlock]::Create($body.Extent.Text))}catch{$refused=$true}
        Check "$name preflight refusal is durable" ($refused -and $run.Failed -and (Test-Path (Join-Path $run.RunDirectory 'recovery-failure.json')))
    }
    . (Join-Path $scripts 'Recovery-Failure.ps1')
    $stage=Get-Content (Join-Path $scripts 'Restore-Stage.ps1') -Raw
    Check 'all isolated content validation precedes live writer stop' ($stage.IndexOf("'Staged image identity set is incomplete.'") -lt $stage.IndexOf('& docker stop'))
    Check 'isolated database volume creation precedes live writer stop' ($stage.IndexOf('& docker volume create') -lt $stage.IndexOf('& docker stop'))
    $hostSource=Get-Content (Join-Path $scripts 'Restore-Host.ps1') -Raw
    $startup=$hostSource.IndexOf('-RecoveryAccessHeld')
    $containment=$hostSource.IndexOf('Invoke-RowadRecoveryContainment',$startup)
    $failedMarker=$hostSource.IndexOf("state = 'ACTIVATION_FAILED'",$startup)
    Check 'activation attempts containment before writing a possibly unavailable failure record' ($containment -gt $startup -and $containment -lt $failedMarker)
    Check 'independent HTTPS gate closes before SQL barrier release' ($hostSource.IndexOf("state='CLOSED_PENDING_ACCEPTANCE'") -lt $hostSource.IndexOf('$idle = Sql'))
    Check 'HTTPS gate only opens after acceptance records are durable' ($hostSource.IndexOf('Remove-Item -LiteralPath $accessGate') -gt $hostSource.IndexOf('state = ''OPENED''',$startup))

    $name='rowad-reliability-'+$id
    $container=Native @('run','-d','--pull','never','--name',$name,'--label',"rowad.security-reliability=$id",'--network','none','-e','POSTGRES_PASSWORD=disposable-test-only','postgres:17.11-bookworm')
    $ready=$false
    for($i=0;$i -lt 60;$i++){& docker exec -u postgres $container pg_isready -U postgres *> $null;if($LASTEXITCODE -eq 0){$ready=$true;break};Start-Sleep -Milliseconds 500}
    Check 'owned PostgreSQL 17 fixture is ready' $ready
    [void](Query postgres 'CREATE ROLE rowad_migrator;')
    [void](Query postgres 'CREATE DATABASE rowad OWNER rowad_migrator;')
    [void](Query rowad "SET ROLE rowad_migrator; CREATE TABLE recovery_probe(id integer PRIMARY KEY, value text); INSERT INTO recovery_probe VALUES(1,'Arabic archive preserved');")
    [void](Native @('exec','-u','root',$container,'sh','-ec','pg_dump -U postgres -Fc rowad > /tmp/root-only.dump; chmod 600 /tmp/root-only.dump'))
    & docker exec -u postgres $container pg_restore --list /tmp/root-only.dump *> $null
    Check 'original root-owned 0600 archive reproduces container reader denial' ($LASTEXITCODE -ne 0)
    $archive=Join-Path $root 'root-only.dump';[void](Native @('cp',"${container}:/tmp/root-only.dump",$archive))
    Assert-RowadProtectedFile $archive
    $before=(Get-FileHash $archive).Hash
    [void](Query postgres 'DROP DATABASE rowad;');[void](Query postgres 'CREATE DATABASE rowad OWNER rowad_migrator;')
    Invoke-RowadArchiveRestore -Archive $archive -ContainerId $container -TimeoutSeconds 30
    Check 'host byte stream restores root-only archive as unprivileged postgres' ((Query rowad 'SELECT value FROM recovery_probe WHERE id=1') -eq 'Arabic archive preserved')
    Check 'restore preserves protected archive bytes' ((Get-FileHash $archive).Hash -eq $before)
    $bad=Join-Path $root 'invalid.dump';[IO.File]::WriteAllText($bad,'not a PostgreSQL archive')
    $nativeFailure=$null
    try{Invoke-RowadArchiveRestore -Archive $bad -ContainerId $container -TimeoutSeconds 10}catch{$nativeFailure=$_}
    Check 'invalid archive fails with captured native exit and safe classification' ($nativeFailure -and $nativeFailure.Exception.Data['RowadNativeExitCode'] -ne 0 -and $nativeFailure.Exception.Data['RowadFailureReason'] -eq 'ARCHIVE_INVALID')
    # Fault injection only inside this owned, disposable container: emulate a
    # pg_restore executable which stops consuming stdin. The real restore above
    # already established archive and reader correctness.
    [void](Native @('exec','-u','root',$container,'sh','-ec','p=$(command -v pg_restore); mv "$p" "$p.original"; printf "#!/bin/sh\nexec sleep 60\n" > "$p"; chmod 755 "$p"'))
    $large=Join-Path $root 'nonreading-child.dump';[IO.File]::WriteAllBytes($large,[byte[]]::new(2000000))
    $clock=[Diagnostics.Stopwatch]::StartNew();$timeoutFailure=$null
    try{Invoke-RowadArchiveRestore -Archive $large -ContainerId $container -TimeoutSeconds 1}catch{$timeoutFailure=$_}
    Check 'nonreading native restore is bounded and classified' ($timeoutFailure -and $timeoutFailure.Exception.Data['RowadNativeExitCode'] -eq 124 -and $timeoutFailure.Exception.Data['RowadFailureReason'] -eq 'TIME_LIMIT' -and $clock.Elapsed.TotalSeconds -lt 12)
    $processes=Native @('exec','-u','postgres',$container,'sh','-c','for p in /proc/[0-9]*/comm; do cat "$p" 2>/dev/null; done; true')
    Check 'native restore timeout kills the remote nonreading child' (-not (($processes -split "`n") -contains 'sleep'))
    $completed = $true
} finally {
    if($child -and -not $child.HasExited){$child.Kill();$child.WaitForExit()}
    if($container){
        $label=Native @('inspect','--format','{{index .Config.Labels "rowad.security-reliability"}}',$container)
        if($label -ne $id){throw 'Refuse cleanup of an unowned container.'}
        [void](Native @('rm','-f','-v',$container))
    }
    $record=@{state=$(if($completed -and @($results|Where-Object{-not $_.passed}).Count -eq 0){'PASS'}else{'FAIL'});root=$root;checks=@($results);productionTouched=$false;fullReleaseAcceptance='NOT RUN'}
    $json=$record|ConvertTo-Json -Depth 8
    $json|Set-Content (Join-Path $root 'result.json')
    if($ResultPath){$json|Set-Content -LiteralPath $ResultPath}
}
Write-Output "$($results.Count) recovery reliability regressions passed. Evidence: $root"
