package com.rowad.shared.commands;

import java.util.Objects;
import java.util.UUID;

/** Immutable HTTP result identity and JSON body to replay after response loss. */
public record CommandResult(int statusCode, UUID resourceId, String location, String bodyJson) {
    public CommandResult {
        if (statusCode < 200 || statusCode >= 300 || resourceId == null) {
            throw new IllegalArgumentException("Only successful resource results can be committed");
        }
        Objects.requireNonNull(bodyJson, "bodyJson");
        if (location != null && (location.isBlank() || location.length() > 255)) {
            throw new IllegalArgumentException("Invalid result location");
        }
    }
}
