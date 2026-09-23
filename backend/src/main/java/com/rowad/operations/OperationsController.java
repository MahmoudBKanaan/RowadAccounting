package com.rowad.operations;

import com.rowad.identity.AuthorizationPolicy;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** One authenticated read-only status route; no host-control routes. */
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
}
