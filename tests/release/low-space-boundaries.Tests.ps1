[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
if ($ResultPath -and (Test-Path -LiteralPath $ResultPath)) { throw 'Use a fresh result path.' }
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
$root=Join-Path 'C:\RowadBuildCache\disposable' ('low-space-165-'+[guid]::NewGuid().ToString('N'))
New-RowadProtectedDirectory $root
$checks=[Collections.Generic.List[object]]::new()
$record=[ordered]@{instruction=165;state='RUNNING';startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');
    fixtureRoot=$root;productionTouched=$false;diskFilled=$false;appStarted=$false;limitsChanged=$false;
    installedAcceptance='NOT_RUN';capacityQualified=$false;paths=@();checks=@();source=@()}
function Check([string]$Name,[scriptblock]$Action) {
    & $Action
    $checks.Add(@{name=$Name;state='PASS'})
    Write-Output "PASS $Name"
}
try {
    $backupConfig='C:\RowadData\config\backup-repository.config.json'
    $backupPath=Join-Path ([Environment]::GetFolderPath('DesktopDirectory')) 'نسخ_رواد_الاحتياطية'
    if (Test-Path -LiteralPath $backupConfig -PathType Leaf) {
        $publicConfig=Get-Content -LiteralPath $backupConfig -Raw | ConvertFrom-Json
        $backupPath=[string]$publicConfig.repositoryPath
    }
    foreach ($entry in @(
        @{role='uploads';path='C:\RowadData\uploads'},
        @{role='staging';path='C:\RowadData\backup-staging'},
        @{role='backup-candidate';path=$backupPath},
        @{role='docker-data-disk-candidate';path=(Join-Path $env:LOCALAPPDATA 'Docker\wsl\disk\docker_data.vhdx')},
        @{role='unrelated-volume-control';path='D:\'})) {
        $record.paths+=@{role=$entry.role;storage=(Get-RowadPathStorage $entry.path)}
    }
    $upload=@($record.paths | Where-Object role -eq uploads)[0].storage
    $staging=@($record.paths | Where-Object role -eq staging)[0].storage
    $repository=@($record.paths | Where-Object role -eq backup-candidate)[0].storage
    $other=@($record.paths | Where-Object role -eq unrelated-volume-control)[0].storage
    Check 'actual selected paths map to containing Windows volume identities' {
        foreach ($entry in $record.paths) {
            if (-not $entry.storage.volumeId -or -not $entry.storage.partitions.Count) {
                throw 'Containing-volume mapping incomplete.'
            }
        }
        if ($upload.volumeId -eq $other.volumeId) { throw 'D: cannot be an unrelated-volume control.' }
    }
    $record.backupRunConfigExists=Test-Path -LiteralPath 'C:\RowadData\config\backup-run.json'
    $record.repositoryCandidateExists=$repository.exists
    $record.databaseMountVerified=$false
    $record.thresholds=@{uploadHostWarningFreeBytes=[long][Math]::Floor([decimal]$upload.sizeBytes/5);
        uploadHostCriticalFreeBytes=[long][Math]::Floor([decimal]$upload.sizeBytes/10);
        uploadReserveRefusalAtOrBelowBytes=71556836480L;
        databaseWarningBytes=8589934592L;databaseCriticalBytes=9663676416L;
        databaseRefusalAtOrAboveBytes=10736369664L;
        sharedBackupRefusalBelowBytes=160285996544L;
        stagingSeparateRequiredBytes=71474836480L;repositorySeparateRequiredBytes=138811160064L}
    $source=Join-Path $repo 'deployment/scripts/Backup-Preflight.ps1'
    $tokens=$null;$errors=$null
    $ast=[Management.Automation.Language.Parser]::ParseFile($source,[ref]$tokens,[ref]$errors)
    if ($errors.Count) { throw 'Preflight source does not parse.' }
    $guardNode=$ast.Find({param($node)
        $node -is [Management.Automation.Language.IfStatementAst] -and
        $node.Extent.Text.StartsWith('if ($stagingStorage.volumeId -eq $repositoryStorage.volumeId)')},$true)
    if (-not $guardNode) { throw 'Actual preflight capacity guard missing.' }
    $guard=[scriptblock]::Create($guardNode.Extent.Text)
    [IO.File]::WriteAllText((Join-Path $root 'executed-preflight-capacity-block.ps1'),$guardNode.Extent.Text)
    $stagingNeed=21474836480L;$repositoryNeed=88811160064L;$reserve=50000000000L
    function Boundary([string]$Name,[long]$StageFree,[long]$RepoFree,[bool]$SameVolume,[bool]$MustRefuse) {
        $stagingStorage=@{volumeId=$staging.volumeId;freeBytes=$StageFree}
        $repositoryStorage=@{volumeId=$(if($SameVolume){$staging.volumeId}else{$other.volumeId});freeBytes=$RepoFree}
        $refused=$false
        try { & $guard } catch {
            if ($_.Exception.Message -notmatch '^Insufficient (shared disk space|staging or repository disk space)') { throw }
            $refused=$true
        }
        if ($refused -ne $MustRefuse) { throw "Unexpected decision: $Name" }
        $checks.Add(@{name=$Name;state='PASS';injected=$true;stagingFreeBytes=$StageFree;
            repositoryFreeBytes=$RepoFree;sameVolume=$SameVolume;refused=$refused})
        Write-Output "PASS $Name"
    }
    $shared=$stagingNeed+$repositoryNeed+$reserve
    foreach ($delta in @(-1L,0L,1L)) {
        Boundary "shared-volume floor offset $delta bytes" ($shared+$delta) ($shared+$delta) $true ($delta -lt 0)
    }
    foreach ($delta in @(-1L,0L,1L)) {
        Boundary "separate staging floor offset $delta bytes; unrelated repository remains healthy" `
            ($stagingNeed+$reserve+$delta) $other.freeBytes $false ($delta -lt 0)
        Boundary "separate repository floor offset $delta bytes; unrelated staging remains healthy" `
            $staging.freeBytes ($repositoryNeed+$reserve+$delta) $false ($delta -lt 0)
    }
    Boundary 'empty staging refuses despite healthy unrelated partition' 0 $other.freeBytes $false $true
    Boundary 'empty repository refuses despite healthy unrelated partition' $staging.freeBytes 0 $false $true
    $criticalFree=$record.thresholds.uploadHostCriticalFreeBytes
    Boundary 'backup refuses at the host critical level where upload-only Java check still admits' `
        $criticalFree $criticalFree $true $true
    Boundary 'actual measured selected-volume free space clears arithmetic only' $staging.freeBytes $repository.freeBytes `
        ($staging.volumeId -eq $repository.volumeId) $false
    Check 'missing containing-volume measurement throws rather than substituting another drive' {
        function Get-Volume { throw 'INJECTED_VOLUME_QUERY_UNAVAILABLE' }
        $refused=$false
        try { Get-RowadPathStorage 'C:\RowadData\uploads' | Out-Null }
        catch {
            if ($_.Exception.Message -notlike '*INJECTED_VOLUME_QUERY_UNAVAILABLE*') { throw }
            $refused=$true
        }
        if (-not $refused) { throw 'Missing measurement was silently accepted.' }
    }
    foreach ($relative in @('deployment/scripts/common.ps1','deployment/scripts/Backup-Preflight.ps1',
        'deployment/scripts/Measure-FileHostDisk.ps1','deployment/scripts/Measure-BackupDisk.ps1',
        'backend/src/main/java/com/rowad/operations/StorageCapacityService.java',
        'backend/src/main/java/com/rowad/operations/HostStatusReader.java',
        'backend/src/main/java/com/rowad/operations/BusinessMutationInterceptor.java',
        'backend/src/main/java/com/rowad/operations/BackupDiskStatusReader.java',
        'frontend/src/features/operations/OperationsPage.tsx',
        'backend/src/test/java/com/rowad/operations/StorageCapacityThresholdTests.java',
        'tests/release/low-space-boundaries.Tests.ps1')) {
        $record.source+=@{path=$relative;sha256=(Get-FileHash -LiteralPath (Join-Path $repo $relative)).Hash.ToLowerInvariant()}
    }
    $record.state='PASS_SOURCE_BOUNDARIES_AND_HOST_MAPPING_INSTALLED_ACCEPTANCE_NOT_RUN'
} catch { $record.state='FAIL';$record.error=$_.Exception.Message;throw }
finally {
    $record.checks=$checks.ToArray();$record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
    $record | ConvertTo-Json -Depth 18 | Set-Content -LiteralPath (Join-Path $root 'result.json') -Encoding utf8
    if ($ResultPath) { Copy-Item -LiteralPath (Join-Path $root 'result.json') -Destination $ResultPath }
}
Write-Output "PASS $($checks.Count) checks; source injection, not disk exhaustion or installed acceptance. $root"
