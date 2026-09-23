#!/bin/sh
set -eu

# This runs only when the disposable shape volume is first initialized.
psql -X -v ON_ERROR_STOP=1 \
  -v migration_password="$ROWAD_SHAPE_MIGRATION_PASSWORD" \
  -v runtime_password="$ROWAD_SHAPE_RUNTIME_PASSWORD" \
  --username "$POSTGRES_USER" --dbname postgres <<'SQL'
CREATE ROLE rowad_migrator LOGIN PASSWORD :'migration_password';
CREATE ROLE rowad_runtime LOGIN PASSWORD :'runtime_password';
CREATE DATABASE rowad_shape OWNER rowad_migrator;
REVOKE ALL ON DATABASE rowad_shape FROM PUBLIC;
GRANT CONNECT ON DATABASE rowad_shape TO rowad_runtime;
\connect rowad_shape
GRANT USAGE ON SCHEMA public TO rowad_runtime;
SQL
