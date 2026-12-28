# STVN Architecture Specification: Schema Repository Server & CAS Catalog Invariants

**Document ID:** `STVN-SPEC-REPO-03`  
**Status:** Canonical Architecture Specification  
**Version:** `2.1.0`  
**Target Repository:** `ij_stvnadore_repository` (`stvnadore-repository-client`, `stvnadore-repository-server`)  
**Target Version Baseline:** `2.1.0`  
**Governing Standard:** Simplified Technical English (STE-01 through STE-07)  
**Foundational Baselines:** `STVN_LANGUAGE_SPEC.md` (v2.1.0), `STVN-VOP-MANIFESTO.md`  

---

**Table of Contents**

<!-- TOC -->
* [STVN Architecture Specification: Schema Repository Server & CAS Catalog Invariants](#stvn-architecture-specification-schema-repository-server--cas-catalog-invariants)
  * [1. Scope & Ecosystem Authority](#1-scope--ecosystem-authority)
    * [1.1 The Ecosystem Role of the Schema Repository](#11-the-ecosystem-role-of-the-schema-repository)
    * [1.2 Division of Architectural Authority](#12-division-of-architectural-authority)
    * [1.3 Strict Payload & Intermediate File Exclusions (Non-Goals)](#13-strict-payload--intermediate-file-exclusions-non-goals)
    * [1.4 Two-Module Reactor & Pure-STVN Control-Plane Contract](#14-two-module-reactor--pure-stvn-control-plane-contract)
  * [2. The Nominal Bijectivity Invariant ($1:1$ Law)](#2-the-nominal-bijectivity-invariant-11-law)
    * [2.1 The Bijectivity Theorem](#21-the-bijectivity-theorem)
    * [2.2 Opaque Nominal Preimage Invariant](#22-opaque-nominal-preimage-invariant)
    * [2.3 Document CAS Resolution vs. Per-`:Type` Wire Digest Resolution](#23-document-cas-resolution-vs-per-type-wire-digest-resolution)
    * [2.4 Non-Blocking Tautology Governance (W003) & CAS Invariance](#24-non-blocking-tautology-governance-w003--cas-invariance)
  * [3. Dual-Tier Storage Architecture](#3-dual-tier-storage-architecture)
    * [3.1 Physical CAS Storage Tier](#31-physical-cas-storage-tier)
      * [3.1.1 2/64 Hexadecimal Sharding Layout](#311-264-hexadecimal-sharding-layout)
      * [3.1.2 CAS Envelope Document Format](#312-cas-envelope-document-format)
    * [3.2 Relational Catalog Tier](#32-relational-catalog-tier)
      * [3.2.1 Table: `version_catalog`](#321-table-version_catalog)
      * [3.2.2 Mandate for `uq_version_catalog_cas_hash` & Evolutionary Lineage](#322-mandate-for-uq_version_catalog_cas_hash--evolutionary-lineage)
      * [3.2.3 Table: `schema_source_audit`](#323-table-schema_source_audit)
      * [3.2.4 Table: `schema_symbol_catalog`](#324-table-schema_symbol_catalog)
  * [4. Ingress State Machine, Sandbox Governance & Conflict Calculus](#4-ingress-state-machine-sandbox-governance--conflict-calculus)
    * [4.1 Ingress Conflict & Durability Calculus Matrix](#41-ingress-conflict--durability-calculus-matrix)
    * [4.2 Local Sandbox Rebinding (`LOCAL_SANDBOX`) & Same-Hash Shard Protection](#42-local-sandbox-rebinding-local_sandbox--same-hash-shard-protection)
    * [4.3 Hexagonal Bearer Authentication & Per-Domain Publish ACLs](#43-hexagonal-bearer-authentication--per-domain-publish-acls)
    * [4.4 Runtime Configuration & Fail-Closed Startup Defaults (`RepositoryServerConfig`)](#44-runtime-configuration--fail-closed-startup-defaults-repositoryserverconfig)
  * [5. Ingress Gates & Presentation Sanitization](#5-ingress-gates--presentation-sanitization)
    * [5.1 Perimeter Capacity Bounds](#51-perimeter-capacity-bounds)
    * [5.2 Gate 1: Filename Extension Hygiene](#52-gate-1-filename-extension-hygiene)
    * [5.3 Gate 2: Pure-IR Document Identity & Domain Authorization](#53-gate-2-pure-ir-document-identity--domain-authorization)
    * [5.4 Gate 3: Canonical CAS Preimage & Evolutionary Lineage Verification](#54-gate-3-canonical-cas-preimage--evolutionary-lineage-verification)
    * [5.5 Flat Schema Pure-IR Structure Invariant](#55-flat-schema-pure-ir-structure-invariant)
  * [6. Forensic Reconciliation & Projection Sweeper](#6-forensic-reconciliation--projection-sweeper)
    * [6.1 Sweeper Reconciliation Lifecycle](#61-sweeper-reconciliation-lifecycle)
    * [6.2 Forensic Quarantine & Sandbox Superseded Isolation](#62-forensic-quarantine--sandbox-superseded-isolation)
      * [Quarantine Failure Reasons:](#quarantine-failure-reasons)
  * [7. Compliance Verification Checklist](#7-compliance-verification-checklist)
<!-- TOC -->

---

## 1. Scope & Ecosystem Authority

### 1.1 The Ecosystem Role of the Schema Repository

The STVN Schema Repository (`stvnadore-repository`) provides authoritative Content-Addressable Storage (CAS), Pure-STVN control-plane wire framing, and relational indexing services for the Strongly Typed Value Notation (STVN) ecosystem. The repository acts as the single source of truth for compiled schemas, nominal type declarations, Document Identity (`:meta`), evolutionary lineage (`supersedes_cas_hash`), lossless pure-IR symbol projection, and Strategy `0x06`/`0x07`/`0x08` binary wire framing contracts.

```mermaid
flowchart TD
    LangSpec["STVN_LANGUAGE_SPEC.md (Syntax, Grammar, Pure IR, Codecs)"] -.->|"Governs Type Theory"| RepoSpec["STVN_REPOSITORY_SPEC.md (CAS Storage, Catalog, Pure-STVN API)"]
    VOP["STVN-VOP-MANIFESTO.md (Canonical Value Equivalence)"] -.->|"Governs Invariants"| RepoSpec

    RepoSpec --> ClientMod["stvnadore-repository-client (JPMS Protocol, RepoApiWireCodec, SDK, and CLI)"]
    RepoSpec --> Engine["SimpleSchemaRepositoryEngine"]
    RepoSpec --> CAS["Physical CAS File Store (2/64 Sharding)"]
    RepoSpec --> Catalog["Relational Catalog (PostgreSQL / H2)"]
    RepoSpec --> Edge["SchemaPublishHandler (12 Pure-STVN HTTP Routes)"]
```

### 1.2 Division of Architectural Authority

The STVN ecosystem divides architectural governance between two authoritative specifications:

1. **`STVN_LANGUAGE_SPEC.md` Governance Scope:**
   - Syntax and formal ANTLR grammar definitions (`StvnLexer.g4`, `StvnParser.g4`).
   - Pure Canonical Intermediate Representation (`org.stvnadore.core.ir.StvnDocument`, `StvnDefsCatalog`, `StvnSchema`, `StvnValue`) and lowering rules.
   - Document Identity (`:meta`) grammar, metadata control bytes, and hermetic definition schemas.
   - Four-package (`55`-symbol) Standard Library Prelude declarations (`:org/stvnadore/prelude`, `:org/stvnadore/prelude/meta`, `:org/stvnadore/prelude/ieee754`, `:org/stvnadore/prelude/ieee754/bits`) and bundled repository control-plane schema `repo_api_v1.stvn_repo.stvn_d` (`:org/stvnadore/repo/v1`, `36` nominal types exposed via `StvnRepoApi`).
   - Shared repository pre-flight Gate 1 and Gate 2 validator (`StvnCatalogSchemaValidator`), binary serialization strategies (`BinaryEncodingStrategy`), Strategy `0x06`/`0x07` `StvnSchemaHasher` wire digests, and Byte 4 / Byte 5 framing.

2. **`STVN_REPOSITORY_SPEC.md` Governance Scope:**
   - Two-module reactor isolation (`stvnadore-repository-client` unshaded JPMS wire contract and `stvnadore-repository-server` Javalin HTTP / JDBC runtime) with zero JSON or Jackson dependencies.
   - Physical Content-Addressable Storage (CAS) envelope formatting, 2/64 sharded directory layouts (`.stvn_cas.stvn`), and durable `503` versus `202` write semantics.
   - Relational catalog schema design (`version_catalog`, `schema_source_audit`, `schema_symbol_catalog`), `supersedes_cas_hash` DAG lineage, Strategy `0x06`/`0x07` per-`:Type` wire digest indexing, and lossless pure-IR symbol projection.
   - HTTP ingress boundary gates (Gate 1 filename hygiene, Gate 2 document identity and `#domain` ACL verification, Gate 3 `X-STVN-Expected-CAS` preimage and `X-STVN-Supersedes-CAS` lineage verification), dry-run preflight, and Pure-STVN `:RepoErrorEnvelope` diagnostic mappings.
   - Governance modes (`RegistryMode.IMMUTABLE` and `RegistryMode.LOCAL_SANDBOX` `If-Match-CAS` atomic rebinding), hexagonal Bearer token authentication (`RegistryAuthPort`), forensic recovery, projection sweeping, `.quarantine/` isolation, and `.sandbox_superseded/` archival.

### 1.3 Strict Payload & Intermediate File Exclusions (Non-Goals)

The schema repository is strictly a Content-Addressable Storage (CAS) registry for nominal schema definitions. It is NOT an arbitrary document or payload database.

The following document categories are strictly excluded from repository ingestion:
1. **Instance Data Documents (`.stvn`, `.stvn_b`, `.stvn_i`):** Contain runtime data values. Data instances must never be registered in the schema catalog (`E031` / `ERR_DOCUMENT_KIND_MISMATCH`).
2. **Modular Schema Definitions (`.stvn_di`):** Contain `:include` directives. Clients must flatten or pretty-project modular schemas into hermetic definition units prior to publication (`E005` / `ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT`).
3. **Unrecognized Non-Standard Extensions:** Any extension outside `.stvn_d` and `.stvn_bd` fails closed at Gate 1 (`E031`, `E032`, or `E034`).

The repository accepts exclusively hermetic, flattened definition schema units:
- `.stvn_d` for canonical text definitions (`Content-Type: application/stvn`).
- `.stvn_bd` for self-describing Strategy `0x08` binary definitions (`Content-Type: application/stvn-bin` or `application/octet-stream`).

### 1.4 Two-Module Reactor & Pure-STVN Control-Plane Contract

The `stvnadore-repository` reactor builds two isolated modules with zero `application/json` payloads and zero `com.fasterxml.jackson.*` dependencies:
1. **`stvnadore-repository-client` (`module org.stvnadore.repository.client`):** Unshaded JPMS JAR depending exclusively on `stvnadore-core` and `org.jspecify:jspecify` (`java.net.http` from Java 21 LTS). Exports:
   - `org.stvnadore.repository.protocol`: Immutable Tier 1 `@NullMarked` control-plane records and sealed error envelopes.
   - `org.stvnadore.repository.codec`: Reflection-free dual codecs (`RepoApiWireCodec`) and RFC 9110 content negotiation (`RepoContentNegotiation`) bound directly to `StvnRepoApi`.
   - `org.stvnadore.repository.client`: Pure-STVN Java 21 `StvnSchemaRegistryClient` (enforcing offline `InsecureTransportBlocked` on non-loopback `http://` Bearer requests, `BooleanSupplier` cancellation, total sealed outcomes, and local `StvnCatalogSchemaValidator` CAS preimage verification via `TamperedPayloadRejected`) and zero-trust caching `RemoteStvnSchemaRegistry` (verifying `StvnSchemaHasher` Strategy `0x06` UUIDv8 and Strategy `0x07` SHA-256 wire digests locally and throwing `PoisonedRegistryPayloadException` on tampering).
   - `org.stvnadore.repository.cli`: Headless CI/CD `StvnRegistryCli` (`health`, `verify`, `publish`, `fetch`, `STVN_REGISTRY_TOKEN` environment auth, `--format text|stvn`, and exit codes `0`/`2`/`3`/`4`/`5`), packaged as a standalone fat executable strictly under classifier `cli` (`stvnadore-repository-client-2.1.0-cli.jar`) so the primary `stvnadore-repository-client-2.1.0.jar` stays 100% unshaded.
2. **`stvnadore-repository-server`:** Javalin 6 Virtual-Thread server and HikariCP / JDBC persistence engine implementing all 12 Pure-STVN HTTP routes:
   - **`Accept: application/stvn-bin`:** Encodes control-plane responses and 5-branch `:RepoErrorEnvelope` errors as Strategy `0x07` (`ExplicitSha256`) + CRC-32C (`controlByte = 0x87`) `.stvn_b` frames (`Content-Type: application/stvn-bin; proto=1`), and encodes schema source retrievals as Strategy `0x08` (`controlByte = 0x88`) `.stvn_bd` frames.
   - **`Accept: application/stvn`, `*/*`, or omitted `Accept`:** Formats control-plane responses and `:RepoErrorEnvelope` errors via `StvnRepoApi.formatHermeticControlPlaneBody` (`Content-Type: application/stvn; charset=utf-8`), and returns unwrapped `.stvn_d` source text on schema retrieval routes.
   - **Unsupported `Accept` (such as `Accept: application/json` without `*/*`):** Fails closed with `HTTP 406 Not Acceptable`, `Content-Type: application/stvn; charset=utf-8`, and a hermetic textual `:RepoErrorEnvelope` (`#5 :ProtocolError("NOT_ACCEPTABLE", ...)`).

---

## 2. The Nominal Bijectivity Invariant ($1:1$ Law)

### 2.1 The Bijectivity Theorem

In the STVN ecosystem, nominal typing makes schema identity an intrinsic component of the schema value. To guarantee deterministic resolution and prevent namespace spoofing, the repository enforces a strict bijection between canonical `.stvn_d` nominal schema identities and Document CAS Hashes:

$$f: \text{NominalSchema} \longleftrightarrow \text{Document CAS Hash}$$

Under this theorem:
1. Every distinct nominal schema maps to exactly one deterministic 64-character lowercase hexadecimal SHA-256 Document CAS Hash.
2. Every Document CAS Hash maps to exactly one authoritative canonical `.stvn_d` schema name (`<name>.<domain>.stvn_d`).

### 2.2 Opaque Nominal Preimage Invariant

Two schemas with identical physical layouts but distinct nominal type names or identities produce distinct CAS addresses. For example:

```stvn
// Schema A: UserIdentity.identity.stvn_d
{
  :meta {
    #name "UserIdentity"
    #domain "identity"
    #kind #DEFS
  }
  :defs {
    :UserId { #unsigned #size 64 } :Int
  }
}
```

```stvn
// Schema B: AccountIdentity.identity.stvn_d
{
  :meta {
    #name "AccountIdentity"
    #domain "identity"
    #kind #DEFS
  }
  :defs {
    :AccountId { #unsigned #size 64 } :Int
  }
}
```

Both schemas define a 64-bit unsigned integer. However, `:UserId` and `:AccountId` represent distinct domain concepts, and their `:meta` blocks declare distinct `#name` values. `StvnSchemaFlattener` incorporates the collapsed hermetic `:meta` block, fully qualified nominal identifier, namespace path, and metadata facets into the SHA-256 digest preimage using zero-bracket padding:

$$\text{SHA-256}(\text{UserIdentity.identity.stvn\_d}) \neq \text{SHA-256}(\text{AccountIdentity.identity.stvn\_d})$$

### 2.3 Document CAS Resolution vs. Per-`:Type` Wire Digest Resolution

STVN 2.1.0 distinguishes file-level Document CAS Hashes from per-`:Type` runtime binary wire digests:
1. **Document CAS Hash (`GET /api/v1/schemas/cas/{hash}`):** Hash of the entire canonical flattened `.stvn_d` schema document (`StvnSchemaFlattener.flatten`). Uniquely identifies one schema file (`1:1` Nominal Bijectivity) and returns unwrapped `.stvn_d` text or an on-demand Strategy `0x08` (`0x88`) `.stvn_bd` binary definitions frame with header `X-STVN-Document-CAS`.
2. **Per-`:Type` Wire Digests (`GET /api/v1/schemas/wire-sha256/{typeHash}` and `GET /api/v1/schemas/wire-uuid/{uuid}`):** Binary data payloads encoded under Strategy `0x07` (`ExplicitSha256`) or Strategy `0x06` (`ExplicitUuid`) carry the digest of the specific root `:Type` computed by `StvnSchemaHasher.computeSha256(schema)` (`type_sha256`) or `StvnSchemaHasher.hashSchema(schema)` (`type_uuid_v8`).
   - When the digest resolves to **exactly one** cataloged schema (optionally narrowed by `?domain=<d>&fqni=<f>`), the server returns `200 OK` with the owning `.stvn_d` or `0x88` `.stvn_bd` schema plus headers `X-STVN-Document-CAS` and `X-STVN-Symbol-FQNI`.
   - When **two or more** distinct cataloged schemas export a helper `:Type` sharing that wire digest without disambiguating `domain` or `fqni` parameters, the server fails closed with `409 Conflict` returning `:RepoErrorEnvelope` branch `#4` (`:AmbiguousWireTypeError`).
   - When **zero** cataloged `:Type` rows match, the server returns `404 Not Found` (`#5 :ProtocolError("NOT_FOUND", ...)`).

### 2.4 Non-Blocking Tautology Governance (W003) & CAS Invariance

Redundant or tautological metadata facets (for example `#size 32` on signed `:Int`, `#minIncl 0` on unsigned integers, `#size 64` on continuous `:Float`, or default traits) emit non-blocking warning `W003` (`WARN_REDUNDANT_METADATA_FACET`). Semantic normalization elides these redundant facets during pure-IR lowering and canonical flattening, so schemas containing redundant surface syntax converge to bitwise-identical SHA-256 CAS addresses as their canonical counterparts and resolve idempotently (`HTTP 200 OK`) with `X-STVN-Warnings-Count`.

---

## 3. Dual-Tier Storage Architecture

The repository coordinates two persistence tiers: the physical Content-Addressable Storage (CAS) filesystem tier and the relational metadata catalog tier.

```mermaid
flowchart TD
    classDef cas fill:#E8F5E9,stroke:#2E7D32,stroke-width:2px;
    classDef db fill:#E3F2FD,stroke:#1565C0,stroke-width:2px;
    classDef client fill:#FFF3E0,stroke:#EF6C00,stroke-width:2px;

    Client["Ingress Client"]:::client -->|"Publish or Sandbox Rebind"| Engine["SimpleSchemaRepositoryEngine"]
    Engine -->|"1. Write Sharded Envelope (Fail 503 on IOException)"| CAS["Physical CAS File Store"]:::cas
    Engine -->|"2. Project Relational Rows (Defer 202 on DB Fault)"| DB["Relational Database Catalog"]:::db

    subgraph "Physical CAS Tier"
        CAS --> ShardPath["data/cas/{prefix_2}/{full_hash_64}.stvn_cas.stvn"]:::cas
        CAS --> Quarantine["data/cas/.quarantine/{full_hash_64}.stvn_cas.stvn.{ts}.{REASON}.quarantine"]:::cas
        CAS --> Superseded["data/cas/.sandbox_superseded/{full_hash_64}.{ts}.stvn_cas.stvn"]:::cas
    end

    subgraph "Relational Catalog Tier"
        DB --> VC["version_catalog (PRIMARY KEY schema_name, UNIQUE cas_hash, FK supersedes_cas_hash)"]:::db
        DB --> SA["schema_source_audit (event_type, previous_cas_hash, principal_id)"]:::db
        DB --> SC["schema_symbol_catalog (Lossless Pure-IR Types, Constants, Strategy 0x06 and 0x07 Digests)"]:::db
    end
```

### 3.1 Physical CAS Storage Tier

The physical CAS tier stores schema envelope files on the filesystem. Both `.stvn_d` textual uploads and `.stvn_bd` binary uploads persist canonical `.stvn_cas.stvn` envelopes so background reconciliation operates uniformly.

#### 3.1.1 2/64 Hexadecimal Sharding Layout
CAS addresses consist of 64-character lowercase hexadecimal SHA-256 digests partitioned into a two-level hierarchy alongside two dot-prefixed isolation directories:
- **Prefix Directory:** The first 2 characters of the hash (`[0-9a-f]{2}`).
- **Payload File:** The full 64-character hash with the `.stvn_cas.stvn` extension (`[0-9a-f]{64}.stvn_cas.stvn`).
- **Forensic Quarantine Directory (`.quarantine/`):** Stores corrupt or tampered shards isolated by `RelationalProjectionSweeper`.
- **Sandbox Superseded Directory (`.sandbox_superseded/`):** Archives prior local drafts replaced by `LOCAL_SANDBOX` rebind or reset operations so `FileSystemCasScanner` never resurrects superseded sandbox drafts.

```
<CAS_ROOT>/
├── 9c/
│   └── 9c5d148fdaa68e5541f8953db7035c6893018fe023e93a171e7952941c2d305b.stvn_cas.stvn
├── .quarantine/
│   └── 9e28a0b1c2d3e4f5061728394a5b6c7d8e9f00112233445566778899aabbcc11.stvn_cas.stvn.1791663751.CORRUPT_ENVELOPE.quarantine
└── .sandbox_superseded/
    └── 7b09c2a1e4d5f60718293a4b5c6d7e8f90123456789abcdef0123456789a4412.1791663800.stvn_cas.stvn
```

#### 3.1.2 CAS Envelope Document Format
Physical CAS files store an authoritative STVN document called the CAS envelope. The envelope records Document Identity (`#domain "stvn_cas"`, `#kind #BODY`), the canonical 2-stem `.stvn_d` schema filename, verification tag, and source code:

```stvn
// 9c5d148fdaa68e5541f8953db7035c6893018fe023e93a171e7952941c2d305b.stvn_cas.stvn
{:meta{#name "9c5d148fdaa68e5541f8953db7035c6893018fe023e93a171e7952941c2d305b"#domain "stvn_cas"#kind #BODY}:defs{:SchemaName :String :StvnDef{#preserveIndent #T}:String}:type :Tuple(:SchemaName :StvnDef):body ("customer_profile.crm.stvn_d" """[SHA256-9c5d148fdaa68e5541f8953db7035c6893018fe023e93a171e7952941c2d305b]
{:meta{#name "customer_profile" #domain "crm" #kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int :CustomerName{#minSize 1 #maxSize 128}:String}}
[SHA256-9c5d148fdaa68e5541f8953db7035c6893018fe023e93a171e7952941c2d305b]""")}
```

Envelope documents conform to STVN standards:
- Root `:meta` declares `#name "<full_hash_64>"`, `#domain "stvn_cas"`, and `#kind #BODY`.
- System unpackers compile envelopes exclusively via `StvnCompiler.compile(..., StvnParserConfig.SYSTEM_DEFAULT)`.
- Boolean facets use canonical short forms (`#T`) with zero-bracket padding.

### 3.2 Relational Catalog Tier

The relational catalog indexes schema identities, evolutionary lineage, audit provenance, and pure-IR symbols across PostgreSQL 15+ and H2 (`MODE=PostgreSQL`) using a single ANSI-compatible DDL script.

#### 3.2.1 Table: `version_catalog`
The `version_catalog` table maintains the active index of registered schemas and evolutionary lineage links:

```sql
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
```

#### 3.2.2 Mandate for `uq_version_catalog_cas_hash` & Evolutionary Lineage
1. **Nominal Bijectivity (`uq_version_catalog_cas_hash`):** Prevents namespace spoofing and alias hijacking by guaranteeing that each 64-character Document CAS Hash maps to at most one `schema_name`.
2. **Acyclic Same-Domain Lineage (`fk_version_catalog_supersedes` & `ck_version_catalog_no_self_supersede`):** When a publisher supplies `X-STVN-Supersedes-CAS: <prior_64_hex>`, the referenced predecessor hash must already exist in `version_catalog`, belong to the identical `#domain`, and differ from the newly computed `cas_hash`. Because every predecessor exists strictly prior to insertion (and `LOCAL_SANDBOX` prohibits rebinding any schema that already has superseding children), the lineage graph forms a strict Directed Acyclic Graph (DAG).

#### 3.2.3 Table: `schema_source_audit`
The `schema_source_audit` table records an append-only provenance log of `PUBLISHED`, `SANDBOX_REBIND`, and `SWEEPER_RESTORED` lifecycle events:

```sql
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
```

#### 3.2.4 Table: `schema_symbol_catalog`
The `schema_symbol_catalog` table stores lossless projections of pure-IR `StvnDefsCatalog` nominal types (`TYPE`) and typed constants (`CONSTANT`), alongside Strategy `0x07` (`type_sha256`) and Strategy `0x06` (`type_uuid_v8`) wire digests for every `TYPE` row:

```sql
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
```

`JdbcIndexRepository` enforces bundled system-symbol isolation and the Universal Unsigned Zero & Finite Numeric Domain Invariant during projection: `assertNonSystemSymbolFqni` delegates to `StvnRepoApi.isBundledSystemSymbolFqni`, rejecting any forged `:org/stvnadore/prelude/*`, `#org/stvnadore/prelude/*`, `:org/stvnadore/repo/v1/*`, or `#org/stvnadore/repo/v1/*` symbol with `IllegalStateException` and explicit JDBC rollback, while `resolveExactNumericText` fails closed on any non-finite or signed negative-zero `StvnValue.StvnFloat` state.

---

## 4. Ingress State Machine, Sandbox Governance & Conflict Calculus

When a client submits a schema to `POST /api/v1/schemas/{name}` or `POST /api/v1/artifacts/binary/{name}`, the repository executes the Zero-Trust Ingress State Machine.

```mermaid
flowchart TD
    classDef start fill:#E1F5FE,stroke:#0288D1,stroke-width:2px;
    classDef check fill:#FFF9C4,stroke:#FBC02D,stroke-width:2px;
    classDef action fill:#E8F5E9,stroke:#388E3C,stroke-width:2px;
    classDef error fill:#FFEBEE,stroke:#D32F2F,stroke-width:2px;

    Start["POST /api/v1/schemas/{name}"]:::start --> Auth{"Bearer Auth Check"}:::check
    Auth -->|"Missing or Invalid Token"| Err401["Return 401 (#5 UNAUTHORIZED)"]:::error
    Auth -->|"Authenticated"| Validate{"Gate 1 and Gate 2 (StvnCatalogSchemaValidator)"}:::check
    Validate -->|"Validation Error"| Err422["Return 422 (#1 NonEmptyDiagnosticList)"]:::error
    Validate -->|"Valid"| DomainAcl{"Principal Allowed for #domain?"}:::check
    DomainAcl -->|"Forbidden"| Err403["Return 403 (#3 DomainForbiddenError)"]:::error
    DomainAcl -->|"Authorized"| Gate3{"Gate 3: Expected CAS and Supersedes Lineage"}:::check
    Gate3 -->|"Preimage or Lineage Mismatch"| ErrGate3["Return 422 (#1 E031 Diagnostic with #None Span)"]:::error
    Gate3 -->|"Valid"| ConflictCheck{"Catalog Bijectivity Precheck"}:::check

    ConflictCheck -->|"Same Name and Same Hash + Matching Lineage"| Ret200["Return 200 OK (:SchemaCatalogEntry)"]:::action
    ConflictCheck -->|"Name Mutation or Alias Collision"| Err409["Return 409 (#2 ConflictError)"]:::error
    ConflictCheck -->|"Dry-Run Requested"| RetDryRun["Return 200 OK (:DryRunVerdict, Zero Writes)"]:::action
    ConflictCheck -->|"New Schema"| WriteCAS{"casStoragePort.write(casHash, envelope)"}:::check

    WriteCAS -->|"CasStorageIOException"| Err503["Return 503 (#5 STORAGE_UNAVAILABLE)"]:::error
    WriteCAS -->|"Durable Disk Write"| SaveDB{"indexRepository.save(...)"}:::check
    SaveDB -->|"Non-Constraint DB Fault"| Ret202["Return 202 Accepted (:SchemaCatalogEntry)"]:::action
    SaveDB -->|"Committed"| Ret201["Return 201 Created (:SchemaCatalogEntry)"]:::action
```

### 4.1 Ingress Conflict & Durability Calculus Matrix

| Existing `schema_name` | Existing `cas_hash` | Physical / DB Outcome | HTTP Status | Wire Response Type | Explanation |
|:---|:---|:---|:---|:---|:---|
| **Absent** | **Absent** | CAS written + DB committed | `201 Created` | `:SchemaCatalogEntry` | New unique schema persisted and indexed. |
| **Present** | **Identical** | No write (lineage compatible) | `200 OK` | `:SchemaCatalogEntry` | Idempotent re-submission returns existing entry. |
| **Absent or Present (Same Hash)** | **Dry-Run (`true`)** | Zero disk or DB writes | `200 OK` | `:DryRunVerdict` | Full Gate 1/2/3 + conflict preflight without side effects. |
| **Absent** | **Absent** | CAS written; DB threw fault | `202 Accepted` | `:SchemaCatalogEntry` | Shard durable on disk; sweeper reconciles relational rows. |
| **Absent** | **Absent** | CAS threw `IOException` | `503 Service Unavailable` | `:RepoErrorEnvelope` (`#5`) | Physical storage unavailable (`STORAGE_UNAVAILABLE`); never returns `202`. |
| **Present** | **Different** | Rejected before write | `409 Conflict` | `:RepoErrorEnvelope` (`#2 #Right`) | Immutable name mutation rejected (`#SCHEMA_CONFLICT`). |
| **Absent** | **Present** | Rejected before write | `409 Conflict` | `:RepoErrorEnvelope` (`#2 #Left`) | Alias collision violates $1:1$ Law (`:AliasConflictDetail`). |
| **N/A** | **Gate 1/2/3 Invalid** | Rejected; zero writes | `422 Unprocessable` | `:RepoErrorEnvelope` (`#1`) | Accumulated `E001`–`E040` diagnostics. |

### 4.2 Local Sandbox Rebinding (`LOCAL_SANDBOX`) & Same-Hash Shard Protection

1. **Immutable Default (`RegistryMode.IMMUTABLE`):** `/api/v1/sandbox/**` endpoints remain unregistered and return `404 Not Found` (`#5 :ProtocolError("NOT_FOUND", ...)`).
2. **Loopback Safety:** Starting the server with `STVN_REGISTRY_MODE=LOCAL_SANDBOX` binds exclusively to loopback (`127.0.0.1` / `::1`) unless `--allow-non-loopback-sandbox` is explicitly supplied on the command line.
3. **Optimistic CAS Rebinding (`PUT /api/v1/sandbox/schemas/{name}`):**
   - Requires `If-Match-CAS: <existing_64_hex>`. Missing or malformed headers return `400 Bad Request`; stale hashes return `409 Conflict` (`#2 #Right :SchemaConflictDetail` with `#STALE_SANDBOX_CAS`).
   - Rejects rebinding any schema already referenced by a child `supersedes_cas_hash` with `422 Unprocessable Entity` (`#1` `E031` / `ERR_INVALID_SUPERSEDES_LINEAGE`).
   - Rejects alias collisions against other registered schema names with `409 Conflict` (`#2 #Left :AliasConflictDetail`).
   - **Same-Hash Shard Protection:** When the rebound source preserves the identical canonical `cas_hash` (for example, comment or formatting edits), the engine updates `<cas_hash>.stvn_cas.stvn` in active 2/64 storage, appends `'SANDBOX_REBIND'` to `schema_source_audit`, and **does not** move the active shard into `.sandbox_superseded/`. Only when `newCasHash != oldCasHash` is the old shard relocated to `.sandbox_superseded/`.
4. **Sandbox Reset (`POST /api/v1/sandbox/reset`):** Requires `X-STVN-Confirm-Sandbox-Reset: true`, archives active 2/64 shards into `.sandbox_superseded/`, clears `supersedes_cas_hash` self-references before deleting `schema_symbol_catalog`, `schema_source_audit`, and `version_catalog` in foreign-key order, and returns `200 OK` `:SandboxResetReceipt`.

### 4.3 Hexagonal Bearer Authentication & Per-Domain Publish ACLs

`RegistryAuthPort` decouples transport security into two adapters:
- **`NoOpRegistryAuthAdapter` (`AuthMode.NONE`):** Permits anonymous access (`principalId = "anonymous"`).
- **`TokenRegistryAuthAdapter` (`AuthMode.API_TOKEN`):** Evaluates `Authorization: Bearer <token>` by hashing candidate tokens with SHA-256 and comparing 32-byte digests in constant time (`MessageDigest.isEqual`) across every configured credential entry without early exit or raw token logging. Missing or invalid tokens return `401 Unauthorized` (`#5 :ProtocolError("UNAUTHORIZED", ...)`). Unauthorized `:meta #domain` publish targets fail at Gate 2 with `403 Forbidden` (`#3 :DomainForbiddenError`). Every write records `principal_id` in `schema_source_audit`.

### 4.4 Runtime Configuration & Fail-Closed Startup Defaults (`RepositoryServerConfig`)

`RepositoryServerConfig.fromEnvironment` enforces fail-closed production defaults whenever environment variables are omitted:

| Environment Variable | Default | Normative Validation & Persistence Contract |
|:---|:---|:---|
| `STVN_REGISTRY_MODE` | `IMMUTABLE` | `IMMUTABLE` or `LOCAL_SANDBOX` (`IllegalArgumentException` otherwise). |
| `STVN_HOST` | `0.0.0.0` (`IMMUTABLE`) or `127.0.0.1` (`LOCAL_SANDBOX`) | Non-blank bind address. `LOCAL_SANDBOX` rejects non-loopback hosts unless `--allow-non-loopback-sandbox` is passed on the command line. |
| `STVN_PORT` | `8080` | TCP listen port in `0..65535` (`0` binds an ephemeral port). |
| `STVN_AUTH_MODE` | `NONE` | `NONE` (`NoOpRegistryAuthAdapter`) or `API_TOKEN` (`TokenRegistryAuthAdapter`). |
| `STVN_READ_AUTH_REQUIRED` | `false` | When `true` under `API_TOKEN`, all read routes (including `GET /api/v1/health`) require a valid Bearer token (`401` otherwise). |
| `STVN_AUTH_TOKENS` | *(unset)* | Semicolon-delimited `<principalId>:<64_hex_sha256>:<domain1,domain2\|*>` credentials required when `STVN_AUTH_MODE=API_TOKEN` (`^[a-zA-Z_][a-zA-Z0-9_-]{0,63}$`, `^[0-9a-fA-F]{64}$` UTF-8 SHA-256 token digest, and `*` or comma-separated `^[a-zA-Z0-9_-]{1,64}$`). |
| `CAS_ROOT` | `data/cas` | Filesystem root for 2/64 `<prefix_2>/<full_hash_64>.stvn_cas.stvn` shards, `.quarantine/`, and `.sandbox_superseded/`. |
| `DB_URL` | `jdbc:postgresql://localhost:5432/stvnadore` | PostgreSQL 15+ or embedded H2 JDBC URL (`jdbc:h2:mem:<db>;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE` so PostgreSQL DDL types, HikariCP pool connection lifecycle, and lowercase identifier folding match `schema.sql`). |
| `DB_USER` | `postgres` | JDBC username (`sa` for embedded H2). |
| `DB_PASSWORD` | `password` | JDBC password (non-empty `sa` for embedded H2; Windows PowerShell operators must not assign `$env:DB_PASSWORD = ""` because PowerShell deletes empty-string environment variables, causing fallback to `"password"`). |
| `DB_AUTO_INIT` | `false` | Fail-closed `false` default skips automatic DDL. Setting `DB_AUTO_INIT=true` executes classpath `/schema.sql` idempotently at startup (mandatory for in-memory H2 instances). |
| `SWEEPER_INTERVAL_MS` | `60000` | Positive (`> 0`) millisecond interval between `RelationalProjectionSweeper` virtual-thread passes. |

---

## 5. Ingress Gates & Presentation Sanitization

### 5.1 Perimeter Capacity Bounds
Ingress handlers and `StvnCatalogSchemaValidator` enforce CPU-bias-free STVN perimeter bounds prior to compilation:
- Textual `.stvn_d` documents exceeding `StvnVocabulary.DEFAULT_MAX_SIZE` ($16{,}777{,}216$ Unicode code points) or `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES` ($67{,}108{,}864$ UTF-8 bytes) fail closed with HTTP 422 (`E012` / `ERR_CAPACITY_OVERFLOW`).
- Binary `.stvn_bd` frames exceeding `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES` ($67{,}108{,}864$ bytes, $64\text{ MiB}$) fail closed with HTTP 422 (`E012` / `ERR_CAPACITY_OVERFLOW`).

```stvn
// capacity_overflow_422.stvn
{
  :meta {
    #kind #BODY
  }
  :defs {
    :use [ :org/stvnadore/repo/v1 { #strip } ]
  }
  :type :RepoErrorEnvelope
  :body #1 [
    (
      "Payload exceeds maximum character cardinality: 16777216 code points"
      #Some ( 1 0 16777216 16777226 )
      #Some "E012"
      #Some "CAPACITY_OVERFLOW"
    )
  ]
}
```

### 5.2 Gate 1: Filename Extension Hygiene

`SimpleSchemaRepositoryEngine` delegates Gate 1 directly to `StvnCatalogSchemaValidator`:
- `.stvn_di` $\rightarrow$ Rejected (`E005` / `ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT`).
- Unrecognized or purged extensions $\rightarrow$ Rejected (`E034` / `ERR_LEGACY_FILE_EXTENSION_PURGED`).
- Instance payloads (`.stvn`, `.stvn_b`, `.stvn_i`) $\rightarrow$ Rejected (`E031` / `ERR_DOCUMENT_KIND_MISMATCH`).
- Bare dotfiles, non-POSIX stem characters, or `>= 3` stem segments $\rightarrow$ Rejected (`E032` / `ERR_INVALID_FILENAME_STEM`).
- Valid 1-stem (`<name>.stvn_d`) and 2-stem (`<name>.<domain>.stvn_d` or `<name>.<domain>.stvn_bd`) uploads normalize to canonical catalog identity `<name>.<domain>.stvn_d`.

### 5.3 Gate 2: Pure-IR Document Identity & Domain Authorization

`StvnCatalogSchemaValidator` compiles schemas under `StvnParserConfig.DEFAULT` and enforces Document Identity invariants in exact `0`-based Unicode Scalar Value (USV) `[startOffset, endOffset)` coordinates:
1. **Mandatory `:meta` Block with Explicit `#name` and `#domain`:** Missing `:meta`, `#name`, or `#domain` emits `E031` (`ERR_SCHEMA_IDENTITY_MISMATCH`). Reserved `stvn_*` domains fail closed with `E038` (`ERR_RESERVED_DOMAIN_PROHIBITED`), and bundled system filenames (`prelude.stvn_core.stvn_d`, `repo_api_v1.stvn_repo.stvn_d`) are rejected.
2. **Mandatory `#kind #DEFS`:** Omitting or mismatching `#kind` emits `E031` (`ERR_DOCUMENT_KIND_MISMATCH`).
3. **Stem Slot 0 & Slot 1 Promotion:** Core warning `W001` promotes to `E031` (`ERR_SCHEMA_IDENTITY_MISMATCH`) on slot-0 `#name` mismatch and `E033` (`ERR_DOCUMENT_DOMAIN_MISMATCH`) on slot-1 `#domain` mismatch, preserving exact source token spans.
4. **Universal Unsigned Zero, Finite Numeric Domain & Closed System Namespace Gates:** Enforces `E009` (`ERR_INVALID_NUMERIC_LITERAL`) on signed negative zero and subnormal zero-ties, and enforces direct-package `:use` isolation and closed `:org/stvnadore/*` namespace rules (`E008`, `E012`, `E027`, `E030`, `E035`, `E037`).
5. **Domain Publish ACL:** Immediately after Gate 2 extracts `:meta #domain`, `SimpleSchemaRepositoryEngine` verifies `principal.canPublishDomain(domain)`, returning `403 Forbidden` (`#3 :DomainForbiddenError`) before any disk or database access when unauthorized.

### 5.4 Gate 3: Canonical CAS Preimage & Evolutionary Lineage Verification

1. **`X-STVN-Expected-CAS` Verification:** When present, must equal the 64-character lowercase hex SHA-256 Document CAS Hash computed from `StvnSchemaFlattener.flatten`. Mismatches or non-64-hex values return `422 Unprocessable Entity` (`#1` `E031` / `ERR_CAS_PREIMAGE_MISMATCH` with `#None` span) with zero disk or database writes.
2. **`X-STVN-Supersedes-CAS` Verification:** When present, must be a 64-character lowercase hex hash other than `cas_hash` referencing an existing `version_catalog` entry in the identical `#domain` (and matching any existing idempotent record's stored `supersedes_cas_hash`). Violations return `422 Unprocessable Entity` (`#1` `E031` / `ERR_INVALID_SUPERSEDES_LINEAGE` with `#None` span).

### 5.5 Flat Schema Pure-IR Structure Invariant

Schemas published to the repository must declare flat definitions only (`hasDefsSection() && !hasRootType() && !hasPayload() && !hasIncludes()`):
- Top-level `:type` and `:body` sections are prohibited (`E031` / `ERR_DOCUMENT_KIND_MISMATCH`).
- `:include` directives inside flat schemas are prohibited (`E005` / `ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT`).

---

## 6. Forensic Reconciliation & Projection Sweeper

### 6.1 Sweeper Reconciliation Lifecycle

`RelationalProjectionSweeper` runs on a background virtual thread:
1. **Directory Enumeration:** `FileSystemCasScanner` enumerates `<prefix_2>/<full_hash_64>.stvn_cas.stvn` shards under `<CAS_ROOT>`, skipping dot-prefixed `.quarantine/` and `.sandbox_superseded/` directories.
2. **Index Check:** Skips shards whose `cas_hash` already exists in `version_catalog`.
3. **Envelope Unpacking:** Compiles the outer envelope under `StvnParserConfig.SYSTEM_DEFAULT` (`#domain "stvn_cas"`, `#kind #BODY`, `:Tuple(:SchemaName :StvnDef)`).
4. **Gate 1 & Gate 2 Re-Verification:** Validates `innerSourceText` via `StvnCatalogSchemaValidator.validateForRepository` and confirms `valid.casHash().equals(filenameHash)`.
5. **Projection Restoration:** Persists missing `version_catalog`, `schema_symbol_catalog` (including `type_sha256` and `type_uuid_v8`), and `schema_source_audit` (`event_type = 'SWEEPER_RESTORED'`) rows.

### 6.2 Forensic Quarantine & Sandbox Superseded Isolation

Shards failing verification or conflicting with an existing `version_catalog` identity are atomically moved to `<CAS_ROOT>/.quarantine/`:

$$\text{<CAS\_ROOT>/.quarantine/<full\_hash\_64>.stvn\_cas.stvn.<timestamp>.<REASON>.quarantine}$$

#### Quarantine Failure Reasons:
- `EMPTY_PAYLOAD`: Physical file contains zero bytes.
- `CORRUPT_ENVELOPE`: File failed pure-IR `SYSTEM_DEFAULT` envelope compilation or `#domain "stvn_cas"` identity verification.
- `INVALID_TUPLE_FORMAT`: Envelope payload structure does not match `:Tuple(:SchemaName :StvnDef)`.
- `INVALID_FILENAME_EXTENSION`: Embedded schema name failed Gate 1 `.stvn_d` filename hygiene.
- `INVALID_INNER_AST`: Inner schema failed pure-IR compilation or contains raw tabs.
- `ILLEGAL_INCLUDES_IN_FLAT_SCHEMA`: Inner schema contains prohibited `:include` directives.
- `MALFORMED_INNER_STRUCTURE`: Inner schema contains top-level `:type` or `:body`, or omits `:defs`.
- `IDENTITY_MISMATCH`: Inner schema omits `#name` or `#domain`, mismatches stem slot 0 or slot 1, or fails `#kind #DEFS`.
- `FLATTENING_ERROR`: Flattening engine failed to produce canonical shape signature.
- `HASH_MISMATCH`: Recalculated SHA-256 digest does not match the physical filename hash.
- `CATALOG_CONFLICT`: Unindexed shard conflicts with an already-registered `schema_name` in `version_catalog`.

---

## 7. Compliance Verification Checklist

Implementations of `stvnadore-repository` must satisfy this verification checklist to achieve compliance with `STVN-SPEC-REPO-03`:

- [x] **Check 1 (Zero-Jackson Pure-STVN Reactor):** Build unshaded `stvnadore-repository-client` (`module org.stvnadore.repository.client`) and `stvnadore-repository-server` with `0` `com.fasterxml.jackson.*` dependencies and `0` `application/json` endpoints.
- [x] **Check 2 (Dual Strategy `0x07` Binary & Hermetic Text Negotiation):** Serve all control-plane payloads and `:RepoErrorEnvelope` errors as `0x87` (`application/stvn-bin; proto=1`) or zero-warning hermetic `.stvn` `#BODY` (`application/stvn; charset=utf-8`), returning textual `406` (`#5 "NOT_ACCEPTABLE"`) on non-STVN `Accept` headers.
- [x] **Check 3 (Nominal Bijectivity & Durable CAS Semantics):** Enforce `UNIQUE (cas_hash)`, fail immediately with `503` (`#5 "STORAGE_UNAVAILABLE"`) on `CasStorageIOException`, and return `202` strictly when the physical shard is durable on disk and only relational projection failed.
- [x] **Check 4 (Shared Core Gate 1/2 & Gate 3 Preimage/Lineage):** Delegate Gate 1/2 to `StvnCatalogSchemaValidator` (`0`-based USV coordinates) and enforce `X-STVN-Expected-CAS`, `X-STVN-Supersedes-CAS` (`fk_version_catalog_supersedes`), and `X-STVN-Dry-Run: true`.
- [x] **Check 5 (Per-`:Type` Strategy `0x06`/`0x07` Wire Indexing):** Index `type_sha256` and `type_uuid_v8` on every `TYPE` row in `schema_symbol_catalog`, returning `200` on unique schema match, `404` on miss, and `409` (`#4 :AmbiguousWireTypeError`) when `>= 2` schemas share a wire digest.
- [x] **Check 6 (Sandbox Rebinding & Sweeper Exclusion):** Gate `/api/v1/sandbox/**` behind `LOCAL_SANDBOX` (loopback-default), enforce `If-Match-CAS` with same-hash active shard protection, archive superseded drafts in `.sandbox_superseded/`, and skip both `.quarantine/` and `.sandbox_superseded/` in `FileSystemCasScanner`.
- [x] **Check 7 (Hexagonal Constant-Time Auth & System-Symbol Isolation):** Verify SHA-256 token digests via `MessageDigest.isEqual`, enforce per-`#domain` publish ACLs (`403` `#3 :DomainForbiddenError`), record `principal_id` in `schema_source_audit`, and reject all bundled Prelude and `:org/stvnadore/repo/v1` symbols in `schema_symbol_catalog`.
- [x] **Check 8 (Unshaded Client SDK, Zero-Trust Wire Registry & Headless CLI):** Keep primary `stvnadore-repository-client` unshaded while attaching the fat CLI under `-cli` (`<createDependencyReducedPom>false</createDependencyReducedPom>`), enforce offline non-loopback `http://` Bearer blocking and client-side CAS preimage verification in `StvnSchemaRegistryClient`, verify Strategy `0x06`/`0x07` wire digests locally in `RemoteStvnSchemaRegistry` (`PoisonedRegistryPayloadException`), and enforce deterministic `0`/`2`/`3`/`4`/`5` exit codes in `StvnRegistryCli`.
