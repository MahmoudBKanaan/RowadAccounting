-- Every browser API attempt is recorded before dispatch. Its outcome is a
-- separate immutable row so a failed request or interrupted process still
-- leaves evidence that the attempt occurred.
CREATE TABLE user_action_audit (
    id UUID PRIMARY KEY,
    request_id UUID NOT NULL UNIQUE,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    actor_user_id UUID,
    actor_username VARCHAR(256),
    method VARCHAR(12) NOT NULL,
    request_path VARCHAR(512) NOT NULL,
    source_ip VARCHAR(64) NOT NULL,
    user_agent VARCHAR(256),
    activity VARCHAR(12) NOT NULL CHECK (activity IN ('HUMAN','BACKGROUND','UNSPECIFIED'))
);

CREATE TABLE user_action_audit_result (
    audit_id UUID PRIMARY KEY REFERENCES user_action_audit(id) ON DELETE RESTRICT,
    completed_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    actor_user_id UUID,
    actor_username VARCHAR(256),
    attempted_username VARCHAR(256),
    route_pattern VARCHAR(160),
    http_status SMALLINT NOT NULL CHECK (http_status BETWEEN 100 AND 599),
    duration_ms BIGINT NOT NULL CHECK (duration_ms >= 0),
    outcome VARCHAR(8) NOT NULL CHECK (outcome IN ('SUCCESS','DENIED','FAILED'))
);

CREATE INDEX user_action_audit_time_idx ON user_action_audit(occurred_at DESC,id DESC);
CREATE INDEX user_action_audit_actor_idx ON user_action_audit(actor_user_id,occurred_at DESC);
CREATE INDEX user_action_audit_result_actor_idx ON user_action_audit_result(actor_user_id);
CREATE INDEX user_action_audit_result_outcome_idx ON user_action_audit_result(outcome);
GRANT SELECT, INSERT ON user_action_audit, user_action_audit_result TO rowad_runtime;

INSERT INTO permission(id,permission_key,name_ar,description_ar,protected_scope)
VALUES ('e147aa53-c688-45e6-b078-df3e12d62430','audit.read',
        'عرض سجل الإجراءات','عرض إجراءات المستخدمين ونتائجها',true);
INSERT INTO role_permission(id,role_id,permission_key)
SELECT '283d1195-2c90-46a6-848a-81d68131083c',id,'audit.read'
FROM app_role WHERE code='SYSTEM_MANAGER' AND protected=true;
