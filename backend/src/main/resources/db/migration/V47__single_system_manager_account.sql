-- The protected system-manager role has one account holder at most.
-- Existing multi-holder installations must be reconciled by the operator
-- before this migration; choosing an account automatically could lock out
-- the intended administrator.
CREATE UNIQUE INDEX user_role_single_system_manager_idx
    ON user_role (role_id)
    WHERE role_id = '00000000-0000-4000-8100-000000000003';
