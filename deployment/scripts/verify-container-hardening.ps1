#Requires -Version 7.3
[CmdletBinding()]
param([switch] $RunDocker,[string] $EvidencePath='',[string] $FixturePath='')
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'Packaging-Contract.ps1')
. (Join-Path $PSScriptRoot 'Offline-Images.ps1')
. (Join-Path $PSScriptRoot 'Production-Configuration.ps1')
. (Join-Path $PSScriptRoot 'Container-Hardening.ps1')
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$docker=Find-RowadOfflineDocker
$id=[guid]::NewGuid().ToString('N')
$project='rowad-117-'+$id
$volume=$project+'-pgdata'
$parent=[IO.Path]::GetTempPath().TrimEnd('\')
$scratch=Join-Path $parent $project
$containers=[Collections.Generic.List[string]]::new()
$volumeCreated=$false
$report=@{instruction=117;observedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');sourceComposeSha256=Get-RowadPackagingHash (Join-Path $repo 'deployment/compose.yaml')
    state='CONFIGURATION_VERIFIED';productionTouched=$false;currentReleaseQualified=$false;runtimeChecks=@()}
$report.sourceFiles=@(@('deployment/compose.yaml','backend/Dockerfile','deployment/web.Dockerfile','deployment/maintenance.Dockerfile',
    'deployment/scripts/Container-Hardening.ps1','deployment/scripts/verify-container-hardening.ps1',
    'deployment/scripts/Invoke-MaintenanceTool.ps1','deployment/scripts/Backup-SnapshotHealth.ps1',
    'deployment/scripts/Restore-Host.ps1','deployment/scripts/Restore-RuntimeStage.ps1') | ForEach-Object {
        @{path=$_;sha256=Get-RowadPackagingHash (Join-Path $repo $_)}
    })
function Docker([string[]] $Arguments,[int] $Seconds=90,[AllowNull()] [string] $InputText=$null) {
    return Invoke-RowadPackagingCommand $docker $Arguments $Seconds $InputText
}
function Own-Container([string] $Name) {
    $containers.Add($Name)
    return @('--name',$Name,'--label',"rowad.verification.117=$id")
}
try {
    [void](New-Item -ItemType Directory -Path $scratch)
    $hostRoot=Join-Path $scratch 'host'
    [void](New-Item -ItemType Directory -Path (Join-Path $hostRoot 'secrets') -Force)
    # Dummy input only. Never read protected production env/secrets.
    [IO.File]::WriteAllText((Join-Path $hostRoot 'secrets/app.env'),"ROWAD_DB_MIGRATION_PASSWORD=DISPOSABLE_FIXTURE_ONLY`n")
    $maps=Get-RowadProductionConfigurationMaps $repo $hostRoot @(
        @{service='app';pinnedReference=('rowad/app@sha256:'+('1'*64))},@{service='web';pinnedReference=('rowad/web@sha256:'+('2'*64))})
    $envFile=Join-Path $scratch 'production.env'
    [IO.File]::WriteAllText($envFile,(ConvertTo-RowadConfigurationEnv $maps.compose))
    $compose=@('compose','-p',$project,'--env-file',$envFile,'-f',(Join-Path $repo 'deployment/compose.yaml'))
    $config=(Docker ($compose+@('config','--format','json','--no-env-resolution'))) | ConvertFrom-Json -AsHashtable
    $report.services=@(Assert-RowadComposeHardening $config $hostRoot)
    Assert-RowadImageUserSources $repo
    if ($FixturePath) {
        if (Test-Path -LiteralPath $FixturePath) { throw 'Fixture file exists; use a new path.' }
        $fixture=$config | ConvertTo-Json -Depth 20 | ConvertFrom-Json -AsHashtable
        $fixture.name='rowad-hardening-fixture'
        $prefix=$hostRoot.Replace('\','/').TrimEnd('/')
        foreach ($role in $fixture.services.Values) {
            foreach ($mount in $role.volumes) {
                if ($mount.type -eq 'bind') { $mount.source='C:/RowadHardeningFixture'+$mount.source.Replace('\','/').Substring($prefix.Length) }
            }
        }
        $fixture.services.app.env_file[0].path='C:/RowadHardeningFixture/secrets/app.env'
        $fixture.secrets.postgres_admin_password.file='C:/RowadHardeningFixture/secrets/postgres-admin-password.txt'
        foreach ($net in $fixture.networks.Keys) { $fixture.networks[$net].name='rowad-hardening-fixture_'+$net }
        $null=Assert-RowadComposeHardening $fixture 'C:\RowadHardeningFixture'
        [IO.File]::WriteAllText([IO.Path]::GetFullPath($FixturePath),($fixture | ConvertTo-Json -Depth 20)+"`n",[Text.UTF8Encoding]::new($false))
    }
    Write-Output 'PASS rendered production Compose restrictions and canonical image users (dummy env; no production files read).'
    if ($RunDocker) {
        $info=(Docker @('info','--format','{{json .}}')) | ConvertFrom-Json -AsHashtable
        Assert-RowadHardening ($info.OSType -ceq 'linux' -and $info.Architecture -in @('x86_64','amd64')) 'Runtime verification requires Linux amd64 Docker.'
        $image=[string]$config.services.db.image
        $imageInfo=@((Docker @('image','inspect',$image)) | ConvertFrom-Json -AsHashtable)
        Assert-RowadHardening ($imageInfo.Count -eq 1 -and $imageInfo[0].Os -ceq 'linux' -and $imageInfo[0].Architecture -ceq 'amd64') 'Pinned database image must already be loaded; no pull is permitted.'
        $report.engineId=$info.ID; $report.databaseImageId=$imageInfo[0].Id; $report.databaseImageReference=$image
        # Only the explicitly created UUID volume can be initialized or removed.
        $null=Docker @('volume','create','--label',"rowad.verification.117=$id",$volume)
        $volumeCreated=$true
        $mount="type=volume,source=$volume,target=/var/lib/postgresql/data,volume-nocopy"
        $base=@('run','--pull','never','--platform','linux/amd64','--network','none','--read-only','--cap-drop','ALL',
            '--security-opt','no-new-privileges:true','--memory','64m','--pids-limit','16',
            '--log-driver','json-file','--log-opt','max-size=10m','--log-opt','max-file=3')
        $override=Join-Path $scratch 'isolated.compose.json'
        [IO.File]::WriteAllText($override,(@{volumes=@{rowad_pgdata=@{name=$volume;external=$true}}} | ConvertTo-Json -Depth 5))
        $isolated=$compose+@('-f',$override)
        $isolatedConfig=(Docker ($isolated+@('config','--format','json','--no-env-resolution'))) | ConvertFrom-Json -AsHashtable
        $null=Assert-RowadComposeHardening $isolatedConfig $hostRoot $volume
        function Initializer([string] $Suffix) {
            $name=$project+'-init-'+$Suffix; $containers.Add($name)
            $null=Docker ($isolated+@('run','--no-deps','--pull','never','--name',$name,'--label',"rowad.verification.117=$id",'db-volume-init'))
            $inspection=@((Docker @('inspect',$name)) | ConvertFrom-Json -AsHashtable)[0]
            Assert-RowadHardening ($inspection.State.ExitCode -eq 0 -and $inspection.Config.User -ceq '0:0' -and
                ($inspection.Config.Entrypoint -join '|') -ceq 'chown|999:999|/var/lib/postgresql/data' -and
                $inspection.HostConfig.ReadonlyRootfs -eq $true -and (($inspection.HostConfig.CapAdd -replace '^CAP_','') -join '|') -ceq 'CHOWN' -and
                ($inspection.HostConfig.CapDrop -join '|') -ceq 'ALL' -and $inspection.HostConfig.NetworkMode -ceq 'none' -and
                ($inspection.HostConfig.SecurityOpt -join '|') -ceq 'no-new-privileges:true' -and -not $inspection.HostConfig.Privileged -and
                $inspection.HostConfig.Memory -eq 64MB -and $inspection.HostConfig.PidsLimit -eq 16 -and
                $inspection.HostConfig.LogConfig.Config['max-size'] -ceq '10m' -and $inspection.HostConfig.LogConfig.Config['max-file'] -ceq '3' -and
                @($inspection.Mounts).Count -eq 1 -and $inspection.Mounts[0].Name -ceq $volume) 'Actual initializer differs from its restricted Compose definition.'
        }
        Initializer 'fresh'
        $rootState=(Docker ($base+(Own-Container ($project+'-fresh-stat'))+@('--user','999:999','--mount',$mount,'--entrypoint','sh',$image,'-ec',
            'stat -c "%u:%g:%a" /var/lib/postgresql/data; test -z "$(find /var/lib/postgresql/data -mindepth 1 -print -quit)"'))).Trim()
        Assert-RowadHardening ($rootState -ceq '999:999:755') 'Fresh volume root ownership/mode/content differs.'
        # Root/capabilities here are fixture construction only, never a service policy.
        $seed=@'
mkdir -p /var/lib/postgresql/data/existing/private
printf 'business fixture bytes\n' > /var/lib/postgresql/data/existing/invoice.bin
printf 'private fixture bytes\n' > /var/lib/postgresql/data/existing/private/receipt.bin
chown 1234:2345 /var/lib/postgresql/data/existing /var/lib/postgresql/data/existing/invoice.bin
chown 321:654 /var/lib/postgresql/data/existing/private /var/lib/postgresql/data/existing/private/receipt.bin
chmod 0710 /var/lib/postgresql/data/existing
chmod 0640 /var/lib/postgresql/data/existing/invoice.bin
chmod 0000 /var/lib/postgresql/data/existing/private
chmod 0400 /var/lib/postgresql/data/existing/private/receipt.bin
ln /var/lib/postgresql/data/existing/invoice.bin /var/lib/postgresql/data/invoice-hardlink
ln -s /outside/must-not-follow /var/lib/postgresql/data/business-symlink
chown 0:0 /var/lib/postgresql/data
chmod 0700 /var/lib/postgresql/data
'@
        $null=Docker ($base+(Own-Container ($project+'-seed'))+@('--user','0:0','--cap-add','CHOWN','--cap-add','FOWNER','--cap-add','DAC_OVERRIDE',
            '--mount',$mount,'--entrypoint','sh',$image,'-ec',$seed))
        $snapshot=@'
cd /var/lib/postgresql/data
find . -mindepth 1 -printf '%P|%u|%g|%m|%s|%T@|%C@|%i|%l\n' | LC_ALL=C sort
sha256sum existing/invoice.bin existing/private/receipt.bin invoice-hardlink
'@
        function Snapshot([string] $Suffix) {
            return Docker ($base+(Own-Container ($project+'-snapshot-'+$Suffix))+@('--user','0:0','--cap-add','DAC_READ_SEARCH',
                '--mount',($mount+',readonly'),'--entrypoint','sh',$image,'-ec',$snapshot))
        }
        $before=Snapshot 'before'
        Initializer 'existing'
        $after=Snapshot 'after'
        $repairedRoot=(Docker ($base+(Own-Container ($project+'-existing-stat'))+@('--user','999:999','--mount',($mount+',readonly'),
            '--entrypoint','stat',$image,'-c','%u:%g:%a','/var/lib/postgresql/data'))).Trim()
        Assert-RowadHardening ($repairedRoot -ceq '999:999:700') 'Existing volume root ownership/mode differs after repair.'
        Initializer 'repeat'
        $again=Snapshot 'repeat'
        Assert-RowadHardening ($before -ceq $after -and $before -ceq $again) 'Initializer changed existing business file bytes or metadata.'
        $report.runtimeChecks+=@{name='exact-compose-volume-initializer';state='PASS';freshRoot='999:999:755';existingRootBefore='0:0:700';existingRootAfter=$repairedRoot
            descendantsUnchanged=$true;repeatedRunUnchanged=$true;compared='UID/GID/mode/size/mtime/ctime/inode/symlink-target plus SHA-256 of fixture files';recursiveChown=$false}
        Write-Output 'PASS exact Compose initializer: fresh root owner, restricted CHOWN-only task, existing business bytes/ownership/modes/timestamps/links unchanged on two runs.'
        foreach ($role in @('db','app','web','maintenance')) {
            $name=$project+'-probe-'+$role
            if ($role -eq 'maintenance') {
                $args=@(Get-RowadMaintenanceIsolationArguments | Select-Object -Skip 1 | Where-Object { $_ -ne '--rm' })
            } else {
                $definition=$config.services[$role]
                $args=@('--pull','never','--read-only','--init','--cap-drop','ALL','--security-opt','no-new-privileges:true',
                    '--user',$definition.user,'--memory',[string]$definition.mem_limit,'--pids-limit',[string]$definition.pids_limit,
                    '--log-driver','json-file','--log-opt','max-size=10m','--log-opt','max-file=3')
                foreach ($fs in $definition.tmpfs) { $args+=@('--tmpfs',$fs) }
            }
            $expectedUid=@{db=999;app=10001;web=101;maintenance=10002}[$role]
            $expectedMemory=@{db=768MB;app=1792MB;web=128MB;maintenance=256MB}[$role]
            $expectedPids=@{db=128;app=256;web=64;maintenance=64}[$role]
            $expectedTmp=@{db=64MB;app=256MB;web=16MB;maintenance=64MB}[$role]
            $probe=@'
test "$(id -u)" = "$1"
grep -Eq '^NoNewPrivs:[[:space:]]+1$' /proc/self/status
grep -Eq '^CapEff:[[:space:]]+0000000000000000$' /proc/self/status
grep -Eq '^CapBnd:[[:space:]]+0000000000000000$' /proc/self/status
grep -Eq '^Seccomp:[[:space:]]+2$' /proc/self/status
if touch /rowad-root-write-probe 2>/dev/null; then exit 20; fi
awk '$2=="/" { print $4 }' /proc/mounts | grep -Eq '(^|,)ro(,|$)'
grep -Eq ' /var/lib/postgresql/data [^ ]+ ro[, ]' /proc/mounts
if touch /var/lib/postgresql/data/mount-write-probe 2>/dev/null; then exit 21; fi
test "$(cat /sys/fs/cgroup/memory.max)" = "$2"
test "$(cat /sys/fs/cgroup/pids.max)" = "$3"
test "$(df -B1 --output=size /tmp | tail -n 1 | tr -d ' ')" = "$4"
grep -Eq ' /tmp tmpfs [^ ]*nosuid[^ ]*nodev' /proc/mounts
printf probe > /tmp/write-probe
test "$(cat /tmp/write-probe)" = probe
rm /tmp/write-probe
printf 'kernel isolation passed\n'
'@
            $output=Docker (@('run')+$args+(Own-Container $name)+@('--network','none','--mount',($mount+',readonly'),'--entrypoint','sh',$image,'-ec',$probe,'probe',[string]$expectedUid,
                [string]$expectedMemory,[string]$expectedPids,[string]$expectedTmp))
            Assert-RowadHardening ($output.Trim() -ceq 'kernel isolation passed') "$role kernel probe failed."
            $inspection=@((Docker @('inspect',$name)) | ConvertFrom-Json -AsHashtable)[0]
            Assert-RowadHardening ($inspection.HostConfig.LogConfig.Type -ceq 'json-file' -and $inspection.HostConfig.LogConfig.Config['max-size'] -ceq '10m' -and
                $inspection.HostConfig.LogConfig.Config['max-file'] -ceq '3' -and @($inspection.Mounts).Count -eq 1 -and
                $inspection.Mounts[0].Type -ceq 'volume' -and $inspection.Mounts[0].Name -ceq $volume -and -not $inspection.Mounts[0].RW) "$role logging or probe isolation changed."
            $report.runtimeChecks+=@{name="$role-kernel-isolation";state='PASS';uid=$expectedUid;readOnlyRootEnforced=$true;noNewPrivileges=1;effectiveAndBoundingCapabilities='0'
                seccompMode=2;memoryMax=$expectedMemory;pidsMax=$expectedPids;tmpBytes=$expectedTmp;logRotationInspected=$true;readOnlySampleVolumeEnforced=$true
                workloadImage='pinned postgres used only for OS policy probe; current app/web/maintenance workload not qualified'}
        }
        $report.state='CONFIGURATION_AND_DISPOSABLE_KERNEL_TESTS_PASSED'
        Write-Output 'PASS Linux UID/capability/no-new-privileges/seccomp, read-only root, writable bounded tmpfs, cgroup memory/PID and configured log rotation for all four user profiles.'
    }
} finally {
    foreach ($name in $containers) {
        $present=(Docker @('ps','-aq','--filter',"name=^/$name$" )).Trim()
        if ($present) {
            $label=(Docker @('inspect','--format','{{ index .Config.Labels "rowad.verification.117" }}',$name)).Trim()
            Assert-RowadHardening ($name.StartsWith($project+'-',[StringComparison]::Ordinal) -and $label -ceq $id) 'Cleanup container identity changed; manual cleanup required.'
            $null=Docker @('rm','-fv',$name)
        }
    }
    if ($volumeCreated) {
        $label=(Docker @('volume','inspect','--format','{{ index .Labels "rowad.verification.117" }}',$volume)).Trim()
        Assert-RowadHardening ($volume -ceq ($project+'-pgdata') -and $label -ceq $id) 'Cleanup volume identity changed; manual cleanup required.'
        $null=Docker @('volume','rm',$volume)
    }
    $resolved=[IO.Path]::GetFullPath($scratch)
    if ($resolved -ceq (Join-Path $parent $project) -and $project -cmatch '^rowad-117-[a-f0-9]{32}$' -and (Test-Path -LiteralPath $resolved)) {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
$report.cleanupVerified=$true
if ($EvidencePath) {
    if (Test-Path -LiteralPath $EvidencePath) { throw 'Evidence file exists; use a new path.' }
    [IO.File]::WriteAllText([IO.Path]::GetFullPath($EvidencePath),($report | ConvertTo-Json -Depth 12)+"`n",[Text.UTF8Encoding]::new($false))
}
Write-Output "$($report.state); disposable resources removed; no production data or credentials used."
