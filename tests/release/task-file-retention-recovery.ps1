[CmdletBinding()]
param([Parameter(Mandatory)][string]$FixtureRecord)
$ErrorActionPreference='Stop';$PSNativeCommandUseErrorActionPreference=$false
$fixture=Get-Content -LiteralPath $FixtureRecord -Raw|ConvertFrom-Json -AsHashtable
$root=[IO.Path]::GetFullPath($fixture.fixtureRoot)
if(-not $root.StartsWith('C:\RowadBuildCache\disposable\task-file-retention-production\',[StringComparison]::OrdinalIgnoreCase) -or
   (Get-Content -LiteralPath (Join-Path $root 'ROWAD_RETENTION_FIXTURE.marker') -Raw).Trim() -ne $fixture.runId){throw 'Unmarked retention fixture'}
$container=$fixture.dbContainer
$label=& docker inspect $container --format '{{index .Config.Labels "rowad.retention.run"}}'
if($LASTEXITCODE -ne 0 -or $label -ne $fixture.runId){throw 'Unowned retention fixture container'}
. (Join-Path $PSScriptRoot '../../deployment/scripts/Recovery-FileInventory.ps1')
. (Join-Path $PSScriptRoot '../../deployment/scripts/Restore-DrillScope.ps1')
$query={param($sql)
    $output=$sql|& docker exec -i $container psql -X -At -v ON_ERROR_STOP=1 -U postgres -d rowad_retention_restore | Out-String
    if($LASTEXITCODE -ne 0){throw 'Restored fixture SQL failed'};$output.Trim()
}
$manifest=@{schemaVersion=2;inventory=@{schemaVersion=2;csvSchemaVersion=2;indexSchemaVersion=2;includeListSchemaVersion=1};
 finalizedFiles=@{referenceSchemaVersion=2;referenceTypes=@('task_attachment','complaint_attachment');uniqueCount=3;uniqueStorageKeyCount=3;referenceCounts=@{task_attachment=2;complaint_attachment=2}};
 database=@{invoiceCount=0;receiptCount=0;invoicePdfInDumpCount=0;receiptPdfInDumpCount=0}}
$verified=Assert-RowadRestoredFileReferences -Query $query -Manifest $manifest -Records $fixture.records
if($verified -ne 3){throw 'Incomplete restored file inventory'}
$counts=Get-RowadRecoveryBusinessCounts -Query $query
Assert-RowadRestoreDrillCounts -Scope SNAPSHOT_RECOVERY -Counts $counts -Manifest $manifest -Verified @{referencedFileHashCount=$fixture.restoredFileHashes.Count;documentHashCount=0}
@{state='PASS';independentFileCount=$verified;counts=$counts;productionTouched=$false}|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $root 'recovery-result.json')
Write-Output 'PASS production independent restored-file reconstruction and drill counts'
