package com.rowad.audit;

import com.rowad.shared.api.ApiPage;
import java.time.Instant;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/audit")
public final class UserActionAuditController {
    private final UserActionAuditQuery audit;

    public UserActionAuditController(UserActionAuditQuery audit) { this.audit = audit; }

    @GetMapping
    public ResponseEntity<ApiPage<UserActionAuditQuery.Row>> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) String method,
            @RequestParam(required = false) String outcome,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(audit.list(page, size, actorId, method, outcome, search, from, to));
    }
}
