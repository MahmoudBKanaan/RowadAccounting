# Dot-source after common.ps1. The caller supplies only the approved repository tool.
function Assert-RowadRetentionPreserved {
    param([object[]]$Snapshots, [string[]]$ProtectedIds)
    $ids=@($Snapshots | ForEach-Object { [string]$_['id'] })
    if (@($ids | Select-Object -Unique).Count -ne $ids.Count -or
        @($ids | Where-Object { $_ -notmatch '^[a-f0-9]{64}$' }).Count) {
        throw 'Production snapshot inventory is invalid.'
    }
    foreach ($id in $ProtectedIds) {
        if ($id -notin $ids) { throw 'Retention must preserve the latest two available production snapshots.' }
    }
}

function Invoke-RowadRetentionCycle {
    param([Parameter(Mandatory)] [Collections.IDictionary]$Status,
          [Collections.IDictionary]$LastRetention = @{},
          [Parameter(Mandatory)] [scriptblock]$InvokeTool,
          [Parameter(Mandatory)] [object]$Run)
    if ($Status['backupState'] -ne 'SUCCEEDED' -or
        $Status['lastSuccessfulVerificationLevel'] -ne 'SNAPSHOT_SANITY_CHECKED' -or
        $Status['lastSuccessfulSnapshotId'] -notmatch '^[a-f0-9]{64}$') {
        throw 'Retention requires a newly completed, sanity-checked backup.'
    }
    $snapshotId=[string]$Status['lastSuccessfulSnapshotId']
    $result=[ordered]@{schemaVersion=1;state='SUCCEEDED';snapshotId=$snapshotId;
        keepLast=2;keepDaily=14;keepWeekly=8;keepMonthly=12;alreadyRetained=$false}
    if ($LastRetention['state'] -eq 'SUCCEEDED' -and $LastRetention['snapshotId'] -eq $snapshotId) {
        $result.alreadyRetained=$true
        return $result
    }
    $before=@(& $InvokeTool 'ProductionSnapshots' | ConvertFrom-Json -AsHashtable)
    Assert-RowadRetentionPreserved -Snapshots $before -ProtectedIds @()
    $ordered=@($before | Sort-Object { [DateTimeOffset]::Parse([string]$_['time']) })
    if ($ordered.Count -lt 1 -or $ordered[-1]['id'] -ne $snapshotId) {
        throw 'The published backup is not the latest production snapshot; retention refused.'
    }
    $protected=@($ordered | Select-Object -Last 2 | ForEach-Object { [string]$_['id'] })
    & $InvokeTool 'Check' | Out-Null
    $preview=@(& $InvokeTool 'RetentionPreview' | ConvertFrom-Json -AsHashtable)
    $keep=@(foreach ($group in $preview) { foreach ($item in $group['keep']) { [string]$item['id'] } })
    $remove=@(foreach ($group in $preview) { foreach ($item in $group['remove']) { [string]$item['id'] } })
    $planned=@($keep)+@($remove)
    $beforeIds=@($before | ForEach-Object { [string]$_['id'] })
    if ($planned.Count -ne $beforeIds.Count -or
        @($planned | Select-Object -Unique).Count -ne $planned.Count -or
        @($planned | Where-Object { $_ -notin $beforeIds }).Count -or
        @($protected | Where-Object { $_ -notin $keep -or $_ -in $remove }).Count) {
        throw 'Retention preview does not cover this inventory and preserve its latest two production snapshots.'
    }
    Write-RowadRunState -Run $Run -State RUNNING -Step retention-preview-passed
    & $InvokeTool 'RetentionApply' | Out-Null
    $after=@(& $InvokeTool 'ProductionSnapshots' | ConvertFrom-Json -AsHashtable)
    Assert-RowadRetentionPreserved -Snapshots $after -ProtectedIds $protected
    & $InvokeTool 'Prune' | Out-Null
    & $InvokeTool 'Check' | Out-Null
    $afterPrune=@(& $InvokeTool 'ProductionSnapshots' | ConvertFrom-Json -AsHashtable)
    Assert-RowadRetentionPreserved -Snapshots $afterPrune -ProtectedIds $protected
    $result['protectedSnapshotIds']=$protected
    $result['completedAtUtc']=[DateTimeOffset]::UtcNow.ToString('o')
    return $result
}
