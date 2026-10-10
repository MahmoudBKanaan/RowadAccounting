[CmdletBinding()]
param([string]$ResultPath,[string]$StreamingRecord,[string]$Python=(Join-Path $env:USERPROFILE '.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe'))
$ErrorActionPreference='Stop';$PSNativeCommandUseErrorActionPreference=$false
if(-not $IsWindows -or $PSVersionTable.PSVersion.Major -lt 7){throw 'Windows PowerShell 7 required.'}
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'));$base=[IO.Path]::GetFullPath((Join-Path $repo '../..'))
if(-not $StreamingRecord){
 if($ResultPath -and [IO.Path]::GetFileName($ResultPath) -eq 'upload-format-memory.json'){
  $StreamingRecord=Join-Path ([IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($ResultPath))) 'upload-streaming.json'
  if(-not (Test-Path -LiteralPath $StreamingRecord)){throw 'This complete-gate run has no preceding upload-streaming result.'}
 }else{$StreamingRecord=Join-Path $base 'production-records/UPLOAD_STREAMING.json'}
}
$prior=Get-Content -LiteralPath $StreamingRecord -Raw|ConvertFrom-Json
if($prior.result -ne 'PASS' -or -not $prior.source.unchanged -or $prior.source.productionInputCount -ne 555){throw 'Completed original-source streaming qualification required.'}
$source=[IO.Path]::GetFullPath($prior.fixtureRoot)
if(-not $source.StartsWith('C:\RowadBuildCache\disposable\upload-streaming\',[StringComparison]::OrdinalIgnoreCase) -or (Get-Content -LiteralPath (Join-Path $source 'ROWAD_UPLOAD_STREAMING.marker') -Raw).Trim() -ne $prior.runId){throw 'Wrong original-class input root.'}
function Sha($p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
foreach($e in (Get-Content -LiteralPath (Join-Path $source 'source-inputs.json') -Raw|ConvertFrom-Json)){if((Sha (Join-Path $repo $e.relative)) -ne $e.sha256){throw 'Original candidate or test source changed.'}}
$id=[guid]::NewGuid().ToString('N');$root=Join-Path 'C:\RowadBuildCache\disposable\upload-format-memory' $id
. (Join-Path $repo 'deployment/scripts/common.ps1')
New-RowadProtectedDirectory $root
foreach($part in @('source')){New-RowadProtectedDirectory (Join-Path $root $part)}
foreach($name in @('UploadFormatMemoryProbe.java','upload-format-memory-inputs.py','upload-format-memory.py')){Copy-Item -LiteralPath (Join-Path $PSScriptRoot $name) -Destination (Join-Path $root ('source/'+$name))}
Set-Content -LiteralPath (Join-Path $root 'ROWAD_UPLOAD_FORMAT_MEMORY.marker') -Value $id
$steps=@();$result=@{instruction=83;result='RUNNING';fixtureRoot=$root;runId=$id;streamingRecord=$StreamingRecord;streamingRecordSha256=Sha $StreamingRecord;productionTouched=$false}
try{
 foreach($name in @('upload-format-memory-inputs','upload-format-memory')){
  $exe=Join-Path $root ('source/'+$name+'.py');$log=Join-Path $root ($name+'.log');& $Python $exe $root $source *> $log;$code=$LASTEXITCODE
  $steps+=@{name=$name;command=@($Python,$exe,$root,$source);exitCode=$code;log=$log;logSha256=Sha $log}
  if($name -eq 'upload-format-memory-inputs' -and $code -ne 0){throw 'Format probe preparation failed.'}
  if($name -eq 'upload-format-memory'){$result.probe=Get-Content -LiteralPath (Join-Path $root 'result.json') -Raw|ConvertFrom-Json;$result.result=$result.probe.result;if($code -ne 0){throw "Native-format memory qualification failed: native exit $code"}}
 }
}catch{$result.result='FAIL';$result.error=$_.Exception.Message;throw}finally{$result.steps=$steps;$result|ConvertTo-Json -Depth 30|Set-Content -LiteralPath (Join-Path $root 'qualification.json');if($ResultPath){Copy-Item -LiteralPath (Join-Path $root 'qualification.json') -Destination $ResultPath}}
Write-Output 'PASS original native-format bounded memory qualification'
