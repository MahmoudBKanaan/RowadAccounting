[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('Versions', 'DumpList', 'References', 'List', 'Backup', 'SnapshotFiles',
        'ProductionSnapshots', 'RetentionPreview', 'RetentionApply', 'Prune', 'Check', 'Restore', 'RestoreStage')]
    [string] $Operation,
    [Parameter(Mandatory = $true)]
    [string] $ImageReference,
    [string] $Generation,
    [string] $SnapshotId,
    [string] $RepositoryPath,
    [string] $Destination,
    [string] $DatabaseName = 'rowad',
    [ValidatePattern('^[a-f0-9]{32}$')]
    [string] $BackupRunId,
    [switch] $DryRun
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Container-Hardening.ps1')
if ($ImageReference -notmatch '^[a-zA-Z0-9._:/-]+@sha256:[0-9a-f]{64}$') {
    throw 'Use an approved, locally loaded digest-pinned maintenance image.'
}
if ($Operation -in @('DumpList', 'References', 'List', 'Backup') -and $Generation -notmatch '^[A-Za-z0-9_-]{1,64}$') {
    throw 'Supply a bounded generation name.'
}
if (($Operation -eq 'Restore' -and $SnapshotId -notmatch '^[a-f0-9]{8,64}$') -or
    ($Operation -in @('SnapshotFiles','RestoreStage') -and
        $SnapshotId -notmatch '^[a-f0-9]{64}$')) {
    throw 'Supply a valid restic snapshot ID.'
}
if ($Operation -in @('DumpList','References') -and $DatabaseName -notmatch '^[a-z][a-z0-9_]{0,62}$') {
    throw 'Invalid database name.'
}

function Assert-LocalDirectory([string] $path) {
    $path=Assert-RowadHardeningMountPath $path
    if (-not (Test-Path -LiteralPath $path -PathType Container)) { throw "Mount directory is missing: $path" }
    return [IO.Path]::GetFullPath($path)
}
function Assert-LocalFile([string] $path) {
    $path=Assert-RowadHardeningMountPath $path
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "Protected secret file is missing: $path" }
    return [IO.Path]::GetFullPath($path)
}
function Assert-RepositoryDirectory([string] $path) {
    $resolved = Assert-LocalDirectory $path
    if ($DryRun) { return $resolved }
    $approvalFile = 'C:\RowadData\config\backup-repository-path.txt'
    if (-not (Test-Path -LiteralPath $approvalFile -PathType Leaf)) {
        throw 'An approved local Desktop backup repository path has not been recorded.'
    }
    $approved = (Get-Content -LiteralPath $approvalFile -Raw).Trim()
    $desktop = [Environment]::GetFolderPath('DesktopDirectory')
    if ($desktop -match '(?i)onedrive' -or
        -not $resolved.Equals([IO.Path]::GetFullPath($approved), [StringComparison]::OrdinalIgnoreCase) -or
        -not ([IO.Path]::GetDirectoryName($resolved)).Equals([IO.Path]::GetFullPath($desktop), [StringComparison]::OrdinalIgnoreCase) -or
        [IO.Path]::GetFileName($resolved) -ne 'نسخ_رواد_الاحتياطية') {
        throw 'Repository must be the approved non-synced Desktop backup folder.'
    }
    return $resolved
}
function Add-Mount([System.Collections.Generic.List[string]] $arguments, [string] $source,
        [string] $target, [bool] $readOnly) {
    $suffix = if ($readOnly) { ',readonly' } else { '' }
    $arguments.Add('--mount')
    $arguments.Add("type=bind,src=$source,dst=$target$suffix")
}

$arguments = [System.Collections.Generic.List[string]]::new()
$arguments.AddRange([string[]](Get-RowadMaintenanceIsolationArguments))
if ($BackupRunId) {
    $arguments.AddRange([string[]]@('--label', "rowad.backup.run-id=$BackupRunId"))
}

$staging = 'C:\RowadData\backup-staging'
$uploads = 'C:\RowadData\uploads'
$backupDbSecret = 'C:\RowadData\secrets\backup-db-password.txt'
$resticSecret = 'C:\RowadData\secrets\backup-repository-password.txt'

if ($Operation -in @('DumpList','References')) {
    $arguments.AddRange([string[]]@('--network', 'rowad_database', '--env', "ROWAD_DATABASE_NAME=$DatabaseName"))
    Add-Mount $arguments (Assert-LocalDirectory $staging) '/staging' $false
    Add-Mount $arguments (Assert-LocalFile $backupDbSecret) '/run/secrets/backup-db-password' $true
} else {
    $arguments.AddRange([string[]]@('--network', 'none'))
    if ($Operation -in @('List', 'Backup', 'Restore')) {
        Add-Mount $arguments (Assert-LocalDirectory $staging) '/staging' ($Operation -ne 'Restore')
    }
    if ($Operation -eq 'Backup') {
        Add-Mount $arguments (Assert-LocalDirectory $uploads) '/uploads' $true
    }
    if ($Operation -eq 'RestoreStage') {
        $target = Assert-LocalDirectory $Destination
        if (-not $target.StartsWith('C:\RowadData\restore-staging\',
                [StringComparison]::OrdinalIgnoreCase)) {
            throw 'Restore stage target must be an isolated child of C:\RowadData\restore-staging.'
        }
        Add-Mount $arguments $target '/restore-stage' $false
    }
    if ($Operation -in @('Backup', 'SnapshotFiles', 'ProductionSnapshots',
            'RetentionPreview', 'RetentionApply', 'Prune', 'Check', 'Restore','RestoreStage')) {
        $repository = Assert-RepositoryDirectory $RepositoryPath
        Add-Mount $arguments $repository '/repository' ($Operation -in @('Restore','RestoreStage'))
        Add-Mount $arguments (Assert-LocalFile $resticSecret) '/run/secrets/restic-password' $true
    }
}

$arguments.Add($ImageReference)
switch ($Operation) {
    'Versions' { $arguments.Add('versions') }
    'DumpList' { $arguments.AddRange([string[]]@('dump-list', $Generation)) }
    'References' { $arguments.AddRange([string[]]@('references', $Generation)) }
    'List' { $arguments.AddRange([string[]]@('list', $Generation)) }
    'Backup' { $arguments.AddRange([string[]]@('backup', $Generation)) }
    'SnapshotFiles' { $arguments.AddRange([string[]]@('snapshot-files', $SnapshotId)) }
    'ProductionSnapshots' { $arguments.Add('production-snapshots') }
    'RetentionPreview' { $arguments.Add('retention-preview') }
    'RetentionApply' { $arguments.Add('retention-apply') }
    'Prune' { $arguments.Add('prune') }
    'Check' { $arguments.Add('check') }
    'Restore' { $arguments.AddRange([string[]]@('restore', $SnapshotId)) }
    'RestoreStage' { $arguments.AddRange([string[]]@('restore-stage', $SnapshotId)) }
}

if ($DryRun) {
    [pscustomobject]@{
        Operation = $Operation
        Network = if ($Operation -in @('DumpList','References')) { 'rowad_database' } else { 'none' }
        BindMountCount = @($arguments | Where-Object { $_ -like 'type=bind,*' }).Count
        Memory = '256m'
        CpuLimit = '0.50'
        ReadOnlyRoot = $true
        PullPolicy = 'never'
        DockerSocketMounted = $false
        DockerArguments = @($arguments)
    }
    return
}

& docker @arguments
if ($LASTEXITCODE -ne 0) { throw "Maintenance $Operation failed with exit code $LASTEXITCODE" }
