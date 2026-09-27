ALTER TABLE production_task
    ADD COLUMN delivery_hours INTEGER CHECK (delivery_hours BETWEEN 1 AND 8760),
    ADD COLUMN delivery_deadline_at TIMESTAMPTZ,
    ADD CONSTRAINT production_task_delivery_deadline_pair CHECK (
        (delivery_hours IS NULL) = (delivery_deadline_at IS NULL));

CREATE INDEX production_task_status_deadline_idx
    ON production_task(status, delivery_deadline_at, id);
