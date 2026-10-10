# Dot-source from an operator script. No profile, global policy or transcript changes.
Set-StrictMode -Version Latest
$script:RowadOwnedRuns = [Collections.Generic.Dictionary[string,string]]::new([StringComparer]::OrdinalIgnoreCase)

function Get-RowadDesktopBackupRoot([string] $ExpectedWindowsIdentity) {
    if ($ExpectedWindowsIdentity -and ($ExpectedWindowsIdentity -match 'REPLACE_WITH' -or
        $ExpectedWindowsIdentity -ine [Security.Principal.WindowsIdentity]::GetCurrent().Name)) {
        throw 'Resolve the backup Desktop while signed in as the expected hosting/backup account.'
    }
    $desktop = [Environment]::GetFolderPath('DesktopDirectory')
    if ([string]::IsNullOrWhiteSpace($desktop)) { throw 'The hosting account has no resolved Windows Desktop Known Folder.' }
    $desktop = Assert-RowadUnsyncedLocalPath -Path $desktop -Label 'Windows Desktop Known Folder'
    if (-not (Test-Path -LiteralPath $desktop -PathType Container)) { throw 'The actual local Windows Desktop directory is missing.' }
    $drive = [IO.DriveInfo]::new([IO.Path]::GetPathRoot($desktop))
    if (-not $drive.IsReady -or $drive.DriveType -ne [IO.DriveType]::Fixed -or $drive.DriveFormat -ne 'NTFS') {
        throw 'The backup Desktop must be on a ready local NTFS fixed disk.'
    }
    return Join-Path $desktop 'نسخ_رواد_الاحتياطية'
}

function Assert-RowadDesktopBackupRoot([string] $Path, [string] $ExpectedWindowsIdentity) {
    $expected = Get-RowadDesktopBackupRoot -ExpectedWindowsIdentity $ExpectedWindowsIdentity
    $actual = Assert-RowadUnsyncedLocalPath -Path $Path -Label 'Desktop backup repository'
    if (-not $actual.TrimEnd('\').Equals($expected.TrimEnd('\'), [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Repository must be the exact نسخ_رواد_الاحتياطية child of the hosting account Windows Desktop Known Folder.'
    }
    return $expected
}

function Assert-RowadProtectedDirectory([string] $Path) {
    if (-not (Test-Path -LiteralPath $Path -PathType Container)) { throw 'Protected run/status directory is missing.' }
    if ((Get-Item -LiteralPath $Path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'A reparse point is not permitted in a protected run/status path.'
    }
    $allowed = @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
        'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators')
    $acl = Get-Acl -LiteralPath $Path
    foreach ($entry in $acl.Access) {
        if ($entry.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow -or
            $entry.IdentityReference.Value -notin $allowed) {
            throw 'Protected run/status directory has an unexpected ACL entry.'
        }
    }
}

function Assert-RowadProtectedFile([string] $Path) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf) -or
        (Get-Item -LiteralPath $Path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'Protected host file is missing or is a reparse point.'
    }
    Assert-RowadProtectedDirectory (Split-Path -Parent $Path)
    $allowed = @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
        'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators')
    foreach ($entry in (Get-Acl -LiteralPath $Path).Access) {
        if ($entry.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow -or
            $entry.IdentityReference.Value -notin $allowed) {
            throw 'Protected host file has an unexpected ACL entry.'
        }
    }
}

function New-RowadProtectedDirectory([string] $Path) {
    if (Test-Path -LiteralPath $Path) { Assert-RowadProtectedDirectory $Path; return }
    [void](New-Item -ItemType Directory -Path $Path -ErrorAction Stop)
    $acl = Get-Acl -LiteralPath $Path
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($entry in @($acl.Access)) { [void]$acl.RemoveAccessRuleAll($entry) }
    foreach ($name in @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
            'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators') | Select-Object -Unique) {
        $rule = [Security.AccessControl.FileSystemAccessRule]::new($name, 'FullControl',
            'ContainerInherit,ObjectInherit', 'None', 'Allow')
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $Path -AclObject $acl
    Assert-RowadProtectedDirectory $Path
}

function Enter-RowadMaintenanceMutex([switch] $AllowAbandonedForRecovery) {
    $mutex = [Threading.Mutex]::new($false, 'Global\RowadBackupRestore')
    try {
        try { $acquired = $mutex.WaitOne(0) }
        catch [Threading.AbandonedMutexException] {
            # WaitOne takes ownership even when it reports an abandoned mutex.
            if ($AllowAbandonedForRecovery) { return $mutex }
            $mutex.ReleaseMutex()
            throw 'A prior backup/restore/prune process ended unexpectedly; inspect host status and the application lease before retrying.'
        }
        if (-not $acquired) { throw 'Another backup, restore or prune operation owns the host mutex.' }
        return $mutex
    } catch {
        $mutex.Dispose()
        throw
    }
}

function Exit-RowadMaintenanceMutex([Threading.Mutex] $Mutex) {
    if ($null -ne $Mutex) {
        $Mutex.ReleaseMutex()
        $Mutex.Dispose()
    }
}

function Invoke-RowadStorageDocker([string[]] $Arguments) {
    $output = @(& docker @Arguments 2>$null)
    if ($LASTEXITCODE -ne 0) {
        throw 'Cannot establish production storage state; inspect Docker and recovery status. No empty substitute is permitted.'
    }
    return $output
}

function Get-RowadDataClassificationInventory {
    $engine = (Invoke-RowadStorageDocker -Arguments @('info','--format','{{.ID}}') | Out-String).Trim()
    if (-not $engine) { throw 'ROWAD_DATA_CLASSIFICATION: Docker engine identity is unavailable.' }
    $names = @(Invoke-RowadStorageDocker -Arguments @('volume','ls','--format','{{.Name}}') | Sort-Object)
    $volumes = @()
    if ($names.Count) {
        foreach ($line in @(Invoke-RowadStorageDocker -Arguments (@('volume','inspect') + $names + @('--format','{{json .}}')))) {
            $volume = $line | ConvertFrom-Json -AsHashtable -DateKind String
            $volumes += ,@{name=$volume.Name; driver=$volume.Driver; scope=$volume.Scope;
                createdAt=$volume.CreatedAt; mountpoint=$volume.Mountpoint; labels=$volume.Labels; options=$volume.Options}
        }
    }
    return @{dockerEngineId=$engine; volumes=@($volumes | Sort-Object { $_.name })}
}

function Assert-RowadDataClassificationForFirstInstall([string] $HostRoot) {
    $path = Join-Path $HostRoot 'config/data-classification.json'
    Assert-RowadProtectedFile $path
    $record = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    if ($record.schemaVersion -ne 1 -or $record.status -cne 'APPROVED' -or
        -not ([string]$record.hostDataRoot).Equals($HostRoot,[StringComparison]::OrdinalIgnoreCase)) {
        throw 'ROWAD_DATA_CLASSIFICATION: existing data classification and owner review are incomplete; preserve all sources before installation.'
    }
    if ($record.selectedRoute -cne 'FRESH_SEPARATE_INSTALL') {
        throw 'ROWAD_DATA_CLASSIFICATION: fresh installation was not selected; use the separately validated migration/recovery path without wiping surviving data.'
    }
    if ($record.wipeAuthorized -ne $false -or -not $record.ownerApproval -or
        [string]::IsNullOrWhiteSpace([string]$record.ownerApproval.approvedBy) -or
        [string]::IsNullOrWhiteSpace([string]$record.ownerApproval.evidencePath) -or
        [string]$record.inventorySha256 -cnotmatch '^[a-f0-9]{64}$') {
        throw 'ROWAD_DATA_CLASSIFICATION: exact inventory, explicit owner decision and no-wipe selection are required.'
    }
    $approvedAt = [DateTimeOffset]::MinValue
    if (-not [DateTimeOffset]::TryParse([string]$record.ownerApproval.approvedAtUtc,[ref]$approvedAt) -or
        $approvedAt -gt [DateTimeOffset]::UtcNow) {
        throw 'ROWAD_DATA_CLASSIFICATION: owner approval time is missing or invalid.'
    }
    if (-not $record.resources -or @($record.resources).Count -eq 0) {
        throw 'ROWAD_DATA_CLASSIFICATION: an explicit scoped inventory, including empty-target observations, is required.'
    }
    foreach ($resource in @($record.resources)) {
        if ([string]::IsNullOrWhiteSpace([string]$resource.identity) -or
            [string]::IsNullOrWhiteSpace([string]$resource.evidencePath) -or
            $resource.wipeAuthorized -ne $false -or
            $resource.classification -cnotin @('DISPOSABLE_TEST_PROVENANCE','EMPTY_STORAGE_NO_BUSINESS_FILES_OBSERVED',
                'BUSINESS_REFERENCE_PRESERVE','UNRELATED_DATA_PRESERVE','ABSENT_TARGET_VERIFIED')) {
            throw 'ROWAD_DATA_CLASSIFICATION: genuine business data or an unknown/unproven source cannot select fresh installation; preserve it for validated migration/recovery review.'
        }
    }
    $inventory = Get-RowadDataClassificationInventory
    if ((Get-RowadIdentityHash $inventory) -cne $record.inventorySha256) {
        throw 'ROWAD_DATA_CLASSIFICATION: Docker storage identity changed after review; reopen classification before installation.'
    }
    $volumeNames = @($inventory.volumes | ForEach-Object { $_.name })
    $reviewedVolumes = @($record.resources | Where-Object resourceType -eq 'DOCKER_VOLUME' | ForEach-Object { $_.identity })
    if ($reviewedVolumes.Count -ne $volumeNames.Count -or
        @($reviewedVolumes | Select-Object -Unique).Count -ne $volumeNames.Count -or
        @($volumeNames | Where-Object { $_ -cnotin $reviewedVolumes }).Count -ne 0) {
        throw 'ROWAD_DATA_CLASSIFICATION: the reviewed resource list does not cover the exact observed Docker volumes.'
    }
}

function Assert-RowadFirstInstallStorage([string] $HostRoot, [switch] $PreparedRelease) {
    # setup accepts only this canonical root. Fixture roots cannot enroll or wipe it.
    if ([IO.Path]::GetFullPath($HostRoot).TrimEnd('\').Equals('C:\RowadData',[StringComparison]::OrdinalIgnoreCase)) {
        Assert-RowadDataClassificationForFirstInstall -HostRoot $HostRoot
    }
    # Include stopped/orphaned containers: a missing volume is not proof of a new host.
    $queries = @(
        @('volume','ls','--filter','name=^rowad_pgdata$','--format','{{.Name}}'),
        @('ps','-a','--filter','label=com.docker.compose.project=rowad','--format','{{.ID}}'),
        @('ps','-a','--filter','name=^/rowad-(db|app|web|db-volume-init)-','--format','{{.ID}}'),
        @('network','ls','--filter','name=^rowad_(application|database)$','--format','{{.Name}}')
    )
    foreach ($query in $queries) {
        if (@(Invoke-RowadStorageDocker -Arguments $query).Count -ne 0) {
            throw 'Existing production storage, containers or networks require recovery/upgrade review; first install refused.'
        }
    }
    foreach ($relative in @('config/installation.json','status/restore-active.json',
            'secrets/manager-initial.txt','secrets/bootstrap/manager-bootstrap-credential.txt')) {
        if (Test-Path -LiteralPath (Join-Path $HostRoot $relative)) {
            throw 'Existing installation/recovery/bootstrap state requires recovery review; first install refused.'
        }
    }
    if (-not $PreparedRelease -and (Test-Path -LiteralPath (Join-Path $HostRoot 'config/release'))) {
        throw 'Existing installed or incomplete release requires recovery review; first install refused.'
    }
    if ((Test-Path -LiteralPath $HostRoot) -and
        @(Get-ChildItem -LiteralPath $HostRoot -Force -Recurse -File -ErrorAction Stop |
            Where-Object { $_.FullName -match '(?i)\\(uploads|reports-temp|status)\\' -and
                -not ($_.DirectoryName -eq (Join-Path $HostRoot 'status') -and
                    $_.Name -match '^(setup|start|backup|backup-repository-init|backup-barrier-probe)-last-run\.json$') }).Count -gt 0) {
        throw 'Existing business/status files require recovery review; first install refused.'
    }
}

function New-RowadFirstInstallPostgresVolume([string] $HostRoot) {
    # Recheck immediately before creation, under setup's host maintenance mutex.
    Assert-RowadFirstInstallStorage -HostRoot $HostRoot -PreparedRelease
    $token = [guid]::NewGuid().ToString('N')
    Invoke-RowadStorageDocker -Arguments @('volume','create','--driver','local',
        '--label',"rowad.first-install=$token",'--name','rowad_pgdata') | Out-Null
    $identity = (Invoke-RowadStorageDocker -Arguments @('volume','inspect','rowad_pgdata',
        '--format','{{.Name}}|{{ index .Labels "rowad.first-install" }}') | Out-String).Trim()
    if ($identity -cne "rowad_pgdata|$token") {
        throw 'Production volume creation raced with existing storage; stop for recovery review without initializing or deleting it.'
    }
}

function Assert-RowadPostgresVolumeModel([hashtable] $Model, [string] $VolumeName) {
    $volume = $Model.volumes[$VolumeName]
    if (-not $volume -or $volume.external -ne $true -or $volume.name -cne $VolumeName) {
        throw 'PostgreSQL requires the fixed existing external volume; automatic Compose volume creation is forbidden.'
    }
    foreach ($service in @('db','db-volume-init')) {
        $mounts = @($Model.services[$service].volumes | Where-Object target -eq '/var/lib/postgresql/data')
        if ($mounts.Count -ne 1 -or $mounts[0].type -cne 'volume' -or
            $mounts[0].source -cne $VolumeName -or $mounts[0].volume.nocopy -ne $true) {
            throw 'Database and initializer must use the same expected persistent volume.'
        }
    }
}

function Get-RowadSynchronizationRoots {
    $roots=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    function Add-SyncRoot([object] $Value) {
        if ($Value -is [string] -and $Value -match '^[A-Za-z]:[\\/]') {
            [void]$roots.Add([IO.Path]::GetFullPath([Environment]::ExpandEnvironmentVariables($Value)).TrimEnd('\'))
        }
    }
    foreach ($name in @('OneDrive','OneDriveConsumer','OneDriveCommercial')) { Add-SyncRoot ([Environment]::GetEnvironmentVariable($name,'Process')) }
    $accounts='HKCU:\Software\Microsoft\OneDrive\Accounts'
    if (Test-Path -LiteralPath $accounts) {
        foreach ($account in Get-ChildItem -LiteralPath $accounts -ErrorAction Stop) {
            Add-SyncRoot ((Get-Item -LiteralPath $account.PSPath -ErrorAction Stop).GetValue('UserFolder'))
        }
    }
    foreach ($registry in @('HKCU:\Software\Microsoft\Windows\CurrentVersion\Explorer\SyncRootManager',
            'HKLM:\Software\Microsoft\Windows\CurrentVersion\Explorer\SyncRootManager')) {
        if (Test-Path -LiteralPath $registry) {
            foreach ($provider in Get-ChildItem -LiteralPath $registry -ErrorAction Stop) {
                $key=Join-Path $provider.PSPath 'UserSyncRoots'
                if (Test-Path -LiteralPath $key) {
                    $values=Get-Item -LiteralPath $key -ErrorAction Stop
                    foreach ($name in $values.GetValueNames()) { Add-SyncRoot ($values.GetValue($name)) }
                }
            }
        }
    }
    foreach ($base in @($env:APPDATA,$env:LOCALAPPDATA)) {
        $path=Join-Path $base 'Dropbox/info.json'
        if (Test-Path -LiteralPath $path -PathType Leaf) {
            $accounts=Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
            foreach ($account in $accounts.Values) { if ($account -is [Collections.IDictionary]) { Add-SyncRoot $account['path'] } }
        }
    }
    # An approved additional root covers synchronization clients not registered
    # with Windows. This optional file contains paths only, never credentials.
    $policy='C:\RowadData\config\synchronization-roots.json'
    if (Test-Path -LiteralPath $policy) {
        Assert-RowadProtectedFile $policy
        $value=Get-Content -LiteralPath $policy -Raw | ConvertFrom-Json -AsHashtable
        if ($value.schemaVersion -ne 1 -or -not $value.ContainsKey('roots') -or @($value.roots).Count -gt 64) { throw 'Invalid protected synchronization-root inventory.' }
        foreach ($root in $value.roots) {
            if ($root -isnot [string] -or $root -notmatch '^[A-Za-z]:[\\/]') { throw 'Invalid additional synchronization root.' }
            Add-SyncRoot $root
        }
    }
    return @($roots | Sort-Object)
}

function Assert-RowadUnsyncedLocalPath([string] $Path, [string] $Label = 'Storage path') {
    if (-not [IO.Path]::IsPathFullyQualified($Path) -or $Path -notmatch '^[A-Za-z]:[\\/]' -or
        $Path -match '(?i)(onedrive|dropbox|google[ _-]?drive|icloud|megasync|synologydrive)') {
        throw "$Label requires a local absolute non-synchronized Windows path."
    }
    $full=[IO.Path]::GetFullPath($Path)
    if ($full.Length -gt 3) { $full=$full.TrimEnd('\') }
    foreach ($root in @(Get-RowadSynchronizationRoots)) {
        if ($full.Equals($root,[StringComparison]::OrdinalIgnoreCase) -or
            $full.StartsWith($root+'\',[StringComparison]::OrdinalIgnoreCase)) {
            throw "$Label is inside a registered or configured synchronization root."
        }
    }
    $cursor=$full
    while ($cursor) {
        if (Test-Path -LiteralPath $cursor) {
            $attributes=[long](Get-Item -LiteralPath $cursor -Force -ErrorAction Stop).Attributes
            # Reparse points and offline/recall placeholders are unsafe live roots.
            if (($attributes -band (0x400 -bor 0x1000 -bor 0x40000 -bor 0x400000)) -ne 0) {
                throw "$Label traverses linked, offline or cloud-placeholder storage."
            }
        }
        $parent=Split-Path -Parent $cursor
        if (-not $parent -or $parent -eq $cursor) { break }
        $cursor=$parent
    }
    return $full
}

function Get-RowadPathStorage([string] $Path) {
    $full=[IO.Path]::GetFullPath($Path)
    $existing=$full
    while (-not (Test-Path -LiteralPath $existing)) {
        $parent=Split-Path -Parent $existing
        if (-not $parent -or $parent -eq $existing) { throw 'Cannot map storage for a nonexistent local drive.' }
        $existing=$parent
    }
    $volumes=@(Get-Volume -FilePath $existing -ErrorAction Stop)
    if ($volumes.Count -ne 1 -or -not $volumes[0].UniqueId) { throw 'Storage path has no unique Windows volume mapping.' }
    $volume=$volumes[0]
    $partitions=@(Get-Partition -Volume $volume -ErrorAction Stop)
    if (-not $partitions.Count) { throw 'Storage volume has no reported partition mapping.' }
    $disks=@($partitions | ForEach-Object { Get-Disk -Number $_.DiskNumber -ErrorAction Stop } | Sort-Object Number -Unique)
    $direct=@($disks | Where-Object { [string]$_.BusType -in @('SATA','ATA','NVMe','USB','SAS') }).Count -eq $disks.Count
    return @{path=$full;exists=Test-Path -LiteralPath $full;resolvedExistingPath=$existing;volumeId=[string]$volume.UniqueId;
        driveLetter=[string]$volume.DriveLetter;fileSystem=[string]$volume.FileSystem;sizeBytes=[long]$volume.Size;freeBytes=[long]$volume.SizeRemaining;
        partitions=@($partitions | Select-Object DiskNumber,PartitionNumber,DriveLetter,Size,Type);
        diskNumbers=@($disks | ForEach-Object { [int]$_.Number });
        disks=@($disks | Select-Object Number,FriendlyName,BusType,Size,IsBoot,IsSystem,HealthStatus);
        physicalTopology= $(if ($direct) {'DIRECT_DISKS_REPORTED_BY_WINDOWS'} else {'VIRTUAL_OR_POOLED_BACKING_UNVERIFIED'})}
}

function Compare-RowadStorageFailureDomain([hashtable] $First, [hashtable] $Second) {
    if ($First.volumeId -and $First.volumeId -eq $Second.volumeId) { return 'SAME_VOLUME_SHARED_CAPACITY_AND_DISK_FAILURE' }
    if (-not @($First.diskNumbers).Count -or -not @($Second.diskNumbers).Count) { return 'UNKNOWN_NO_INDEPENDENCE_CLAIM' }
    if (@($First.diskNumbers | Where-Object { $_ -in $Second.diskNumbers }).Count) { return 'SAME_DISK_DIFFERENT_VOLUMES_SHARED_DISK_FAILURE' }
    if ($First.physicalTopology -ne 'DIRECT_DISKS_REPORTED_BY_WINDOWS' -or $Second.physicalTopology -ne 'DIRECT_DISKS_REPORTED_BY_WINDOWS') { return 'UNKNOWN_NO_INDEPENDENCE_CLAIM' }
    return 'DISTINCT_OS_REPORTED_DISKS_SHARED_HOST_FAILURES'
}

function Get-RowadDockerStorageFiles {
    $roots=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    $legacyDataRoots=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    [void]$roots.Add((Join-Path $env:LOCALAPPDATA 'Docker/wsl'))
    $settingsPath=Join-Path $env:APPDATA 'Docker/settings-store.json'
    if (Test-Path -LiteralPath $settingsPath -PathType Leaf) {
        $settings=Get-Content -LiteralPath $settingsPath -Raw | ConvertFrom-Json -AsHashtable
        foreach ($key in @('DataFolder','DiskImageLocation','DockerDesktopWSLDataRoot')) {
            if ($settings.ContainsKey($key) -and $settings[$key] -is [string] -and $settings[$key]) { [void]$roots.Add($settings[$key]) }
        }
    }
    $lxss='HKCU:\Software\Microsoft\Windows\CurrentVersion\Lxss'
    if (Test-Path -LiteralPath $lxss) {
        foreach ($key in Get-ChildItem -LiteralPath $lxss -ErrorAction Stop) {
            $entry=Get-ItemProperty -LiteralPath $key.PSPath -ErrorAction Stop
            if ($entry.DistributionName -in @('docker-desktop','docker-desktop-data')) {
                $basePath=([string]$entry.BasePath -replace '^\\\\\?\\','')
                [void]$roots.Add($basePath)
                if ($entry.DistributionName -eq 'docker-desktop-data') { [void]$legacyDataRoots.Add($basePath.TrimEnd('\')) }
            }
        }
    }
    $files=@{}
    foreach ($root in $roots) {
        $null=Assert-RowadUnsyncedLocalPath -Path $root -Label 'Docker/WSL storage'
        if (Test-Path -LiteralPath $root -PathType Container) {
            foreach ($file in Get-ChildItem -LiteralPath $root -Filter '*.vhdx' -File -Recurse -Depth 3 -ErrorAction Stop) {
                $null=Assert-RowadUnsyncedLocalPath -Path $file.FullName -Label 'Docker/WSL virtual disk'
                $dataCandidate=$file.Name -eq 'docker_data.vhdx' -or
                    @($legacyDataRoots | Where-Object { $file.FullName.StartsWith($_+'\',[StringComparison]::OrdinalIgnoreCase) }).Count -gt 0
                $files[$file.FullName]=@{path=$file.FullName;lengthBytes=$file.Length;lastWriteTimeUtc=$file.LastWriteTimeUtc.ToString('o');dataDiskCandidate=$dataCandidate}
            }
        }
    }
    return @($files.Values | Sort-Object path)
}

function Assert-RowadDockerStorageOutsideSync {
    $context=(Invoke-RowadStorageDocker -Arguments @('context','show') | Out-String).Trim()
    $endpoint=(Invoke-RowadStorageDocker -Arguments @('context','inspect',$context,'--format','{{.Endpoints.docker.Host}}') | Out-String).Trim()
    if ($context -cne 'desktop-linux' -or $endpoint -cne 'npipe:////./pipe/dockerDesktopLinuxEngine' -or
        [Environment]::GetEnvironmentVariable('DOCKER_HOST','Process')) {
        throw 'Docker endpoint is not the selected local Desktop Linux engine; local VHDX inventory cannot qualify remote storage.'
    }
    $files=@(Get-RowadDockerStorageFiles)
    if (@($files | Where-Object dataDiskCandidate -eq $true).Count -ne 1) { throw 'Docker/WSL data disk location is missing or ambiguous; inspect before production startup.' }
    # Discovered defaults/settings/registry candidates are checked, without
    # claiming that a filename alone proves the active PostgreSQL mount.
    return $files
}

function Assert-RowadHostPersistenceModel([hashtable] $Model, [string] $Root = 'C:\RowadData') {
    $expected = @{
        app = @(
            @('uploads','/var/lib/rowad/uploads',$false),
            @('reports-temp','/var/lib/rowad/reports-temp',$false),
            @('config/upload-policy.properties','/etc/rowad/upload-policy.properties',$true),
            @('config/approved-logos.txt','/etc/rowad/approved-logos.txt',$true),
            @('status','/var/lib/rowad/status',$true),
            @('backup-commands','/var/lib/rowad/backup-commands',$false),
            @('logs','/var/log/rowad',$false))
        web = @(
            @('secrets/tls-server','/etc/rowad/tls',$true),
            @('status/access-gate','/etc/rowad/access-gate',$true))
    }
    foreach ($service in @('app','web')) {
        $mounts = @($Model.services[$service].volumes)
        if ($mounts.Count -ne $expected[$service].Count) { throw 'ROWAD_STORAGE: unexpected or missing host mount.' }
        foreach ($entry in $expected[$service]) {
            $mount = @($mounts | Where-Object { $_.target -ceq $entry[1] })
            $source = [IO.Path]::GetFullPath((Join-Path $Root $entry[0]))
            if ($mount.Count -ne 1 -or $mount[0].type -cne 'bind' -or
                -not [IO.Path]::IsPathFullyQualified([string]$mount[0].source) -or
                -not [IO.Path]::GetFullPath([string]$mount[0].source).Equals($source,[StringComparison]::OrdinalIgnoreCase) -or
                [bool]$mount[0]['read_only'] -ne [bool]$entry[2] -or $mount[0].bind.create_host_path -ne $false) {
                throw 'ROWAD_STORAGE: host mount path, access mode or implicit directory creation differs.'
            }
        }
    }
    $paths = @{
        ROWAD_UPLOAD_ROOT='/var/lib/rowad/uploads'; ROWAD_MULTIPART_TEMP_ROOT='/var/lib/rowad/uploads/multipart-temp'
        SPRING_SERVLET_MULTIPART_LOCATION='/var/lib/rowad/uploads/multipart-temp'
        ROWAD_REPORT_TEMP_ROOT='/var/lib/rowad/reports-temp'; ROWAD_LOG_DIR='/var/log/rowad'
        ROWAD_UPLOAD_POLICY_FILE='/etc/rowad/upload-policy.properties'; ROWAD_LOGO_APPROVAL_MANIFEST='/etc/rowad/approved-logos.txt'
        ROWAD_BACKUP_STATUS_MANIFEST='/var/lib/rowad/status/rowad-backup-status.properties'
        ROWAD_BACKUP_DISK_STATUS_MANIFEST='/var/lib/rowad/status/rowad-backup-disk.properties'
        ROWAD_BACKUP_COMMAND_ROOT='/var/lib/rowad/backup-commands'
        ROWAD_BACKUP_COMMAND_STATUS_MANIFEST='/var/lib/rowad/status/rowad-backup-command.properties'
    }
    foreach ($key in $paths.Keys) {
        if ($Model.services.app.environment[$key] -cne $paths[$key]) { throw 'ROWAD_STORAGE: application path escapes its protected host mount.' }
    }
    $envFiles = @($Model.services.app.env_file)
    $appEnv = [IO.Path]::GetFullPath((Join-Path $Root 'secrets/app.env'))
    $secret = $Model.secrets.postgres_admin_password
    $adminFile = [IO.Path]::GetFullPath((Join-Path $Root 'secrets/postgres-admin-password.txt'))
    if ($envFiles.Count -ne 1 -or $envFiles[0]['required'] -eq $false -or
        -not [IO.Path]::IsPathFullyQualified([string]$envFiles[0].path) -or
        -not [IO.Path]::GetFullPath([string]$envFiles[0].path).Equals($appEnv,[StringComparison]::OrdinalIgnoreCase) -or
        -not [IO.Path]::IsPathFullyQualified([string]$secret.file) -or
        -not [IO.Path]::GetFullPath([string]$secret.file).Equals($adminFile,[StringComparison]::OrdinalIgnoreCase)) {
        throw 'ROWAD_STORAGE: protected environment/admin secret source differs.'
    }
    foreach ($service in @('app','web')) {
        if ($Model.services[$service].read_only -ne $true) { throw 'ROWAD_STORAGE: container root must remain read-only.' }
        foreach ($mount in @($Model.services[$service].tmpfs)) {
            $target = ([string]$mount).Split(':')[0].TrimEnd('/')
            foreach ($entry in $expected[$service]) {
                if (-not $target -or $entry[1] -ceq $target -or $entry[1].StartsWith($target+'/') -or $target.StartsWith($entry[1]+'/')) {
                    throw 'ROWAD_STORAGE: tmpfs shadows required host-backed data.'
                }
            }
        }
    }
}

function Assert-RowadHostPersistenceFiles([string] $Root = 'C:\RowadData') {
    $null = Assert-RowadUnsyncedLocalPath -Path $Root -Label 'Live host data'
    $full = [IO.Path]::GetFullPath($Root).TrimEnd('\')
    if (-not [IO.Path]::IsPathFullyQualified($Root) -or $Root -notmatch '^[A-Za-z]:\\' -or
        $Root -match '(?i)onedrive|dropbox|google drive|icloud') { throw 'ROWAD_STORAGE: local non-cloud host root required.' }
    $drive = [IO.DriveInfo]::new([IO.Path]::GetPathRoot($full))
    if (-not $drive.IsReady -or $drive.DriveType -ne [IO.DriveType]::Fixed -or $drive.DriveFormat -ne 'NTFS') {
        throw 'ROWAD_STORAGE: protected host storage requires a ready fixed NTFS drive.'
    }
    $directories = @('', 'uploads','uploads/final','uploads/staging','uploads/multipart-temp',
        'reports-temp','config','config/release','config/pki-public','secrets','secrets/tls-server',
        'logs','status','runs','backup-staging','backup-commands')
    foreach ($relative in $directories) {
        $path = if ($relative) { Join-Path $full $relative } else { $full }
        $cursor = $path
        while ($cursor) {
            if (-not (Test-Path -LiteralPath $cursor -PathType Container) -or
                (Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
                throw 'ROWAD_STORAGE: required host directory is missing or traverses a link.'
            }
            $parent = Split-Path -Parent $cursor
            if (-not $parent -or $parent -eq $cursor) { break }
            $cursor = $parent
        }
        Assert-RowadProtectedDirectory $path
    }
    foreach ($relative in @('config/setup.json','config/upload-policy.properties','config/approved-logos.txt',
            'config/release/compose.yaml','config/release/production.env','config/release/manifest.json',
            'config/pki-public/rowad-local-ca.crt','config/pki-public/issuance.json',
            'secrets/app.env','secrets/postgres-admin-password.txt','secrets/tls-server/fullchain.pem','secrets/tls-server/privkey.pem')) {
        Assert-RowadProtectedFile (Join-Path $full $relative)
    }
    # These flat operational directories can be empty on first installation.
    # Existing published/queued/log files must retain protected file ACLs too.
    foreach ($relative in @('status','backup-commands','logs')) {
        foreach ($file in @(Get-ChildItem -LiteralPath (Join-Path $full $relative) -Force -File)) {
            Assert-RowadProtectedFile $file.FullName
        }
    }
}

function Save-RowadSetupConfiguration([hashtable] $Configuration, [string] $Root = 'C:\RowadData') {
    $parent = Join-Path $Root 'config'
    Assert-RowadProtectedDirectory $parent
    $path = Join-Path $parent 'setup.json'
    if (Test-Path -LiteralPath $path) {
        Assert-RowadProtectedFile $path
        $existing = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable -DateKind String
        if ((Get-RowadIdentityHash $existing) -ne (Get-RowadIdentityHash $Configuration)) {
            throw 'ROWAD_STORAGE: existing canonical setup configuration differs; review without overwriting.'
        }
        return
    }
    $bytes = [Text.UTF8Encoding]::new($false).GetBytes(($Configuration | ConvertTo-Json -Depth 12) + "`n")
    $stream = [IO.FileStream]::new($path,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
    try { $stream.Write($bytes,0,$bytes.Length); $stream.Flush($true) } finally { $stream.Dispose() }
    Assert-RowadProtectedFile $path
}

function Get-RowadIdentityHash([object] $Value) {
    function Canonical([object] $Item) {
        if ($Item -is [Collections.IDictionary]) {
            $ordered = [ordered]@{}
            foreach ($key in @($Item.Keys | Sort-Object -CaseSensitive)) { $ordered[$key] = Canonical $Item[$key] }
            return $ordered
        }
        if ($Item -is [array]) { return ,@($Item | ForEach-Object { Canonical $_ }) }
        return $Item
    }
    $json = Canonical $Value | ConvertTo-Json -Depth 60 -Compress
    return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($json))).ToLowerInvariant()
}

function Get-RowadReleaseIdentityState([string] $Root = 'C:\RowadData') {
    foreach ($directory in @($Root,(Join-Path $Root 'config'),(Join-Path $Root 'config/release'))) {
        Assert-RowadProtectedDirectory $directory
    }
    $releaseRoot = Join-Path $Root 'config/release'
    $compose = Join-Path $releaseRoot 'compose.yaml'
    $envFile = Join-Path $releaseRoot 'production.env'
    $manifestPath = Join-Path $releaseRoot 'manifest.json'
    foreach ($file in @($compose,$envFile,$manifestPath)) { Assert-RowadProtectedFile $file }
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    if ($manifest.status -cne 'FINAL_PENDING_APPROVAL' -or -not $manifest.releaseId) {
        throw 'ROWAD_IDENTITY: installed release manifest is invalid; do not initialize another installation.'
    }
    $arguments = @('compose','--project-directory',$releaseRoot,'--env-file',$envFile,
        '-p','rowad','-f',$compose)
    $model = (Invoke-RowadStorageDocker -Arguments ($arguments + @('config','--no-env-resolution','--format','json')) | Out-String) | ConvertFrom-Json -AsHashtable -DateKind String
    Assert-RowadPostgresVolumeModel -Model $model -VolumeName 'rowad_pgdata'
    if ($model.name -cne 'rowad' -or $model.services.app.environment.ROWAD_DB_URL -cne 'jdbc:postgresql://db:5432/rowad') {
        throw 'ROWAD_IDENTITY: production project or database routing differs.'
    }
    $dbImages = @($manifest.images | Where-Object service -eq 'db')
    if ($dbImages.Count -ne 1 -or $dbImages[0].imageId -cnotmatch '^sha256:[a-f0-9]{64}$' -or
        $model.services.db.image -cnotmatch '^postgres:17\.11-bookworm@sha256:[a-f0-9]{64}$') {
        throw 'ROWAD_IDENTITY: database image differs from the installed release.'
    }
    return @{root=$Root; manifest=$manifest; model=$model; composeArguments=$arguments;
        configuration=@{composeSha256=(Get-FileHash -LiteralPath $compose).Hash.ToLowerInvariant();
            envSha256=(Get-FileHash -LiteralPath $envFile).Hash.ToLowerInvariant();
            manifestSha256=(Get-FileHash -LiteralPath $manifestPath).Hash.ToLowerInvariant();
            resolvedModelSha256=Get-RowadIdentityHash $model}}
}

function Get-RowadPostgresStorageIdentity {
    $engine = (Invoke-RowadStorageDocker -Arguments @('info','--format','{{.ID}}') | Out-String).Trim()
    if ([string]::IsNullOrWhiteSpace($engine)) { throw 'ROWAD_IDENTITY: Docker daemon identity is unavailable.' }
    # Select metadata only; never serialize environment variables or credentials.
    $format = '{"name":{{json .Name}},"driver":{{json .Driver}},"scope":{{json .Scope}},"createdAt":{{json .CreatedAt}},"mountpoint":{{json .Mountpoint}},"optionsCount":{{len .Options}},"installationLabel":{{json (index .Labels "rowad.installation-id")}},"firstInstallLabel":{{json (index .Labels "rowad.first-install")}}}'
    $volume = (Invoke-RowadStorageDocker -Arguments @('volume','inspect','rowad_pgdata','--format',$format) | Out-String) | ConvertFrom-Json -AsHashtable -DateKind String
    if ($volume.name -cne 'rowad_pgdata' -or $volume.driver -cne 'local' -or $volume.scope -cne 'local' -or
        -not $volume.createdAt -or -not $volume.mountpoint -or $volume.optionsCount -ne 0) {
        throw 'ROWAD_IDENTITY: production volume identity is incomplete or unexpected.'
    }
    $label = [string]$volume['installationLabel']
    if (-not $label -and [string]$volume['firstInstallLabel'] -cmatch '^[a-f0-9]{32}$') {
        $label = [guid]::ParseExact($volume.firstInstallLabel,'N').ToString('D')
    }
    if ($label -cnotmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$') {
        throw 'ROWAD_IDENTITY: volume has no verified installation label; independent recovery review is required.'
    }
    $volume.Remove('installationLabel'); $volume.Remove('firstInstallLabel')
    $volume.installationId = $label
    return @{dockerEngineId=$engine; volume=$volume}
}

function Get-RowadIdentityDbContainer([hashtable] $State, [hashtable] $Storage, [switch] $RequireRunning) {
    $ids = @(Invoke-RowadStorageDocker -Arguments @('ps','-a','--no-trunc',
        '--filter','label=com.docker.compose.project=rowad','--filter','label=com.docker.compose.service=db',
        '--filter','label=com.docker.compose.oneoff=False','--format','{{.ID}}'))
    if ($ids.Count -eq 0 -and -not $RequireRunning) { return $null }
    if ($ids.Count -ne 1 -or $ids[0] -cnotmatch '^[a-f0-9]{64}$') {
        throw 'ROWAD_IDENTITY: exactly one production database container is required.'
    }
    $format = '{"id":{{json .Id}},"image":{{json .Image}},"running":{{json .State.Running}},"labels":{{json .Config.Labels}},"mounts":{{json .Mounts}}}'
    $container = (Invoke-RowadStorageDocker -Arguments @('inspect','--format',$format,$ids[0]) | Out-String) | ConvertFrom-Json -AsHashtable -DateKind String
    $dbImage = @($State.manifest.images | Where-Object service -eq 'db')[0].imageId
    $mounts = @($container.mounts | Where-Object Destination -eq '/var/lib/postgresql/data')
    if ($container.id -cne $ids[0] -or $container.image -cne $dbImage -or
        $container.labels['com.docker.compose.project'] -cne 'rowad' -or
        $container.labels['com.docker.compose.service'] -cne 'db' -or
        ($RequireRunning -and -not $container.running) -or $mounts.Count -ne 1 -or
        $mounts[0].Type -cne 'volume' -or $mounts[0].Name -cne 'rowad_pgdata' -or
        $mounts[0].Source -cne $Storage.volume.mountpoint -or $mounts[0].RW -ne $true -or
        @($container.mounts | Where-Object { $_.Destination.StartsWith('/var/lib/postgresql/data/') }).Count -ne 0) {
        throw 'ROWAD_IDENTITY: effective database container/image/mount differs from this installation.'
    }
    return $container
}

function Get-RowadLiveDatabaseIdentity([hashtable] $State, [hashtable] $Storage, [string] $ExpectedSchemaVersion) {
    $container = Get-RowadIdentityDbContainer -State $State -Storage $Storage -RequireRunning
    $query = "SELECT (SELECT system_identifier FROM pg_catalog.pg_control_system())::text || '|' || (SELECT oid::text FROM pg_catalog.pg_database WHERE datname=pg_catalog.current_database()) || '|' || pg_catalog.current_setting('data_directory') || '|' || (SELECT version FROM public.flyway_schema_history WHERE success=true ORDER BY installed_rank DESC LIMIT 1)"
    $row = (Invoke-RowadStorageDocker -Arguments @('exec','-u','postgres',$container.id,
        'psql','-X','-A','-t','-h','/var/run/postgresql','-p','5432','-U','postgres',
        '-v','ON_ERROR_STOP=1','-d','rowad','-c',$query) | Out-String).Trim()
    $parts = $row -split '\|'
    if ($parts.Count -ne 4 -or $parts[0] -cnotmatch '^[1-9][0-9]{0,19}$' -or
        $parts[1] -cnotmatch '^[1-9][0-9]{0,9}$' -or $parts[2] -cne '/var/lib/postgresql/data' -or
        $parts[3] -cne $ExpectedSchemaVersion) {
        throw 'ROWAD_IDENTITY: database identity/schema is missing or unexpected; do not initialize or reseed it.'
    }
    return @{name='rowad'; systemIdentifier=$parts[0]; oid=$parts[1]; dataDirectory=$parts[2]}
}

function New-RowadInstallationIdentity([string] $Root, [string] $ExpectedSchemaVersion,
        [string] $InstallationId) {
    # Enrollment is only called by verified first install or acknowledged recovery.
    $state = Get-RowadReleaseIdentityState -Root $Root
    $storage = Get-RowadPostgresStorageIdentity
    if (-not $InstallationId) { $InstallationId = $storage.volume.installationId }
    if ($InstallationId -cne $storage.volume.installationId) { throw 'ROWAD_IDENTITY: enrollment cannot change the installation ID.' }
    $database = Get-RowadLiveDatabaseIdentity -State $state -Storage $storage -ExpectedSchemaVersion $ExpectedSchemaVersion
    return @{version=1; installationId=$InstallationId; composeProject='rowad';
        dockerEngineId=$storage.dockerEngineId; volume=$storage.volume; database=$database;
        configuration=$state.configuration}
}

function Assert-RowadInstallationIdentity {
    param([ValidateSet('Configuration','Storage','Running')] [string] $Mode = 'Running',
        [string] $Root = 'C:\RowadData', [string] $AppContainerId)
    $markerPath = Join-Path $Root 'config/installation.json'
    Assert-RowadProtectedFile $markerPath
    $marker = Get-Content -LiteralPath $markerPath -Raw | ConvertFrom-Json -AsHashtable -DateKind String
    $identity = $marker['identity']
    if (-not $identity -or $identity.version -ne 1 -or
        $identity.installationId -cnotmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$' -or
        $identity.composeProject -cne 'rowad' -or $identity.database.name -cne 'rowad' -or
        $identity.volume.name -cne 'rowad_pgdata' -or $identity.volume.installationId -cne $identity.installationId -or
        -not ([string]$marker.hostDataRoot).Equals($Root,[StringComparison]::OrdinalIgnoreCase) -or
        $marker.schemaVersion -cnotmatch '^[0-9]+([._][0-9]+)*$') {
        throw 'ROWAD_IDENTITY: installation marker lacks a verified identity; stop for independent installation/recovery review.'
    }
    $state = Get-RowadReleaseIdentityState -Root $Root
    if ($marker.releaseId -cne $state.manifest.releaseId -or
        $marker.releaseManifestSha256 -cne $state.configuration.manifestSha256 -or
        (Get-RowadIdentityHash $identity.configuration) -cne (Get-RowadIdentityHash $state.configuration)) {
        throw 'ROWAD_IDENTITY: installed release/configuration changed; do not accept a second installation or silently refresh the marker.'
    }
    if ($Mode -eq 'Configuration') { return $marker }
    $storage = Get-RowadPostgresStorageIdentity
    if ($identity.dockerEngineId -cne $storage.dockerEngineId -or
        (Get-RowadIdentityHash $identity.volume) -cne (Get-RowadIdentityHash $storage.volume)) {
        throw 'ROWAD_IDENTITY: Docker daemon or persistent volume identity changed; recovery review is required.'
    }
    if ($Mode -eq 'Running') {
        $database = Get-RowadLiveDatabaseIdentity -State $state -Storage $storage -ExpectedSchemaVersion $marker.schemaVersion
        if ((Get-RowadIdentityHash $identity.database) -cne (Get-RowadIdentityHash $database)) {
            throw 'ROWAD_IDENTITY: PostgreSQL cluster/database identity changed; an empty or different database must not be accepted.'
        }
    } else {
        $null = Get-RowadIdentityDbContainer -State $state -Storage $storage
        # Compose resolves the declared external volume; never invoke initdb or
        # a raw docker mount that could implicitly create a missing named volume.
        $control = Invoke-RowadStorageDocker -Arguments ($state.composeArguments +
            @('run','--rm','--no-deps','--pull','never','--env','LC_ALL=C',
                '--volume','rowad_pgdata:/var/lib/postgresql/data:ro','--entrypoint',
                '/usr/lib/postgresql/17/bin/pg_controldata','db','/var/lib/postgresql/data')) | Out-String
        $match = [regex]::Match($control,'(?m)^Database system identifier:\s*([0-9]+)\s*$')
        if (-not $match.Success -or $match.Groups[1].Value -cne $identity.database.systemIdentifier) {
            throw 'ROWAD_IDENTITY: offline PostgreSQL cluster identity differs; database startup refused.'
        }
        $again = Get-RowadPostgresStorageIdentity
        if ((Get-RowadIdentityHash $again) -cne (Get-RowadIdentityHash $storage)) {
            throw 'ROWAD_IDENTITY: storage changed during verification; startup refused.'
        }
    }
    if ($AppContainerId) {
        $apps = @(Invoke-RowadStorageDocker -Arguments @('ps','--no-trunc',
            '--filter','label=com.docker.compose.project=rowad','--filter','label=com.docker.compose.service=app',
            '--filter','label=com.docker.compose.oneoff=False','--format','{{.ID}}'))
        if ($apps.Count -ne 1 -or $apps[0] -cne $AppContainerId) {
            throw 'ROWAD_IDENTITY: maintenance must target the sole installed production application.'
        }
        # Emit only an expected/unexpected route flag, never raw environment values.
        $format = '{{.Image}}|{{ index .Config.Labels "com.docker.compose.project" }}|{{ index .Config.Labels "com.docker.compose.service" }}|{{range .Config.Env}}{{if eq (index (split . "=") 0) "ROWAD_DB_URL"}}{{if eq . "ROWAD_DB_URL=jdbc:postgresql://db:5432/rowad"}}expected{{else}}unexpected{{end}}{{end}}{{end}}'
        $app = (Invoke-RowadStorageDocker -Arguments @('inspect','--format',$format,$AppContainerId) | Out-String).Trim()
        $expected = @($state.manifest.images | Where-Object service -eq 'app')
        if ($expected.Count -ne 1 -or $app -cne "$($expected[0].imageId)|rowad|app|expected") {
            throw 'ROWAD_IDENTITY: maintenance target is not the installed production application.'
        }
    }
    return $marker
}

function Assert-RowadRecoveryInstallationIdentity([hashtable] $Manifest, [hashtable] $Marker) {
    $source = $Manifest['installationIdentity']
    if (-not $source -or $source.version -ne 1 -or
        $source.installationId -cne $Marker.identity.installationId -or
        $source.composeProject -cne 'rowad' -or $source.database.name -cne 'rowad' -or
        $source.volume.name -cne 'rowad_pgdata') {
        throw 'ROWAD_IDENTITY: snapshot belongs to an unbound or different installation; recovery review is required.'
    }
}

function Write-RowadAtomicJson([string] $Path, [object] $Value) {
    $parent = Split-Path -Parent $Path
    Assert-RowadProtectedDirectory $parent
    $temporary = Join-Path $parent ([IO.Path]::GetFileName($Path) + '.' + [guid]::NewGuid().ToString('N') + '.tmp')
    $bytes = [Text.UTF8Encoding]::new($false).GetBytes(($Value | ConvertTo-Json -Compress -Depth 6) + "`n")
    try {
        $stream = [IO.FileStream]::new($temporary, [IO.FileMode]::CreateNew,
            [IO.FileAccess]::Write, [IO.FileShare]::None)
        try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) }
        finally { $stream.Dispose() }
        [IO.File]::Move($temporary, $Path, $true)
    } finally {
        [Array]::Clear($bytes, 0, $bytes.Length)
        if (Test-Path -LiteralPath $temporary -PathType Leaf) {
            Remove-Item -LiteralPath $temporary -Force
        }
    }
}

function Rotate-RowadRunEvents([string]$Directory,[long]$IncomingBytes,[long]$LimitBytes=10485760) {
    if ($IncomingBytes -lt 1 -or $IncomingBytes -gt 8192 -or $LimitBytes -lt $IncomingBytes) { throw 'Run event exceeds its safe bound.' }
    Assert-RowadProtectedDirectory $Directory
    $paths=@('events.jsonl','events.1.jsonl','events.2.jsonl') | ForEach-Object { Join-Path $Directory $_ }
    foreach ($path in $paths) { if (Test-Path -LiteralPath $path) { Assert-RowadProtectedFile $path } }
    if ((Test-Path -LiteralPath $paths[0]) -and (Get-Item -LiteralPath $paths[0]).Length+$IncomingBytes -gt $LimitBytes) {
        if (Test-Path -LiteralPath $paths[2]) { Remove-Item -LiteralPath $paths[2] -Force }
        if (Test-Path -LiteralPath $paths[1]) { Move-Item -LiteralPath $paths[1] -Destination $paths[2] }
        Move-Item -LiteralPath $paths[0] -Destination $paths[1]
    }
}

function Remove-RowadExpiredRunDiagnostics([string]$Root='C:\RowadData',[int]$KeepCompleted=200,[int]$Days=30) {
    if ($KeepCompleted -lt 1 -or $Days -lt 1) { throw 'Invalid run retention policy.' }
    $full=Assert-RowadUnsyncedLocalPath -Path $Root -Label 'Run diagnostics'
    if (-not $full.Equals('C:\RowadData',[StringComparison]::OrdinalIgnoreCase)) {
        if ($full -notmatch '^C:\\RowadBuildCache\\disposable\\operations-167\\[a-f0-9]{32}$' -or
            -not (Test-Path -LiteralPath (Join-Path $full 'ROWAD_OPERATIONS167_DISPOSABLE.marker')) -or
            (Get-Content -LiteralPath (Join-Path $full 'ROWAD_OPERATIONS167_DISPOSABLE.marker') -Raw).Trim() -ne 'ROWAD_OPERATIONS167_DISPOSABLE_V1') {
            throw 'Run retention requires the approved root or marked disposable probe.'
        }
    }
    Assert-RowadProtectedDirectory $full
    $runs=Join-Path $full 'runs'; Assert-RowadProtectedDirectory $runs
    $candidates=@(foreach ($directory in Get-ChildItem -LiteralPath $runs -Directory -Force) {
        try {
            if ($directory.Name -notmatch '^([a-z][a-z0-9-]{1,31})-([a-f0-9]{32})$') { continue }
            $operation=$Matches[1];$id=$Matches[2]
            if (-not $directory.Parent.FullName.Equals($runs,[StringComparison]::OrdinalIgnoreCase)) { throw 'Run escaped its parent.' }
            Assert-RowadProtectedDirectory $directory.FullName
            $files=@(Get-ChildItem -LiteralPath $directory.FullName -Force)
            if (@($files | Where-Object { $_.PSIsContainer -or $_.Name -notin @('status.json','events.jsonl','events.1.jsonl','events.2.jsonl') }).Count) { continue }
            foreach ($file in $files) { Assert-RowadProtectedFile $file.FullName }
            $status=Join-Path $directory.FullName 'status.json'
            if (-not (Test-Path -LiteralPath $status -PathType Leaf) -or (Get-Item -LiteralPath $status).Length -gt 8192) { continue }
            $body=Get-Content -LiteralPath $status -Raw
            $document=[Text.Json.JsonDocument]::Parse($body)
            try {
                if ($document.RootElement.ValueKind -ne [Text.Json.JsonValueKind]::Object) { continue }
                $names=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
                foreach ($property in $document.RootElement.EnumerateObject()) {
                    if (-not $names.Add($property.Name) -or $property.Name -notin @('schemaVersion','operation','runId','state','step','exitCode','startedAtUtc','updatedAtUtc','failureCode')) {
                        throw 'Unknown or duplicate run-status field.'
                    }
                }
            } finally { $document.Dispose() }
            $record=$body | ConvertFrom-Json
            if (($record.schemaVersion -isnot [int] -and $record.schemaVersion -isnot [long]) -or
                $record.schemaVersion -ne 1 -or $record.operation -ne $operation -or $record.runId -ne $id -or
                $record.state -notin @('FAILED','SUCCEEDED','PREFLIGHT_SUCCEEDED','VERIFIED','PROBE_SUCCEEDED','DUMP_SUCCEEDED','RECOVERY_SET_VERIFIED')) { continue }
            $at=[DateTimeOffset]::Parse($record.updatedAtUtc)
            if ($at -gt [DateTimeOffset]::UtcNow.AddDays(-1)) { continue }
            [pscustomobject]@{Directory=$directory.FullName;At=$at;Files=$files}
        } catch { Write-Warning 'Unknown or unsafe run diagnostics retained for protected operator review.' }
    })
    $candidates=@($candidates | Sort-Object At -Descending)
    $removed=0
    for ($index=0;$index -lt $candidates.Count;$index++) {
        $candidate=$candidates[$index]
        if ($index -lt $KeepCompleted -and $candidate.At -ge [DateTimeOffset]::UtcNow.AddDays(-$Days)) { continue }
        # A flat, validated diagnostics-only directory; never recurse into arbitrary run artifacts.
        Assert-RowadProtectedDirectory $candidate.Directory
        foreach ($file in $candidate.Files) { Assert-RowadProtectedFile $file.FullName }
        foreach ($file in $candidate.Files) { Remove-Item -LiteralPath $file.FullName -Force }
        [IO.Directory]::Delete($candidate.Directory,$false)
        $removed++
    }
    return $removed
}

function Add-RowadRunEvent([object] $Run, [object] $Value) {
    Assert-RowadProtectedDirectory $Run.RunDirectory
    $path = Join-Path $Run.RunDirectory 'events.jsonl'
    $bytes = [Text.UTF8Encoding]::new($false).GetBytes(($Value | ConvertTo-Json -Compress -Depth 6) + "`n")
    try {
        Rotate-RowadRunEvents -Directory $Run.RunDirectory -IncomingBytes $bytes.Length
        $stream = [IO.FileStream]::new($path, [IO.FileMode]::Append,
            [IO.FileAccess]::Write, [IO.FileShare]::None)
        try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) }
        finally { $stream.Dispose() }
    } finally { [Array]::Clear($bytes, 0, $bytes.Length) }
}

function Start-RowadScriptRun {
    param(
        [Parameter(Mandatory)] [ValidatePattern('^[a-z][a-z0-9-]{1,31}$')] [string] $Operation,
        [string] $Root = 'C:\RowadData',
        [switch] $DisposableTest
    )
    if ($PSVersionTable.PSVersion.Major -lt 7 -or -not [Environment]::Is64BitProcess -or
        -not [Runtime.InteropServices.RuntimeInformation]::IsOSPlatform(
            [Runtime.InteropServices.OSPlatform]::Windows)) {
        throw 'Operator scripts require Windows x64 and PowerShell 7; execution policy is not changed.'
    }
    $full = [IO.Path]::GetFullPath($Root).TrimEnd('\')
    $cursor = $full
    while ($cursor -and (Test-Path -LiteralPath $cursor)) {
        if ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw 'A reparse point is not permitted in a run/status path.'
        }
        $parent = Split-Path -Parent $cursor
        if (-not $parent -or $parent -eq $cursor) { break }
        $cursor = $parent
    }
    if ($DisposableTest) {
        $legacy = $full.StartsWith('C:\RowadBuildCache\disposable\19-04-script-test\',
            [StringComparison]::OrdinalIgnoreCase) -or
            $full.Equals('C:\RowadBuildCache\disposable\19-04-script-test',
            [StringComparison]::OrdinalIgnoreCase)
        $preflight = $full -match '^C:\\RowadBuildCache\\disposable\\20-02-preflight-probe\\[a-f0-9]{32}$'
        if (-not ($legacy -or $preflight)) {
            throw 'Disposable script status must stay in an exact marked test tree.'
        }
        $markerName = if ($preflight) { 'ROWAD_DISPOSABLE_PREFLIGHT_TEST.marker' } else { 'ROWAD_DISPOSABLE_SCRIPT_TEST.marker' }
        $markerValue = if ($preflight) { 'ROWAD_DISPOSABLE_PREFLIGHT_TEST_V1' } else { 'ROWAD_DISPOSABLE_SCRIPT_TEST_V1' }
        $marker = Join-Path $full $markerName
        if (-not (Test-Path -LiteralPath $marker -PathType Leaf) -or
            (Get-Content -LiteralPath $marker -Raw).Trim() -ne $markerValue) {
            throw 'The disposable script test marker is required.'
        }
    } elseif (-not $full.Equals('C:\RowadData', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Operator run/status data must remain under C:\RowadData.'
    }
    Assert-RowadProtectedDirectory $full
    $runs = Join-Path $full 'runs'
    $status = Join-Path $full 'status'
    New-RowadProtectedDirectory $runs
    New-RowadProtectedDirectory $status
    if (-not $DisposableTest) {
        try { Remove-RowadExpiredRunDiagnostics -Root $full | Out-Null }
        catch { Write-Warning 'Host diagnostic retention incomplete; inspect protected runs directory.' }
    }
    $id = [guid]::NewGuid().ToString('N')
    $runDirectory = Join-Path $runs "$Operation-$id"
    New-RowadProtectedDirectory $runDirectory
    $run = [pscustomobject]@{
        Operation = $Operation
        RunId = $id
        RunDirectory = $runDirectory
        StatusPath = (Join-Path $status "$Operation-last-run.json")
        StartedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        Failed = $false
        Completed = $false
    }
    Write-RowadRunState -Run $run -State RUNNING -Step 'begin'
    $script:RowadOwnedRuns.Add($id, $runDirectory)
    return $run
}

function Write-RowadRunState {
    param(
        [Parameter(Mandatory)] [object] $Run,
        [Parameter(Mandatory)] [ValidateSet('RUNNING','FAILED','SUCCEEDED','PREFLIGHT_SUCCEEDED','VERIFIED','PROBE_SUCCEEDED','DUMP_SUCCEEDED','RECOVERY_SET_VERIFIED')]
        [string] $State,
        [Parameter(Mandatory)] [ValidatePattern('^[A-Za-z0-9_.-]{1,64}$')] [string] $Step,
        [int] $ExitCode = 0,
        [ValidateSet('STATUS_UNAVAILABLE','DOCKER_UNAVAILABLE','BACKUP_FAILED','NEW_POINT_NOT_VERIFIED','RETENTION_FAILED')]
        [string] $FailureCode
    )
    if ($Run.Completed) { throw 'Run status is already final.' }
    if ($State -eq 'FAILED') { $Run.Failed = $true }
    if ($Run.Failed -and $State -ne 'FAILED') {
        throw 'A failed command cannot be marked successful.'
    }
    $record = [ordered]@{
        schemaVersion = 1
        operation = $Run.Operation
        runId = $Run.RunId
        state = $State
        step = $Step
        exitCode = $ExitCode
        startedAtUtc = $Run.StartedAtUtc
        updatedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    }
    if ($FailureCode) {
        if ($State -ne 'FAILED') { throw 'A failure code requires a failed run state.' }
        $record['failureCode'] = $FailureCode
    }
    Write-RowadAtomicJson -Path (Join-Path $Run.RunDirectory 'status.json') -Value $record
    Write-RowadAtomicJson -Path $Run.StatusPath -Value $record
    Add-RowadRunEvent -Run $Run -Value $record
    if ($State -notin @('RUNNING','FAILED')) { $Run.Completed = $true }
}

function Assert-RowadLastExit {
    param([Parameter(Mandatory)] [object] $Run,
        [Parameter(Mandatory)] [ValidatePattern('^[A-Za-z0-9_.-]{1,64}$')] [string] $Step,
        [Parameter(Mandatory)] [int] $ExitCode)
    if ($ExitCode -ne 0) {
        Write-RowadRunState -Run $Run -State FAILED -Step $Step -ExitCode $ExitCode
        throw "External step $Step failed (exit $ExitCode). See protected run status."
    }
    Write-RowadRunState -Run $Run -State RUNNING -Step $Step
}

function Invoke-RowadExternal {
    param([Parameter(Mandatory)] [object] $Run,
        [Parameter(Mandatory)] [ValidatePattern('^[A-Za-z0-9_.-]{1,64}$')] [string] $Step,
        [Parameter(Mandatory)] [string] $Executable,
        [string[]] $Arguments = @(),
        [string] $BinaryOutputPath,
        [string] $ApprovedBinaryRoot)
    if ($Run.Failed -or $Run.Completed) { throw 'Cannot execute a step in a failed or completed run.' }
    $output = [IO.Stream]::Null
    $process = $null
    try {
        if (-not (Test-Path -LiteralPath $Executable -PathType Leaf)) { throw "External step $Step has no executable." }
        if ($BinaryOutputPath) {
            if (-not $ApprovedBinaryRoot) { throw 'A binary output root must be named explicitly.' }
            $root = [IO.Path]::GetFullPath($ApprovedBinaryRoot).TrimEnd('\')
            Assert-RowadProtectedDirectory $root
            $target = [IO.Path]::GetFullPath($BinaryOutputPath)
            if (-not $target.EndsWith('.partial', [StringComparison]::OrdinalIgnoreCase) -or
                -not $target.StartsWith($root + '\', [StringComparison]::OrdinalIgnoreCase) -or
                -not [IO.Path]::GetDirectoryName($target).Equals($root, [StringComparison]::OrdinalIgnoreCase)) {
                throw 'Binary output must be a direct child of the approved staging root.'
            }
            $output = [IO.FileStream]::new($target, [IO.FileMode]::CreateNew,
                [IO.FileAccess]::Write, [IO.FileShare]::None)
        }
        $start = [Diagnostics.ProcessStartInfo]::new($Executable)
        $start.UseShellExecute = $false
        $start.CreateNoWindow = $true
        $start.RedirectStandardOutput = $true
        $start.RedirectStandardError = $true
        foreach ($argument in $Arguments) { [void]$start.ArgumentList.Add($argument) }
        $process = [Diagnostics.Process]::new()
        $process.StartInfo = $start
        Write-RowadRunState -Run $Run -State RUNNING -Step $Step
        if (-not $process.Start()) { throw "External step $Step did not start." }
        $stdout = $process.StandardOutput.BaseStream.CopyToAsync($output)
        $stderr = $process.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
        $process.WaitForExit()
        [void]$stdout.GetAwaiter().GetResult()
        [void]$stderr.GetAwaiter().GetResult()
        if ($output -ne [IO.Stream]::Null) { $output.Flush($true) }
        Assert-RowadLastExit -Run $Run -Step $Step -ExitCode $process.ExitCode
    } catch {
        if (-not $Run.Failed) { Write-RowadRunState -Run $Run -State FAILED -Step $Step -ExitCode 1 }
        throw
    } finally {
        if ($process) { $process.Dispose() }
        if ($output -ne [IO.Stream]::Null) { $output.Dispose() }
    }
}

function Remove-RowadOwnedRunDirectory {
    param([Parameter(Mandatory)] [object] $Run)
    if (-not $script:RowadOwnedRuns.ContainsKey([string]$Run.RunId) -or
        -not $script:RowadOwnedRuns[[string]$Run.RunId].Equals(
            [string]$Run.RunDirectory, [StringComparison]::OrdinalIgnoreCase) -or
        -not ($Run.Completed -or $Run.Failed)) {
        throw 'Only a final run created by this script process may be cleaned.'
    }
    $runs = Split-Path -Parent $Run.RunDirectory
    Assert-RowadProtectedDirectory $runs
    if ([IO.Path]::GetFileName($Run.RunDirectory) -ne "$($Run.Operation)-$($Run.RunId)" -or
        -not [IO.Path]::GetDirectoryName($Run.RunDirectory).Equals($runs, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Cleanup target is not the exact script-owned run directory.'
    }
    Assert-RowadProtectedDirectory $Run.RunDirectory
    if (@(Get-ChildItem -LiteralPath $Run.RunDirectory -Force -Recurse -ErrorAction Stop |
            Where-Object { $_.Attributes -band [IO.FileAttributes]::ReparsePoint }).Count -gt 0) {
        throw 'Refusing cleanup of a run containing a reparse point.'
    }
    Remove-Item -LiteralPath $Run.RunDirectory -Recurse -Force
    [void]$script:RowadOwnedRuns.Remove([string]$Run.RunId)
}
function Test-RowadSetupUsername([string] $Username) {
    # Keep setup's ASCII account contract and admit the assigned email login.
    # Bootstrap applies UsernameNormalizer again before any database write.
    if ($Username -cnotmatch '^[A-Za-z][A-Za-z0-9._@-]{1,62}[A-Za-z0-9]$') { return $false }
    $at = $Username.IndexOf('@')
    if ($at -ge 0 -and ($at -ne $Username.LastIndexOf('@') -or
            $Username[$at-1] -eq '.' -or $Username[$at+1] -eq '.' -or
            $Username.Contains('..') -or -not $Username.Substring($at+1).Contains('.'))) { return $false }
    return $true
}
