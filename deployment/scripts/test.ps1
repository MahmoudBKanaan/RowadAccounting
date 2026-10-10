[CmdletBinding()]
param(
    [switch] $InjectFrontendFailure,
    [switch] $FreshDatabase,
    [switch] $BrowserOnly,
    [switch] $BackendOnly,
    [string] $BrowserSpec,
    [string] $BrowserGrep,
    [string] $BackendJar,
    [string] $RendererJar,
    [string] $BrowserTestDirectory,
    [switch] $ConnectedDependencies
)

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$cacheRoot = 'C:\RowadBuildCache\disposable'
$cluster = 'C:\RowadBuildCache\disposable\02-05-postgres'
$databaseUrl = 'jdbc:postgresql://127.0.0.1:55435/rowad_test_0205'
$markerText = 'ROWAD_DISPOSABLE_TEST_CLUSTER_0205'
$pgBin = if ($env:ROWAD_CI_PG_BIN) { $env:ROWAD_CI_PG_BIN }
    else { 'C:\RowadBuildTools\postgresql-17.11\pgsql\bin' }
$jdk = if ($env:ROWAD_CI_JDK) { $env:ROWAD_CI_JDK }
    else { 'C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1' }
$node = if ($env:ROWAD_CI_NODE) { $env:ROWAD_CI_NODE }
    else { 'C:\RowadBuildTools\node-v24.19.0\node-v24.19.0-win-x64' }
$npm = if ($env:ROWAD_CI_NPM) { $env:ROWAD_CI_NPM }
    else { Join-Path $node 'npm.cmd' }
$mavenRepo = if ($env:ROWAD_CI_MAVEN_REPO) { $env:ROWAD_CI_MAVEN_REPO }
    else { 'C:\RowadBuildCache\packages\maven-repository' }
$npmCache = if ($env:ROWAD_CI_NPM_CACHE) { $env:ROWAD_CI_NPM_CACHE }
    else { 'C:\RowadBuildCache\packages\npm-cache' }
$mavenMode = @(if (-not $ConnectedDependencies) { '-o' })
$npmMode = @(if (-not $ConnectedDependencies) { '--offline' })
$runId = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
$evidence = Join-Path $repo "tests/evidence/$runId"
$startedPostgres = $false
$backendProcess = $null
$testCertificate = $null
$reportTemp = $null
$failed = $false
$failureReason = ''
$hasTestMutex = $false
$testMutex = [Threading.Mutex]::new($false, 'Global\RowadDisposableTestCluster0205')

function Assert-DisposableCluster {
    $allowed = [IO.Path]::GetFullPath($cacheRoot).TrimEnd('\') + '\'
    $target = [IO.Path]::GetFullPath($cluster)
    if (-not $target.StartsWith($allowed, [StringComparison]::OrdinalIgnoreCase) -or
        $target -match '(?i)onedrive|rowaddata|rowad_pgdata' -or
        $databaseUrl -ne 'jdbc:postgresql://127.0.0.1:55435/rowad_test_0205') {
        throw 'Refusing a non-disposable database, volume or directory.'
    }
    foreach ($part in @('C:\RowadBuildCache', $cacheRoot, $target)) {
        if ((Test-Path -LiteralPath $part) -and
            ((Get-Item -LiteralPath $part).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Refusing a symlink/reparse-point in the disposable test path.'
        }
    }
    if (Test-Path -LiteralPath $target) {
        $marker = Join-Path $target 'ROWAD_TEST_ONLY.marker'
        if (-not (Test-Path -LiteralPath $marker) -or
            (Get-Content -LiteralPath $marker -Raw).Trim() -ne $markerText) {
            throw 'Existing test directory has no matching disposable marker.'
        }
    }
}

function Assert-LastExit([string] $step) {
    if ($LASTEXITCODE -ne 0) {
        throw "$step failed with exit code $LASTEXITCODE"
    }
}

function Invoke-Psql([string] $database, [string] $sql) {
    $result = & (Join-Path $pgBin 'psql.exe') -X -v ON_ERROR_STOP=1 -h 127.0.0.1 -p 55435 -U postgres -d $database -tA -c $sql
    Assert-LastExit "psql: $sql"
    return ($result | Out-String).Trim()
}

New-Item -ItemType Directory -Path $evidence -Force | Out-Null
try {
    # Other checkouts share this explicitly disposable cluster. Serialize full
    # runs rather than failing immediately or disturbing another test process.
    try { $hasTestMutex = $testMutex.WaitOne([TimeSpan]::FromMinutes(15)) }
    catch [Threading.AbandonedMutexException] { $hasTestMutex = $true }
    if (-not $hasTestMutex) {
        throw 'Another Rowad test runner is using the shared disposable PostgreSQL cluster.'
    }
    if ($BrowserOnly -and $FreshDatabase) { throw 'BrowserOnly cannot recreate the test database.' }
    if ($BrowserOnly -and $BackendOnly) { throw 'BrowserOnly and BackendOnly are mutually exclusive.' }
    if ($BackendOnly -and ($BrowserSpec -or $BrowserGrep -or $BackendJar -or $RendererJar -or $BrowserTestDirectory)) {
        throw 'BackendOnly does not accept browser or prebuilt-jar arguments.'
    }
    Assert-DisposableCluster
    foreach ($tool in @((Join-Path $pgBin 'initdb.exe'), (Join-Path $pgBin 'pg_ctl.exe'),
                      (Join-Path $pgBin 'psql.exe'), (Join-Path $jdk 'bin/java.exe'),
                      $npm, (Join-Path $repo 'backend/mvnw.cmd'))) {
        if (-not (Test-Path -LiteralPath $tool)) { throw "Missing pinned local tool: $tool" }
    }
    $env:JAVA_HOME = $jdk
    $env:Path = "$(Join-Path $jdk 'bin');$node;$pgBin;" + $env:Path

    if (-not (Test-Path -LiteralPath $cluster)) {
        & (Join-Path $pgBin 'initdb.exe') -D $cluster -U postgres -A trust -E UTF8 --no-instructions 2>&1 |
            Tee-Object -FilePath (Join-Path $evidence 'postgres-init.log')
        Assert-LastExit 'initdb'
        Set-Content -LiteralPath (Join-Path $cluster 'ROWAD_TEST_ONLY.marker') -Value $markerText
    }
    Assert-DisposableCluster
    & (Join-Path $pgBin 'pg_ctl.exe') status -D $cluster *> $null
    if ($LASTEXITCODE -ne 0) {
        # PostgreSQL must not inherit the runner's redirected output pipes:
        # inherited handles keep the parent build waiting after pg_ctl exits.
        $pgStart = Start-Process -FilePath (Join-Path $pgBin 'pg_ctl.exe') -WindowStyle Hidden `
            -ArgumentList @('-D', ('"' + $cluster + '"'), '-o', '"-h 127.0.0.1 -p 55435"',
                '-l', ('"' + (Join-Path $evidence 'postgres.log') + '"'), '-w', 'start') `
            -RedirectStandardOutput (Join-Path $evidence 'postgres-start.log') `
            -RedirectStandardError (Join-Path $evidence 'postgres-start-error.log') -PassThru
        if (-not $pgStart.WaitForExit(60000)) { throw 'Disposable PostgreSQL startup timed out.' }
        if ($pgStart.ExitCode -ne 0) { throw 'Disposable PostgreSQL failed to start; inspect the test evidence.' }
        $pgStart.Dispose()
        $startedPostgres = $true
    }
    $actualDirectory = Invoke-Psql 'postgres' 'SHOW data_directory'
    if (-not [IO.Path]::GetFullPath($actualDirectory).Equals(
            [IO.Path]::GetFullPath($cluster), [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Port 55435 is not the marked disposable PostgreSQL cluster.'
    }

    if ((Invoke-Psql 'postgres' "SELECT 1 FROM pg_roles WHERE rolname='rowad_migrator'") -ne '1') {
        [void] (Invoke-Psql 'postgres' 'CREATE ROLE rowad_migrator LOGIN')
    }
    if ((Invoke-Psql 'postgres' "SELECT 1 FROM pg_roles WHERE rolname='rowad_runtime'") -ne '1') {
        [void] (Invoke-Psql 'postgres' 'CREATE ROLE rowad_runtime LOGIN')
    }
    # Only this marked disposable cluster permits the migrator to prove which
    # physical server it reached before Spring/Flyway starts.
    [void] (Invoke-Psql 'postgres' 'GRANT pg_read_all_settings TO rowad_migrator')
    if ((Invoke-Psql 'postgres' "SELECT 1 FROM pg_database WHERE datname='rowad_test_0205'") -ne '1') {
        [void] (Invoke-Psql 'postgres' 'CREATE DATABASE rowad_test_0205 OWNER rowad_migrator')
    }
    $owner = Invoke-Psql 'postgres' "SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname='rowad_test_0205'"
    if ($owner -ne 'rowad_migrator') { throw 'Disposable test database owner is not rowad_migrator.' }
    if ($FreshDatabase) {
        # This name, owner and the physical cluster have all been checked above.
        [void] (Invoke-Psql 'postgres' 'DROP DATABASE rowad_test_0205 WITH (FORCE)')
        [void] (Invoke-Psql 'postgres' 'CREATE DATABASE rowad_test_0205 OWNER rowad_migrator')
    }
    [void] (Invoke-Psql 'postgres' 'GRANT CONNECT ON DATABASE rowad_test_0205 TO rowad_runtime')
    [void] (Invoke-Psql 'rowad_test_0205' 'GRANT USAGE ON SCHEMA public TO rowad_runtime')

    $env:ROWAD_DB_URL = $databaseUrl
    $env:ROWAD_DB_MIGRATION_USER = 'rowad_migrator'
    $env:ROWAD_DB_MIGRATION_PASSWORD = 'disposable-trust-only'
    $env:ROWAD_DB_RUNTIME_USER = 'rowad_runtime'
    $env:ROWAD_DB_RUNTIME_PASSWORD = 'disposable-trust-only'
    $env:ROWAD_TEST_CLUSTER_DIR = $cluster
    $env:ROWAD_TEST_EVIDENCE_DIR = $evidence

    $expectedMigrations = @(Get-ChildItem -LiteralPath (Join-Path $repo 'backend/src/main/resources/db/migration') -Filter 'V*.sql').Count
    if ($BrowserOnly -and (Invoke-Psql 'rowad_test_0205' "SELECT count(*) FROM flyway_schema_history WHERE success = true") -ne [string]$expectedMigrations) {
        throw 'BrowserOnly requires the migrated disposable database from a full test run.'
    }
    if (-not $BrowserOnly) {
    Push-Location (Join-Path $repo 'backend')
    try {
        # The real PDF tests need an executable helper before clean test removes
        # target/. Build the current helper and retain a test-only copy outside it.
        & .\mvnw.cmd @mavenMode -B -ntp "-Dmaven.repo.local=$mavenRepo" -DskipTests clean package 2>&1 |
            Tee-Object -FilePath (Join-Path $evidence 'renderer-build.log')
        Assert-LastExit 'build current PDF test helper'
        $testRenderer = Join-Path $evidence 'renderer-for-tests.jar'
        Copy-Item -LiteralPath 'target/rowad-backend-0.0.1-SNAPSHOT-renderer.jar' -Destination $testRenderer
        $env:ROWAD_RENDERER_JAR = $testRenderer
        & .\mvnw.cmd @mavenMode -B -ntp "-Dmaven.repo.local=$mavenRepo" "-Drowad.renderer.jar=$testRenderer" clean test 2>&1 |
            Tee-Object -FilePath (Join-Path $evidence 'backend.log')
        $backendExitCode = $LASTEXITCODE
        $backendReports = Get-ChildItem -Path 'target/surefire-reports/TEST-*.xml' -ErrorAction SilentlyContinue
        if ($backendReports) {
            $backendReports | Copy-Item -Destination $evidence
        }
        if ($backendExitCode -ne 0) {
            throw "backend unit/integration tests failed with exit code $backendExitCode"
        }
        foreach ($backendReport in $backendReports) {
            if ([int]([xml](Get-Content -LiteralPath $backendReport.FullName -Raw)).testsuite.skipped -ne 0) {
                throw 'A backend test was skipped; the production build requires all backend checks to execute.'
            }
        }
        $reports = Get-ChildItem -LiteralPath $evidence -Filter 'TEST-*.xml'
        $integration = $reports | Where-Object Name -like '*RowadApplicationTests.xml'
        $identity = $reports | Where-Object Name -like '*IdentityMigrationTests.xml'
        $catalogOrders = $reports | Where-Object Name -like '*CatalogOrderMigrationTests.xml'
        $finance = $reports | Where-Object Name -like '*FinancialMigrationTests.xml'
        $tasks = $reports | Where-Object Name -like '*TaskAttachmentMigrationTests.xml'
        $operations = $reports | Where-Object Name -like '*OperationalStateMigrationTests.xml'
        $numbers = $reports | Where-Object Name -like '*BusinessNumberSequenceTests.xml'
        $integrity = $reports | Where-Object Name -like '*DatabaseIntegrityTests.xml'
        $taskIntegrity = $reports | Where-Object Name -like '*TaskIntegrityTests.xml'
        $completeSchema = $reports | Where-Object Name -like '*CompleteSchemaTests.xml'
        $apiContract = $reports | Where-Object Name -like '*ApiContractTests.xml'
        $apiSecurity = $reports | Where-Object Name -like '*ApiSecurityIntegrationTests.xml'
        $authorizationBoundaries = $reports | Where-Object Name -eq 'TEST-com.rowad.identity.AuthorizationITTests.xml'
        $authHttp = $reports | Where-Object Name -like '*AuthHttpIntegrationTests.xml'
        $adminConcurrency = $reports | Where-Object Name -like '*AdminConcurrencyTests.xml'
        $reportMatrix = $reports | Where-Object Name -like '*ReportQueriesIT.xml'
        if ($integration.Count -ne 1 -or [int]([xml](Get-Content $integration.FullName)).testsuite.skipped -ne 0) {
            throw 'Real PostgreSQL integration test did not execute.'
        }
        if ($identity.Count -ne 1 -or [int]([xml](Get-Content $identity.FullName)).testsuite.skipped -ne 0) {
            throw 'Identity migration PostgreSQL tests did not execute.'
        }
        if ($catalogOrders.Count -ne 1 -or [int]([xml](Get-Content $catalogOrders.FullName)).testsuite.skipped -ne 0) {
            throw 'Catalog/order migration PostgreSQL tests did not execute.'
        }
        if ($finance.Count -ne 1 -or [int]([xml](Get-Content $finance.FullName)).testsuite.skipped -ne 0) {
            throw 'Financial document migration PostgreSQL tests did not execute.'
        }
        if ($tasks.Count -ne 1 -or [int]([xml](Get-Content $tasks.FullName)).testsuite.skipped -ne 0) {
            throw 'Task/attachment migration PostgreSQL tests did not execute.'
        }
        if ($operations.Count -ne 1 -or [int]([xml](Get-Content $operations.FullName)).testsuite.skipped -ne 0) {
            throw 'Operational-state migration PostgreSQL tests did not execute.'
        }
        if ($numbers.Count -ne 1 -or [int]([xml](Get-Content $numbers.FullName)).testsuite.skipped -ne 0) {
            throw 'Business-number PostgreSQL tests did not execute.'
        }
        if ($integrity.Count -ne 1 -or [int]([xml](Get-Content $integrity.FullName)).testsuite.skipped -ne 0) {
            throw 'Financial-integrity PostgreSQL tests did not execute.'
        }
        if ($taskIntegrity.Count -ne 1 -or [int]([xml](Get-Content $taskIntegrity.FullName)).testsuite.skipped -ne 0) {
            throw 'Task-integrity PostgreSQL tests did not execute.'
        }
        if ($completeSchema.Count -ne 1 -or [int]([xml](Get-Content $completeSchema.FullName)).testsuite.skipped -ne 0) {
            throw 'Complete-schema PostgreSQL tests did not execute.'
        }
        if ($apiContract.Count -ne 1 -or [int]([xml](Get-Content $apiContract.FullName)).testsuite.skipped -ne 0) {
            throw 'Arabic API contract tests did not execute.'
        }
        if ($apiSecurity.Count -ne 1 -or [int]([xml](Get-Content $apiSecurity.FullName)).testsuite.skipped -ne 0) {
            throw 'Arabic API security HTTP tests did not execute.'
        }
        if ($authorizationBoundaries.Count -ne 1 -or
            [int]([xml](Get-Content $authorizationBoundaries.FullName)).testsuite.skipped -ne 0) {
            throw 'Six-role PostgreSQL authorization boundary tests did not execute.'
        }
        if ($authHttp.Count -ne 1 -or
            [int]([xml](Get-Content $authHttp.FullName)).testsuite.skipped -ne 0) {
            throw 'HTTPS authentication, CSRF, expiry and revocation tests did not execute.'
        }
        if ($adminConcurrency.Count -ne 1 -or
            [int]([xml](Get-Content $adminConcurrency.FullName)).testsuite.skipped -ne 0) {
            throw 'Last-manager and task-continuity PostgreSQL concurrency tests did not execute.'
        }
        if ($reportMatrix.Count -ne 1 -or
            [int]([xml](Get-Content $reportMatrix.FullName)).testsuite.skipped -ne 0) {
            throw 'Eight-family PostgreSQL report matrix did not execute.'
        }
    } finally { Pop-Location }

    }

    if (-not $BrowserOnly -and -not $BackendOnly) {
    Push-Location (Join-Path $repo 'frontend')
    try {
        & $npm ci @npmMode --cache $npmCache --no-audit --no-fund 2>&1 |
            Tee-Object -FilePath (Join-Path $evidence 'frontend-install.log')
        Assert-LastExit 'frontend offline npm ci'
        if ($InjectFrontendFailure) { $env:ROWAD_TEST_INJECT_FAILURE = '1' }
        else { Remove-Item Env:ROWAD_TEST_INJECT_FAILURE -ErrorAction SilentlyContinue }
        & $npm test 2>&1 | Tee-Object -FilePath (Join-Path $evidence 'frontend-test.log')
        Assert-LastExit 'frontend unit tests'
        Remove-Item Env:ROWAD_TEST_INJECT_FAILURE -ErrorAction SilentlyContinue
        & $npm run typecheck 2>&1 | Tee-Object -FilePath (Join-Path $evidence 'frontend-typecheck.log')
        Assert-LastExit 'frontend typecheck'
        & $npm run build 2>&1 | Tee-Object -FilePath (Join-Path $evidence 'frontend-build.log')
        Assert-LastExit 'frontend build'
        & $npm run verify:bundle 2>&1 | Tee-Object -FilePath (Join-Path $evidence 'frontend-bundle.log')
        Assert-LastExit 'frontend bundle test'
    } finally { Pop-Location }
    }

    if (-not $BackendOnly) {
    # Real browser sessions use only the marked disposable PostgreSQL cluster.
    Assert-DisposableCluster
    if ([bool]$BackendJar -ne [bool]$RendererJar) {
        throw 'Both prebuilt backend and renderer jars are required together.'
    }
    if (-not $BackendJar) {
        Push-Location (Join-Path $repo 'backend')
        try {
            # The full run packages the classes from clean test. BrowserOnly
            # deliberately rebuilds when no paired prebuilt JARs were supplied.
            [string[]] $packageGoals = if ($BrowserOnly) { @('clean','package') } else { @('package') }
            & .\mvnw.cmd @mavenMode -B -ntp "-Dmaven.repo.local=$mavenRepo" -DskipTests @packageGoals 2>&1 |
                Tee-Object -FilePath (Join-Path $evidence 'backend-package.log')
            Assert-LastExit 'backend offline package'
        } finally { Pop-Location }
    }
    & (Join-Path $pgBin 'psql.exe') -X -v ON_ERROR_STOP=1 -h 127.0.0.1 -p 55435 `
        -U rowad_migrator -d rowad_test_0205 -f (Join-Path $repo 'tests/e2e/fixtures/real-auth-seed.sql') 2>&1 |
        Tee-Object -FilePath (Join-Path $evidence 'browser-fixture-seed.log')
    Assert-LastExit 'disposable browser fixture seed'
    if (Get-NetTCPConnection -LocalPort 55436 -State Listen -ErrorAction SilentlyContinue) {
        throw 'Browser test backend port 55436 is already occupied.'
    }
    $testCertificate = Join-Path $cacheRoot "rowad-e2e-$runId.p12"
    if (Test-Path -LiteralPath $testCertificate) { throw 'Disposable certificate path already exists.' }
    & (Join-Path $jdk 'bin/keytool.exe') -genkeypair -noprompt -alias rowadtest `
        -keyalg RSA -keysize 2048 -storetype PKCS12 -keystore $testCertificate `
        -storepass disposable-https-test-only -keypass disposable-https-test-only `
        -validity 1 -dname 'CN=localhost' -ext 'SAN=DNS:localhost,IP:127.0.0.1' 2>&1 |
        Tee-Object -FilePath (Join-Path $evidence 'browser-certificate.log')
    Assert-LastExit 'disposable browser certificate'
    $jar = if ($BackendJar) { [IO.Path]::GetFullPath($BackendJar) }
        else { Join-Path $repo 'backend/target/rowad-backend-0.0.1-SNAPSHOT.jar' }
    if (-not (Test-Path -LiteralPath $jar)) { throw 'Packaged backend jar is missing.' }
    $rendererJar = if ($RendererJar) { [IO.Path]::GetFullPath($RendererJar) }
        else { Join-Path $repo 'backend/target/rowad-backend-0.0.1-SNAPSHOT-renderer.jar' }
    if (-not (Test-Path -LiteralPath $rendererJar)) { throw 'Packaged local PDF renderer is missing.' }
    $reportTemp = Join-Path $cacheRoot "reports-temp-$runId"
    New-Item -ItemType Directory -Path $reportTemp -ErrorAction Stop | Out-Null
    $env:ROWAD_RENDERER_JAR = $rendererJar
    $env:ROWAD_REPORT_TEMP_ROOT = $reportTemp
    $backendProcess = Start-Process -FilePath (Join-Path $jdk 'bin/java.exe') `
        -ArgumentList @('-jar', ('"' + $jar + '"'), '--spring.profiles.active=test', '--server.port=55436',
            '--spring.datasource.hikari.maximum-pool-size=10',
            '--management.server.port=0', '--server.ssl.enabled=true',
            "--server.ssl.key-store=$([Uri]$testCertificate)", '--server.ssl.key-store-type=PKCS12',
            '--server.ssl.key-store-password=disposable-https-test-only', '--server.ssl.key-alias=rowadtest') `
        -WorkingDirectory (Join-Path $repo 'backend') -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $evidence 'browser-backend.log') `
        -RedirectStandardError (Join-Path $evidence 'browser-backend-error.log')
    $env:ROWAD_TEST_BACKEND_PID = [string] $backendProcess.Id
    $env:ROWAD_TEST_BACKEND_JAR = $jar
    $env:ROWAD_TEST_JAVA = Join-Path $jdk 'bin/java.exe'
    $ready = $false
    for ($attempt = 0; $attempt -lt 80; $attempt++) {
        if ($backendProcess.HasExited) { throw 'Disposable browser backend exited during startup.' }
        try {
            $probe = Invoke-WebRequest -Uri 'https://127.0.0.1:55436/api/v1/auth/csrf' `
                -SkipCertificateCheck -TimeoutSec 2
            if ($probe.StatusCode -eq 200) { $ready = $true; break }
        } catch { Start-Sleep -Milliseconds 500 }
    }
    if (-not $ready) { throw 'Disposable HTTPS backend did not become ready.' }
    $env:ROWAD_REAL_AUTH_ORIGIN = 'https://127.0.0.1:55436'
    $env:ROWAD_REAL_AUTH_PFX = $testCertificate

    $browserDirectory = if ($BrowserTestDirectory) {
        [IO.Path]::GetFullPath($BrowserTestDirectory)
    } else { Join-Path $repo 'tests/e2e' }
    if (-not (Test-Path -LiteralPath (Join-Path $browserDirectory 'package-lock.json'))) {
        throw 'Browser test directory has no locked test package.'
    }
    Push-Location $browserDirectory
    try {
        & $npm ci @npmMode --cache $npmCache --ignore-scripts --no-audit --no-fund 2>&1 |
            Tee-Object -FilePath (Join-Path $evidence 'browser-install.log')
        Assert-LastExit 'browser offline npm ci'
        if ($BrowserSpec -and $BrowserGrep) {
            & $npm test -- $BrowserSpec --grep $BrowserGrep 2>&1 |
                Tee-Object -FilePath (Join-Path $evidence 'browser-test.log')
        } elseif ($BrowserSpec) {
            & $npm test -- $BrowserSpec 2>&1 | Tee-Object -FilePath (Join-Path $evidence 'browser-test.log')
        } else {
            & $npm test 2>&1 | Tee-Object -FilePath (Join-Path $evidence 'browser-test.log')
        }
        Assert-LastExit 'browser context tests'
    } finally { Pop-Location }
    }
} catch {
    $failed = $true
    $failureReason = $_.Exception.Message
    [Console]::Error.WriteLine($failureReason)
} finally {
    Remove-Item Env:ROWAD_TEST_INJECT_FAILURE -ErrorAction SilentlyContinue
    Remove-Item Env:ROWAD_REAL_AUTH_ORIGIN -ErrorAction SilentlyContinue
    Remove-Item Env:ROWAD_REAL_AUTH_PFX -ErrorAction SilentlyContinue
    Remove-Item Env:ROWAD_RENDERER_JAR -ErrorAction SilentlyContinue
    Remove-Item Env:ROWAD_REPORT_TEMP_ROOT -ErrorAction SilentlyContinue
    Remove-Item Env:ROWAD_TEST_BACKEND_PID -ErrorAction SilentlyContinue
    Remove-Item Env:ROWAD_TEST_BACKEND_JAR -ErrorAction SilentlyContinue
    Remove-Item Env:ROWAD_TEST_JAVA -ErrorAction SilentlyContinue
    if ($backendProcess -and -not $backendProcess.HasExited) {
        Stop-Process -Id $backendProcess.Id -Force
        $backendProcess.WaitForExit(10000) | Out-Null
    }
    if ($reportTemp -and (Test-Path -LiteralPath $reportTemp)) {
        $expected = [IO.Path]::GetFullPath($cacheRoot).TrimEnd('\') + '\'
        $actual = [IO.Path]::GetFullPath($reportTemp)
        if (-not $actual.StartsWith($expected, [StringComparison]::OrdinalIgnoreCase) -or
            -not ([IO.Path]::GetFileName($actual) -match '^reports-temp-[0-9]{8}-[0-9]{6}-[0-9a-f]{8}$') -or
            ((Get-Item -LiteralPath $actual).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Unsafe disposable report-temp cleanup target.'
        }
        Remove-Item -LiteralPath $actual -Recurse -Force
    }
    if ($testCertificate -and (Test-Path -LiteralPath $testCertificate)) {
        $expected = [IO.Path]::GetFullPath($cacheRoot).TrimEnd('\') + '\'
        $actual = [IO.Path]::GetFullPath($testCertificate)
        if (-not $actual.StartsWith($expected, [StringComparison]::OrdinalIgnoreCase) -or
            -not ([IO.Path]::GetFileName($actual) -match '^rowad-e2e-[0-9]{8}-[0-9]{6}-[0-9a-f]{8}\.p12$')) {
            throw 'Unsafe disposable certificate cleanup target.'
        }
        Remove-Item -LiteralPath $actual
    }
    if ($startedPostgres) {
        & (Join-Path $pgBin 'pg_ctl.exe') -D $cluster -m fast -w stop
        if ($LASTEXITCODE -ne 0) {
            $failed = $true
            $failureReason += ' Disposable PostgreSQL failed to stop.'
        }
    }
    $status = if ($failed) { 'FAILED' } else { 'PASSED' }
    Set-Content -LiteralPath (Join-Path $evidence 'summary.txt') -Value @(
        "Status: $status",
        "Evidence directory: $evidence",
        "Database: $databaseUrl",
        "Cluster: $cluster",
        "Reason: $failureReason",
        "Mode: $(if ($BrowserOnly) { 'browser-only follow-up' } elseif ($BackendOnly) { 'backend-only full unit/integration suite' } else { 'full suite' })",
        $(if ($BackendOnly) { 'Browser tests: NOT RUN in this invocation.' } elseif ($BrowserSpec) {
            "Browser test scope: $BrowserSpec"
        } else { 'Browser test scope: all browser specs.' })
    )
    if ($hasTestMutex) { $testMutex.ReleaseMutex() }
    $testMutex.Dispose()
    Write-Output "$status — reports: $evidence"
}
if ($failed) { exit 1 }
exit 0
