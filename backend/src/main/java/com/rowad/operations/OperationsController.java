package com.rowad.operations;

import com.rowad.identity.AuthorizationPolicy;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Manager-only status and finite host backup commands. */
@RestController
@RequestMapping("/api/v1/admin/operations")
public final class OperationsController {
    private final AuthorizationPolicy authorization;
    private final OperationsStatusService status;

    public OperationsController(AuthorizationPolicy authorization, OperationsStatusService status) {
        this.authorization = authorization;
        this.status = status;
    }

    @GetMapping
    public ResponseEntity<OperationsStatusService.Status> get() {
        authorization.requireProtectedManagerGrant(authorization.currentActor(), "operations.read");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(status.read());
    }

    @PostMapping("/backup")
    public ResponseEntity<BackupCommandService.Status> backup() {
        authorization.requireProtectedManagerGrant(authorization.currentActor(), "operations.read");
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                .body(status.requestBackup());
    }

    @PostMapping("/restore-verify")
    public ResponseEntity<BackupCommandService.Status> restoreVerify() {
        authorization.requireProtectedManagerGrant(authorization.currentActor(), "operations.read");
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                .body(status.requestRestoreVerification());
    }

    public record LiveRestoreRequest(String expectedBackupAtUtc) {}

    @PostMapping("/restore-live")
    public ResponseEntity<BackupCommandService.Status> restoreLive(
            @RequestBody LiveRestoreRequest request) {
        authorization.requireProtectedManagerGrant(authorization.currentActor(), "operations.read");
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                .body(status.requestLiveRestore(request.expectedBackupAtUtc()));
    }
}
