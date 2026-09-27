\set ON_ERROR_STOP on
BEGIN;
DO $$ BEGIN
  IF current_database() <> 'rowad_dev' THEN
    RAISE EXCEPTION 'Synthetic fixture is limited to rowad_dev';
  END IF;
END $$;

-- A valid 1x1 PNG asset stays unselected; company settings and the real logo
-- remain unchanged. Checksum is calculated from the stored bytes.
WITH image AS (
  SELECT decode('89504e470d0a1a0a0000000d4948445200000001000000010802000000907753de0000000c49444154789c6350595802000226013aad30788f0000000049454e44ae426082','hex') AS bytes
)
INSERT INTO brand_asset(id,asset_code,asset_version,filename,media_type,
                        checksum_sha256,image_data,approved_at)
SELECT md5('rowad-syn26-brand')::uuid,'SYNTHETIC_PLACEHOLDER',1,
       'synthetic-placeholder.png','image/png',encode(sha256(bytes),'hex'),bytes,now()
FROM image
ON CONFLICT (asset_code,asset_version) DO NOTHING;

-- A future-due harmless staging cleanup row exercises the queue and status
-- views without pointing at a real user's upload.
INSERT INTO file_cleanup_job(id,storage_key,kind,not_before)
VALUES (md5('rowad-syn26-cleanup-job')::uuid,
        md5('rowad-syn26-unused-staging-key')::uuid,'STAGING',now() + interval '10 years')
ON CONFLICT (id) DO NOTHING;

COMMIT;
