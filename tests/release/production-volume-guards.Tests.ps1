[CmdletBinding()]
param([string] $ResultPath)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
$root = Join-Path ([IO.Path]::GetTempPath()) ('rowad-volume-guards-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $root | Out-Null
$checks = [Collections.Generic.List[object]]::new()
$calls = [Collections.Generic.List[string]]::new()
$record = @{schemaVersion=1; instruction=138; result='RUNNING'; fixtureRoot=$root;
    scope='MOCKED_DOCKER_AND_DISPOSABLE_FILES_ONLY'; productionTouched=$false;
    installedHostAcceptance='NOT RUN'; launchApproved=$false; checks=@()}
function Require([bool] $Ok, [string] $Message) { if (-not $Ok) { throw $Message } }
function Reset {
    $script:state = @{volume=$false; labeledContainer=$false; namedContainer=$false; network=$false;
        fail=''; race=$false; created=$false; token=''; inspectName='rowad_pgdata'}
    $script:hostFixture = Join-Path $root ([guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $script:hostFixture | Out-Null
    $calls.Clear()
}
# No native Docker call can escape this fixture. Unknown operations fail the test.
function docker {
    $arguments = @($args)
    $command = $arguments -join ' '
    $calls.Add($command)
    $global:LASTEXITCODE = 0
    if ($state.fail -and $command.StartsWith($state.fail)) { $global:LASTEXITCODE=1; return }
    switch -Regex ($command) {
        '^volume ls ' { if ($state.volume) { 'rowad_pgdata' }; return }
        '^ps -a .*label=' { if ($state.labeledContainer) { 'a'*64 }; return }
        '^ps -a .*name=' { if ($state.namedContainer) { 'b'*64 }; return }
        '^network ls ' { if ($state.network) { 'rowad_database' }; return }
        '^volume create ' {
            $state.created=$true
            $state.token=($arguments | Where-Object { $_ -like 'rowad.first-install=*' }) -replace '^rowad.first-install=',''
            Require ($state.token -match '^[a-f0-9]{32}$') 'Creation must use an ownership token.'
            'rowad_pgdata'; return
        }
        '^volume inspect ' {
            if ($state.race) { 'rowad_pgdata|another-install'; return }
            if ($command.Contains('rowad.first-install')) { "rowad_pgdata|$($state.token)"; return }
            if (-not $state.volume) { $global:LASTEXITCODE=1; return }
            $state.inspectName; return
        }
        default { throw "Unexpected Docker operation: $command" }
    }
}
function Check([string] $Name, [scriptblock] $Body) {
    Reset
    & $Body
    $checks.Add(@{name=$Name; result='PASS'})
    Write-Output "PASS $Name"
}
function Reject([scriptblock] $Body, [string] $Pattern='.') {
    $message=$null
    try { & $Body | Out-Null } catch { $message=$_.Exception.Message }
    Require ($null -ne $message -and $message -match $Pattern) "Expected rejection ($Pattern); observed: $message"
}
function NoCreate { Require (-not $state.created -and -not @($calls | Where-Object { $_ -match '^volume create|^compose .*up' }).Count) 'A rejected state must not create or start anything.' }
function File([string] $Relative) {
    $path=Join-Path $hostFixture $Relative
    New-Item -ItemType Directory -Path (Split-Path -Parent $path) -Force | Out-Null
    Set-Content -LiteralPath $path -Value 'fixture'
}
function Model {
    $mount=@{type='volume'; source='rowad_pgdata'; target='/var/lib/postgresql/data'; volume=@{nocopy=$true}}
    @{volumes=@{rowad_pgdata=@{name='rowad_pgdata'; external=$true}};
        services=@{db=@{volumes=@($mount)}; 'db-volume-init'=@{volumes=@($mount.Clone())}}}
}
try {
    Check 'clean first install creates exactly the fixed labeled external volume' {
        Assert-RowadFirstInstallStorage -HostRoot $hostFixture
        File 'config/release/compose.yaml'
        New-RowadFirstInstallPostgresVolume -HostRoot $hostFixture
        Require (@($calls | Where-Object { $_ -like 'volume create *' }).Count -eq 1) 'Expected exactly one guarded create.'
        Require (@($calls | Where-Object { $_ -match '^volume create --driver local --label rowad.first-install=[a-f0-9]{32} --name rowad_pgdata$' }).Count -eq 1) 'Unexpected production volume creation.'
    }
    foreach ($signal in @('volume','labeledContainer','namedContainer','network')) {
        Check "refuse existing $signal even without installation marker" {
            $state[$signal]=$true
            Reject { New-RowadFirstInstallPostgresVolume -HostRoot $hostFixture } 'recovery/upgrade review'
            NoCreate
        }
    }
    foreach ($relative in @('config/installation.json','status/restore-active.json','secrets/manager-initial.txt',
            'secrets/bootstrap/manager-bootstrap-credential.txt','uploads/prior.pdf','reports-temp/prior.pdf','status/backup-status.json')) {
        Check "refuse surviving $relative" {
            File $relative
            Reject { Assert-RowadFirstInstallStorage -HostRoot $hostFixture } 'recovery'
            NoCreate
        }
    }
    Check 'incomplete installed release is refused during initial preflight' {
        File 'config/release/production.env'
        Reject { Assert-RowadFirstInstallStorage -HostRoot $hostFixture } 'incomplete release'
        NoCreate
    }
    Check 'ordinary script failure status does not imply business installation' {
        File 'status/setup-last-run.json'
        Assert-RowadFirstInstallStorage -HostRoot $hostFixture
        NoCreate
    }
    foreach ($operation in @('volume ls','ps -a','network ls')) {
        Check "Docker failure at $operation refuses creation" {
            $state.fail=$operation
            Reject { New-RowadFirstInstallPostgresVolume -HostRoot $hostFixture } 'Cannot establish production storage state'
            NoCreate
        }
    }
    Check 'volume appearing after preflight is detected before creation' {
        Assert-RowadFirstInstallStorage -HostRoot $hostFixture
        $state.volume=$true
        Reject { New-RowadFirstInstallPostgresVolume -HostRoot $hostFixture } 'recovery/upgrade review'
        NoCreate
    }
    Check 'create-time race refuses initialization without deleting surviving volume' {
        $state.race=$true
        Reject { New-RowadFirstInstallPostgresVolume -HostRoot $hostFixture } 'creation raced'
        Require ($state.created -and -not @($calls | Where-Object { $_ -match '^volume (rm|prune)|^compose |^exec ' }).Count) 'Race must stop without startup, hydration or deletion.'
    }
    Check 'failed volume creation stops without startup' {
        $state.fail='volume create'
        Reject { New-RowadFirstInstallPostgresVolume -HostRoot $hostFixture } 'Cannot establish production storage state'
        Require (-not $state.created -and -not @($calls | Where-Object { $_ -match '^volume inspect|^compose |^exec ' }).Count) 'Failed creation must stop before inspection or startup.'
    }
    Check 'failed post-create inspection stops without startup or deletion' {
        $state.fail='volume inspect'
        Reject { New-RowadFirstInstallPostgresVolume -HostRoot $hostFixture } 'Cannot establish production storage state'
        Require ($state.created -and -not @($calls | Where-Object { $_ -match '^volume (rm|prune)|^compose |^exec ' }).Count) 'Inspection failure must preserve storage and stop initialization.'
    }
    Check 'external production model passes' { Assert-RowadPostgresVolumeModel -Model (Model) -VolumeName 'rowad_pgdata' }
    $faults=[ordered]@{
        'nonexternal volume'={param($m) $m.volumes.rowad_pgdata.external=$false};
        'renamed volume'={param($m) $m.volumes.rowad_pgdata.name='rowad_dev_pgdata'};
        'missing volume declaration'={param($m) $m.volumes.Clear()};
        'bind mount'={param($m) $m.services.db.volumes[0].type='bind'};
        'development source'={param($m) $m.services.db.volumes[0].source='rowad_dev_pgdata'};
        'wrong destination'={param($m) $m.services.db.volumes[0].target='/tmp/data'};
        'initializer mismatch'={param($m) $m.services['db-volume-init'].volumes[0].source='other'}
    }
    foreach ($fault in $faults.Keys) {
        Check "normal model rejects $fault" {
            $m=Model; & $faults[$fault] $m
            Reject { Assert-RowadPostgresVolumeModel -Model $m -VolumeName 'rowad_pgdata' }
            NoCreate
        }
    }
    # Execute the real launcher Docker wrapper and existing-volume block with fixtures.
    $startPath=Join-Path $repo 'deployment/scripts/start.ps1'
    $tokens=$null; $errors=$null
    $ast=[Management.Automation.Language.Parser]::ParseFile($startPath,[ref]$tokens,[ref]$errors)
    foreach ($name in @('Stop-Ar','Invoke-Docker')) {
        $definition=$ast.Find({param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq $name},$true)
        Invoke-Expression $definition.Extent.Text
    }
    $start=Get-Content -LiteralPath $startPath -Raw
    $block=[regex]::Match($start,'(?ms)^    \$volume = \(Invoke-Docker.*?^    if \(\$volume -ne \$volumeName\).*?\r?$').Value
    Require (-not [string]::IsNullOrWhiteSpace($block)) 'Real launcher existing-volume block was not found.'
    Check 'real normal-start volume block refuses missing storage without create' {
        $volumeName='rowad_pgdata'
        Reject { Invoke-Expression $block } 'ROWAD_START:'
        NoCreate
    }
    Check 'real normal-start volume block refuses mismatched identity' {
        $volumeName='rowad_pgdata'; $state.volume=$true; $state.inspectName='rowad_dev_pgdata'
        Reject { Invoke-Expression $block } 'ROWAD_START:'
        NoCreate
    }
    Check 'real normal-start volume block accepts existing expected storage without create' {
        $volumeName='rowad_pgdata'; $state.volume=$true
        Invoke-Expression $block
        NoCreate
    }
    Check 'setup and start wire guards before any database startup' {
        $setup=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/setup.ps1') -Raw
        Require ($setup.IndexOf('Enter-RowadMaintenanceMutex') -lt $setup.IndexOf('Start-RowadScriptRun')) 'Setup must lock before recording or checking installation state.'
        Require ($setup -match 'finally\s*\{\s*Exit-RowadMaintenanceMutex \$setupMutex') 'Setup must release the host lock.'
        Require ($setup.IndexOf('Assert-RowadFirstInstallStorage -HostRoot $hostRoot') -lt $setup.IndexOf('if ($PreflightOnly)')) 'Preflight must check surviving installation state.'
        Require ($setup.IndexOf('New-RowadFirstInstallPostgresVolume -HostRoot $hostRoot') -lt $setup.IndexOf('up -d --wait db')) 'Setup must guard creation before database initialization.'
        Require ($setup -notmatch 'docker volume create') 'Setup must not bypass the guarded creation helper.'
        Require ($start.IndexOf('Assert-RowadPostgresVolumeModel') -lt $start.IndexOf("'up','-d'")) 'Startup must check external model before compose up.'
        Require ($start.IndexOf($block.Trim()) -lt $start.IndexOf("'up','-d'")) 'Startup must inspect existing storage before compose up.'
        Require ($start -notmatch 'New-RowadFirstInstallPostgresVolume|volume.+create') 'Normal start must never create storage.'
    }
    $record.result='PASS'
} catch { $record.result='FAIL'; $record.error=$_.Exception.Message; throw }
finally {
    $record.checks=@($checks.ToArray()); $record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
    $record | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath (Join-Path $root 'result.json') -Encoding utf8
    if ($ResultPath) { Copy-Item -LiteralPath (Join-Path $root 'result.json') -Destination $ResultPath }
}
Write-Output "PASS $($checks.Count) production volume guard checks; installed-host acceptance NOT RUN."
