[CmdletBinding()]
param([int]$AppPid = 15132)
$ErrorActionPreference='Stop'
$root=Join-Path $PSScriptRoot '..\evidence\performance'
$ordinary=Import-Csv (Join-Path $root 'host-samples-ordinary.csv')
$peak=Import-Csv (Join-Path $root 'host-samples-peak.csv')
$tuned=Import-Csv (Join-Path $root 'host-samples-tuned.csv')
$final=Import-Csv (Join-Path $root 'host-samples-final.csv')
$backup=Import-Csv (Join-Path $root 'host-samples-backup.csv')
function Peak([object[]]$rows,[string]$process) {
    $selected=@($rows|Where-Object process -eq $process)
    if($selected.Count -eq 0){return $null}
    return [long](($selected|Measure-Object workingSetBytes -Maximum).Maximum)
}
$appRows=@(($tuned+$final)|Where-Object pid -eq "$AppPid")
$helperRows=@($tuned|Where-Object { $_.process -eq 'java' -and
    $_.pid -notin @("$AppPid",'4600','13368') })
$machine=Get-CimInstance Win32_ComputerSystem
$os=Get-CimInstance Win32_OperatingSystem
$drive=Get-PSDrive C
$cpuValues=@((Get-Counter '\Processor(_Total)\% Processor Time' -SampleInterval 1 -MaxSamples 10).CounterSamples.CookedValue)
$result=[ordered]@{
    observedAt=[DateTimeOffset]::UtcNow.ToString('o')
    host=[ordered]@{model=$machine.Model;logicalProcessors=$machine.NumberOfLogicalProcessors;
        physicalMemoryBytes=[long]$machine.TotalPhysicalMemory;
        freePhysicalMemoryBytes=[long]$os.FreePhysicalMemory*1024;
        driveCFreeBytes=[long]$drive.Free}
    samples=[ordered]@{ordinary=$ordinary.Count;peak=$peak.Count;
        tuned=$tuned.Count;final=$final.Count;backup=$backup.Count}
    hostCpuTenSeconds=[ordered]@{sampleCount=$cpuValues.Count;
        meanPercent=[math]::Round(($cpuValues|Measure-Object -Average).Average,1);
        peakPercent=[math]::Round(($cpuValues|Measure-Object -Maximum).Maximum,1)}
    peakWorkingSetBytes=[ordered]@{
        appJvm=(Peak $appRows 'java')
        rendererHelperJvm=(Peak $helperRows 'java')
        postgresProcessesSummed=(Peak $peak 'postgres')
        chromiumProcessesSummed=(Peak $peak 'chrome')
        wslVmmem=(Peak $peak 'vmmem')
        dockerBackend=(Peak $peak 'com.docker.backend')
        dockerDesktop=(Peak $peak 'Docker Desktop')
        backupPgDump=(Peak $backup 'pg_dump')
        backupTar=(Peak $backup 'tar')
    }
    interpretation='Postgres shares pages across processes; browser, WSL and Docker samples include unrelated local activity. Summed working sets are not additive physical memory.'
}
$result|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $root 'host-observations.json') -Encoding utf8
$result|ConvertTo-Json -Depth 6
