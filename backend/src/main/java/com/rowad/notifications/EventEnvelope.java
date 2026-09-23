package com.rowad.notifications;

import java.time.Instant;
import java.util.UUID;

/** No business text or financial amounts are carried in notification events. */
public record EventEnvelope(long eventId, String type, UUID entityId, long entityVersion,
        UUID ownerUserId, RecipientScope recipientScope, UUID recipientUserId,
        UUID recipientRoleId, Instant createdAt) {
    public enum RecipientScope { OWNER, USER, ROLE }
}
