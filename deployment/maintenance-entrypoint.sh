#!/bin/sh
set -eu
umask 077

fail() { printf '%s\n' "rowad-maintenance: $1" >&2; exit 2; }
generation() {
    case "$1" in
        ''|*[!A-Za-z0-9_-]*) fail 'Invalid generation name' ;;
    esac
    [ "${#1}" -le 64 ] || fail 'Generation name is too long'
}
repository() {
    [ -d /repository ] || fail 'Repository mount is missing'
    [ -r /run/secrets/restic-password ] || fail 'Repository password mount is missing'
}

command_name="${1:-versions}"
shift || true
case "$command_name" in
    versions)
        [ "$#" -eq 0 ] || fail 'versions accepts no arguments'
        pg_dump --version
        pg_restore --version
        restic version
        ;;
    dump-list)
        [ "$#" -eq 1 ] || fail 'dump-list requires one generation name'
        generation "$1"
        [ -d /staging ] || fail 'Staging mount is missing'
        [ -r /run/secrets/backup-db-password ] || fail 'Backup DB password mount is missing'
        [ -n "${ROWAD_DATABASE_NAME:-}" ] || fail 'Database name is missing'
        [ ! -e "/staging/$1.dump" ] || fail 'Dump already exists'
        [ ! -e "/staging/$1.dump.partial" ] && [ ! -e "/staging/$1.list.partial" ] &&
            [ ! -e "/staging/$1.metadata.partial" ] && [ ! -e "/staging/$1.metadata" ] || fail 'Partial dump already exists'
        export PGPASSWORD="$(cat /run/secrets/backup-db-password)"
        server_num="$(psql -X -A -t -v ON_ERROR_STOP=1 --host=db --port=5432 \
            --username=rowad_backup --dbname="$ROWAD_DATABASE_NAME" \
            -c 'SHOW server_version_num')"
        client_major="$(pg_dump --version | sed -n 's/.*) \([0-9][0-9]*\)\..*/\1/p')"
        [ -n "$client_major" ] && [ "$((server_num / 10000))" -eq "$client_major" ] ||
            fail 'PostgreSQL dump client and server major versions differ'
        schema_version="$(psql -X -A -t -v ON_ERROR_STOP=1 --host=db --port=5432 \
            --username=rowad_backup --dbname="$ROWAD_DATABASE_NAME" \
            -c 'SELECT version FROM flyway_schema_history WHERE success=true ORDER BY installed_rank DESC LIMIT 1')"
        [ -n "$schema_version" ] || fail 'Database migration version is missing'
        pg_dump --host=db --port=5432 --username=rowad_backup \
            --dbname="$ROWAD_DATABASE_NAME" --format=custom --no-owner \
            --file="/staging/$1.dump.partial"
        [ -s "/staging/$1.dump.partial" ] || fail 'Custom dump is empty'
        [ "$(head -c 5 "/staging/$1.dump.partial")" = 'PGDMP' ] || fail 'Custom dump header is invalid'
        pg_restore --list "/staging/$1.dump.partial" >"/staging/$1.list.partial"
        [ -s "/staging/$1.list.partial" ] &&
            grep -Eq '^[0-9]+;' "/staging/$1.list.partial" || fail 'Dump archive has no readable object listing'
        printf 'serverVersionNum=%s\nclientMajor=%s\nschemaVersion=%s\n' \
            "$server_num" "$client_major" "$schema_version" >"/staging/$1.metadata.partial"
        mv "/staging/$1.dump.partial" "/staging/$1.dump"
        mv "/staging/$1.list.partial" "/staging/$1.list"
        mv "/staging/$1.metadata.partial" "/staging/$1.metadata"
        unset PGPASSWORD
        printf '%s\n' "Verified custom-format dump: $1.dump"
        ;;
    list)
        [ "$#" -eq 1 ] || fail 'list requires one generation name'
        generation "$1"
        [ -r "/staging/$1.dump" ] || fail 'Dump is missing'
        exec pg_restore --list "/staging/$1.dump"
        ;;
    references)
        [ "$#" -eq 1 ] || fail 'references requires one generation name'
        generation "$1"
        [ -r "/staging/$1.dump" ] && [ -r "/staging/$1.recovery.json" ] ||
            fail 'Verified dump stage is missing'
        [ -d "/staging/$1" ] || fail 'Owned recovery generation directory is missing'
        [ ! -e "/staging/$1/references.csv" ] &&
            [ ! -e "/staging/$1/database-facts.json" ] || fail 'Reference export already exists'
        export PGPASSWORD="$(cat /run/secrets/backup-db-password)"
        psql -X -A -t -v ON_ERROR_STOP=1 --host=db --port=5432 \
            --username=rowad_backup --dbname="${ROWAD_DATABASE_NAME:-rowad}" \
            >"/staging/$1/references.csv.partial" <<'SQL'
COPY (
    WITH business_references AS (
        SELECT file_id, 'task_attachment' AS reference_type FROM task_attachment a
         WHERE NOT EXISTS (SELECT 1 FROM file_object f WHERE f.id=a.file_id
                           AND to_jsonb(f)->>'purged_at' IS NOT NULL)
        UNION ALL
        SELECT file_id, 'complaint_attachment' AS reference_type FROM complaint_attachment
    )
    SELECT a.file_id, f.storage_key, f.byte_size, f.sha256,
           count(*) AS attachment_count,
           count(*) FILTER (WHERE a.reference_type = 'task_attachment') AS task_attachment_count,
           count(*) FILTER (WHERE a.reference_type = 'complaint_attachment') AS complaint_attachment_count
      FROM business_references a LEFT JOIN file_object f ON f.id = a.file_id
     GROUP BY a.file_id, f.storage_key, f.byte_size, f.sha256
     ORDER BY a.file_id
) TO STDOUT WITH (FORMAT csv, HEADER true);
SQL
        psql -X -A -t -v ON_ERROR_STOP=1 --host=db --port=5432 \
            --username=rowad_backup --dbname="${ROWAD_DATABASE_NAME:-rowad}" \
            >"/staging/$1/database-facts.json.partial" <<'SQL'
WITH business_references AS (
    SELECT file_id, 'task_attachment' AS reference_type FROM task_attachment a
     WHERE NOT EXISTS (SELECT 1 FROM file_object f WHERE f.id=a.file_id
                       AND to_jsonb(f)->>'purged_at' IS NOT NULL)
    UNION ALL
    SELECT file_id, 'complaint_attachment' AS reference_type FROM complaint_attachment
)
SELECT json_build_object(
    'schemaVersion', 2,
    'sourceCutoffUtc', to_char(clock_timestamp() AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.MS"Z"'),
    'migrationVersion', (SELECT version FROM flyway_schema_history WHERE success=true ORDER BY installed_rank DESC LIMIT 1),
    'referenceTypes', json_build_array('task_attachment', 'complaint_attachment'),
    'referencedFileCount', (SELECT count(DISTINCT file_id) FROM business_references),
    'referencedStorageKeyCount', (SELECT count(DISTINCT f.storage_key)
        FROM business_references a JOIN file_object f ON f.id = a.file_id),
    'attachmentReferenceCount', (SELECT count(*) FROM business_references),
    'referenceCounts', json_build_object(
        'task_attachment', (SELECT count(*) FROM business_references WHERE reference_type='task_attachment'),
        'complaint_attachment', (SELECT count(*) FROM complaint_attachment)),
    'companySettingsCount', (SELECT count(*) FROM company_settings),
    'brandAssetCount', (SELECT count(*) FROM brand_asset),
    'invoiceCount', (SELECT count(*) FROM invoice),
    'invoicePdfCount', (SELECT count(*) FROM invoice WHERE pdf_bytes IS NOT NULL),
    'receiptCount', (SELECT count(*) FROM receipt),
    'receiptPdfCount', (SELECT count(*) FROM receipt WHERE pdf_bytes IS NOT NULL)
)::text;
SQL
        [ -s "/staging/$1/references.csv.partial" ] &&
            [ -s "/staging/$1/database-facts.json.partial" ] || fail 'Reference export is empty'
        mv "/staging/$1/references.csv.partial" "/staging/$1/references.csv"
        mv "/staging/$1/database-facts.json.partial" "/staging/$1/database-facts.json"
        unset PGPASSWORD
        printf '%s\n' 'Database recovery references exported'
        ;;
    backup)
        [ "$#" -eq 1 ] || fail 'backup requires one generation name'
        generation "$1"
        repository
        [ -r "/staging/$1.dump" ] || fail 'Verified dump is missing'
        [ -r "/staging/$1.metadata" ] && [ -r "/staging/$1.recovery.json" ] || fail 'Dump recovery metadata is missing'
        [ -d /uploads/final ] || fail 'Finalized upload mount is missing'
        [ -r "/staging/$1/recovery-manifest.json" ] &&
            [ -r "/staging/$1/include-files.txt" ] &&
            [ -r "/staging/$1/file-references.jsonl" ] || fail 'Verified recovery inventory is missing'
        while IFS= read -r file || [ -n "$file" ]; do
            case "$file" in
                *..*|*'\'*|'') fail 'Unsafe recovery include path' ;;
                "/staging/$1/"*|"/staging/$1."*|/uploads/final/*/blob) ;;
                *) fail 'Unexpected recovery include path' ;;
            esac
            [ -f "$file" ] || fail 'Recovery include is missing'
        done <"/staging/$1/include-files.txt"
        exec restic --repo /repository --password-file /run/secrets/restic-password \
            backup --json --tag rowad-production --tag "rowad-$1" --files-from "/staging/$1/include-files.txt"
        ;;
    snapshot-files)
        [ "$#" -eq 1 ] || fail 'snapshot-files requires one exact snapshot ID'
        case "$1" in ''|*[!a-f0-9]*) fail 'Invalid snapshot ID' ;; esac
        [ "${#1}" -eq 64 ] || fail 'Snapshot ID must be complete'
        repository
        exec restic --repo /repository --password-file /run/secrets/restic-password \
            ls --json "$1"
        ;;
    production-snapshots)
        [ "$#" -eq 0 ] || fail 'production-snapshots accepts no arguments'
        repository
        exec restic --repo /repository --password-file /run/secrets/restic-password \
            snapshots --json --tag rowad-production
        ;;
    retention-preview|retention-apply)
        [ "$#" -eq 0 ] || fail 'retention accepts no arguments'
        repository
        if [ "$command_name" = retention-preview ]; then
            exec restic --repo /repository --password-file /run/secrets/restic-password \
                forget --dry-run --json --tag rowad-production --group-by '' \
                --keep-last 2 --keep-daily 14 --keep-weekly 8 --keep-monthly 12
        fi
        exec restic --repo /repository --password-file /run/secrets/restic-password \
            forget --json --tag rowad-production --group-by '' \
            --keep-last 2 --keep-daily 14 --keep-weekly 8 --keep-monthly 12
        ;;
    prune)
        [ "$#" -eq 0 ] || fail 'prune accepts no arguments'
        repository
        exec restic --repo /repository --password-file /run/secrets/restic-password prune
        ;;
    check)
        [ "$#" -eq 0 ] || fail 'check accepts no arguments'
        repository
        exec restic --repo /repository --password-file /run/secrets/restic-password check
        ;;
    restore)
        [ "$#" -eq 1 ] || fail 'restore requires a snapshot ID'
        case "$1" in ''|*[!a-f0-9]*) fail 'Invalid snapshot ID' ;; esac
        [ "${#1}" -ge 8 ] && [ "${#1}" -le 64 ] || fail 'Invalid snapshot ID length'
        repository
        [ -d /staging ] || fail 'Staging mount is missing'
        [ ! -e "/staging/restore-$1" ] || fail 'Restore target already exists'
        exec restic --repo /repository --password-file /run/secrets/restic-password \
            --no-lock restore "$1" --target "/staging/restore-$1"
        ;;
    restore-stage)
        [ "$#" -eq 1 ] || fail 'restore-stage requires one exact snapshot ID'
        case "$1" in ''|*[!a-f0-9]*) fail 'Invalid snapshot ID' ;; esac
        [ "${#1}" -eq 64 ] || fail 'Snapshot ID must be complete'
        repository
        [ -d /restore-stage ] || fail 'Isolated restore mount is missing'
        [ -z "$(find /restore-stage -mindepth 1 -print -quit)" ] ||
            fail 'Restore stage target is not empty'
        exec restic --repo /repository --password-file /run/secrets/restic-password \
            --no-lock restore "$1" --target /restore-stage
        ;;
    *) fail 'Allowed commands: versions, dump-list, references, list, backup, snapshot-files, production-snapshots, retention-preview, retention-apply, prune, check, restore, restore-stage' ;;
esac
