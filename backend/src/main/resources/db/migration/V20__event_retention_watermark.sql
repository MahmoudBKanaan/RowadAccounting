-- A durable boundary distinguishes an expired replay cursor even when the
-- seven-day delivery queue has become completely empty.
CREATE TABLE event_retention_state (
    singleton_id SMALLINT PRIMARY KEY CHECK (singleton_id = 1),
    deleted_through_event_id BIGINT NOT NULL DEFAULT 0
        CHECK (deleted_through_event_id >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT INTO event_retention_state (singleton_id) VALUES (1);
GRANT SELECT, UPDATE ON event_retention_state TO rowad_runtime;
