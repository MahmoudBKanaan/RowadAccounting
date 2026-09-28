ALTER TABLE complaint DROP CONSTRAINT complaint_decision_complete;
ALTER TABLE complaint ADD CONSTRAINT complaint_decision_complete CHECK (
    (status = 'PENDING' AND decision_reply IS NULL AND decided_by IS NULL AND decided_at IS NULL)
    OR (status IN ('ACCEPTED','REJECTED') AND decision_reply IS NOT NULL
        AND btrim(decision_reply) <> '' AND decided_by IS NOT NULL AND decided_at IS NOT NULL));
