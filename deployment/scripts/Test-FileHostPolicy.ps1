[CmdletBinding()]
param([Parameter(Mandatory)][string]$ResultPath)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'File-HostPolicy.ps1')
$out=[IO.Path]::GetFullPath($ResultPath)
if(Test-Path -LiteralPath $out){throw 'Use a fresh local evidence file.'}
$parent=[IO.Path]::GetDirectoryName($out)
while($parent){
    if((Test-Path -LiteralPath $parent) -and ((Get-Item -LiteralPath $parent -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked evidence parent refused.'}
    $parent=[IO.Path]::GetDirectoryName($parent)
}
if(-not $IsWindows -or -not [Environment]::Is64BitProcess -or $PSVersionTable.PSVersion.Major -lt 7){throw 'Windows x64 / PowerShell 7 required.'}
$record=@{schemaVersion=1;instruction=88;observedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');
    state='BLOCKED';settingsChanged=$false;customerFilesScanned=$false;sampleSubmitted=$false;
    productionApproval=$false;installedFilePolicy='NOT RUN';facts=@{};assessment=@{};error=$null}
try {
    $status=Get-MpComputerStatus
    $prefs=Get-MpPreference
    $platform=Join-Path $env:ProgramData 'Microsoft/Windows Defender/Platform'
    $paths=@(Get-ChildItem -LiteralPath $platform -Directory -ErrorAction Stop | Sort-Object Name -Descending | ForEach-Object{Join-Path $_.FullName 'MpCmdRun.exe'} | Where-Object{Test-Path -LiteralPath $_ -PathType Leaf})
    if(-not $paths.Count){throw 'Installed Defender platform scanner missing.'}
    $scanner=$paths[0];$walk=$scanner
    while($walk){if((Get-Item -LiteralPath $walk -Force).Attributes -band [IO.FileAttributes]::ReparsePoint){throw 'Linked scanner refused.'};$walk=[IO.Path]::GetDirectoryName($walk)}
    $sig=Get-AuthenticodeSignature -LiteralPath $scanner
    $record.facts=@{serviceEnabled=[bool]$status.AMServiceEnabled;antivirusEnabled=[bool]$status.AntivirusEnabled;
        realtimeEnabled=[bool]$status.RealTimeProtectionEnabled;runningMode=[string]$status.AMRunningMode;
        mapsReporting=[int]$prefs.MAPSReporting;sampleConsent=[int]$prefs.SubmitSamplesConsent;
        signatureVersion=[string]$status.AntivirusSignatureVersion;
        signatureUpdatedAtUtc=([DateTimeOffset]$status.AntivirusSignatureLastUpdated).ToUniversalTime().ToString('o');
        platformVersion=[string]$status.AMProductVersion;scannerPath=$scanner;
        scannerSha256=(Get-FileHash -LiteralPath $scanner -Algorithm SHA256).Hash.ToLowerInvariant();
        scannerSignature=[string]$sig.Status;scannerSigner=if($sig.SignerCertificate){$sig.SignerCertificate.Subject}else{''}}
    $record.assessment=Get-RowadLocalMalwareAssessment $record.facts ([DateTimeOffset]::UtcNow)
    $record.state=$record.assessment.state
} catch { $record.error=$_.Exception.Message }
$record|ConvertTo-Json -Depth 8|Set-Content -LiteralPath $out -Encoding utf8
if($record.state -eq 'BLOCKED'){Write-Output 'BLOCKED local malware preflight; no scan or settings mutation performed.';exit 2}
Write-Output 'Local preflight passed; isolated detection/remediation/privacy qualification still required.'
exit 0
