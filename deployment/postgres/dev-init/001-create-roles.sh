#!/bin/sh
set -eu

# Runs once for a new, disposable rowad-dev pgdata volume. psql's :'…' form
# quotes passwords as SQL string literals rather than executing their contents.
psql -X -v ON_ERROR_STOP=1 \
  -v migration_password="$ROWAD_DEV_MIGRATION_PASSWORD" \
  -v runtime_password="$ROWAD_DEV_RUNTIME_PASSWORD" \
  --username "$POSTGRES_USER" --dbname postgres <<'SQL'
CREATE ROLE rowad_migrator LOGIN PASSWORD :'migration_password';
CREATE ROLE rowad_runtime LOGIN PASSWORD :'runtime_password';
CREATE DATABASE rowad_dev OWNER rowad_migrator;
REVOKE ALL ON DATABASE rowad_dev FROM PUBLIC;
GRANT CONNECT ON DATABASE rowad_dev TO rowad_runtime;
\connect rowad_dev
GRANT USAGE ON SCHEMA public TO rowad_runtime;
SQL
