# Standalone regression tests. No Docker, production data, HTTP or scheduled
# tasks are changed. Child-process and filesystem tests use a unique temp root.
#Requires -Version 7.0
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$helper = Join-Path $repo 'deployment/scripts/Production-Launcher.ps1'
. $helper
$tempParent = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')
$testRoot = Join-Path $tempParent ('rowad-launcher-tests-' + [guid]::NewGuid().ToString('N'))
[void](New-Item -ItemType Directory -Path $testRoot)
function Assert([bool] $Condition, [string] $Message) {
    if (-not $Condition) { throw "FAIL: $Message" }
}
function Reject([scriptblock] $Action, [string] $Expected) {
    $caught = $null
    try { & $Action | Out-Null } catch { $caught = $_.Exception.Message }
    Assert ($null -ne $caught -and $caught.Contains($Expected)) "Expected rejection: $Expected; got: $caught"
}
try {
    foreach ($file in @($helper, (Join-Path $repo 'Start-Rowad-Production.ps1'))) {
        $tokens = $null; $errors = $null
        [void][Management.Automation.Language.Parser]::ParseFile($file, [ref]$tokens, [ref]$errors)
        Assert ($errors.Count -eq 0) "PowerShell syntax: $file"
    }
    $pwsh = Join-Path $PSHOME 'pwsh.exe'
    $child = Join-Path $testRoot 'child with spaces.ps1'
    @'
param([string] $Value)
[Console]::Out.WriteLine($Value)
[Console]::Out.Write('o' * 100000)
[Console]::Error.Write('e' * 100000)
exit 7
'@ | Set-Content -LiteralPath $child
    $argument = 'space apostrophe '' quote " ampersand & dollar $ semicolon ;'
    $result = Invoke-RowadProductionProcess $pwsh @('-NoProfile','-File',$child,$argument) 15
    Assert ($result.ExitCode -eq 7 -and -not $result.TimedOut) 'Preserve a child failure exit code.'
    Assert ($result.Output.StartsWith($argument) -and $result.ErrorOutput.Length -eq 100000) 'Literal arguments and concurrent stdout/stderr draining.'
    'Start-Sleep -Seconds 30' | Set-Content -LiteralPath $child
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $result = Invoke-RowadProductionProcess $pwsh @('-NoProfile','-File',$child) 1
    Assert ($result.TimedOut -and $result.ExitCode -eq -1 -and $watch.Elapsed.TotalSeconds -lt 8) 'Hung child is bounded and terminated.'
    Write-Host 'PASS process exit codes, quoting, large concurrent output and timeout.'

    $bundle = Join-Path $testRoot 'bundle with spaces'
    [void](New-Item -ItemType Directory -Path (Join-Path $bundle 'images'))
    Assert ((Get-RowadProductionArtifactPath $bundle 'images/db.tar') -eq (Join-Path $bundle 'images\db.tar')) 'Valid artifact path with spaces.'
    foreach ($invalid in @('../secret','images/../secret','/absolute','C:/secret','images\db.tar',"images/`nsecret")) {
        Reject { Get-RowadProductionArtifactPath $bundle $invalid } 'invalid artifact path'
    }
    Reject { Assert-RowadProductionLocalPath '\\host\share\file' 'test' } 'absolute local Windows path'
    Reject { Assert-RowadProductionLocalPath (Join-Path $testRoot 'OneDrive\file') 'test' } 'cloud synchronization'
    $junction = Join-Path $bundle 'linked'
    [void](New-Item -ItemType Junction -Path $junction -Target (Join-Path $bundle 'images'))
    Reject { Get-RowadProductionArtifactPath $bundle 'linked/db.tar' } 'filesystem link'
    # Remove the junction itself, never recursively traverse its target.
    Remove-Item -LiteralPath $junction -Force
    Write-Host 'PASS artifact containment, traversal, cloud/UNC paths and junction rejection.'

    & {
        . $helper
        function Assert-RowadProductionProtectedFile { param($Path,$Label) }
        $config = Join-Path $testRoot 'config.json'
        'tampered release' | Set-Content -LiteralPath (Join-Path $bundle 'manifest.json')
        @{ hostDataRoot='C:\RowadData'; reservedIp='192.168.1.3'; httpsPort=443
            approvedManifestSha256=('0' * 64); bundlePath=$bundle } | ConvertTo-Json | Set-Content -LiteralPath $config
        Reject { Get-RowadProductionInstallation $config } 'manifest checksum differs'
    }
    & {
        . $helper
        # Redirect only fixed installation records into disposable fixture data.
        # All manifest bytes, sizes, archive hashes and artifact paths are real.
        function Assert-RowadProductionProtectedFile { param($Path,$Label) }
        function Get-Content {
            param($LiteralPath,[switch]$Raw)
            if ($LiteralPath -eq 'C:\RowadData\config\installation.json') { return ($script:marker | ConvertTo-Json) }
            return Microsoft.PowerShell.Management\Get-Content -LiteralPath $LiteralPath -Raw:$Raw
        }
        function Test-Path {
            param($LiteralPath,$PathType)
            if ($LiteralPath -eq 'C:\RowadData\status\restore-active.json') { return $script:restoreActive }
            if ($PathType) { return Microsoft.PowerShell.Management\Test-Path -LiteralPath $LiteralPath -PathType $PathType }
            return Microsoft.PowerShell.Management\Test-Path -LiteralPath $LiteralPath
        }
        function Get-FileHash {
            param($LiteralPath,$Algorithm='SHA256')
            if ($LiteralPath -eq 'C:\RowadData\config\release\compose.yaml') {
                $LiteralPath = Join-Path $bundle 'inventory/deployment/compose.yaml'
            }
            return Microsoft.PowerShell.Utility\Get-FileHash -LiteralPath $LiteralPath -Algorithm $Algorithm
        }
        $paths = @('inventory/deployment/scripts/start.ps1','inventory/deployment/scripts/common.ps1',
            'inventory/deployment/scripts/Invoke-LocalMaintenanceControl.ps1','inventory/deployment/compose.yaml',
            'images/app.tar','images/web.tar','images/db.tar','images/maintenance.tar')
        $artifacts = foreach ($path in $paths) {
            $file = Join-Path $bundle $path
            [void](New-Item -ItemType Directory -Path (Split-Path -Parent $file) -Force)
            [IO.File]::WriteAllText($file, "fixture: $path")
            @{path=$path;bytes=(Get-Item -LiteralPath $file).Length;sha256=(Get-FileHash $file).Hash.ToLowerInvariant()}
        }
        $images = foreach ($service in @('app','web','db','maintenance')) {
            $archive = $artifacts | Where-Object { $_.path -eq "images/$service.tar" }
            @{service=$service;platform='linux/amd64';imageId=('sha256:' + ('a' * 64))
                pinnedReference=('rowad/' + $service + '@sha256:' + ('a' * 64))
                archive=$archive.path;archiveBytes=$archive.bytes;archiveSha256=$archive.sha256}
        }
        $manifest = @{manifestVersion=2;releaseId='fixture';status='FINAL_PENDING_APPROVAL';targetPlatform='linux/amd64'
            missingFinal=@();businessDataIncluded=$false;productionSecretsIncluded=$false
            artifacts=@($artifacts);images=@($images);requiredInventory=@($paths)}
        $configFile = Join-Path $testRoot 'complete-config.json'
        function Save-Fixture {
            $manifest | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath (Join-Path $bundle 'manifest.json')
            $hash = (Get-FileHash (Join-Path $bundle 'manifest.json')).Hash.ToLowerInvariant()
            @{hostDataRoot='C:\RowadData';reservedIp='192.168.1.3';httpsPort=443
                approvedManifestSha256=$hash;bundlePath=$bundle} | ConvertTo-Json | Set-Content -LiteralPath $configFile
            $script:marker=@{releaseManifestSha256=$hash;releaseId='fixture';hostDataRoot='C:\RowadData';reservedIp='192.168.1.3'}
        }
        $script:restoreActive=$false
        Save-Fixture
        $installed = Get-RowadProductionInstallation $configFile
        Assert ($installed.Artifacts.Count -eq 8 -and $installed.Manifest.images.Count -eq 4) 'Complete real manifest fixture validates.'
        $script:restoreActive=$true
        Reject { Get-RowadProductionInstallation $configFile } 'Recovery is active'
        $script:restoreActive=$false
        $manifest.images[0].archiveSha256='0' * 64; Save-Fixture
        Reject { Get-RowadProductionInstallation $configFile } 'verified offline archive'
        $manifest.images[0].archiveSha256=$artifacts[4].sha256; Save-Fixture
        [IO.File]::AppendAllText((Join-Path $bundle 'images/db.tar'), 'tampered')
        Reject { Get-RowadProductionInstallation $configFile } 'release artifact is missing, duplicated, or has changed'
    }
    Write-Host 'PASS complete release manifest, archive identity, active recovery and artifact tampering.'
    & {
        . $helper
        $script:calls = [Collections.Generic.List[string]]::new()
        $script:answers = [Collections.Generic.Queue[hashtable]]::new()
        function Invoke-RowadProductionProcess {
            param($FilePath,$Arguments,$TimeoutSeconds)
            $script:calls.Add(($Arguments -join ' '))
            return $script:answers.Dequeue()
        }
        function Test-Path { param($LiteralPath,$PathType) return $true }
        function Start-Process { param($FilePath,$WindowStyle) $script:calls.Add("desktop:$WindowStyle") }
        function Start-Sleep { param($Seconds) }
        $script:answers.Enqueue(@{ExitCode=1;Output=''})
        $script:answers.Enqueue(@{ExitCode=0;Output='linux/x86_64'})
        Wait-RowadProductionEngine 'mock-docker' 30
        Assert (@($script:calls | Where-Object { $_ -eq 'desktop:Hidden' }).Count -eq 1) 'Start Desktop exactly once and wait for engine.'
        $script:calls.Clear()
        $script:answers.Enqueue(@{ExitCode=1;Output=''})
        Reject { Wait-RowadProductionEngine 'mock-docker' 30 -CheckOnly } 'did not start Docker Desktop'
        Assert ($script:calls.Count -eq 1) 'Check-only never starts Docker Desktop.'
        $script:answers.Enqueue(@{ExitCode=0;Output='windows/amd64'})
        Reject { Wait-RowadProductionEngine 'mock-docker' 30 } 'wrong engine'
        Reject { Wait-RowadProductionEngine 'mock-docker' 0 } 'timeout'

        $script:calls.Clear()
        $image = @{ service='app'; pinnedReference='rowad/app@sha256:approved'; imageId='sha256:approved'; archive='images/app.tar' }
        $installation = @{Manifest=@{images=@($image)};Artifacts=@{'images/app.tar'='C:\fixture\app.tar'}}
        $script:answers.Enqueue(@{ExitCode=1;Output=''})
        $script:answers.Enqueue(@{ExitCode=0;Output=''})
        $script:answers.Enqueue(@{ExitCode=0;Output='sha256:approved|linux/amd64'})
        Assert-RowadProductionImages 'mock-docker' $installation
        Assert ($script:calls.Count -eq 3 -and $script:calls[1] -eq 'image load --input C:\fixture\app.tar') 'Load only a missing verified image, then inspect again.'
        $script:calls.Clear()
        $script:answers.Enqueue(@{ExitCode=0;Output='sha256:wrong|linux/amd64'})
        Reject { Assert-RowadProductionImages 'mock-docker' $installation } 'approved identity'
        Assert ($script:calls.Count -eq 1) 'Do not overwrite or pull a mismatched image.'
        $script:answers.Enqueue(@{ExitCode=1;Output=''})
        Reject { Assert-RowadProductionImages 'mock-docker' $installation -CheckOnly } 'image is missing'
    }
    Write-Host 'PASS tampered manifest, Docker readiness/rejection and offline image repair.'

    & {
        . $helper
        $script:kicked = [Collections.Generic.List[string]]::new()
        $script:stale = $false
        $script:badTask = $false
        $script:failedTask = $false
        $script:manualPolicy = $false
        $script:missingMonthly = $false
        $scripts = @{
            'Rowad Daily Backup'='scheduled-backup.ps1'; 'Rowad Weekly Repository Check'='retention.ps1'
            'Rowad Monthly Restore Drill'='scheduled-restore-drill.ps1'; 'Rowad Backup Disk Measurement'='Measure-BackupDisk.ps1'
            'Rowad Backup Command Worker'='Process-BackupCommand.ps1'
        }
        $installation = @{Bundle='C:\RowadApp\releases\fixture';Artifacts=@{}}
        foreach ($file in $scripts.Values) { $installation.Artifacts['inventory/deployment/scripts/' + $file]='fixture' }
        function Assert-RowadProductionProtectedFile { param($Path,$Label) }
        function Test-Path { param($LiteralPath,$PathType)
            if ($LiteralPath.EndsWith('recovery-policy.json')) { return $script:manualPolicy }
            return $true
        }
        function Get-FileHash { param($LiteralPath,$Algorithm) return @{Hash=('a'*64)} }
        function Get-Content {
            param($LiteralPath,[switch]$Raw)
            if ($LiteralPath.EndsWith('recovery-policy.json')) {
                return (@{schemaVersion=1;restoreTestMode='Manual';releaseManifestSha256=('a'*64)
                    expectedWindowsIdentity=[Security.Principal.WindowsIdentity]::GetCurrent().Name} | ConvertTo-Json)
            }
            if ($LiteralPath.EndsWith('backup-run.json')) {
                return (@{expectedWindowsIdentity=[Security.Principal.WindowsIdentity]::GetCurrent().Name
                    releaseBundlePath=$installation.Bundle} | ConvertTo-Json)
            }
            $time = if ($script:stale) { [DateTimeOffset]::UtcNow.AddHours(-1) } else { [DateTimeOffset]::UtcNow }
            return "schemaVersion=1`ncheckedAtUtc=$($time.ToString('o'))`nmeasuredAtUtc=$($time.ToString('o'))`n"
        }
        function Get-ScheduledTask {
            param($TaskPath,$TaskName,$ErrorAction)
            if ($script:missingMonthly -and $TaskName -eq 'Rowad Monthly Restore Drill') { throw 'Missing fixture monthly task' }
            $file = Join-Path $installation.Bundle ('inventory\deployment\scripts\' + $scripts[$TaskName])
            $extra = if ($TaskName -eq 'Rowad Weekly Repository Check') { ' -CheckOnly' } else { '' }
            $user = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
            if ($script:badTask -and $TaskName -eq 'Rowad Daily Backup') { $user='S-1-5-18' }
            return [pscustomobject]@{State='Ready';TaskName=$TaskName;Triggers=@('fixture')
                Principal=[pscustomobject]@{UserId=$user;LogonType='Interactive';RunLevel='Limited'}
                Actions=@([pscustomobject]@{Execute=(Join-Path $PSHOME 'pwsh.exe')
                    Arguments=('-NoProfile -NonInteractive -File "' + $file + '" -ConfigPath "C:\RowadData\config\backup-run.json"' + $extra)
                    WorkingDirectory=(Split-Path -Parent $file)})}
        }
        function Get-ScheduledTaskInfo {
            param($InputObject,$ErrorAction)
            return [pscustomobject]@{LastRunTime=[datetime]::Now;LastTaskResult=$(if ($script:failedTask) { 1 } else { 0 })}
        }
        function Start-ScheduledTask { param($InputObject,$ErrorAction) $script:kicked.Add($InputObject.TaskName) }
        $issues = @(Get-RowadProductionBackupIssues $installation -CheckOnly)
        Assert ($issues.Count -eq 0 -and $script:kicked.Count -eq 0) 'Valid SID task principal and fresh statuses pass without scheduling in check-only.'
        $issues = @(Get-RowadProductionBackupIssues $installation)
        Assert ($issues.Count -eq 0 -and $script:kicked.Count -eq 2) 'Only the two registered monitoring workers are kicked.'
        $script:manualPolicy=$true; $script:missingMonthly=$true
        $issues = @(Get-RowadProductionBackupIssues $installation -CheckOnly)
        Assert ($issues.Count -eq 0) 'Verified manual recovery policy does not require a monthly restore task.'
        $script:manualPolicy=$false
        $issues = @(Get-RowadProductionBackupIssues $installation -CheckOnly)
        Assert ($issues.Count -eq 1) 'Default monthly policy still detects its missing task.'
        $script:missingMonthly=$false
        $script:stale=$true
        $issues = @(Get-RowadProductionBackupIssues $installation -CheckOnly)
        Assert ($issues.Count -eq 2) 'Stale worker statuses produce backup warnings.'
        $script:stale=$false; $script:badTask=$true
        $issues = @(Get-RowadProductionBackupIssues $installation -CheckOnly)
        Assert ($issues.Count -eq 1) 'Reject a task assigned to a different account.'
        $script:badTask=$false; $script:failedTask=$true
        $issues = @(Get-RowadProductionBackupIssues $installation -CheckOnly)
        Assert ($issues.Count -eq 2) 'Fresh heartbeats do not hide completed worker failures.'
    }
    Write-Host 'PASS backup action/account validation, monitoring startup, stale heartbeats and task failures.'

    & {
        . $helper
        $script:events = [Collections.Generic.List[string]]::new()
        $script:childFailure=$false; $script:backupWarning=$false
        function Get-RowadProductionInstallation {
            param($ConfigPath)
            return @{ConfigPath='C:\fixture\config.json';Url='https://192.168.1.3/'
                Artifacts=@{'inventory/deployment/scripts/start.ps1'='C:\fixture\start.ps1'}}
        }
        function Find-RowadProductionDocker { return 'C:\fixture\docker.exe' }
        function Wait-RowadProductionEngine { param($Docker,$TimeoutSeconds,[switch]$CheckOnly) }
        function Assert-RowadProductionImages { param($Docker,$Installation,[switch]$CheckOnly) }
        function Invoke-RowadProductionProcess {
            param($FilePath,$Arguments,$TimeoutSeconds)
            $event = $Arguments -join ' '; $script:events.Add($event)
            if ($event.Contains('start.ps1')) {
                return @{ExitCode=$(if ($script:childFailure) { 1 } else { 0 });TimedOut=$false;Output='';ErrorOutput='PRIVATE MUST NOT PRINT'}
            }
            $output = if ($Arguments[0] -eq 'volume') { 'rowad_pgdata' }
                elseif ($event.Contains('SPRING_PROFILES_ACTIVE')) { 'prod' } else { '2.0' }
            return @{ExitCode=0;TimedOut=$false;Output=$output;ErrorOutput=''}
        }
        function Invoke-WebRequest { param($Uri,[switch]$NoProxy,$TimeoutSec) $script:events.Add('https'); return @{StatusCode=200} }
        function Invoke-RestMethod { param($Uri,[switch]$NoProxy,$TimeoutSec) $script:events.Add('api'); return @{headerName='X-CSRF-TOKEN';token='private'} }
        function Get-RowadProductionBackupIssues { param($Installation,[switch]$CheckOnly) if ($script:backupWarning) { return 'fixture backup warning' } }
        function Start-Process { throw 'Browser must not open in these tests.' }
        $originalPath = $env:Path
        $result = Start-RowadProduction 'fixture' -NoBrowser
        Assert ($result -eq 0 -and $script:events[-1] -eq 'api' -and $env:Path -eq $originalPath) 'Complete startup verifies HTTPS/API and restores PATH.'
        $script:backupWarning=$true
        Assert ((Start-RowadProduction 'fixture' -NoBrowser) -eq 2) 'Backup warnings have a distinct degraded exit code.'
        $script:events.Clear()
        Assert ((Start-RowadProduction 'fixture' -CheckOnly) -eq 2) 'Check-only reports backup warnings.'
        Assert (@($script:events | Where-Object { $_ -match 'start.ps1|https|api' }).Count -eq 0) 'Check-only does not invoke startup or HTTP.'
        $script:childFailure=$true; $script:events.Clear()
        Reject { Start-RowadProduction 'fixture' -NoBrowser } 'guarded production startup failed'
        Assert (-not $script:events.Contains('https') -and $env:Path -eq $originalPath) 'Failed startup never reports HTTP readiness and restores PATH.'
        $script:childFailure=$false
        Assert ((Start-RowadProduction 'fixture' -NoBrowser) -eq 2) 'Failure releases the launcher mutex for a subsequent retry.'
    }
    Write-Host 'PASS complete startup ordering, check-only, degraded/failure exits and retry after failure.'
    Write-Host 'PASS all production launcher regressions. Production runtime was not started.'
} finally {
    $resolved = [IO.Path]::GetFullPath($testRoot)
    if ($resolved.StartsWith($tempParent + '\rowad-launcher-tests-', [StringComparison]::OrdinalIgnoreCase) -and
        (Test-Path -LiteralPath $resolved)) {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
