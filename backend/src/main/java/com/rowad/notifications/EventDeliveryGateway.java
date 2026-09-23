package com.rowad.notifications;

/**
 * Implement only with an authenticated transport. Before each send/replay it
 * must check the current session, role grants and entity read scope; a queued
 * recipient is a candidate, never an authorization decision. A successful
 * return means transport hand-off, not exactly-once client consumption.
 */
@FunctionalInterface
public interface EventDeliveryGateway {
    void deliver(EventEnvelope event) throws Exception;
}
