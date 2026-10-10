[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[a-f0-9]{12,64}$')]
    [string] $ContainerId,
    [Parameter(Mandatory = $true)]
    [ValidateSet('Status', 'Summary', 'Prepare', 'Quiesce', 'Heartbeat', 'Snapshotting', 'Verifying', 'Release', 'Recover')]
    [string] $Operation,
    [hashtable] $Body = @{},
    [ValidateRange(5, 120)]
    [int] $TimeoutSeconds = 90
)

$ErrorActionPreference = 'Stop'
$route = switch ($Operation) {
    'Status' { '' }
    'Summary' { '/summary' }
    'Prepare' { '/prepare' }
    'Quiesce' { '/quiesce' }
    'Heartbeat' { '/heartbeat' }
    'Snapshotting' { '/phase' }
    'Verifying' { '/phase' }
    'Release' { '/release' }
    'Recover' { '/recover' }
}
if ($Operation -in @('Status', 'Summary') -and $Body.Count -ne 0) { throw 'Read-only status does not accept a request body.' }
if ($Operation -eq 'Prepare' -and
    ($Body.Count -ne 1 -or $Body.ownerId -notmatch '^[A-Za-z0-9._-]{1,128}$')) {
    throw 'A bounded maintenance owner ID is required.'
}
if ($Operation -eq 'Recover') {
    if ($Body.Count -ne 2 -or $Body.confirmedNoBackupReader -ne $true -or
        $Body.reason -notmatch '^[A-Z][A-Z0-9_]{2,63}$') {
        throw 'Controlled recovery requires reader proof and a bounded reason code.'
    }
} elseif ($Operation -notin @('Status', 'Summary', 'Prepare')) {
    if ($Body.token -notmatch '^[a-fA-F0-9-]{36}$') { throw 'A maintenance lease token is required.' }
    if ($Operation -eq 'Release') {
        if ($Body.Count -ne 2 -or $Body.confirmedNoBackupReader -ne $true) {
            throw 'The backup reader must be stopped.'
        }
    } elseif ($Body.Count -ne 1) { throw 'Unexpected maintenance control fields.' }
}
if ($Operation -eq 'Snapshotting') { $Body.phase = 'SNAPSHOTTING' }
if ($Operation -eq 'Verifying') { $Body.phase = 'VERIFYING' }

$project = (& docker inspect --format '{{ index .Config.Labels "com.docker.compose.project" }}' $ContainerId | Out-String).Trim()
if ($LASTEXITCODE -ne 0) { throw 'Maintenance target identity could not be inspected.' }
if ($project -ceq 'rowad') {
    . (Join-Path $PSScriptRoot 'common.ps1')
    $null = Assert-RowadInstallationIdentity -Mode Running -AppContainerId $ContainerId
}

# The key is expanded only inside the app container. It never appears in a
# host command line, URL, release file or control response. Docker runs on the
# Windows host; no socket is mounted into the app.
$client = @'
set -euo pipefail
key="${ROWAD_MAINTENANCE_CONTROL_TOKEN:-}"
if [ "${#key}" -lt 32 ]; then
  echo 'Container-local maintenance key is unavailable' >&2
  exit 77
fi
route="$1"
method="$2"
timeout="$3"
url="http://127.0.0.1:8080/internal/maintenance${route}"
if [ "$method" = GET ]; then
  exec curl --silent --show-error --fail-with-body --noproxy '*' \
    --connect-timeout 5 --max-time "$timeout" \
    -H "X-Rowad-Maintenance-Key: $key" "$url"
fi
exec curl --silent --show-error --fail-with-body --noproxy '*' \
  --connect-timeout 5 --max-time "$timeout" \
  -H "X-Rowad-Maintenance-Key: $key" \
  -H 'Content-Type: application/json' --data-binary @- "$url"
'@
$method = if ($Operation -in @('Status', 'Summary')) { 'GET' } else { 'POST' }
if ($method -eq 'GET') {
    $response = & docker exec -i $ContainerId bash -c $client -- $route $method $TimeoutSeconds
} else {
    $json = $Body | ConvertTo-Json -Compress -Depth 4
    $response = $json | & docker exec -i $ContainerId bash -c $client -- $route $method $TimeoutSeconds
}
if ($LASTEXITCODE -ne 0) {
    throw "Container-local maintenance $Operation failed; exit code $LASTEXITCODE."
}
if ($Operation -in @('Release', 'Recover')) { return }
try { return (($response | Out-String).Trim() | ConvertFrom-Json -AsHashtable) }
catch { throw "Container-local maintenance $Operation returned an invalid response." }
