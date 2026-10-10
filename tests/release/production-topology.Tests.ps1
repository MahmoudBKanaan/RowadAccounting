[CmdletBinding()]
param([string]$ResultPath, [string]$DockerPath)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
if (-not $DockerPath) {
    $cli = Get-Command docker -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    $DockerPath = if ($cli) { $cli.Source } else { 'C:\Program Files\Docker\Docker\resources\bin\docker.exe' }
}
if (-not (Test-Path -LiteralPath $DockerPath -PathType Leaf)) { throw 'Docker CLI with Compose is required; no engine or running containers are needed.' }
$root = Join-Path 'C:\RowadBuildCache\disposable\production-topology' ([guid]::NewGuid().ToString('N'))
$walk=$root
while($walk){if((Test-Path -LiteralPath $walk) -and ((Get-Item -LiteralPath $walk -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked topology fixture path refused.'};$walk=[IO.Path]::GetDirectoryName($walk)}
New-Item -ItemType Directory -Path $root | Out-Null
$sources = @('deployment/compose.yaml', 'deployment/nginx/production.conf',
    'deployment/maintenance.Dockerfile', 'deployment/maintenance-entrypoint.sh',
    'deployment/scripts/Invoke-MaintenanceTool.ps1', 'deployment/scripts/start.ps1',
    'deployment/scripts/setup.ps1', 'deployment/scripts/package-release.ps1')
function Hash($path) { (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() }
$before = @($sources | ForEach-Object { @{path=$_; sha256=Hash (Join-Path $repo $_)} })
$record = @{schemaVersion=1; instruction=113; result='RUNNING'; scope='SOURCE_AND_COMPOSE_CONFIG_ONLY';
    startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o'); fixtureRoot=$root; source=$before;
    checks=@(); commands=@(); productionTouched=$false; launchApproved=$false;
    installedHostAcceptance='NOT RUN'; offlineRuntimeAcceptance='NOT RUN'}
$checks = [Collections.Generic.List[object]]::new()
function Require([bool]$ok, [string]$message) { if (-not $ok) { throw $message } }
function Check([string]$name, [scriptblock]$action) {
    & $action
    $checks.Add(@{name=$name; result='PASS'})
    Write-Output "PASS $name"
}
function Assert-Topology([hashtable]$model) {
    Require ($model.name -eq 'rowad') 'Production project must be rowad.'
    Require (@($model.services.Keys).Count -eq 4 -and
        -not @(Compare-Object @('db','app','web','db-volume-init') @($model.services.Keys)).Count) 'Exactly four production services required.'
    Require (@($model.networks.Keys).Count -eq 2 -and $model.networks.database.internal -eq $true) 'Private database and application networks required.'
    foreach ($name in @('db','app','web','db-volume-init')) {
        $s = $model.services[$name]
        Require ($s.pull_policy -eq 'never' -and -not $s.ContainsKey('build')) "$name must use offline images without runtime builds."
        Require ($s.image -match '@sha256:[a-f0-9]{64}$' -and $s.platform -eq 'linux/amd64') "$name must use a pinned linux/amd64 image."
        Require ($s.read_only -eq $true -and -not $s.privileged) "$name must have a read-only unprivileged root."
        Require (-not ($s | ConvertTo-Json -Depth 15 | Select-String -Pattern 'docker\.sock|npipe:|network_mode.*host')) 'Host networking or Docker socket is forbidden.'
        if ($name -ne 'web') { Require (-not $s.ports) "$name must not publish ports." }
    }
    $db=$model.services.db; $app=$model.services.app; $web=$model.services.web; $init=$model.services['db-volume-init']
    Require ($db.image -match '^postgres:17\.11-bookworm@sha256:') 'Production PostgreSQL image changed.'
    # Validate the complete argument list, not mere presence: a later -c or -F
    # must never turn an apparently durable configuration into an unsafe one.
    $command=@($db.command)
    Require ($null -eq $db.entrypoint -and $command.Count -ge 7 -and $command[0] -ceq 'postgres' -and
        ($command.Count % 2) -eq 1) 'PostgreSQL must use its image entrypoint and explicit postgres -c arguments.'
    $settings=@{}
    for ($i=1; $i -lt $command.Count; $i+=2) {
        Require ($command[$i] -ceq '-c' -and $command[$i+1] -cmatch '^([a-z_]+)=(.+)$') 'Unexpected PostgreSQL argument; durability requires review.'
        $key=$Matches[1]; $value=$Matches[2]
        Require (-not $settings.ContainsKey($key)) "Duplicate PostgreSQL setting: $key"
        $settings[$key]=$value
    }
    foreach ($key in @('fsync','synchronous_commit','full_page_writes')) {
        Require ($settings[$key] -ceq 'on') "Production durability requires $key=on."
    }
    Require (@($db.networks.Keys).Count -eq 1 -and $db.networks.ContainsKey('database')) 'PostgreSQL must use only the database network.'
    Require (@($app.networks.Keys).Count -eq 2 -and $app.networks.ContainsKey('database') -and $app.networks.ContainsKey('application')) 'Backend must bridge the application and database networks.'
    Require (@($web.networks.Keys).Count -eq 1 -and $web.networks.ContainsKey('application')) 'Web must not join the database network.'
    Require ($app.environment.SPRING_PROFILES_ACTIVE -eq 'prod' -and $app.environment.ROWAD_DB_URL -eq 'jdbc:postgresql://db:5432/rowad') 'Backend must use prod and the private database.'
    Require (@($web.ports).Count -eq 1 -and [string]$web.ports[0].published -eq '443' -and
        $web.ports[0].target -eq 8443 -and $web.ports[0].host_ip -eq '192.168.1.3') 'Only the configured LAN HTTPS entry point may be published.'
    Require ($init.restart -eq 'no' -and $init.network_mode -eq 'none' -and $init.image -eq $db.image -and
        ($init.entrypoint -join ' ') -eq 'chown 999:999 /var/lib/postgresql/data') 'Initializer must remain a one-shot ownership operation.'
    Require ($db.depends_on['db-volume-init'].condition -eq 'service_completed_successfully' -and
        $app.depends_on.db.condition -eq 'service_healthy' -and $web.depends_on.app.condition -eq 'service_healthy') 'Production startup dependencies changed.'
    Require ($model.volumes.rowad_pgdata.external -eq $true -and $model.volumes.rowad_pgdata.name -eq 'rowad_pgdata') 'Persistent external production volume required.'
    foreach ($s in @($db,$init)) {
        $mount=@($s.volumes | Where-Object target -eq '/var/lib/postgresql/data')
        Require ($mount.Count -eq 1 -and $mount[0].type -eq 'volume' -and $mount[0].source -eq 'rowad_pgdata' -and $mount[0].volume.nocopy -eq $true) 'Database and initializer must share the persistent production volume.'
    }
}
$envNames=@('ROWAD_APP_REPOSITORY','ROWAD_APP_DIGEST','ROWAD_WEB_REPOSITORY','ROWAD_WEB_DIGEST',
    'ROWAD_APP_ENV_FILE','ROWAD_HOST_UPLOAD_ROOT','ROWAD_HOST_REPORT_TEMP_ROOT','ROWAD_CONFIG_ROOT',
    'ROWAD_HOST_STATUS_ROOT','ROWAD_HOST_BACKUP_COMMAND_ROOT','ROWAD_HOST_LOG_ROOT','ROWAD_SECRET_ROOT',
    'ROWAD_HOST_IP','ROWAD_HTTPS_PORT','COMPOSE_PROJECT_NAME','COMPOSE_FILE','COMPOSE_PROFILES','COMPOSE_ENV_FILES')
$saved=@{}
foreach ($name in $envNames) { $saved[$name]=[Environment]::GetEnvironmentVariable($name,'Process') }
try {
    # Synthetic paths/identities only: never load a protected env file or contact the engine.
    foreach ($name in $envNames) { [Environment]::SetEnvironmentVariable($name,$null,'Process') }
    $fixture=@{ROWAD_APP_REPOSITORY='rowad/app'; ROWAD_APP_DIGEST=('a'*64);
        ROWAD_WEB_REPOSITORY='rowad/web'; ROWAD_WEB_DIGEST=('b'*64);
        ROWAD_APP_ENV_FILE=(Join-Path $root 'synthetic-app.env'); ROWAD_HOST_IP='192.168.1.3'; ROWAD_HTTPS_PORT='443'}
    foreach ($name in $envNames | Where-Object { $_ -match '^ROWAD_' -and -not $fixture.ContainsKey($_) }) { $fixture[$name]=Join-Path $root $name }
    foreach ($name in $fixture.Keys) { [Environment]::SetEnvironmentVariable($name,$fixture[$name],'Process') }
    Set-Content -LiteralPath (Join-Path $root 'empty.env') -Value ''
    $args=@('compose','--project-directory',$root,'--env-file',(Join-Path $root 'empty.env'),
        '-f',(Join-Path $repo 'deployment/compose.yaml'),'config','--no-env-resolution','--format','json')
    $json=& $DockerPath @args 2> (Join-Path $root 'compose.stderr.log') | Out-String
    $code=$LASTEXITCODE
    $record.commands+=@{command=@($DockerPath)+$args; exitCode=$code}
    Require ($code -eq 0) 'Native Compose configuration validation failed; inspect compose.stderr.log.'
    Set-Content -LiteralPath (Join-Path $root 'compose.json') -Value $json
    $model=$json | ConvertFrom-Json -AsHashtable
    $record.composeVersion=(& $DockerPath compose version --short | Out-String).Trim()
    Require ($LASTEXITCODE -eq 0) 'Compose version probe failed.'
    Check 'native production Compose validation and topology' { Assert-Topology $model }
    $faults=[ordered]@{
        'database port exposure'={param($m) $m.services.db.ports=@(@{published='5432'; target=5432})};
        'backend port exposure'={param($m) $m.services.app.ports=@(@{published='8080'; target=8080})};
        'extra Redis service'={param($m) $m.services.redis=@{image='redis'}};
        'public database network'={param($m) $m.networks.database.internal=$false};
        'development profile'={param($m) $m.services.app.environment.SPRING_PROFILES_ACTIVE='dev'};
        'runtime image pull'={param($m) $m.services.app.pull_policy='always'};
        'runtime image build'={param($m) $m.services.app.build='.'};
        'restarting initializer'={param($m) $m.services['db-volume-init'].restart='always'};
        'ephemeral database volume'={param($m) $m.volumes.rowad_pgdata.external=$false};
        'all-interface HTTPS binding'={param($m) $m.services.web.ports[0].host_ip='0.0.0.0'};
        'web joins database network'={param($m) $m.services.web.networks.database=@{}};
        'initializer dependency removed'={param($m) $m.services.db.depends_on.Remove('db-volume-init')}
        'PostgreSQL fast unsafe flag'={param($m) $m.services.db.command+=@('-F')};
        'PostgreSQL shell command wrapper'={param($m) $m.services.db.command=@('sh','-c',($m.services.db.command -join ' '))};
        'PostgreSQL entrypoint override'={param($m) $m.services.db.entrypoint=@('sh','-c')}
    }
    foreach ($name in $faults.Keys) {
        $copy=$json | ConvertFrom-Json -AsHashtable
        $null=& $faults[$name] $copy
        $rejected=$false
        try { Assert-Topology $copy } catch { $rejected=$true }
        Require $rejected "Unsafe topology accepted: $name"
        $checks.Add(@{name="reject $name"; result='PASS'})
    }
    foreach ($setting in @('fsync','synchronous_commit','full_page_writes')) {
        foreach ($fault in @('off','missing','later duplicate override')) {
            $copy=$json | ConvertFrom-Json -AsHashtable
            $arguments=[Collections.Generic.List[string]]::new()
            $arguments.AddRange([string[]]$copy.services.db.command)
            $position=$arguments.IndexOf($setting+'=on')
            Require ($position -gt 0) "Baseline durability argument missing: $setting"
            switch ($fault) {
                'off' { $arguments[$position]=$setting+'=off' }
                'missing' { $arguments.RemoveRange($position-1,2) }
                'later duplicate override' { $arguments.Add('-c'); $arguments.Add($setting+'=off') }
            }
            $copy.services.db.command=$arguments.ToArray()
            $rejected=$false
            try { Assert-Topology $copy } catch { $rejected=$true }
            Require $rejected "Unsafe durability accepted: $setting $fault"
            $checks.Add(@{name="reject $setting $fault"; result='PASS'})
        }
    }
    Check 'HTTPS proxy, local upstream and private maintenance boundary' {
        $proxy=Get-Content -LiteralPath (Join-Path $repo 'deployment/nginx/production.conf') -Raw
        Require ($proxy -match 'listen 8443 ssl' -and $proxy -match 'proxy_pass http://app:8080;' -and
            $proxy -match 'location \^~ /internal/ \{ return 404; \}' -and $proxy -match 'location \^~ /actuator/ \{ return 404; \}') 'Expected HTTPS/internal API proxy boundary missing.'
    }
    Check 'offline maintenance tooling and package inventory' {
        $tool=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/Invoke-MaintenanceTool.ps1') -Raw
        $recipe=Get-Content -LiteralPath (Join-Path $repo 'deployment/maintenance.Dockerfile') -Raw
        $package=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/package-release.ps1') -Raw
        Require ($tool -match "'run', '--rm', '--pull', 'never', '--read-only'" -and
            $tool -match "'--network', 'rowad_database'" -and $tool -match "'--network', 'none'" -and
            $tool -match 'digest-pinned maintenance image' -and $tool -notmatch 'docker\.sock|npipe:') 'Offline finite maintenance invocation changed.'
        Require ($recipe -match 'COPY --chmod=0555 maintenance/restic /usr/local/bin/restic' -and
            $recipe -match 'USER 10002:10002' -and $recipe -match 'ENTRYPOINT.*rowad-maintenance') 'Bundled local maintenance tools missing.'
        foreach ($artifact in @('images/app.tar','images/web.tar','images/db.tar','images/maintenance.tar','deployment/compose.yaml','deployment/maintenance-entrypoint.sh')) {
            Require ($package.Contains($artifact)) "Offline release omits $artifact"
        }
        $dry=& (Join-Path $repo 'deployment/scripts/Invoke-MaintenanceTool.ps1') -Operation Versions -ImageReference ('rowad/maintenance@sha256:'+('c'*64)) -DryRun
        Require ($dry.PullPolicy -eq 'never' -and $dry.Network -eq 'none' -and $dry.DockerSocketMounted -eq $false) 'Maintenance versions plan must remain local/offline.'
    }
    Check 'installed production start preserves local images and external volume' {
        $start=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/start.ps1') -Raw
        Require ($start -match "'--no-build','--pull','never'" -and $start -match "'volume','inspect'" -and
            $start -match 'inventory/deployment/compose.yaml' -and $start -notmatch 'compose\.dev\.yaml|compose\.lan-dev\.yaml') 'Production start must use the installed production model and existing storage.'
    }
    Check 'production configuration and tooling bytes unchanged' {
        foreach ($file in $before) { Require ((Hash (Join-Path $repo $file.path)) -eq $file.sha256) "Source changed during verification: $($file.path)" }
    }
    $record.result='PASS'
} catch { $record.result='FAIL'; $record.error=$_.Exception.Message; throw }
finally {
    foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name,$saved[$name],'Process') }
    $record.checks=@($checks.ToArray()); $record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
    $record | ConvertTo-Json -Depth 20 | Set-Content -LiteralPath (Join-Path $root 'result.json') -Encoding utf8
    if ($ResultPath) { Copy-Item -LiteralPath (Join-Path $root 'result.json') -Destination $ResultPath }
}
Write-Output "PASS $($checks.Count) production topology checks; installed/offline runtime acceptance NOT RUN. Evidence: $root"
