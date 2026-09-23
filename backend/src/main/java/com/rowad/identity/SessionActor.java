package com.rowad.identity;

import java.io.Serializable;
import java.util.UUID;

/** Server-created principal stored in the authenticated session; never bound from an API request. */
public record SessionActor(UUID userId, long authVersion) implements Serializable {
    private static final long serialVersionUID = 1L;
    public SessionActor {
        if (userId == null || authVersion < 0) throw new IllegalArgumentException("Invalid session actor");
    }
}
