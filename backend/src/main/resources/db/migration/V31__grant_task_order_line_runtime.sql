-- Order and task services use the restricted runtime database role.
GRANT SELECT, INSERT, UPDATE, DELETE ON task_order_line TO rowad_runtime;
