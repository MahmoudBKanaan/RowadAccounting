# Functions only. Resolved configuration and child diagnostics stay in memory.
Set-StrictMode -Version Latest

function Invoke-RowadPrivateComposeProcess {
    param([string] $Executable,[string[]] $Arguments,[int] $TimeoutSeconds=30)
    $info=[Diagnostics.ProcessStartInfo]::new()
    $info.FileName=$Executable; $info.UseShellExecute=$false; $info.CreateNoWindow=$true
    $info.RedirectStandardOutput=$true; $info.RedirectStandardError=$true
    $info.StandardOutputEncoding=[Text.UTF8Encoding]::new($false)
    $info.StandardErrorEncoding=[Text.UTF8Encoding]::new($false)
    # The protected --env-file is authoritative, not stale shell settings.
    foreach ($key in @($info.Environment.Keys)) {
        if ($key -match '^(ROWAD_|SPRING_|COMPOSE_)|^DOCKER_DEFAULT_PLATFORM$') { [void]$info.Environment.Remove($key) }
    }
    foreach ($argument in $Arguments) { [void]$info.ArgumentList.Add($argument) }
    $child=[Diagnostics.Process]::new(); $child.StartInfo=$info; $started=$false
    try {
        [void]$child.Start(); $started=$true
        $stdout=$child.StandardOutput.ReadToEndAsync(); $stderr=$child.StandardError.ReadToEndAsync()
        if (-not $child.WaitForExit($TimeoutSeconds*1000)) { return @{exitCode=-1;output='';timedOut=$true} }
        if (-not [Threading.Tasks.Task]::WaitAll([Threading.Tasks.Task[]]@($stdout,$stderr),5000)) { return @{exitCode=-1;output='';timedOut=$true} }
        return @{exitCode=$child.ExitCode;output=$(if ($child.ExitCode -eq 0) { $stdout.Result } else { '' });timedOut=$false}
    } catch { return @{exitCode=-1;output='';timedOut=$false} }
    finally {
        if ($started -and -not $child.HasExited) { $child.Kill($true); [void]$child.WaitForExit(5000) }
        $child.Dispose()
    }
}

function Assert-RowadComposeValue([bool] $Condition) {
    if (-not $Condition) { throw 'PRODUCTION_COMPOSE_CHECK_REJECTED' }
}

function Assert-RowadNoComposePlaceholder([string] $Value) {
    Assert-RowadComposeValue (-not [string]::IsNullOrWhiteSpace($Value) -and
        $Value -notmatch '(?i)REPLACE_WITH|PLACEHOLDER|CHANGE_?ME|YOUR_[A-Z]|\bTODO\b|<[^>]+>|\$\{')
}

function Assert-RowadResolvedProductionEnvironment($Config,$Runtime,$Secrets) {
    $app=$Config.services.app.environment
    $expected=@{}; foreach ($key in $Runtime.Keys) { $expected[$key]=$Runtime[$key] }
    foreach ($key in @('ROWAD_DB_MIGRATION_PASSWORD','ROWAD_DB_RUNTIME_PASSWORD','ROWAD_MAINTENANCE_CONTROL_TOKEN')) { $expected[$key]=$Secrets[$key] }
    foreach ($pair in @(@('SERVER_ADDRESS','0.0.0.0'),@('SERVER_PORT','8080'),@('SERVER_FORWARD_HEADERS_STRATEGY','framework'),
            @('SERVER_SERVLET_SESSION_COOKIE_SECURE','true'),@('SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE','10'))) { $expected[$pair[0]]=$pair[1] }
    Assert-RowadComposeValue ($app.Count -eq $expected.Count)
    foreach ($key in $expected.Keys) {
        Assert-RowadComposeValue ($app.ContainsKey($key) -and [string]$app[$key] -ceq $expected[$key])
    }
    foreach ($role in $Config.services.Values) { Assert-RowadComposeValue (-not $role.ContainsKey('profiles')) }
    Assert-RowadComposeValue ($app.SPRING_PROFILES_ACTIVE -ceq 'prod')
}

function Test-RowadProductionCompose {
    param([string] $Repo,[string] $Root,[string] $ComposePath,[string] $EnvPath,[string] $SetupPath,
        [ValidateSet('FINAL_PROTECTED','PREPARED_PROTECTED','DISPOSABLE_TEST')] [string] $Scope='FINAL_PROTECTED')
    $checks=[Collections.Generic.List[object]]::new()
    # Every diagnostic is an allowlisted constant. Never serialize an exception.
    function Check([string] $Name,[string] $Failure,[scriptblock] $Action) {
        try { & $Action | Out-Null; $checks.Add(@{name=$Name;state='PASS';code='OK'}); return $true }
        catch { $checks.Add(@{name=$Name;state='FAIL';code=$Failure}); return $false }
    }
    function Skip([string] $Name) { $checks.Add(@{name=$Name;state='SKIPPED';code='PREREQUISITE_FAILED'}) }
    $report=@{instruction=119;schemaVersion=1;observedAtUtc=[DateTimeOffset]::UtcNow.ToString('o');validationScope=$Scope
        resolvedConfigurationSaved=$false;childDiagnosticsSaved=$false;secretValuesIncluded=$false;secretFileHashesIncluded=$false
        startedServices=$false;quietComposeInvoked=$false;resolvedComposeInvoked=$false}
    $maps=$null; $draft=$null; $pairs=$null; $private=@{}; $docker=$null
    try {
        $rootOk=Check 'protected-host-root' 'HOST_ROOT_MISSING_UNSAFE_OR_UNPROTECTED' { Assert-RowadConfigurationAcl $Root }
        $sourceOk=Check 'compose-input-file' 'COMPOSE_FILE_MISSING_UNSAFE_OR_UNPROTECTED' {
            [void](Assert-RowadHardeningMountPath $ComposePath)
            Assert-RowadComposeValue ((Test-Path -LiteralPath $ComposePath -PathType Leaf) -and (Get-Item -LiteralPath $ComposePath).Length -le 262144)
            if ($Scope -ne 'PREPARED_PROTECTED') { Assert-RowadConfigurationAcl $ComposePath }
        }
        $envOk=Check 'protected-interpolation-file' 'ENV_FILE_MISSING_UNSAFE_OR_UNPROTECTED' {
            Assert-RowadConfigurationAcl $EnvPath
            Assert-RowadComposeValue ((Test-Path -LiteralPath $EnvPath -PathType Leaf) -and (Get-Item -LiteralPath $EnvPath).Length -le 65536)
        }
        $setupOk=Check 'protected-setup-input' 'SETUP_FILE_MISSING_UNSAFE_OR_UNPROTECTED' {
            Assert-RowadConfigurationAcl $SetupPath
            Assert-RowadComposeValue ((Test-Path -LiteralPath $SetupPath -PathType Leaf) -and (Get-Item -LiteralPath $SetupPath).Length -le 65536)
        }
        if ($rootOk -and $envOk) {
            $pathsOk=Check 'explicit-host-paths-and-interpolation-keys' 'INVALID_ENV_KEYS_OR_HOST_PATHS' {
                $localMaps=Get-RowadProductionConfigurationMaps $Repo $Root
                $localPairs=Read-RowadConfigurationPairs ([IO.File]::ReadAllText($EnvPath))
                Assert-RowadComposeValue ($localPairs.Count -eq $localMaps.compose.Count)
                foreach ($key in $localMaps.compose.Keys) {
                    Assert-RowadComposeValue ($localPairs.ContainsKey($key))
                    if ($key -notin @('ROWAD_APP_REPOSITORY','ROWAD_APP_DIGEST','ROWAD_WEB_REPOSITORY','ROWAD_WEB_DIGEST')) {
                        Assert-RowadNoComposePlaceholder $localPairs[$key]
                        Assert-RowadComposeValue ($localPairs[$key] -ceq $localMaps.compose[$key])
                    }
                }
            }
            if ($pathsOk) {
                $maps=Get-RowadProductionConfigurationMaps $Repo $Root
                $pairs=Read-RowadConfigurationPairs ([IO.File]::ReadAllText($EnvPath))
                $null=Check 'concrete-app-web-digests' 'MISSING_INVALID_OR_PLACEHOLDER_IMAGE_IDENTITY' {
                    foreach ($key in @('ROWAD_APP_REPOSITORY','ROWAD_WEB_REPOSITORY')) {
                        Assert-RowadNoComposePlaceholder $pairs[$key]
                        Assert-RowadComposeValue ($pairs[$key] -cmatch '^[a-z0-9][a-z0-9/._-]+$')
                    }
                    foreach ($key in @('ROWAD_APP_DIGEST','ROWAD_WEB_DIGEST')) { Assert-RowadComposeValue ($pairs[$key] -cmatch '^[a-f0-9]{64}$') }
                }
            } else { Skip 'concrete-app-web-digests' }
        } else { $pathsOk=$false; Skip 'explicit-host-paths-and-interpolation-keys'; Skip 'concrete-app-web-digests' }
        if ($setupOk) {
            $null=Check 'setup-values-without-placeholders' 'SETUP_VALUES_MISSING_PLACEHOLDER_OR_CONFLICTING' {
                Assert-RowadComposeValue ((Get-Item -LiteralPath $SetupPath).Length -le 65536)
                $local=Get-Content -LiteralPath $SetupPath -Raw | ConvertFrom-Json -AsHashtable
                $keys=@('bundlePath','approvedManifestSha256','hostDataRoot','desktopBackupRoot','reservedIp','httpsPort','caCertificatePath','managerUsername','managerDisplayName','minimumFreeGiB')
                Assert-RowadComposeValue ($local.Count -eq $keys.Count)
                foreach ($key in $keys) { Assert-RowadComposeValue ($local.ContainsKey($key)); Assert-RowadNoComposePlaceholder ([string]$local[$key]) }
                Assert-RowadComposeValue ($local.hostDataRoot -ceq $Root -and $local.reservedIp -ceq '192.168.1.3' -and $local.httpsPort -eq 443 -and
                    $local.minimumFreeGiB -ge 245 -and $local.caCertificatePath -ceq (Join-Path $Root 'config/pki-public/rowad-local-ca.crt'))
            }
            # The draft stays private even when other fields are incomplete.
            try { $draft=Get-Content -LiteralPath $SetupPath -Raw | ConvertFrom-Json -AsHashtable } catch { $draft=$null }
        } else { Skip 'setup-values-without-placeholders' }
        if ($rootOk) {
            $null=Check 'required-host-mounts-and-tls-files' 'MOUNT_SOURCE_MISSING_UNSAFE_WRONG_TYPE_OR_UNPROTECTED' {
                foreach ($directory in @('uploads','uploads/multipart-temp','reports-temp','logs','status','backup-commands','secrets/tls-server')) {
                    $path=Join-Path $Root $directory
                    Assert-RowadComposeValue (Test-Path -LiteralPath $path -PathType Container); Assert-RowadConfigurationAcl $path
                }
                foreach ($file in @('secrets/app.env','secrets/postgres-admin-password.txt','config/upload-policy.properties','config/approved-logos.txt',
                        'secrets/tls-server/fullchain.pem','secrets/tls-server/privkey.pem')) {
                    $path=Join-Path $Root $file
                    Assert-RowadComposeValue (Test-Path -LiteralPath $path -PathType Leaf); Assert-RowadConfigurationAcl $path
                }
            }
            $runtimeOk=Check 'protected-runtime-profile-and-credentials' 'RUNTIME_PROFILE_SETTING_OR_CREDENTIAL_REJECTED' {
                $localMaps=Get-RowadProductionConfigurationMaps $Repo $Root
                $localSecrets=Get-RowadProductionCredentials $Root $localMaps.runtime
                $app=Read-RowadConfigurationPairs ([IO.File]::ReadAllText((Join-Path $Root 'secrets/app.env')))
                foreach ($key in $localMaps.runtime.Keys) { Assert-RowadComposeValue ($app.ContainsKey($key) -and $app[$key] -ceq $localMaps.runtime[$key]) }
                Assert-RowadComposeValue ($app.SPRING_PROFILES_ACTIVE -ceq 'prod'); $localSecrets=$null; $app=$null
            }
        } else { $runtimeOk=$false; Skip 'required-host-mounts-and-tls-files'; Skip 'protected-runtime-profile-and-credentials' }
        $dockerOk=Check 'docker-cli-availability' 'DOCKER_CLI_UNAVAILABLE' { [void](Find-RowadOfflineDocker) }
        if ($dockerOk) { $docker=Find-RowadOfflineDocker }
        if ($sourceOk -and $pathsOk -and $dockerOk) {
            $composeArguments=@('compose','--project-directory',(Split-Path -Parent $ComposePath),'--env-file',$EnvPath,'-f',$ComposePath,'config')
            $report.quietComposeInvoked=$true
            $quietOk=Check 'compose-quiet-validation' 'COMPOSE_QUIET_REJECTED_DIAGNOSTICS_SUPPRESSED' {
                $result=Invoke-RowadPrivateComposeProcess $docker ($composeArguments+@('--no-env-resolution','--quiet'))
                Assert-RowadComposeValue ($result.exitCode -eq 0)
            }
            if ($quietOk) {
                $schemaOk=Check 'rendered-mounts-platform-and-hardening' 'COMPOSE_SCHEMA_PLATFORM_PROFILE_OR_HARDENING_REJECTED' {
                    $result=Invoke-RowadPrivateComposeProcess $docker ($composeArguments+@('--no-env-resolution','--format','json'))
                    Assert-RowadComposeValue ($result.exitCode -eq 0)
                    $localSchema=$result.output | ConvertFrom-Json -AsHashtable
                    $null=Assert-RowadComposeHardening $localSchema $Root
                    Assert-RowadComposeValue ($localSchema.name -ceq 'rowad' -and $localSchema.services.app.environment.SPRING_PROFILES_ACTIVE -ceq 'prod')
                    foreach ($service in $localSchema.services.Values) { Assert-RowadComposeValue (-not $service.ContainsKey('profiles')) }
                    $private.schema=$localSchema
                }
                if ($schemaOk -and $runtimeOk) {
                    $report.resolvedComposeInvoked=$true
                    $null=Check 'resolved-production-profile-and-environment' 'RESOLVED_PROFILE_OR_ENVIRONMENT_REJECTED' {
                        $result=Invoke-RowadPrivateComposeProcess $docker ($composeArguments+@('--format','json'))
                        Assert-RowadComposeValue ($result.exitCode -eq 0)
                        $localResolved=$result.output | ConvertFrom-Json -AsHashtable
                        # Compose removes env_file metadata after merging its contents.
                        # Retain the already checked reference solely for shape validation.
                        if (-not $localResolved.services.app.ContainsKey('env_file')) { $localResolved.services.app.env_file=$private.schema.services.app.env_file }
                        $null=Assert-RowadComposeHardening $localResolved $Root
                        $localSecrets=Get-RowadProductionCredentials $Root $maps.runtime
                        Assert-RowadResolvedProductionEnvironment $localResolved $maps.runtime $localSecrets
                        $localResolved=$null; $localSecrets=$null; $result=$null
                    }
                } else { Skip 'resolved-production-profile-and-environment' }
            } else { Skip 'rendered-mounts-platform-and-hardening'; Skip 'resolved-production-profile-and-environment' }
        } else { Skip 'compose-quiet-validation'; Skip 'rendered-mounts-platform-and-hardening'; Skip 'resolved-production-profile-and-environment' }
        if ($dockerOk) {
            $null=Check 'supported-running-engine' 'ENGINE_UNAVAILABLE_OR_UNSUPPORTED_PLATFORM' {
                $result=Invoke-RowadPrivateComposeProcess $docker @('info','--format','{{json .}}')
                Assert-RowadComposeValue ($result.exitCode -eq 0)
                $info=$result.output | ConvertFrom-Json -AsHashtable
                Assert-RowadComposeValue ($info.OSType -ceq 'linux' -and $info.Architecture -in @('x86_64','amd64'))
            }
            $null=Check 'external-database-volume' 'EXTERNAL_DATABASE_VOLUME_MISSING_OR_UNSUPPORTED' {
                $result=Invoke-RowadPrivateComposeProcess $docker @('volume','inspect','rowad_pgdata')
                Assert-RowadComposeValue ($result.exitCode -eq 0)
                $volumes=@($result.output | ConvertFrom-Json -AsHashtable)
                Assert-RowadComposeValue ($volumes.Count -eq 1 -and $volumes[0].Name -ceq 'rowad_pgdata' -and $volumes[0].Driver -ceq 'local' -and
                    $volumes[0].Scope -ceq 'local' -and (-not $volumes[0].Options -or $volumes[0].Options.Count -eq 0))
            }
        } else { Skip 'supported-running-engine'; Skip 'external-database-volume' }
        if ($draft -and $sourceOk -and $pathsOk -and $dockerOk) {
            $null=Check 'approved-release-compose-and-loaded-identities' 'APPROVED_RELEASE_OR_LOADED_IMAGE_IDENTITY_MISSING_OR_REJECTED' {
                $approved=@(Get-RowadApprovedConfigurationImages $Repo $draft.bundlePath $draft.approvedManifestSha256)
                Assert-RowadComposeValue ($approved.Count -eq 4)
                $approvedMaps=Get-RowadProductionConfigurationMaps $Repo $Root $approved
                foreach ($key in $approvedMaps.compose.Keys) { Assert-RowadComposeValue ($pairs[$key] -ceq $approvedMaps.compose[$key]) }
                Assert-RowadComposeValue ((Get-RowadPackagingHash $ComposePath) -ceq
                    (Get-RowadPackagingHash (Join-Path $draft.bundlePath 'inventory/deployment/compose.yaml')))
                foreach ($image in $approved) {
                    $result=Invoke-RowadPrivateComposeProcess $docker @('image','inspect',$image.pinnedReference)
                    Assert-RowadComposeValue ($result.exitCode -eq 0)
                    $loaded=@($result.output | ConvertFrom-Json -AsHashtable)
                    Assert-RowadComposeValue ($loaded.Count -eq 1 -and $loaded[0].Id -ceq $image.imageId -and $loaded[0].Os -ceq 'linux' -and $loaded[0].Architecture -ceq 'amd64')
                }
            }
        } else { Skip 'approved-release-compose-and-loaded-identities' }
        if ($rootOk) { $null=Check 'production-tls-material' 'TLS_MISSING_OR_CERTIFICATE_IDENTITY_REJECTED' { $null=Test-RowadProductionTls $Root '192.168.1.3' } }
        else { Skip 'production-tls-material' }
    } catch { $checks.Add(@{name='validation-completion';state='FAIL';code='INTERNAL_CHECK_FAILED_DETAILS_SUPPRESSED'}) }
    finally { $maps=$null; $draft=$null; $pairs=$null; $private=$null }
    $report.checks=@($checks)
    $report.failedChecks=@($checks | Where-Object state -eq 'FAIL' | ForEach-Object name)
    $report.state=if (@($checks | Where-Object state -ne 'PASS').Count) { 'REJECTED' } else { 'VALIDATED' }
    $report.exitCode=if ($report.state -eq 'VALIDATED') { 0 } else { 2 }
    return $report
}
