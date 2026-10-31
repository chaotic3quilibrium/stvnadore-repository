-- STVN Repository Version Catalog Schema DDL
-- Compatible with PostgreSQL 15+ and H2 Database (MODE=PostgreSQL)

CREATE TABLE IF NOT EXISTS version_catalog (
    schema_name      VARCHAR(255) NOT NULL,
    domain           VARCHAR(255) NOT NULL DEFAULT 'default',
    shape_signature  TEXT         NOT NULL,
    cas_hash         VARCHAR(64)  NOT NULL,
    created_at       TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_version_catalog PRIMARY KEY (schema_name),
    -- Relational enforcement anchor of the Nominal Bijectivity Invariant (1:1 Law):
    -- Prevents alias spoofing and namespace hijacking.
    CONSTRAINT uq_version_catalog_cas_hash UNIQUE (cas_hash)
);

-- Compound index for fast domain and schema_name querying:
CREATE INDEX IF NOT EXISTS idx_version_catalog_domain_name ON version_catalog (domain, schema_name);

-- Reverse-lookup index for fast cas_hash resolution during pre-write alias conflict checks:
CREATE INDEX IF NOT EXISTS idx_version_catalog_cas_hash ON version_catalog (cas_hash);
CREATE INDEX IF NOT EXISTS idx_version_catalog_shape ON version_catalog (shape_signature);

CREATE TABLE IF NOT EXISTS schema_source_audit (
    audit_id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    schema_name      VARCHAR(255) NOT NULL,
    cas_hash         VARCHAR(64)  NOT NULL,
    source_text      TEXT         NOT NULL,
    created_at       TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_schema_source_audit_schema FOREIGN KEY (schema_name)
        REFERENCES version_catalog (schema_name) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_schema_source_audit_hash ON schema_source_audit (cas_hash);

-- Pure-IR Lossless Symbol & Constant Projection Catalog
-- Stores arbitrary-precision numeric widths/values and tripartite DateTime/TimeEpoch facets as exact canonical TEXT
-- to prevent 32-bit/64-bit SQL numeric or timestamp truncation (CPU-Bias-Free Expression Space).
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
    CONSTRAINT pk_schema_symbol_catalog PRIMARY KEY (schema_name, symbol_fqni),
    CONSTRAINT fk_schema_symbol_catalog_schema FOREIGN KEY (schema_name)
        REFERENCES version_catalog (schema_name) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_schema_symbol_catalog_fqni ON schema_symbol_catalog (symbol_fqni);
