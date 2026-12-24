-- STVN Repository Version Catalog Schema DDL (v2.1.0)
-- Compatible with PostgreSQL 15+ and H2 Database (MODE=PostgreSQL)

CREATE TABLE IF NOT EXISTS version_catalog (
    schema_name          VARCHAR(255) NOT NULL,
    domain               VARCHAR(255) NOT NULL DEFAULT 'default',
    shape_signature      TEXT         NOT NULL,
    cas_hash             VARCHAR(64)  NOT NULL,
    supersedes_cas_hash  VARCHAR(64)  NULL,
    created_at           TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    updated_at           TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_version_catalog PRIMARY KEY (schema_name),
    CONSTRAINT uq_version_catalog_cas_hash UNIQUE (cas_hash),
    CONSTRAINT fk_version_catalog_supersedes FOREIGN KEY (supersedes_cas_hash)
        REFERENCES version_catalog (cas_hash) ON DELETE RESTRICT,
    CONSTRAINT ck_version_catalog_no_self_supersede CHECK (
        supersedes_cas_hash IS NULL OR supersedes_cas_hash <> cas_hash
    )
);

CREATE INDEX IF NOT EXISTS idx_version_catalog_domain_name ON version_catalog (domain, schema_name);
CREATE INDEX IF NOT EXISTS idx_version_catalog_cas_hash ON version_catalog (cas_hash);
CREATE INDEX IF NOT EXISTS idx_version_catalog_shape ON version_catalog (shape_signature);
CREATE INDEX IF NOT EXISTS idx_version_catalog_supersedes ON version_catalog (supersedes_cas_hash);

CREATE TABLE IF NOT EXISTS schema_source_audit (
    audit_id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    schema_name        VARCHAR(255) NOT NULL,
    cas_hash           VARCHAR(64)  NOT NULL,
    source_text        TEXT         NOT NULL,
    event_type         VARCHAR(32)  NOT NULL DEFAULT 'PUBLISHED',
    previous_cas_hash  VARCHAR(64)  NULL,
    principal_id       VARCHAR(128) NOT NULL DEFAULT 'anonymous',
    created_at         TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_schema_source_audit_schema FOREIGN KEY (schema_name)
        REFERENCES version_catalog (schema_name) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_schema_source_audit_hash ON schema_source_audit (cas_hash);

CREATE TABLE IF NOT EXISTS schema_symbol_catalog (
    schema_name              VARCHAR(255) NOT NULL,
    symbol_fqni              VARCHAR(512) NOT NULL,
    symbol_category          VARCHAR(16)  NOT NULL,
    root_kind                VARCHAR(64)  NOT NULL,
    is_unsigned              BOOLEAN      NOT NULL DEFAULT FALSE,
    is_exact_decimal         BOOLEAN      NOT NULL DEFAULT FALSE,
    numeric_capacity_text    TEXT,
    temporal_qualifier       VARCHAR(32),
    iana_zone                VARCHAR(128),
    exact_numeric_text       TEXT,
    canonical_value_text     TEXT,
    type_sha256              VARCHAR(64)  NULL,
    type_uuid_v8             VARCHAR(36)  NULL,
    CONSTRAINT pk_schema_symbol_catalog PRIMARY KEY (schema_name, symbol_fqni),
    CONSTRAINT fk_schema_symbol_catalog_schema FOREIGN KEY (schema_name)
        REFERENCES version_catalog (schema_name) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_schema_symbol_catalog_fqni ON schema_symbol_catalog (symbol_fqni);
CREATE INDEX IF NOT EXISTS idx_schema_symbol_catalog_type_sha256 ON schema_symbol_catalog (type_sha256);
CREATE INDEX IF NOT EXISTS idx_schema_symbol_catalog_type_uuid_v8 ON schema_symbol_catalog (type_uuid_v8);
