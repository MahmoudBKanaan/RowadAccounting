-- Run only on a separate restored database before opening LAN access.
-- The backup omits transient files; do not present their old metadata as usable.
BEGIN;
-- The captured lease belongs to the old machine/time. Replace it with a
-- fresh blocked RECOVERY marker before clearing excluded transient rows.
-- This script runs only on the new isolated DB or guarded new cutover volume;
-- it never treats an expired captured lease as permission to open writes.
UPDATE maintenance_state
   SET phase = 'RECOVERY', business_writes_blocked = true,
       lease_token = gen_random_uuid(), owner_id = 'windows-restore-verification',
       heartbeat_at = clock_timestamp(),
       lease_expires_at = clock_timestamp() + interval '5 minutes',
       updated_at = clock_timestamp(), version = version + 1
 WHERE singleton_id = 1;
DELETE FROM report_job;
DELETE FROM temporary_upload;
DELETE FROM file_cleanup_job;
DELETE FROM SPRING_SESSION;
UPDATE document_job
   SET state = 'RETRY', next_attempt_at = GREATEST(CURRENT_TIMESTAMP, created_at),
       claimed_at = NULL, claim_token = NULL, lease_expires_at = NULL,
       worker_id = NULL, completed_at = NULL,
       updated_at = GREATEST(CURRENT_TIMESTAMP, created_at), version = version + 1
 WHERE state = 'RUNNING';
COMMIT;
