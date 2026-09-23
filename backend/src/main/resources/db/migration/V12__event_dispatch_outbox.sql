-- The source event is immutable. This companion row is the durable, retryable
-- delivery cursor; event insertion and queue creation share one transaction.
CREATE TABLE event_dispatch (
    event_id BIGINT PRIMARY KEY REFERENCES domain_event(event_id) ON DELETE CASCADE,
    state VARCHAR(9) NOT NULL DEFAULT 'PENDING'
        CHECK (state IN ('PENDING', 'CLAIMED', 'RETRY', 'DELIVERED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    claim_token UUID UNIQUE,
    claimed_at TIMESTAMPTZ,
    lease_expires_at TIMESTAMPTZ,
    delivered_at TIMESTAMPTZ,
    last_error_code VARCHAR(80),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT event_dispatch_state_shape CHECK (
        (state IN ('PENDING', 'RETRY') AND next_attempt_at IS NOT NULL
         AND claim_token IS NULL AND lease_expires_at IS NULL AND delivered_at IS NULL) OR
        (state = 'CLAIMED' AND next_attempt_at IS NULL AND attempts > 0
         AND claim_token IS NOT NULL AND claimed_at IS NOT NULL
         AND lease_expires_at > claimed_at AND delivered_at IS NULL) OR
        (state = 'DELIVERED' AND next_attempt_at IS NULL AND claim_token IS NULL
         AND lease_expires_at IS NULL AND delivered_at IS NOT NULL)
    )
);
CREATE INDEX event_dispatch_due_idx ON event_dispatch(next_attempt_at, event_id)
    WHERE state IN ('PENDING', 'RETRY');
CREATE INDEX event_dispatch_expired_lease_idx ON event_dispatch(lease_expires_at, event_id)
    WHERE state = 'CLAIMED';

-- Existing committed events also become pending, including those inserted by
-- earlier tests/versions. Future direct inserts cannot bypass queue creation.
INSERT INTO event_dispatch (event_id)
SELECT event_id FROM domain_event;

CREATE FUNCTION enqueue_domain_event() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO event_dispatch (event_id) VALUES (NEW.event_id);
    RETURN NEW;
END;
$$;
CREATE TRIGGER domain_event_enqueue AFTER INSERT ON domain_event
    FOR EACH ROW EXECUTE FUNCTION enqueue_domain_event();

CREATE FUNCTION guard_event_dispatch_identity() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.event_id IS DISTINCT FROM OLD.event_id THEN
        RAISE EXCEPTION 'Event dispatch identity is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER event_dispatch_identity_immutable BEFORE UPDATE ON event_dispatch
    FOR EACH ROW EXECUTE FUNCTION guard_event_dispatch_identity();

-- The trigger executes with the inserting runtime role; INSERT is needed for
-- its single FK-backed queue row. UPDATE supports claim/ack/retry only.
GRANT SELECT, INSERT, UPDATE ON event_dispatch TO rowad_runtime;
