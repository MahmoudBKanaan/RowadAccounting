# Shared recovery diagnostics contain fixed classifications, never native output,
# exception messages, credentials, SQL or unvalidated operator input.
function Start-RowadRecoveryRun {
    param([Parameter(Mandatory)][string] $Operation,
        [string] $Root = 'C:\RowadData', [switch] $DisposableTest)
    $run = Start-RowadScriptRun -Operation $Operation -Root $Root -DisposableTest:$DisposableTest
    Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'recovery-owner.json') -Value @{
        schemaVersion = 1; processId = $PID
        processStartedAtUtc = (Get-Process -Id $PID).StartTime.ToUniversalTime().ToString('o')
        reviewPolicy = 'Never release barriers, delete leases or restart writers during interruption review.'
    }
    return $run
}

function Write-RowadRecoveryFailure {
    param([Parameter(Mandatory)] $Run, [Parameter(Mandatory)] $ErrorRecord,
        [Parameter(Mandatory)][ValidatePattern('^[a-z0-9-]{1,80}$')][string] $Step,
        [switch] $Interrupted)
    $nativeExit = $null; $reason = 'UNCLASSIFIED'
    if ($ErrorRecord.Exception.Data.Contains('RowadNativeExitCode')) {
        $nativeExit = [int]$ErrorRecord.Exception.Data['RowadNativeExitCode']
    }
    if ($ErrorRecord.Exception.Data.Contains('RowadFailureReason') -and
        $ErrorRecord.Exception.Data['RowadFailureReason'] -in @('ARCHIVE_INVALID','PERMISSION_DENIED','CONNECTION_FAILED','DISK_FULL','TIME_LIMIT')) {
        $reason = $ErrorRecord.Exception.Data['RowadFailureReason']
    }
    $code = if ($Interrupted) { 'RECOVERY_INTERRUPTED' }
        elseif ($null -ne $nativeExit) { 'RECOVERY_NATIVE_FAILED' }
        elseif ($Step -eq 'preflight') { 'RECOVERY_PREFLIGHT_REFUSED' }
        else { 'RECOVERY_VALIDATION_FAILED' }
    Write-RowadAtomicJson -Path (Join-Path $Run.RunDirectory 'recovery-failure.json') -Value @{
        schemaVersion = 1; operation = $Run.Operation; runId = $Run.RunId
        code = $code; step = $Step; nativeExitCode = $nativeExit; reason = $reason
        recordedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        action = 'Review this run and surviving state. Verify native workers and database barriers before retry. Do not restart writers or remove restore-active automatically.'
        automaticCleanupPerformed = $false
    }
    if (-not $Run.Failed -and -not $Run.Completed) {
        Write-RowadRunState -Run $Run -State FAILED -Step $Step -ExitCode 1
    }
}

function Invoke-RowadArchiveRestore {
    param([Parameter(Mandatory)][string] $Archive,
        [Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{12,64}$')][string] $ContainerId,
        [ValidateRange(1,7200)][int] $TimeoutSeconds = 1800)
    # The approved host reader streams bytes to PostgreSQL's own unprivileged
    # account. Restic's archived UID/mode need not match a container reader UID.
    Assert-RowadProtectedFile $Archive
    if (-not ('RowadRecoveryBoundedRead' -as [type])) {
        Add-Type -TypeDefinition @'
using System.IO;
using System.Threading.Tasks;
public static class RowadRecoveryBoundedRead {
    public static async Task<byte[]> Read(Stream input) {
        using var kept = new MemoryStream();
        byte[] buffer = new byte[4096]; int count;
        while ((count = await input.ReadAsync(buffer, 0, buffer.Length)) > 0) {
            int remaining = 65536 - (int)kept.Length;
            if (remaining > 0) kept.Write(buffer, 0, System.Math.Min(count, remaining));
        }
        return kept.ToArray();
    }
}
'@
    }
    $start = [Diagnostics.ProcessStartInfo]::new('docker')
    $start.UseShellExecute = $false; $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
    foreach ($arg in @('exec','-i','-u','postgres',$ContainerId,'timeout',
            '--signal=TERM','--kill-after=5s',"${TimeoutSeconds}s",'pg_restore',
            '--exit-on-error','--no-owner','--role=rowad_migrator','--dbname=rowad')) {
        $start.ArgumentList.Add($arg)
    }
    $process = [Diagnostics.Process]::new(); $process.StartInfo = $start
    $source = $null; $started = $false
    try {
        $source = [IO.File]::Open($Archive, 'Open', 'Read', 'Read')
        if (-not $process.Start()) { throw 'Could not start the archive reader.' }
        $started = $true
        $stdout = $process.StandardOutput.BaseStream.CopyToAsync([IO.Stream]::Null)
        $stderr = [RowadRecoveryBoundedRead]::Read($process.StandardError.BaseStream)
        $copy = $source.CopyToAsync($process.StandardInput.BaseStream)
        $clock = [Diagnostics.Stopwatch]::StartNew(); $closed = $false; $copyFailure = $null
        while (-not $process.HasExited) {
            if ($copy.IsCompleted -and -not $closed) {
                try { [void]$copy.GetAwaiter().GetResult() } catch { $copyFailure = $_ }
                $process.StandardInput.Close(); $closed = $true
            }
            if ($clock.Elapsed.TotalSeconds -ge ($TimeoutSeconds + 10)) {
                $failure = [TimeoutException]::new('Archive restore exceeded its time limit; the isolated target remains closed.')
                $failure.Data['RowadNativeExitCode'] = 124
                $failure.Data['RowadFailureReason'] = 'TIME_LIMIT'
                throw $failure
            }
            [void]$process.WaitForExit(50)
        }
        [void]$process.WaitForExit(5000)
        if ($process.ExitCode -ne 0) {
            $failure = [InvalidOperationException]::new('PostgreSQL archive restore failed; inspect the protected recovery failure record.')
            $failure.Data['RowadNativeExitCode'] = $process.ExitCode
            $detail = [Text.Encoding]::UTF8.GetString($stderr.GetAwaiter().GetResult())
            $failure.Data['RowadFailureReason'] = if ($process.ExitCode -eq 124) { 'TIME_LIMIT' }
                elseif ($detail -match '(?i)permission denied') { 'PERMISSION_DENIED' }
                elseif ($detail -match '(?i)valid archive|unsupported version|input file is too short|could not read from input file') { 'ARCHIVE_INVALID' }
                elseif ($detail -match '(?i)no space left') { 'DISK_FULL' }
                elseif ($detail -match '(?i)connection.*failed|could not connect|connection refused') { 'CONNECTION_FAILED' }
                else { 'UNCLASSIFIED' }
            $detail = $null
            throw $failure
        }
        if ($copyFailure) { throw $copyFailure }
        [void]$copy.GetAwaiter().GetResult()
        [void]$stdout.GetAwaiter().GetResult(); [void]$stderr.GetAwaiter().GetResult()
    } finally {
        if ($started -and -not $process.HasExited) {
            $process.Kill($true); [void]$process.WaitForExit(5000)
        }
        if ($source) { $source.Dispose() }
        $process.Dispose()
    }
}

function Invoke-RowadRecoveryContainment {
    param([Parameter(Mandatory)][scriptblock] $StopWriter,
        [Parameter(Mandatory)][scriptblock] $BlockDatabase,
        [Parameter(Mandatory)] $Run)
    $stopped = $false; $blocked = $false
    try { & $StopWriter | Out-Null; $stopped = $true } catch { }
    # Failure to stop a container must never skip the independent SQL barrier.
    try { & $BlockDatabase | Out-Null; $blocked = $true } catch { }
    Write-RowadAtomicJson -Path (Join-Path $Run.RunDirectory 'recovery-containment.json') -Value @{
        schemaVersion = 1; writerStopConfirmed = $stopped; databaseBlockConfirmed = $blocked
        accessGateMustRemainClosed = $true
        operatorReviewRequired = (-not $stopped -or -not $blocked)
        recordedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    }
    if (-not $stopped -or -not $blocked) {
        Write-Warning 'Recovery containment requires operator review; the independent access gate remains closed.'
    }
}

function Assert-RowadRecoveryOwnerEnded {
    param([Parameter(Mandatory)] $Owner)
    if ($Owner.schemaVersion -ne 1 -or [int]$Owner.processId -lt 1 -or
        -not $Owner.processStartedAtUtc) { throw 'Recovery owner record is invalid.' }
    $process = Get-Process -Id ([int]$Owner.processId) -ErrorAction SilentlyContinue
    $startedAt = [DateTimeOffset]$Owner.processStartedAtUtc
    if ($process -and $process.StartTime.ToUniversalTime().Ticks -eq $startedAt.UtcTicks) {
        throw 'The recorded recovery owner is still running.'
    }
}
