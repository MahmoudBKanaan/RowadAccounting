Set-StrictMode -Version Latest

# Read-only assessment. Never scans a customer file or changes Defender settings.
function Get-RowadLocalMalwareAssessment([hashtable]$Facts, [DateTimeOffset]$Now) {
    $issues = [Collections.Generic.List[string]]::new()
    foreach ($key in @('serviceEnabled','antivirusEnabled','realtimeEnabled')) {
        if ($Facts[$key] -ne $true) { $issues.Add("DEFENDER_$($key.ToUpperInvariant())") }
    }
    if ($Facts['runningMode'] -ne 'Normal') { $issues.Add('DEFENDER_NOT_PRIMARY') }
    if ($Facts['sampleConsent'] -ne 2) { $issues.Add('AUTOMATIC_SAMPLE_SUBMISSION_ALLOWED') }
    if ($Facts['mapsReporting'] -ne 0) { $issues.Add('CLOUD_LOOKUP_ENABLED') }
    if ($Facts['scannerSignature'] -ne 'Valid' -or
        [string]$Facts['scannerSigner'] -notmatch '(^|,\s*)O=Microsoft Corporation(,|$)') {
        $issues.Add('SCANNER_PROVENANCE_UNVERIFIED')
    }
    if ([string]::IsNullOrWhiteSpace([string]$Facts['signatureVersion'])) { $issues.Add('SIGNATURE_VERSION_MISSING') }
    $updated = [DateTimeOffset]::MinValue
    if (-not [DateTimeOffset]::TryParse([string]$Facts['signatureUpdatedAtUtc'], [ref]$updated) -or
        $updated -gt $Now.AddMinutes(2) -or ($Now - $updated).TotalHours -gt 48) {
        $issues.Add('SIGNATURE_AGE_INVALID')
    }
    @{state=if($issues.Count){'BLOCKED'}else{'READY_FOR_ISOLATED_SCAN_QUALIFICATION'};
      issues=@($issues.ToArray()); signatureAgeMaximumHours=48;
      customerFilesScanned=$false; cloudUploadRequired=$false;
      malwareDetectionQualification='NOT RUN'; referencedFilePreservationQualification='NOT RUN'}
}
