[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$backend = Join-Path $repo 'backend'
$output = Join-Path $repo 'docs/openapi.yaml'
$jdk = 'C:\RowadBuildTools\temurin-21.0.12.1\jdk-21.0.12.1+1'
$mavenRepo = 'C:\RowadBuildCache\packages\maven-repository'
$classpathFile = 'C:\RowadBuildCache\disposable\rowad-openapi-classpath.txt'
if (-not (Test-Path -LiteralPath (Join-Path $jdk 'bin/java.exe'))) {
    throw 'Pinned Java 21 build tool is missing.'
}
$env:JAVA_HOME = $jdk
$env:Path = "$(Join-Path $jdk 'bin');" + $env:Path
Push-Location $backend
try {
    & .\mvnw.cmd -o -B -ntp "-Dmaven.repo.local=$mavenRepo" -DskipTests compile `
        dependency:build-classpath "-Dmdep.outputFile=$classpathFile"
    if ($LASTEXITCODE -ne 0) { throw 'OpenAPI generator build failed.' }
    $classpath = "target/classes;" + (Get-Content -LiteralPath $classpathFile -Raw).Trim()
    & (Join-Path $jdk 'bin/java.exe') -cp $classpath com.rowad.shared.api.OpenApiCatalog $output
    if ($LASTEXITCODE -ne 0) { throw 'OpenAPI generation failed.' }
} finally { Pop-Location }
Write-Output $output
