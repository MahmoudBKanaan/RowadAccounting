[CmdletBinding()]
param([Parameter(Mandatory)][string]$ResultPath)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$catalog=Get-Content -LiteralPath (Join-Path $repo 'docs/dependency-inputs.json') -Raw|ConvertFrom-Json
$declaration=Get-Content -LiteralPath (Join-Path $repo 'deployment/build-toolchain.json') -Raw|ConvertFrom-Json
$pin=@($declaration.archives|Where-Object directory -eq 'postgres')[0]
$archive=Join-Path $catalog.inputRoot ('tool-archives/'+$pin.file)
if((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant() -ne $pin.sha256){throw 'Pinned local PostgreSQL archive differs.'}
$root=Join-Path 'C:\RowadBuildCache\disposable\ci-postgres' ([guid]::NewGuid().ToString('N'))
$parent=[IO.Path]::GetDirectoryName($root)
while($parent){if((Test-Path -LiteralPath $parent) -and ((Get-Item -LiteralPath $parent).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked CI qualification parent refused.'};$parent=[IO.Path]::GetDirectoryName($parent)}
New-Item -ItemType Directory -Path $root -Force|Out-Null
Set-Content -LiteralPath (Join-Path $root 'ROWAD_CI_POSTGRES_QUALIFICATION.marker') -Value 'ROWAD_CI_POSTGRES_QUALIFICATION_ONLY_V1'
$saved=$env:GITHUB_ENV
try{
 $env:GITHUB_ENV=Join-Path $root 'github-env'
 & (Join-Path $PSScriptRoot 'Install-CiPostgres.ps1') -Destination (Join-Path $root 'tools') -ArchivePath $archive
 & (Join-Path $PSHOME 'pwsh.exe') -NoProfile -NonInteractive -File (Join-Path $repo 'tests/release/ci-postgres-prerequisite.Tests.ps1') -FixtureRoot $root -ResultPath $ResultPath
 if($LASTEXITCODE -ne 0){throw 'CI PostgreSQL prerequisite regressions failed.'}
}finally{$env:GITHUB_ENV=$saved}
