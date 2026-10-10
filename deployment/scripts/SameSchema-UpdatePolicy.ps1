function Assert-RowadSameSchemaPair($Current, $Candidate) {
    foreach ($service in @('db','maintenance')) {
        $before = @($Current.images | Where-Object service -eq $service)
        $after = @($Candidate.images | Where-Object service -eq $service)
        if ($before.Count -ne 1 -or $after.Count -ne 1 -or
            $before[0].imageId -cne $after[0].imageId) {
            throw 'Same-schema update cannot replace database or maintenance images.'
        }
    }
    foreach ($pattern in @('backend/src/main/resources/db/migration/*',
        'backend/pom.xml','frontend/package*.json','deployment/compose.yaml')) {
        $before = @($Current.source.files | Where-Object path -like $pattern |
            Sort-Object path | ForEach-Object { $_.path + '|' + $_.sha256 })
        $after = @($Candidate.source.files | Where-Object path -like $pattern |
            Sort-Object path | ForEach-Object { $_.path + '|' + $_.sha256 })
        if ($before.Count -eq 0 -or ($before -join "`n") -cne ($after -join "`n")) {
            throw 'Same-schema update requires identical migrations, dependencies and Compose.'
        }
    }
    foreach ($service in @('app','web')) {
        $image = @($Candidate.images | Where-Object service -eq $service)
        if ($image.Count -ne 1 -or $image[0].imageId -cnotmatch '^sha256:[a-f0-9]{64}$') {
            throw 'Candidate application images are incomplete.'
        }
    }
}

function Invoke-RowadSameSchemaSwitch([scriptblock] $Close, [scriptblock] $Install,
    [scriptblock] $Verify, [scriptblock] $Rollback, [scriptblock] $VerifyRollback,
    [scriptblock] $Open, [scriptblock] $Record) {
    # Record the closed state before Install. Every ambiguous interruption leaves
    # the web stopped and an active marker; a verified prior image may be reopened.
    $closed = $false
    try {
        $closed = $true
        & $Close
        & $Record 'CLOSED'
        & $Install
        & $Verify
        & $Record 'VERIFIED'
        & $Open
        & $Record 'SUCCEEDED'
    } catch {
        $original = $_
        if ($closed) {
            try {
                & $Close
                & $Rollback
                & $VerifyRollback
                & $Record 'ROLLED_BACK_VERIFIED'
                & $Open
                & $Record 'ROLLED_BACK'
            } catch {
                # Attempt containment independently of record publication.
                try { & $Close } catch { }
                try { & $Record 'FAILED_CLOSED' } catch { }
                throw 'Same-schema update failed; access remains closed for operator review.'
            }
        }
        throw $original
    }
}
