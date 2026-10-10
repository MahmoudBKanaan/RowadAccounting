$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot '../../deployment/scripts/SameSchema-UpdatePolicy.ps1')
function Assert-Reject([scriptblock] $Check) {
    try { & $Check; throw 'EXPECTED_REJECTION_MISSING' }
    catch { if ($_.Exception.Message -eq 'EXPECTED_REJECTION_MISSING') { throw } }
}
$manifest = @{images=@('db','maintenance','app','web' | ForEach-Object {
    @{service=$_;imageId=('sha256:' + ('a' * 64))}
});source=@{files=@('backend/src/main/resources/db/migration/V1.sql','backend/pom.xml',
    'frontend/package.json','frontend/package-lock.json','deployment/compose.yaml' | ForEach-Object {
        @{path=$_;sha256=('a' * 64)}
    })}}
$copy = { $manifest | ConvertTo-Json -Depth 10 | ConvertFrom-Json -AsHashtable }
$candidate = & $copy
$candidate.images[2].imageId = 'sha256:' + ('b' * 64)
Assert-RowadSameSchemaPair $manifest $candidate
foreach ($index in @(0,1)) {
    $candidate = & $copy; $candidate.images[$index].imageId = 'sha256:' + ('b' * 64)
    Assert-Reject { Assert-RowadSameSchemaPair $manifest $candidate }
}
foreach ($index in 0..4) {
    $candidate = & $copy; $candidate.source.files[$index].sha256 = 'b' * 64
    Assert-Reject { Assert-RowadSameSchemaPair $manifest $candidate }
}
$candidate = & $copy
$candidate.source.files += @{path='backend/src/main/resources/db/migration/V2.sql';sha256=('b' * 64)}
Assert-Reject { Assert-RowadSameSchemaPair $manifest $candidate }

function Exercise-Switch([string] $Failure, [bool] $RollbackWorks, [string[]] $Expected) {
    $events = [Collections.Generic.List[string]]::new()
    $raised = [Collections.Generic.HashSet[string]]::new()
    $callbacks = @{
        Close = { $events.Add('close'); if ($Failure -eq 'close' -and $raised.Add('close')) { throw 'close failed' } }
        Install = { $events.Add('install'); if ($Failure -eq 'install') { throw 'install failed' } }
        Verify = { $events.Add('verify'); if ($Failure -eq 'verify') { throw 'verify failed' } }
        Rollback = { $events.Add('rollback'); if (-not $RollbackWorks) { throw 'rollback failed' } }
        VerifyRollback = { $events.Add('verify-old') }
        Open = { $events.Add('open'); if ($Failure -eq 'open' -and $raised.Add('open')) { throw 'open failed' } }
        Record = { param($phase) $events.Add($phase); if ($Failure -eq 'record' -and $phase -eq 'CLOSED') { throw 'record failed' } }
    }
    try { Invoke-RowadSameSchemaSwitch @callbacks }
    catch { if (-not $Failure) { throw } }
    if (($events -join ',') -cne ($Expected -join ',')) { throw "Unexpected switch containment sequence: $events" }
}
Exercise-Switch '' $true @('close','CLOSED','install','verify','VERIFIED','open','SUCCEEDED')
Exercise-Switch 'install' $true @('close','CLOSED','install','close','rollback','verify-old','ROLLED_BACK_VERIFIED','open','ROLLED_BACK')
Exercise-Switch 'verify' $true @('close','CLOSED','install','verify','close','rollback','verify-old','ROLLED_BACK_VERIFIED','open','ROLLED_BACK')
Exercise-Switch 'verify' $false @('close','CLOSED','install','verify','close','rollback','close','FAILED_CLOSED')
Exercise-Switch 'close' $true @('close','close','rollback','verify-old','ROLLED_BACK_VERIFIED','open','ROLLED_BACK')
Exercise-Switch 'open' $true @('close','CLOSED','install','verify','VERIFIED','open','close','rollback','verify-old','ROLLED_BACK_VERIFIED','open','ROLLED_BACK')
Exercise-Switch 'record' $true @('close','CLOSED','close','rollback','verify-old','ROLLED_BACK_VERIFIED','open','ROLLED_BACK')
Write-Output 'PASS same-schema compatibility, verified rollback and partial-switch containment (16 cases)'
