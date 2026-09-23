package com.rowad.identity;

import com.rowad.shared.validation.CommandHeaders;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Protected manager role administration; no permission-catalog mutation route exists. */
@RestController
@RequestMapping("/api/v1/admin")
public final class RoleAdminController {
    private final RoleAdminService roles;

    public RoleAdminController(RoleAdminService roles) { this.roles = roles; }

    @GetMapping("/roles")
    public ResponseEntity<List<RoleAdminService.RoleView>> list() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(roles.list());
    }

    @PostMapping("/roles")
    public ResponseEntity<RoleAdminService.RoleView> create(@RequestBody RoleAdminService.CreateRole body) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(roles.create(body));
    }

    @PutMapping("/roles/{id}")
    public ResponseEntity<RoleAdminService.RoleView> update(@PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestBody RoleAdminService.UpdateRole body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(roles.update(id, CommandHeaders.ifMatchVersion(version), body));
    }

    @DeleteMapping("/roles/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String version) {
        roles.delete(id, CommandHeaders.ifMatchVersion(version));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping("/permissions")
    public ResponseEntity<List<RoleAdminService.PermissionView>> permissions() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(roles.permissions());
    }
}
