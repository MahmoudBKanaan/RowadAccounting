[CmdletBinding()]
param([string]$ResultPath)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'deployment/scripts/Production-NetworkPolicy.ps1')
$root=Join-Path 'C:\RowadBuildCache\disposable\production-isolation' ([guid]::NewGuid().ToString('N'))
$cases=[Collections.Generic.List[object]]::new()
$record=@{schemaVersion=1;instruction=134;state='RUNNING';scope='SOURCE_AND_ISOLATED_TOOL_CHECKS';fixtureRoot=$root;productionTouched=$false;normalClientVerified=$false;routerVerified=$false;launchApproved=$false}
function Require($ok,$message){if(-not $ok){throw $message}}
function Case($name,[scriptblock]$body){& $body;$cases.Add(@{name=$name;result='PASS'});Write-Output "PASS $name"}
function Reject([scriptblock]$body){$rejected=$false;try{& $body|Out-Null}catch{$rejected=$true};Require $rejected 'Unsafe network exposure accepted.'}
function NoLinks($path){$walk=[IO.Path]::GetFullPath($path);while($walk){if((Test-Path -LiteralPath $walk) -and ((Get-Item -LiteralPath $walk -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked fixture path refused.'};$walk=[IO.Path]::GetDirectoryName($walk)}}
function Assert-NoNetworkRuns($text,$count) {
    $tokens=$null;$errors=$null;$ast=[Management.Automation.Language.Parser]::ParseInput($text,[ref]$tokens,[ref]$errors)
    Require (-not $errors.Count) 'Restore source did not parse.'
    $commands=@($ast.FindAll({param($n) $n -is [Management.Automation.Language.CommandAst] -and $n.GetCommandName() -eq 'docker' -and $n.CommandElements.Count -gt 1 -and $n.CommandElements[1].Extent.Text -eq 'run'},$true))
    Require ($commands.Count -eq $count) 'Unexpected isolated restore run command set.'
    foreach($command in $commands) {
        $parts=@($command.CommandElements|ForEach-Object {$_.Extent.Text.Trim("'`"")})
        Require (-not @($parts|Where-Object {$_ -match '^(--publish(?:=|$|-all)|-p(?:$|\d)|-P$)'}).Count) 'Restore must never publish a host port.'
        $network=[Array]::IndexOf($parts,'--network')
        Require ($network -ge 0 -and $parts[$network+1] -eq 'none') 'Isolated restore must use network none.'
    }
}
$sources=@('deployment/compose.yaml','deployment/nginx/production.conf','deployment/scripts/Restore-RuntimeStage.ps1','deployment/scripts/Backup-SnapshotHealth.ps1','deployment/scripts/Restore-Host.ps1','deployment/scripts/Invoke-MaintenanceTool.ps1','deployment/scripts/Invoke-LocalMaintenanceControl.ps1','backend/src/main/resources/application.yaml','backend/src/main/java/com/rowad/operations/LocalMaintenanceControl.java')
$before=@($sources|ForEach-Object {@{path=$_;sha256=(Get-FileHash -LiteralPath (Join-Path $repo $_) -Algorithm SHA256).Hash}})
try {
    NoLinks $root;$null=New-Item -ItemType Directory -Path $root
    $proxy=Get-Content -LiteralPath (Join-Path $repo 'deployment/nginx/production.conf') -Raw
    foreach($route in @('/internal','/actuator','/api/v1/internal','/api/v1/actuator','/api/v1/maintenance','/api/v1/diagnostics')) {
        Case "proxy exact/prefix denies $route" {
            $escaped=[regex]::Escape($route)
            Require ($proxy -match "(?m)^\s*location = $escaped \{ return 404; \}" -and $proxy -match "(?m)^\s*location \^~ $escaped/ \{ return 404; \}") 'Missing explicit private route denial.'
        }
    }
    Case 'diagnostics loopback health-only with no detail' {
        $app=Get-Content -LiteralPath (Join-Path $repo 'backend/src/main/resources/application.yaml') -Raw
        Require ($app -match '(?s)management:\s+server:\s+address: 127\.0\.0\.1\s+port: \$\{ROWAD_MANAGEMENT_PORT:9090\}' -and $app -match 'include: health' -and $app -match 'show-details: never') 'Diagnostics policy changed.'
    }
    Case 'maintenance controller requires local peer/local destination and secret' {
        $control=Get-Content -LiteralPath (Join-Path $repo 'backend/src/main/java/com/rowad/operations/LocalMaintenanceControl.java') -Raw
        Require ($control.Contains('!loopback(request.getRemoteAddr())') -and $control.Contains('!loopback(request.getLocalAddr())') -and $control.Contains('configuredSecret.length() < 32') -and $control.Contains('MessageDigest.isEqual')) 'Local maintenance authentication boundary changed.'
    }
    Case 'host maintenance uses docker exec and container loopback only' {
        $control=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/Invoke-LocalMaintenanceControl.ps1') -Raw
        Require ($control.Contains('http://127.0.0.1:8080/internal/maintenance') -and $control.Contains('docker exec -i') -and $control.Contains('X-Rowad-Maintenance-Key: $key') -and -not ($control -match '--publish|--network host')) 'Host control acquired external ingress.'
    }
    $restore=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/Restore-RuntimeStage.ps1') -Raw
    $health=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/Backup-SnapshotHealth.ps1') -Raw
    Case 'three restore-runtime containers have no networking/publication' {Assert-NoNetworkRuns $restore 3}
    Case 'snapshot health PostgreSQL has no networking/publication' {Assert-NoNetworkRuns $health 1}
    foreach($flag in @('--publish 5432:5432','--publish=5432:5432','--publish-all','-p 5432:5432','-P')) {
        $fault=$restore.Replace('--network none',"--network none $flag")
        Case "restore publication mutation rejected $flag" {Reject {Assert-NoNetworkRuns $fault 3}}
    }
    Case 'restore host-network mutation rejected' {Reject {Assert-NoNetworkRuns ($restore.Replace('--network none','--network host')) 3}}
    Case 'host restore prepares database service only on isolated project' {
        $hostRestore=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/Restore-Host.ps1') -Raw
        Require ($hostRestore.Contains("`$project = 'rowad-restore-' +") -and $hostRestore.Contains("Compose @('up','-d','--no-build','--pull','never','db')") -and -not ($hostRestore -match "Compose @\('up'.*'(app|web)'")) 'Temporary host-restore start set changed.'
        Require ($hostRestore.Contains('"${NetworkProject}_database"') -and -not ($hostRestore -match "'--publish'|'--publish-all'")) 'Restore hydration must remain on the private database network without published ports.'
        $tokens=$null;$errors=$null;$ast=[Management.Automation.Language.Parser]::ParseInput($hostRestore,[ref]$tokens,[ref]$errors)
        $runs=@($ast.FindAll({param($n) $n -is [Management.Automation.Language.CommandAst] -and $n.GetCommandName() -eq 'Docker' -and $n.CommandElements.Count -gt 1 -and $n.CommandElements[1].Extent.Text -match "^@\('run'"},$true))
        Require ($runs.Count -eq 1) 'Unexpected host-restore Docker run set.'
        $flags=@($runs[0].FindAll({param($n) $n -is [Management.Automation.Language.StringConstantExpressionAst]},$true)|ForEach-Object {$_.Value})
        Require (-not @($flags|Where-Object {$_ -match '^(--publish(?:=|$|-all)|-p(?:$|\d)|-P$)'}).Count) 'Host-restore hydration published a port.'
    }
    # Execute exact maintenance script with ONLY hardcoded host paths redirected
    # into this owned fixture; no Docker command runs in DryRun mode.
    foreach($part in @('backup-staging','secrets')){$null=New-Item -ItemType Directory -Path (Join-Path $root $part)}
    Set-Content -LiteralPath (Join-Path $root 'secrets/backup-db-password.txt') -Value 'NONSECRET_DISPOSABLE_PATH_FIXTURE'
    $tool=Join-Path $root 'Invoke-MaintenanceTool.ps1'
    $source=Get-Content -LiteralPath (Join-Path $repo 'deployment/scripts/Invoke-MaintenanceTool.ps1') -Raw
    Require (-not ($source -match "'--publish'|'--publish-all'|'-p'|'-P'|docker\.sock|npipe:")) 'Maintenance acquired publication or a Docker socket.'
    [IO.File]::WriteAllText($tool,$source.Replace('C:\RowadData',$root))
    foreach($operation in @('Versions','DumpList','References')) {
        Case "maintenance $operation dry-run reports actual private network" {
            $p=& $tool -Operation $operation -Generation fixture -ImageReference ('rowad/maintenance@sha256:'+('a'*64)) -DryRun
            $expected=if($operation -eq 'Versions'){'none'}else{'rowad_database'}
            Require ($p.Network -eq $expected -and -not $p.DockerSocketMounted -and $p.PullPolicy -eq 'never') 'Maintenance network preview incorrect.'
        }
    }
    Case 'valid public HTTPS root accepted' {Assert-RowadIngressHttpStatus '/' 'HTTP/1.1 200 OK'}
    Case 'unavailable public HTTPS root rejected' {Reject {Assert-RowadIngressHttpStatus '/' 'HTTP/1.1 503 Unavailable'}}
    Case 'all 18 private/encoded routes require 404' {
        $paths=@(Get-RowadPrivateIngressProbePaths);Require ($paths.Count -eq 18) 'Probe route inventory changed.'
        foreach($path in $paths){Assert-RowadIngressHttpStatus $path 'HTTP/1.1 404 Not Found'}
    }
    foreach($status in @('200 OK','401 Unauthorized','302 Found','500 Error')) {
        Case "private-route $status is not accepted as isolation" {foreach($path in @(Get-RowadPrivateIngressProbePaths)){Reject {Assert-RowadIngressHttpStatus $path "HTTP/1.1 $status"}}}
    }
    Case 'unknown probe path rejected' {Reject {Assert-RowadIngressHttpStatus '/unreviewed' 'HTTP/1.1 404 Not Found'}}
    Case 'runtime/source bytes unchanged during qualification' {foreach($file in $before){Require ((Get-FileHash -LiteralPath (Join-Path $repo $file.path) -Algorithm SHA256).Hash -eq $file.sha256) 'Source changed during isolation verification.'}}
    $record.state='PASS'
}catch{$record.state='FAIL';$record.error=$_.Exception.Message;throw}
finally {
    NoLinks $root
    Require ($root.StartsWith('C:\RowadBuildCache\disposable\production-isolation\',[StringComparison]::OrdinalIgnoreCase) -and [IO.Path]::GetFileName($root) -match '^[a-f0-9]{32}$') 'Unsafe fixture cleanup path.'
    if(Test-Path -LiteralPath $root){Require (-not @(Get-ChildItem -LiteralPath $root -Force -Recurse|Where-Object {$_.Attributes -band [IO.FileAttributes]::ReparsePoint}).Count) 'Linked cleanup refused.';Remove-Item -LiteralPath $root -Recurse -Force}
    $record.fixtureRemoved=-not(Test-Path -LiteralPath $root);$record.sourceInputs=$before;$record.cases=@($cases.ToArray());$record.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o')
    if($ResultPath){$record|ConvertTo-Json -Depth 12|Set-Content -LiteralPath $ResultPath -Encoding utf8}
}
Write-Output "PASS $($cases.Count) isolation source/tool checks; normal clients/router/installed restore NOT RUN."
