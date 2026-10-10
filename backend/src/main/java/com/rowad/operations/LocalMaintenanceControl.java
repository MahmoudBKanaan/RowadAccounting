package com.rowad.operations;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Host backup client calls this through loopback inside the app container. */
@RestController
@RequestMapping("/internal/maintenance")
public class LocalMaintenanceControl {
    private final MaintenanceService maintenance;
    private final HealthService health;
    private final String configuredSecret;

    public LocalMaintenanceControl(MaintenanceService maintenance, HealthService health,
            @Value("${ROWAD_MAINTENANCE_CONTROL_TOKEN:}") String configuredSecret) {
        this.maintenance = maintenance;
        this.health = health;
        this.configuredSecret = configuredSecret;
    }

    private void authenticate(HttpServletRequest request) {
        String supplied = request.getHeader("X-Rowad-Maintenance-Key");
        Object socket = request.getAttribute(com.rowad.identity.TrustedProxyHeadersFilter.SOCKET_ADDRESS);
        String peer = socket instanceof String value ? value : request.getRemoteAddr();
        if (!loopback(peer) || !loopback(request.getLocalAddr())
                || configuredSecret.length() < 32 || supplied == null
                || !MessageDigest.isEqual(configuredSecret.getBytes(StandardCharsets.UTF_8),
                        supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new AccessDeniedException("قناة الصيانة المحلية غير متاحة لهذا الطلب.");
        }
    }

    private static boolean loopback(String address) {
        if (address == null) return false;
        try { return InetAddress.getByName(address).isLoopbackAddress(); }
        catch (Exception invalid) { return false; }
    }

    public record PrepareRequest(String ownerId) {}
    public record TokenRequest(UUID token) {}
    public record PhaseRequest(UUID token, MaintenancePhase phase) {}
    public record ReleaseRequest(UUID token, boolean confirmedNoBackupReader) {}
    public record RecoveryRequest(boolean confirmedNoBackupReader, String reason) {}
    public record PrepareResponse(UUID token, MaintenanceService.Status status) {}

    @GetMapping
    public MaintenanceService.Status status(HttpServletRequest request) {
        authenticate(request);
        return maintenance.status();
    }

    @GetMapping("/summary")
    public HealthService.OperationsSummary summary(HttpServletRequest request) {
        authenticate(request);
        return health.summary();
    }

    @PostMapping("/prepare")
    public PrepareResponse prepare(HttpServletRequest request, @RequestBody PrepareRequest body) {
        authenticate(request);
        UUID token = maintenance.prepare(body.ownerId());
        return new PrepareResponse(token, maintenance.status());
    }

    @PostMapping("/quiesce")
    public MaintenanceService.Status quiesce(HttpServletRequest request,
            @RequestBody TokenRequest body) {
        authenticate(request);
        return maintenance.quiesce(body.token());
    }

    @PostMapping("/heartbeat")
    public MaintenanceService.Status heartbeat(HttpServletRequest request,
            @RequestBody TokenRequest body) {
        authenticate(request);
        return maintenance.heartbeat(body.token());
    }

    @PostMapping("/phase")
    public MaintenanceService.Status phase(HttpServletRequest request,
            @RequestBody PhaseRequest body) {
        authenticate(request);
        return maintenance.advance(body.token(), body.phase());
    }

    @PostMapping("/release")
    public void release(HttpServletRequest request, @RequestBody ReleaseRequest body) {
        authenticate(request);
        maintenance.release(body.token(), body.confirmedNoBackupReader());
    }

    @PostMapping("/recover")
    public void recover(HttpServletRequest request, @RequestBody RecoveryRequest body) {
        authenticate(request);
        maintenance.controlledRecovery(body.confirmedNoBackupReader(), body.reason());
    }
}
