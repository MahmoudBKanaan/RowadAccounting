param([Parameter(Mandatory)][string]$Root,[Parameter(Mandatory)][ValidateSet('Prepare','Build','Verify')][string]$Phase,[string]$DatabaseId)
$ErrorActionPreference='Stop';$PSNativeCommandUseErrorActionPreference=$false
$runId=(Get-Content -LiteralPath (Join-Path $Root 'ROWAD_COMPLAINT_STATE_RECOVERY.marker') -Raw).Trim()
if($runId -notmatch '^[a-f0-9]{32}$' -or [IO.Path]::GetFullPath($Root) -ne "C:\RowadBuildCache\disposable\complaint-state-recovery\$runId"){throw 'Unowned recovery root.'}
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
function Save($name,$value){[IO.File]::WriteAllText((Join-Path $Root $name),($value|ConvertTo-Json -Depth 30),[Text.UTF8Encoding]::new($false))}
function Query([string]$q){
 if($DatabaseId -notmatch '^[a-f0-9]{64}$'){throw 'Invalid target DB ID.'}
 $o=& docker.exe inspect $DatabaseId|ConvertFrom-Json;if($LASTEXITCODE -ne 0 -or $o.Config.Labels.'com.rowad.test.run' -ne $runId -or $o.Config.Labels.'com.rowad.test.scope' -ne 'complaint-state-recovery-95' -or $o.Name -notlike '*-restored-db'){throw 'Unowned restored database.'}
 $v=& docker.exe exec -i $DatabaseId psql -X -qAt -v ON_ERROR_STOP=1 -U postgres -d rowad -c $q|Out-String;if($LASTEXITCODE -ne 0){throw 'Restored query failed.'};$v.Trim()
}
if($Phase -eq 'Prepare'){
 $tokens=$null;$errors=$null;$ast=[Management.Automation.Language.Parser]::ParseFile((Join-Path $repo 'tests/release/recovery-manifest.Tests.ps1'),[ref]$tokens,[ref]$errors);if($errors.Count){throw 'Fixture factory parse error.'}
 foreach($name in @('Protect','Mk','Put','Sha','Fixture')){$d=$ast.Find({param($n)$n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq $name},$true);if(-not $d){throw 'Missing fixture function.'};Invoke-Expression $d.Extent.Text}
 # Actual builder deliberately permits this one fixed disposable probe base only.
 $inputs=Get-Content -LiteralPath (Join-Path $Root 'fixture-inputs.json') -Raw|ConvertFrom-Json
 $schemaVersion=[string]$inputs.expectedMigrationVersion
 if($schemaVersion -notmatch '^[1-9][0-9]*$'){throw 'Candidate migration contract is missing.'}
 $base='C:\RowadBuildCache\disposable\20-05-recovery-probe';$f=Fixture $false $false $true -SchemaVersion $schemaVersion
 Save 'recovery-generation.json' @{root=$f.Root;id=$f.Id;approvedHash=$f.ApprovedHash;stagingBase=$base;packageScope='SYNTHETIC_DISPOSABLE_BUNDLE_METADATA; runtime is exact instruction90 candidate';ownerRunId=$runId}
 Put (Join-Path $f.Root 'ROWAD_COMPLAINT_STATE_RECOVERY.marker') $runId
 # Export overwrites real database facts; remove only new factory placeholders.
 foreach($name in @('references.csv','database-facts.json')){Remove-Item -LiteralPath (Join-Path $f.Root $name)}
 foreach($suffix in @('.dump','.list','.metadata','.recovery.json')){
  $src=[IO.Path]::GetFullPath((Join-Path $base ($f.Id+$suffix)));$dst=[IO.Path]::GetFullPath((Join-Path $f.Root ('factory-placeholder'+$suffix)))
  if([IO.Path]::GetDirectoryName($src) -ne $base -or -not $dst.StartsWith($f.Root+'\',[StringComparison]::OrdinalIgnoreCase) -or (Test-Path -LiteralPath $dst)){throw 'Unsafe factory-placeholder preservation.'}
  Move-Item -LiteralPath $src -Destination $dst
 }

}else{
 $g=Get-Content -LiteralPath (Join-Path $Root 'recovery-generation.json') -Raw|ConvertFrom-Json
 if([IO.Path]::GetDirectoryName($g.root) -ne 'C:\RowadBuildCache\disposable\20-05-recovery-probe' -or (Get-Content -LiteralPath (Join-Path $g.root 'ROWAD_COMPLAINT_STATE_RECOVERY.marker') -Raw).Trim() -ne $runId){throw 'Unowned generation.'}
 if($Phase -eq 'Build'){
  & (Join-Path $repo 'deployment/scripts/Build-RecoveryManifest.ps1') -GenerationDirectory $g.root -UploadRoot (Join-Path $g.root 'uploads') -ConfigRoot (Join-Path $g.root 'config') -SecretRoot (Join-Path $g.root 'secrets') -ReleaseBundle (Join-Path $g.root 'release') -ApprovedReleaseManifestSha256 $g.approvedHash -DisposableProbe
 }else{
  . (Join-Path $repo 'deployment/scripts/Recovery-FileInventory.ps1');. (Join-Path $repo 'deployment/scripts/Restore-BusinessState.ps1')
  $fresh=Join-Path $Root 'fresh-restored';$resolve={param($p)if($p -notmatch '^/(staging|uploads)/' -or $p -match '(^|/)\.\.(/|$)'){throw 'Unsafe snapshot path.'};Join-Path $fresh $p.TrimStart('/').Replace('/','\')}
  $m=Get-Content -LiteralPath (& $resolve "/staging/$($g.id)/recovery-manifest.json") -Raw|ConvertFrom-Json -AsHashtable -DateKind String
  $i=Assert-RowadRecoveryFileInventory -Manifest $m -ResolveFile $resolve
  $n=Assert-RowadRestoredFileReferences -Query {param($q)Query $q} -Manifest $m -Records $i.Records
  $business=Assert-RowadRestoredBusinessState -Query {param($q)Query $q}
  $tokens=$null;$errors=$null;$ast=[Management.Automation.Language.Parser]::ParseFile((Join-Path $repo 'deployment/scripts/Restore-Host.ps1'),[ref]$tokens,[ref]$errors);if($errors.Count){throw 'Host verifier parse error.'}
  foreach($name in @('AssertBusinessInvariants','AssertCounts')){$d=$ast.Find({param($n)$n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq $name},$true);Invoke-Expression $d.Extent.Text}
  function Sql([string]$Id,[string]$q){if($Id -ne $DatabaseId){throw 'Unowned query.'};Query $q}
  AssertBusinessInvariants $DatabaseId;AssertCounts $DatabaseId $m|Out-Null
  Save 'restored-host-verification.json' @{state='PASS';files=$n;complaintReferences=$i.ComplaintReferences;taskReferences=$i.TaskReferences;included=@($i.Included|Sort-Object);business=$business;financialAndTaskInvariants='PASS';countChecks='PASS';generationId=$g.id}
 }
}
Write-Output "PASS guarded recovery host phase $Phase"
