#Requires -Version 7.6
[CmdletBinding()]
param([Parameter(Mandatory)][string]$ResultPath)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
if ([IO.Path]::GetFullPath($ResultPath) -ne 'C:\RowadData\status\hosting-identity-124.json') { throw 'Use the fixed protected identity-verification result path.' }
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$record = [ordered]@{instruction=124;at=(Get-Date).ToString('o');identity=$identity.Name;sid=$identity.User.Value;status='RUNNING';checks=[Collections.Generic.List[object]]::new()}
function Check([string]$Name,[bool]$Condition) {
    $record.checks.Add([ordered]@{name=$Name;passed=$Condition})
    if (-not $Condition) { throw "Verification failed: $Name" }
}
try {
    Check dedicatedIdentity ($identity.Name -ceq "$env:COMPUTERNAME\RowadHost")
    Check standardToken (-not ([Security.Principal.WindowsPrincipal]::new($identity)).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator))
    $admins = @(Get-LocalGroupMember -SID 'S-1-5-32-544')
    Check notAdministratorMember (-not @($admins | Where-Object {$_.SID.Value -eq $identity.User.Value}).Count)
    $helperMembers = @(Get-LocalGroupMember -Group 'docker-users')
    Check noPrivilegedDockerHelperMembership (-not @($helperMembers | Where-Object {$_.SID.Value -eq $identity.User.Value}).Count)
    $record.psVersion = $PSVersionTable.PSVersion.ToString()
    $record.psHome = $PSHOME
    Check machinePowerShell ($record.psVersion -eq '7.6.6' -and $PSHOME -eq 'C:\Program Files\PowerShell\7' -and [Environment]::Is64BitProcess)
    . (Join-Path $PSScriptRoot 'common.ps1')
    foreach ($path in @('C:\RowadData','C:\RowadData\config','C:\RowadData\secrets','C:\RowadData\status','C:\RowadData\runs','C:\RowadData\backup-staging','C:\RowadApp','C:\RowadApp\releases','C:\RowadRecovery')) {
        Assert-RowadProtectedDirectory $path
        $acl = Get-Acl -LiteralPath $path
        $sids = @($acl.Access | ForEach-Object { $_.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value })
        Check ("exactPrincipals:$path") ($sids.Count -eq 3 -and $identity.User.Value -in $sids -and 'S-1-5-18' -in $sids -and 'S-1-5-32-544' -in $sids)
        Check ("protectedFullControl:$path") ($acl.AreAccessRulesProtected -and -not @($acl.Access | Where-Object { $_.FileSystemRights -ne [Security.AccessControl.FileSystemRights]::FullControl }).Count)
        Check ("protectedAcl:$path") $true
    }
    $probe = 'C:\RowadData\runs\identity-124-' + [guid]::NewGuid().ToString('N') + '.txt'
    try {
        [IO.File]::WriteAllText($probe,'HOST_IDENTITY_124')
        Assert-RowadProtectedFile $probe
        Check protectedWriteRead ([IO.File]::ReadAllText($probe) -eq 'HOST_IDENTITY_124')
    } finally { if (Test-Path -LiteralPath $probe) { Remove-Item -LiteralPath $probe } }
    $unexpected = Join-Path $PSScriptRoot ('write-denied-' + [guid]::NewGuid().ToString('N'))
    $denied = $false
    try { [IO.File]::WriteAllText($unexpected,'PROBE') }
    catch [UnauthorizedAccessException] { $denied=$true }
    finally { if (Test-Path -LiteralPath $unexpected) { Remove-Item -LiteralPath $unexpected } }
    Check operatorToolsReadOnly $denied
    $restic = Join-Path $PSScriptRoot 'restic\0.19.1\restic.exe'
    Check pinnedResticHash ((Get-FileHash -LiteralPath $restic -Algorithm SHA256).Hash.ToLowerInvariant() -eq 'b0dd1fd21eea5d8fe1325f55f7118213c21f36de8a261e04c0624a5ab9fd7830')
    $record.resticVersion = (& $restic version | Out-String).Trim()
    Check resticExecutes ($LASTEXITCODE -eq 0 -and $record.resticVersion -match '^restic 0\.19\.1 ')
    $docker = 'C:\Program Files\Docker\Docker\resources\bin\docker.exe'
    $record.dockerCli = (& $docker --version | Out-String).Trim()
    Check dockerCliExecutes ($LASTEXITCODE -eq 0)
    $record.compose = (& $docker compose version | Out-String).Trim()
    Check composeCliExecutes ($LASTEXITCODE -eq 0)
    $record.desktop = [Environment]::GetFolderPath('DesktopDirectory')
    $record.dockerEngineQualifiedInThisIdentity = $false
    $record.status = 'PASS'
} catch { $record.status='FAIL'; $record.error=$_.Exception.Message }
$record | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $ResultPath -Encoding utf8
if ($record.status -ne 'PASS') { exit 1 }
