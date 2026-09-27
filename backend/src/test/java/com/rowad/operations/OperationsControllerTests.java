package com.rowad.operations;

import com.rowad.identity.AuthorizationPolicy;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationsControllerTests {
    private final AuthorizationPolicy authorization = mock(AuthorizationPolicy.class);
    private final OperationsStatusService status = mock(OperationsStatusService.class);
    private final OperationsController controller = new OperationsController(authorization, status);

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
}
