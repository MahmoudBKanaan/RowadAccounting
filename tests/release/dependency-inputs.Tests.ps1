[CmdletBinding()]
param([string]$ResultPath,[switch]$SkipAcquiredCatalog)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$guard=Join-Path $repo 'deployment/scripts/Assert-OfflineDependencyInputs.ps1'
$id=[guid]::NewGuid().ToString('N')
$root=Join-Path 'C:\RowadBuildCache\disposable\dependency-guard' $id
foreach($ancestor in @('C:\RowadBuildCache','C:\RowadBuildCache\disposable','C:\RowadBuildCache\disposable\dependency-guard')){
 if((Test-Path -LiteralPath $ancestor) -and ((Get-Item -LiteralPath $ancestor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked fixture parent refused.'}
}
New-Item -ItemType Directory -Path $root | Out-Null
Set-Content -LiteralPath (Join-Path $root 'ROWAD_DEPENDENCY_GUARD.marker') -Value $id
$inputs=Join-Path $root 'inputs';New-Item -ItemType Directory -Path $inputs | Out-Null
$file=Join-Path $inputs 'input.bin';$manifest=Join-Path $root 'catalog.json';$results=[Collections.Generic.List[object]]::new()
function Sha([string]$Path){(Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()}
function Catalog {
 [IO.File]::WriteAllText($file,'abc',[Text.UTF8Encoding]::new($false))
 return @{schemaVersion=1;instruction=26;softwareInputsVerified=$true;releaseFreezeEligible=$true;freezeBlockers=@();inputRoot=$inputs;files=@(@{relative='input.bin';bytes=3;sha256=(Sha $file)})}
}
function Save($catalog){[IO.File]::WriteAllText($manifest,($catalog|ConvertTo-Json -Depth 12),[Text.UTF8Encoding]::new($false))}
function Check([string]$Name,[scriptblock]$Action,[string]$FailurePattern){
 try{$output=& $Action|Out-String;if($FailurePattern){throw 'Expected rejection did not occur.'};$results.Add(@{name=$Name;state='PASS';output=$output.Trim()})}
 catch{if(-not $FailurePattern -or $_.Exception.Message -notmatch $FailurePattern){throw};$results.Add(@{name=$Name;state='PASS';rejection=$_.Exception.Message})}
}
function ReleaseState {
 $release=Join-Path $repo 'release'
 if(-not(Test-Path -LiteralPath $release)){return 'MISSING'}
 @((Get-ChildItem -LiteralPath $release -Force -Recurse|Sort-Object FullName|ForEach-Object {
  if($_.PSIsContainer){'D '+[IO.Path]::GetRelativePath($release,$_.FullName)}
  else{'F '+[IO.Path]::GetRelativePath($release,$_.FullName)+' '+(Sha $_.FullName)}
 })) -join "`n"
}
$c=Catalog;Save $c;Check 'Verified freeze-eligible fixture accepted' {& $guard -ManifestPath $manifest -RequireFreezeEligible}
$c=Catalog;$c.releaseFreezeEligible=$false;$c.freezeBlockers=@('Unconfirmed rights');Save $c;Check 'Pending rights rejected' {& $guard -ManifestPath $manifest -RequireFreezeEligible} 'Offline release freeze blocked: Unconfirmed rights'
$c=Catalog;Save $c;[IO.File]::WriteAllText($file,'xyz',[Text.UTF8Encoding]::new($false));Check 'Same-size byte tampering rejected' {& $guard -ManifestPath $manifest} 'checksum/size mismatch'
$c=Catalog;$c.files[0].bytes=4;Save $c;Check 'Size mismatch rejected' {& $guard -ManifestPath $manifest} 'checksum/size mismatch'
$c=Catalog;$c.files[0].relative='missing.bin';Save $c;Check 'Missing dependency rejected' {& $guard -ManifestPath $manifest} 'artifact is missing'
$c=Catalog;$c.files[0].relative='../input.bin';Save $c;Check 'Traversal rejected' {& $guard -ManifestPath $manifest} 'Invalid or duplicate'
$c=Catalog;$c.files+=@{relative='INPUT.bin';bytes=3;sha256=(Sha $file)};Save $c;Check 'Case-insensitive duplicate rejected' {& $guard -ManifestPath $manifest} 'Invalid or duplicate'
$ownedTarget=Join-Path $root 'owned-link-target';New-Item -ItemType Directory -Path $ownedTarget | Out-Null
Copy-Item -LiteralPath $file -Destination (Join-Path $ownedTarget 'input.bin')
New-Item -ItemType Junction -Path (Join-Path $inputs 'linked') -Target $ownedTarget | Out-Null
$c=Catalog;$c.files[0].relative='linked/input.bin';Save $c;Check 'Intermediate linked directory rejected' {& $guard -ManifestPath $manifest} 'Linked dependency artifact path refused'
$c=Catalog;$c.softwareInputsVerified=$false;Save $c;Check 'Unverified acquisition rejected' {& $guard -ManifestPath $manifest} 'validation has not passed'
$c=Catalog;$c.files=@();Save $c;Check 'Empty artifact catalog rejected' {& $guard -ManifestPath $manifest} 'no artifacts'
if(-not $SkipAcquiredCatalog){
 $actual=Join-Path $repo 'docs/dependency-inputs.json'
 Check 'Complete acquired artifact catalog checksum validation' {& $guard -ManifestPath $actual}
 $record=Get-Content -LiteralPath $actual -Raw|ConvertFrom-Json
 if($record.releaseFreezeEligible -ne $false){throw 'Qualification expects the actual pending release catalog.'}
 $before=ReleaseState
 Check 'Actual Final packaging blocked before any output mutation' {& (Join-Path $repo 'deployment/scripts/package-release.ps1') -Mode Final -UseExistingBuild -ReleaseId ('qualification-26-'+$id.Substring(0,12))} 'Offline release freeze blocked:'
 if((ReleaseState) -cne $before){throw 'Blocked package mutated release outputs.'}
}
$result=@{instruction=26;state='PASS_DEPENDENCY_INPUT_GUARD';fixtureRoot=$root;tests=$results.Count;failures=0;results=@($results.ToArray());guardSha256=(Sha $guard);packageScriptSha256=(Sha (Join-Path $repo 'deployment/scripts/package-release.ps1'));catalogSha256=(Sha (Join-Path $repo 'docs/dependency-inputs.json'));productionTouched=$false;releaseFrozen=$false}
if(-not $ResultPath){$ResultPath=Join-Path $root 'result.json'}
[IO.File]::WriteAllText($ResultPath,($result|ConvertTo-Json -Depth 12),[Text.UTF8Encoding]::new($false))
Write-Output "PASS $($results.Count) dependency acquisition/freeze guard checks; fixture retained: $root"
