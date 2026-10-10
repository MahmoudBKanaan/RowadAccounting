package com.rowad.operations;

import com.rowad.identity.AuthorizationPolicy;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationsControllerTests {
    private final AuthorizationPolicy authorization = mock(AuthorizationPolicy.class);
    private final OperationsStatusService status = mock(OperationsStatusService.class);
    private final OperationsController controller = new OperationsController(authorization, status);

    @Test void missingSessionCannotReadAnyProbe() {
        when(authorization.currentActor()).thenThrow(new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException("missing"));
        assertThrows(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class,
                controller::get);
        verifyNoInteractions(status);
    }

    @Test void realProtectedGrantRuleRejectsDelegatedGrantAndManagerWithoutGrant() {
        AuthorizationPolicy policy = new AuthorizationPolicy(mock(org.springframework.jdbc.core.JdbcTemplate.class));
        for (var actor : new AuthorizationPolicy.Actor[]{
                new AuthorizationPolicy.Actor(UUID.randomUUID(), Set.of("operations.read"), false),
                new AuthorizationPolicy.Actor(UUID.randomUUID(), Set.of(), true)}) {
            assertThrows(AccessDeniedException.class, () -> policy.requireProtectedManagerGrant(actor, "operations.read"));
        }
        assertDoesNotThrow(() -> policy.requireProtectedManagerGrant(
                new AuthorizationPolicy.Actor(UUID.randomUUID(), Set.of("operations.read"), true), "operations.read"));
    }

    @Test void deniesBeforeAnyHostOrDatabaseProbe() {
        AuthorizationPolicy.Actor actor = new AuthorizationPolicy.Actor(UUID.randomUUID(),
                Set.of("operations.read"), false);
        when(authorization.currentActor()).thenReturn(actor);
        doThrow(new AccessDeniedException("denied")).when(authorization)
                .requireProtectedManagerGrant(actor, "operations.read");
        assertThrows(AccessDeniedException.class, controller::get);
        verifyNoInteractions(status);
    }

    @Test void readOnlyResponseCannotBeCached() {
        AuthorizationPolicy.Actor actor = new AuthorizationPolicy.Actor(UUID.randomUUID(),
                Set.of("operations.read"), true);
        when(authorization.currentActor()).thenReturn(actor);
        var response = controller.get();
        assertTrue(response.getHeaders().getCacheControl().contains("no-store"));
        verify(status).read();
    }

    @Test void commandsRequireProtectedManagerBeforeQueuing() {
        AuthorizationPolicy.Actor actor = new AuthorizationPolicy.Actor(UUID.randomUUID(),
                Set.of("operations.read"), false);
        when(authorization.currentActor()).thenReturn(actor);
        doThrow(new AccessDeniedException("denied")).when(authorization)
                .requireProtectedManagerGrant(actor, "operations.read");
        assertThrows(AccessDeniedException.class, controller::backup);
        assertThrows(AccessDeniedException.class, controller::restoreVerify);
        verifyNoInteractions(status);
    }

    @Test void acceptedCommandsReturnRequestIdentityWithoutCaching() {
        AuthorizationPolicy.Actor actor = new AuthorizationPolicy.Actor(UUID.randomUUID(),
                Set.of("operations.read"), true);
        when(authorization.currentActor()).thenReturn(actor);
        var backup = new BackupCommandService.Status("CURRENT", UUID.randomUUID().toString(),
                "BACKUP", "QUEUED", java.time.Instant.parse("2026-09-27T12:00:00Z"));
        var restore = new BackupCommandService.Status("CURRENT", UUID.randomUUID().toString(),
                "RESTORE_VERIFY", "QUEUED", java.time.Instant.parse("2026-09-27T12:01:00Z"));
        when(status.requestBackup()).thenReturn(backup);
        when(status.requestRestoreVerification()).thenReturn(restore);

        var backupResponse = controller.backup();
        var restoreResponse = controller.restoreVerify();

        assertEquals(HttpStatus.ACCEPTED, backupResponse.getStatusCode());
        assertEquals(HttpStatus.ACCEPTED, restoreResponse.getStatusCode());
        assertEquals(backup, backupResponse.getBody());
        assertEquals(restore, restoreResponse.getBody());
        assertTrue(backupResponse.getHeaders().getCacheControl().contains("no-store"));
        assertTrue(restoreResponse.getHeaders().getCacheControl().contains("no-store"));
        verify(authorization, times(2)).requireProtectedManagerGrant(actor, "operations.read");
        verify(status).requestBackup();
        verify(status).requestRestoreVerification();
    }
}
