function Get-RowadPrivateIngressProbePaths {
    @('/internal','/internal/maintenance','/internal/maintenance/summary',
      '/actuator','/actuator/health','/actuator/health/readiness','/actuator/env',
      '/api/v1/internal','/api/v1/internal/status','/api/v1/actuator',
      '/api/v1/maintenance','/api/v1/maintenance/status',
      '/api/v1/diagnostics','/api/v1/diagnostics/status','/api/diagnostics',
      '/%69nternal/maintenance','/internal%2fmaintenance','/api/v1/%6Daintenance')
}
function Assert-RowadIngressHttpStatus([string]$Path,[string]$StatusLine) {
    if($Path -eq '/') {
        if($StatusLine -notmatch '^HTTP/1\.[01] (200|302|303|307|308) '){throw 'HTTPS entry did not return the expected web response.'}
    }elseif($Path -in @(Get-RowadPrivateIngressProbePaths)) {
        if($StatusLine -notmatch '^HTTP/1\.[01] 404 '){throw "Private maintenance/diagnostic route was not denied with 404: $Path"}
    }else{throw 'Unknown ingress probe path.'}
}
