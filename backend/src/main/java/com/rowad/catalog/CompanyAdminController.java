package com.rowad.catalog;

import com.rowad.shared.validation.CommandHeaders;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Versioned company settings routes; the service checks the live management grant. */
@RestController
@RequestMapping("/api/v1/admin/company")
public class CompanyAdminController {
    private final CompanySettingsService settings;

    public CompanyAdminController(CompanySettingsService settings) { this.settings = settings; }

    @GetMapping
    public ResponseEntity<CompanySettingsService.SettingsView> read() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings.read());
    }

    @PutMapping
    public ResponseEntity<CompanySettingsService.SettingsView> update(
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestBody CompanySettingsService.SettingsInput body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(settings.update(CommandHeaders.ifMatchVersion(version), body));
    }
}
