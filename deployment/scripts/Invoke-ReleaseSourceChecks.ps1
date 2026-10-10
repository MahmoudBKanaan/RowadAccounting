[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$tracked=@(& git -C $repo ls-files)
if($LASTEXITCODE -ne 0){throw 'Cannot enumerate committed source.'}
$forbidden=@($tracked|Where-Object{
 $_ -match '^(output/|META-INF/|\.codex/|release/(dev-|\.package-staging-|out/))' -or
 $_ -match '(?i)(^|/)(secrets|pgdata|node_modules|target|dist)/' -or
 $_ -match '(?i)\.(p12|pfx|pem|key|dump|bak|sqlite3?)$'
})
if($forbidden.Count){throw "Runtime/secret files committed: $($forbidden -join ', ')"}
$files=@(Get-ChildItem (Join-Path $repo 'deployment/scripts'),(Join-Path $repo 'tests/release') -Filter '*.ps1' -Recurse -File)
$files+=Get-Item (Join-Path $repo 'tests/validate-acceptance-matrix.ps1'),(Join-Path $repo 'Start-Rowad.ps1')
foreach($file in $files){
 $tokens=$null;$errors=$null
 [void][Management.Automation.Language.Parser]::ParseFile($file.FullName,[ref]$tokens,[ref]$errors)
 if($errors.Count){throw "Syntax failed: $($file.FullName): $($errors[0].Message)"}
}
& (Join-Path $PSHOME ('pwsh'+$(if($IsWindows){'.exe'}))) -NoProfile -File (Join-Path $repo 'tests/validate-acceptance-matrix.ps1')
if($LASTEXITCODE -ne 0){throw 'Acceptance matrix validation failed.'}
Write-Output "PASS source inventory, $($files.Count) PowerShell parses and current acceptance matrix."
