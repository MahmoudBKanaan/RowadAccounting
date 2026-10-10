[CmdletBinding()]
param([string]$ManifestPath,[switch]$RequireFreezeEligible)
$ErrorActionPreference='Stop'
if(-not $ManifestPath){$ManifestPath=Join-Path ([IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))) 'docs/dependency-inputs.json'}
if(-not(Test-Path -LiteralPath $ManifestPath -PathType Leaf)){throw 'Verified dependency input catalog is missing.'}
$catalog=Get-Content -LiteralPath $ManifestPath -Raw|ConvertFrom-Json -AsHashtable
if($catalog.schemaVersion -ne 1 -or $catalog.instruction -ne 26 -or $catalog.softwareInputsVerified -ne $true){throw 'Dependency input availability/provenance/license/checksum validation has not passed.'}
if($RequireFreezeEligible -and ($catalog.releaseFreezeEligible -ne $true -or @($catalog.freezeBlockers).Count -ne 0)){throw ('Offline release freeze blocked: '+(@($catalog.freezeBlockers) -join '; '))}
$root=[IO.Path]::GetFullPath([string]$catalog.inputRoot).TrimEnd('\')
if(-not(Test-Path -LiteralPath $root -PathType Container) -or ((Get-Item -LiteralPath $root -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Dependency input root is missing or linked.'}
$seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
if(@($catalog.files).Count -eq 0){throw 'Dependency input catalog has no artifacts.'}
foreach($entry in $catalog.files){
 $relative=[string]$entry.relative
 if([string]::IsNullOrWhiteSpace($relative) -or $relative.Contains('\') -or $relative -match '(^|/)(\.|\.\.)(/|$)|[:\x00-\x1f]' -or $relative.StartsWith('/') -or -not $seen.Add($relative)){throw 'Invalid or duplicate dependency artifact path.'}
 $path=[IO.Path]::GetFullPath((Join-Path $root $relative))
 if(-not $path.StartsWith($root+'\',[StringComparison]::OrdinalIgnoreCase) -or -not(Test-Path -LiteralPath $path -PathType Leaf)){throw 'Dependency input artifact is missing or outside the recorded root.'}
 $partPath=$path
 while($partPath -and ($partPath -eq $root -or $partPath.StartsWith($root+'\',[StringComparison]::OrdinalIgnoreCase))){
  $part=Get-Item -LiteralPath $partPath -Force
  if($part.Attributes -band [IO.FileAttributes]::ReparsePoint){throw 'Linked dependency artifact path refused.'}
  $partPath=[IO.Path]::GetDirectoryName($partPath)
 }
 $file=Get-Item -LiteralPath $path
 if($file.Length -ne [long]$entry.bytes -or (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() -ne [string]$entry.sha256){throw ('Dependency artifact checksum/size mismatch: '+$relative)}
}
Write-Output "PASS verified dependency artifacts: $($seen.Count); freeze eligible: $($catalog.releaseFreezeEligible)"
