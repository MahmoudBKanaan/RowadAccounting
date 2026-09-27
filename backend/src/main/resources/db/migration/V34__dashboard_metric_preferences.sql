CREATE TABLE user_dashboard_preference (
    user_id UUID PRIMARY KEY REFERENCES app_user(id) ON DELETE CASCADE,
    metric_keys JSONB NOT NULL CHECK (jsonb_typeof(metric_keys) = 'array'
        AND jsonb_array_length(metric_keys) <= 6),
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0)
);

GRANT SELECT, INSERT, UPDATE ON user_dashboard_preference TO rowad_runtime;
