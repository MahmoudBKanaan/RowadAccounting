package com.rowad.identity;

import com.rowad.shared.validation.CommandHeaders;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Protected manager endpoints; the service independently enforces every command. */
@RestController
@RequestMapping("/api/v1/admin")
public final class UserAdminController {
    private final UserAdminService users;
    private final PasswordResetService resets;

    public UserAdminController(UserAdminService users, PasswordResetService resets) {
        this.users = users;
        this.resets = resets;
    }

    @GetMapping("/users")
    public ResponseEntity<UserAdminService.UserPage> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) String search) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(users.list(page, size, search));
    }

    @PostMapping("/users")
    public ResponseEntity<UserAdminService.UserResult> create(
            @RequestBody UserAdminService.CreateUser body) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(users.create(body));
    }

    @PatchMapping("/users/{id}")
    public ResponseEntity<UserAdminService.UserResult> patch(@PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestBody UserAdminService.PatchUser body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(users.patch(id, CommandHeaders.ifMatchVersion(version), body));
    }

    @DeleteMapping("/users/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String version) {
        users.deleteOrDeactivate(id, CommandHeaders.ifMatchVersion(version));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/users/{id}/reset-password")
    public ResponseEntity<PasswordResetService.ResetCredential> reset(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(resets.reset(id));
    }
}
