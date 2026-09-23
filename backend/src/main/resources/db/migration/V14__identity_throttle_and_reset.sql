-- Security state is durable across application restarts. Existing migrations remain immutable.
ALTER TABLE app_user ADD COLUMN temporary_credential_used_at TIMESTAMPTZ;
ALTER TABLE app_user ADD COLUMN temporary_credential_one_use BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE app_user ADD CONSTRAINT app_user_temporary_use_requires_change
    CHECK (temporary_credential_used_at IS NULL OR
           (must_change_password AND temporary_credential_one_use));
ALTER TABLE app_user ADD CONSTRAINT app_user_one_use_requires_expiry
    CHECK (NOT temporary_credential_one_use OR
           (must_change_password AND temporary_credential_expires_at IS NOT NULL));

CREATE TABLE login_throttle (
    scope VARCHAR(8) NOT NULL CHECK (scope IN ('USERNAME', 'IP')),
    subject_hash CHAR(64) NOT NULL CHECK (subject_hash ~ '^[0-9a-f]{64}$'),
    window_started_at TIMESTAMPTZ NOT NULL,
    failure_count INTEGER NOT NULL CHECK (failure_count > 0),
    blocked_until TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (scope, subject_hash)
);
CREATE INDEX login_throttle_updated_idx ON login_throttle(updated_at);
GRANT SELECT, INSERT, UPDATE, DELETE ON login_throttle TO rowad_runtime;
