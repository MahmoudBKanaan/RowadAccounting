package com.rowad.operations;

import com.rowad.identity.AuthorizationPolicy;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Minimal authenticated notices for every workstation; no host paths or controls. */
@RestController
@RequestMapping("/api/v1/system/notices")
public final class SystemNoticeController {
    private final AuthorizationPolicy authorization;
    private final MaintenanceService maintenance;
    private final StorageCapacityService storage;
    private final ClockMonitor clock;
    private final HostStatusReader host;

    public SystemNoticeController(AuthorizationPolicy authorization,
            MaintenanceService maintenance, StorageCapacityService storage,
            ClockMonitor clock, HostStatusReader host) {
        this.authorization = authorization;
        this.maintenance = maintenance;
        this.storage = storage;
        this.clock = clock;
        this.host = host;
    }

    public record Notice(boolean maintenanceActive, String storageLevel,
            String storageMessageAr, String clockAnomalyCode,
            String hostStatusAvailability, String hostClockState) {}

    @GetMapping
    public ResponseEntity<Notice> get() {
        authorization.currentActor();
        var phase = maintenance.status();
        var capacity = storage.snapshot();
        var observedClock = clock.observe();
        var hostStatus = host.read();
        String activeClockCode = observedClock.anomalyCode();
        if (hostStatus.current() && "PASSED".equals(hostStatus.clockState())
                && observedClock.anomalyObservedAtUtc() != null
                && hostStatus.checkedAtUtc() != null
                && hostStatus.checkedAtUtc().isAfter(observedClock.anomalyObservedAtUtc())) {
            activeClockCode = "NONE";
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Notice(phase.blocked(), capacity.level().name(),
                        capacity.messageAr(), activeClockCode,
                        hostStatus.availability(), hostStatus.clockState()));
    }
}
