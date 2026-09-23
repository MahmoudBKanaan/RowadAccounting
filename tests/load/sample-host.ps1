param([int]$Seconds = 180, [int]$IntervalSeconds = 2)
$ErrorActionPreference = 'Stop'
$output = Join-Path $PSScriptRoot '..\evidence\performance\host-samples.csv'
$rows = New-Object System.Collections.Generic.List[object]
$names = @('java','postgres','pg_dump','tar','restic','chrome','msedge',
    'com.docker.backend','Docker Desktop','vmmem','vmmemWSL','pwsh','powershell')
for ($step = 0; $step -lt [math]::Ceiling($Seconds / $IntervalSeconds); $step++) {
    $processes = Get-Process -ErrorAction SilentlyContinue | Where-Object { $names -contains $_.ProcessName }
    foreach ($process in $processes) {
        $rows.Add([pscustomobject]@{
            timestamp = (Get-Date).ToUniversalTime().ToString('o')
            process = $process.ProcessName
            pid = $process.Id
            workingSetBytes = [long]$process.WorkingSet64
            privateBytes = [long]$process.PrivateMemorySize64
            cumulativeCpuSeconds = [math]::Round($process.CPU,3)
        })
    }
    Start-Sleep -Seconds $IntervalSeconds
}
$rows | Export-Csv -LiteralPath $output -NoTypeInformation -Encoding utf8
Write-Output $output
