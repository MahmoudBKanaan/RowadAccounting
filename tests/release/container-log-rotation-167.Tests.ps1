[CmdletBinding()]
param([Parameter(Mandatory)][string]$EvidenceRoot)
$ErrorActionPreference='Stop'
if($EvidenceRoot -notmatch '^C:\\RowadBuildCache\\disposable\\operations-167\\[a-f0-9]{32}$' -or
 (Get-Content -LiteralPath (Join-Path $EvidenceRoot 'ROWAD_OPERATIONS167_DISPOSABLE.marker') -Raw).Trim() -ne 'ROWAD_OPERATIONS167_DISPOSABLE_V1'){throw 'Wrong disposable root.'}
$token=[guid]::NewGuid().ToString('N');$container=$null
function Owned {
 if($container -notmatch '^[a-f0-9]{64}$'){throw 'Invalid container ID.'}
 $label=& docker inspect --format '{{index .Config.Labels "rowad.log167"}}' $container
 if($LASTEXITCODE -ne 0 -or $label.Trim() -ne $token){throw 'Container ownership mismatch.'}
}
$code='i=0; line=$(printf "%0511d" 0); while [ "$i" -lt 90000 ]; do printf "%s\n" "$line"; i=$((i+1)); done'
try {
 $container=(& docker run -d --pull never --network none --memory 64m --pids-limit 32 --label "rowad.log167=$token" --name "rowad-log167-$token" --log-driver json-file --log-opt max-size=10m --log-opt max-file=3 --entrypoint /bin/sh 'postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652' -c $code).Trim()
 if($LASTEXITCODE -ne 0){throw 'Disposable logger creation failed.'};Owned
 $exit=& docker wait $container
 if($LASTEXITCODE -ne 0 -or $exit.Trim() -ne '0'){throw 'Disposable writer failed.'}
 $config=(& docker inspect --format '{{json .HostConfig.LogConfig}}' $container)|ConvertFrom-Json
 if($config.Type -ne 'json-file' -or $config.Config.'max-size' -ne '10m' -or $config.Config.'max-file' -ne '3'){throw 'Runtime log bounds wrong.'}
 # Stream logs to a disposable file; never print diagnostic payloads into the chat.
 $output=Join-Path $EvidenceRoot 'rotated-container-output.txt'
 $start=[Diagnostics.ProcessStartInfo]::new('docker');$start.UseShellExecute=$false;$start.CreateNoWindow=$true;$start.RedirectStandardOutput=$true
 foreach($argument in @('logs',$container)){$null=$start.ArgumentList.Add($argument)}
 $process=[Diagnostics.Process]::Start($start)
 $stream=[IO.FileStream]::new($output,[IO.FileMode]::Create,[IO.FileAccess]::Write,[IO.FileShare]::None)
 try{$process.StandardOutput.BaseStream.CopyTo($stream);$process.WaitForExit();if($process.ExitCode -ne 0){throw 'Log read failed.'}}
 finally{$stream.Dispose();$process.Dispose()}
 $bytes=(Get-Item -LiteralPath $output).Length
 if($bytes -le 0 -or $bytes -gt 3*10*1024*1024 -or $bytes -ge 90000*512){throw 'Logs did not rotate to their bounded retained set.'}
 @{state='PASS';containerId=$container;generatedPayloadBytes=90000*512;retainedPayloadBytes=$bytes;runtimeLogConfig=$config;
  productionTouched=$false;actualDockerLogRotation=$true} | ConvertTo-Json -Depth 5 |
  Set-Content -LiteralPath (Join-Path $EvidenceRoot 'container-log-evidence.json') -Encoding utf8
 Write-Output "PASS actual json-file rotation: generated 46080000 payload bytes; retained $bytes bytes."
}finally{if($container){Owned;& docker rm -f -v $container|Out-Null;if($LASTEXITCODE -ne 0){throw 'Owned logger cleanup failed.'}}}
