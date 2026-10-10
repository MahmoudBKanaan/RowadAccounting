[CmdletBinding()]
param([string] $ResultPath)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'Qualification-Migrations.ps1')
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$cases=[Collections.Generic.List[object]]::new()
function Inventory([int[]] $Versions) {
    @($Versions|ForEach-Object{@{relative="backend/src/main/resources/db/migration/V${_}__fixture.sql"}})
}
function Check([string]$Name,[scriptblock]$Body) {
    & $Body
    $cases.Add(@{name=$Name;state='PASS'})
    Write-Output "PASS $Name"
}
Check 'current verified executable migration inventory resolves V48' {
    $inputFiles=@(Get-ChildItem (Join-Path $repo 'backend/src/main/resources/db/migration') -File|ForEach-Object{
        @{relative=[IO.Path]::GetRelativePath($repo,$_.FullName).Replace('\','/')}
    })
    if((Get-RowadQualificationMigrationVersion $inputFiles) -ne '48'){throw 'Wrong current schema.'}
}
foreach($version in @(1,21,46,48)) {
    Check "contiguous V1-V$version candidate resolves its actual latest version" {
        if((Get-RowadQualificationMigrationVersion (Inventory @(1..$version))) -ne [string]$version){throw 'Wrong derived version.'}
    }
}
foreach($invalid in @(
    @{name='empty';inputs=@()},
    @{name='missing middle';inputs=(Inventory @(1,3))},
    @{name='duplicate';inputs=(Inventory @(1,2,2))},
    @{name='starts after V1';inputs=(Inventory @(2,3))},
    @{name='unsupported dotted version';inputs=@(@{relative='backend/src/main/resources/db/migration/V1_1__fixture.sql'})}
)) {
    Check "reject $($invalid.name)" {
        $rejected=$false
        try{Get-RowadQualificationMigrationVersion $invalid.inputs|Out-Null}catch{$rejected=$true}
        if(-not $rejected){throw 'Malformed migration contract accepted.'}
    }
}
$record=@{state='PASS';cases=@($cases.ToArray());count=$cases.Count;productionTouched=$false;scope='Migration version contract only; candidate image scenarios not executed'}
if($ResultPath){[IO.File]::WriteAllText($ResultPath,($record|ConvertTo-Json -Depth 8))}
Write-Output "PASS $($cases.Count) candidate migration contract checks"
