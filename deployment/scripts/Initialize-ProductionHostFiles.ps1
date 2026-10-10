#Requires -Version 7.3
[CmdletBinding()]
param(
    [string] $ApprovedBundlePath='',
    [string] $ApprovedManifestSha256='',
    [string] $ManagerUsername='',
    [string] $ManagerDisplayName='',
    [string] $ReservationRecordPath='',
    [switch] $VerifyOnly,
    [switch] $RequireReady
)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'Packaging-Contract.ps1')
. (Join-Path $PSScriptRoot 'Offline-Images.ps1')
. (Join-Path $PSScriptRoot 'Production-Configuration.ps1')
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$root='C:\RowadData'
$mutex=[Threading.Mutex]::new($false,'Global\RowadProductionConfiguration116')
$held=$false
try {
    try { $held=$mutex.WaitOne(0) } catch [Threading.AbandonedMutexException] {
        $held=$true
        throw 'An interrupted configuration run requires verification before another preparation run.'
    }
    if (-not $held) { throw 'Another production configuration run is active.' }
    if (-not $VerifyOnly) {
        Assert-RowadConfigurationAcl $root
        $desktop=Assert-RowadConfigurationPath ([Environment]::GetFolderPath('DesktopDirectory'))
        $template=Get-Content -LiteralPath (Join-Path $repo 'deployment/templates/setup.config.example.json') -Raw | ConvertFrom-Json -AsHashtable
        if ($template.hostDataRoot -cne $root -or $template.reservedIp -cne '192.168.1.3' -or $template.httpsPort -ne 443 -or $template.minimumFreeGiB -lt 245) {
            throw 'Setup template differs from the reconciled host/IP/port/storage contract.'
        }
        $draftPath=Join-Path $root 'config/production-preparation/setup.pending.json'
        if (Test-Path -LiteralPath $draftPath) {
            Assert-RowadConfigurationAcl $draftPath
            $draft=Get-Content -LiteralPath $draftPath -Raw | ConvertFrom-Json -AsHashtable
            if ($draft.Count -ne $template.Count -or @($draft.Keys | Where-Object { -not $template.ContainsKey($_) }).Count) { throw 'Prepared setup configuration has unreviewed keys.' }
        } else {
            $draft=$template
            $draft.bundlePath=$null; $draft.approvedManifestSha256=$null
            $draft.managerUsername=$null; $draft.managerDisplayName=$null
        }
        $draft.hostDataRoot=$root; $draft.desktopBackupRoot=Join-Path $desktop 'نسخ_رواد_الاحتياطية'
        $draft.caCertificatePath=Join-Path $root 'config/pki-public/rowad-local-ca.crt'
        if ($ApprovedBundlePath -or $ApprovedManifestSha256) {
            $draft.bundlePath=$ApprovedBundlePath; $draft.approvedManifestSha256=$ApprovedManifestSha256
        }
        if ($ManagerUsername -or $ManagerDisplayName) {
            if ($ManagerUsername -cnotmatch '^[A-Za-z0-9._@+-]{3,200}$' -or -not $ManagerDisplayName -or $ManagerDisplayName.Length -gt 200 -or
                $ManagerDisplayName -match '[\x00-\x1f]' -or $ManagerUsername -match 'REPLACE_WITH') { throw 'Supply both approved manager identity fields.' }
            $draft.managerUsername=$ManagerUsername; $draft.managerDisplayName=$ManagerDisplayName
        }
        $images=@(Get-RowadApprovedConfigurationImages $repo $draft.bundlePath $draft.approvedManifestSha256)
        # Never provision a replacement credential set over an existing database.
        $docker=Find-RowadOfflineDocker
        $volumes=(Invoke-RowadPackagingCommand $docker @('volume','ls','--filter','name=^rowad_pgdata$','--format','{{.Name}}') 30).Trim()
        if ($volumes) { throw 'Production database storage exists. Use the existing installation/recovery configuration; no host files were changed.' }
        Initialize-RowadProductionFiles $repo $root $desktop $draft $images -ReconcileApproval:([bool]($ApprovedBundlePath -or $ManagerUsername))
    }
    $report=Test-RowadProductionConfiguration $repo $root $ReservationRecordPath
    if (-not $VerifyOnly) {
        Write-RowadConfigurationFile (Join-Path $root 'config/production-preparation/configuration-status.json') (($report | ConvertTo-Json -Depth 14) + "`n") -Reconcile
        Write-Output "$($report.state): $($report.blockedChecks.Count) pending checks. Protected configuration: $root"
        Write-Output 'Credentials were generated or preserved locally; values were not printed. No application or database was started.'
    } else { $report | ConvertTo-Json -Depth 14 }
    if ($RequireReady -and $report.state -ne 'CONFIGURATION_READY_FOR_GUARDED_SETUP') { exit 2 }
} finally {
    if ($held) { $mutex.ReleaseMutex() }
    $mutex.Dispose()
}
