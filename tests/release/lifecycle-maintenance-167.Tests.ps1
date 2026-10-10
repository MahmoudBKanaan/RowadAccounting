[CmdletBinding()]
param([Parameter(Mandatory)][string]$EvidenceRoot)
$ErrorActionPreference='Stop'
if ($EvidenceRoot -notmatch '^C:\\RowadBuildCache\\disposable\\operations-167\\[a-f0-9]{32}$' -or
    (Get-Content -LiteralPath (Join-Path $EvidenceRoot 'ROWAD_OPERATIONS167_DISPOSABLE.marker') -Raw).Trim() -ne 'ROWAD_OPERATIONS167_DISPOSABLE_V1') {throw 'Wrong marked disposable root.'}
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$snapshot=Join-Path $EvidenceRoot ('build-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path (Join-Path $snapshot 'backend'),(Join-Path $snapshot 'docs') -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $repo 'backend/pom.xml') -Destination (Join-Path $snapshot 'backend/pom.xml')
Copy-Item -LiteralPath (Join-Path $repo 'backend/src') -Destination (Join-Path $snapshot 'backend/src') -Recurse
Copy-Item -LiteralPath (Join-Path $repo 'docs/openapi.yaml') -Destination (Join-Path $snapshot 'docs/openapi.yaml')
$token=[guid]::NewGuid().ToString('N');$database='rowad_ops167_'+$token;$container=$null
function Owned {
 if ($container -notmatch '^[a-f0-9]{64}$') {throw 'Invalid container ID.'}
 $label=& docker inspect --format '{{index .Config.Labels "rowad.verification167"}}' $container
 if ($LASTEXITCODE -ne 0 -or $label.Trim() -ne $token) {throw 'Container ownership mismatch.'}
}
try {
 $container=(& docker run -d --pull never --label "rowad.verification167=$token" --name "rowad-lifecycle167-$token" -p '127.0.0.1::5432' -e POSTGRES_HOST_AUTH_METHOD=trust 'postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652').Trim()
 if ($LASTEXITCODE -ne 0) {throw 'Disposable database creation failed.'};Owned
 $ready=$false
 for($attempt=0;$attempt -lt 40;$attempt++) {
   & docker exec $container pg_isready -U postgres *> $null
   if ($LASTEXITCODE -eq 0) {Start-Sleep -Seconds 1;$ready=$true;break}
   Start-Sleep -Milliseconds 500
 }
 if(-not $ready){throw 'Database not ready.'}
 Owned
 & docker exec $container psql -U postgres -v ON_ERROR_STOP=1 -c "CREATE DATABASE $database" *> $null
 if($LASTEXITCODE -ne 0){throw 'Disposable database setup failed.'}
 & docker exec $container psql -U postgres -d $database -v ON_ERROR_STOP=1 -c "CREATE TABLE rowad167_fixture_guard(nonce text NOT NULL);INSERT INTO rowad167_fixture_guard VALUES ('$token');" *> $null
 if($LASTEXITCODE -ne 0){throw 'Disposable marker creation failed.'}
 $port=(& docker port $container 5432/tcp).Trim()
 if($port -notmatch '^127\.0\.0\.1:([0-9]+)$'){throw 'Port is not loopback-only.'};$number=$Matches[1]
 $env:ROWAD167_JDBC_URL="jdbc:postgresql://127.0.0.1:$number/$database";$env:ROWAD167_NONCE=$token;$env:ROWAD167_ROOT=$EvidenceRoot
 $env:JAVA_HOME='C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1';$env:PATH=$env:JAVA_HOME+'\bin;'+$env:PATH
 Push-Location (Join-Path $snapshot 'backend')
 try {
   & 'C:\RowadBuildTools\maven-3.9.16\apache-maven-3.9.16\bin\mvn.cmd' -o '-Dmaven.repo.local=C:\RowadBuildCache\packages\maven-repository' '-Dtest=LifecycleMaintenance167Tests,LogRotation167Tests,OperationsStatusServiceTests,OperationsControllerTests,OperationalSignalsTests,CertificateStatusReaderTests,OperationsOpenApiTests' test *> (Join-Path $EvidenceRoot 'java-lifecycle-tests.log')
   $result=$LASTEXITCODE;Get-Content -LiteralPath (Join-Path $EvidenceRoot 'java-lifecycle-tests.log') -Tail 28
   if($result -ne 0){throw 'Lifecycle verification failed; see evidence log.'}
   [xml]$test=Get-Content target/surefire-reports/TEST-com.rowad.operations.LifecycleMaintenance167Tests.xml
   if([int]$test.testsuite.skipped -ne 0 -or [int]$test.testsuite.tests -lt 5){throw 'Required actual lifecycle tests skipped.'}
   $cp=($test.testsuite.properties.property | Where-Object name -eq 'java.class.path').value
   & java -cp $cp com.rowad.shared.api.OpenApiCatalog ../docs/openapi.yaml
   if($LASTEXITCODE -ne 0){throw 'OpenAPI regeneration failed.'}
   Copy-Item -LiteralPath (Join-Path $snapshot 'docs/openapi.yaml') -Destination (Join-Path $repo 'docs/openapi.yaml')
   @{state='PASS';containerId=$container;port=$port;nonce=$token;database=$database;tests=[int]$test.testsuite.tests;
     fullMigrationChain=$true;springOrRowadServerStarted=$false;productionTouched=$false;isolatedBuild=$snapshot} | ConvertTo-Json |
     Set-Content -LiteralPath (Join-Path $EvidenceRoot 'lifecycle-evidence.json') -Encoding utf8
 } finally {Pop-Location}
} finally {
 foreach($name in @('ROWAD167_JDBC_URL','ROWAD167_NONCE','ROWAD167_ROOT')) {Remove-Item -LiteralPath "Env:$name" -ErrorAction SilentlyContinue}
 if($container){Owned;& docker rm -f -v $container | Out-Null;if($LASTEXITCODE -ne 0){throw 'Owned container cleanup failed.'}}
}
