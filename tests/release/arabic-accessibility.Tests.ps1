[CmdletBinding()]
param([switch]$ControlsOnly,[switch]$ReviewOnly,[string]$ResultPath,[string]$CandidateBuildRecord,[string]$CandidateImagesRecord,
 [string]$Python=(Join-Path $env:USERPROFILE '.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe'))
$ErrorActionPreference='Stop';$PSNativeCommandUseErrorActionPreference=$false
if(-not $IsWindows -or -not [Environment]::Is64BitProcess -or $PSVersionTable.PSVersion.Major -lt 7){throw 'Windows x64 PowerShell 7 required.'}
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'));$base=[IO.Path]::GetFullPath((Join-Path $repo '../..'))
if(-not $CandidateBuildRecord){$CandidateBuildRecord=Join-Path $base 'production-records/NETWORK_RECOVERY_CANDIDATE_BUILD.json'}
$build=Get-Content -LiteralPath $CandidateBuildRecord -Raw|ConvertFrom-Json -AsHashtable
if(-not $CandidateImagesRecord){$CandidateImagesRecord=(Get-Content -LiteralPath (Join-Path $base 'production-records/NETWORK_RECOVERY_IMAGE_BUILD.json') -Raw|ConvertFrom-Json).candidateImagesRecord}
$images=Get-Content -LiteralPath $CandidateImagesRecord -Raw|ConvertFrom-Json -AsHashtable
function Sha($p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
function NoLinks($p){$walk=[IO.Path]::GetFullPath($p);while($walk){if((Test-Path -LiteralPath $walk) -and ((Get-Item -LiteralPath $walk -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Linked qualification path refused.'};$walk=[IO.Path]::GetDirectoryName($walk)}}
foreach($p in @($repo,$CandidateBuildRecord,$CandidateImagesRecord,$build.fixtureRoot,$build.sourceCopy,$Python)){NoLinks $p}
if($build.state -ne 'PASS_FRESH_WORKING_TREE_BUILDS' -or -not $build.sourceUnchanged -or -not $build.freshGeneratedOutput -or (Sha $CandidateBuildRecord) -ne $images.sourceBuildRecordSha256){throw 'Matching reviewed working-tree build/image records required.'}
$buildInputs=Join-Path $build.fixtureRoot 'source-inputs.json'
if((Sha $buildInputs) -ne $images.sourceManifestSha256){throw 'Candidate source manifest mismatch.'}
$prior=@(Get-Content -LiteralPath $buildInputs -Raw|ConvertFrom-Json -AsHashtable)
$production=@($prior|Where-Object{$_.relative -match '^backend/(src/main/|pom.xml$|Dockerfile$)' -or $_.relative -match '^frontend/(src/|public/|package(-lock)?\.json$|index.html$|vite.config.|tsconfig)' -or $_.relative -in 'deployment/nginx/production.conf','deployment/web.Dockerfile','deployment/compose.yaml'})
# Reject both changed bytes and omitted/added executable source, rather than trusting HEAD or an image tag.
$actual=@(Get-ChildItem -LiteralPath (Join-Path $repo 'backend/src/main'),(Join-Path $repo 'frontend/src'),(Join-Path $repo 'frontend/public') -File -Recurse|ForEach-Object{[IO.Path]::GetRelativePath($repo,$_.FullName).Replace('\','/')})
$expected=@($production.relative|Where-Object{$_ -match '^(backend/src/main|frontend/src|frontend/public)/'})
if(@(Compare-Object $actual $expected).Count){throw 'Candidate omits or adds executable source.'}
foreach($f in $production){$p=Join-Path $repo $f.relative;NoLinks $p;if((Sha $p) -ne $f.sha256){throw "Rebuild candidate before proxy qualification: $($f.relative)"}}
$catalog=Get-Content -LiteralPath (Join-Path $repo 'docs/dependency-inputs.json') -Raw|ConvertFrom-Json -AsHashtable
if($catalog.instruction -ne 26 -or -not $catalog.softwareInputsVerified){throw 'Verified dependency input catalog required.'}
$vault=$catalog.inputRoot;NoLinks $vault
function Verified($relative){$f=@($catalog.files|Where-Object relative -eq $relative);if($f.Count -ne 1){throw 'Uncatalogued dependency.'};$p=Join-Path $vault $relative;NoLinks $p;if((Sha $p) -ne $f[0].sha256 -or (Get-Item -LiteralPath $p).Length -ne $f[0].bytes){throw 'Dependency checksum mismatch.'};$p}
$id=[guid]::NewGuid().ToString('N');$root=Join-Path 'C:\RowadBuildCache\disposable\arabic-accessibility' $id;NoLinks $root
if(Test-Path -LiteralPath $root){throw 'Fresh fixture already exists.'}
New-Item -ItemType Directory -Path $root|Out-Null;Set-Content -LiteralPath (Join-Path $root 'ROWAD_ARABIC_ACCESSIBILITY.marker') -Value $id
$secret=New-Item -ItemType Directory -Path (Join-Path $root 'private-secrets')
$acl=[Security.AccessControl.DirectorySecurity]::new();$acl.SetAccessRuleProtection($true,$false);$owner=[Security.Principal.WindowsIdentity]::GetCurrent().User
$acl.SetOwner($owner);$acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($owner,'FullControl','ContainerInherit,ObjectInherit','None','Allow'));Set-Acl -LiteralPath $secret.FullName -AclObject $acl
$record=@{instruction=111;schemaVersion=1;result='RUNNING';runId=$id;fixtureRoot=$root;productionTouched=$false;launchApproved=$false;steps=@();source=@{currentProductionFilesMatchReviewedBuild=$true;productionInputCount=$production.Count;sourceCopy=$build.sourceCopy;uploadedArchiveSha256='cdb41bb3be09b41318f7539f4c80d923cecd49071af139110ae7e822e21ccc43';embeddedHead='f766f2a707ce336fdc6f4cc8cf7593511aab155a'};candidateBuildRecord=$CandidateBuildRecord;candidateBuildRecordSha256=Sha $CandidateBuildRecord;candidateImagesRecord=$CandidateImagesRecord;candidateImagesRecordSha256=Sha $CandidateImagesRecord;installedProxy='NOT RUN'}
$steps=[Collections.Generic.List[object]]::new()
function Save {$record.steps=@($steps.ToArray());$record|ConvertTo-Json -Depth 30|Set-Content -LiteralPath (Join-Path $root 'result.json') -Encoding utf8}
function Run($name,$exe,[string[]]$arguments){$s=@{name=$name;command=@($exe)+$arguments;workingDirectory=$root;startedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');exitCode=$null;result='RUNNING';log=Join-Path $root ($name+'.log')};$steps.Add($s);Save;Push-Location $root;try{& $exe @arguments *> $s.log;$s.exitCode=$LASTEXITCODE;if($null -eq $s.exitCode -or $s.exitCode -ne 0){throw "$name failed: native exit $($s.exitCode)"};$s.result='PASS'}catch{$s.result='FAIL';throw}finally{Pop-Location;$s.completedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');$s.logSha256=Sha $s.log;Save};Write-Host "PASS $name"}
$saved=@{};foreach($k in @('ROWAD_ARABIC_ACCESSIBILITY_ROOT','ROWAD_ARABIC_ACCESSIBILITY_RUN_ID','ROWAD_ARABIC_ACCESSIBILITY_CONTROLS_ONLY','PLAYWRIGHT_BROWSERS_PATH','NODE_OPTIONS','NODE_EXTRA_CA_CERTS','NODE_TLS_REJECT_UNAUTHORIZED')){$saved[$k]=[Environment]::GetEnvironmentVariable($k,'Process')}
Save
try{
 $selected=@('frontend/src/features/orders/OrderEditor.tsx','frontend/src/features/tasks/TaskEditor.tsx','frontend/src/features/complaints/ComplaintsPage.tsx','frontend/src/features/complaints/complaintRetry.ts','frontend/src/shared/api/connection.ts','frontend/tests/commands.test.mjs','tests/e2e/sound-notifications.spec.ts','frontend/src/shared/notifications/SoundActivation.tsx','frontend/scripts/generate-notification-sounds.mjs','frontend/tests/event-connection-session.test.mjs','frontend/tests/session-cleanup.test.mjs','frontend/tests/api-client.test.mjs','frontend/tests/sound-manager.test.mjs','backend/src/test/java/com/rowad/identity/EventSessionLifetimeTests.java','frontend/src/app/SessionProvider.tsx','frontend/src/app/session.ts','frontend/src/shared/api/client.ts','backend/src/main/java/com/rowad/identity/SessionPolicy.java','backend/src/main/java/com/rowad/identity/SessionPolicyFilter.java','backend/src/main/java/com/rowad/identity/SessionRevocationService.java','backend/src/main/java/com/rowad/notifications/EventSchedulingConfiguration.java','backend/src/test/java/com/rowad/notifications/EventSchedulingIsolationTests.java','tests/release/arabic-accessibility.Tests.ps1','tests/release/arabic-accessibility.mjs','tests/release/arabic-accessibility-tls.py','backend/src/main/java/com/rowad/notifications/EventStreamController.java','backend/src/main/java/com/rowad/notifications/EventReplayService.java','backend/src/main/java/com/rowad/notifications/EventRetentionWorker.java','frontend/src/shared/events/EventProvider.tsx','frontend/src/shared/notifications/SoundManager.ts','backend/src/main/java/com/rowad/payments/PaymentService.java','backend/src/main/java/com/rowad/notifications/DomainEventWriter.java','backend/src/main/java/com/rowad/notifications/EventRecipientPolicy.java','frontend/src/features/orders/PaymentTrackingPage.tsx','frontend/src/features/orders/CompletePaymentForm.tsx','frontend/src/shared/api/commands.ts','frontend/src/features/orders/PaymentActions.tsx','frontend/src/features/orders/OrderDetailPage.tsx','frontend/src/shared/events/eventQueryPolicy.ts','frontend/src/app/EventConnection.tsx','tests/release/proxy-seed-npm.cjs','tests/e2e/package.json','tests/e2e/package-lock.json','deployment/nginx/production.conf','deployment/compose.yaml','deployment/scripts/common.ps1','deployment/maintenance-entrypoint.sh','backend/src/main/java/com/rowad/shared/logging/SafeFailureLogger.java','backend/src/main/java/com/rowad/shared/api/ApiExceptionHandler.java','docs/dependency-inputs.json','docs/KNOWLEDGE_BASE.md','deployment/scripts/build.ps1')
 $selected += 'tests/release/Qualification-Migrations.ps1'
 $before=@($production)+@($selected|Where-Object{$_ -notin $production.relative}|ForEach-Object{[pscustomobject]@{relative=$_;sha256=Sha (Join-Path $repo $_)}})
 $before|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $root 'source-inputs.json')
 foreach($rel in $selected){$dest=Join-Path $root ('source/'+$rel);New-Item -ItemType Directory -Path ([IO.Path]::GetDirectoryName($dest)) -Force|Out-Null;Copy-Item -LiteralPath (Join-Path $repo $rel) -Destination $dest}
 foreach($i in $images.images|Where-Object name -in 'app','web'){NoLinks $i.archive;if((Sha $i.archive) -ne $i.sha256){throw 'Candidate image archive changed.'}}
 $nodeArchive=Verified 'tool-archives/node-v24.19.0-win-x64.zip';[IO.Compression.ZipFile]::ExtractToDirectory($nodeArchive,(Join-Path $root 'tools/node'))
 $node=Join-Path $root 'tools/node/node-v24.19.0-win-x64/node.exe';$npm=Join-Path $root 'tools/node/node-v24.19.0-win-x64/node_modules/npm/bin/npm-cli.js'
 # Node/npm and Chromium bytes come from checksum-verified inputs; browser packages are installed from the reviewed lockfile.
 Run 'node-version' $node @('--version');Run 'npm-version' $node @($npm,'--version')
 $browser=Verified 'browser-archives/chromium-1243.zip';[IO.Compression.ZipFile]::ExtractToDirectory($browser,(Join-Path $root 'browser/chromium-1243'))
 $browserExe=Join-Path $root 'browser/chromium-1243/chrome-win64/chrome.exe';if(-not (Test-Path -LiteralPath $browserExe)){throw 'Pinned Chromium executable missing.'}
 $acquisition=Verified 'npm-acquisition.json';$seed=Join-Path $root 'source/tests/release/proxy-seed-npm.cjs'
 Run 'seed-lock-verified-npm' $node @($seed,(Join-Path $root 'tools/node/node-v24.19.0-win-x64/node_modules/npm/node_modules/cacache'),$acquisition,(Join-Path $root 'npm-cache'))
 Run 'browser-lockfile-npm-ci' $node @($npm,'ci','--prefix',(Join-Path $root 'source/tests/e2e'),'--offline','--cache',(Join-Path $root 'npm-cache'),'--engine-strict','--ignore-scripts','--no-audit','--no-fund')

 Run 'frontend-command-and-session-unit' $node @('--experimental-strip-types','--test',(Join-Path $repo 'frontend/tests/commands.test.mjs'),(Join-Path $repo 'frontend/tests/event-connection-session.test.mjs'),(Join-Path $repo 'frontend/tests/session-cleanup.test.mjs'),(Join-Path $repo 'frontend/tests/api-client.test.mjs'),(Join-Path $repo 'frontend/tests/sound-manager.test.mjs'))
 Run 'generate-isolated-tls' $Python @((Join-Path $root 'source/tests/release/arabic-accessibility-tls.py'),$root)
 $contextInventory=Join-Path ([IO.Path]::GetDirectoryName($CandidateImagesRecord)) 'candidate-context-inventory.json'
 $context=Join-Path ([IO.Path]::GetDirectoryName($CandidateImagesRecord)) 'candidate-image-context'
 if((Sha $contextInventory) -ne $images.contextManifestSha256){throw 'Image context inventory mismatch.'}
 . (Join-Path $PSScriptRoot 'Qualification-Migrations.ps1')
 $expectedMigrationVersion=Get-RowadQualificationMigrationVersion -Inputs $production
 $facts=@{expectedMigrationVersion=$expectedMigrationVersion;root=$root;runId=$id;images=$images.images;productionConfSha256=Sha (Join-Path $repo 'deployment/nginx/production.conf');context=$context;contextInventory=$contextInventory;python=$Python;browserExecutable=$browserExe;postgresImage='sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652'}
 $facts|ConvertTo-Json -Depth 15|Set-Content -LiteralPath (Join-Path $root 'fixture-inputs.json') -Encoding utf8
 $env:ROWAD_ARABIC_ACCESSIBILITY_ROOT=$root;$env:ROWAD_ARABIC_ACCESSIBILITY_RUN_ID=$id;$env:PLAYWRIGHT_BROWSERS_PATH=Join-Path $root 'browser';$env:NODE_OPTIONS='';$env:NODE_EXTRA_CA_CERTS='';$env:NODE_TLS_REJECT_UNAUTHORIZED=''
 $env:ROWAD_ARABIC_ACCESSIBILITY_CONTROLS_ONLY=$(if($ControlsOnly){'1'}else{'0'});$diagnosticArguments=@();if($ControlsOnly){$diagnosticArguments=@('--test-name-pattern=111 reviewed running|111 populated records|111 current configured controls')}
 try{Run 'arabic-accessibility-api-browser-tests' $node (@('--test','--test-concurrency=1')+$diagnosticArguments+@('--test-reporter=spec',"--test-reporter-destination=$(Join-Path $root 'node-tests.log')",'--test-reporter=junit',"--test-reporter-destination=$(Join-Path $root 'junit.xml')",(Join-Path $root 'source/tests/release/arabic-accessibility.mjs')))}
 finally{if(Test-Path -LiteralPath (Join-Path $root 'proxy-result.json')){$record.proxy=Get-Content -LiteralPath (Join-Path $root 'proxy-result.json') -Raw|ConvertFrom-Json -AsHashtable};$record.source.unchanged=@($before|Where-Object{(Sha (Join-Path $repo $_.relative)) -ne $_.sha256}).Count -eq 0;Save}
 if(-not $record.source.unchanged -or -not $record.proxy.ownedResourcesRemoved -or -not $record.proxy.existingResourcesUnchanged -or $record.proxy.passingCases -ne $(if($ControlsOnly){3}else{9}) -or $record.proxy.failingCases -ne 0){throw 'Proxy qualification evidence incomplete.'}
 $record.result=$(if($ControlsOnly){'PASS_CONTROLS_SUPPLEMENT'}else{'PASS_REVIEW_EXECUTION'});$record.controlsOnly=[bool]$ControlsOnly;$record.accessibilityAccepted=[bool]$record.proxy.accessibilityAccepted;$record.reviewOnly=[bool]$ReviewOnly;if(-not $ReviewOnly -and -not $record.accessibilityAccepted){throw 'Arabic/RTL acceptance failed: open findings or incomplete mandatory staff/state checks. Review execution does not qualify release.'}
}catch{$record.result='FAIL';$record.error=$_.Exception.Message;throw}
finally{foreach($k in $saved.Keys){[Environment]::SetEnvironmentVariable($k,$saved[$k],'Process')};Save;if($ResultPath){Copy-Item -LiteralPath (Join-Path $root 'result.json') -Destination $ResultPath}}
Write-Output "PASS scoped Arabic/RTL review execution; inspect findings and unexecuted checks before acceptance; installed acceptance not run; evidence $root"


