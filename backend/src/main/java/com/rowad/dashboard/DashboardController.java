package com.rowad.dashboard;

import com.rowad.shared.validation.CommandHeaders;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/dashboard")
public class DashboardController {
    private final DashboardService dashboard;

    public DashboardController(DashboardService dashboard) { this.dashboard = dashboard; }

    @GetMapping
    public ResponseEntity<DashboardService.View> read() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dashboard.read());
    }

    @PutMapping("/preferences")
    public ResponseEntity<DashboardService.View> update(
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestBody DashboardService.Selection selection) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(dashboard.update(CommandHeaders.ifMatchVersion(version), selection));
    }
}
