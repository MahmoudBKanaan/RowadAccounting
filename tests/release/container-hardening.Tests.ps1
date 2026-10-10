#Requires -Version 7.3
[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/Container-Hardening.ps1')
$fixture=[IO.File]::ReadAllText((Join-Path $PSScriptRoot 'fixtures/container-hardening.compose.json'))
function Assert([bool] $Value,[string] $Message) { if (-not $Value) { throw "FAIL: $Message" } }
function Reject([scriptblock] $Action,[string] $Expected) {
    $caught=''; try { & $Action | Out-Null } catch { $caught=$_.Exception.Message }
    Assert ($caught.Contains($Expected)) "Expected '$Expected', got '$caught'"
}
$config=$fixture | ConvertFrom-Json -AsHashtable
$summary=@(Assert-RowadComposeHardening $config 'C:\RowadHardeningFixture')
Assert ($summary.Count -eq 4 -and @($summary | Where-Object user -eq '0:0').Count -eq 1) 'Only the CHOWN-only initializer is root.'
Assert-RowadImageUserSources $repo
$mutations=@(
    {param($c) $c.services.app.user='0:0'},
    {param($c) $c.services.db.read_only=$false},
    {param($c) $c.services.web.cap_drop=@()},
    {param($c) $c.services.app.cap_add=@('SYS_ADMIN')},
    {param($c) $c.services.db.security_opt=@('no-new-privileges:false')},
    {param($c) $c.services.app.privileged=$true},
    {param($c) $c.services.web.pid='host'},
    {param($c) $c.services.app.pids_limit=0},
    {param($c) $c.services.web.mem_limit=0},
    {param($c) $c.services.db.logging.options['max-file']='0'},
    {param($c) $c.services.app.tmpfs=@('/tmp')},
    {param($c) $c.services.app.shm_size=0},
    {param($c) $c.services.app.volumes+=@{type='bind';source='/var/run/docker.sock';target='/var/run/docker.sock'}},
    {param($c) $c.services.app.volumes[4].read_only=$false},
    {param($c) $c.services.app.volumes[5].read_only=$true},
    {param($c) $c.services.app.volumes[0].bind.create_host_path=$true},
    {param($c) $c.services.app.volumes[0].bind.propagation='rshared'},
    {param($c) $c.services.web.volumes[0].source='C:/RowadHardeningFixture/secrets'},
    {param($c) $c.services.app.env_file[0].path='C:/outside.env'},
    {param($c) $c.secrets.postgres_admin_password.file='C:/outside.txt'},
    {param($c) $c.services.'db-volume-init'.entrypoint=@('chown','-R','999:999','/var/lib/postgresql/data')},
    {param($c) $c.services.'db-volume-init'.cap_add+=@('DAC_OVERRIDE')},
    {param($c) $c.services.'db-volume-init'.command=@('sh','-c','true')},
    {param($c) $c.services.'db-volume-init'.restart='always'},
    {param($c) $c.services.'db-volume-init'.network_mode='host'},
    {param($c) $c.services.db.ports=@(@{target=5432;published='5432'})},
    {param($c) $c.services.web.ports[0].host_ip='0.0.0.0'},
    {param($c) $c.volumes.rowad_pgdata.external=$false},
    {param($c) $c.networks.database.internal=$false},
    {param($c) $c.services.app.image='rowad/app:latest'},
    {param($c) $c.services.web.init=$false}
)
foreach ($mutation in $mutations) {
    $changed=$fixture | ConvertFrom-Json -AsHashtable
    & $mutation $changed
    Reject { Assert-RowadComposeHardening $changed 'C:\RowadHardeningFixture' } 'Container hardening:'
}
Write-Output "PASS rendered Compose fixture and $($mutations.Count) security regressions, including recursive chown, privilege/mount/port/limit weakening."
$dry=& (Join-Path $repo 'deployment/scripts/Invoke-MaintenanceTool.ps1') -Operation Versions `
    -ImageReference ('rowad/maintenance@sha256:'+('a'*64)) -DryRun
$expected=@(Get-RowadMaintenanceIsolationArguments)+@('--network','none',('rowad/maintenance@sha256:'+('a'*64)),'versions')
Assert (($dry.DockerArguments -join '|') -ceq ($expected -join '|')) 'Maintenance runner actually uses the shared isolated arguments.'
Assert ($dry.BindMountCount -eq 0 -and $dry.Network -eq 'none') 'Version probe mounts no host paths and uses no network.'
Reject { Assert-RowadHardeningMountPath 'C:\OneDrive\repo' } 'non-cloud'
Reject { Assert-RowadHardeningMountPath 'C:\repo,readonly' } 'mount-option'
$parent=[IO.Path]::GetTempPath().TrimEnd('\')
$root=Join-Path $parent ('rowad-hardening-path-tests-'+[guid]::NewGuid().ToString('N'))
try {
    [void](New-Item -ItemType Directory -Path $root)
    $link=Join-Path $root 'junction'
    [void](New-Item -ItemType Junction -Path $link -Target $root)
    Reject { Assert-RowadHardeningMountPath (Join-Path $link 'absent') } 'reparse point'
    Remove-Item -LiteralPath $link -Force
} finally {
    $resolved=[IO.Path]::GetFullPath($root)
    if ($resolved.StartsWith($parent+'\rowad-hardening-path-tests-',[StringComparison]::OrdinalIgnoreCase) -and (Test-Path -LiteralPath $resolved)) {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
Write-Output 'PASS maintenance argument/rotation guard and unsafe cloud/delimiter/junction mount rejection. No Docker or production files used.'
