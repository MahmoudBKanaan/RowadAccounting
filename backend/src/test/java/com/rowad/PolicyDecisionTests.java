package com.rowad;

import com.rowad.identity.AuthorizationPolicy.Actor;
import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.PolicyDecision;
import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderPolicy;
import com.rowad.orders.OrderStatus;
import com.rowad.tasks.TaskPolicy;
import com.rowad.tasks.TaskStatus;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PolicyDecisionTests {
    private final OrderPolicy orders = new OrderPolicy(
            org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class));
    private final TaskPolicy tasks = new TaskPolicy();
    private final UUID creator = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    private Actor actor(UUID id, String... grants) { return new Actor(id, Set.of(grants), false); }

    @Test
    void copiedProtectedGrantsNeverReplaceManagerMembership() {
        AuthorizationPolicy policy = new AuthorizationPolicy(null);
        Actor copied = actor(creator, "refunds.confirm", "users.manage", "roles.manage");
        assertThrows(AccessDeniedException.class, () -> policy.requireRefundConfirmation(copied));
        assertThrows(AccessDeniedException.class,
                () -> policy.requireProtectedManagerGrant(copied, "users.manage"));
        assertThrows(AccessDeniedException.class,
                () -> policy.requireProtectedManagerGrant(copied, "roles.manage"));
        assertThrows(AccessDeniedException.class,
                () -> policy.requireRefundConfirmation(new Actor(creator, Set.of(), true)));
        policy.requireRefundConfirmation(new Actor(creator, Set.of("refunds.confirm"), true));
    }

    @Test
    void sessionPrincipalSurvivesPersistenceRoundTrip() throws Exception {
        var principal = new com.rowad.identity.SessionActor(creator, 9);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream output = new ObjectOutputStream(bytes)) {
            output.writeObject(principal);
        }
        try (ObjectInputStream input = new ObjectInputStream(
                new ByteArrayInputStream(bytes.toByteArray()))) {
            assertEquals(principal, input.readObject());
        }
    }

    @Test
    void ownGrantNeverEditsAnotherCreatorsOrderAndManagerUnionNeverBypassesInvoice() {
        Actor multiRole = actor(creator, "orders.update.own", "orders.delete.own",
                "orders.read.all", "payments.confirm", "refunds.confirm");
        OrderPolicy.Facts draft = new OrderPolicy.Facts(UUID.randomUUID(), creator,
                OrderStatus.PENDING_PAYMENT, null, 4);
        assertTrue(orders.decide(multiRole, draft, OrderPolicy.Action.UPDATE, 4).permitted());
        assertEquals(Set.of("UPDATE", "DELETE"), orders.availableActions(multiRole, draft)
                .stream().map(PolicyDecision::name).collect(java.util.stream.Collectors.toSet()));
        assertThrows(AccessDeniedException.class, () -> orders.require(actor(other, "orders.update.own"),
                draft, OrderPolicy.Action.UPDATE, 4));
        OrderPolicy.Facts issued = new OrderPolicy.Facts(draft.id(), creator,
                OrderStatus.PENDING_PAYMENT, UUID.randomUUID(), 4);
        assertFalse(orders.decide(multiRole, issued, OrderPolicy.Action.UPDATE, 4).permitted());
        assertThrows(BusinessRuleException.class, () -> orders.require(multiRole, issued,
                OrderPolicy.Action.UPDATE, 4));
        OrderPolicy.Facts paid = new OrderPolicy.Facts(draft.id(), creator, OrderStatus.PAID, null, 4);
        assertFalse(orders.decide(multiRole, paid, OrderPolicy.Action.DELETE, 4).permitted());
        BusinessRuleException stale = assertThrows(BusinessRuleException.class,
                () -> orders.require(multiRole, draft, OrderPolicy.Action.UPDATE, 3));
        assertEquals("CONFLICT", stale.status().name());
    }

    @Test
    void listActionHintsRespectLinkedProductionLines() {
        Actor owner = actor(creator, "orders.update.own", "orders.delete.own");
        OrderPolicy.Facts draft = new OrderPolicy.Facts(UUID.randomUUID(), creator,
                OrderStatus.PENDING_PAYMENT, null, 1);
        assertTrue(orders.availableActions(owner, draft, false).stream()
                .allMatch(PolicyDecision::permitted));
        assertTrue(orders.availableActions(owner, draft, true).stream()
                .noneMatch(PolicyDecision::permitted));
        var jdbc = org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var snapshotPolicy = new OrderPolicy(jdbc);
        assertTrue(snapshotPolicy.availableActions(owner, draft, false, false).stream()
                .allMatch(PolicyDecision::permitted));
        assertTrue(snapshotPolicy.availableActions(owner, draft, false, true).stream()
                .filter(decision -> decision.name().equals("DELETE"))
                .noneMatch(PolicyDecision::permitted));
        assertTrue(snapshotPolicy.availableActions(owner, draft, false, true).stream()
                .filter(decision -> decision.name().equals("UPDATE"))
                .allMatch(PolicyDecision::permitted));
        org.mockito.Mockito.verifyNoInteractions(jdbc);
    }

    @Test
    void technicianCannotTakeOverOrEditStartedTaskEvenWithAllGrants() {
        Actor superGranted = actor(creator, "tasks.update.own", "tasks.delete.own",
                "tasks.start", "tasks.complete.assigned", "tasks.fail.assigned", "tasks.read.all");
        TaskPolicy.Facts created = new TaskPolicy.Facts(UUID.randomUUID(), creator,
                TaskStatus.CREATED, null, 0);
        assertTrue(tasks.decide(superGranted, created, TaskPolicy.Action.UPDATE, 0).permitted());
        assertTrue(tasks.decide(superGranted, created, TaskPolicy.Action.START, 0).permitted());
        TaskPolicy.Facts started = new TaskPolicy.Facts(created.id(), creator,
                TaskStatus.IN_PROGRESS, other, 1);
        assertFalse(tasks.decide(superGranted, started, TaskPolicy.Action.UPDATE, 1).permitted());
        assertThrows(AccessDeniedException.class,
                () -> tasks.require(superGranted, started, TaskPolicy.Action.COMPLETE, 1));
        assertTrue(tasks.decide(actor(other, "tasks.complete.assigned"), started,
                TaskPolicy.Action.COMPLETE, 1).permitted());
        TaskPolicy.Facts finished = new TaskPolicy.Facts(created.id(), creator,
                TaskStatus.COMPLETED, other, 2);
        assertThrows(BusinessRuleException.class,
                () -> tasks.require(actor(other, "tasks.fail.assigned"), finished,
                        TaskPolicy.Action.FAIL, 2));
        assertThrows(BusinessRuleException.class,
                () -> tasks.require(superGranted, created, TaskPolicy.Action.START, 1));
    }
}
