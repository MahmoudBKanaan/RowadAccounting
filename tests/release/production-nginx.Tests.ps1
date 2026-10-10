[CmdletBinding()]
param([string]$ResultPath,[string]$Python=$env:ROWAD_TEST_PYTHON)
$ErrorActionPreference='Stop'
if(-not $IsWindows -or $PSVersionTable.PSVersion.Major -lt 7){throw 'Windows PowerShell 7 required.'}
if(-not $Python){$Python=(Get-Command python -ErrorAction Stop).Source}
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$root=Join-Path 'C:\RowadBuildCache\disposable\production-nginx' ([guid]::NewGuid().ToString('N'))
$walk=$root
while($walk){if((Test-Path -LiteralPath $walk) -and ((Get-Item -LiteralPath $walk -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked fixture path refused.'};$walk=[IO.Path]::GetDirectoryName($walk)}
if(Test-Path -LiteralPath $root){throw 'Fresh fixture required.'}
New-Item -ItemType Directory -Path $root|Out-Null
Set-Content -LiteralPath (Join-Path $root 'ROWAD_PRODUCTION_NGINX.marker') -Value ([IO.Path]::GetFileName($root))
$private=New-Item -ItemType Directory -Path (Join-Path $root 'private-secrets')
$acl=[Security.AccessControl.DirectorySecurity]::new()
$acl.SetAccessRuleProtection($true,$false)
$owner=[Security.Principal.WindowsIdentity]::GetCurrent().User
$acl.SetOwner($owner)
foreach($sid in @($owner,[Security.Principal.SecurityIdentifier]::new('S-1-5-18'),[Security.Principal.SecurityIdentifier]::new('S-1-5-32-544'))){$acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($sid,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))}
Set-Acl -LiteralPath $private.FullName -AclObject $acl
# Images must already exist locally. The test never pulls/builds a runtime image.
# The second image is only a disposable HTTP contract fixture, never an app image.
& $Python (Join-Path $PSScriptRoot 'production-nginx.py') --run $repo $root
$taskExit=$LASTEXITCODE
if($ResultPath -and (Test-Path -LiteralPath (Join-Path $root 'result.json'))){Copy-Item -LiteralPath (Join-Path $root 'result.json') -Destination $ResultPath}
if($taskExit -ne 0){throw "Production Nginx qualification failed or exposed a finding; native exit $taskExit; evidence $root"}
$taskEvidence=Get-Content -LiteralPath (Join-Path $root 'result.json') -Raw|ConvertFrom-Json
if($taskEvidence.state -ne 'PASS_SCOPED_NGINX_CONTRACT' -or $taskEvidence.cases.Count -ne 19 -or
   $taskEvidence.failingCases -ne 0 -or $taskEvidence.findings.Count -ne 0 -or
   -not $taskEvidence.ownedResourcesRemoved -or -not $taskEvidence.existingResourcesUnchanged -or
   -not $taskEvidence.syntheticTlsFilesRemoved -or $taskEvidence.harnessGuardCases -ne 9){throw 'Native process did not provide complete passing qualification evidence.'}
Write-Output "PASS exact production Nginx contract qualification; installed application/client acceptance remains separate; evidence $root"
