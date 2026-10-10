[CmdletBinding()]
param(
    [ValidateRange(10, 86400)] [int] $Seconds = 60,
    [ValidateRange(1, 60)] [int] $IntervalSeconds = 2,
    [ValidateRange(2, 300)] [int] $ProcessIntervalSeconds = 10,
    [ValidateRange(5, 300)] [int] $DockerIntervalSeconds = 15,
    [ValidateSet('INSTRUMENTATION_SMOKE','CURRENT_BASELINE','WINDOWS_DESIGN','IDLE_ROWAD','ORDINARY','PDF_REPORT_FILES','BACKUP','COMBINED')]
    [string] $Phase = 'CURRENT_BASELINE',
    [switch] $CaptureGpu,
    [string] $ScenarioNote = ''
)

$ErrorActionPreference = 'Stop'
if (-not $IsWindows -or $PSVersionTable.PSVersion.Major -lt 7) { throw 'Windows PowerShell 7 is required.' }
$runId = [guid]::NewGuid().ToString('N')
$base = 'C:\RowadBuildCache\disposable\host-impact-163'
$root = Join-Path $base $runId
foreach ($path in @('C:\RowadBuildCache','C:\RowadBuildCache\disposable',$base)) {
    if ((Test-Path -LiteralPath $path) -and ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'Refusing a linked measurement output path.'
    }
}
if (Test-Path -LiteralPath $root) { throw 'Measurement output already exists.' }
[void](New-Item -ItemType Directory -Path $root)
[IO.File]::WriteAllText((Join-Path $root 'ROWAD_HOST_IMPACT.marker'), $runId)
Copy-Item -LiteralPath $PSCommandPath -Destination (Join-Path $root 'sampler-source.ps1')
$hostRows = [Collections.Generic.List[object]]::new()
$groupRows = [Collections.Generic.List[object]]::new()
$containerRows = [Collections.Generic.List[object]]::new()
$diagnostics = [Collections.Generic.List[object]]::new()
$writers = @{}
foreach ($name in @('host','processes','groups','containers','container-processes','wsl','gpu')) {
    $writers[$name] = [IO.StreamWriter]::new((Join-Path $root ($name+'.jsonl')), $false, [Text.UTF8Encoding]::new($false))
    $writers[$name].AutoFlush = $true
}
function Write-Row([string] $Name, $Value) { $writers[$Name].WriteLine(($Value | ConvertTo-Json -Depth 12 -Compress)) }
function Diagnostic([string] $Kind, [string] $Message) {
    $diagnostics.Add(@{atUtc=[DateTimeOffset]::UtcNow.ToString('o');kind=$Kind;message=$Message})
}
function Native([string] $Exe, [string[]] $Arguments, [int] $TimeoutMs = 10000) {
    $start = [Diagnostics.ProcessStartInfo]::new($Exe)
    $start.UseShellExecute=$false; $start.CreateNoWindow=$true
    $start.RedirectStandardOutput=$true; $start.RedirectStandardError=$true
    foreach ($argument in $Arguments) { $start.ArgumentList.Add($argument) }
    $process = [Diagnostics.Process]::Start($start)
    try {
        $stdout=$process.StandardOutput.ReadToEndAsync(); $stderr=$process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit($TimeoutMs)) {
            $process.Kill($true); [void]$process.WaitForExit(2000)
            return @{exitCode=-1;output='';error='Read-only CLI probe timed out';timedOut=$true}
        }
        return @{exitCode=$process.ExitCode;output=$stdout.GetAwaiter().GetResult();error=$stderr.GetAwaiter().GetResult();timedOut=$false}
    } finally { $process.Dispose() }
}
function Group-Process($Process, $All) {
    $name=[string]$Process.Name; $command=[string]$Process.CommandLine
    if ($Process.ProcessId -eq $PID -or $Process.ParentProcessId -eq $PID) { return 'measurement_observer' }
    if ($name -match '^(Illustrator|Photoshop)\.exe$') { return 'designer_'+[IO.Path]::GetFileNameWithoutExtension($name).ToLowerInvariant() }
    if ($name -match 'Adobe|Creative Cloud|CoreSync|CCXProcess|CCLibrary') { return 'adobe_auxiliary' }
    if ($name -match '^vmmem(WSL)?(\.exe)?$') { return 'wsl_vm' }
    if ($name -match 'docker') { return 'docker_windows_infrastructure' }
    if ($name -match '^wsl') { return 'wsl_windows_infrastructure' }
    if ($name -match '^javaw?\.exe$') {
        if ($command -match 'rowad.*renderer|LocalPdfRenderProcess') { return 'rowad_renderer_jvm' }
        if ($command -match 'rowad-backend|com\.rowad\.RowadApplication') { return 'rowad_app_jvm' }
        return 'other_jvm'
    }
    if ($name -match 'headless_shell|chrome-headless-shell|chrome\.exe') {
        $ancestor=$Process
        for ($depth=0; $depth -lt 8; $depth++) {
            if ([string]$ancestor.CommandLine -match 'rowad.*renderer|LocalPdfRenderProcess') { return 'rowad_renderer_browser' }
            $parent=[int]$ancestor.ParentProcessId
            if (-not $All.ContainsKey($parent)) { break }
            $ancestor=$All[$parent]
        }
        if ($command -match 'headless|ms-playwright') { return 'other_headless_browser' }
        return 'interactive_browser'
    }
    if ($name -match '^msedge\.exe$') { return 'interactive_browser' }
    if ($name -match '^msedgewebview2\.exe$') { return 'webview_other_apps' }
    if ($name -match '^(postgres|pg_ctl)\.exe$') { return 'postgres_windows_unattributed' }
    if ($name -match '^(pg_dump|pg_restore|pg_basebackup|restic|tar)\.exe$') { return 'backup_or_archive_cli' }
    return 'other_host_processes'
}
function Percentile($Values, [double] $P) {
    $sorted=@($Values | Where-Object { $null -ne $_ } | Sort-Object)
    if (-not $sorted.Count) { return $null }
    return [double]$sorted[[math]::Max(0,[math]::Ceiling($P*$sorted.Count)-1)]
}
function Metric($Values) {
    $values=@($Values | Where-Object { $null -ne $_ })
    if (-not $values.Count) { return @{samples=0;min=$null;p50=$null;p95=$null;max=$null;mean=$null} }
    $m=$values|Measure-Object -Minimum -Maximum -Average
    return @{samples=$values.Count;min=[double]$m.Minimum;p50=(Percentile $values 0.5);p95=(Percentile $values 0.95);max=[double]$m.Maximum;mean=[double]$m.Average}
}
function Size-Bytes([string] $Text) {
    if ($Text -notmatch '^\s*([0-9.]+)\s*(B|kB|KB|MB|GB|TB|KiB|MiB|GiB|TiB)\s*$') { return $null }
    $value=[double]::Parse($Matches[1],[Globalization.CultureInfo]::InvariantCulture)
    $units=@{B=1;kB=1000;MB=1000000;GB=1000000000;TB=1000000000000;KiB=1024;MiB=1048576;GiB=1073741824;TiB=1099511627776}
    return [long]($value*$units[$Matches[2]])
}
$machine=Get-CimInstance Win32_ComputerSystem
$os=Get-CimInstance Win32_OperatingSystem
$metadata=[ordered]@{
    instruction=163;runId=$runId;phase=$Phase;scenarioNote=$ScenarioNote;state='RUNNING'
    root=$root;startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');observerPid=$PID
    requestedSeconds=$Seconds;requestedIntervalSeconds=$IntervalSeconds;requestedProcessIntervalSeconds=$ProcessIntervalSeconds;requestedDockerIntervalSeconds=$DockerIntervalSeconds
    samplerSourceSha256=(Get-FileHash -LiteralPath (Join-Path $root 'sampler-source.ps1') -Algorithm SHA256).Hash.ToLowerInvariant()
    gpuCaptureRequested=[bool]$CaptureGpu
    host=@{name=$machine.Name;manufacturer=$machine.Manufacturer;model=$machine.Model;logicalProcessors=$machine.NumberOfLogicalProcessors;physicalMemoryBytes=[long]$machine.TotalPhysicalMemory;os=$os.Caption;osVersion=$os.Version}
    countersAreWholeHost=$true;qualifiesCapacity=$false;appStartedBySampler=$false;changesApplied=@()
}
$docker=Get-Command docker.exe -ErrorAction SilentlyContinue
$wsl=Get-Command wsl.exe -ErrorAction SilentlyContinue
if ($docker) {
    $info=Native $docker.Source @('info','--format','{{json .}}')
    if ($info.exitCode -eq 0) {
        $i=$info.output|ConvertFrom-Json
        $metadata.docker=@{available=$true;engine=$i.ServerVersion;cpus=$i.NCPU;memoryBytes=$i.MemTotal;runningContainers=$i.ContainersRunning;os=$i.OSType}
    } else { $metadata.docker=@{available=$false}; Diagnostic 'docker-info' $info.error }
} else { $metadata.docker=@{available=$false}; Diagnostic 'docker-info' 'Docker CLI unavailable' }
$metadata | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath (Join-Path $root 'run.json') -Encoding utf8
$previous=@{}; $clock=[Diagnostics.Stopwatch]::StartNew(); $lastDocker=-1e9; $lastProcess=-1e9; $lastGpu=-1e9; $gpuSamples=0; $sample=0
$observer=[Diagnostics.Process]::GetCurrentProcess(); $observerCpu=$observer.TotalProcessorTime.TotalSeconds; $observerAt=0.0
$counterPaths=@('\Processor(_Total)\% Processor Time','\Memory\Available Bytes','\Memory\Committed Bytes','\Memory\Commit Limit','\Memory\Pages Input/sec','\System\Processor Queue Length','\PhysicalDisk(_Total)\Avg. Disk sec/Read','\PhysicalDisk(_Total)\Avg. Disk sec/Write','\PhysicalDisk(_Total)\Disk Bytes/sec','\PhysicalDisk(_Total)\Current Disk Queue Length')
try {
    while ($clock.Elapsed.TotalSeconds -lt $Seconds) {
        $sampleStart=$clock.Elapsed.TotalSeconds; $at=[DateTimeOffset]::UtcNow.ToString('o'); $sample++
        $counters=@{}
        $counterResult=$null
        try {
            $counterResult=Get-Counter -Counter $counterPaths -MaxSamples 1 -ErrorAction Stop
            foreach ($counter in $counterResult.CounterSamples) {
                if ($counter.Status -in @(0,1)) { $counters[$counter.Path.ToLowerInvariant()]=[double]$counter.CookedValue }
                else { Diagnostic 'counter-status' ($counter.Path+': '+$counter.Status) }
            }
        } catch { Diagnostic 'windows-counters' $_.Exception.Message }
        function C([string] $Suffix) {
            foreach ($key in $counters.Keys) { if ($key.EndsWith($Suffix.ToLowerInvariant())) { return $counters[$key] } }
            return $null
        }
        $available=C '\memory\available bytes'; $committed=C '\memory\committed bytes'; $commitLimit=C '\memory\commit limit'
        $hostRow=[ordered]@{sample=$sample;atUtc=$at;elapsedSeconds=$clock.Elapsed.TotalSeconds;hostCpuPercent=(C '\processor(_total)\% processor time');availablePhysicalBytes=$available;committedBytes=$committed;commitLimitBytes=$commitLimit;pagesInputPerSecond=(C '\memory\pages input/sec');processorQueue=(C '\system\processor queue length');diskReadSeconds=(C '\physicaldisk(_total)\avg. disk sec/read');diskWriteSeconds=(C '\physicaldisk(_total)\avg. disk sec/write');diskBytesPerSecond=(C '\physicaldisk(_total)\disk bytes/sec');diskQueue=(C '\physicaldisk(_total)\current disk queue length')}
        $hostRow.physicalUsedBytes=if ($null -eq $available) {$null} else {[long]$machine.TotalPhysicalMemory-[long]$available}
        $hostRow.commitPercent=if ($null -ne $commitLimit -and $commitLimit -gt 0) {100.0*$committed/$commitLimit} else {$null}
        $hostRow.driveFreeBytes=(Get-PSDrive C).Free
        $observer.Refresh(); $observerNow=$clock.Elapsed.TotalSeconds; $observerCpuNow=$observer.TotalProcessorTime.TotalSeconds
        $hostRow.counterSampleAtUtc=if ($counterResult) {$counterResult.Timestamp.ToUniversalTime().ToString('o')} else {$null}
        $hostRow.observerIntervalSeconds=$observerNow-$observerAt
        $hostRow.observerThroughElapsedSeconds=$observerNow
        $hostRow.observerProcessCpuPercentOfHost=if ($observerNow -gt $observerAt) {100.0*($observerCpuNow-$observerCpu)/($observerNow-$observerAt)/[int]$machine.NumberOfLogicalProcessors} else {$null}
        $observerCpu=$observerCpuNow; $observerAt=$observerNow
        $hostRows.Add([pscustomobject]$hostRow); Write-Row 'host' $hostRow
        if ($clock.Elapsed.TotalSeconds-$lastProcess -ge $ProcessIntervalSeconds) {
        $lastProcess=$clock.Elapsed.TotalSeconds
        $processes=@(Get-CimInstance Win32_Process); $all=@{}; foreach ($p in $processes) { $all[[int]$p.ProcessId]=$p }
        $groups=@{}; $next=@{}; $now=$clock.Elapsed.TotalSeconds
        foreach ($p in $processes) {
            $identity=([string]$p.ProcessId)+'/'+([string]$p.CreationDate); $group=Group-Process $p $all
            $cpuSeconds=if ($null -eq $p.KernelModeTime -or $null -eq $p.UserModeTime) {$null} else {([double]$p.KernelModeTime+[double]$p.UserModeTime)/1e7}
            $cpuPercent=$null; $readRate=$null; $writeRate=$null
            if ($previous.ContainsKey($identity)) {
                $old=$previous[$identity]; $dt=$now-$old.at
                if ($dt -gt 0) {
                    if ($null -ne $cpuSeconds -and $null -ne $old.cpu -and $cpuSeconds -ge $old.cpu) { $cpuPercent=100.0*($cpuSeconds-$old.cpu)/$dt/[int]$machine.NumberOfLogicalProcessors }
                    if ($null -ne $p.ReadTransferCount -and $null -ne $old.read -and [double]$p.ReadTransferCount -ge $old.read) { $readRate=([double]$p.ReadTransferCount-$old.read)/$dt }
                    if ($null -ne $p.WriteTransferCount -and $null -ne $old.write -and [double]$p.WriteTransferCount -ge $old.write) { $writeRate=([double]$p.WriteTransferCount-$old.write)/$dt }
                }
            }
            $next[$identity]=@{at=$now;cpu=$cpuSeconds;read=$p.ReadTransferCount;write=$p.WriteTransferCount}
            $row=@{sample=$sample;atUtc=$at;pid=[int]$p.ProcessId;parentPid=[int]$p.ParentProcessId;creationDate=$p.CreationDate;process=$p.Name;group=$group;workingSetBytes=[long]$p.WorkingSetSize;privateBytes=[long]$p.PrivatePageCount;cpuPercentOfHost=$cpuPercent;readTransferBytesPerSecond=$readRate;writeTransferBytesPerSecond=$writeRate}
            Write-Row 'processes' $row
            if (-not $groups.ContainsKey($group)) { $groups[$group]=@{sample=$sample;atUtc=$at;group=$group;processCount=0;workingSetSumBytes=0L;privateBytesSum=0L;knownCpuPercentSum=0.0;unknownCpuProcesses=0;knownReadTransferBytesPerSecondSum=0.0;knownWriteTransferBytesPerSecondSum=0.0} }
            $g=$groups[$group]; $g.processCount++; $g.workingSetSumBytes+=[long]$p.WorkingSetSize; $g.privateBytesSum+=[long]$p.PrivatePageCount
            if ($null -eq $cpuPercent) { $g.unknownCpuProcesses++ } else { $g.knownCpuPercentSum+=$cpuPercent }
            if ($null -ne $readRate) { $g.knownReadTransferBytesPerSecondSum+=$readRate }
            if ($null -ne $writeRate) { $g.knownWriteTransferBytesPerSecondSum+=$writeRate }
        }
        $previous=$next
        foreach ($g in $groups.Values) { $groupRows.Add([pscustomobject]$g); Write-Row 'groups' $g }
        }
        if ($metadata.docker.available -and $clock.Elapsed.TotalSeconds-$lastDocker -ge $DockerIntervalSeconds) {
            $lastDocker=$clock.Elapsed.TotalSeconds
            $stats=Native $docker.Source @('stats','--no-stream','--format','{{json .}}')
            if ($stats.exitCode -eq 0) {
                foreach ($line in ($stats.output -split '\r?\n' | Where-Object { $_.Trim() })) {
                    $s=$line|ConvertFrom-Json; $usage=([string]$s.MemUsage) -split '/'
                    $c=@{sample=$sample;atUtc=[DateTimeOffset]::UtcNow.ToString('o');id=$s.ID;name=$s.Name;cpuPercentOneCoreScale=[double]::Parse(([string]$s.CPUPerc).TrimEnd('%'),[Globalization.CultureInfo]::InvariantCulture);memoryUsageBytes=(Size-Bytes $usage[0]);memoryLimitBytes=(Size-Bytes $usage[1]);raw=$s}
                    $inspection=Native $docker.Source @('inspect',$s.ID,'--format','{"id":{{json .Id}},"image":{{json .Image}},"state":{{json .State.Status}},"oomKilled":{{json .State.OOMKilled}},"restartCount":{{json .RestartCount}},"memoryLimitBytes":{{json .HostConfig.Memory}},"nanoCpus":{{json .HostConfig.NanoCpus}},"composeProject":{{json (index .Config.Labels "com.docker.compose.project")}},"composeService":{{json (index .Config.Labels "com.docker.compose.service")}}}')
                    if ($inspection.exitCode -eq 0) { $c.inspection=$inspection.output|ConvertFrom-Json } else { Diagnostic 'docker-inspect' $inspection.error }
                    $containerRows.Add([pscustomobject]$c); Write-Row 'containers' $c
                    $top=Native $docker.Source @('top',$s.ID,'-eo','pid,ppid,comm,rss,pcpu')
                    if ($top.exitCode -eq 0) { Write-Row 'container-processes' @{sample=$sample;atUtc=$c.atUtc;id=$s.ID;name=$s.Name;processInventory=$top.output;cpuIsPsAverageNotIntervalDelta=$true;rssKiBIsNonAdditive=$true} }
                    else { Diagnostic 'docker-top' $top.error }
                }
            } else { Diagnostic 'docker-stats' $stats.error }
            if ($wsl) {
                $guest=Native $wsl.Source @('--distribution','docker-desktop','--exec','sh','-c','printf "MEMINFO\n"; cat /proc/meminfo; printf "VMSTAT\n"; grep -E "^(pswpin|pswpout|pgmajfault) " /proc/vmstat; for p in cpu memory io; do printf "PRESSURE_%s\n" "$p"; cat /proc/pressure/$p 2>/dev/null; done; printf "LOADAVG\n"; cat /proc/loadavg')
                if ($guest.exitCode -eq 0) { Write-Row 'wsl' @{sample=$sample;atUtc=[DateTimeOffset]::UtcNow.ToString('o');raw=$guest.output;scope='WSL guest, overlaps Windows vmmem and container attribution'} }
                else { Diagnostic 'wsl-pressure' $guest.error }
            }
        }
        if ($CaptureGpu -and $clock.Elapsed.TotalSeconds-$lastGpu -ge $DockerIntervalSeconds) {
            $lastGpu=$clock.Elapsed.TotalSeconds
            try {
                $gpu=Get-Counter -Counter '\GPU Engine(*)\Utilization Percentage','\GPU Process Memory(*)\Dedicated Usage','\GPU Process Memory(*)\Shared Usage' -MaxSamples 1 -ErrorAction Stop
                foreach ($counter in $gpu.CounterSamples) {
                    if ($counter.Status -in @(0,1)) {
                        Write-Row 'gpu' @{sample=$sample;atUtc=$gpu.Timestamp.ToUniversalTime().ToString('o');path=$counter.Path;value=$counter.CookedValue;status=$counter.Status;interpretation='Per-engine or per-process counters. Do not sum utilization percentages across engines/devices or add shared GPU bytes to host RAM.'}
                        $gpuSamples++
                    } else { Diagnostic 'gpu-counter-status' ($counter.Path+': '+$counter.Status) }
                }
            } catch { Diagnostic 'gpu-counters' $_.Exception.Message }
        }
        $remaining=$IntervalSeconds-($clock.Elapsed.TotalSeconds-$sampleStart)
        if ($remaining -gt 0 -and $clock.Elapsed.TotalSeconds -lt $Seconds) { Start-Sleep -Milliseconds ([int]([math]::Min($remaining,$Seconds-$clock.Elapsed.TotalSeconds)*1000)) }
    }
    $metadata.state='CAPTURED_NOT_CAPACITY_QUALIFIED'
} catch {
    $metadata.state='FAILED_PARTIAL_CAPTURE'; $metadata.error=$_.Exception.Message
    throw
} finally {
    $metadata.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o'); $metadata.elapsedSeconds=$clock.Elapsed.TotalSeconds
    foreach ($writer in $writers.Values) { $writer.Dispose() }
    $groupSummary=@($groupRows | Group-Object group | ForEach-Object { $rows=@($_.Group); @{group=$_.Name;samples=$rows.Count;workingSetSumBytes=(Metric $rows.workingSetSumBytes);privateBytesSum=(Metric $rows.privateBytesSum);knownCpuPercentSum=(Metric @($rows | Where-Object unknownCpuProcesses -eq 0 | ForEach-Object knownCpuPercentSum));unknownCpuSamples=@($rows|Where-Object unknownCpuProcesses -gt 0).Count} })
    $summary=[ordered]@{
        instruction=163;runId=$runId;phase=$Phase;state=$metadata.state;root=$root;actualElapsedSeconds=$clock.Elapsed.TotalSeconds;hostSamples=$hostRows.Count
        hostCpuPercent=(Metric $hostRows.hostCpuPercent);availablePhysicalBytes=(Metric $hostRows.availablePhysicalBytes);physicalUsedBytes=(Metric $hostRows.physicalUsedBytes);committedBytes=(Metric $hostRows.committedBytes);commitPercent=(Metric $hostRows.commitPercent);pagesInputPerSecond=(Metric $hostRows.pagesInputPerSecond);processorQueue=(Metric $hostRows.processorQueue);diskReadSeconds=(Metric $hostRows.diskReadSeconds);diskWriteSeconds=(Metric $hostRows.diskWriteSeconds);diskBytesPerSecond=(Metric $hostRows.diskBytesPerSecond);diskQueue=(Metric $hostRows.diskQueue);groups=$groupSummary
        observerProcessCpuPercentOfHost=(Metric $hostRows.observerProcessCpuPercentOfHost)
        gpuCaptureRequested=[bool]$CaptureGpu;gpuCounterSamples=$gpuSamples
        containers=@($containerRows|Group-Object name|ForEach-Object{@{name=$_.Name;samples=$_.Count;memoryUsageBytes=(Metric $_.Group.memoryUsageBytes);cpuPercentOneCoreScale=(Metric $_.Group.cpuPercentOneCoreScale);observedStates=@($_.Group.inspection.state|Sort-Object -Unique);oomObserved=@($_.Group.inspection|Where-Object oomKilled).Count -gt 0;unknownInspectionSamples=@($_.Group|Where-Object {-not $_.inspection}).Count}})
        diagnostics=@($diagnostics.ToArray());capacityQualified=$false;tuningApplied=@()
        interpretation=@('Windows counters are total host consumption, including designer software, other software, Windows cache and virtualization.','Do not add process working sets, container memory or WSL vmmem to host used RAM; they overlap. Process working sets may also share pages.','Docker CPU uses a one-core scale, distinct from Windows total-host CPU. Raw ps CPU is a lifetime average, not an interval sample.','Process read/write transfer counters include non-disk I/O; physical disk counters measure actual total disk activity.','Missing/inaccessible counters and processes are unknown, not measured zeros. First-seen process CPU deltas are unknown.','Short-lived processes can be missed. Use -CaptureGpu for per-engine/per-process GPU attribution; designer UI responsiveness still needs a real instrumented design-job run.','Observer CPU uses actual elapsed intervals, which differ from the PDH whole-host counter windows. Do not subtract one from the other to manufacture an idle baseline. Instrument startup/JIT is retained; start the sampler before qualification warm-up.','Reports, file streams and renderer processes inside the Linux app require scenario markers, container process inventory and application latency/queue evidence; Windows java.exe absence does not prove no container JVM.','This sampler issues read-only queries only. It starts no app/DB/backup/design job and changes no runtime limits. Other tests or user work can change independently.','CURRENT_BASELINE with unrelated tests is a contended observation, not idle baseline or a Rowad capacity result.')
    }
    $metadata | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath (Join-Path $root 'run.json') -Encoding utf8
    $summary | ConvertTo-Json -Depth 14 | Set-Content -LiteralPath (Join-Path $root 'summary.json') -Encoding utf8
    Get-ChildItem -LiteralPath $root -File | Where-Object Name -ne 'evidence-sha256.json' | ForEach-Object { @{file=$_.Name;bytes=$_.Length;sha256=(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()} } | ConvertTo-Json -Depth 3 | Set-Content -LiteralPath (Join-Path $root 'evidence-sha256.json') -Encoding utf8
}
Write-Output ('Captured host-impact evidence: '+$root)
Write-Output ('Host samples: '+$hostRows.Count+'; state: '+$metadata.state)
