-- 03.06: earlier migrations own the four sequences. Never recreate or restart
-- them here: doing so could reuse a number already issued in a live database.
DO $$
DECLARE
    expected RECORD;
BEGIN
    FOR expected IN
        SELECT * FROM (VALUES
            ('order_number_seq', 0::bigint),
            ('invoice_number_seq', 1::bigint),
            ('receipt_number_seq', 1::bigint),
            ('task_number_seq', 1::bigint)
        ) AS requirements(sequence_name, first_value)
    LOOP
        IF NOT EXISTS (
            SELECT 1 FROM pg_sequences
            WHERE schemaname = current_schema()
              AND sequencename = expected.sequence_name
              AND data_type = 'bigint'::regtype
              AND start_value = expected.first_value
              AND min_value = expected.first_value
              AND max_value = 99999999
              AND increment_by = 1
              AND NOT cycle
              AND cache_size = 1
        ) THEN
            RAISE EXCEPTION 'Business number sequence % differs from the approved contract',
                expected.sequence_name;
        END IF;
    END LOOP;
END $$;
