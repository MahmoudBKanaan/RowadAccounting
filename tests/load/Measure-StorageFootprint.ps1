# Read-only footprint collection; never starts Docker/WSL/Rowad or deletes data.
# Output is evidence, not a forecast or capacity certificate.
[CmdletBinding()]
param([Parameter(Mandatory)][string]$ResultDirectory)
$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath($ResultDirectory)
if (Test-Path -LiteralPath $root) { throw 'Use a new evidence directory.' }
$ancestor = [IO.Path]::GetDirectoryName($root)
while ($ancestor) {
    if ((Test-Path -LiteralPath $ancestor) -and
        ((Get-Item -LiteralPath $ancestor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'Evidence ancestors must not be reparse points.'
    }
    $ancestor = [IO.Path]::GetDirectoryName($ancestor)
}
[void][IO.Directory]::CreateDirectory($root)
$errorsFound = [Collections.Generic.List[object]]::new()
function Measure-Tree([string]$Path) {
    $result = [ordered]@{path=$Path; exists=(Test-Path -LiteralPath $Path); state='MEASURED';
        files=0L; logicalBytes=0L; skippedReparsePoints=0; errors=0}
    if (-not $result.exists) { $result.state='ABSENT_NOT_ZERO_BUSINESS_DEMAND'; return $result }
    $queue = [Collections.Generic.Queue[string]]::new(); $queue.Enqueue($Path)
    while ($queue.Count) {
        $current = $queue.Dequeue()
        try {
            $node = Get-Item -LiteralPath $current -Force
            if ($node.Attributes -band [IO.FileAttributes]::ReparsePoint) {
                $result.skippedReparsePoints++; continue
            }
            if (-not $node.PSIsContainer) {
                $result.files++; $result.logicalBytes += $node.Length; continue
            }
            foreach ($child in Get-ChildItem -LiteralPath $current -Force -ErrorAction Stop) {
                $queue.Enqueue($child.FullName)
            }
        } catch { $result.errors++; $errorsFound.Add(@{probe='directory-size'; root=$Path; errorType=$_.Exception.GetType().Name}) }
    }
    if ($result.errors -or $result.skippedReparsePoints) { $result.state='PARTIAL_LOWER_BOUND' }
    return $result
}
function Native([string]$Name,[string]$Exe,[string[]]$Arguments) {
    $start = [Diagnostics.ProcessStartInfo]::new($Exe)
    $start.UseShellExecute=$false; $start.CreateNoWindow=$true
    $start.RedirectStandardOutput=$true; $start.RedirectStandardError=$true
    foreach ($arg in $Arguments) { $start.ArgumentList.Add($arg) }
    $p = [Diagnostics.Process]::new(); $p.StartInfo=$start
    try {
        [void]$p.Start(); $out=$p.StandardOutput.ReadToEndAsync(); $err=$p.StandardError.ReadToEndAsync()
        if (-not $p.WaitForExit(30000)) { $p.Kill($true); throw 'Read-only probe timed out.' }
        $stdout=$out.GetAwaiter().GetResult(); $stderr=$err.GetAwaiter().GetResult()
        [IO.File]::WriteAllText((Join-Path $root ($Name+'.txt')), $stdout)
        return @{name=$Name; exitCode=$p.ExitCode; stdoutFile=($Name+'.txt'); stderr=$stderr.Trim();
            state=$(if($p.ExitCode -eq 0){'MEASURED'}else{'UNVERIFIED'})}
    } catch { return @{name=$Name;state='UNVERIFIED';error=$_.Exception.Message} }
    finally { $p.Dispose() }
}
Add-Type @'
using System;
using System.Runtime.InteropServices;
public static class Storage164Allocation {
 [DllImport("kernel32.dll", CharSet=CharSet.Unicode, SetLastError=true)]
 public static extern uint GetCompressedFileSizeW(string file, out uint high);
}
'@
$record = [ordered]@{instruction=164;state='FOOTPRINT_ONLY_NOT_CAPACITY_QUALIFIED';
    startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');host=$env:COMPUTERNAME;
    appStarted=$false; limitsChanged=$false; deletedFiles=$false; directories=@();vhdx=@();probes=@();
    representativeDatasetAvailable=$false; projectionBytes=$null}
$record.volumes=@(Get-Volume | Where-Object { $_.DriveLetter -and [string]$_.DriveType -eq 'Fixed' } |
    Select-Object DriveLetter,UniqueId,FileSystem,Size,SizeRemaining)
foreach ($path in @('C:\RowadData\uploads\final','C:\RowadData\uploads\staging',
    'C:\RowadData\uploads\multipart-temp','C:\RowadData\reports-temp',
    'C:\RowadData\backup-staging','C:\RowadData\logs','C:\RowadData\runs',
    'C:\RowadData\status','C:\RowadApp',
    'C:\Users\Neo\Desktop\نسخ_رواد_الاحتياطية')) { $record.directories += Measure-Tree $path }
foreach ($file in Get-ChildItem -LiteralPath (Join-Path $env:LOCALAPPDATA 'Docker\wsl') -Filter '*.vhdx' -File -Recurse -ErrorAction Stop) {
    [uint32]$high=0; $low=[Storage164Allocation]::GetCompressedFileSizeW($file.FullName,[ref]$high)
    $errorCode=[Runtime.InteropServices.Marshal]::GetLastWin32Error()
    $allocated=$null
    if ($low -ne [uint32]::MaxValue -or $errorCode -eq 0) { $allocated=[uint64]$high*4294967296+[uint64]$low }
    $record.vhdx+=@{path=$file.FullName;fileLengthBytes=$file.Length;allocatedHostBytes=$allocated;
        allocationWin32Error=$(if($null -eq $allocated){$errorCode}else{0});lastWriteUtc=$file.LastWriteTimeUtc.ToString('o')}
}
$record.probes += Native 'docker-context' 'docker.exe' @('context','show')
$record.probes += Native 'docker-info' 'docker.exe' @('info','--format','{{json .DriverStatus}}')
$record.probes += Native 'docker-storage' 'docker.exe' @('system','df','-v')
$record.probes += Native 'docker-containers' 'docker.exe' @('ps','-a','--format','{{json .}}')
$record.probes += Native 'docker-production-volume' 'docker.exe' @('volume','ls','--filter','name=^rowad_pgdata$','--format','{{.Name}}')
$record.probes += Native 'wsl-running' 'wsl.exe' @('--list','--running','--quiet')
$running=Get-Content -LiteralPath (Join-Path $root 'wsl-running.txt') -Raw -ErrorAction SilentlyContinue
if (($running -replace "`0",'') -match '(?m)^docker-desktop\s*$') {
    $record.probes += Native 'wsl-filesystems' 'wsl.exe' @('-d','docker-desktop','--exec','df','-kP')
} else { $record.probes += @{name='wsl-filesystems';state='NOT_QUERIED_NO_RUNNING_DISTRO'} }
$record.diagnostics=@($errorsFound.ToArray())
$record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
$record | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath (Join-Path $root 'footprint.json') -Encoding utf8
Copy-Item -LiteralPath $PSCommandPath -Destination (Join-Path $root 'collector-source.ps1')
Get-ChildItem -LiteralPath $root -File | ForEach-Object {
    @{file=$_.Name;bytes=$_.Length;sha256=(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()}
} | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $root 'evidence-sha256.json') -Encoding utf8
Write-Output $root
