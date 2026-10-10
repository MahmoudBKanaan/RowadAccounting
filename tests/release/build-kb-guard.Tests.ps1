[CmdletBinding()]
param(
    [string] $SupersededKbPath,
    [string] $ResultPath
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$buildPath = Join-Path $repo 'deployment/scripts/build.ps1'
$kbPath = Join-Path $repo 'docs/KNOWLEDGE_BASE.md'
$pwsh = Join-Path $PSHOME 'pwsh.exe'
$tokens = $null
$parseErrors = $null
$null = [Management.Automation.Language.Parser]::ParseFile($buildPath, [ref]$tokens, [ref]$parseErrors)
if ($parseErrors.Count -ne 0) { throw 'Production build script does not parse.' }
$originalBuildHash = (Get-FileHash -LiteralPath $buildPath -Algorithm SHA256).Hash
$originalKbHash = (Get-FileHash -LiteralPath $kbPath -Algorithm SHA256).Hash
$scratch = Join-Path ([IO.Path]::GetTempPath()) ('rowad-kb-guard-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $scratch | Out-Null
Set-Content -LiteralPath (Join-Path $scratch 'TEST-ONLY.txt') -Value 'ROWAD_KB_GUARD_DISPOSABLE_FIXTURES_ONLY'
$results = [Collections.Generic.List[object]]::new()

function Invoke-GuardCase([string] $caseName, [string] $kbInput, [bool] $tamper, [bool] $accept) {
    $caseRoot = Join-Path $scratch $caseName
    New-Item -ItemType Directory -Path (Join-Path $caseRoot 'deployment/scripts'),
        (Join-Path $caseRoot 'backend'), (Join-Path $caseRoot 'frontend'),
        (Join-Path $caseRoot 'docs'), (Join-Path $caseRoot 'tests/e2e'),
        (Join-Path $caseRoot 'release/out') | Out-Null
    $caseBuild = Join-Path $caseRoot 'deployment/scripts/build.ps1'
    Copy-Item -LiteralPath $buildPath -Destination $caseBuild
    if ((Get-FileHash -LiteralPath $caseBuild -Algorithm SHA256).Hash -ne $originalBuildHash) {
        throw 'Fixture build script differs from the actual reviewed build script.'
    }
    if ($kbInput) {
        $caseKb = Join-Path $caseRoot 'docs/KNOWLEDGE_BASE.md'
        Copy-Item -LiteralPath $kbInput -Destination $caseKb
        if ($tamper) {
            $bytes = [IO.File]::ReadAllBytes($caseKb)
            $bytes[0] = $bytes[0] -bxor 1
            [IO.File]::WriteAllBytes($caseKb, $bytes)
        }
    }
    # These files satisfy the existing prerequisite checks. No toolchain or
    # database test is executed: the fixture runner is an explicit stop sentinel.
    Set-Content -LiteralPath (Join-Path $caseRoot 'backend/mvnw.cmd') -Value '@exit /b 99'
    Copy-Item -LiteralPath (Join-Path $repo 'frontend/package-lock.json') `
        -Destination (Join-Path $caseRoot 'frontend/package-lock.json')
    Copy-Item -LiteralPath (Join-Path $repo 'tests/e2e/package-lock.json') `
        -Destination (Join-Path $caseRoot 'tests/e2e/package-lock.json')
    $testSentinel = @'
param([switch] $FreshDatabase, [switch] $InjectFrontendFailure)
$sentinel = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../TEST_RUNNER_REACHED.txt'))
[IO.File]::WriteAllText($sentinel, 'Approved KB guard passed; stop before real tests.')
exit 73
'@
    Set-Content -LiteralPath (Join-Path $caseRoot 'deployment/scripts/test.ps1') -Value $testSentinel
    $existingOutput = Join-Path $caseRoot 'release/out/EXISTING_OUTPUT.txt'
    Set-Content -LiteralPath $existingOutput -Value 'Prior output must survive any guard/test rejection.'
    $priorOutputHash = (Get-FileHash -LiteralPath $existingOutput -Algorithm SHA256).Hash
    $logPath = Join-Path $caseRoot 'build-invocation.log'
    & $pwsh -NoProfile -File $caseBuild *> $logPath
    $exitCode = $LASTEXITCODE
    $log = Get-Content -LiteralPath $logPath -Raw
    $reachedRunner = Test-Path -LiteralPath (Join-Path $caseRoot 'TEST_RUNNER_REACHED.txt')
    $checksumRejected = $log.Contains('Frozen KB checksum differs from the approved baseline.')
    if ($exitCode -ne 1) { throw "Unexpected build exit for $caseName`: $exitCode" }
    if ($accept) {
        if (-not $reachedRunner -or $checksumRejected -or
            -not $log.Contains('offline backend/frontend/browser test runner failed with exit code 73')) {
            throw 'Matching adopted KB did not pass the actual guard and reach the controlled stop.'
        }
    } elseif ($reachedRunner) {
        throw "Rejected KB reached the test runner: $caseName"
    } elseif ($kbInput -and -not $checksumRejected) {
        throw "KB rejection was not caused by the checksum guard: $caseName"
    } elseif (-not $kbInput -and -not $log.Contains('KNOWLEDGE_BASE.md')) {
        throw 'Missing KB was not rejected at the KB read.'
    }
    if ((Get-FileHash -LiteralPath $existingOutput -Algorithm SHA256).Hash -ne $priorOutputHash -or
        (Test-Path -LiteralPath (Join-Path $caseRoot 'release/out/manifest.json')) -or
        @(Get-ChildItem -LiteralPath (Join-Path $caseRoot 'release') -Directory |
            Where-Object Name -like '.build-staging-*').Count -ne 0) {
        throw 'A rejected or intentionally stopped fixture published/replaced build artifacts.'
    }
    $summaryFiles = @(Get-ChildItem -LiteralPath (Join-Path $caseRoot 'tests/evidence') -Filter summary.txt -Recurse -File)
    if ($summaryFiles.Count -ne 1 -or
        (Get-Content -LiteralPath $summaryFiles[0].FullName -Raw) -notmatch '^Status: FAILED') {
        throw 'Fixture build did not report its expected failure honestly.'
    }
    $results.Add([ordered]@{ case = $caseName; result = 'PASS'; buildExit = $exitCode;
        guardAccepted = $accept; testRunnerReached = $reachedRunner;
        checksumRejected = $checksumRejected; outputPreserved = $true; log = $logPath })
    Write-Output "PASS $caseName"
}

Invoke-GuardCase 'adopted-kb-accepted-controlled-stop' $kbPath $false $true
Invoke-GuardCase 'one-byte-tampered-kb-rejected' $kbPath $true $false
Invoke-GuardCase 'missing-kb-rejected' '' $false $false
if ($SupersededKbPath) {
    $resolvedSuperseded = (Resolve-Path -LiteralPath $SupersededKbPath).Path
    Invoke-GuardCase 'superseded-archive-kb-rejected' $resolvedSuperseded $false $false
}
if ((Get-FileHash -LiteralPath $buildPath -Algorithm SHA256).Hash -ne $originalBuildHash -or
    (Get-FileHash -LiteralPath $kbPath -Algorithm SHA256).Hash -ne $originalKbHash) {
    throw 'The real build script or adopted KB changed during guard testing.'
}
$result = [ordered]@{ result = 'PASS'; scope = 'Actual build KB guard only; matching case stops intentionally before real tests.';
    buildScriptSha256 = $originalBuildHash.ToLowerInvariant(); kbSha256 = $originalKbHash.ToLowerInvariant();
    disposableRoot = $scratch; cases = @($results.ToArray()); fullBuildExecuted = $false }
if ($ResultPath) {
    $result | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $ResultPath -Encoding utf8
}
Write-Output "PASS actual build guard: $($results.Count) cases; fixture evidence retained at $scratch"
