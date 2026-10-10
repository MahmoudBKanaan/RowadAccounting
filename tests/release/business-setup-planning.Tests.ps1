[CmdletBinding()]
param([string]$ResultPath,[string]$Python)
$ErrorActionPreference='Stop'
if(-not $Python){$Python=if($env:ROWAD_CI_PYTHON){$env:ROWAD_CI_PYTHON}else{Join-Path $env:USERPROFILE '.cache/codex-runtimes/codex-primary-runtime/dependencies/python/python.exe'}}
if(-not(Test-Path -LiteralPath $Python -PathType Leaf)){throw 'Explicit Python runtime required for setup planner tests.'}
$task179Args=@((Join-Path $PSScriptRoot 'business-setup-planning.Tests.py'))
if($ResultPath){$task179Args+=@('--result-path',$ResultPath)}
& $Python @task179Args
if($LASTEXITCODE -ne 0){throw 'Business setup planner safety tests failed.'}
