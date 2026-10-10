[CmdletBinding()]
param([string]$Destination,[string]$ArchivePath)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
Set-StrictMode -Version Latest
if(-not $IsWindows -or [Runtime.InteropServices.RuntimeInformation]::OSArchitecture -ne 'X64'){throw 'CI PostgreSQL requires Windows x64 and PowerShell 7.'}
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$config=Get-Content -LiteralPath (Join-Path $repo 'deployment/build-toolchain.json') -Raw|ConvertFrom-Json
$archives=@($config.archives|Where-Object directory -eq 'postgres')
if($config.schemaVersion -ne 1 -or $archives.Count -ne 1){throw 'Exactly one declared PostgreSQL tool archive required.'}
$archive=$archives[0];$version=[string]$config.postgres
if($version -notmatch '^\d+\.\d+$' -or $archive.file -notmatch '^postgresql-[0-9.]+-[0-9]+-windows-x64-binaries\.zip$' -or $archive.sha256 -notmatch '^[a-f0-9]{64}$' -or $archive.home -ne 'pgsql'){throw 'Invalid pinned PostgreSQL tool declaration.'}
$sourceUrl='https://get.enterprisedb.com/postgresql/'+$archive.file
if(-not $Destination){$parent=if($env:RUNNER_TEMP){$env:RUNNER_TEMP}else{[IO.Path]::GetTempPath()};$Destination=Join-Path $parent ('rowad-postgres-'+[guid]::NewGuid().ToString('N'))}
$Destination=[IO.Path]::GetFullPath($Destination).TrimEnd('\')
if(Test-Path -LiteralPath $Destination){throw 'PostgreSQL tool destination must be fresh; no existing installation is replaced.'}
$ancestor=[IO.Path]::GetDirectoryName($Destination)
while($ancestor){
 if((Test-Path -LiteralPath $ancestor) -and ((Get-Item -LiteralPath $ancestor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked PostgreSQL tool destination parent refused.'}
 $ancestor=[IO.Path]::GetDirectoryName($ancestor)
}
New-Item -ItemType Directory -Path $Destination -Force|Out-Null
Set-Content -LiteralPath (Join-Path $Destination 'ROWAD_CI_POSTGRES.marker') -Value 'ROWAD_CI_POSTGRES_TOOLS_ONLY_V1'
$download=Join-Path $Destination $archive.file
if($ArchivePath){
 Copy-Item -LiteralPath $ArchivePath -Destination $download
 $acquisition='PROVIDED_ARCHIVE_CHECKED_AGAINST_REVIEWED_VENDOR_PIN'
}else{
 Invoke-WebRequest -Uri $sourceUrl -OutFile $download -MaximumRedirection 5 -TimeoutSec 600
 $acquisition='FRESH_VENDOR_HTTPS_DOWNLOAD_MATCHED_REVIEWED_PIN'
}
$hash=(Get-FileHash -LiteralPath $download -Algorithm SHA256).Hash.ToLowerInvariant()
if($hash -ne $archive.sha256){throw 'PostgreSQL archive SHA-256 mismatch; tools are not extracted or exported.'}
# Validate ZIP paths before extraction, preserving all native DLLs and notices.
$zip=[IO.Compression.ZipFile]::OpenRead($download)
try{
 foreach($entry in $zip.Entries){
  $candidate=[IO.Path]::GetFullPath((Join-Path $Destination $entry.FullName))
  if(-not $candidate.StartsWith($Destination+'\',[StringComparison]::OrdinalIgnoreCase) -or $entry.FullName -match '[:\x00-\x1f]'){throw 'PostgreSQL archive contains an invalid extraction path.'}
 }
}finally{$zip.Dispose()}
[IO.Compression.ZipFile]::ExtractToDirectory($download,$Destination)
$bin=Join-Path $Destination 'pgsql/bin';$versions=[ordered]@{}
foreach($tool in @('pg_config','postgres','initdb','pg_ctl','psql','pg_dump','pg_restore')){
 $exe=Join-Path $bin ($tool+'.exe')
 if(-not(Test-Path -LiteralPath $exe -PathType Leaf)){throw "Required PostgreSQL executable missing: $tool"}
 $output=(& $exe --version 2>&1|Out-String).Trim();$code=$LASTEXITCODE
 $expected=if($tool -eq 'pg_config'){"PostgreSQL $version"}else{"$tool (PostgreSQL) $version"}
 if($code -ne 0 -or $output -cne $expected){throw "PostgreSQL tool version mismatch: $tool; exit $code; $output"}
 $versions[$tool]=@{versionOutput=$output;sha256=(Get-FileHash -LiteralPath $exe -Algorithm SHA256).Hash.ToLowerInvariant()}
}
$receipt=[ordered]@{schemaVersion=1;postgresVersion=$version;sourceUrl=$sourceUrl;archiveFile=$archive.file;archiveSha256=$hash;acquisition=$acquisition;pgBin=$bin;tools=$versions;configSha256=(Get-FileHash -LiteralPath (Join-Path $repo 'deployment/build-toolchain.json') -Algorithm SHA256).Hash.ToLowerInvariant();createdAtUtc=[DateTimeOffset]::UtcNow.ToString('o');serviceInstalled=$false;databaseCreated=$false}
[IO.File]::WriteAllText((Join-Path $Destination 'postgres-install.json'),($receipt|ConvertTo-Json -Depth 8),[Text.UTF8Encoding]::new($false))
# Persist for the next GitHub Actions step, and for same-process local callers.
# Export only after the pinned archive and every required native tool pass.
if($env:GITHUB_ENV){[IO.File]::AppendAllText($env:GITHUB_ENV,"PGBIN=$bin`nROWAD_CI_PG_BIN=$bin`n",[Text.UTF8Encoding]::new($false))}
$env:PGBIN=$bin;$env:ROWAD_CI_PG_BIN=$bin
Write-Output "Provisioned PostgreSQL $version at $bin (SHA-256 verified; 7 native tools checked)."
