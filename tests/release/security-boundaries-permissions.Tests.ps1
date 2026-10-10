param([Parameter(Mandatory)][string]$FixtureRoot)
$ErrorActionPreference='Stop'
$root=[IO.Path]::GetFullPath($FixtureRoot).TrimEnd('\')
$id=Split-Path -Leaf $root
if($id -notmatch '^[a-f0-9]{32}$' -or $root -ne "C:\RowadBuildCache\disposable\security-boundaries\$id" -or
 (Get-Content -LiteralPath (Join-Path $root 'ROWAD_SECURITY_BOUNDARIES.marker') -Raw).Trim() -ne $id){throw 'Exact owned permission fixture required.'}
. (Join-Path $root 'source/deployment/scripts/common.ps1')
$cases=[Collections.Generic.List[object]]::new()
foreach($relative in @('private-secrets','private-backup','private-secrets/tls/privkey.pem','private-secrets/tls/fullchain.pem')){
 $path=Join-Path $root $relative
 if(Test-Path -LiteralPath $path -PathType Container){Assert-RowadProtectedDirectory $path}else{Assert-RowadProtectedFile $path}
 $cases.Add(@{name=$relative;state='PASS';actualRestrictedPath=$true})
}
foreach($scope in @('configuration','logs','backup-staging','backup-repository')){
 $directory=Join-Path $root "private-backup/permissions/$scope"
 New-Item -ItemType Directory -Path $directory -Force|Out-Null
 $path=Join-Path $directory 'nonfunctional-acl-control.txt';Set-Content -LiteralPath $path -Value 'NONFUNCTIONAL ACL CONTROL' -Encoding utf8
 Assert-RowadProtectedDirectory $directory;Assert-RowadProtectedFile $path
 $original=Get-Acl -LiteralPath $path
 $altered=Get-Acl -LiteralPath $path
 $everyone=[Security.Principal.SecurityIdentifier]::new('S-1-1-0')
 $altered.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($everyone,'Read','Allow'))
 try{Set-Acl -LiteralPath $path -AclObject $altered;$denied=$false;try{Assert-RowadProtectedFile $path}catch{$denied=$true};if(-not $denied){throw 'Broad read ACL was accepted.'}}
 finally{Set-Acl -LiteralPath $path -AclObject $original}
 Assert-RowadProtectedFile $path
 $cases.Add(@{name=$scope;state='PASS';restrictedAccepted=$true;everyoneReadRejected=$true;restrictedRestored=$true;productionPathInspected=$false})
}
@{instruction=48;state='PASS';cases=@($cases.ToArray());caseCount=$cases.Count;fixtureRoot=$root;installedPermissions='NOT RUN';productionTouched=$false}|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $root 'permissions-result.json') -Encoding utf8
Write-Output 'PASS 8 protected-path and ACL qualification cases.'
