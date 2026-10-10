[CmdletBinding(DefaultParameterSetName = 'Sequences')]
param(
    [Parameter(ParameterSetName = 'Sequences')] [switch] $VerifySequences,
    [Parameter(ParameterSetName = 'Sequences')] [switch] $ApplySequenceDecision,
    [Parameter(ParameterSetName = 'Sequences', Mandatory)]
    [ValidatePattern('^[a-f0-9]{12,64}$')] [string] $RestoredDbContainerId,
    [Parameter(ParameterSetName = 'Sequences')]
    [ValidatePattern('^[a-f0-9]{12,64}$')] [string] $SurvivingDbContainerId,
    [Parameter(ParameterSetName = 'Sequences')]
    [ValidatePattern('^[a-z][a-z0-9_]{0,62}$')] [string] $DatabaseName = 'rowad',
    [Parameter(Mandatory)] [ValidatePattern('^[a-f0-9]{64}$')] [string] $SnapshotId,
    [Parameter(ParameterSetName = 'Sequences', Mandatory)] [string] $CutoffUtc,
    [Parameter(ParameterSetName = 'Sequences')] [string] $DecisionPath,
    [Parameter(ParameterSetName = 'Sequences')] [switch] $DisposableTest,
    [Parameter(ParameterSetName = 'Stage', Mandatory)]
    [Parameter(ParameterSetName = 'Runtime', Mandatory)]
    [Parameter(ParameterSetName = 'VerifyRecovered', Mandatory)] [string] $ConfigPath,
    [Parameter(ParameterSetName = 'Stage', Mandatory)]
    [Parameter(ParameterSetName = 'Runtime', Mandatory)]
    [Parameter(ParameterSetName = 'VerifyRecovered', Mandatory)] [string] $Destination,
    [Parameter(ParameterSetName = 'Stage', Mandatory)]
    [Parameter(ParameterSetName = 'Runtime', Mandatory)]
    [Parameter(ParameterSetName = 'VerifyRecovered', Mandatory)] [string] $ConfirmSnapshotId,
    [Parameter(ParameterSetName = 'Stage', Mandatory)]
    [Parameter(ParameterSetName = 'Runtime', Mandatory)]
    [Parameter(ParameterSetName = 'VerifyRecovered', Mandatory)] [string] $ConfirmDestination,
    [Parameter(ParameterSetName = 'Runtime', Mandatory)] [switch] $RestoreRuntime,
    [Parameter(ParameterSetName = 'VerifyRecovered', Mandatory)] [switch] $VerifyRecovered,
    [Parameter(ParameterSetName = 'VerifyRecovered', Mandatory)] [string] $RecoveryRecordPath,
    [Parameter(ParameterSetName = 'VerifyRecovered', Mandatory)] [string] $VerificationDecisionPath
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
if ($PSCmdlet.ParameterSetName -eq 'Stage') {
    & (Join-Path $PSScriptRoot 'Restore-Stage.ps1') -ConfigPath $ConfigPath `
        -SnapshotId $SnapshotId -Destination $Destination `
        -ConfirmSnapshotId $ConfirmSnapshotId -ConfirmDestination $ConfirmDestination
    return
}
if ($PSCmdlet.ParameterSetName -eq 'Runtime') {
    & (Join-Path $PSScriptRoot 'Restore-RuntimeStage.ps1') `
        -ConfigPath $ConfigPath -SnapshotId $SnapshotId `
        -Destination $Destination -ConfirmSnapshotId $ConfirmSnapshotId `
        -ConfirmDestination $ConfirmDestination
    return
}
if ($PSCmdlet.ParameterSetName -eq 'VerifyRecovered') {
    $expectedConfig = [IO.Path]::GetFullPath('C:\RowadData\config\backup-run.json')
    if ($ConfirmSnapshotId -cne $SnapshotId -or
        -not [IO.Path]::GetFullPath($Destination).TrimEnd('\').Equals(
            [IO.Path]::GetFullPath($ConfirmDestination).TrimEnd('\'),
            [StringComparison]::OrdinalIgnoreCase) -or
        -not [IO.Path]::GetFullPath($ConfigPath).Equals(
            $expectedConfig, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Verify the exact snapshot, isolated destination and protected backup config.'
    }
    & (Join-Path $PSScriptRoot 'Restore-Host.ps1') -SnapshotId $SnapshotId `
        -Destination $Destination -Prepare -DecisionPath $VerificationDecisionPath `
        -RecoveryRecordPath $RecoveryRecordPath
    return
}
. (Join-Path $PSScriptRoot 'Restore-NumberSequences.ps1')

if ($VerifySequences -eq $ApplySequenceDecision) {
    throw 'Choose exactly one sequence verification or decision-application action.'
}
if ($SurvivingDbContainerId -and $SurvivingDbContainerId -eq $RestoredDbContainerId) {
    throw 'Surviving and restored databases must be distinct containers.'
}
$cutoff = [DateTimeOffset]::MinValue
if (-not [DateTimeOffset]::TryParse($CutoffUtc,
        [Globalization.CultureInfo]::InvariantCulture,
        [Globalization.DateTimeStyles]::AssumeUniversal -bor
        [Globalization.DateTimeStyles]::AdjustToUniversal, [ref]$cutoff) -or
    $cutoff -gt [DateTimeOffset]::UtcNow) {
    throw 'The backup cutoff must be a valid past UTC time.'
}
$mutex = Enter-RowadMaintenanceMutex
$run = $null
try {
    if (-not $DisposableTest) { $null = Assert-RowadInstallationIdentity -Mode Configuration }
    $run = Start-RowadScriptRun -Operation restore-sequences
    $project = Assert-RowadRestoreTarget $RestoredDbContainerId -DisposableTest:$DisposableTest
    if ($DisposableTest -and $DatabaseName -ne 'rowad_dev') {
        throw 'The disposable restore target must use rowad_dev.'
    }
    if (-not $DisposableTest -and $DatabaseName -ne 'rowad') {
        throw 'The production restore target must use the rowad database.'
    }
    if ($SurvivingDbContainerId) {
        $source = @(& docker inspect --format '{{ index .Config.Labels "com.docker.compose.project" }}|{{ index .Config.Labels "com.docker.compose.service" }}|{{ .State.Running }}' $SurvivingDbContainerId)
        if ($LASTEXITCODE -ne 0 -or $source.Count -ne 1 -or
            $source[0] -notmatch '^(rowad|rowad-surviving-[a-z0-9-]{1,40})\|db\|true$') {
            throw 'Surviving evidence must come from an identified live/surviving DB container.'
        }
        $sourceProject = $Matches[1]
        $sourceApps = @(& docker ps --filter "label=com.docker.compose.project=$sourceProject" `
            --filter 'label=com.docker.compose.service=app' --format '{{.ID}}')
        if ($LASTEXITCODE -ne 0 -or $sourceApps.Count -ne 0) {
            throw 'Stop the surviving app writer before treating its sequence state as evidence.'
        }
    }

    # Isolated restoration must remain blocked even if the dump captured IDLE.
    $phase = @(Invoke-RowadRestoreSql $RestoredDbContainerId $DatabaseName `
        "SELECT phase,business_writes_blocked FROM maintenance_state WHERE singleton_id=1")
    if ($phase.Count -ne 1 -or $phase[0] -notmatch '^(IDLE\|f|[A-Z]+\|t)$') {
        throw 'Restored maintenance state is invalid; creation remains blocked.'
    }
    if ($phase[0] -ne 'RECOVERY|t') {
        $changed = @(Invoke-RowadRestoreSql $RestoredDbContainerId $DatabaseName `
            "WITH changed AS (UPDATE maintenance_state SET phase='RECOVERY',business_writes_blocked=true,lease_token=gen_random_uuid(),owner_id='windows-restore-sequences',heartbeat_at=clock_timestamp(),lease_expires_at=clock_timestamp()+interval '5 minutes',updated_at=clock_timestamp(),version=version+1 WHERE singleton_id=1 RETURNING phase) SELECT phase FROM changed")
        if ($changed.Count -ne 1 -or $changed[0] -ne 'RECOVERY') {
            throw 'Could not enter blocked restore verification mode.'
        }
    }
    $restored = Get-RowadNumberState $RestoredDbContainerId $DatabaseName
    $surviving = if ($SurvivingDbContainerId) {
        Get-RowadNumberState $SurvivingDbContainerId $DatabaseName
    } else { $null }
    $plan = [ordered]@{
        schemaVersion = 1; snapshotId = $SnapshotId; cutoffUtc = $cutoff.ToString('o')
        restoredProject = $project; restoredDbContainerId = $RestoredDbContainerId
        survivingDbContainerId = $SurvivingDbContainerId
        restored = $restored; surviving = $surviving
        generatedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        maintenanceBlocked = $true; applicationWriterStopped = $true
    }
    if ($VerifySequences) {
        Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'number-sequence-inspection.json') -Value $plan
        Write-RowadRunState -Run $run -State VERIFIED -Step sequence-inspected
        Write-Output 'تم فحص الأرقام فقط. لا تُفتح عمليات الإنشاء قبل قرار التخصيص والتحقق من بقية الاستعادة.'
        return
    }

    $decisionDirectory = 'C:\RowadData\recovery-decisions'
    New-RowadProtectedDirectory $decisionDirectory
    $expectedPath = Join-Path $decisionDirectory "$SnapshotId.json"
    if (-not $DecisionPath -or
        -not [IO.Path]::GetFullPath($DecisionPath).Equals($expectedPath,
            [StringComparison]::OrdinalIgnoreCase) -or
        -not (Test-Path -LiteralPath $expectedPath -PathType Leaf) -or
        (Get-Item -LiteralPath $expectedPath).Length -gt 32768 -or
        (Get-Item -LiteralPath $expectedPath).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'A protected, exact-snapshot operator allocation record is required.'
    }
    $decisionBytes = [IO.File]::ReadAllBytes($expectedPath)
    $decisionSha256 = [Convert]::ToHexString(
        [Security.Cryptography.SHA256]::HashData($decisionBytes)).ToLowerInvariant()
    $decision = [Text.Encoding]::UTF8.GetString($decisionBytes) |
        ConvertFrom-Json -AsHashtable -DateKind String
    Assert-RowadRestoreDecision $decision $SnapshotId $cutoff.ToString('o')
    Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'operator-allocation-decision.json') -Value $decision
    $targets = [ordered]@{}
    foreach ($kind in $script:RowadNumberKinds.Keys) {
        $first = [long]$script:RowadNumberKinds[$kind].first
        $external = $first - 1
        if ($decision.knownExternalHighWater -and $decision.knownExternalHighWater.Contains($kind) -and
            $null -ne $decision.knownExternalHighWater[$kind]) {
            $external = [long]$decision.knownExternalHighWater[$kind]
            if ($external -lt ($first - 1) -or $external -gt 99999999 -or
                -not $decision.evidenceReferences.Contains($kind) -or
                [string]::IsNullOrWhiteSpace([string]$decision.evidenceReferences[$kind])) {
                throw "External evidence is incomplete for $kind."
            }
        }
        $survivingHigh = if ($surviving) { [long]$surviving[$kind].effectiveHighWater } else { $first - 1 }
        $minimum = [math]::Max([math]::Max([long]$restored[$kind].effectiveHighWater,
            $survivingHigh), $external)
        $reservation = [long]$decision.reservedHighWater[$kind]
        if ($reservation -lt $minimum) {
            throw "Reserved $kind number is below known allocated evidence; creation remains blocked."
        }
        if ($decision.mode -eq 'COMPLETE_EVIDENCE' -and -not $surviving -and
            $external -eq ($first - 1)) {
            throw "Complete external evidence is missing for $kind."
        }
        $targets[$kind] = $reservation
    }
    $plan.decisionMode = $decision.mode
    $plan.decisionSha256 = $decisionSha256
    $plan.approvedBy = $decision.approvedBy
    $plan.unrecoverableWindowEndUtc = $decision.unrecoverableWindowEndUtc
    $plan.targets = $targets
    Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'number-sequence-plan.json') -Value $plan
    Write-RowadRunState -Run $run -State RUNNING -Step sequence-plan-frozen

    foreach ($kind in $script:RowadNumberKinds.Keys) {
        $sequence = $script:RowadNumberKinds[$kind].sequence
        $first = [long]$script:RowadNumberKinds[$kind].first
        $target = [long]$targets[$kind]
        $value = if ($target -lt $first) { $first } else { $target }
        $called = if ($target -lt $first) { 'false' } else { 'true' }
        $result = @(Invoke-RowadRestoreSql $RestoredDbContainerId $DatabaseName `
            "SELECT setval('$sequence'::regclass,$value,$called)")
        if ($result.Count -ne 1 -or $result[0] -ne [string]$value) {
            throw "Failed to advance $kind sequence; creation remains blocked."
        }
    }
    $verified = Get-RowadNumberState $RestoredDbContainerId $DatabaseName
    foreach ($kind in $script:RowadNumberKinds.Keys) {
        if ([long]$verified[$kind].sequenceAllocatedHighWater -lt [long]$targets[$kind]) {
            throw "Post-application sequence check failed for $kind."
        }
    }
    $plan.verified = $verified
    $plan.completedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    Write-RowadAtomicJson -Path (Join-Path $run.RunDirectory 'number-sequence-reconciliation.json') -Value $plan
    Write-RowadRunState -Run $run -State VERIFIED -Step sequences-reconciled
    Write-Output 'تمت تسوية تسلسلات الأرقام الأربعة. تبقى قاعدة الاستعادة في وضع RECOVERY والإنشاء محظوراً حتى اكتمال جميع بوابات الاستعادة.'
} catch {
    if ($run -and -not $run.Failed -and -not $run.Completed) {
        try { Write-RowadRunState -Run $run -State FAILED -Step sequence-reconciliation-failed -ExitCode 1 }
        catch { Write-Warning 'Could not record sequence reconciliation failure.' }
    }
    throw
} finally {
    Exit-RowadMaintenanceMutex $mutex
}
