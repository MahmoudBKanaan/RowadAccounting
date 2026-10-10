[CmdletBinding()]
param([string] $ResultPath)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
. (Join-Path $repo 'deployment/scripts/Backup-SnapshotHealth.ps1')
$root=Join-Path 'C:\RowadBuildCache\disposable' ('snapshot-integrity-'+[guid]::NewGuid().ToString('N'))
New-RowadProtectedDirectory $root
$generation='dump-20261008T120000Z-1234abcd'
New-RowadProtectedDirectory (Join-Path $root "staging/$generation")
$resolve={param($p) Join-Path $root $p.TrimStart('/').Replace('/','\')}
$files=@("/staging/$generation.dump","/staging/$generation.list","/staging/$generation.metadata",
    "/staging/$generation.recovery.json","/staging/$generation/file-references.jsonl",
    "/staging/$generation/restore-transient-metadata.sql")
foreach($p in $files){[IO.File]::WriteAllText((& $resolve $p),$(if($p.EndsWith('.dump')){'PGDMPsynthetic archive'}else{'synthetic metadata '+$p}),[Text.UTF8Encoding]::new($false))}
function Sha($p){(Get-FileHash -LiteralPath (& $resolve $p)).Hash.ToLowerInvariant()}
$manifest=@{schemaVersion=2;generationId=$generation;database=@{dumpSha256=Sha $files[0];dumpBytes=(Get-Item (& $resolve $files[0])).Length;listSha256=Sha $files[1];metadataSha256=Sha $files[2];dumpStageRecordSha256=Sha $files[3]};finalizedFiles=@{indexSha256=Sha $files[4]};restoreTransientMetadata=@{script='restore-transient-metadata.sql';sha256=Sha $files[5]}}
$cases=[Collections.Generic.List[object]]::new()
function Case($name,[scriptblock]$body){& $body;$cases.Add(@{name=$name;state='PASS'});Write-Output "PASS $name"}
function Reject([scriptblock]$body){$rejected=$false;try{& $body|Out-Null}catch{$rejected=$true};if(-not $rejected){throw 'Corrupt/incomplete restored archive was accepted.'}}
Case 'complete archive metadata passes' {if((Assert-RowadSnapshotArchiveIntegrity -Manifest $manifest -ResolveFile $resolve) -ne (& $resolve $files[0])){throw 'Wrong dump selected.'}}
foreach($p in $files){
    Case ('tamper rejected '+$p) {
        $file=& $resolve $p;$original=[IO.File]::ReadAllBytes($file)
        try{[IO.File]::AppendAllText($file,'corruption');Reject {Assert-RowadSnapshotArchiveIntegrity -Manifest $manifest -ResolveFile $resolve}}
        finally{[IO.File]::WriteAllBytes($file,$original)}
    }
}
function Clone{$manifest|ConvertTo-Json -Depth 8|ConvertFrom-Json -AsHashtable}
Case 'missing dump-stage hash rejected' {$m=Clone;$m.database.Remove('dumpStageRecordSha256');Reject {Assert-RowadSnapshotArchiveIntegrity -Manifest $m -ResolveFile $resolve}}
Case 'malformed reset-script hash rejected' {$m=Clone;$m.restoreTransientMetadata.sha256='invalid';Reject {Assert-RowadSnapshotArchiveIntegrity -Manifest $m -ResolveFile $resolve}}
Case 'wrong archive length rejected' {$m=Clone;$m.database.dumpBytes++;Reject {Assert-RowadSnapshotArchiveIntegrity -Manifest $m -ResolveFile $resolve}}
Case 'rehashed non-PostgreSQL archive rejected' {
    $file=& $resolve $files[0];$original=[IO.File]::ReadAllBytes($file)
    try{[IO.File]::WriteAllText($file,'WRONGsynthetic archive');$m=Clone;$m.database.dumpSha256=Sha $files[0];$m.database.dumpBytes=(Get-Item $file).Length;Reject {Assert-RowadSnapshotArchiveIntegrity -Manifest $m -ResolveFile $resolve}}
    finally{[IO.File]::WriteAllBytes($file,$original)}
}
Case 'unreviewed reset-script name rejected' {$m=Clone;$m.restoreTransientMetadata.script='other.sql';Reject {Assert-RowadSnapshotArchiveIntegrity -Manifest $m -ResolveFile $resolve}}
Case 'missing restored recovery file rejected' {
    $missing={param($p) if($p.EndsWith('.recovery.json')){Join-Path $root 'missing-record.json'}else{& $resolve $p}}
    Reject {Assert-RowadSnapshotArchiveIntegrity -Manifest $manifest -ResolveFile $missing}
}
Case 'legacy archive manifest rejected' {$m=Clone;$m.schemaVersion=1;Reject {Assert-RowadSnapshotArchiveIntegrity -Manifest $m -ResolveFile $resolve}}
$record=@{schemaVersion=1;instruction=148;state='PASS';cases=@($cases);fixtureRoot=$root;syntheticArchive=$true;realPostgresRestore=$false;productionTouched=$false;launchApproved=$false;sourceSha256=(Get-FileHash (Join-Path $repo 'deployment/scripts/Backup-SnapshotHealth.ps1')).Hash.ToLowerInvariant()}
if($ResultPath){$record|ConvertTo-Json -Depth 8|Set-Content -LiteralPath $ResultPath -Encoding utf8}
Write-Output "PASS $($cases.Count) restored archive integrity checks; synthetic fixture only."
