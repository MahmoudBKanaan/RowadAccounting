[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/common.ps1')
$root=Join-Path ([IO.Path]::GetTempPath()) ('rowad-data-classification-'+[guid]::NewGuid().ToString('N'))
New-RowadProtectedDirectory $root
New-RowadProtectedDirectory (Join-Path $root 'config')
$checks=[Collections.Generic.List[object]]::new()
$script:inventory=@{dockerEngineId='fixture-daemon';volumes=@(@{name='existing-volume';driver='local';scope='local';createdAt='2026-10-08T00:00:00Z';mountpoint='/fixture/volume';labels=@{};options=@{}})}
function Get-RowadDataClassificationInventory { return $script:inventory }
function Fixture {
    return @{schemaVersion=1;status='APPROVED';hostDataRoot=$root;selectedRoute='FRESH_SEPARATE_INSTALL';wipeAuthorized=$false;
        inventorySha256=(Get-RowadIdentityHash $script:inventory);
        ownerApproval=@{approvedBy='SYNTHETIC_FIXTURE_APPROVAL_ONLY';approvedAtUtc=[DateTimeOffset]::UtcNow.AddMinutes(-1).ToString('o');evidencePath='fixture-decision.json'};
        resources=@(@{resourceType='DOCKER_VOLUME';identity='existing-volume';classification='DISPOSABLE_TEST_PROVENANCE';evidencePath='fixture-run.json';wipeAuthorized=$false})}
}
function Write-Fixture($Record) {$Record|ConvertTo-Json -Depth 15|Set-Content -LiteralPath (Join-Path $root 'config/data-classification.json') -Encoding utf8}
function Reject([scriptblock]$Action,[string]$Pattern) {
    $message=$null;try{& $Action}catch{$message=$_.Exception.Message}
    if(-not $message -or $message -notmatch $Pattern){throw "Expected refusal $Pattern; observed $message"}
}
function Check([string]$Name,[scriptblock]$Action) {& $Action;$checks.Add(@{name=$Name;result='PASS'});Write-Output "PASS $Name"}
try {
    Check 'missing classification is refused without Docker changes' {Reject {Assert-RowadDataClassificationForFirstInstall $root} 'missing'}
    Check 'complete synthetic no-wipe test selection is accepted' {Write-Fixture (Fixture);Assert-RowadDataClassificationForFirstInstall $root}
    foreach($classification in @('UNKNOWN_PROTECTED','GENUINE_BUSINESS','test-folder','DISPOSABLE_TEST')) {
        Check "unproven/genuine classification $classification refuses fresh install" {
            $record=Fixture;$record.resources[0].classification=$classification;Write-Fixture $record
            Reject {Assert-RowadDataClassificationForFirstInstall $root} 'genuine business data|unknown'
        }
    }
    foreach($route in @('VALIDATED_MIGRATION','VALIDATED_RECOVERY','BLOCKED_REVIEW')) {
        Check "route $route cannot initialize fresh data" {$record=Fixture;$record.selectedRoute=$route;Write-Fixture $record;Reject {Assert-RowadDataClassificationForFirstInstall $root} 'fresh installation was not selected'}
    }
    Check 'pending record is refused' {$record=Fixture;$record.status='PENDING_OWNER_REVIEW';Write-Fixture $record;Reject {Assert-RowadDataClassificationForFirstInstall $root} 'incomplete'}
    Check 'blank approver is refused' {$record=Fixture;$record.ownerApproval.approvedBy='';Write-Fixture $record;Reject {Assert-RowadDataClassificationForFirstInstall $root} 'explicit owner decision'}
    Check 'future approval is refused' {$record=Fixture;$record.ownerApproval.approvedAtUtc=[DateTimeOffset]::UtcNow.AddDays(1).ToString('o');Write-Fixture $record;Reject {Assert-RowadDataClassificationForFirstInstall $root} 'approval time'}
    Check 'wipe permission cannot enter the fresh route' {$record=Fixture;$record.wipeAuthorized=$true;Write-Fixture $record;Reject {Assert-RowadDataClassificationForFirstInstall $root} 'no-wipe'}
    Check 'resource deletion permission cannot enter the fresh route' {$record=Fixture;$record.resources[0].wipeAuthorized=$true;Write-Fixture $record;Reject {Assert-RowadDataClassificationForFirstInstall $root} 'genuine business data|unknown'}
    Check 'changed engine/volume inventory requires review' {$record=Fixture;$record.inventorySha256='a'*64;Write-Fixture $record;Reject {Assert-RowadDataClassificationForFirstInstall $root} 'identity changed'}
    Check 'unlisted volume is refused' {$record=Fixture;$record.resources[0].identity='another-volume';Write-Fixture $record;Reject {Assert-RowadDataClassificationForFirstInstall $root} 'does not cover'}
    Check 'duplicate volume approval is refused' {$record=Fixture;$record.resources+=@($record.resources[0]);Write-Fixture $record;Reject {Assert-RowadDataClassificationForFirstInstall $root} 'does not cover'}
    Check 'empty resource list is refused' {$record=Fixture;$record.resources=@();Write-Fixture $record;Reject {Assert-RowadDataClassificationForFirstInstall $root} 'scoped inventory'}
    Check 'classification protects canonical root before storage operations' {
        $functionText=(Get-Command Assert-RowadFirstInstallStorage).ScriptBlock.ToString()
        if($functionText.IndexOf('Assert-RowadDataClassificationForFirstInstall') -gt $functionText.IndexOf('$queries')){throw 'Classification must run before first-install storage inspection/creation.'}
        if($functionText -notmatch "C:\\RowadData"){throw 'Canonical host binding missing.'}
    }
    Check 'volume creation rechecks classification through shared guard' {
        if((Get-Command New-RowadFirstInstallPostgresVolume).ScriptBlock.ToString() -notmatch 'Assert-RowadFirstInstallStorage'){throw 'Creation must repeat the shared guard.'}
    }
    $result=@{instruction=178;state='PASS_SCOPED_CLASSIFICATION_GUARDS';checks=$checks.ToArray();testCount=$checks.Count;scope='Synthetic reviewed records, mocked inventory and real protected fixture files/ACLs; no production approval, database or volume mutation.';fixtureApprovalsAreNotReal=$true;productionTouched=$false}
    if($ResultPath){$result|ConvertTo-Json -Depth 15|Set-Content -LiteralPath $ResultPath -Encoding utf8}
    Write-Output "PASS $($checks.Count) data classification guard checks."
} finally {
    $resolved=[IO.Path]::GetFullPath($root)
    $prefix=[IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')+'\'
    if(-not $resolved.StartsWith($prefix,[StringComparison]::OrdinalIgnoreCase) -or [IO.Path]::GetFileName($resolved) -notmatch '^rowad-data-classification-[a-f0-9]{32}$'){throw 'Unsafe fixture cleanup path.'}
    Remove-Item -LiteralPath $resolved -Recurse -Force
}
