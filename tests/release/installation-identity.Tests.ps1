[CmdletBinding()]
param([string] $ResultPath)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
$script:root=Join-Path ([IO.Path]::GetTempPath()) ('rowad-identity-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $script:root|Out-Null
$checks=[Collections.Generic.List[object]]::new()
$calls=[Collections.Generic.List[string]]::new()
$record=@{schemaVersion=1;instruction=139;result='RUNNING';fixtureRoot=$script:root;checks=@();
    scope='REAL_IDENTITY_FUNCTIONS_WITH_MOCKED_DOCKER_AND_FIXTURE_ACLS';productionTouched=$false;
    launchApproved=$false;installedHostAcceptance='NOT RUN';upgradeAcceptance='NOT RUN'}
function Require([bool]$Ok,[string]$Message){if(-not $Ok){throw $Message}}
# These overrides are confined to this test process and this new temporary root.
function Assert-RowadProtectedDirectory([string]$Path){Require ($Path.StartsWith($script:root) -and (Test-Path -LiteralPath $Path -PathType Container)) 'Fixture directory missing/escaped.'}
function Assert-RowadProtectedFile([string]$Path){Require ($Path.StartsWith($script:root) -and (Test-Path -LiteralPath $Path -PathType Leaf)) 'Fixture file missing/escaped.'}
function Invoke-RowadStorageDocker([string[]]$Arguments){
    $command=$Arguments -join ' ';$calls.Add($command)
    if($script:state.fail -and $command.Contains($script:state.fail)){throw 'Fixture Docker inspection failed.'}
    if($Arguments[0] -eq 'info'){return $script:state.engine}
    if($Arguments[0] -eq 'volume'){
        if($script:state.missingVolume){throw 'Volume is missing.'}
        return ($script:state.volume|ConvertTo-Json -Compress)
    }
    if($Arguments[0] -eq 'ps'){
        if($command.Contains('service=app')){return $script:state.appIds}
        return $script:state.ids
    }
    if($Arguments[0] -eq 'inspect'){
        if($command.Contains('.Image}}|')){return $script:state.appIdentity}
        return ($script:state.container|ConvertTo-Json -Depth 8 -Compress)
    }
    if($Arguments[0] -eq 'exec'){
        Require ($command.Contains('-h /var/run/postgresql -p 5432 -U postgres') -and $command.Contains('-d rowad -c ')) 'Identity query must use the selected container local socket and explicit production database/user.'
        return $script:state.databaseRow
    }
    if($Arguments[0] -eq 'compose'){
        Require ($command.Contains('-p rowad') -and $command.Contains('--env-file') -and $command.Contains('-f ')) 'Compose must be explicitly scoped.'
        if($Arguments -contains 'config'){
            Require ($Arguments -contains '--no-env-resolution') 'Configuration must not expose protected env values.'
            return ($script:state.model|ConvertTo-Json -Depth 25 -Compress)
        }
        if($Arguments -contains 'run'){
            Require ($Arguments -contains '--no-deps' -and $Arguments -contains '--rm' -and
                $Arguments -contains '/usr/lib/postgresql/17/bin/pg_controldata' -and
                $Arguments -contains 'LC_ALL=C' -and -not ($Arguments -contains 'up')) 'Offline identity reader must not start PostgreSQL or dependencies.'
            return "Database system identifier:           $($script:state.offlineId)"
        }
    }
    throw "Unexpected Docker operation: $command"
}
function Write-Marker { $script:marker|ConvertTo-Json -Depth 15|Set-Content -LiteralPath $markerPath -Encoding utf8 }
function Reset {
    $script:hostFixture=Join-Path $script:root ([guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path (Join-Path $hostFixture 'config/release') -Force|Out-Null
    $script:markerPath=Join-Path $hostFixture 'config/installation.json'
    $mount=@{type='volume';source='rowad_pgdata';target='/var/lib/postgresql/data';volume=@{nocopy=$true}}
    $script:state=@{engine='fixture-engine-id';fail='';missingVolume=$false;
        volume=@{name='rowad_pgdata';driver='local';scope='local';createdAt='2026-10-08T00:00:00Z';
            mountpoint='/var/lib/docker/volumes/rowad_pgdata/_data';optionsCount=0;
            firstInstallLabel=('c'*32);installationLabel=$null};
        model=@{name='rowad';volumes=@{rowad_pgdata=@{name='rowad_pgdata';external=$true}};
            services=@{db=@{image=('postgres:17.11-bookworm@sha256:'+('a'*64));volumes=@($mount)};
                'db-volume-init'=@{volumes=@($mount.Clone())};
                app=@{environment=@{ROWAD_DB_URL='jdbc:postgresql://db:5432/rowad'}}}};
        ids=@(('d'*64));container=@{id=('d'*64);image=('sha256:'+('a'*64));running=$true;
            labels=@{'com.docker.compose.project'='rowad';'com.docker.compose.service'='db'};
            mounts=@(@{Type='volume';Name='rowad_pgdata';Source='/var/lib/docker/volumes/rowad_pgdata/_data';Destination='/var/lib/postgresql/data';RW=$true})};
        databaseRow='7420000000000000001|16384|/var/lib/postgresql/data|46';offlineId='7420000000000000001';
        appIds=@(('b'*64));appIdentity=('sha256:'+('b'*64)+'|rowad|app|expected')}
    Set-Content -LiteralPath (Join-Path $hostFixture 'config/release/compose.yaml') -Value 'fixture production compose'
    Set-Content -LiteralPath (Join-Path $hostFixture 'config/release/production.env') -Value 'fixture paths only'
    $manifest=@{releaseId='fixture-release';status='FINAL_PENDING_APPROVAL';images=@(
        @{service='db';imageId=('sha256:'+('a'*64));pinnedReference=('postgres@sha256:'+('a'*64))},
        @{service='app';imageId=('sha256:'+('b'*64))})}
    $manifest|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $hostFixture 'config/release/manifest.json')
    $identity=New-RowadInstallationIdentity -Root $hostFixture -ExpectedSchemaVersion '46'
    $script:marker=@{hostDataRoot=$hostFixture;releaseId='fixture-release';schemaVersion='46';
        releaseManifestSha256=$identity.configuration.manifestSha256;identity=$identity}
    Write-Marker
    $calls.Clear()
}
function Check([string]$CheckName,[scriptblock]$Body){Reset;& $Body;$checks.Add(@{name=$CheckName;result='PASS'});Write-Output "PASS $CheckName"}
function Verify([string]$Mode='Running',[string]$App=''){
    $before=(Get-FileHash -LiteralPath $markerPath).Hash
    try{$null=Assert-RowadInstallationIdentity -Mode $Mode -Root $hostFixture -AppContainerId $App}
    finally{Require ((Get-FileHash -LiteralPath $markerPath).Hash -ceq $before) 'Verification must never enroll or rewrite identity.'}
}
function Reject([scriptblock]$Body){$failed=$false;try{& $Body}catch{$failed=$true};Require $failed 'Unsafe or unknown identity was accepted.'}
try{
    Check 'enrollment binds installation UUID to the first-install volume label' {
        Require ($marker.identity.installationId -ceq 'cccccccc-cccc-cccc-cccc-cccccccccccc') 'Installation UUID must derive from the existing volume label.'
        Verify Running
    }
    Check 'container replacement retains installation, volume and database identity' {
        $script:state.ids=@(('e'*64));$script:state.container.id='e'*64;Verify Running
    }
    Check 'configuration identity ignores JSON dictionary ordering' {
        $script:state.model=@{services=$script:state.model.services;volumes=$script:state.model.volumes;name='rowad'}
        Verify Running
    }
    Check 'Windows path casing does not create a different installation' {
        $marker.hostDataRoot=$hostFixture.ToUpperInvariant();Write-Marker;Verify Running
    }
    Check 'volume creation timestamp remains an exact string in the persisted identity' {
        $saved=Get-Content -LiteralPath $markerPath -Raw|ConvertFrom-Json -AsHashtable -DateKind String
        Require ($saved.identity.volume.createdAt -ceq '2026-10-08T00:00:00Z') 'Storage identity must preserve the original creation timestamp.'
        Verify Running
    }
    Check 'stopped database permits offline cluster verification before startup' {
        $script:state.container.running=$false;Verify Storage
        Require (@($calls|Where-Object {$_ -like 'exec *'}).Count -eq 0) 'Cold verification must not require a live SQL server.'
    }
    Check 'removed container can be replaced only after external storage verification' {$script:state.ids=@();Verify Storage}
    Check 'missing production storage still permits archive-only configuration checks' {
        $script:state.missingVolume=$true;Verify Configuration
        Require (@($calls|Where-Object {$_ -match '^(volume|exec|info|ps) '}).Count -eq 0) 'Archive-only recovery must not assume a live database.'
    }
    $faults=[ordered]@{
        'Docker daemon changed'={$script:state.engine='another-engine'};
        'volume disappeared'={$script:state.missingVolume=$true};
        'same name recreated at a different time'={$script:state.volume.createdAt='2026-10-08T01:00:00Z'};
        'volume driver changed'={$script:state.volume.driver='another-driver'};
        'volume mountpoint changed'={$script:state.volume.mountpoint='/new/location'};
        'volume options changed'={$script:state.volume.optionsCount=1};
        'volume installation label changed'={$script:state.volume.firstInstallLabel='f'*32};
        'cluster replaced under same volume name'={$script:state.databaseRow='7420000000000000002|16384|/var/lib/postgresql/data|46'};
        'logical database replaced within same cluster'={$script:state.databaseRow='7420000000000000001|16385|/var/lib/postgresql/data|46'};
        'active data directory changed'={$script:state.databaseRow='7420000000000000001|16384|/tmp/data|46'};
        'schema differs'={$script:state.databaseRow='7420000000000000001|16384|/var/lib/postgresql/data|45'};
        'empty or unknown database'={$script:state.databaseRow=''};
        'database image changed'={$script:state.container.image='sha256:'+('f'*64)};
        'container project changed'={$script:state.container.labels['com.docker.compose.project']='rowad-dev'};
        'container volume switched to bind'={$script:state.container.mounts[0].Type='bind'};
        'container mounted development volume'={$script:state.container.mounts[0].Name='rowad_dev_pgdata'};
        'read-only database data mount'={$script:state.container.mounts[0].RW=$false};
        'nested conflicting data mount'={$script:state.container.mounts+=@{Destination='/var/lib/postgresql/data/base'}};
        'second database container'={$script:state.ids+=('e'*64)};
        'database stopped during live maintenance'={$script:state.container.running=$false};
        'database container absent during maintenance'={$script:state.ids=@()};
        'Compose model renamed project'={$script:state.model.name='rowad-dev'};
        'resolved environment redirects database'={$script:state.model.services.app.environment.ROWAD_DB_URL='jdbc:postgresql://other:5432/rowad'};
        'resolved environment changes unrelated routing'={$script:state.model.services.app.environment.EXTRA='override'};
        'Compose volume becomes disposable'={$script:state.model.volumes.rowad_pgdata.external=$false};
        'installed Compose bytes changed'={Add-Content -LiteralPath (Join-Path $hostFixture 'config/release/compose.yaml') -Value 'changed'};
        'installed env bytes changed'={Add-Content -LiteralPath (Join-Path $hostFixture 'config/release/production.env') -Value 'changed'};
        'installed manifest bytes changed'={Add-Content -LiteralPath (Join-Path $hostFixture 'config/release/manifest.json') -Value ' '};
        'legacy unbound installation marker'={$marker.Remove('identity');Write-Marker};
        'installation UUID reset'={$marker.identity.installationId='ffffffff-ffff-ffff-ffff-ffffffffffff';Write-Marker};
        'recorded release changed'={$marker.releaseId='other-release';Write-Marker};
        'Docker inspection unavailable'={$script:state.fail='info --format'}
    }
    foreach($name in $faults.Keys){Check "reject $name" {& $faults[$name];Reject {Verify Running}}}
    Check 'cold start rejects another cluster before starting PostgreSQL' {$script:state.offlineId='7420000000000000002';Reject {Verify Storage}}
    Check 'cold start refuses missing volume before invoking reader' {
        $script:state.missingVolume=$true;Reject {Verify Storage}
        Require (@($calls|Where-Object {$_ -match ' run '}).Count -eq 0) 'Missing storage must never trigger a container or create path.'
    }
    Check 'production maintenance target must match installed app image/project' {
        Verify Running ('b'*64)
        $script:state.appIdentity='sha256:'+('f'*64)+'|rowad|app|expected';Reject {Verify Running ('b'*64)}
        $script:state.appIdentity='sha256:'+('b'*64)+'|rowad|app|unexpected';Reject {Verify Running ('b'*64)}
        $script:state.appIds+=('f'*64);Reject {Verify Running ('b'*64)}
    }
    Check 'explicit recovery preserves UUID while rebinding verified replacement storage' {
        $id=$marker.identity.installationId
        $script:state.volume.installationLabel=$id;$script:state.volume.firstInstallLabel=$null
        $script:state.volume.createdAt='2026-10-08T02:00:00Z'
        $script:state.databaseRow='7420000000000000002|16385|/var/lib/postgresql/data|46'
        Reject {Verify Running}
        $recovered=New-RowadInstallationIdentity -Root $hostFixture -ExpectedSchemaVersion '46' -InstallationId $id
        Require ($recovered.installationId -ceq $id -and $recovered.database.systemIdentifier -ceq '7420000000000000002') 'Recovery must preserve UUID and capture verified new storage.'
        Reject {New-RowadInstallationIdentity -Root $hostFixture -ExpectedSchemaVersion '46' -InstallationId 'ffffffff-ffff-ffff-ffff-ffffffffffff'}
    }
    Check 'recovery accepts snapshots from the same installation across physical recovery' {
        Assert-RowadRecoveryInstallationIdentity -Manifest @{installationIdentity=$marker.identity} -Marker $marker
    }
    Check 'recovery refuses snapshots from another or unbound installation' {
        Reject {Assert-RowadRecoveryInstallationIdentity -Manifest @{} -Marker $marker}
        $other=$marker.identity|ConvertTo-Json -Depth 12|ConvertFrom-Json -AsHashtable
        $other.installationId='ffffffff-ffff-ffff-ffff-ffffffffffff'
        Reject {Assert-RowadRecoveryInstallationIdentity -Manifest @{installationIdentity=$other} -Marker $marker}
    }
    Check 'startup, update and maintenance guards are wired before business access' {
        $start=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/start.ps1') -Raw
        Require ($start.IndexOf('Assert-RowadInstallationIdentity -Mode Storage') -lt $start.IndexOf("'up','-d'")) 'Offline identity must precede database startup.'
        Require ($start.IndexOf('Assert-RowadInstallationIdentity -Mode Running') -lt $start.IndexOf("'never','app'")) 'Live database identity must precede application startup.'
        foreach($name in @('update.ps1','Backup-Preflight.ps1','Initialize-BackupRepository.ps1','retention.ps1','Verify-BackupSnapshot.ps1',
            'restore-drill.ps1','Restore-Stage.ps1','Restore-RuntimeStage.ps1','Restore-Host.ps1','restore.ps1','Build-RecoveryManifest.ps1',
            'Invoke-MaintenanceTool.ps1','Invoke-LocalMaintenanceControl.ps1')){
            $source=Get-Content -LiteralPath (Join-Path $repo ('deployment/scripts/'+$name)) -Raw
            Require ($source -match 'Assert-RowadInstallationIdentity') "Identity guard missing: $name"
        }
        $setup=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/setup.ps1') -Raw
        Require ($setup -match 'identity = New-RowadInstallationIdentity' -and $setup -match 'ConvertTo-Json -Depth 12') 'Setup must persist complete identity after first-install validation.'
        $restore=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/Restore-Host.ps1') -Raw
        Require ($restore.IndexOf('$identityMarker.identity = New-RowadInstallationIdentity') -gt $restore.IndexOf("Say '04/05")) 'Recovery enrollment must follow independent restored-data checks.'
        Require ($restore.IndexOf('$identityMarker.identity = New-RowadInstallationIdentity') -lt $restore.IndexOf('$idle = Sql')) 'Recovery identity must be persisted before releasing the business barrier.'
    }
    $record.result='PASS'
}catch{$record.result='FAIL';$record.error=$_.Exception.Message;throw}
finally{
    $record.checks=@($checks.ToArray());$record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
    $record|ConvertTo-Json -Depth 12|Set-Content -LiteralPath (Join-Path $script:root 'result.json') -Encoding utf8
    if($ResultPath){Copy-Item -LiteralPath (Join-Path $script:root 'result.json') -Destination $ResultPath}
}
Write-Output "PASS $($checks.Count) installation identity guards; installed-host/upgrade acceptance NOT RUN."
