[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)] [string] $ConfigPath,
    [switch] $DisposableShapeProbe,
    [switch] $RecoveryAccessHeld
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'common.ps1')
function Stop-Ar([string] $message) { throw "ROWAD_START:$message" }
function Assert-Path([string] $path, [string] $label) {
    if (-not [IO.Path]::IsPathFullyQualified($path) -or $path -notmatch '^[A-Za-z]:\\' -or
        $path -match '(?i)(onedrive|dropbox|google drive|icloud|\\\\)') {
        Stop-Ar "$label يجب أن يكون مساراً محلياً مطلقاً خارج المزامنة السحابية."
    }
    $full = [IO.Path]::GetFullPath($path).TrimEnd('\')
    $cursor = $full
    while ($cursor -and (Test-Path -LiteralPath $cursor)) {
        if ((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            Stop-Ar "$label يمر عبر رابط ملفات؛ راجع موضعه المحمي."
        }
        $parent = Split-Path -Parent $cursor
        if (-not $parent -or $parent -eq $cursor) { break }
        $cursor = $parent
    }
    return $full
}
function Assert-Protected([string] $path, [string] $label) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { Stop-Ar "$label غير موجود؛ راجع التثبيت المحمي." }
    $allowed = @([Security.Principal.WindowsIdentity]::GetCurrent().Name,
        'NT AUTHORITY\SYSTEM', 'BUILTIN\Administrators')
    foreach ($rule in (Get-Acl -LiteralPath $path).Access) {
        if ($rule.IdentityReference.Value -notin $allowed) {
            Stop-Ar "$label غير محمي من حسابات Windows العادية."
        }
    }
}
function Invoke-Docker([string[]] $arguments, [string] $message) {
    $output = & docker @arguments 2>$null
    if ($LASTEXITCODE -ne 0) { Stop-Ar $message }
    return $output
}
function Assert-Certificate([string] $certFile, [string] $keyFile, [string] $caFile,
        [string] $ip, [bool] $requireCa) {
    foreach ($path in @($certFile,$keyFile)) {
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
            Stop-Ar 'ملف شهادة HTTPS أو مفتاح الخادم مفقود؛ لا تبدأ الخدمة.'
        }
    }
    if ($requireCa -and -not (Test-Path -LiteralPath $caFile -PathType Leaf)) {
        Stop-Ar 'شهادة CA المحلية العامة مفقودة؛ راجع إصدار الشهادة.'
    }
    try {
        $leaf = [Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPemFile($certFile, $keyFile)
        try {
            $now = [DateTime]::UtcNow
            $requiredDays = if ($requireCa) { 30 } else { 0 }
            if ($leaf.NotBefore.ToUniversalTime() -gt $now -or
                $leaf.NotAfter.ToUniversalTime() -le $now.AddDays($requiredDays)) {
                Stop-Ar 'شهادة HTTPS غير صالحة زمنياً أو قاربت انتهاءها؛ جدّدها قبل البدء.'
            }
            $san = @($leaf.Extensions | Where-Object { $_.Oid.Value -eq '2.5.29.17' })
            $ipPattern = '(?<![0-9.])' + [regex]::Escape($ip) + '(?![0-9.])'
            if ($san.Count -ne 1 -or $san[0].Format($false) -notmatch $ipPattern) {
                Stop-Ar 'شهادة HTTPS لا تتضمن عنوان الخادم المعتمد؛ راجع SAN.'
            }
            if ($requireCa) {
                $ca = [Security.Cryptography.X509Certificates.X509Certificate2]::new($caFile)
                try {
                    $chain = [Security.Cryptography.X509Certificates.X509Chain]::new()
                    try {
                        $chain.ChainPolicy.TrustMode = [Security.Cryptography.X509Certificates.X509ChainTrustMode]::CustomRootTrust
                        [void]$chain.ChainPolicy.CustomTrustStore.Add($ca)
                        $chain.ChainPolicy.RevocationMode = [Security.Cryptography.X509Certificates.X509RevocationMode]::NoCheck
                        if (-not $chain.Build($leaf)) { Stop-Ar 'سلسلة شهادة HTTPS لا تطابق CA المحلية المعتمدة.' }
                    } finally { $chain.Dispose() }
                } finally { $ca.Dispose() }
            }
        } finally { $leaf.Dispose() }
    } catch {
        if ($_.Exception.Message.StartsWith('ROWAD_START:')) { throw }
        Stop-Ar 'تعذّر التحقق من شهادة HTTPS ومفتاحها؛ راجع الملفات المحمية.'
    }
}
function Get-ServiceId([string] $service) {
    $value = (Invoke-Docker -arguments (@('compose') + $composeArgs + @('ps','-q',$service)) -message "تعذّر تحديد حاوية $service؛ راجع Docker وملف Compose.") | Out-String
    $id = $value.Trim()
    if ($id -notmatch '^[a-f0-9]{12,64}$') { Stop-Ar "حاوية $service غير موجودة بعد البدء؛ راجع سجلاتها." }
    return $id
}
function Assert-Healthy([string] $id, [string] $label) {
    $state = ((Invoke-Docker -arguments @('inspect','--format','{{.State.Status}}|{{if .State.Health}}{{.State.Health.Status}}{{end}}', $id) -message "تعذّر فحص حالة $label.") | Out-String).Trim()
    if ($state -ne 'running|healthy') { Stop-Ar "$label غير جاهزة ($state)؛ راجع سجلاتها المحلية." }
}

$restoreStartMutex = $null
try {
    if (-not $DisposableShapeProbe) {
        $restoreStartMutex = Enter-RowadMaintenanceMutex
        $accessDirectory = 'C:\RowadData\status\access-gate'
        New-RowadProtectedDirectory $accessDirectory
        $gate = Join-Path $accessDirectory 'access.closed'
        if ($RecoveryAccessHeld) {
            Assert-RowadProtectedFile $gate
        } elseif (Test-Path -LiteralPath $gate) {
            Stop-Ar 'Recovery access remains closed; complete the recorded recovery acceptance first.'
        }
        if (Test-Path -LiteralPath 'C:\RowadData\status\restore-active.json' -PathType Leaf) {
            Stop-Ar 'تحضير استعادة نشط؛ لا تبدأ كاتب التطبيق حتى يراجع المشغل قرار الاستعادة أو الإلغاء المحمي.'
        }
    }
    if ($PSVersionTable.PSVersion.Major -lt 7 -or -not [Environment]::Is64BitOperatingSystem) {
        Stop-Ar 'يلزم Windows x64 وPowerShell 7 لحساب الاستضافة.'
    }
    if ($DisposableShapeProbe) {
        $configFull = [IO.Path]::GetFullPath($ConfigPath)
        if (-not (Test-Path -LiteralPath $configFull -PathType Leaf)) { Stop-Ar 'ملف اختبار البدء غير موجود.' }
    } else {
        $configFull = Assert-Path $ConfigPath 'ملف إعداد البدء'
        Assert-Protected $configFull 'ملف إعداد البدء'
    }
    $config = Get-Content -LiteralPath $configFull -Raw | ConvertFrom-Json -AsHashtable

    # The engine is checked before any Compose/image mutation. Never start or
    # download Docker Desktop from this wrapper.
    $engine = (Invoke-Docker -arguments @('info','--format','{{.OSType}}/{{.Architecture}}') -message 'محرك Docker غير متاح؛ سجّل الدخول إلى حساب الاستضافة وشغّل Docker Desktop ثم أعد المحاولة.' | Out-String).Trim()
    if ($engine -notin @('linux/x86_64','linux/amd64')) {
        Stop-Ar 'محرك Docker ليس Linux amd64؛ اختر Linux containers قبل البدء.'
    }
    Invoke-Docker -arguments @('compose','version','--short') -message 'Docker Compose غير متاح؛ راجع تثبيت Docker Desktop.' | Out-Null

    if ($DisposableShapeProbe) {
        $shapeRoot = 'C:\RowadBuildCache\disposable\18-08-production-shape'
        if ((Assert-Path ([string]$config.disposableRoot) 'جذر الاختبار') -ne $shapeRoot -or
            (Get-Content -LiteralPath (Join-Path $shapeRoot '.rowad-production-shape') -Raw).Trim() -ne
                'ROWAD_DISPOSABLE_SHAPE_V1') { Stop-Ar 'اختبار البدء يتطلب نسخة 18.08 القابلة للإتلاف فقط.' }
        $compose = Assert-Path ([string]$config.composePath) 'Compose التجريبي'
        $envFile = Assert-Path ([string]$config.envPath) 'إعداد Compose التجريبي'
        if ($compose -ne (Join-Path $shapeRoot 'compose.yaml') -or
            $envFile -ne (Join-Path $shapeRoot '.env') -or
            $config.expectedProject -ne 'rowad-shape' -or
            $config.expectedVolume -ne 'rowad_shape_pgdata') {
            Stop-Ar 'مسارات أو مشروع اختبار البدء ليست النسخة القابلة للإتلاف المعتمدة.'
        }
        $expectedImages = $config.expectedImages
        $databaseName = 'rowad_shape'
        $expectedVersion = [string]$config.expectedSchemaVersion
        $certRoot = Join-Path $shapeRoot 'secrets\tls-server'
        $caFile = ''
        $ip = '127.0.0.1'
        $waitSeconds = if ($config.waitSeconds) { [int]$config.waitSeconds } else { 120 }
        if ($waitSeconds -lt 20 -or $waitSeconds -gt 180) { Stop-Ar 'مهلة اختبار البدء خارج النطاق.' }
    } else {
        $allowedKeys = @('bundlePath','approvedManifestSha256','hostDataRoot','desktopBackupRoot',
            'reservedIp','httpsPort','caCertificatePath','managerUsername','managerDisplayName','minimumFreeGiB')
        foreach ($key in $config.Keys) { if ($key -notin $allowedKeys) { Stop-Ar 'ملف الإعداد يحوي حقلاً غير معروف؛ راجع نسخة setup المعتمدة.' } }
        if ($config.hostDataRoot -ne 'C:\RowadData' -or $config.reservedIp -ne '192.168.1.3' -or
            [int]$config.httpsPort -ne 443) { Stop-Ar 'إعداد المضيف لا يطابق العنوان والمسار المعتمدين.' }
        $bundle = Assert-Path ([string]$config.bundlePath) 'حزمة الإصدار'
        $bundledStart = Join-Path $bundle 'inventory\deployment\scripts\start.ps1'
        if (([IO.Path]::GetFullPath($PSCommandPath)) -ne ([IO.Path]::GetFullPath($bundledStart))) {
            Stop-Ar 'شغّل start.ps1 من حزمة الإصدار المعتمدة فقط.'
        }
        $manifestPath = Join-Path $bundle 'manifest.json'
        if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { Stop-Ar 'حزمة الإصدار المعتمدة مفقودة.' }
        $manifestSha = (Get-FileHash -LiteralPath $manifestPath -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($manifestSha -ne ([string]$config.approvedManifestSha256).ToLowerInvariant()) {
            Stop-Ar 'بصمة manifest لا تطابق الاعتماد المستقل؛ أوقف البدء.'
        }
        $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json -AsHashtable
        if ($manifest.status -ne 'FINAL_PENDING_APPROVAL' -or @($manifest.missingFinal).Count -ne 0) {
            Stop-Ar 'الحزمة ليست إصداراً نهائياً قابلاً للتثبيت.'
        }
        foreach ($relative in @('inventory/deployment/scripts/start.ps1',
            'inventory/deployment/scripts/common.ps1',
            'inventory/deployment/scripts/Invoke-LocalMaintenanceControl.ps1',
            'inventory/deployment/compose.yaml')) {
            $artifact = @($manifest.artifacts | Where-Object { $_.path -eq $relative })
            $candidate = Join-Path $bundle ($relative.Replace('/', '\'))
            if ($artifact.Count -ne 1 -or -not (Test-Path -LiteralPath $candidate -PathType Leaf) -or
                (Get-FileHash -LiteralPath $candidate -Algorithm SHA256).Hash.ToLowerInvariant() -ne $artifact[0].sha256) {
                Stop-Ar 'ملف تحكم في الإصدار تغيّر عن بصمة الحزمة المعتمدة.'
            }
        }
        $markerPath = 'C:\RowadData\config\installation.json'
        Assert-Protected $markerPath 'سجل التثبيت'
        $marker = Get-Content -LiteralPath $markerPath -Raw | ConvertFrom-Json -AsHashtable
        if ($marker.releaseManifestSha256 -ne $manifestSha -or
            $marker.releaseId -ne $manifest.releaseId -or
            $marker.reservedIp -ne $config.reservedIp -or
            $marker.hostDataRoot -ne 'C:\RowadData') {
            Stop-Ar 'سجل التثبيت لا يطابق الحزمة؛ لا تبدأ إصداراً مختلفاً أو استعادة جزئية.'
        }
        $compose = 'C:\RowadData\config\release\compose.yaml'
        $envFile = 'C:\RowadData\config\release\production.env'
        Assert-Protected $compose 'Compose المثبت'
        Assert-Protected $envFile 'إعداد Compose المحمي'
        $sourceCompose = Join-Path $bundle 'inventory\deployment\compose.yaml'
        if (-not (Test-Path -LiteralPath $sourceCompose -PathType Leaf) -or
            (Get-FileHash -LiteralPath $compose -Algorithm SHA256).Hash -ne
                (Get-FileHash -LiteralPath $sourceCompose -Algorithm SHA256).Hash) {
            Stop-Ar 'ملف Compose المثبت تغيّر عن الحزمة المعتمدة.'
        }
        $expectedImages = @{}
        foreach ($image in $manifest.images) {
            if ($image.service -in @('db','app','web')) { $expectedImages[$image.service] = $image.imageId }
        }
        $databaseName = 'rowad'
        $expectedVersion = [string]$marker.schemaVersion
        $certRoot = 'C:\RowadData\secrets\tls-server'
        $caFile = Assert-Path ([string]$config.caCertificatePath) 'شهادة CA'
        $ip = '192.168.1.3'
        $waitSeconds = 180
        if ($config.approvedManifestSha256 -notmatch '^[a-fA-F0-9]{64}$' -or
            $expectedVersion -notmatch '^[0-9]+([._][0-9]+)*$' -or
            @($expectedImages.Keys).Count -ne 3) {
            Stop-Ar 'جرد الإصدار أو نسخة المخطط غير مكتملة.'
        }
    }
    $expectedImages['db-volume-init'] = $expectedImages.db
    foreach ($path in @($compose,$envFile)) {
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { Stop-Ar 'ملف Compose أو إعداداته غير موجود؛ أعد فحص التثبيت.' }
    }
    Assert-Certificate (Join-Path $certRoot 'fullchain.pem') (Join-Path $certRoot 'privkey.pem') `
        $caFile $ip (-not $DisposableShapeProbe)

    $composeArgs = @('-p', $(if ($DisposableShapeProbe) { 'rowad-shape' } else { 'rowad' }), '--env-file', $envFile, '-f', $compose)
    $renderedText = (Invoke-Docker -arguments (@('compose') + $composeArgs + @('config','--no-env-resolution','--format','json')) -message 'إعداد Compose غير صالح؛ افحص ملف production.env والملفات المركبة.' | Out-String)
    $rendered = $renderedText | ConvertFrom-Json -AsHashtable
    if (-not $DisposableShapeProbe) {
        try {
            Assert-RowadHostPersistenceModel -Model $rendered
            Assert-RowadHostPersistenceFiles
            $null = Assert-RowadDockerStorageOutsideSync
        } catch { Stop-Ar 'مسارات الملفات المحمية أو صلاحياتها لا تطابق التثبيت؛ أوقف البدء وراجع التخزين دون إنشاء بدائل فارغة.' }
    }
    if ($rendered.name -ne $(if ($DisposableShapeProbe) { 'rowad-shape' } else { 'rowad' })) {
        Stop-Ar 'اسم مشروع Compose لا يطابق التثبيت المتوقع.'
    }
    $expectedPort = if ($DisposableShapeProbe) { '18443' } else { '443' }
    $ports = @($rendered.services.web.ports)
    if ($ports.Count -ne 1 -or [string]$ports[0].host_ip -ne $ip -or
        [string]$ports[0].published -ne $expectedPort -or
        $rendered.services.app.ContainsKey('ports') -or
        $rendered.services.db.ContainsKey('ports')) {
        Stop-Ar 'منافذ Compose لا تطابق مدخل HTTPS المحلي الوحيد المعتمد.'
    }
    foreach ($service in @('db','db-volume-init','app','web')) {
        $definition = $rendered.services[$service]
        if (-not $definition -or $definition.ContainsKey('build') -or $definition.pull_policy -ne 'never') {
            Stop-Ar "خدمة $service تسمح ببناء/سحب غير معتمد؛ أوقف البدء."
        }
        $inspect = (Invoke-Docker -arguments @('image','inspect',[string]$definition.image,'--format','{{.Id}}|{{.Os}}/{{.Architecture}}') -message "صورة $service المحلية مفقودة أو غير معتمدة؛ لا تسحبها وقت التشغيل." | Out-String).Trim()
        if ($inspect -ne "$($expectedImages[$service])|linux/amd64") {
            Stop-Ar "صورة $service لا تطابق جرد الإصدار؛ أوقف البدء."
        }
    }
    $volumeName = if ($DisposableShapeProbe) { 'rowad_shape_pgdata' } else { 'rowad_pgdata' }
    try { Assert-RowadPostgresVolumeModel -Model $rendered -VolumeName $volumeName }
    catch { Stop-Ar 'إعداد حجم قاعدة البيانات الخارجي غير معتمد؛ أوقف البدء ولا تنشئ قاعدة فارغة.' }
    $dbDataMount = @($rendered.services.db.volumes | Where-Object { $_.target -eq '/var/lib/postgresql/data' })
    if ($dbDataMount.Count -ne 1 -or $dbDataMount[0].type -ne 'volume' -or
        $dbDataMount[0].source -ne $volumeName) {
        Stop-Ar 'ربط بيانات قاعدة البيانات لا يشير إلى الحجم المعتمد؛ أوقف البدء.'
    }
    $volume = (Invoke-Docker -arguments @('volume','inspect',$volumeName,'--format','{{.Name}}') -message 'حجم قاعدة البيانات غير موجود؛ لا تنشئ حجماً فارغاً بدلاً من بيانات العمل.' | Out-String).Trim()
    if ($volume -ne $volumeName) { Stop-Ar 'حجم قاعدة البيانات لا يطابق التثبيت المعتمد.' }
    if (-not $DisposableShapeProbe) {
        try { $null = Assert-RowadInstallationIdentity -Mode Storage }
        catch { Stop-Ar 'هوية التثبيت أو الإصدار أو حجم PostgreSQL لا تطابق السجل المحمي؛ أوقف البدء وراجع الاستعادة دون إنشاء قاعدة فارغة.' }
    }

    Write-Output 'بدء قاعدة البيانات من الصورة المحلية والتحقق من صحتها...'
    Invoke-Docker -arguments (@('compose') + $composeArgs + @('up','-d','--no-build','--pull','never',
        '--wait','--wait-timeout',[string]$waitSeconds,'db')) -message 'قاعدة البيانات لم تصبح جاهزة؛ افحص Docker والحجم وسجلات db، ولا تعلن نجاح البدء.' | Out-Null
    $dbId = Get-ServiceId 'db'
    Assert-Healthy $dbId 'قاعدة البيانات'
    if (-not $DisposableShapeProbe) {
        try { $null = Assert-RowadInstallationIdentity -Mode Running }
        catch { Stop-Ar 'هوية قاعدة rowad أو مخططها لا تطابق التثبيت؛ يبقى التطبيق متوقفاً حتى مراجعة الاستعادة.' }
    }

    Write-Output 'بدء التطبيق والتحقق من الترحيلات وحالة الأعمال...'
    Invoke-Docker -arguments (@('compose') + $composeArgs + @('up','-d','--no-build','--pull','never','app')) -message 'تعذّر بدء التطبيق من صورته المحلية؛ راجع سجلات app.' | Out-Null
    $appId = Get-ServiceId 'app'
    $control = Join-Path $PSScriptRoot 'Invoke-LocalMaintenanceControl.ps1'
    if (-not (Test-Path -LiteralPath $control -PathType Leaf)) {
        Stop-Ar 'عميل حالة الصيانة المحلي مفقود من الحزمة.'
    }
    $summary = $null
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($waitSeconds)
    do {
        $state = ((Invoke-Docker -arguments @('inspect','--format','{{.State.Status}}',$appId) -message 'تعذّر فحص حاوية التطبيق.' | Out-String).Trim())
        if ($state -ne 'running') { Stop-Ar 'توقف التطبيق أثناء البدء؛ راجع سجل app المحلي.' }
        try { $summary = & $control -ContainerId $appId -Operation Summary -TimeoutSeconds 6 2>$null }
        catch { $summary = $null }
        if ($summary) {
            if ($summary.maintenanceBlocked -eq $true -or $summary.maintenancePhase -ne 'IDLE') {
                Stop-Ar "حاجز صيانة/استعادة نشط ($($summary.maintenancePhase))؛ أبقه كما هو وراجع مشغّل النسخ قبل فتح الأعمال."
            }
            if ($summary.database -eq 'UP' -and $summary.migrations -eq 'UP' -and
                $summary.businessReadiness -eq 'UP') { break }
        }
        Start-Sleep -Seconds 3
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    if (-not $summary -or $summary.database -ne 'UP' -or $summary.migrations -ne 'UP' -or
        $summary.businessReadiness -ne 'UP') {
        Stop-Ar 'التطبيق لم يؤكد قاعدة البيانات والترحيلات وجاهزية الأعمال؛ راجع سجل app ولا تعاود عملية مالية.'
    }
    do {
        $appHealth = ((Invoke-Docker -arguments @('inspect','--format',
            '{{.State.Status}}|{{if .State.Health}}{{.State.Health.Status}}{{end}}',$appId) -message 'تعذّر فحص صحة التطبيق.' | Out-String).Trim())
        if ($appHealth -eq 'running|healthy') { break }
        if ($appHealth -notmatch '^running\|') { Stop-Ar 'توقف التطبيق بعد فحص الجاهزية؛ راجع سجله المحلي.' }
        Start-Sleep -Seconds 2
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    Assert-Healthy $appId 'التطبيق'
    $schema = ((Invoke-Docker -arguments @('exec',$dbId,'psql','-X','-U','postgres','-d',$databaseName,
        '-Atqc','SELECT version FROM flyway_schema_history WHERE success=true ORDER BY installed_rank DESC LIMIT 1') -message 'تعذّر قراءة نسخة ترحيلات قاعدة البيانات.' | Out-String).Trim())
    $failed = ((Invoke-Docker -arguments @('exec',$dbId,'psql','-X','-U','postgres','-d',$databaseName,
        '-Atqc','SELECT count(*) FROM flyway_schema_history WHERE success=false') -message 'تعذّر التحقق من فشل الترحيلات.' | Out-String).Trim())
    if ($schema -ne $expectedVersion -or $failed -ne '0') {
        Stop-Ar 'نسخة قاعدة البيانات لا تطابق الإصدار المثبت أو توجد ترحيلات فاشلة؛ لا تفتح الواجهة.'
    }

    Write-Output 'بدء HTTPS المحلي والتحقق من صحة خدمة الويب...'
    Invoke-Docker -arguments (@('compose') + $composeArgs + @('up','-d','--no-build','--pull','never',
        '--wait','--wait-timeout',[string]$waitSeconds,'web')) -message 'خدمة HTTPS لم تصبح جاهزة؛ افحص الشهادة وسجلات web والربط المحلي.' | Out-Null
    $webId = Get-ServiceId 'web'
    Assert-Healthy $webId 'خدمة HTTPS'
    $url = if ($DisposableShapeProbe) { 'https://127.0.0.1:18443/' } else { "https://$ip/" }
    try {
        $page = Invoke-WebRequest -Uri $url -NoProxy -SkipCertificateCheck -SkipHttpErrorCheck -TimeoutSec 10
        if ($page.StatusCode -ne $(if ($RecoveryAccessHeld) { 503 } else { 200 })) { Stop-Ar 'مدخل HTTPS المحلي لم يُرجع الصفحة بنجاح؛ افحص الربط والشهادة.' }
    } catch {
        if ($_.Exception.Message.StartsWith('ROWAD_START:')) { throw }
        Stop-Ar 'مدخل HTTPS المحلي غير متاح من المضيف؛ افحص الربط والشهادة وweb.'
    }
    try { $finalSummary = & $control -ContainerId $appId -Operation Summary -TimeoutSeconds 6 2>$null }
    catch { Stop-Ar 'تعذّر إعادة فحص حاجز الصيانة وجاهزية الأعمال بعد بدء HTTPS.' }
    if (-not $finalSummary -or $finalSummary.businessReadiness -ne 'UP' -or
        $finalSummary.maintenanceBlocked -eq $true -or $finalSummary.maintenancePhase -ne 'IDLE') {
        Stop-Ar 'تغيّرت جاهزية الأعمال أو بدأ حاجز صيانة أثناء البدء؛ لا تعلن النجاح.'
    }
    if ($RecoveryAccessHeld) {
        Write-Output 'Recovery startup acceptance passed with HTTPS business access still closed.'
        return
    }
    Write-Output "جاهز: $url — قاعدة البيانات والترحيلات والأعمال وHTTPS سليمة. لم يُغيّر حاجز الصيانة."
} catch {
    $message = $_.Exception.Message
    if ($message.StartsWith('ROWAD_START:')) {
        [Console]::Error.WriteLine('فشل بدء رواد: ' + $message.Substring(12))
    } else {
        [Console]::Error.WriteLine('فشل بدء رواد: خطأ محلي غير متوقع؛ راجع سجلات المشغّل المحمية دون نشر الأسرار.')
    }
    exit 1
} finally {
    Exit-RowadMaintenanceMutex $restoreStartMutex
}
