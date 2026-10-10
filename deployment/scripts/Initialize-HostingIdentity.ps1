#Requires -Version 5.1
[CmdletBinding()]
param([switch]$Apply, [switch]$ResumePowerShellInstall)

# Bootstrap compatible with 5.1; use existing signed PowerShell 7 where 5.1 policy
# disables scripts. No execution-policy changes or stored password.
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$stage = 'C:\RowadHostSetup-124'
$hostName = 'RowadHost'
$hostIdentity = "$env:COMPUTERNAME\$hostName"
$msi = Join-Path $stage 'packages\PowerShell-7.6.6-win-x64.msi'
$restic = Join-Path $stage 'packages\restic\restic_0.19.1_windows_amd64.exe'
$targetTools = 'C:\RowadOperatorTools'
$pwsh = 'C:\Program Files\PowerShell\7\pwsh.exe'
$resultPath = Join-Path $stage 'result.json'
$current = [Security.Principal.WindowsIdentity]::GetCurrent()
$elevated = ([Security.Principal.WindowsPrincipal]::new($current)).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)

function Assert-PlainPath([string]$Path) {
    $cursor = [IO.Path]::GetFullPath($Path)
    while ($cursor) {
        if ((Test-Path -LiteralPath $cursor) -and
            ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw "Reparse path refused: $cursor" }
        $parent = Split-Path -Parent $cursor
        if (-not $parent -or $parent -eq $cursor) { break }
        $cursor = $parent
    }
}
function Get-Tree([string]$Root) {
    Assert-PlainPath $Root
    if (-not (Test-Path -LiteralPath $Root)) { return }
    $pending = [Collections.Generic.Queue[string]]::new()
    $pending.Enqueue($Root)
    while ($pending.Count) {
        $path = $pending.Dequeue()
        $item = Get-Item -LiteralPath $path -Force
        if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Reparse object refused: $path" }
        $item
        if ($item.PSIsContainer) {
            foreach ($child in Get-ChildItem -LiteralPath $path -Force) { $pending.Enqueue($child.FullName) }
        }
    }
}
function Set-ExactAcl([IO.FileSystemInfo]$Item, [Security.Principal.SecurityIdentifier]$HostSid, [switch]$ReadOnlyHost) {
    $acl = Get-Acl -LiteralPath $Item.FullName
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($rule in @($acl.Access)) { [void]$acl.RemoveAccessRuleAll($rule) }
    $adminSid = [Security.Principal.SecurityIdentifier]::new('S-1-5-32-544')
    $systemSid = [Security.Principal.SecurityIdentifier]::new('S-1-5-18')
    $acl.SetOwner($adminSid)
    foreach ($sid in @($adminSid,$systemSid,$HostSid)) {
        $rights = if ($ReadOnlyHost -and $sid.Value -eq $HostSid.Value) { 'ReadAndExecute' } else { 'FullControl' }
        if ($Item.PSIsContainer) { $rule = [Security.AccessControl.FileSystemAccessRule]::new($sid,$rights,'ContainerInherit,ObjectInherit','None','Allow') }
        else { $rule = [Security.AccessControl.FileSystemAccessRule]::new($sid,$rights,'Allow') }
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $Item.FullName -AclObject $acl
}
function Assert-Package([string]$Path, [string]$Hash) {
    Assert-PlainPath $Path
    if ((Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() -ne $Hash) { throw "Package hash mismatch: $Path" }
}
Assert-PlainPath $stage
Assert-Package $msi '958838ff55091e1c8705d89efed0cc7e8245a3a6ef6c0ccfae20015227108ad8'
Assert-Package $restic 'b0dd1fd21eea5d8fe1325f55f7118213c21f36de8a261e04c0624a5ab9fd7830'
$signature = Get-AuthenticodeSignature -LiteralPath $msi
if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Subject -notmatch 'O=Microsoft Corporation') { throw 'Microsoft MSI signature verification failed.' }
foreach ($name in @('Verify-HostingIdentity.ps1','common.ps1')) {
    Assert-PlainPath (Join-Path $stage $name)
    if (-not (Test-Path -LiteralPath (Join-Path $stage $name) -PathType Leaf)) { throw "Missing staged script: $name" }
}
$existingAccount = Get-LocalUser -Name $hostName -ErrorAction SilentlyContinue
if ($existingAccount) { throw 'RowadHost already exists: review existing identity; no adoption/reset is automatic.' }
foreach ($root in @('C:\RowadData','C:\RowadApp','C:\RowadRecovery',$targetTools)) { Assert-PlainPath $root }
if (Test-Path -LiteralPath $targetTools) { throw 'Operator tool destination already exists; no replacement is automatic.' }
$resumeRecord = $null
if (Test-Path -LiteralPath $pwsh) {
    if (-not $ResumePowerShellInstall) { throw 'A machine PowerShell installation now exists; review it before this first-install bootstrap.' }
    $resumeRecord = Get-Content -LiteralPath $resultPath -Raw | ConvertFrom-Json
    if ($resumeRecord.hostIdentity -ne $hostIdentity -or -not $resumeRecord.powerShellInstalled -or
        $resumeRecord.accountCreated -or $resumeRecord.aclMigrationComplete -or $resumeRecord.msiExitCode -ne 0) { throw 'Resume requires the recorded successful MSI-only attempt with no account/ACL changes.' }
    $installedSignature = Get-AuthenticodeSignature -LiteralPath $pwsh
    $installedVersion = (& $pwsh -NoProfile -NonInteractive -Command '$PSVersionTable.PSVersion.ToString()' | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or $installedVersion -ne '7.6.6' -or $installedSignature.Status -ne 'Valid' -or
        $installedSignature.SignerCertificate.Subject -notmatch 'O=Microsoft Corporation') { throw 'Recorded machine PowerShell installation did not reverify.' }
} elseif ($ResumePowerShellInstall) { throw 'Resume requested but recorded machine PowerShell installation is missing.' }
if (Test-Path -LiteralPath 'C:\RowadData\config\installation.json') { throw 'Installed production state requires a separately planned identity migration.' }
$before = @()
foreach ($root in @('C:\RowadData','C:\RowadApp','C:\RowadRecovery')) {
    foreach ($item in @(Get-Tree $root)) {
        $acl = Get-Acl -LiteralPath $item.FullName
        foreach ($rule in $acl.Access) {
            if ($rule.AccessControlType -ne 'Allow' -or $rule.IdentityReference.Value -notin @($current.Name,'NT AUTHORITY\SYSTEM','BUILTIN\Administrators')) { throw "Unexpected existing ACL; review before migration: $($item.FullName)" }
        }
        $before += [ordered]@{path=$item.FullName;isDirectory=$item.PSIsContainer;sddl=$acl.Sddl;owner=$acl.Owner}
    }
}
if (-not $Apply) {
    [ordered]@{mode='PREFLIGHT_ONLY';hostIdentity=$hostIdentity;machinePowerShell='7.6.6 x64 MSI';restic='0.19.1 x64';elevated=$elevated;existingObjects=$before.Count;mutationPerformed=$false;nextStep='Run this staged script with -Apply in an elevated interactive signed PowerShell session; password is prompted securely.'} | ConvertTo-Json
    return
}
if (-not $elevated) { throw 'Administrator elevation is required for machine installation and local identity creation; no mutation performed.' }
if ([IO.Path]::GetFullPath($PSCommandPath) -ne (Join-Path $stage 'Initialize-HostingIdentity.ps1')) { throw 'Apply only from the staged, reviewed bootstrap location.' }
Write-Host 'Creating standard local hosting account RowadHost. Keep its password with the responsible operator, not in chat.'
$password = $null
$confirm = $null
while ($true) {
    $password = Read-Host 'Choose a unique hosting password of at least 20 characters' -AsSecureString
    $confirm = Read-Host 'Repeat the hosting password' -AsSecureString
    $a = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($password)
    $b = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($confirm)
    try { $valid = $password.Length -ge 20 -and [Runtime.InteropServices.Marshal]::PtrToStringBSTR($a) -ceq [Runtime.InteropServices.Marshal]::PtrToStringBSTR($b) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($a); [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($b) }
    if ($valid) { break }
    $password.Dispose(); $confirm.Dispose()
    Write-Host 'Use matching entries with at least 20 characters. No system change has been made; try again.' -ForegroundColor Yellow
}
$mutex = $null
$ownsMutex = $false
$record = [ordered]@{instruction=124;startedAt=(Get-Date).ToString('o');hostIdentity=$hostIdentity;status='RUNNING';powerShellInstalled=$false;accountCreated=$false;aclMigrationComplete=$false;identityVerification='NOT_RUN';launchApproved=$false}
try {
    if ($password.Length -lt 20) { throw 'Password must contain at least 20 characters.' }
    $a = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($password)
    $b = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($confirm)
    try { if ([Runtime.InteropServices.Marshal]::PtrToStringBSTR($a) -cne [Runtime.InteropServices.Marshal]::PtrToStringBSTR($b)) { throw 'Passwords do not match.' } }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($a); [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($b) }
    $mutex = [Threading.Mutex]::new($false,'Global\RowadBackupRestore')
    try { $ownsMutex = $mutex.WaitOne(0) } catch [Threading.AbandonedMutexException] { $mutex.ReleaseMutex(); throw 'Abandoned maintenance state requires review.' }
    if (-not $ownsMutex) { throw 'Another ROWAD maintenance operation is active.' }
    $docker = 'C:\Program Files\Docker\Docker\resources\bin\docker.exe'
    foreach ($query in @(
        @('ps','-aq','--filter','label=com.docker.compose.project=rowad'),
        @('volume','ls','-q','--filter','name=^rowad_pgdata$'))) {
        $found = @(& $docker --host 'npipe:////./pipe/dockerDesktopLinuxEngine' @query 2>$null)
        if ($LASTEXITCODE -ne 0 -or $found.Count -ne 0) { throw 'Production runtime absence could not be established; no identity migration performed.' }
    }
    # Recheck under the same maintenance lock before changing anything.
    if (Get-LocalUser -Name $hostName -ErrorAction SilentlyContinue) { throw 'Hosting account appeared during preflight.' }
    if (Test-Path -LiteralPath 'C:\RowadData\config\installation.json') { throw 'Production installation appeared during preflight.' }
    $before | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $stage 'acl-before.json') -Encoding UTF8
    $record | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $resultPath -Encoding UTF8
    $msiArgs = '/i "' + $msi + '" /qn /norestart /L*v "' + (Join-Path $stage 'powershell-msi.log') + '" ADD_PATH=1 ENABLE_PSREMOTING=0 REGISTER_MANIFEST=1 USE_MU=0 ENABLE_MU=0 ADD_EXPLORER_CONTEXT_MENU_OPENPOWERSHELL=0 ADD_FILE_CONTEXT_MENU_RUNPOWERSHELL=0'
    if ($ResumePowerShellInstall) {
        $record.msiExitCode = $resumeRecord.msiExitCode
        $record.msiRetainedFromRecordedAttempt = $true
        $record.restartRequired = $false
    } else {
        $installer = Start-Process -FilePath "$env:WINDIR\System32\msiexec.exe" -ArgumentList $msiArgs -WindowStyle Hidden -PassThru -Wait
        $record.msiExitCode = $installer.ExitCode
        if ($installer.ExitCode -notin @(0,3010)) { throw "PowerShell MSI installation failed: $($installer.ExitCode)" }
        $record.restartRequired = ($installer.ExitCode -eq 3010)
    }
    $record.powerShellInstalled = $true
    $user = New-LocalUser -Name $hostName -Password $password -Description 'ROWAD hosting operator; no staff use' -PasswordNeverExpires -UserMayNotChangePassword
    $record.accountCreated = $true
    $record.hostSid = $user.SID.Value
    if (-not @(Get-LocalGroupMember -SID 'S-1-5-32-545' | Where-Object { $_.SID.Value -eq $user.SID.Value }).Count) {
        Add-LocalGroupMember -SID 'S-1-5-32-545' -Member $user
    }
    if (@(Get-LocalGroupMember -SID 'S-1-5-32-544' | Where-Object { $_.SID.Value -eq $user.SID.Value }).Count) { throw 'Hosting identity must not be an administrator.' }
    # WSL2 Linux mode needs no privileged helper membership; do not add docker-users.
    foreach ($root in @('C:\RowadData','C:\RowadApp','C:\RowadRecovery')) {
        if (-not (Test-Path -LiteralPath $root)) { [void](New-Item -ItemType Directory -Path $root) }
        foreach ($item in @(Get-Tree $root)) { Set-ExactAcl $item $user.SID }
    }
    foreach ($path in @('C:\RowadApp\releases','C:\RowadData\uploads','C:\RowadData\reports-temp','C:\RowadData\config','C:\RowadData\secrets','C:\RowadData\logs','C:\RowadData\status','C:\RowadData\runs','C:\RowadData\backup-staging','C:\RowadData\restore-staging')) {
        if (-not (Test-Path -LiteralPath $path)) { [void](New-Item -ItemType Directory -Path $path) }
        Set-ExactAcl (Get-Item -LiteralPath $path) $user.SID
    }
    [void](New-Item -ItemType Directory -Path "$targetTools\restic\0.19.1")
    Copy-Item -LiteralPath $restic -Destination "$targetTools\restic\0.19.1\restic.exe"
    foreach ($name in @('Verify-HostingIdentity.ps1','common.ps1')) { Copy-Item -LiteralPath (Join-Path $stage $name) -Destination (Join-Path $targetTools $name) }
    foreach ($item in @(Get-Tree $targetTools)) { Set-ExactAcl $item $user.SID -ReadOnlyHost }
    $record.aclMigrationComplete = $true
    $credential = [Management.Automation.PSCredential]::new($hostIdentity,$password)
    $verify = Start-Process -FilePath $pwsh -ArgumentList '-NoProfile -NonInteractive -File C:\RowadOperatorTools\Verify-HostingIdentity.ps1 -ResultPath C:\RowadData\status\hosting-identity-124.json' -Credential $credential -LoadUserProfile -WorkingDirectory $targetTools -WindowStyle Hidden -PassThru
    $null = $verify.Handle
    if (-not $verify.WaitForExit(60000)) { throw 'Identity verification timed out; inspect the host process before retry.' }
    $verify.Refresh()
    if ($verify.ExitCode -ne 0) { throw 'Standard-account verification failed; inspect protected result.' }
    $verification = Get-Content -LiteralPath 'C:\RowadData\status\hosting-identity-124.json' -Raw | ConvertFrom-Json
    $record.identityVerification = $verification
    if ($verification.status -ne 'PASS') { throw 'Standard-account verification did not pass.' }
    $record.status = 'CONFIGURED_PENDING_INTERACTIVE_DOCKER_HANDOVER'
    $record.remaining = @('Sign in to RowadHost and initialize/qualify its Docker WSL environment; do not run competing Desktop sessions','Confirm the actual local Desktop backup location under RowadHost','Install release-delivered PostgreSQL clients and pinned release maintenance tools from the approved offline bundle','Resolve Windows servicing and remaining installed-acceptance gates')
} catch {
    $record.status = 'INCOMPLETE'
    $record.error = $_.Exception.Message
    Write-Host $record.error -ForegroundColor Red
} finally {
    if ($ownsMutex) { $mutex.ReleaseMutex() }
    if ($mutex) { $mutex.Dispose() }
    $password.Dispose(); $confirm.Dispose(); $credential = $null
    $record.completedAt = (Get-Date).ToString('o')
    $record | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $resultPath -Encoding UTF8
}
Write-Host "Result: $($record.status). Record: $resultPath"
if ($record.status -eq 'INCOMPLETE') { throw 'Setup incomplete; preserve partial state and inspect result.json before any retry.' }
