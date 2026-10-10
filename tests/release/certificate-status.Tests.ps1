[CmdletBinding()]
param([Parameter(Mandatory)][string]$EvidenceRoot)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$scripts=Join-Path $repo 'deployment/scripts'
. (Join-Path $scripts 'common.ps1')
$path=Join-Path $scripts 'Measure-CertificateStatus.ps1'
$tokens=$null;$errors=$null
$ast=[Management.Automation.Language.Parser]::ParseFile($path,[ref]$tokens,[ref]$errors)
if ($errors.Count) { throw 'Certificate script syntax error.' }
$fn=$ast.Find({param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq 'ConvertTo-RowadCertificateStatus'},$true)
Invoke-Expression $fn.Extent.Text
$now=[DateTimeOffset]'2026-10-08T16:00:00Z'
$cases=[Collections.Generic.List[object]]::new()
function Require($ok,$message){if(-not $ok){throw $message}}
function Case($name,[scriptblock]$body){& $body;$cases.Add(@{name=$name;state='PASS'});Write-Output "PASS $name"}
function Summary($state='OK') {
 @{scope='LOCAL_CERTIFICATE_FILES_ONLY';referenceTimeOverridden=$false;state=$state;
   server=@{notBeforeUtc=$now.AddDays(-1).ToString('o');expiresAtUtc=$now.AddDays(100).ToString('o')};
   ca=@{notBeforeUtc=$now.AddYears(-1).ToString('o');expiresAtUtc=$now.AddYears(2).ToString('o')};
   reason='synthetic private diagnostic';endpoint='private endpoint';fingerprint='private fingerprint'}
}
Case 'only dates and finite safe status leave public certificate inspection' {
 $record=ConvertTo-RowadCertificateStatus (Summary) $now
 Require ($record.state -eq 'INSPECTED' -and $record.Count -eq 7) 'Wrong certificate contract'
 $json=$record|ConvertTo-Json
 Require ($json -notmatch 'private|endpoint|fingerprint|reason') 'Raw details escaped'
}
foreach ($state in @('SERVER_RENEWAL_DUE','CA_ROLLOVER_DUE','EXPIRED','NOT_YET_VALID')) {
 Case "reader recomputes $state from dates" {Require ((ConvertTo-RowadCertificateStatus (Summary $state) $now).state -eq 'INSPECTED') 'Dates lost'}
}
foreach ($state in @('MISSING','INVALID')) {
 Case "$state contains no expiry or private detail" {
   $record=ConvertTo-RowadCertificateStatus (Summary $state) $now
   Require ($record.state -eq $state -and $record.Count -eq 3) 'Unsafe invalid certificate payload'
 }
}
Case 'unknown state or absent probe remains unavailable' {
 Require ((ConvertTo-RowadCertificateStatus (Summary 'SURPRISE') $now).state -eq 'UNAVAILABLE') 'Unknown became healthy'
 Require ((ConvertTo-RowadCertificateStatus $null $now).state -eq 'UNAVAILABLE') 'Null became healthy'
}
Case 'malformed probe shape cannot suppress an explicit nonhealthy measurement' {
 $record=ConvertTo-RowadCertificateStatus ([pscustomobject]@{unexpected='shape'}) $now
 Require ($record.state -eq 'INVALID' -and $record.Count -eq 3) 'Malformed shape accepted or threw'
}
Case 'overridden reference clock cannot certify current files' {
 $summary=Summary;$summary.referenceTimeOverridden=$true
 Require ((ConvertTo-RowadCertificateStatus $summary $now).state -eq 'UNAVAILABLE') 'Overridden clock accepted'
}
Case 'malformed or inverted dates are invalid without partial healthy fields' {
 foreach ($bad in @('invalid',$now.AddDays(-2).ToString('o'),$now.AddYears(3).ToString('o'))) {
   $summary=Summary;$summary.server.expiresAtUtc=$bad
   $record=ConvertTo-RowadCertificateStatus $summary $now
   Require ($record.state -eq 'INVALID' -and $record.Count -eq 3) 'Bad dates accepted'
 }
}
Case 'wrong hosting identity rejected before write' {
 $rejected=$false
 try { & $path -ExpectedWindowsIdentity 'UNAPPROVED\fixture' -StatusRoot (Join-Path $EvidenceRoot 'status') -DisposableProbe | Out-Null }
 catch { $rejected=$true }
 Require $rejected 'Identity bypass'
}
Case 'unmarked destination rejected before write' {
 $rejected=$false
 try { & $path -ExpectedWindowsIdentity ([Security.Principal.WindowsIdentity]::GetCurrent().Name) -StatusRoot (Join-Path $EvidenceRoot 'unmarked') -DisposableProbe | Out-Null }
 catch { $rejected=$true }
 Require $rejected 'Arbitrary destination accepted'
 Require (-not (Test-Path -LiteralPath (Join-Path $EvidenceRoot 'unmarked'))) 'Unmarked output created'
}
Case 'actual read-only local certificate probe publishes bounded disposable status' {
 & $path -ExpectedWindowsIdentity ([Security.Principal.WindowsIdentity]::GetCurrent().Name) -StatusRoot (Join-Path $EvidenceRoot 'status') -DisposableProbe | Out-Null
 $published=Join-Path $EvidenceRoot 'status/rowad-certificate-status.properties'
 Require ((Get-Item -LiteralPath $published).Length -le 768) 'Oversized status'
 Require ((Get-Content -LiteralPath $published -Raw) -notmatch 'private|endpoint|fingerprint|reason|192\.168') 'Sensitive fields published'
 Assert-RowadProtectedFile $published
}
Case 'release and existing disk schedule carry the certificate publisher' {
 foreach ($file in @('package-release.ps1','Register-BackupSchedule.ps1','Measure-BackupDisk.ps1')) {
   Require ((Get-Content -LiteralPath (Join-Path $scripts $file) -Raw).Contains('Measure-CertificateStatus.ps1')) "Missing wiring $file"
 }
 foreach ($file in @('Measure-CertificateStatus.ps1','Measure-BackupDisk.ps1','Register-BackupSchedule.ps1','package-release.ps1')) {
   $tokens=$null;$errors=$null
   $null=[Management.Automation.Language.Parser]::ParseFile((Join-Path $scripts $file),[ref]$tokens,[ref]$errors)
   Require ($errors.Count -eq 0) "Invalid PowerShell $file"
 }
}
@{state='PASS';cases=$cases;productionStatusWritten=$false;published=(Get-Content -LiteralPath (Join-Path $EvidenceRoot 'status/rowad-certificate-status.properties') -Raw)} |
 ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $EvidenceRoot 'certificate-producer-evidence.json') -Encoding utf8
