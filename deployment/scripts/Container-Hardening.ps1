# Functions only. Accept Compose's normalized JSON, never parse YAML by hand.
Set-StrictMode -Version Latest

function Assert-RowadHardening([bool] $Condition,[string] $Message) {
    if (-not $Condition) { throw "Container hardening: $Message" }
}

function Get-RowadMaintenanceIsolationArguments {
    return @('run','--rm','--pull','never','--read-only','--init',
        '--cap-drop','ALL','--security-opt','no-new-privileges','--user','10002:10002',
        '--memory','256m','--memory-swap','256m','--cpus','0.50','--pids-limit','64',
        '--log-driver','json-file','--log-opt','max-size=10m','--log-opt','max-file=3',
        '--tmpfs','/tmp:rw,nosuid,nodev,size=64m,uid=10002,gid=10002,mode=0700')
}

function Assert-RowadHardeningMountPath([string] $Path) {
    Assert-RowadHardening ([IO.Path]::IsPathFullyQualified($Path) -and $Path -match '^[A-Za-z]:\\' -and
        $Path -notmatch '(?i)(onedrive|dropbox|google drive|icloud)' -and $Path -notmatch '[,\x00-\x1f]') 'Mount path must be absolute, local and non-cloud without mount-option delimiters.'
    $full=[IO.Path]::GetFullPath($Path)
    $cursor=$full
    while ($cursor) {
        Assert-RowadHardening (-not ((Test-Path -LiteralPath $cursor) -and
            ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint))) 'Mount path traverses a reparse point.'
        $cursor=Split-Path -Parent $cursor
    }
    return $full
}

function Assert-RowadComposeHardening($Config,[string] $HostRoot,[string] $VolumeName='rowad_pgdata') {
    $users=@{db='999:999';app='10001:10001';web='101:101';'db-volume-init'='0:0'}
    $memory=@{db=768MB;app=1792MB;web=128MB;'db-volume-init'=64MB}
    $pids=@{db=128;app=256;web=64;'db-volume-init'=16}
    $tmpfs=@{db=@('/tmp:rw,nosuid,nodev,size=64m','/var/run/postgresql:rw,nosuid,nodev,size=16m,uid=999,gid=999,mode=0770')
        app=@('/tmp:rw,nosuid,nodev,size=256m,uid=10001,gid=10001,mode=0700')
        web=@('/tmp:rw,nosuid,nodev,size=16m,uid=101,gid=101,mode=0700','/var/cache/nginx:rw,nosuid,nodev,size=32m,uid=101,gid=101,mode=0700','/var/run:rw,nosuid,nodev,size=8m,uid=101,gid=101,mode=0700')
        'db-volume-init'=@()}
    Assert-RowadHardening ($Config.services.Count -eq 4 -and @($Config.services.Keys | Where-Object { -not $users.ContainsKey($_) }).Count -eq 0) 'Unexpected services.'
    $root=[IO.Path]::GetFullPath($HostRoot).Replace('\','/').TrimEnd('/')
    $mounts=@{
        db=,@('volume','rowad_pgdata','/var/lib/postgresql/data',$false)
        'db-volume-init'=,@('volume','rowad_pgdata','/var/lib/postgresql/data',$false)
        app=@(@('bind',"$root/uploads",'/var/lib/rowad/uploads',$false),
            @('bind',"$root/reports-temp",'/var/lib/rowad/reports-temp',$false),
            @('bind',"$root/config/upload-policy.properties",'/etc/rowad/upload-policy.properties',$true),
            @('bind',"$root/config/approved-logos.txt",'/etc/rowad/approved-logos.txt',$true),
            @('bind',"$root/status",'/var/lib/rowad/status',$true),
            @('bind',"$root/backup-commands",'/var/lib/rowad/backup-commands',$false),
            @('bind',"$root/logs",'/var/log/rowad',$false))
        web=,@('bind',"$root/secrets/tls-server",'/etc/rowad/tls',$true)
    }
    $result=[Collections.Generic.List[object]]::new()
    foreach ($role in $users.Keys | Sort-Object) {
        $service=$Config.services[$role]
        Assert-RowadHardening ($service.user -ceq $users[$role]) "$role user changed."
        Assert-RowadHardening ($service.read_only -eq $true) "$role root is writable."
        Assert-RowadHardening (@($service.cap_drop).Count -eq 1 -and $service.cap_drop[0] -ceq 'ALL') "$role must drop ALL capabilities."
        $added=@(if ($service.ContainsKey('cap_add')) { $service.cap_add })
        Assert-RowadHardening ($(if ($role -eq 'db-volume-init') { $added.Count -eq 1 -and $added[0] -ceq 'CHOWN' } else { $added.Count -eq 0 })) "$role has an unexpected capability."
        Assert-RowadHardening (@($service.security_opt).Count -eq 1 -and $service.security_opt[0] -ceq 'no-new-privileges:true') "$role privilege escalation policy changed."
        foreach ($forbidden in @('build','privileged','devices','device_cgroup_rules','pid','ipc','uts','userns_mode','sysctls','volumes_from','group_add','configs','develop','gpus','use_api_socket','post_start','pre_stop')) {
            Assert-RowadHardening (-not $service.ContainsKey($forbidden)) "$role adds forbidden option $forbidden."
        }
        Assert-RowadHardening ($service.platform -ceq 'linux/amd64' -and $service.pull_policy -ceq 'never' -and
            $service.image -cmatch '^[a-z0-9/.:_-]+@sha256:[a-f0-9]{64}$') "$role must use a pinned local Linux/amd64 image."
        Assert-RowadHardening ([long]$service.mem_limit -eq $memory[$role] -and [long]$service.pids_limit -eq $pids[$role]) "$role memory/process limits changed."
        Assert-RowadHardening ($service.logging.driver -ceq 'json-file' -and $service.logging.options.Count -eq 2 -and
            $service.logging.options['max-size'] -ceq '10m' -and $service.logging.options['max-file'] -ceq '3') "$role log rotation changed."
        $actualTmpfs=@(if ($service.ContainsKey('tmpfs')) { $service.tmpfs })
        Assert-RowadHardening (@(Compare-Object $tmpfs[$role] $actualTmpfs).Count -eq 0) "$role tmpfs bounds/options changed."
        Assert-RowadHardening (@($service.volumes).Count -eq $mounts[$role].Count) "$role has unexpected mounts."
        foreach ($expected in $mounts[$role]) {
            $actual=@($service.volumes | Where-Object target -CEQ $expected[2])
            Assert-RowadHardening ($actual.Count -eq 1 -and $actual[0].type -ceq $expected[0] -and
                $actual[0].source.Replace('\','/') -ceq $expected[1] -and ($actual[0].ContainsKey('read_only') -and [bool]$actual[0].read_only) -eq $expected[3]) "$role mount source/target/permissions changed."
            if ($expected[0] -eq 'volume') { Assert-RowadHardening ($actual[0].volume.Count -eq 1 -and $actual[0].volume.nocopy -eq $true) "$role changes database volume options." }
            else { Assert-RowadHardening ($actual[0].bind.Count -eq 1 -and $actual[0].bind.create_host_path -eq $false) "$role may create/propagate an unreviewed host mount path." }
        }
        if ($role -eq 'db-volume-init') {
            Assert-RowadHardening (($service.entrypoint -join '|') -ceq 'chown|999:999|/var/lib/postgresql/data' -and
                ($null -eq $service['command'] -or @($service.command).Count -eq 0)) 'Initializer must chown only the volume root, without recursive flags or a shell.'
            Assert-RowadHardening ($service.network_mode -ceq 'none' -and $service.restart -ceq 'no' -and
                -not $service.ContainsKey('ports') -and -not $service.ContainsKey('networks') -and -not $service.ContainsKey('secrets')) 'Initializer must be a one-shot offline task with only its volume.'
        } else {
            Assert-RowadHardening ($service.init -eq $true -and $service.restart -ceq 'unless-stopped' -and
                $null -eq $service['entrypoint'] -and ($role -eq 'db' -or $null -eq $service['command'])) "$role process lifecycle/entrypoint changed."
            $expectedNetworks=if ($role -eq 'db') { @('database') } elseif ($role -eq 'app') { @('application','database') } else { @('application') }
            Assert-RowadHardening (-not $service.ContainsKey('network_mode') -and
                @(Compare-Object $expectedNetworks @($service.networks.Keys)).Count -eq 0) "$role network isolation changed."
            if ($role -ne 'web') { Assert-RowadHardening (-not $service.ContainsKey('ports')) "$role publishes a host port." }
            else { Assert-RowadHardening (@($service.ports).Count -eq 1 -and $service.ports[0].target -eq 8443 -and
                [string]$service.ports[0].published -ceq '443' -and $service.ports[0].host_ip -ceq '192.168.1.3' -and
                $service.ports[0].protocol -ceq 'tcp') 'Web listener is not the single reserved LAN HTTPS port.' }
        }
        $secrets=@(if ($service.ContainsKey('secrets')) { $service.secrets })
        Assert-RowadHardening ($(if ($role -eq 'db') { $secrets.Count -eq 1 -and $secrets[0].source -ceq 'postgres_admin_password' } else { $secrets.Count -eq 0 })) "$role gains an unexpected secret mount."
        $result.Add(@{service=$role;user=$users[$role];readOnlyRoot=$true;capabilities=@(if ($role -eq 'db-volume-init') { 'CHOWN' })
            noNewPrivileges=$true;memoryBytes=$memory[$role];pidsLimit=$pids[$role];tmpfs=@($tmpfs[$role]);logRotation='json-file 10m x 3';mountCount=$mounts[$role].Count})
    }
    Assert-RowadHardening ($Config.networks.Count -eq 2 -and $Config.networks.database.internal -eq $true) 'Database network must be internal.'
    Assert-RowadHardening ($Config.volumes.Count -eq 1 -and $Config.volumes.rowad_pgdata.name -ceq $VolumeName -and
        $Config.volumes.rowad_pgdata.external -eq $true) 'Database volume must be the explicit external volume.'
    Assert-RowadHardening ($Config.services.db.image -ceq $Config.services.'db-volume-init'.image -and
        $Config.services.db.depends_on.'db-volume-init'.condition -ceq 'service_completed_successfully') 'Database must wait for the initializer using the same pinned image.'
    Assert-RowadHardening (@($Config.services.app.env_file).Count -eq 1 -and
        $Config.services.app.env_file[0].path.Replace('\','/') -ceq "$root/secrets/app.env" -and
        (-not $Config.services.app.env_file[0].ContainsKey('required') -or $Config.services.app.env_file[0].required -eq $true)) 'App must load only its protected environment file.'
    Assert-RowadHardening ($Config.secrets.Count -eq 1 -and $Config.secrets.postgres_admin_password.file.Replace('\','/') -ceq
        "$root/secrets/postgres-admin-password.txt") 'Database secret source changed.'
    Assert-RowadHardening ([long]$Config.services.app.shm_size -eq 256MB) 'Browser shared memory bound changed.'
    return @($result)
}

function Assert-RowadImageUserSources([string] $Repo) {
    foreach ($pair in @(@('backend/Dockerfile','10001:10001'),@('deployment/web.Dockerfile','101:101'),@('deployment/maintenance.Dockerfile','10002:10002'))) {
        $source=[IO.File]::ReadAllText((Join-Path $Repo $pair[0]))
        $users=@([regex]::Matches($source,'(?m)^USER ([^\r\n]+)\r?$'))
        Assert-RowadHardening ($users.Count -eq 1 -and $users[0].Groups[1].Value -ceq $pair[1]) "Image default user changed: $($pair[0])"
    }
}
