[CmdletBinding()]
param([Parameter(Mandatory)][string]$EvidenceRoot,[Parameter(Mandatory)][string]$ResultPath)
$ErrorActionPreference='Stop'
$baseline=Get-Content -LiteralPath (Join-Path $EvidenceRoot 'results/backend-full-suite.json') -Raw|ConvertFrom-Json
$classes=@($baseline.discoveredClasses)
if(-not $classes.Count){throw 'Backend discovery evidence is missing.'}
$all=@{};$failed=[Collections.Generic.List[string]]::new();$suites=[Collections.Generic.HashSet[string]]::new();$browserCases=0;$reports=@()
foreach($file in Get-ChildItem -LiteralPath (Join-Path $EvidenceRoot 'raw') -Filter '*.xml' -Recurse -File){
 if($file.Name -notlike 'TEST-*.xml' -and $file.Name -notlike '*-junit.xml'){continue}
 [xml]$xml=Get-Content -LiteralPath $file.FullName -Raw
 $reports+=@{path=[IO.Path]::GetRelativePath($EvidenceRoot,$file.FullName).Replace('\','/');sha256=(Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()}
 foreach($suite in $xml.SelectNodes('//testsuite')){
  if($file.Name -ne 'browser-junit.xml'){[void]$suites.Add([string]$suite.name)}
  foreach($test in $suite.SelectNodes('./testcase')){
   $kind=if($file.Name -eq 'browser-junit.xml'){'browser'}else{'backend'}
   $key=$kind+'|'+$test.GetAttribute('classname')+'|'+$test.GetAttribute('name')
   $isFailed=$null -ne $test.SelectSingleNode('./failure') -or $null -ne $test.SelectSingleNode('./error')
   $ran=$null -eq $test.SelectSingleNode('./skipped')
   if(-not $all.ContainsKey($key)){$all[$key]=$false;if($kind -eq 'browser'){$browserCases++}}
   if($ran){$all[$key]=$true}
   if($isFailed -and $key -notin $failed){$failed.Add($key)}
  }
 }
}
$missing=@($classes|Where-Object{$c=$_;@($suites|Where-Object{($_ -split '\.')[-1] -eq $c}).Count -eq 0})
$uncovered=@($all.Keys|Where-Object{-not $all[$_]})
$result=@{schemaVersion=1;result=if($missing.Count -or $uncovered.Count -or $failed.Count -or -not $browserCases){'FAIL'}else{'PASS'};backendClasses=$classes.Count;browserCases=$browserCases;missingBackendClasses=$missing;uncovered=$uncovered;failed=@($failed.ToArray());reports=$reports;skippedBaselineMustExecuteInSupplement=$true}
$result|ConvertTo-Json -Depth 12|Set-Content -LiteralPath $ResultPath -Encoding utf8
Write-Output "$($result.result): $($classes.Count) discovered backend classes; $browserCases browser cases; $($uncovered.Count) uncovered, $($failed.Count) failed."
if($result.result -ne 'PASS'){exit 1}
