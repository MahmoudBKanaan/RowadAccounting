[CmdletBinding()]
param([string] $ResultPath)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
$cases=[Collections.Generic.List[object]]::new()
foreach($name in @('manager','fixture.manager','systemadmin@rowad.com','SystemAdmin@Rowad.com',('a'*64))) {
    if(-not (Test-RowadSetupUsername $name)){throw 'Valid setup account rejected.'}
    $cases.Add(@{name="accept $name";state='PASS'})
}
foreach($name in @('', 'a', 'user@@rowad.com', 'user@rowad', 'user.@rowad.com',
        'user@.rowad.com', 'user@rowad..com', 'user;command', "user`nother", ('a'*65))) {
    if(Test-RowadSetupUsername $name){throw 'Invalid setup account accepted.'}
    $cases.Add(@{name='reject malformed account '+$cases.Count;state='PASS'})
}
$sources=@('common.ps1','setup.ps1','Restore-Host.ps1','restore-drill.ps1','Backup-Preflight.ps1','Restore-NumberSequences.ps1')
$hashes=@()
foreach($source in $sources) {
    $path=Join-Path $repo ('deployment/scripts/'+$source)
    $text=[IO.File]::ReadAllText($path)
    $hashes+=@{path=$source;sha256=(Get-FileHash -LiteralPath $path).Hash.ToLowerInvariant()}
    if($source -eq 'setup.ps1') {
        if(-not $text.Contains('Test-RowadSetupUsername ([string]$config.managerUsername)')){throw 'Setup does not use tested account policy.'}
    } elseif($source -ne 'common.ps1') {
        $pattern='^[\p{L}0-9 ._@-]{3,100}$'
        if(-not $text.Contains("'"+$pattern+"'") -or 'systemadmin@rowad.com' -notmatch $pattern -or "operator`nother" -match $pattern) {
            throw 'Recovery approval labels reject assigned account or accept control characters.'
        }
    }
    $cases.Add(@{name='source uses qualified policy '+$source;state='PASS'})
}
$result=@{state='PASS';cases=$cases.ToArray();sources=$hashes;productionTouched=$false;
    scope='SETUP_ACCOUNT_AND_RECORDED_OPERATOR_POLICY_ONLY';provisioningPerformed=$false;
    launchApproved=$false;executedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')}
if($ResultPath){$result|ConvertTo-Json -Depth 8|Set-Content -LiteralPath $ResultPath}
Write-Output "PASS $($cases.Count) operational identity checks; no account or approval created."
