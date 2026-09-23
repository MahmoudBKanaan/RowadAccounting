# Dot-source from an operator script. No profile, global policy or transcript changes.
Set-StrictMode -Version Latest
$script:RowadOwnedRuns = [Collections.Generic.Dictionary[string,string]]::new([StringComparer]::OrdinalIgnoreCase)

function Assert-RowadProtectedDirectory([string] $Path) {
    if (-not (Test-Path -LiteralPath $Path -PathType Container)) { throw 'Protected run/status directory is missing.' }
    if ((Get-Item -LiteralPath $Path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'A reparse point is not permitted in a protected run/status path.'
    }
    $allowed = @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
        'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators')
    $acl = Get-Acl -LiteralPath $Path
    foreach ($entry in $acl.Access) {
        if ($entry.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow -or
            $entry.IdentityReference.Value -notin $allowed) {
            throw 'Protected run/status directory has an unexpected ACL entry.'
        }
    }
}

function Assert-RowadProtectedFile([string] $Path) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf) -or
        (Get-Item -LiteralPath $Path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'Protected host file is missing or is a reparse point.'
    }
    Assert-RowadProtectedDirectory (Split-Path -Parent $Path)
    $allowed = @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
        'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators')
    foreach ($entry in (Get-Acl -LiteralPath $Path).Access) {
        if ($entry.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow -or
            $entry.IdentityReference.Value -notin $allowed) {
            throw 'Protected host file has an unexpected ACL entry.'
        }
    }
}

function New-RowadProtectedDirectory([string] $Path) {
    if (Test-Path -LiteralPath $Path) { Assert-RowadProtectedDirectory $Path; return }
    [void](New-Item -ItemType Directory -Path $Path -ErrorAction Stop)
    $acl = Get-Acl -LiteralPath $Path
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($entry in @($acl.Access)) { [void]$acl.RemoveAccessRuleAll($entry) }
    foreach ($name in @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
            'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators') | Select-Object -Unique) {
        $rule = [Security.AccessControl.FileSystemAccessRule]::new($name, 'FullControl',
            'ContainerInherit,ObjectInherit', 'None', 'Allow')
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $Path -AclObject $acl
    Assert-RowadProtectedDirectory $Path
}

function Enter-RowadMaintenanceMutex([switch] $AllowAbandonedForRecovery) {
    $mutex = [Threading.Mutex]::new($false, 'Global\RowadBackupRestore')
    try {
        try { $acquired = $mutex.WaitOne(0) }
        catch [Threading.AbandonedMutexException] {
            # WaitOne takes ownership even when it reports an abandoned mutex.
            if ($AllowAbandonedForRecovery) { return $mutex }
            $mutex.ReleaseMutex()
            throw 'A prior backup/restore/prune process ended unexpectedly; inspect host status and the application lease before retrying.'
        }
        if (-not $acquired) { throw 'Another backup, restore or prune operation owns the host mutex.' }
        return $mutex
    } catch {
        $mutex.Dispose()
        throw
    }
}

function Exit-RowadMaintenanceMutex([Threading.Mutex] $Mutex) {
    if ($null -ne $Mutex) {
        $Mutex.ReleaseMutex()
        $Mutex.Dispose()
    }
}

function Write-RowadAtomicJson([string] $Path, [object] $Value) {
    $parent = Split-Path -Parent $Path
    Assert-RowadProtectedDirectory $parent
    $temporary = Join-Path $parent ([IO.Path]::GetFileName($Path) + '.' + [guid]::NewGuid().ToString('N') + '.tmp')
    $bytes = [Text.UTF8Encoding]::new($false).GetBytes(($Value | ConvertTo-Json -Compress -Depth 6) + "`n")
    try {
        $stream = [IO.FileStream]::new($temporary, [IO.FileMode]::CreateNew,
            [IO.FileAccess]::Write, [IO.FileShare]::None)
        try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) }
        finally { $stream.Dispose() }
        [IO.File]::Move($temporary, $Path, $true)
    } finally {
        [Array]::Clear($bytes, 0, $bytes.Length)
        if (Test-Path -LiteralPath $temporary -PathType Leaf) {
            Remove-Item -LiteralPath $temporary -Force
        }
    }
}

function Add-RowadRunEvent([object] $Run, [object] $Value) {
    Assert-RowadProtectedDirectory $Run.RunDirectory
    $path = Join-Path $Run.RunDirectory 'events.jsonl'
    $bytes = [Text.UTF8Encoding]::new($false).GetBytes(($Value | ConvertTo-Json -Compress -Depth 6) + "`n")
    try {
        $stream = [IO.FileStream]::new($path, [IO.FileMode]::Append,
            [IO.FileAccess]::Write, [IO.FileShare]::None)
        try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) }
        finally { $stream.Dispose() }
    } finally { [Array]::Clear($bytes, 0, $bytes.Length) }
}

function Start-RowadScriptRun {
    param(
        [Parameter(Mandatory)] [ValidatePattern('^[a-z][a-z0-9-]{1,31}$')] [string] $Operation,
        [string] $Root = 'C:\RowadData',
        [switch] $DisposableTest
    )
    if ($PSVersionTable.PSVersion.Major -lt 7 -or -not [Environment]::Is64BitProcess -or
        -not [Runtime.InteropServices.RuntimeInformation]::IsOSPlatform(
            [Runtime.InteropServices.OSPlatform]::Windows)) {
        throw 'Operator scripts require Windows x64 and PowerShell 7; execution policy is not changed.'
    }
    $full = [IO.Path]::GetFullPath($Root).TrimEnd('\')
    $cursor = $full
    while ($cursor -and (Test-Path -LiteralPath $cursor)) {
        if ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw 'A reparse point is not permitted in a run/status path.'
        }
        $parent = Split-Path -Parent $cursor
        if (-not $parent -or $parent -eq $cursor) { break }
        $cursor = $parent
    }
    if ($DisposableTest) {
        $legacy = $full.StartsWith('C:\RowadBuildCache\disposable\19-04-script-test\',
            [StringComparison]::OrdinalIgnoreCase) -or
            $full.Equals('C:\RowadBuildCache\disposable\19-04-script-test',
            [StringComparison]::OrdinalIgnoreCase)
        $preflight = $full -match '^C:\\RowadBuildCache\\disposable\\20-02-preflight-probe\\[a-f0-9]{32}$'
        if (-not ($legacy -or $preflight)) {
            throw 'Disposable script status must stay in an exact marked test tree.'
        }
        $markerName = if ($preflight) { 'ROWAD_DISPOSABLE_PREFLIGHT_TEST.marker' } else { 'ROWAD_DISPOSABLE_SCRIPT_TEST.marker' }
        $markerValue = if ($preflight) { 'ROWAD_DISPOSABLE_PREFLIGHT_TEST_V1' } else { 'ROWAD_DISPOSABLE_SCRIPT_TEST_V1' }
        $marker = Join-Path $full $markerName
        if (-not (Test-Path -LiteralPath $marker -PathType Leaf) -or
            (Get-Content -LiteralPath $marker -Raw).Trim() -ne $markerValue) {
            throw 'The disposable script test marker is required.'
        }
    } elseif (-not $full.Equals('C:\RowadData', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Operator run/status data must remain under C:\RowadData.'
    }
    Assert-RowadProtectedDirectory $full
    $runs = Join-Path $full 'runs'
    $status = Join-Path $full 'status'
    New-RowadProtectedDirectory $runs
    New-RowadProtectedDirectory $status
    $id = [guid]::NewGuid().ToString('N')
    $runDirectory = Join-Path $runs "$Operation-$id"
    New-RowadProtectedDirectory $runDirectory
    $run = [pscustomobject]@{
        Operation = $Operation
        RunId = $id
        RunDirectory = $runDirectory
        StatusPath = (Join-Path $status "$Operation-last-run.json")
        StartedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        Failed = $false
        Completed = $false
    }
    Write-RowadRunState -Run $run -State RUNNING -Step 'begin'
    $script:RowadOwnedRuns.Add($id, $runDirectory)
    return $run
}

function Write-RowadRunState {
    param(
        [Parameter(Mandatory)] [object] $Run,
        [Parameter(Mandatory)] [ValidateSet('RUNNING','FAILED','SUCCEEDED','PREFLIGHT_SUCCEEDED','VERIFIED','PROBE_SUCCEEDED','DUMP_SUCCEEDED','RECOVERY_SET_VERIFIED')]
        [string] $State,
        [Parameter(Mandatory)] [ValidatePattern('^[A-Za-z0-9_.-]{1,64}$')] [string] $Step,
        [int] $ExitCode = 0
    )
    if ($Run.Completed) { throw 'Run status is already final.' }
    if ($State -eq 'FAILED') { $Run.Failed = $true }
    if ($Run.Failed -and $State -ne 'FAILED') {
        throw 'A failed command cannot be marked successful.'
    }
    $record = [ordered]@{
        schemaVersion = 1
        operation = $Run.Operation
        runId = $Run.RunId
        state = $State
        step = $Step
        exitCode = $ExitCode
        startedAtUtc = $Run.StartedAtUtc
        updatedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    }
    Write-RowadAtomicJson -Path (Join-Path $Run.RunDirectory 'status.json') -Value $record
    Write-RowadAtomicJson -Path $Run.StatusPath -Value $record
    Add-RowadRunEvent -Run $Run -Value $record
    if ($State -notin @('RUNNING','FAILED')) { $Run.Completed = $true }
}

function Assert-RowadLastExit {
    param([Parameter(Mandatory)] [object] $Run,
        [Parameter(Mandatory)] [ValidatePattern('^[A-Za-z0-9_.-]{1,64}$')] [string] $Step,
        [Parameter(Mandatory)] [int] $ExitCode)
    if ($ExitCode -ne 0) {
        Write-RowadRunState -Run $Run -State FAILED -Step $Step -ExitCode $ExitCode
        throw "External step $Step failed (exit $ExitCode). See protected run status."
    }
    Write-RowadRunState -Run $Run -State RUNNING -Step $Step
}

function Invoke-RowadExternal {
    param([Parameter(Mandatory)] [object] $Run,
        [Parameter(Mandatory)] [ValidatePattern('^[A-Za-z0-9_.-]{1,64}$')] [string] $Step,
        [Parameter(Mandatory)] [string] $Executable,
        [string[]] $Arguments = @(),
        [string] $BinaryOutputPath,
        [string] $ApprovedBinaryRoot)
    if ($Run.Failed -or $Run.Completed) { throw 'Cannot execute a step in a failed or completed run.' }
    $output = [IO.Stream]::Null
    $process = $null
    try {
        if (-not (Test-Path -LiteralPath $Executable -PathType Leaf)) { throw "External step $Step has no executable." }
        if ($BinaryOutputPath) {
            if (-not $ApprovedBinaryRoot) { throw 'A binary output root must be named explicitly.' }
            $root = [IO.Path]::GetFullPath($ApprovedBinaryRoot).TrimEnd('\')
            Assert-RowadProtectedDirectory $root
            $target = [IO.Path]::GetFullPath($BinaryOutputPath)
            if (-not $target.EndsWith('.partial', [StringComparison]::OrdinalIgnoreCase) -or
                -not $target.StartsWith($root + '\', [StringComparison]::OrdinalIgnoreCase) -or
                -not [IO.Path]::GetDirectoryName($target).Equals($root, [StringComparison]::OrdinalIgnoreCase)) {
                throw 'Binary output must be a direct child of the approved staging root.'
            }
            $output = [IO.FileStream]::new($target, [IO.FileMode]::CreateNew,
                [IO.FileAccess]::Write, [IO.FileShare]::None)
        }
        $start = [Diagnostics.ProcessStartInfo]::new($Executable)
        $start.UseShellExecute = $false
        $start.CreateNoWindow = $true
        $start.RedirectStandardOutput = $true
        $start.RedirectStandardError = $true
        foreach ($argument in $Arguments) { [void]$start.ArgumentList.Add($argument) }
        $process = [Diagnostics.Process]::new()
        $process.StartInfo = $start
        Write-RowadRunState -Run $Run -State RUNNING -Step $Step
        if (-not $process.Start()) { throw "External step $Step did not start." }
        $stdout = $process.StandardOutput.BaseStream.CopyToAsync($output)
        $stderr = $process.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
        $process.WaitForExit()
        [void]$stdout.GetAwaiter().GetResult()
        [void]$stderr.GetAwaiter().GetResult()
        if ($output -ne [IO.Stream]::Null) { $output.Flush($true) }
        Assert-RowadLastExit -Run $Run -Step $Step -ExitCode $process.ExitCode
    } catch {
        if (-not $Run.Failed) { Write-RowadRunState -Run $Run -State FAILED -Step $Step -ExitCode 1 }
        throw
    } finally {
        if ($process) { $process.Dispose() }
        if ($output -ne [IO.Stream]::Null) { $output.Dispose() }
    }
}

function Remove-RowadOwnedRunDirectory {
    param([Parameter(Mandatory)] [object] $Run)
    if (-not $script:RowadOwnedRuns.ContainsKey([string]$Run.RunId) -or
        -not $script:RowadOwnedRuns[[string]$Run.RunId].Equals(
            [string]$Run.RunDirectory, [StringComparison]::OrdinalIgnoreCase) -or
        -not ($Run.Completed -or $Run.Failed)) {
        throw 'Only a final run created by this script process may be cleaned.'
    }
    $runs = Split-Path -Parent $Run.RunDirectory
    Assert-RowadProtectedDirectory $runs
    if ([IO.Path]::GetFileName($Run.RunDirectory) -ne "$($Run.Operation)-$($Run.RunId)" -or
        -not [IO.Path]::GetDirectoryName($Run.RunDirectory).Equals($runs, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Cleanup target is not the exact script-owned run directory.'
    }
    Assert-RowadProtectedDirectory $Run.RunDirectory
    if (@(Get-ChildItem -LiteralPath $Run.RunDirectory -Force -Recurse -ErrorAction Stop |
            Where-Object { $_.Attributes -band [IO.FileAttributes]::ReparsePoint }).Count -gt 0) {
        throw 'Refusing cleanup of a run containing a reparse point.'
    }
    Remove-Item -LiteralPath $Run.RunDirectory -Recurse -Force
    [void]$script:RowadOwnedRuns.Remove([string]$Run.RunId)
}
