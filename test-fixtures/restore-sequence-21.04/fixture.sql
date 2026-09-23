-- Disposable schema only, in rowad-restore-sequence-test/rowad_dev.
CREATE SEQUENCE order_number_seq AS bigint INCREMENT BY 1 MINVALUE 0 MAXVALUE 99999999 START WITH 0 NO CYCLE CACHE 1;
CREATE SEQUENCE invoice_number_seq AS bigint INCREMENT BY 1 MINVALUE 1 MAXVALUE 99999999 START WITH 1 NO CYCLE CACHE 1;
CREATE SEQUENCE receipt_number_seq AS bigint INCREMENT BY 1 MINVALUE 1 MAXVALUE 99999999 START WITH 1 NO CYCLE CACHE 1;
CREATE SEQUENCE task_number_seq AS bigint INCREMENT BY 1 MINVALUE 1 MAXVALUE 99999999 START WITH 1 NO CYCLE CACHE 1;
CREATE TABLE sales_order (number_value bigint NOT NULL UNIQUE);
CREATE TABLE invoice (number_value bigint NOT NULL UNIQUE);
CREATE TABLE receipt (number_value bigint NOT NULL UNIQUE);
CREATE TABLE production_task (number_value bigint NOT NULL UNIQUE);
CREATE TABLE maintenance_state (
    singleton_id smallint PRIMARY KEY,
    phase varchar(12) NOT NULL,
    business_writes_blocked boolean NOT NULL,
    lease_token uuid,
    owner_id varchar(128),
    heartbeat_at timestamptz,
    lease_expires_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version bigint NOT NULL DEFAULT 0
);
INSERT INTO maintenance_state(singleton_id,phase,business_writes_blocked) VALUES (1,'IDLE',false);
INSERT INTO sales_order(number_value) VALUES (4);
INSERT INTO invoice(number_value) VALUES (2);
INSERT INTO receipt(number_value) VALUES (1);
INSERT INTO production_task(number_value) VALUES (3);
SELECT setval('order_number_seq',5,true);
SELECT setval('invoice_number_seq',2,true);
SELECT setval('receipt_number_seq',1,true);
SELECT setval('task_number_seq',3,true);
