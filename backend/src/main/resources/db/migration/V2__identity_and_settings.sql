-- V1 already installs the Spring Session JDBC schema. Keep its applied checksum.
-- Provision rowad_migrator (database owner) and rowad_runtime separately before Flyway.
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO rowad_runtime;

CREATE TABLE app_user (
    id UUID PRIMARY KEY,
    username VARCHAR(64) NOT NULL,
    normalized_username VARCHAR(64) NOT NULL UNIQUE,
    display_name VARCHAR(200) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    must_change_password BOOLEAN NOT NULL DEFAULT TRUE,
    auth_version BIGINT NOT NULL DEFAULT 0 CHECK (auth_version >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT app_user_username_nonblank CHECK (btrim(username) <> '' AND btrim(normalized_username) <> ''),
    CONSTRAINT app_user_display_name_nonblank CHECK (btrim(display_name) <> ''),
    CONSTRAINT app_user_password_hash_nonblank CHECK (btrim(password_hash) <> '')
);

CREATE TABLE app_role (
    id UUID PRIMARY KEY,
    code VARCHAR(64) NOT NULL UNIQUE,
    name_ar VARCHAR(200) NOT NULL,
    description_ar VARCHAR(1000) NOT NULL DEFAULT '',
    protected BOOLEAN NOT NULL DEFAULT FALSE,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT app_role_code_format CHECK (code ~ '^[A-Z][A-Z0-9_]*$'),
    CONSTRAINT app_role_name_nonblank CHECK (btrim(name_ar) <> '')
);

CREATE TABLE permission (
    id UUID PRIMARY KEY,
    permission_key VARCHAR(100) NOT NULL UNIQUE,
    name_ar VARCHAR(200) NOT NULL,
    description_ar VARCHAR(1000) NOT NULL DEFAULT '',
    protected_scope BOOLEAN NOT NULL DEFAULT FALSE,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT permission_key_format CHECK (permission_key ~ '^[a-z][a-z0-9]*(\.[a-z][a-z0-9]*)+$'),
    CONSTRAINT permission_name_nonblank CHECK (btrim(name_ar) <> '')
);

CREATE TABLE user_role (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    role_id UUID NOT NULL REFERENCES app_role(id) ON DELETE RESTRICT,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT user_role_once UNIQUE (user_id, role_id)
);
CREATE INDEX user_role_role_id_idx ON user_role(role_id);

CREATE TABLE role_permission (
    id UUID PRIMARY KEY,
    role_id UUID NOT NULL REFERENCES app_role(id) ON DELETE CASCADE,
    permission_key VARCHAR(100) NOT NULL REFERENCES permission(permission_key) ON UPDATE RESTRICT ON DELETE RESTRICT,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT role_permission_once UNIQUE (role_id, permission_key)
);
CREATE INDEX role_permission_permission_key_idx ON role_permission(permission_key);

-- A new approval/version is a new row; old rows cannot be rewritten or deleted.
CREATE TABLE brand_asset (
    id UUID PRIMARY KEY,
    asset_code VARCHAR(64) NOT NULL,
    asset_version INTEGER NOT NULL CHECK (asset_version > 0),
    filename VARCHAR(255) NOT NULL,
    media_type VARCHAR(100) NOT NULL,
    checksum_sha256 VARCHAR(64) NOT NULL,
    image_data BYTEA NOT NULL,
    approved_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT brand_asset_code_format CHECK (asset_code ~ '^[A-Z][A-Z0-9_]*$'),
    CONSTRAINT brand_asset_unique_version UNIQUE (asset_code, asset_version),
    CONSTRAINT brand_asset_identity_version UNIQUE (id, asset_version),
    CONSTRAINT brand_asset_filename_nonblank CHECK (btrim(filename) <> ''),
    CONSTRAINT brand_asset_media_nonblank CHECK (btrim(media_type) <> ''),
    CONSTRAINT brand_asset_checksum_matches CHECK (
        checksum_sha256 ~ '^[0-9a-f]{64}$'
        AND checksum_sha256 = encode(sha256(image_data), 'hex')
    ),
    CONSTRAINT brand_asset_data_nonempty CHECK (octet_length(image_data) > 0)
);

CREATE FUNCTION reject_brand_asset_change() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Approved brand asset versions are immutable'
        USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER brand_asset_immutable
    BEFORE UPDATE OR DELETE ON brand_asset
    FOR EACH ROW EXECUTE FUNCTION reject_brand_asset_change();

CREATE TABLE company_settings (
    id SMALLINT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    legal_name VARCHAR(200) NOT NULL CHECK (btrim(legal_name) <> ''),
    commercial_registration VARCHAR(30) NOT NULL CHECK (btrim(commercial_registration) <> ''),
    vat_registration VARCHAR(30) NOT NULL CHECK (btrim(vat_registration) <> ''),
    address VARCHAR(500) NOT NULL CHECK (btrim(address) <> ''),
    phone VARCHAR(50),
    email VARCHAR(254),
    website VARCHAR(255),
    active_logo_asset_id UUID,
    active_logo_version INTEGER,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT company_logo_pair CHECK ((active_logo_asset_id IS NULL) = (active_logo_version IS NULL)),
    CONSTRAINT company_logo_version_fk FOREIGN KEY (active_logo_asset_id, active_logo_version)
        REFERENCES brand_asset(id, asset_version) ON UPDATE RESTRICT ON DELETE RESTRICT
);

-- Source-approved company identity only. Optional contacts and logo stay unset.
INSERT INTO company_settings (
    id, legal_name, commercial_registration, vat_registration, address
) VALUES (
    1, 'شركة رواد التقدم للدعاية و الإعلان', '1009047542',
    '312329387200003', 'الرياض, صاحية اللبن, شارع حائل, ١٣٧٦٢'
);

GRANT SELECT, INSERT, UPDATE, DELETE ON app_user, app_role, user_role, role_permission TO rowad_runtime;
GRANT SELECT ON permission TO rowad_runtime;
GRANT SELECT, UPDATE ON company_settings TO rowad_runtime;
GRANT SELECT, INSERT ON brand_asset TO rowad_runtime;
