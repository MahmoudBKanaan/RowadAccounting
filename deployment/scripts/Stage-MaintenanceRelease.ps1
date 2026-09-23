[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$bundle = Join-Path $repo 'release\out'
$marker = Join-Path $bundle '.rowad-generated'
if (-not (Test-Path -LiteralPath $marker) -or
    (Get-Content -LiteralPath $marker -Raw).Trim() -ne 'ROWAD_GENERATED_BUILD_OUTPUT_V1') {
    throw 'Refusing to add tools to an unmarked build-only release.'
}
$linux = 'C:\RowadBuildCache\packages\restic-0.19.1-linux-amd64\restic'
$windows = 'C:\RowadBuildCache\packages\restic-0.19.1-windows-amd64\restic_0.19.1_windows_amd64.exe'
$postgresBin = 'C:\RowadBuildTools\postgresql-17.11\pgsql\bin'
foreach ($path in @($linux, $windows, (Join-Path $postgresBin 'pg_dump.exe'),
    (Join-Path $postgresBin 'pg_restore.exe'))) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "Missing cached offline tool: $path" }
}
$linuxHash = (Get-FileHash -LiteralPath $linux -Algorithm SHA256).Hash.ToLowerInvariant()
$windowsHash = (Get-FileHash -LiteralPath $windows -Algorithm SHA256).Hash.ToLowerInvariant()
if ($linuxHash -ne '20d4142678d0d95ec11a4759def1b73fd9190abc9ca19e4b62d067c0b387e639' -or
    $windowsHash -ne 'b0dd1fd21eea5d8fe1325f55f7118213c21f36de8a261e04c0624a5ab9fd7830') {
    throw 'Cached restic executable does not match the selected 0.19.1 checksum.'
}
$maintenance = Join-Path $bundle 'maintenance'
if (Test-Path -LiteralPath $maintenance) { throw 'Maintenance tools already staged; no files were overwritten.' }
$destinationBin = Join-Path $maintenance 'windows-pg17-bin'
New-Item -ItemType Directory -Path $destinationBin | Out-Null
Copy-Item -LiteralPath $linux -Destination (Join-Path $maintenance 'restic')
Copy-Item -LiteralPath $windows -Destination (Join-Path $maintenance 'restic.exe')
Get-ChildItem -LiteralPath $postgresBin -File | Copy-Item -Destination $destinationBin
$dockerfile = Join-Path $bundle 'deployment\maintenance.Dockerfile'
$entrypoint = Join-Path $bundle 'deployment\maintenance-entrypoint.sh'
$hostRunner = Join-Path $bundle 'deployment\Invoke-MaintenanceTool.ps1'
foreach ($pair in @(
    @((Join-Path $repo 'deployment\maintenance.Dockerfile'), $dockerfile),
    @((Join-Path $repo 'deployment\maintenance-entrypoint.sh'), $entrypoint),
    @((Join-Path $repo 'deployment\scripts\Invoke-MaintenanceTool.ps1'), $hostRunner))) {
    if (Test-Path -LiteralPath $pair[1]) { throw "Existing maintenance build file: $($pair[1])" }
    Copy-Item -LiteralPath $pair[0] -Destination $pair[1]
}

$manifestPath = Join-Path $bundle 'manifest.json'
$manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable
if ($manifest.status -ne 'BUILD_ONLY_NOT_APPROVED') { throw 'Release status is not build-only.' }
$manifest.maintenanceTools = [ordered]@{
    postgresMajor = 17
    postgresClientVersion = '17.11'
    resticVersion = '0.19.1'
    linuxImageBuildContext = 'deployment/maintenance.Dockerfile'
    linuxRestic = 'maintenance/restic'
    windowsRestic = 'maintenance/restic.exe'
    windowsPostgresBin = 'maintenance/windows-pg17-bin'
    imageBuiltAndExported = $false
}
$newFiles = @((Get-ChildItem -LiteralPath $maintenance -File -Recurse) +
    (Get-Item -LiteralPath $dockerfile) + (Get-Item -LiteralPath $entrypoint) +
    (Get-Item -LiteralPath $hostRunner))
$added = @($newFiles | ForEach-Object {
    [ordered]@{
        path = [IO.Path]::GetRelativePath($bundle, $_.FullName).Replace('\', '/')
        bytes = $_.Length
        sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    }
})
$manifest.artifacts = @($manifest.artifacts) + $added
$manifest | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $manifestPath -Encoding utf8
Write-Output "Staged $($added.Count) maintenance files in the build-only offline bundle; no image was built."
