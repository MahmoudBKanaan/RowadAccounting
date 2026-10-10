function Get-CompleteReleaseTestNames {
    @('source-checks','fresh-working-tree-build','full-browser-suite','backend-full-suite',
      'protected-manager-safeguards','manager-active-task-concurrency','task-file-retention',
      'protected-delegated-capabilities','manual-price-review','operations-restore',
      'production-account-administration','business-provenance-recovery','complaint-only-recovery','operational-identity','qualification-migrations','manual-restore-assets',
      'release-gate-audit','package-release','restore-runtime-guards','update-preflight','setup','data-classification','business-setup-planning','production-volume-guards','installation-identity','host-persistence','storage-layout','storage-safety',
      'build-kb-guard','dependency-inputs','backup-command-contract','backup-preflight',
      'backup-repository','backup-paths','backup-schedule','backup-status-restic','backup-database-health','backup-snapshot-integrity','recovery-references',
      'recovery-manifest','restore-stage','restore-drill-scopes','restore-financial-invariants',
      'restored-business-state','retention-policy','retention-safety','operations-host-dispatch','native-operation-guards',
      'ci-postgres-prerequisite','release-test-evidence','fresh-migration-chain','database-upgrade-copies','migration-startup-resilience','database-role-separation','production-startup-policy','commercial-locks','application-defects','security-reliability-backend','recovery-reliability','recovery-access-gate','number-allocation-recovery','production-scale-integrity','permission-matrix','credential-session-lifecycle','proxy-security','stale-session-authorization','technician-confidentiality','trusted-proxy','maintenance-boundary','security-boundaries','catalog-commercial-config','pricing-paths','configured-inputs','order-customer-scope','order-conflicts','commercial-snapshots','locked-price-review','agency-jobs','payment-commands','cent-allocation','payment-atomicity','cashier-retries','full-refunds','financial-reconciliation','financial-action-boundaries','print-selection','document-actions','document-views','document-layout','offline-documents','renderer-resilience','document-access','task-order-admission','task-line-concurrency','task-tombstone','task-resources','task-lifecycle','task-command-races','task-edit-claim-races','technician-workshop','file-policy','upload-safety','upload-streaming','upload-format-memory','upload-lifecycle','upload-crash','file-cleanup-references','file-storage-download','storage-malware-controls','complaint-submission','complaint-retry','complaint-access','complaint-anonymity','complaint-decisions','complaint-file-access','complaint-state-recovery','complaint-log-privacy','report-dashboard','report-delegation','report-export','report-output','payment-freshness','event-sessions','sse-transport','event-authorization','audio-notifications','network-recovery','arabic-accessibility','asset-release','production-topology','certificate-lifecycle','production-firewall','production-isolation','production-nginx','test-coverage')
}

function Get-ReleaseEvidenceHash([string]$Path) {
    (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Resolve-ReleaseEvidenceFile([string]$Root,[string]$Relative) {
    if ([string]::IsNullOrWhiteSpace($Relative) -or [IO.Path]::IsPathRooted($Relative) -or
        $Relative -match '(^|[\\/])\.\.([\\/]|$)' -or $Relative.Contains(':')) { throw 'Unsafe evidence path.' }
    $rootPath=[IO.Path]::GetFullPath($Root).TrimEnd([IO.Path]::DirectorySeparatorChar)
    $path=[IO.Path]::GetFullPath((Join-Path $rootPath $Relative))
    if (-not $path.StartsWith($rootPath+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) { throw 'Evidence path escapes its archive.' }
    $walk=$path
    while($walk -and ($walk -eq $rootPath -or $walk.StartsWith($rootPath+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase))) {
        if ((Get-Item -LiteralPath $walk -Force -ErrorAction Stop).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Linked evidence refused.' }
        $walk=[IO.Path]::GetDirectoryName($walk)
    }
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw 'Evidence file missing.' }
    $path
}

function Assert-CompleteReleaseTestEvidence([string]$Root,[hashtable]$Candidate) {
    Set-StrictMode -Version Latest
    $path=Resolve-ReleaseEvidenceFile $Root 'qualification.json'
    $record=Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    if ($record.schemaVersion -ne 1 -or $record.result -ne 'PASS' -or $record.source.workingTreeClean -ne $true -or
        $record.source.unchanged -ne $true -or $record.source.commit -notmatch '^[a-f0-9]{40}$' -or
        $record.source.tree -notmatch '^[a-f0-9]{40}$' -or $record.source.ref -notmatch '^refs/(heads|tags)/[^\s]+$' -or
        $record.source.refCommit -ne $record.source.commit -or $record.source.manifestSha256 -notmatch '^[a-f0-9]{64}$') {
        throw 'Complete tests require a clean, unchanged, passing branch/tag qualification.'
    }
    foreach ($name in @('os','powershell','java','node','npm','postgres','maven','docker','restic','edge','chromium')) {
        if ([string]::IsNullOrWhiteSpace([string]$record.environment[$name])) { throw "Missing executed environment version: $name" }
    }
    if ($record.environment.java -notmatch '21\.0\.12\.1' -or $record.environment.node -ne 'v24.19.0' -or
        $record.environment.npm -ne '11.17.0' -or $record.environment.postgres -notmatch '17\.11' -or
        $record.environment.maven -notmatch '3\.9\.16' -or [version]$record.environment.powershell -lt [version]'7.0') {
        throw 'Test environment differs from the declared release toolchain.'
    }
    $inventory=@{}
    foreach($file in $record.files) {
        if($inventory.ContainsKey([string]$file.path)) { throw 'Duplicate evidence file.' }
        $local=Resolve-ReleaseEvidenceFile $Root ([string]$file.path)
        if($file.sha256 -notmatch '^[a-f0-9]{64}$' -or (Get-ReleaseEvidenceHash $local) -ne $file.sha256 -or
            (Get-Item -LiteralPath $local).Length -ne [long]$file.bytes) { throw "Corrupted evidence: $($file.path)" }
        $inventory[[string]$file.path]=$file
    }
    $actual=@(Get-ChildItem -LiteralPath $Root -File -Recurse|Where-Object{$_.FullName -ne $path})
    if($actual.Count -ne $inventory.Count){throw 'Unmanifested or missing evidence files.'}
    if (-not $inventory.ContainsKey('source-inputs.json') -or
        $inventory['source-inputs.json'].sha256 -ne $record.source.manifestSha256) { throw 'Source inventory is not sealed.' }
    if (-not $inventory.ContainsKey('results/test-coverage.json')) { throw 'Complete executed test coverage is not archived.' }
    $coverage=Get-Content -LiteralPath (Resolve-ReleaseEvidenceFile $Root 'results/test-coverage.json') -Raw|ConvertFrom-Json -AsHashtable
    if($coverage.result -ne 'PASS' -or $coverage.backendClasses -lt 1 -or $coverage.browserCases -lt 1 -or
        $coverage.missingBackendClasses.Count -ne 0 -or $coverage.uncovered.Count -ne 0 -or $coverage.failed.Count -ne 0){throw 'Failed or uncovered mandatory backend/browser tests.'}
    if (-not $inventory.ContainsKey('results/arabic-accessibility.json')) { throw 'Arabic/RTL acceptance evidence is not archived.' }
    $ui=Get-Content -LiteralPath (Resolve-ReleaseEvidenceFile $Root 'results/arabic-accessibility.json') -Raw|ConvertFrom-Json -AsHashtable
    if($ui.result -ne 'PASS' -or $ui.mandatoryChecksComplete -ne $true -or $ui.staffDevicesVerified -ne $true -or
        $ui.openFindings.Count -ne 0 -or $ui.notRunMandatory.Count -ne 0 -or
        $ui.sourceManifestSha256 -ne $record.source.manifestSha256){throw 'Arabic/RTL findings, incomplete checks or unverified staff devices prevent acceptance.'}
    if (-not $inventory.ContainsKey('results/asset-release.json')) { throw 'Asset/release acceptance evidence is not archived.' }
    $assets=Get-Content -LiteralPath (Resolve-ReleaseEvidenceFile $Root 'results/asset-release.json') -Raw|ConvertFrom-Json -AsHashtable
    if($assets.result -ne 'PASS' -or $assets.acceptanceComplete -ne $true -or
        $assets.privateUiCleared -ne $true -or $assets.oldTabRecovered -ne $true -or $assets.apiMismatchRecovered -ne $true -or
        -not $assets.ContainsKey('openFindings') -or -not $assets.ContainsKey('notRunMandatory') -or
        $assets.openFindings.Count -ne 0 -or $assets.notRunMandatory.Count -ne 0 -or
        $assets.sourceManifestSha256 -ne $record.source.manifestSha256){throw 'Asset/release findings, logout exposure or incomplete upgrade qualification prevent acceptance.'}
    $expected=@(Get-CompleteReleaseTestNames)
    if (@($record.steps).Count -ne $expected.Count) { throw 'Incomplete mandatory test gate.' }
    foreach($name in $expected) {
        $steps=@($record.steps | Where-Object name -eq $name)
        if ($steps.Count -ne 1) { throw "Missing or duplicate gate command: $name" }
        $step=$steps[0]
        if ($step.result -ne 'PASS' -or $null -eq $step.exitCode -or $step.exitCode -ne 0 -or
            @($step.command).Count -lt 2 -or -not $step.workingDirectory -or -not $step.startedAtUtc -or
            -not $step.completedAtUtc -or -not $inventory.ContainsKey([string]$step.log)) {
            throw "Failed, skipped or unrecorded gate command: $name"
        }
        if([DateTimeOffset]::Parse($step.completedAtUtc) -lt [DateTimeOffset]::Parse($step.startedAtUtc)){throw 'Gate command completion precedes its start.'}
    }
    if ($Candidate) {
        if(@($record.images).Count -ne 4 -or @($Candidate.images).Count -ne 4){throw 'Exactly four release service image records are required.'}
        if ($Candidate.source.commit -ne $record.source.commit -or $Candidate.source.workingTreeClean -ne $true -or
            $Candidate.source.releaseRef -ne $record.source.ref -or $Candidate.source.knowledgeBaseSha256 -ne $record.source.knowledgeBaseSha256) {
            throw 'Test gate belongs to another release source/ref/KB.'
        }
        foreach($name in @('app','web','db','maintenance')) {
            $actual=@($record.images | Where-Object service -eq $name)
            $wanted=@($Candidate.images | Where-Object service -eq $name)
            if($actual.Count -ne 1 -or $wanted.Count -ne 1 -or $actual[0].imageId -notmatch '^sha256:[a-f0-9]{64}$' -or
                $actual[0].archiveSha256 -notmatch '^[a-f0-9]{64}$' -or
                $actual[0].imageId -ne $wanted[0].imageId -or $actual[0].archiveSha256 -ne $wanted[0].archiveSha256 -or
                $actual[0].pinnedReference -ne $wanted[0].pinnedReference) { throw "Test evidence belongs to another $name image/export." }
        }
    }
    $record
}
