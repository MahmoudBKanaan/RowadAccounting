[CmdletBinding()]
param(
    [switch] $NoBrowser
)

# Windows associates .ps1 files with Windows PowerShell 5 on some machines.
# Hand off to PowerShell 7 before using its newer language/runtime features.
if ($PSVersionTable.PSVersion.Major -lt 7) {
    $candidates = @(
        (Join-Path $env:ProgramFiles 'PowerShell\7\pwsh.exe'),
        (Join-Path $env:USERPROFILE '.cache\codex-runtimes\codex-primary-runtime\dependencies\native\powershell\pwsh.exe')
    )
    $onPath = Get-Command pwsh.exe -ErrorAction SilentlyContinue
    if ($onPath) { $candidates += $onPath.Source }
    $modernPowerShell = $candidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } |
        Select-Object -First 1
    if (-not $modernPowerShell) {
        [Console]::Error.WriteLine('Rowad startup failed: PowerShell 7 is required. Run Start-Rowad.cmd after installing it.')
        try {
            $self = Get-CimInstance Win32_Process -Filter "ProcessId=$PID"
            if ((Get-Process -Id $self.ParentProcessId -ErrorAction Stop).ProcessName -eq 'explorer') {
                [Console]::WriteLine('Press Enter to close this window.')
                [void] [Console]::ReadLine()
            }
        } catch { }
        exit 1
    }
    $forward = @('-NoLogo', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $PSCommandPath)
    if ($NoBrowser) { $forward += '-NoBrowser' }
    & $modernPowerShell @forward
    $childExitCode = $LASTEXITCODE
    if ($childExitCode -ne 0) {
        try {
            $self = Get-CimInstance Win32_Process -Filter "ProcessId=$PID"
            if ((Get-Process -Id $self.ParentProcessId -ErrorAction Stop).ProcessName -eq 'explorer') {
                [Console]::WriteLine('Press Enter to close this window.')
                [void] [Console]::ReadLine()
            }
        } catch { }
    }
    exit $childExitCode
}

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

# Development launcher only. Production must use the guarded release setup/start
# scripts after its host, backup, authorization and release gates are approved.
$repo = $PSScriptRoot
$compose = Join-Path $repo 'deployment\compose.dev.yaml'
$lanCompose = Join-Path $repo 'deployment\compose.lan-dev.yaml'
$envFile = 'C:\RowadBuildCache\disposable\rowad-dev.env'
$devBackupRoot = 'C:\RowadBuildCache\disposable\rowad-dev-backup'
$certDirectory = 'C:\RowadBuildCache\disposable\rowad-dev-certs'
$override = 'C:\RowadBuildCache\disposable\rowad-dev-runtime\stable-jar.override.yaml'
$backendJar = Join-Path $repo 'backend\target\rowad-backend-0.0.1-SNAPSHOT.jar'
$stableJar = 'C:\RowadBuildCache\disposable\rowad-dev-runtime\rowad-backend.jar'
$frontendIndex = Join-Path $repo 'frontend\dist\index.html'
$jdk = 'C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1'
$node = 'C:\RowadBuildTools\node-v24.19.0\node-v24.19.0-win-x64'
$mavenCache = 'C:\RowadBuildCache\packages\maven-repository'
$npmCache = 'C:\RowadBuildCache\packages\npm-cache'
$url = 'https://localhost:8443/'
$runtimeDirectory = Split-Path -Parent $stableJar
$failureLog = Join-Path $runtimeDirectory 'last-startup-error.txt'
$startupLog = Join-Path $runtimeDirectory 'last-startup-transcript.txt'
$commandLog = Join-Path $runtimeDirectory 'last-startup-output.txt'

function Fail([string] $message) { throw "ROWAD_DEV_START: $message" }

function Invoke-Checked([string] $executable, [string[]] $arguments, [string] $label) {
    & $executable @arguments 2>&1 | Tee-Object -FilePath $commandLog -Append
    if ($LASTEXITCODE -ne 0) { Fail "$label failed (exit $LASTEXITCODE)." }
}

function Install-FrontendDependencies([string] $npm) {
    & $npm 'ci' '--offline' '--cache' $npmCache '--no-audit' '--no-fund' 2>&1 |
        Tee-Object -FilePath $commandLog -Append
    if ($LASTEXITCODE -ne 0) {
        Write-Host 'Offline npm install could not complete; resolving missing dependencies online...'
        Invoke-Checked $npm @('ci', '--cache', $npmCache,
            '--no-audit', '--no-fund') 'Frontend dependency install'
    }
}

function Test-SourcesNewer([string] $artifact, [string[]] $sourcePaths) {
    if (-not (Test-Path -LiteralPath $artifact -PathType Leaf)) { return $true }
    $builtAt = (Get-Item -LiteralPath $artifact).LastWriteTimeUtc
    foreach ($sourcePath in $sourcePaths) {
        if (-not (Test-Path -LiteralPath $sourcePath)) { continue }
        $item = Get-Item -LiteralPath $sourcePath
        if ($item.PSIsContainer) {
            if (Get-ChildItem -LiteralPath $sourcePath -Recurse -File |
                    Where-Object { $_.LastWriteTimeUtc -gt $builtAt } |
                    Select-Object -First 1) { return $true }
        } elseif ($item.LastWriteTimeUtc -gt $builtAt) { return $true }
    }
    return $false
}

function Test-ExecutableBackendJar([string] $path) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return $false }
    try {
        $archive = [IO.Compression.ZipFile]::OpenRead($path)
        try {
            $entry = $archive.GetEntry('META-INF/MANIFEST.MF')
            if (-not $entry -or
                -not $archive.GetEntry('BOOT-INF/classes/com/rowad/RowadApplication.class')) {
                return $false
            }
            $reader = [IO.StreamReader]::new($entry.Open())
            try { $manifest = $reader.ReadToEnd() }
            finally { $reader.Dispose() }
            return $manifest -match '(?m)^Main-Class: org\.springframework\.boot\.loader\.launch\.JarLauncher\r?$'
        } finally { $archive.Dispose() }
    } catch { return $false }
}

function Pause-IfExplorerLaunch {
    try {
        $self = Get-CimInstance Win32_Process -Filter "ProcessId=$PID"
        $parent = Get-Process -Id $self.ParentProcessId -ErrorAction Stop
        if ($parent.ProcessName -eq 'explorer') {
            [Console]::WriteLine('Press Enter to close this window.')
            [void] [Console]::ReadLine()
        }
    } catch { }
}

function Test-Engine {
    $result = & docker info --format '{{.OSType}}/{{.Architecture}}' 2>$null
    return ($LASTEXITCODE -eq 0 -and ($result | Out-String).Trim() -in @('linux/x86_64', 'linux/amd64'))
}

function New-Secret {
    $bytes = [Security.Cryptography.RandomNumberGenerator]::GetBytes(36)
    return [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
}

function Protect-DevEnv([string] $path) {
    $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User
    $acl = Get-Acl -LiteralPath $path
    $acl.SetAccessRuleProtection($true, $false)
    $acl.Access | ForEach-Object { [void] $acl.RemoveAccessRuleAll($_) }
    foreach ($principal in @($sid.Value, 'S-1-5-18', 'S-1-5-32-544')) {
        $rule = [Security.AccessControl.FileSystemAccessRule]::new(
            [Security.Principal.SecurityIdentifier]::new($principal),
            [Security.AccessControl.FileSystemRights]::FullControl,
            [Security.AccessControl.AccessControlType]::Allow)
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $path -AclObject $acl
}

function Get-DevSettings([string] $path) {
    $values = @{}
    foreach ($line in (Get-Content -LiteralPath $path)) {
        if ($line -match '^([A-Z0-9_]+)=(.*)$') { $values[$Matches[1]] = $Matches[2] }
    }
    foreach ($key in @('ROWAD_DEV_ADMIN_PASSWORD', 'ROWAD_DEV_MIGRATION_PASSWORD',
            'ROWAD_DEV_RUNTIME_PASSWORD', 'ROWAD_DEV_CERT_DIR',
            'ROWAD_DEV_MAINTENANCE_CONTROL_TOKEN', 'ROWAD_DEV_BACKUP_ROOT')) {
        if (-not $values.ContainsKey($key) -or [string]::IsNullOrWhiteSpace($values[$key]) -or
            $values[$key] -match '^REPLACE_') { Fail "Missing configured $key in the disposable dev env file." }
    }
    $passwords = @($values.ROWAD_DEV_ADMIN_PASSWORD,
        $values.ROWAD_DEV_MIGRATION_PASSWORD, $values.ROWAD_DEV_RUNTIME_PASSWORD)
    if (@($passwords | Select-Object -Unique).Count -ne 3) {
        Fail 'Disposable database passwords must be distinct.'
    }
    if ($values.ROWAD_DEV_MAINTENANCE_CONTROL_TOKEN.Length -lt 32 -or
        $values.ROWAD_DEV_BACKUP_ROOT -ne $devBackupRoot.Replace('\', '/')) {
        Fail 'Disposable backup worker settings are invalid.'
    }
    return $values
}

function Initialize-DevBackup {
    foreach ($part in @('C:\RowadBuildCache', 'C:\RowadBuildCache\disposable',
            $devBackupRoot)) {
        if ((Test-Path -LiteralPath $part) -and
            ((Get-Item -LiteralPath $part -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            Fail 'Disposable backup path contains a filesystem link.'
        }
    }
    foreach ($part in @($devBackupRoot, (Join-Path $devBackupRoot 'commands'),
            (Join-Path $devBackupRoot 'status'), (Join-Path $devBackupRoot 'snapshots'))) {
        if (-not (Test-Path -LiteralPath $part)) {
            New-Item -ItemType Directory -Path $part -Force | Out-Null
        }
        if (-not (Test-Path -LiteralPath $part -PathType Container) -or
            ((Get-Item -LiteralPath $part -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            Fail 'Disposable backup directory is invalid.'
        }
    }
    $marker = Join-Path $devBackupRoot 'ROWAD_DEV_ONLY.marker'
    if (-not (Test-Path -LiteralPath $marker)) {
        Set-Content -LiteralPath $marker -Value 'ROWAD_DEV_BACKUP_ONLY' -Encoding utf8NoBOM
    } elseif ((Get-Content -LiteralPath $marker -Raw).Trim() -ne 'ROWAD_DEV_BACKUP_ONLY') {
        Fail 'Disposable backup marker is invalid.'
    }
    $lines = @(Get-Content -LiteralPath $envFile)
    $rootSetting = 'ROWAD_DEV_BACKUP_ROOT=' + $devBackupRoot.Replace('\', '/')
    $rootLines = @($lines | Where-Object { $_ -like 'ROWAD_DEV_BACKUP_ROOT=*' })
    if ($rootLines.Count -eq 0) { $lines += $rootSetting }
    elseif ($rootLines.Count -ne 1 -or $rootLines[0] -ne $rootSetting) {
        Fail 'Existing disposable backup root differs from the fixed local directory.'
    }
    $tokenLines = @($lines | Where-Object { $_ -like 'ROWAD_DEV_MAINTENANCE_CONTROL_TOKEN=*' })
    if ($tokenLines.Count -ne 1) { Fail 'Disposable maintenance token setting is missing or repeated.' }
    if ($tokenLines[0] -eq 'ROWAD_DEV_MAINTENANCE_CONTROL_TOKEN=') {
        $token = New-Secret
        $lines = @($lines | ForEach-Object {
            if ($_ -eq 'ROWAD_DEV_MAINTENANCE_CONTROL_TOKEN=') {
                'ROWAD_DEV_MAINTENANCE_CONTROL_TOKEN=' + $token
            } else { $_ }
        })
    }
    Set-Content -LiteralPath $envFile -Value $lines -Encoding utf8NoBOM
    $initial = Join-Path $devBackupRoot 'status\rowad-backup-status.properties'
    if (-not (Test-Path -LiteralPath $initial)) {
        Set-Content -LiteralPath $initial -Value @('schemaVersion=1', 'backupState=NEVER',
            'restoreTestState=NOT_PERFORMED') -Encoding utf8NoBOM
    }
}

function Assert-NoActiveDevLiveRestore {
    foreach ($name in @('request.pending', 'request.processing')) {
        $request = Join-Path $devBackupRoot "commands\$name"
        if (Test-Path -LiteralPath $request -PathType Leaf) {
            if (@(Get-Content -LiteralPath $request | Where-Object {
                    $_ -eq 'action=RESTORE_LIVE' }).Count -gt 0) {
                Fail 'A development live restore is active; leave the web entry point closed.'
            }
        }
    }
}

function Test-StackHealthy([string[]] $composeArgs) {
    $lines = & docker compose @composeArgs ps --format json 2>$null
    if ($LASTEXITCODE -ne 0) { return $false }
    $states = @{}
    foreach ($line in $lines) {
        if (-not [string]::IsNullOrWhiteSpace($line)) {
            $entry = $line | ConvertFrom-Json
            $states[$entry.Service] = $entry
        }
    }
    return ($states.Count -eq 3 -and
        $states.ContainsKey('db') -and $states.db.State -eq 'running' -and $states.db.Health -eq 'healthy' -and
        $states.ContainsKey('app') -and $states.app.State -eq 'running' -and $states.app.Health -eq 'healthy' -and
        $states.ContainsKey('web') -and $states.web.State -eq 'running')
}

function Test-DevProfile([string[]] $composeArgs) {
    $profile = & docker compose @composeArgs exec -T app printenv SPRING_PROFILES_ACTIVE 2>$null
    if ($LASTEXITCODE -ne 0 -or ($profile | Out-String).Trim() -ne 'dev') { return $false }
    $database = & docker compose @composeArgs exec -T app printenv ROWAD_DB_URL 2>$null
    return ($LASTEXITCODE -eq 0 -and
        ($database | Out-String).Trim() -eq 'jdbc:postgresql://db:5432/rowad_dev')
}

function Test-Https([string] $certificate, [string] $address) {
    $status = & curl.exe --noproxy '*' --cacert $certificate --connect-timeout 3 --max-time 10 `
        --silent --show-error --output NUL --write-out '%{http_code}' $address 2>$null
    return ($LASTEXITCODE -eq 0 -and ($status | Out-String).Trim() -eq '200')
}

try {
    New-Item -ItemType Directory -Path $runtimeDirectory -Force | Out-Null
    Remove-Item -LiteralPath $failureLog -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $commandLog -ErrorAction SilentlyContinue
    Start-Transcript -LiteralPath $startupLog -Force | Out-Null
    Write-Host 'Checking the Rowad development launcher and local prerequisites...'
    if ($PSVersionTable.PSVersion.Major -lt 7 -or -not $IsWindows -or
        -not [Environment]::Is64BitOperatingSystem) {
        Fail 'Run this launcher with PowerShell 7 on Windows x64.'
    }
    if (-not (Test-Path -LiteralPath $compose -PathType Leaf) -or
        -not (Test-Path -LiteralPath (Join-Path $repo 'backend\mvnw.cmd') -PathType Leaf)) {
        Fail 'The rowad source tree is missing beside this script.'
    }
    foreach ($name in @('docker', 'curl.exe')) {
        if ($name -eq 'docker' -and -not (Get-Command docker -ErrorAction SilentlyContinue)) {
            $dockerBin = 'C:\Program Files\Docker\Docker\resources\bin'
            if (Test-Path -LiteralPath (Join-Path $dockerBin 'docker.exe') -PathType Leaf) {
                $env:Path = "$dockerBin;$env:Path"
            }
        }
        if (-not (Get-Command $name -ErrorAction SilentlyContinue)) { Fail "$name is not installed or on PATH." }
    }
    & docker compose version *> $null
    if ($LASTEXITCODE -ne 0) { Fail 'Docker Compose is unavailable.' }

    Write-Host 'Checking the Docker Linux engine...'
    if (-not (Test-Engine)) {
        $desktop = 'C:\Program Files\Docker\Docker\Docker Desktop.exe'
        if (-not (Test-Path -LiteralPath $desktop -PathType Leaf)) {
            Fail 'Docker Linux engine is stopped and Docker Desktop was not found.'
        }
        Write-Host 'Starting Docker Desktop and waiting for its Linux engine...'
        Start-Process -FilePath $desktop -WindowStyle Hidden | Out-Null
        $deadline = [DateTime]::UtcNow.AddMinutes(3)
        while (-not (Test-Engine) -and [DateTime]::UtcNow -lt $deadline) {
            Write-Host 'Waiting for Docker Desktop to become ready...'
            Start-Sleep -Seconds 3
        }
        if (-not (Test-Engine)) { Fail 'Docker Linux/amd64 engine did not become ready within three minutes.' }
    }

    Write-Host 'Checking disposable credentials, certificate, and local artifacts...'
    if (-not (Test-Path -LiteralPath $envFile -PathType Leaf)) {
        # Never generate new credentials over a pre-existing dev database.
        $existing = & docker volume ls --filter 'name=^rowad-dev_(pgdata|uploads)$' --format '{{.Name}}'
        if ($LASTEXITCODE -ne 0 -or $existing -or
            (& docker ps -a --filter 'label=com.docker.compose.project=rowad-dev' --format '{{.ID}}')) {
            Fail 'Dev data/containers exist but the env file is missing; recover its original credentials.'
        }
        $cert = Join-Path $certDirectory 'localhost.crt'
        $key = Join-Path $certDirectory 'localhost.key'
        if ((Test-Path -LiteralPath $cert) -xor (Test-Path -LiteralPath $key)) {
            Fail 'Only one disposable HTTPS certificate file exists; repair it manually.'
        }
        if (-not (Test-Path -LiteralPath $cert)) {
            & (Join-Path $repo 'deployment\scripts\New-DevCertificate.ps1') -OutputDirectory $certDirectory
            if ($LASTEXITCODE -and $LASTEXITCODE -ne 0) { Fail 'Disposable HTTPS certificate creation failed.' }
        }
        New-Item -ItemType Directory -Path (Split-Path -Parent $envFile) -Force | Out-Null
        $adminPassword = New-Secret
        $migrationPassword = New-Secret
        $runtimePassword = New-Secret
        @(
            "ROWAD_DEV_ADMIN_PASSWORD=$adminPassword"
            "ROWAD_DEV_MIGRATION_PASSWORD=$migrationPassword"
            "ROWAD_DEV_RUNTIME_PASSWORD=$runtimePassword"
            'ROWAD_DEV_MAINTENANCE_CONTROL_TOKEN='
            "ROWAD_DEV_CERT_DIR=$($certDirectory.Replace('\', '/'))"
        ) | Set-Content -LiteralPath $envFile -Encoding utf8NoBOM
        Protect-DevEnv $envFile
        Write-Host 'Created protected disposable development credentials outside OneDrive.'
    }

    Initialize-DevBackup
    Assert-NoActiveDevLiveRestore
    foreach ($part in @('C:\RowadBuildCache', 'C:\RowadBuildCache\disposable', $envFile,
            $certDirectory, $runtimeDirectory, $override, $stableJar)) {
        if ((Test-Path -LiteralPath $part) -and
            ((Get-Item -LiteralPath $part -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            Fail 'A disposable configuration path passes through a filesystem link.'
        }
    }
    $allowedSids = @([Security.Principal.WindowsIdentity]::GetCurrent().User.Value,
        'S-1-5-18', 'S-1-5-32-544')
    foreach ($rule in (Get-Acl -LiteralPath $envFile).Access) {
        $sid = $rule.IdentityReference.Translate(
            [Security.Principal.SecurityIdentifier]).Value
        if ($rule.AccessControlType -eq [Security.AccessControl.AccessControlType]::Allow -and
            $sid -notin $allowedSids) { Fail 'Disposable database credentials are not protected by Windows ACLs.' }
    }

    $settings = Get-DevSettings $envFile
    $lanIp = if ($settings.ContainsKey('ROWAD_DEV_LAN_IP')) {
        $settings.ROWAD_DEV_LAN_IP.Trim()
    } else { '' }
    if ($lanIp) {
        if ($lanIp -ne '192.168.1.3') { Fail 'Configured development LAN IP must be 192.168.1.3.' }
        $hostAddress = Get-NetIPAddress -IPAddress $lanIp -AddressFamily IPv4 -ErrorAction SilentlyContinue
        if (-not $hostAddress -or $hostAddress.PrefixLength -ne 24 -or
            (Get-NetConnectionProfile -InterfaceIndex $hostAddress.InterfaceIndex).NetworkCategory -ne 'Private') {
            Fail '192.168.1.3/24 must be assigned to a Private host network before LAN startup.'
        }
        $url = "https://${lanIp}:8443/"
    }
    $configuredCertDir = [IO.Path]::GetFullPath($settings.ROWAD_DEV_CERT_DIR)
    if ($configuredCertDir -notmatch '^[A-Za-z]:\\' -or
        $configuredCertDir -match '(?i)onedrive|dropbox|google drive|icloud' -or
        $configuredCertDir -ne [IO.Path]::GetFullPath($certDirectory)) {
        Fail 'Dev certificates must remain in the approved local disposable directory.'
    }
    $certificateName = if ($lanIp) { 'lan' } else { 'localhost' }
    $certificate = Join-Path $configuredCertDir "$certificateName.crt"
    $key = Join-Path $configuredCertDir "$certificateName.key"
    if ($lanIp -and -not (Test-Path -LiteralPath $certificate) -and
        -not (Test-Path -LiteralPath $key)) {
        & (Join-Path $repo 'deployment\scripts\New-DevCertificate.ps1') `
            -OutputDirectory $configuredCertDir -AdditionalIpAddress $lanIp
    }
    if (-not (Test-Path -LiteralPath $certificate -PathType Leaf) -or
        -not (Test-Path -LiteralPath $key -PathType Leaf)) { Fail 'Disposable HTTPS certificate/key is missing.' }
    $leaf = [Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPemFile($certificate, $key)
    try {
        if ($leaf.NotAfter.ToUniversalTime() -le [DateTime]::UtcNow -or
            $leaf.NotBefore.ToUniversalTime() -gt [DateTime]::UtcNow) {
            Fail 'Disposable HTTPS certificate is expired/not yet valid; renew it deliberately.'
        }
        if ($lanIp) {
            $san = $leaf.Extensions | Where-Object { $_.Oid.Value -eq '2.5.29.17' }
            if (-not $san -or $lanIp -notin @($san.EnumerateIPAddresses() | ForEach-Object ToString)) {
                Fail 'Disposable LAN certificate does not cover the configured host IP.'
            }
        }
    } finally { $leaf.Dispose() }

    $backendSources = @((Join-Path $repo 'backend\src\main'),
        (Join-Path $repo 'backend\pom.xml'), (Join-Path $repo 'backend\.mvn'))
    $frontendSources = @((Join-Path $repo 'frontend\src'),
        (Join-Path $repo 'frontend\public'), (Join-Path $repo 'frontend\index.html'),
        (Join-Path $repo 'frontend\package.json'),
        (Join-Path $repo 'frontend\package-lock.json'),
        (Join-Path $repo 'frontend\vite.config.ts'))
    $buildBackend = (Test-SourcesNewer $backendJar $backendSources) -or
        -not (Test-ExecutableBackendJar $backendJar)
    $buildFrontend = Test-SourcesNewer $frontendIndex $frontendSources
    $refreshStableJar = (Test-Path -LiteralPath $override -PathType Leaf) -and
        (($buildBackend) -or (Test-SourcesNewer $stableJar @($backendJar)))
    $originalPath = $env:Path
    $originalJavaHome = $env:JAVA_HOME
    try {
        if ($buildBackend) {
            if (-not (Test-Path -LiteralPath (Join-Path $jdk 'bin\java.exe'))) {
                Fail 'Pinned JDK 21 is missing; cannot build the backend.'
            }
            $env:JAVA_HOME = $jdk
            $env:Path = "$(Join-Path $jdk 'bin');$originalPath"
            Write-Host 'Building the current backend source and its dependencies...'
            Push-Location (Join-Path $repo 'backend')
            try {
                & '.\mvnw.cmd' '-o' '-B' '-ntp' "-Dmaven.repo.local=$mavenCache" '-DskipTests' 'package' 2>&1 |
                    Tee-Object -FilePath $commandLog -Append
                if ($LASTEXITCODE -ne 0) {
                    Write-Host 'Offline Maven build could not complete; resolving missing dependencies online...'
                    Invoke-Checked '.\mvnw.cmd' @('-B', '-ntp',
                        "-Dmaven.repo.local=$mavenCache", '-DskipTests', 'package') 'Backend build'
                }
            } finally { Pop-Location }
            $refreshStableJar = Test-Path -LiteralPath $override -PathType Leaf
        }
        if ($buildFrontend) {
            $npm = Join-Path $node 'npm.cmd'
            if (-not (Test-Path -LiteralPath $npm)) { Fail 'Pinned Node/npm is missing; cannot build the frontend.' }
            $env:Path = "$node;$originalPath"
            Write-Host 'Building the current frontend source and its dependencies...'
            Push-Location (Join-Path $repo 'frontend')
            try {
                $missingDependencies = -not (Test-Path -LiteralPath 'node_modules\vite\bin\vite.js')
                if ($missingDependencies) { Install-FrontendDependencies $npm }
                & $npm 'run' 'build' 2>&1 | Tee-Object -FilePath $commandLog -Append
                if ($LASTEXITCODE -ne 0) {
                    Write-Host 'Frontend build failed; retrying once in case source files were still being written...'
                    Start-Sleep -Seconds 2
                    & $npm 'run' 'build' 2>&1 | Tee-Object -FilePath $commandLog -Append
                }
                if ($LASTEXITCODE -ne 0) {
                    if ($missingDependencies) { Fail 'Frontend build failed after installing dependencies.' }
                    Write-Host 'Frontend build failed with existing node_modules; reinstalling pinned dependencies...'
                    Install-FrontendDependencies $npm
                    Invoke-Checked $npm @('run', 'build') 'Frontend build'
                }
            } finally { Pop-Location }
        }
    } finally {
        $env:Path = $originalPath
        $env:JAVA_HOME = $originalJavaHome
    }
    if (-not (Test-Path -LiteralPath $backendJar -PathType Leaf) -or
        -not (Test-Path -LiteralPath $frontendIndex -PathType Leaf)) {
        Fail 'A backend or frontend artifact is still missing after the build.'
    }
    if (-not (Test-ExecutableBackendJar $backendJar)) {
        Fail 'The backend build left an incomplete JAR; retry when the concurrent build finishes.'
    }

    $composeArgs = @('--env-file', $envFile, '-f', $compose)
    if ($lanIp) { $composeArgs += @('-f', $lanCompose) }
    if (Test-Path -LiteralPath $override -PathType Leaf) {
        $composeArgs += @('-f', $override)
    }
    $composeArgs += @('-p', 'rowad-dev')
    Write-Host 'Validating the isolated development Compose configuration...'
    $renderedJson = & docker compose @composeArgs config --format json
    if ($LASTEXITCODE -ne 0) { Fail 'Disposable Compose configuration is invalid.' }
    $renderedText = ($renderedJson | Out-String)
    $rendered = $renderedText | ConvertFrom-Json -AsHashtable
    if ($rendered.name -ne 'rowad-dev' -or
        $renderedText -match '(?i)rowad_pgdata|rowaddata' -or
        @($rendered.services.Keys | Sort-Object) -join ',' -ne 'app,db,web' -or
        $rendered.services.db.ContainsKey('ports') -or
        $rendered.services.app.ContainsKey('ports') -or
        @($rendered.services.web.ports).Count -ne $(if ($lanIp) { 2 } else { 1 }) -or
        @($rendered.services.web.ports | Where-Object { $_.host_ip -eq '127.0.0.1' -and $_.published -eq '8443' }).Count -ne 1 -or
        ($lanIp -and @($rendered.services.web.ports | Where-Object { $_.host_ip -eq $lanIp -and $_.published -eq '8443' }).Count -ne 1) -or
        @($rendered.services.db.volumes | Where-Object { $_.target -eq '/var/lib/postgresql/data' -and
            $_.type -eq 'volume' -and $_.source -eq 'pgdata' }).Count -ne 1) {
        Fail 'Compose no longer matches the isolated rowad-dev layout.'
    }
    foreach ($service in @('db', 'app', 'web')) {
        $image = [string] $rendered.services[$service].image
        if ($image -notmatch '@sha256:[0-9a-f]{64}$') {
            Fail "The $service development image is not pinned by digest."
        }
        & docker image inspect $image --format '{{.Id}}' *> $null
        if ($LASTEXITCODE -ne 0) {
            Write-Host "Downloading the missing pinned $service image..."
            Invoke-Checked 'docker' @('pull', $image) "$service image download"
        }
    }
    if ($refreshStableJar) {
        $nextJar = Join-Path $runtimeDirectory 'rowad-backend.next.jar'
        $previousJar = Join-Path $runtimeDirectory 'rowad-backend.previous.jar'
        Copy-Item -LiteralPath $backendJar -Destination $nextJar -Force
        if (-not (Test-ExecutableBackendJar $nextJar)) {
            Fail 'The copied backend JAR is incomplete; the running backend was not replaced.'
        }
        if ((Get-FileHash -LiteralPath $backendJar -Algorithm SHA256).Hash -ne
            (Get-FileHash -LiteralPath $nextJar -Algorithm SHA256).Hash) {
            Fail 'The copied backend JAR did not match its source.'
        }
        Write-Host 'Stopping the app and web containers before refreshing the backend JAR...'
        Invoke-Checked 'docker' (@('compose') + $composeArgs + @('stop', 'web', 'app')) `
            'Development app stop'
        if (Test-Path -LiteralPath $previousJar) { Remove-Item -LiteralPath $previousJar -Force }
        if (Test-Path -LiteralPath $stableJar) {
            Move-Item -LiteralPath $stableJar -Destination $previousJar
        }
        try { Move-Item -LiteralPath $nextJar -Destination $stableJar }
        catch {
            if (Test-Path -LiteralPath $previousJar) {
                Move-Item -LiteralPath $previousJar -Destination $stableJar
            }
            throw
        }
        Write-Host 'Updated the stable development backend JAR.'
    } elseif ($buildBackend) {
        Write-Host 'Restarting the app and web containers to load the rebuilt backend JAR...'
        Invoke-Checked 'docker' (@('compose') + $composeArgs + @('stop', 'web', 'app')) `
            'Development app stop'
    }
    if (-not (Test-StackHealthy $composeArgs) -or $buildFrontend) {
        Assert-NoActiveDevLiveRestore
        Write-Host 'Starting stopped/missing rowad-dev containers from locally cached images...'
        Invoke-Checked 'docker' (@('compose') + $composeArgs + @('up', '-d', '--no-build',
            '--pull', 'never', '--wait', '--wait-timeout', '240')) 'Docker Compose startup'
    } else {
        Write-Host 'The rowad-dev database, backend, and frontend are already healthy.'
    }
    # Reconcile web port bindings even when all containers were already healthy.
    Assert-NoActiveDevLiveRestore
    Invoke-Checked 'docker' (@('compose') + $composeArgs + @('up', '-d', '--no-build',
        '--pull', 'never', '--wait', '--wait-timeout', '240', 'web')) 'Web binding reconciliation'
    if (-not (Test-StackHealthy $composeArgs)) { Fail 'One or more rowad-dev containers is not healthy.' }
    Write-Host 'Verifying the running backend uses the dev profile and dev database...'
    if (-not (Test-DevProfile $composeArgs)) {
        Fail 'The running backend is not configured with the dev profile and rowad_dev database.'
    }
    Write-Host 'Checking the HTTPS page and backend login endpoint...'
    $deadline = [DateTime]::UtcNow.AddSeconds(45)
    while ([DateTime]::UtcNow -lt $deadline) {
        if ((Test-Https $certificate $url) -and
            (Test-Https $certificate "${url}api/v1/auth/csrf")) { break }
        Start-Sleep -Seconds 2
    }
    if (-not (Test-Https $certificate $url) -or
        -not (Test-Https $certificate "${url}api/v1/auth/csrf")) {
        Fail 'HTTPS frontend or proxied backend did not return 200; inspect rowad-dev logs.'
    }
    $worker = Join-Path $repo 'deployment\scripts\Process-DevBackupCommand.ps1'
    $workerArguments = '-NoProfile -NonInteractive -File "' + $worker + '" -Watch'
    $workerProcesses = @(Get-CimInstance Win32_Process -Filter "Name='pwsh.exe'" |
        Where-Object { $_.CommandLine -like "*$worker*" -and
            $_.CommandLine -like '*-Watch*' -and $_.CommandLine -notlike '* -Command *' })
    if ($workerProcesses.Count -gt 1) {
        Fail 'More than one disposable backup worker is running.'
    }
    if ($workerProcesses.Count -eq 0) {
        Start-Process -FilePath (Join-Path $PSHOME 'pwsh.exe') -ArgumentList $workerArguments `
            -WindowStyle Hidden | Out-Null
    }
    $workerDeadline = [DateTime]::UtcNow.AddSeconds(15)
    do {
        Start-Sleep -Seconds 2
        $workerProcesses = @(Get-CimInstance Win32_Process -Filter "Name='pwsh.exe'" |
            Where-Object { $_.CommandLine -like '*Process-DevBackupCommand.ps1*' -and
                $_.CommandLine -like '*-Watch*' -and $_.CommandLine -notlike '* -Command *' })
        $workerHeartbeat = Get-Item -LiteralPath (Join-Path $devBackupRoot `
            'status\rowad-backup-worker.properties') -ErrorAction SilentlyContinue
    } while (($workerProcesses.Count -lt 1 -or -not $workerHeartbeat -or
        $workerHeartbeat.LastWriteTimeUtc -lt [DateTime]::UtcNow.AddMinutes(-2)) -and
        [DateTime]::UtcNow -lt $workerDeadline)
    if ($workerProcesses.Count -lt 1 -or -not $workerHeartbeat -or
        $workerHeartbeat.LastWriteTimeUtc -lt [DateTime]::UtcNow.AddMinutes(-2)) {
        Fail 'The disposable backup worker did not start or publish a fresh heartbeat.'
    }
    Write-Host 'The disposable development backup worker is available.'
    Write-Host "Rowad development frontend and backend are ready: $url"
    if ($lanIp) {
        Write-Host 'This is disposable LAN development, not a production release.'
        Write-Host 'Each LAN browser must trust the disposable certificate; the host firewall must allow this private subnet.'
    } else {
        Write-Host 'This is localhost-only development, not a production/LAN release.'
    }
    if (Test-Path -LiteralPath $override -PathType Leaf) {
        Write-Host 'The backend is running from the refreshed stable development JAR.'
    }
    if (-not $NoBrowser) {
        try {
            Start-Process -FilePath $url -ErrorAction Stop | Out-Null
            Write-Host 'Opened the default browser. It may require manual trust of the disposable localhost certificate.'
        } catch {
            Write-Warning "The service is ready, but the browser could not be opened automatically. Open $url manually."
        }
    }
} catch {
    $message = "Rowad startup failed: $($_.Exception.Message)"
    try {
        @($message, "Script trace: $($_.ScriptStackTrace)", "Transcript: $startupLog",
            "Command output: $commandLog") |
            Set-Content -LiteralPath $failureLog -Encoding utf8NoBOM
    }
    catch { }
    [Console]::Error.WriteLine("$message`nFailure details: $failureLog`nStartup transcript: $startupLog`nCommand output: $commandLog")
    try { Stop-Transcript | Out-Null } catch { }
    Pause-IfExplorerLaunch
    exit 1
}
try { Stop-Transcript | Out-Null } catch { }
