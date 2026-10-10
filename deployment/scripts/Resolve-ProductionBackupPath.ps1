[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$ExpectedWindowsIdentity,
    [Parameter(Mandatory)][string]$OutputDirectory
)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
# Resolve under the selected user's loaded profile, never infer from C:\Users,
# another profile's registry or an environment variable naming that account.
$repository=Get-RowadDesktopBackupRoot -ExpectedWindowsIdentity $ExpectedWindowsIdentity
$out=Assert-RowadUnsyncedLocalPath -Path $OutputDirectory -Label 'Backup path configuration drafts'
$parent=Split-Path -Parent $out
Assert-RowadProtectedDirectory $parent
if(Test-Path -LiteralPath $out){throw 'Use a fresh draft directory; existing configuration is never overwritten.'}
if($out.Equals($repository,[StringComparison]::OrdinalIgnoreCase) -or
   $out.StartsWith($repository+'\',[StringComparison]::OrdinalIgnoreCase)){throw 'Configuration drafts must stay outside the backup repository.'}
$templateRoot=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../templates'))
$specs=@(
    @{name='setup';file='setup.config.example.json';field='desktopBackupRoot'},
    @{name='backup-repository';file='backup-repository.config.example.json';field='repositoryPath'},
    @{name='backup-run';file='backup-run.config.example.json';field='repositoryPath'},
    @{name='restore-drill.representative';file='restore-drill.representative.example.json';field='repositoryPath'},
    @{name='restore-drill.snapshot-recovery';file='restore-drill.snapshot-recovery.example.json';field='repositoryPath'}
)
$drafts=@(foreach($spec in $specs){
    $source=Join-Path $templateRoot $spec.file
    $null=Assert-RowadUnsyncedLocalPath -Path $source -Label 'Backup configuration template'
    $value=Get-Content -LiteralPath $source -Raw|ConvertFrom-Json -AsHashtable
    $value[$spec.field]=$repository
    if($value.ContainsKey('expectedWindowsIdentity')){$value.expectedWindowsIdentity=[Security.Principal.WindowsIdentity]::GetCurrent().Name}
    @{name=$spec.name;field=$spec.field;value=$value;templateSha256=(Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash.ToLowerInvariant()}
})
New-Item -ItemType Directory -Path $out|Out-Null
Assert-RowadProtectedDirectory $out
$outputs=@(foreach($draft in $drafts){
    $target=Join-Path $out ($draft.name+'.draft.json')
    [IO.File]::WriteAllText($target,($draft.value|ConvertTo-Json -Depth 15)+[Environment]::NewLine,[Text.UTF8Encoding]::new($false))
    Assert-RowadProtectedFile $target
    @{file=[IO.Path]::GetFileName($target);repositoryField=$draft.field;repositoryPath=$repository;templateSha256=$draft.templateSha256;sha256=(Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLowerInvariant()}
})
$record=[ordered]@{schemaVersion=1;instruction=145;observedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');state='RESOLVED_DRAFTS_NOT_INSTALLED';expectedWindowsIdentity=[Security.Principal.WindowsIdentity]::GetCurrent().Name;sid=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value;desktop=[Environment]::GetFolderPath('DesktopDirectory');repositoryPath=$repository;repositoryExists=(Test-Path -LiteralPath $repository);repositoryCreated=$false;repositoryInitialized=$false;repositoryApproved=$false;schedulerRegistered=$false;launchApproved=$false;outputDirectory=$out;drafts=$outputs;remaining='Replace remaining release/approval/manager/recovery placeholders and review protected production configurations before installation.'}
$record|ConvertTo-Json -Depth 10|Set-Content -LiteralPath (Join-Path $out 'backup-path-selection.json') -Encoding utf8
Write-Output "RESOLVED $repository for $ExpectedWindowsIdentity; five protected drafts written. Repository not initialized and no task registered."
