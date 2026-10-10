[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$ResultPath,
    [Parameter(Mandatory)][string]$Image,
    [string]$FixtureRoot = ('C:\RowadBuildCache\disposable\host-123-' + [guid]::NewGuid().ToString('N'))
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$fixtureFull = [IO.Path]::GetFullPath($FixtureRoot)
if (-not $fixtureFull.StartsWith('C:\RowadBuildCache\disposable\host-123-', [StringComparison]::OrdinalIgnoreCase) -or (Test-Path -LiteralPath $fixtureFull)) { throw 'A fresh host-123 disposable fixture directory is required.' }
if ($Image -notmatch '^alpine@sha256:[a-f0-9]{64}$') { throw 'Supply the already cached Alpine image by repository digest.' }
$runId = [guid]::NewGuid().ToString('N')
$project = 'rowad-hostcheck-123-' + $runId
$volume = $project + '-data'
$label = 'rowad.host-probe=' + $runId
$record = [ordered]@{ instruction = 123; runId = $runId; startedAt = (Get-Date).ToString('o'); computerName = $env:COMPUTERNAME; fixtureRoot = $fixtureFull; image = $Image; context = 'desktop-linux'; status = 'RUNNING'; commands = [Collections.Generic.List[object]]::new(); checks = [Collections.Generic.List[object]]::new(); cleanup = 'NOT_RUN' }
$docker = (Get-Command docker.exe).Source
function Save-Record { $record | ConvertTo-Json -Depth 15 | Set-Content -LiteralPath $ResultPath -Encoding utf8 }
function Invoke-Probe([string]$Name, [string[]]$Arguments) {
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $docker
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    foreach ($arg in (@('--context','desktop-linux') + $Arguments)) { $start.ArgumentList.Add($arg) }
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $start
    $stamp = (Get-Date).ToString('o')
    try {
        [void]$process.Start()
        $outTask = $process.StandardOutput.ReadToEndAsync()
        $errTask = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(45000)) { $process.Kill(); throw "Probe $Name exceeded 45 seconds." }
        $outText = $outTask.GetAwaiter().GetResult().Trim()
        $errText = $errTask.GetAwaiter().GetResult().Trim()
        $record.commands.Add([ordered]@{ name = $Name; at = $stamp; arguments = $Arguments; exitCode = $process.ExitCode; stdout = $outText; stderr = $errText })
        Save-Record
        if ($process.ExitCode -ne 0 -or $errText -match 'Error response from daemon') { throw "Probe $Name failed: $errText" }
        return $outText
    } finally { $process.Dispose() }
}
function Check([string]$Name, [bool]$Condition) {
    $record.checks.Add([ordered]@{ name = $Name; passed = $Condition })
    Save-Record
    if (-not $Condition) { throw "Check failed: $Name" }
}
function Run-Fixture([string]$Name, [string[]]$Extra, [string]$Script) {
    Invoke-Probe $Name (@('run','--rm','--name',($project + '-' + $Name),'--label',$label,'--pull','never','--platform','linux/amd64','--network','none','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges:true','--memory','64m','--pids-limit','32') + $Extra + @($Image,'sh','-ec',$Script))
}
New-Item -ItemType Directory -Path $fixtureFull | Out-Null
Save-Record
try {
    $endpoint = Invoke-Probe endpoint @('context','inspect','desktop-linux','--format','{{json .Endpoints.docker.Host}}')
    Check localDesktopEndpoint (($endpoint | ConvertFrom-Json) -eq 'npipe:////./pipe/dockerDesktopLinuxEngine')
    $version = Invoke-Probe version @('version','--format','{{json .}}') | ConvertFrom-Json
    $record.versions = $version
    Check engineLinuxAmd64 ($version.Server.Os -eq 'linux' -and $version.Server.Arch -eq 'amd64')
    $record.composeVersion = Invoke-Probe composeVersion @('compose','version')
    $record.engineInfo = Invoke-Probe engineInfo @('info','--format','{"OSType":{{json .OSType}},"Architecture":{{json .Architecture}},"KernelVersion":{{json .KernelVersion}},"NCPU":{{json .NCPU}},"MemTotal":{{json .MemTotal}}}') | ConvertFrom-Json
    Check wslKernel ($record.engineInfo.KernelVersion -match 'WSL2')
    $imageInfo = Invoke-Probe image @('image','inspect',$Image,'--format','{"Id":{{json .Id}},"Os":{{json .Os}},"Architecture":{{json .Architecture}},"RepoDigests":{{json .RepoDigests}}}') | ConvertFrom-Json
    $record.imageInfo = $imageInfo
    Check cachedImageLinuxAmd64 ($imageInfo.Os -eq 'linux' -and $imageInfo.Architecture -eq 'amd64')
    $native = Run-Fixture native @('--user','10001:10001','--tmpfs','/tmp:rw,nosuid,nodev,noexec,size=16m,uid=10001,gid=10001') 'test "$(uname -m)" = x86_64; test "$(id -u)" = 10001; printf "%s\n" "$(uname -sm)" "uid=$(id -u)"; cat /etc/alpine-release'
    Check nativeExecution ($native -match 'Linux x86_64' -and $native -match 'uid=10001')
    $rootTest = Run-Fixture rootfs @('--tmpfs','/tmp:rw,nosuid,nodev,noexec,size=16m') 'if touch /rootfs-write-probe 2>/tmp/root-error; then exit 9; fi; grep -q "Read-only file system" /tmp/root-error; echo ROOTFS_READ_ONLY'
    Check readOnlyRoot ($rootTest -eq 'ROOTFS_READ_ONLY')
    $tmpTest = Run-Fixture tmpfs @('--user','10001:10001','--tmpfs','/tmp:rw,nosuid,nodev,noexec,size=16m,uid=10001,gid=10001') 'printf tmpfs-ok > /tmp/probe; test "$(cat /tmp/probe)" = tmpfs-ok; echo TMPFS_OK'
    Check writableTmpfs ($tmpTest -eq 'TMPFS_OK')
    [void](Invoke-Probe createVolume @('volume','create','--label',$label,$volume))
    $written = Run-Fixture volumeWrite @('--mount',"type=volume,source=$volume,target=/probe,volume-nocopy") 'printf durable-123 > /probe/token; sync; echo VOLUME_WRITTEN'
    Check namedVolumeWrite ($written -eq 'VOLUME_WRITTEN')
    $read = Run-Fixture volumeRead @('--mount',"type=volume,source=$volume,target=/probe,volume-nocopy,readonly") 'test "$(cat /probe/token)" = durable-123; echo VOLUME_SURVIVED_REPLACEMENT'
    Check volumeSurvivesContainerReplacement ($read -eq 'VOLUME_SURVIVED_REPLACEMENT')
    $bindDir = Join-Path $fixtureFull 'bind'
    New-Item -ItemType Directory -Path $bindDir | Out-Null
    Set-Content -LiteralPath (Join-Path $bindDir 'from-host.txt') -Value 'host-123' -NoNewline
    $bind = Run-Fixture bind @('--mount',"type=bind,source=$bindDir,target=/host-probe") 'test "$(cat /host-probe/from-host.txt)" = host-123; printf container-123 > /host-probe/from-container.txt; echo BIND_OK'
    Check windowsBindRoundTrip ($bind -eq 'BIND_OK' -and (Get-Content -LiteralPath (Join-Path $bindDir 'from-container.txt') -Raw) -eq 'container-123')
    $composePath = Join-Path $fixtureFull 'compose.yaml'
    $composeText = @"
services:
  probe:
    image: $Image
    platform: linux/amd64
    pull_policy: never
    network_mode: none
    read_only: true
    user: '10001:10001'
    cap_drop: [ALL]
    security_opt: ['no-new-privileges:true']
    labels:
      rowad.host-probe: '$runId'
    command: ['sh', '-ec', 'uname -m | grep -qx x86_64; echo COMPOSE_AMD64_OK']
"@
    Set-Content -LiteralPath $composePath -Value $composeText -Encoding utf8
    $model = Invoke-Probe composeModel @('compose','-p',$project,'-f',$composePath,'config','--format','json') | ConvertFrom-Json
    Check isolatedComposeModel ($model.services.probe.platform -eq 'linux/amd64' -and $model.services.probe.network_mode -eq 'none' -and $model.services.probe.pull_policy -eq 'never')
    $composeResult = Invoke-Probe composeRun @('compose','-p',$project,'-f',$composePath,'run','--rm','--no-deps','--pull','never','probe')
    Check composeNativeExecution ($composeResult -match 'COMPOSE_AMD64_OK')
    $record.status = 'PASS'
} catch {
    $record.status = 'FAIL'
    $record.error = $_.Exception.Message
} finally {
    try {
        $ids = Invoke-Probe cleanupFind @('ps','-aq','--filter',"label=$label")
        if ($ids) {
            foreach ($id in ($ids -split '\r?\n')) {
                $owner = Invoke-Probe cleanupOwner @('inspect','--format','{{index .Config.Labels "rowad.host-probe"}}',$id)
                if ($owner -ne $runId) { throw 'Cleanup ownership mismatch.' }
                [void](Invoke-Probe cleanupContainer @('rm','-f',$id))
            }
        }
        $volumes = Invoke-Probe cleanupVolumeFind @('volume','ls','-q','--filter',"label=$label")
        if ($volumes) {
            if ($volumes -ne $volume) { throw 'Unexpected owned volume; cleanup stopped.' }
            [void](Invoke-Probe cleanupVolume @('volume','rm',$volume))
        }
        $remainingContainers = Invoke-Probe cleanupContainersVerify @('ps','-aq','--filter',"label=$label")
        $remainingVolumes = Invoke-Probe cleanupVolumesVerify @('volume','ls','-q','--filter',"label=$label")
        Check fixtureRuntimeCleaned (-not $remainingContainers -and -not $remainingVolumes)
        $record.cleanup = 'PASS'
    } catch { $record.cleanup = 'FAIL'; $record.cleanupError = $_.Exception.Message; $record.status = 'FAIL' }
    $record.completedAt = (Get-Date).ToString('o')
    Save-Record
}
Write-Output "$($record.status): $($record.checks.Count) checks; cleanup=$($record.cleanup); $ResultPath"
if ($record.status -ne 'PASS') { throw "Host runtime probe failed; inspect $ResultPath" }
