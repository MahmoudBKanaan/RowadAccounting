[CmdletBinding()]
param([string]$ResultPath,[string]$Image='sha256:c74578aad0f8bc13553b58f6def39d390b1d7d5036038edc54e004a6607e2587',[string]$Python=(Join-Path $env:USERPROFILE '.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe'),[switch]$EmbeddedConfig)
$ErrorActionPreference='Stop';$PSNativeCommandUseErrorActionPreference=$false
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
if(-not $ResultPath){$ResultPath=Join-Path ([IO.Path]::GetTempPath()) ('rowad-complaint-log-'+[guid]::NewGuid().ToString('N')+'.json')}
$mode=@();if($EmbeddedConfig){$mode=@('--embedded-config')}
& $Python -X utf8 (Join-Path $PSScriptRoot 'complaint-log-privacy.py') --config (Join-Path $repo 'deployment/nginx/production.conf') --image $Image --result $ResultPath @mode
if($null -eq $LASTEXITCODE -or $LASTEXITCODE -ne 0){throw "Complaint proxy privacy regression failed, exit $LASTEXITCODE"}
$r=Get-Content -Raw -LiteralPath $ResultPath|ConvertFrom-Json
if($r.state -ne 'PASS_COMPLAINT_PROXY_LOG_PRIVACY' -or -not $r.ownedResourcesRemoved -or -not $r.existingContainersUnchanged){throw 'Complaint proxy privacy evidence incomplete'}
Write-Output 'PASS complaint proxy log privacy; business operating approval remains separate.'
