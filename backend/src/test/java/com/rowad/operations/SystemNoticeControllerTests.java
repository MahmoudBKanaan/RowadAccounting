package com.rowad.operations;

import com.rowad.identity.AuthorizationPolicy;
import java.util.Set;
import java.util.UUID;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SystemNoticeControllerTests {
    private final AuthorizationPolicy authorization = mock(AuthorizationPolicy.class);
    private final MaintenanceService maintenance = mock(MaintenanceService.class);
    private final StorageCapacityService storage = mock(StorageCapacityService.class);
    private final ClockMonitor clock = mock(ClockMonitor.class);
    private final HostStatusReader host = mock(HostStatusReader.class);
    private final SystemNoticeController controller = new SystemNoticeController(
            authorization, maintenance, storage, clock, host);

    @Test void authenticationPrecedesAllStatusProbes() {
        when(authorization.currentActor()).thenThrow(new AccessDeniedException("denied"));
        assertThrows(AccessDeniedException.class, controller::get);
        verifyNoInteractions(maintenance, storage, clock, host);
    }

    @Test void returnsOnlySanitizedActionableStatesWithoutCaching() {
        when(authorization.currentActor()).thenReturn(new AuthorizationPolicy.Actor(
                UUID.randomUUID(), Set.of(), false));
        when(maintenance.status()).thenReturn(new MaintenanceService.Status(
                MaintenancePhase.QUIESCED, true, "private-owner", null, null, 0));
        when(storage.snapshot()).thenReturn(new StorageCapacityService.Snapshot(
                1000, 90, 0, 0, 0, StorageCapacityService.Level.CRITICAL,
                "تجاوز استخدام التخزين ٩٠٪.", 1000, 90));
        when(clock.observe()).thenReturn(new ClockMonitor.Observation(
                null, null, "HOST_CLOCK_BACKWARDS", null, -1000));
        when(host.read()).thenReturn(new HostStatusReader.Status(
                "CURRENT", "BACKWARDS", null, 1000, 90));
        var response = controller.get();
        assertTrue(response.getHeaders().getCacheControl().contains("no-store"));
        assertTrue(response.getBody().maintenanceActive());
        assertEquals("CRITICAL", response.getBody().storageLevel());
        assertEquals("BACKWARDS", response.getBody().hostClockState());
        assertFalse(response.toString().contains("private-owner"));
    }

    @Test void laterPassedHostClockCheckResolvesClientWarningWithoutErasingObservation() {
        when(authorization.currentActor()).thenReturn(new AuthorizationPolicy.Actor(
                UUID.randomUUID(), Set.of(), false));
        when(maintenance.status()).thenReturn(new MaintenanceService.Status(
                MaintenancePhase.IDLE, false, null, null, null, 0));
        when(storage.snapshot()).thenReturn(new StorageCapacityService.Snapshot(
                1000, 900, 0, 0, 0, StorageCapacityService.Level.NORMAL,
                "", 1000, 900));
        Instant anomaly = Instant.parse("2026-09-23T10:00:00Z");
        ClockMonitor.Observation observed = new ClockMonitor.Observation(
                anomaly, anomaly, "HOST_CLOCK_BACKWARDS", anomaly, -1000);
        when(clock.observe()).thenReturn(observed);
        when(host.read()).thenReturn(new HostStatusReader.Status(
                "CURRENT", "PASSED", anomaly.plusSeconds(300), 1000, 900));
        assertEquals("NONE", controller.get().getBody().clockAnomalyCode());
        assertEquals("HOST_CLOCK_BACKWARDS", observed.anomalyCode());
    }
}
