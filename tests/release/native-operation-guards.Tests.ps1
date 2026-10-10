[CmdletBinding()]
param([Parameter(Mandatory)][string]$ResultPath)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot '../../deployment/scripts/common.ps1')
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$root = Join-Path 'C:\RowadBuildCache\disposable\19-04-script-test' ('qualification30-' + [guid]::NewGuid().ToString('N'))
New-RowadProtectedDirectory $root
[IO.File]::WriteAllText((Join-Path $root 'ROWAD_DISPOSABLE_SCRIPT_TEST.marker'), 'ROWAD_DISPOSABLE_SCRIPT_TEST_V1')
$pwsh = Join-Path $PSHOME 'pwsh.exe'
$cases = [Collections.Generic.List[object]]::new()
function Check([string]$Name, [scriptblock]$Body) {
    & $Body
    $cases.Add(@{name=$Name;state='PASS'})
    Write-Output "PASS $Name"
}
function Reject([scriptblock]$Body) {
    $rejected=$false
    try { & $Body | Out-Null } catch { $rejected=$true }
    if (-not $rejected) { throw 'Expected guard rejection did not occur.' }
}
function State($Run) { Get-Content -LiteralPath $Run.StatusPath -Raw | ConvertFrom-Json }
function NewRun([string]$Name) { Start-RowadScriptRun -Operation $Name -Root $root -DisposableTest }
function NoSuccess($Run) {
    if ((State $Run).state -ne 'FAILED' -or -not $Run.Failed) { throw 'Failure was not recorded.' }
    foreach($state in @('SUCCEEDED','PREFLIGHT_SUCCEEDED','VERIFIED','PROBE_SUCCEEDED','DUMP_SUCCEEDED','RECOVERY_SET_VERIFIED')) {
        Reject { Write-RowadRunState -Run $Run -State $state -Step false-success }
    }
    if ((State $Run).state -ne 'FAILED') { throw 'Failure was overwritten.' }
}
$probe=Join-Path $root 'native-probe.ps1'
[IO.File]::WriteAllText($probe, @'
param([string]$Mode,[string]$Marker)
$data=[byte[]]::new(1048576)
for($i=0;$i -lt $data.Length;$i++){$data[$i]=[byte]($i%256)}
$out=[Console]::OpenStandardOutput()
if($Mode -eq 'wait') {
 [IO.File]::WriteAllText($Marker,[string]$PID)
 $out.Write($data,0,65536);$out.Flush()
 while($true){Start-Sleep -Milliseconds 200}
}
$out.Write($data,0,$data.Length);$out.Flush()
$err=[Console]::OpenStandardError();$err.Write($data,0,$data.Length);$err.Flush()
if($Mode -eq 'fail'){exit 37}
exit 0
'@)
$expected=[byte[]]::new(1048576)
for($i=0;$i -lt $expected.Length;$i++){$expected[$i]=[byte]($i%256)}
$expectedHash=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($expected)).ToLowerInvariant()
$binary=Join-Path $root 'good.partial'
Check 'binary-byte-preservation-and-concurrent-stderr-drain' {
    $run=NewRun 'binary-good'
    Invoke-RowadExternal -Run $run -Step bytes -Executable $pwsh -Arguments @('-NoProfile','-File',$probe,'good') -BinaryOutputPath $binary -ApprovedBinaryRoot $root
    if((Get-Item -LiteralPath $binary).Length -ne $expected.Length -or (Get-FileHash -LiteralPath $binary).Hash.ToLowerInvariant() -ne $expectedHash) { throw 'Native binary output was changed.' }
    if((State $run).state -ne 'RUNNING' -or $run.Completed) { throw 'A successful subprocess prematurely finalized its operation.' }
    Write-RowadRunState -Run $run -State VERIFIED -Step checked-bytes
    Reject { Write-RowadRunState -Run $run -State SUCCEEDED -Step duplicate-final }
    Reject { Invoke-RowadExternal -Run $run -Step after-final -Executable $pwsh }
}
Check 'native-exit-37-with-complete-binary-output-still-fails' {
    $run=NewRun 'native-fail';$path=Join-Path $root 'failed.partial'
    Reject { Invoke-RowadExternal -Run $run -Step native-fail -Executable $pwsh -Arguments @('-NoProfile','-File',$probe,'fail') -BinaryOutputPath $path -ApprovedBinaryRoot $root }
    if((State $run).exitCode -ne 37 -or (Get-FileHash -LiteralPath $path).Hash.ToLowerInvariant() -ne $expectedHash) { throw 'Expected nonzero native exit and complete output were not observed.' }
    NoSuccess $run
    Reject { Invoke-RowadExternal -Run $run -Step retry -Executable $pwsh }
}
Check 'native-failure-with-no-binary-capture-still-fails' {
    $run=NewRun 'discard-fail'
    Reject { Invoke-RowadExternal -Run $run -Step native-fail -Executable $pwsh -Arguments @('-NoProfile','-File',$probe,'fail') }
    if((State $run).exitCode -ne 37){throw 'Discarded output masked the exit code.'};NoSuccess $run
}
Check 'missing-executable-is-failed' {
    $run=NewRun 'missing-tool'
    Reject { Invoke-RowadExternal -Run $run -Step missing -Executable (Join-Path $root 'missing.exe') };NoSuccess $run
}
Check 'binary-target-needs-approved-root' {
    $run=NewRun 'no-binary-root'
    Reject { Invoke-RowadExternal -Run $run -Step unsafe -Executable $pwsh -BinaryOutputPath (Join-Path $root 'no-root.partial') };NoSuccess $run
}
Check 'binary-target-cannot-publish-final-file' {
    $run=NewRun 'final-target'
    Reject { Invoke-RowadExternal -Run $run -Step unsafe -Executable $pwsh -BinaryOutputPath (Join-Path $root 'published.dump') -ApprovedBinaryRoot $root };NoSuccess $run
    if(Test-Path -LiteralPath (Join-Path $root 'published.dump')) { throw 'Unsafe final file was created.' }
}
Check 'binary-target-cannot-overwrite-existing-output' {
    $run=NewRun 'existing-target'
    Reject { Invoke-RowadExternal -Run $run -Step overwrite -Executable $pwsh -BinaryOutputPath $binary -ApprovedBinaryRoot $root };NoSuccess $run
    if((Get-FileHash -LiteralPath $binary).Hash.ToLowerInvariant() -ne $expectedHash) { throw 'Prior output changed.' }
}
Check 'binary-target-cannot-escape-direct-staging-child' {
    $run=NewRun 'escape-target'
    Reject { Invoke-RowadExternal -Run $run -Step traversal -Executable $pwsh -BinaryOutputPath (Join-Path $root '../escaped.partial') -ApprovedBinaryRoot $root };NoSuccess $run
}
Check 'explicit-native-exit-sticky-after-later-successful-command' {
    $run=NewRun 'sticky-exit'
    & $pwsh -NoProfile -Command 'exit 23'
    $failedExit=$LASTEXITCODE
    & $pwsh -NoProfile -Command 'exit 0'
    Reject { Assert-RowadLastExit -Run $run -Step first-exit -ExitCode $failedExit }
    if((State $run).exitCode -ne 23) { throw 'Captured native exit changed.' };NoSuccess $run
}
# Import the real maintenance-mutex function with only its global name replaced:
# the installed maintenance mutex is never acquired or disturbed by this fixture.
$common=Join-Path $repo 'deployment/scripts/common.ps1'
$tokens=$null;$errors=$null
$ast=[Management.Automation.Language.Parser]::ParseFile($common,[ref]$tokens,[ref]$errors)
if($errors.Count){throw 'Common helper does not parse.'}
$mutexName='Global\RowadGuard30-'+[guid]::NewGuid().ToString('N')
$definition=$ast.Find({param($n)$n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'Enter-RowadMaintenanceMutex'},$true).Extent.Text
if(-not $definition.Contains('Global\RowadBackupRestore')) { throw 'Mutex boundary changed.' }
$fixtureDefinition=$definition.Replace('Global\RowadBackupRestore',$mutexName)
Invoke-Expression $fixtureDefinition
$interrupted=Join-Path $root 'interrupted-worker.ps1'
$ready=Join-Path $root 'interruption-ready.json'
$commonLiteral=$common.Replace("'","''");$rootLiteral=$root.Replace("'","''");$readyLiteral=$ready.Replace("'","''")
[IO.File]::WriteAllText($interrupted,"`$ErrorActionPreference='Stop'`n. '$commonLiteral'`n$fixtureDefinition`n`$mutex=Enter-RowadMaintenanceMutex`n`$run=Start-RowadScriptRun -Operation interrupted -Root '$rootLiteral' -DisposableTest`n[IO.File]::WriteAllBytes('$rootLiteral\interrupted.partial',[byte[]](0..255))`n@{pid=`$PID;runDirectory=`$run.RunDirectory;statusPath=`$run.StatusPath}|ConvertTo-Json|Set-Content -LiteralPath '$readyLiteral'`nwhile(`$true){Start-Sleep -Milliseconds 200}`n")
$child=$null
Check 'hard-interruption-leaves-running-and-abandoned-not-success' {
    $observer=[Threading.Mutex]::new($false,$mutexName)
    try {
        $child=Start-Process -FilePath $pwsh -ArgumentList @('-NoProfile','-NonInteractive','-File',$interrupted) -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $root 'interrupted.stdout.log') -RedirectStandardError (Join-Path $root 'interrupted.stderr.log')
        $deadline=[DateTime]::UtcNow.AddSeconds(20)
        while(-not(Test-Path -LiteralPath $ready)) {if($child.HasExited -or [DateTime]::UtcNow -gt $deadline){throw 'Owned interruption fixture did not become ready.'};Start-Sleep -Milliseconds 100}
        $info=Get-Content -LiteralPath $ready -Raw|ConvertFrom-Json
        $owned=Get-CimInstance Win32_Process -Filter "ProcessId=$($child.Id)"
        if($info.pid -ne $child.Id -or $owned.ExecutablePath -ne $pwsh -or -not $owned.CommandLine.Contains($interrupted)) {throw 'Interrupted process ownership failed.'}
        Reject { Enter-RowadMaintenanceMutex }
        $child.Kill();$child.WaitForExit()
        if($child.ExitCode -eq 0){throw 'Interrupted process returned success.'}
        $status=Get-Content -LiteralPath $info.statusPath -Raw|ConvertFrom-Json
        $events=@(Get-Content -LiteralPath (Join-Path $info.runDirectory 'events.jsonl')|ForEach-Object{$_|ConvertFrom-Json})
        if($status.state -ne 'RUNNING' -or @($events|Where-Object state -ne 'RUNNING').Count -ne 0) {throw 'Hard interruption published final success.'}
        if((Get-Item -LiteralPath (Join-Path $root 'interrupted.partial')).Length -ne 256){throw 'Partial output was not retained for review.'}
        $abandoned=$false
        try {Enter-RowadMaintenanceMutex|Out-Null} catch {$abandoned=$_.Exception.Message -like '*ended unexpectedly*'}
        if(-not $abandoned){throw 'Abandoned maintenance was silently accepted.'}
        $mutex=Enter-RowadMaintenanceMutex;Exit-RowadMaintenanceMutex $mutex
    } finally {if($child){if(-not $child.HasExited){$child.Kill();$child.WaitForExit()};$child.Dispose()};$observer.Dispose()}
}
# Terminate a native writer while the real helper is waiting. The host operation
# must record FAILED even though the native process already produced bytes.
$wrapper=Join-Path $root 'native-interruption-wrapper.ps1'
$nativeReady=Join-Path $root 'native-ready.txt'
$partial=Join-Path $root 'killed-native.partial'
[IO.File]::WriteAllText($wrapper,"`$ErrorActionPreference='Stop'`n. '$commonLiteral'`n`$run=Start-RowadScriptRun -Operation killed-native -Root '$rootLiteral' -DisposableTest`nInvoke-RowadExternal -Run `$run -Step writer -Executable '$pwsh' -Arguments @('-NoProfile','-File','$probe','wait','$nativeReady') -BinaryOutputPath '$partial' -ApprovedBinaryRoot '$rootLiteral'`nWrite-RowadRunState -Run `$run -State SUCCEEDED -Step forbidden-success`n")
Check 'terminated-native-writer-propagates-failure-to-host-operation' {
    $worker=$null;$native=$null
    try {
        $worker=Start-Process -FilePath $pwsh -ArgumentList @('-NoProfile','-NonInteractive','-File',$wrapper) -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $root 'native-interrupt.stdout.log') -RedirectStandardError (Join-Path $root 'native-interrupt.stderr.log')
        $deadline=[DateTime]::UtcNow.AddSeconds(20)
        while(-not(Test-Path -LiteralPath $nativeReady)){if($worker.HasExited -or [DateTime]::UtcNow -gt $deadline){throw 'Native writer did not become ready.'};Start-Sleep -Milliseconds 100}
        $nativeId=[int](Get-Content -LiteralPath $nativeReady -Raw)
        $owned=Get-CimInstance Win32_Process -Filter "ProcessId=$nativeId"
        if($owned.ParentProcessId -ne $worker.Id -or $owned.ExecutablePath -ne $pwsh -or -not $owned.CommandLine.Contains($probe)){throw 'Native writer ownership failed.'}
        $native=[Diagnostics.Process]::GetProcessById($nativeId)
        Start-Sleep -Milliseconds 300
        $native.Kill();$native.WaitForExit()
        if(-not $worker.WaitForExit(20000)){throw 'Host did not finish after native failure.'}
        if($worker.ExitCode -eq 0){throw 'Interrupted native writer was reported successful.'}
        $status=Get-Content -LiteralPath (Join-Path $root 'status/killed-native-last-run.json') -Raw|ConvertFrom-Json
        if($status.state -ne 'FAILED' -or $status.exitCode -eq 0 -or (Get-Item -LiteralPath $partial).Length -ne 65536){throw 'Partial native failure status/output differs.'}
    } finally {
        foreach($process in @($native,$worker)){if($process){if(-not $process.HasExited){$process.Kill();$process.WaitForExit()};$process.Dispose()}}
    }
}
Check 'interrupted-host-command-marker-blocks-replay' {
    $workerAst=[Management.Automation.Language.Parser]::ParseFile((Join-Path $repo 'deployment/scripts/Process-BackupCommand.ps1'),[ref]$tokens,[ref]$errors)
    $guard=@($workerAst.FindAll({param($n)$n -is [Management.Automation.Language.IfStatementAst] -and $n.Extent.Text.Contains('A prior command is still processing or was interrupted; manual review is required.')},$true))
    if($guard.Count -ne 1){throw 'Interrupted command guard is missing.'}
    $processing=Join-Path $root 'request.processing'
    [IO.File]::WriteAllText($processing,'fixture interrupted request')
    $block=[scriptblock]::Create($guard[0].Extent.Text)
    Reject { & $block }
    if(-not(Test-Path -LiteralPath $processing)){throw 'Interrupted request disappeared.'}
}
@{instruction=30;state='PASS';fixtureRoot=$root;runtime=@{powershell=$PSVersionTable.PSVersion.ToString();os=$PSVersionTable.OS;x64=[Environment]::Is64BitProcess};cases=@($cases.ToArray());binaryBytes=$expected.Length;binarySha256=$expectedHash;commonSha256=(Get-FileHash -LiteralPath $common).Hash.ToLowerInvariant();productionTouched=$false;installedMutexTouched=$false;interruptionSemantics='Native termination is FAILED; abrupt host termination retains RUNNING and partial output for operator review, without final success.'}|ConvertTo-Json -Depth 8|Set-Content -LiteralPath $ResultPath -Encoding utf8
Write-Output "PASS $($cases.Count) native/binary/interruption guards; retained fixture $root"
