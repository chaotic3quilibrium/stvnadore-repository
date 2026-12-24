# STVN Architectural Specification: Schema Repository Server Overview

- **Document ID**: STVN-SPEC-REPO-01
- **Status**: Canonical Architecture Specification
- **Version**: 2.1.0
- **Compliance**: Mandatory for all STVN ecosystem server implementations.

---

**Table of Contents**

<!-- TOC -->
* [STVN Architectural Specification: Schema Repository Server Overview](#stvn-architectural-specification-schema-repository-server-overview)
  * [1. Purpose & Core Responsibilities](#1-purpose--core-responsibilities)
  * [2. Three-Gate Pure-IR Ingress Boundary](#2-three-gate-pure-ir-ingress-boundary)
    * [Perimeter Capacity Bounds](#perimeter-capacity-bounds)
    * [Gate 1: Filename Extension Hygiene](#gate-1-filename-extension-hygiene)
    * [Accumulating Pure-IR Compilation & Zero-Tab Invariant](#accumulating-pure-ir-compilation--zero-tab-invariant)
    * [Gate 2: Pure-IR Structure, Identity & Domain ACL Invariants](#gate-2-pure-ir-structure-identity--domain-acl-invariants)
    * [Gate 3: Canonical Flattening, Expected CAS & Evolutionary Lineage](#gate-3-canonical-flattening-expected-cas--evolutionary-lineage)
  * [3. Content-Addressable Storage (CAS) Specification](#3-content-addressable-storage-cas-specification)
    * [2/64 Filesystem Sharding Layout](#264-filesystem-sharding-layout)
    * [Enum Subset CAS Invariant](#enum-subset-cas-invariant)
    * [CAS Envelope Document Format](#cas-envelope-document-format)
  * [4. Relational Schema Catalog (PostgreSQL & H2)](#4-relational-schema-catalog-postgresql--h2)
    * [Table: version_catalog](#table-version_catalog)
    * [Table: schema_source_audit](#table-schema_source_audit)
    * [Table: schema_symbol_catalog](#table-schema_symbol_catalog)
  * [5. Pure-STVN REST API Specification](#5-pure-stvn-rest-api-specification)
    * [1. Health & Governance Introspection](#1-health--governance-introspection)
    * [2. Publish Schema & Binary Artifact (Dual-Mode, Dry-Run, Lineage)](#2-publish-schema--binary-artifact-dual-mode-dry-run-lineage)
    * [3. Paginated Catalog, Schema Detail, Source & Shape Lookup](#3-paginated-catalog-schema-detail-source--shape-lookup)
    * [4. Document CAS Lookup vs. Strategy `0x07` / `0x06` Wire Digest Lookup](#4-document-cas-lookup-vs-strategy-0x07--0x06-wire-digest-lookup)
    * [5. Local Sandbox Rebinding & Reset (`LOCAL_SANDBOX`)](#5-local-sandbox-rebinding--reset-local_sandbox)
    * [6. HTTP Error Mapping Taxonomy (`:RepoErrorEnvelope`)](#6-http-error-mapping-taxonomy-repoerrorenvelope)
  * [6. Background Projection Sweeper & Quarantine Pipeline](#6-background-projection-sweeper--quarantine-pipeline)
    * [Forensic Quarantine Reason Taxonomy](#forensic-quarantine-reason-taxonomy)
<!-- TOC -->

---

## 1. Purpose & Core Responsibilities

The STVN Schema Repository (`stvnadore-repository`) is a two-module Maven reactor (`stvnadore-repository-client` and `stvnadore-repository-server`) providing Content-Addressable Storage (CAS), Pure-STVN control-plane wire framing, and Relational Schema Catalog services:

1. **Zero-Jackson Pure-STVN Wire Architecture**: Exposes unshaded JPMS module `org.stvnadore.repository.client` (`org.stvnadore.repository.protocol` Tier 1 `@NullMarked` records, `RepoApiWireCodec`, Java 21 `StvnSchemaRegistryClient`, zero-trust caching `RemoteStvnSchemaRegistry`, and headless `StvnRegistryCli` with an attached `-cli` fat classifier JAR) shared across server and downstream clients. Every control-plane response and `:RepoErrorEnvelope` error serializes as Strategy `0x07` (`0x87`) `application/stvn-bin; proto=1` or zero-warning hermetic `application/stvn; charset=utf-8` (`repo_api_v1.stvn_repo.stvn_d`) with zero `application/json` payloads.
2. **CPU-Bias-Free Perimeter Capacity Enforcement**: Validates textual payload character cardinality against `StvnVocabulary.DEFAULT_MAX_SIZE` (`16,777,216` Unicode code points) and wire frame byte length against `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES` (`67,108,864` UTF-8 bytes) before compilation.
3. **Shared Core Gate 1 & Gate 2 Validation (`StvnCatalogSchemaValidator`)**: Delegates filename extension hygiene (`.stvn_d` and `.stvn_bd`), Document Identity (`:meta` `#name`, `#domain`, `#kind #DEFS`), slot-0 (`E031`) and slot-1 (`E033`) promotion, and flat definitions purity (`:defs` only, zero `:include`, zero `:type`, zero `:body`) directly to `stvnadore-core` in exact `0`-based USV coordinates.
4. **Gate 3 Preimage, Lineage & Dry-Run Governance**: Verifies optional `X-STVN-Expected-CAS` SHA-256 preimage assertions, validates same-domain acyclic `X-STVN-Supersedes-CAS` lineage pointers, and supports zero-side-effect `X-STVN-Dry-Run: true` preflight verdicts (`:DryRunVerdict`).
5. **Clean-Sheet 2/64 CAS & Fail-Closed Durability**: Stores immutable `.stvn_cas.stvn` envelopes under `<CAS_ROOT>/<prefix_2>/<full_hash_64>.stvn_cas.stvn`. Physical CAS `IOException` faults fail immediately with `HTTP 503` (`STORAGE_UNAVAILABLE`), reserving `HTTP 202` strictly for post-CAS relational database faults.
6. **Lossless Relational Catalog & Per-`:Type` Wire Digest Indexing**: Indexes nominal schema names, domains, `supersedes_cas_hash` lineage, audit events (`PUBLISHED`, `SANDBOX_REBIND`, `SWEEPER_RESTORED`), `principal_id` provenance, lossless pure-IR `StvnDefsCatalog` symbols, and Strategy `0x07` (`type_sha256`) / Strategy `0x06` (`type_uuid_v8`) wire digests.
7. **Governance Modes & Hexagonal Bearer ACLs**: Defaults to `RegistryMode.IMMUTABLE` (where `/api/v1/sandbox/**` returns `404`), offers loopback-default `RegistryMode.LOCAL_SANDBOX` (`If-Match-CAS` rebind with same-hash shard protection and `.sandbox_superseded/` archival), and enforces constant-time SHA-256 Bearer token authentication (`RegistryAuthPort`) with per-`#domain` publish ACLs.
8. **Self-Healing Background Projection Sweeper**: Runs on a Java 21 Virtual Thread, scans active 2/64 `.stvn_cas.stvn` shards while skipping `.quarantine/` and `.sandbox_superseded/`, restores missing relational rows (`SWEEPER_RESTORED`), and isolates invalid shards in `.quarantine/`.

```mermaid
flowchart TD
    Client["Client, CLI, or IDE Plugin"] -->|"12 Pure-STVN HTTP Routes"| Handler["SchemaPublishHandler (Virtual Threads)"]
    Handler -->|"Bearer Token +Negotiated Accept"| Engine["SimpleSchemaRepositoryEngine"]

    subgraph Ingress ["Three-Gate Pure-IR Ingress Boundary"]
        Auth["RegistryAuthPort (NONE or Constant-Time SHA-256 API_TOKEN)"]
        CoreGate["StvnCatalogSchemaValidator (Perimeter Bounds, Gate 1 Extension, Gate 2 Pure-IR Identity)"]
        AclGate{"Gate 2 Domain ACL: principal.canPublishDomain(domain)?"}
        Gate3["Gate 3: Flattened SHA-256, X-STVN-Expected-CAS, and X-STVN-Supersedes-CAS"]
    end

    Engine --> Auth
    Auth -->|"401 #5 UNAUTHORIZED"| ErrAuth["RepoApiWireCodec (:RepoErrorEnvelope)"]
    Auth --> CoreGate
    CoreGate -->|"422 #1 NonEmptyDiagnosticList"| ErrAuth
    CoreGate --> AclGate
    AclGate -->|"403 #3 DomainForbiddenError"| ErrAuth
    AclGate -->|"Authorized"| Gate3
    Gate3 -->|"422 #1 E031 (#None Span)"| ErrAuth
    Gate3 -->|"Valid"| CAS["FileSystemCasStorage (2/64: prefix_2/hash_64.stvn_cas.stvn)"]
    CAS -->|"CasStorageIOException -> 503 #5 STORAGE_UNAVAILABLE"| ErrAuth
    CAS -->|"Durable Disk Write"| DB["PostgreSQL or H2 (version_catalog, schema_source_audit, schema_symbol_catalog)"]

    subgraph Background ["Background Virtual Thread"]
        Sweeper["RelationalProjectionSweeper"] -->|"Scan Active 2/64 Shards (Skip .quarantine/ and .sandbox_superseded/)"| CAS
        Sweeper -->|"Restore Missing Catalog and Wire Digest Rows"| DB
        Sweeper -->|"Gate Failure, Hash Mismatch, or Conflict"| Quarantine[".quarantine/"]
    end
```

---

## 2. Three-Gate Pure-IR Ingress Boundary

### Perimeter Capacity Bounds
All incoming schema payloads satisfy CPU-bias-free STVN perimeter bounds prior to compilation:
* Textual `.stvn_d` documents must not exceed `StvnVocabulary.DEFAULT_MAX_SIZE` (`16,777,216` Unicode code points) or `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES` (`67,108,864` UTF-8 bytes).
* Binary `.stvn_bd` frames must not exceed `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES` (`67,108,864` bytes, `64 MiB`), and embedded Strategy `0x08` schema text must not exceed `StvnVocabulary.DEFAULT_MAX_SIZE` code points.
* Payloads exceeding either bound return `HTTP 422` (`:RepoErrorEnvelope` `#1`) with `E012` (`ERR_CAPACITY_OVERFLOW`).

### Gate 1: Filename Extension Hygiene
`StvnCatalogSchemaValidator` validates all incoming schema filenames:
* Approved extensions are `.stvn_d` (text or binary on `/api/v1/schemas/{name}`) and `.stvn_bd` (Strategy `0x08` binary). Both 1-stem (`<name>.stvn_d`) and 2-stem (`<name>.<domain>.stvn_d` / `.stvn_bd`) filenames normalize to canonical catalog identity `<name>.<domain>.stvn_d`.
* Modular `.stvn_di` extensions fail closed with `E005` (`ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT`).
* Unrecognized or purged extensions fail closed with `E034` (`ERR_LEGACY_FILE_EXTENSION_PURGED`).
* Instance extensions (`.stvn`, `.stvn_b`, `.stvn_i`) fail closed with `E031` (`ERR_DOCUMENT_KIND_MISMATCH`).
* Bare dotfiles, non-POSIX stem characters, or `>= 3` stem segments fail closed with `E032` (`ERR_INVALID_FILENAME_STEM`).

### Accumulating Pure-IR Compilation & Zero-Tab Invariant
`StvnCatalogSchemaValidator` compiles textual and Strategy `0x08` binary schemas under `StvnParserConfig.DEFAULT`:
* Multi-error accumulation reports all syntax and semantic diagnostics (`E001`–`E040`) with exact 1-based line, `0`-based USV column, and half-open `0`-based USV `[startOffset, endOffset)` coordinates (or `line = 1` and `0`-based byte offsets on binary header faults).
* Raw horizontal tab characters (`\t`, `U+0009`) outside fenced string literals fail compilation with `E001` (`ERR_TAB_CHARACTER_FORBIDDEN`).
* Reserved `stvn_*` system domains fail closed with `E038` (`ERR_RESERVED_DOMAIN_PROHIBITED`).
* Signed negative-zero literals and continuous IEEE-754 subnormal zero-ties fail closed with `E009` (`ERR_INVALID_NUMERIC_LITERAL`).
* Direct-package `:use` isolation (`E030`), unknown `:org/stvnadore/*` `:use` targets (`E035`), spoofed `:package :org/stvnadore/*` enclosures (`E037`), and Prelude constraints (`E008`, `E009`, `E012`, `E027`) fail closed across all five bundled system packages (`:org/stvnadore/prelude`, `:org/stvnadore/prelude/meta`, `:org/stvnadore/prelude/ieee754`, `:org/stvnadore/prelude/ieee754/bits`, and `:org/stvnadore/repo/v1`).

### Gate 2: Pure-IR Structure, Identity & Domain ACL Invariants
Following pure-IR lowering into `StvnDocument`:
* **Mandatory `:meta` Block with Explicit `#name` and `#domain`:** Missing `:meta`, `#name`, or `#domain` fails closed with `E031` (`ERR_SCHEMA_IDENTITY_MISMATCH`).
* **Kind Enforcement:** `:meta` must declare `#kind #DEFS`; `#BODY` or other kinds fail closed with `E031` (`ERR_DOCUMENT_KIND_MISMATCH`).
* **Stem Slot 0 & Slot 1 Matching:** Core warning `W001` promotes to `E031` (`ERR_SCHEMA_IDENTITY_MISMATCH`) on slot-0 `#name` mismatch and `E033` (`ERR_DOCUMENT_DOMAIN_MISMATCH`) on slot-1 `#domain` mismatch.
* **Structural Purity:** `StvnDocument` must satisfy `hasDefsSection() && !hasRootType() && !hasPayload() && !hasIncludes()`.
* **Domain Publish ACL:** Under `AuthMode.API_TOKEN`, the authenticated principal must hold publish permission for `:meta #domain`, failing closed with `HTTP 403` (`#3 :DomainForbiddenError`) otherwise.

### Gate 3: Canonical Flattening, Expected CAS & Evolutionary Lineage
* `StvnSchemaFlattener.flatten` produces the canonical zero-bracket preimage excluding all bundled Prelude and `repo_api_v1` system symbols and eliding `W003` tautological facets, yielding the 64-character lowercase hexadecimal Document CAS Hash:
  $$\text{CAS Hash} = \text{SHA-256}(\text{shapeSignature.getBytes(StandardCharsets.UTF\_8)})$$
* Optional `X-STVN-Expected-CAS` fails closed with `HTTP 422` (`E031` / `ERR_CAS_PREIMAGE_MISMATCH`, `#None` span) if the computed Document CAS Hash differs.
* Optional `X-STVN-Supersedes-CAS` fails closed with `HTTP 422` (`E031` / `ERR_INVALID_SUPERSEDES_LINEAGE`, `#None` span) if malformed, equal to `casHash`, unknown in `version_catalog`, registered under a different `#domain`, or inconsistent with an existing idempotent registration.

---

## 3. Content-Addressable Storage (CAS) Specification

### 2/64 Filesystem Sharding Layout
All schemas (including binary `.stvn_bd` uploads) persist to disk as canonical `.stvn_cas.stvn` envelopes addressed by their 64-character lowercase hexadecimal SHA-256 hash:
* **Directory Prefix (2 hex characters)**: `<CAS_ROOT>/<hash[0..2]>/`
* **Filename (64 hex characters + extension)**: `<hash[0..64]>.stvn_cas.stvn`
* **Isolation Directories**: `<CAS_ROOT>/.quarantine/` (corrupt/conflicting shards) and `<CAS_ROOT>/.sandbox_superseded/` (archived `LOCAL_SANDBOX` drafts).

### Enum Subset CAS Invariant
`StvnSchemaFlattener` normalizes enum subset metadata (`#filterIncl`, `#filterExcl`, variant lists) into the deterministic shape signature:
$$\text{CAS}(:\text{RootEnum}) \ne \text{CAS}(:\text{SubsetEnum})$$

### CAS Envelope Document Format
Raw schema sources wrap inside a system-governed `#domain "stvn_cas"` STVN tuple envelope:
```stvn
{:meta{#name "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"#domain "stvn_cas"#kind #BODY}:defs{:SchemaName :String :StvnDef{#preserveIndent #T}:String}:type :Tuple(:SchemaName :StvnDef):body ("UserProfile.user.stvn_d" """[SHA256-ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad]
{:meta{#name "UserProfile"#domain "user"#kind #DEFS}:defs{:UserId {#unsigned #size 64} :Int :UserName {#minSize 1} :String}}
[SHA256-ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad]""")}
```

---

## 4. Relational Schema Catalog (PostgreSQL & H2)

### Table: version_catalog
| Column                | Type                     | Constraints                | Description                                                           |
|:----------------------|:-------------------------|:---------------------------|:----------------------------------------------------------------------|
| `schema_name`         | VARCHAR(255)             | PRIMARY KEY                | Canonical nominal schema identifier (`<name>.<domain>.stvn_d`)        |
| `domain`              | VARCHAR(255)             | NOT NULL DEFAULT 'default' | Bounded logical identity namespace                                    |
| `shape_signature`     | TEXT                     | NOT NULL                   | Canonical flattened structural shape signature                        |
| `cas_hash`            | VARCHAR(64)              | NOT NULL, UNIQUE           | 64-character lowercase SHA-256 Document CAS address                   |
| `supersedes_cas_hash` | VARCHAR(64)              | NULL, FOREIGN KEY          | Prior Document CAS hash (`REFERENCES version_catalog (cas_hash) ON DELETE RESTRICT`, `supersedes_cas_hash <> cas_hash`) |
| `created_at`          | TIMESTAMP WITH TIME ZONE | DEFAULT CURRENT_TIMESTAMP  | Initial registration timestamp                                        |
| `updated_at`          | TIMESTAMP WITH TIME ZONE | DEFAULT CURRENT_TIMESTAMP  | Last catalog update timestamp (updated on `LOCAL_SANDBOX` rebind)     |

Indexes:
* `CREATE INDEX IF NOT EXISTS idx_version_catalog_domain_name ON version_catalog (domain, schema_name);`
* `CREATE INDEX IF NOT EXISTS idx_version_catalog_cas_hash ON version_catalog (cas_hash);`
* `CREATE INDEX IF NOT EXISTS idx_version_catalog_shape ON version_catalog (shape_signature);`
* `CREATE INDEX IF NOT EXISTS idx_version_catalog_supersedes ON version_catalog (supersedes_cas_hash);`

### Table: schema_source_audit
| Column              | Type                                | Constraints                     | Description                                                       |
|:--------------------|:------------------------------------|:--------------------------------|:------------------------------------------------------------------|
| `audit_id`          | BIGINT GENERATED ALWAYS AS IDENTITY | PRIMARY KEY                     | Monotonic audit sequence number                                   |
| `schema_name`       | VARCHAR(255)                        | NOT NULL, FOREIGN KEY           | Registered schema name (`ON DELETE RESTRICT`)                     |
| `cas_hash`          | VARCHAR(64)                         | NOT NULL                        | Document CAS hash recorded for this event                         |
| `source_text`       | TEXT                                | NOT NULL                        | Author-submitted UTF-8 `.stvn_d` source text                      |
| `event_type`        | VARCHAR(32)                         | NOT NULL DEFAULT 'PUBLISHED'    | Lifecycle event (`PUBLISHED`, `SANDBOX_REBIND`, `SWEEPER_RESTORED`) |
| `previous_cas_hash` | VARCHAR(64)                         | NULL                            | Prior CAS hash replaced during `SANDBOX_REBIND`                   |
| `principal_id`      | VARCHAR(128)                        | NOT NULL DEFAULT 'anonymous'    | Authenticated publisher principal identifier                      |
| `created_at`        | TIMESTAMP WITH TIME ZONE            | DEFAULT CURRENT_TIMESTAMP       | Event recording timestamp                                         |

Index:
* `CREATE INDEX IF NOT EXISTS idx_schema_source_audit_hash ON schema_source_audit (cas_hash);`

### Table: schema_symbol_catalog
| Column                  | Type         | Constraints                | Description                                                          |
|:------------------------|:-------------|:---------------------------|:---------------------------------------------------------------------|
| `schema_name`           | VARCHAR(255) | PRIMARY KEY, FOREIGN KEY   | Owning schema name (`ON DELETE RESTRICT`)                            |
| `symbol_fqni`           | VARCHAR(512) | PRIMARY KEY                | Fully qualified nominal type (`:Type`) or constant (`#CONST`)        |
| `symbol_category`       | VARCHAR(16)  | NOT NULL                   | `TYPE` or `CONSTANT`                                                 |
| `root_kind`             | VARCHAR(64)  | NOT NULL                   | Pure-IR primitive or composite kind (`:Int`, `:Float`, `:DateTime`, `:Tuple`, etc.) |
| `is_unsigned`           | BOOLEAN      | NOT NULL DEFAULT FALSE     | True when `:Int` declares `#unsigned`                                |
| `is_exact_decimal`      | BOOLEAN      | NOT NULL DEFAULT FALSE     | True when `:Float` declares `#exact`                                 |
| `numeric_capacity_text` | TEXT         | NULL                       | Lossless bit-width or decimal digit capacity (`BigInteger.toString()`) |
| `temporal_qualifier`    | VARCHAR(32)  | NULL                       | `#s`, `#ms`, `#us`, `#ns` (`:TimeEpoch`) or `#offset`, `#zoned`, `#audited` (`:DateTime`) |
| `iana_zone`             | VARCHAR(128) | NULL                       | Exact IANA zone identifier for `#zoned` and `#audited` `:DateTime` constants |
| `exact_numeric_text`    | TEXT         | NULL                       | Lossless `BigInteger` or `BigDecimal` string for numeric and `:TimeEpoch` constants |
| `canonical_value_text`  | TEXT         | NULL                       | Canonical STVN representation of the pure-IR constant value          |
| `type_sha256`           | VARCHAR(64)  | NULL                       | Strategy `0x07` 64-hex SHA-256 wire digest (`StvnSchemaHasher.computeSha256`) for `TYPE` rows |
| `type_uuid_v8`          | VARCHAR(36)  | NULL                       | Strategy `0x06` 36-char lowercase UUIDv8 wire digest (`StvnSchemaHasher.hashSchema`) for `TYPE` rows |

Indexes:
* `CREATE INDEX IF NOT EXISTS idx_schema_symbol_catalog_fqni ON schema_symbol_catalog (symbol_fqni);`
* `CREATE INDEX IF NOT EXISTS idx_schema_symbol_catalog_type_sha256 ON schema_symbol_catalog (type_sha256);`
* `CREATE INDEX IF NOT EXISTS idx_schema_symbol_catalog_type_uuid_v8 ON schema_symbol_catalog (type_uuid_v8);`

`JdbcIndexRepository` projects strictly user-declared `:Type` and `#CONST` entries, inserting `0` of the `55` Standard Library Prelude symbols and `0` of the `36` `:org/stvnadore/repo/v1` symbols, and rolling back atomically with `IllegalStateException` on any forged system symbol (`StvnRepoApi.isBundledSystemSymbolFqni`) or prohibited non-finite / negative-zero `StvnValue.StvnFloat` state.

---

## 5. Pure-STVN REST API Specification

All 12 routes negotiate `Accept: application/stvn-bin` (`0x87` `.stvn_b` control-plane frames or `0x88` `.stvn_bd` schema frames) and `Accept: application/stvn` / `*/*` / omitted `Accept` (hermetic `.stvn` `#BODY` control-plane documents or unwrapped `.stvn_d` schema source). Non-STVN `Accept` headers (such as `Accept: application/json`) receive `406 Not Acceptable` with a hermetic textual `:RepoErrorEnvelope` (`#5 :ProtocolError("NOT_ACCEPTABLE", ...)`).

### 1. Health & Governance Introspection
* **`GET /api/v1/health`**: Always accessible without Bearer credentials so unauthenticated tools can discover `registryMode`, `authMode`, and `readAuthRequired`. Returns `200 OK` (or `503 Service Unavailable` if JDBC or `CAS_ROOT` is unhealthy) with `:ServerHealth`.

### 2. Publish Schema & Binary Artifact (Dual-Mode, Dry-Run, Lineage)
* **`POST /api/v1/schemas/{name}`**: Accepts `Content-Type: application/stvn` (`.stvn_d`) or `application/stvn-bin` / `application/octet-stream` (Strategy `0x08` `.stvn_bd`).
* **`POST /api/v1/artifacts/binary/{name}`**: Dedicated Strategy `0x08` `.stvn_bd` binary ingress route.
* **Optional Headers**: `Authorization: Bearer <token>`, `X-STVN-Expected-CAS: <64_hex>`, `X-STVN-Supersedes-CAS: <prior_64_hex>`, `X-STVN-Dry-Run: true`.
* **Responses**: `201 Created` (`:SchemaCatalogEntry` + `Location` + `X-STVN-Warnings-Count`), `200 OK` (`:SchemaCatalogEntry` on idempotent match or `:DryRunVerdict` on dry-run), `202 Accepted` (`:SchemaCatalogEntry` when CAS write succeeded and DB projection faulted), `503 Service Unavailable` (`#5 "STORAGE_UNAVAILABLE"` on CAS `IOException`), `400`, `401`, `403`, `409`, `415`, or `422`.

### 3. Paginated Catalog, Schema Detail, Source & Shape Lookup
* **`GET /api/v1/schemas?domain=&q=&limit=100&offset=0`**: Validates `1 <= limit <= 1024` and `offset >= 0`; returns `200 OK` `:CatalogPage` ordered deterministically by `(domain ASC, schema_name ASC)`.
* **`GET /api/v1/schemas/{name}`**: Returns `200 OK` `:SchemaDetail` (`entry`, `supersededByCasHashes`, and all `:SymbolSummary` records mapped via `StvnRepoApi.SymbolRootKind`) or `404`.
* **`GET /api/v1/schemas/{name}/source`**: Returns `200 OK` unwrapped `.stvn_d` or `0x88` `.stvn_bd` with `X-STVN-Document-CAS` and `ETag`, or `404`.
* **`GET /api/v1/schemas/{name}/shapes/{signature}`**: Returns `200 OK` `:SchemaCatalogEntry` matching exact `(schema_name, shape_signature)` or `404`.

### 4. Document CAS Lookup vs. Strategy `0x07` / `0x06` Wire Digest Lookup
* **`GET /api/v1/schemas/cas/{hash}`**: Validates 64-character hex Document CAS Hash (`400` if invalid); returns `200 OK` `.stvn_d` or `0x88` `.stvn_bd` + `X-STVN-Document-CAS`, or `404`.
* **`GET /api/v1/schemas/wire-sha256/{typeHash}?domain=&fqni=`**: Resolves Strategy `0x07` 64-hex per-`:Type` wire digest (`400` if malformed). Returns `200 OK` `.stvn_d` or `0x88` `.stvn_bd` + `X-STVN-Document-CAS` + `X-STVN-Symbol-FQNI` when uniquely matched to 1 schema, `404` when 0 match, or `409 Conflict` (`#4 :AmbiguousWireTypeError`) when `>= 2` distinct schemas export that wire digest.
* **`GET /api/v1/schemas/wire-uuid/{uuid}?domain=&fqni=`**: Resolves Strategy `0x06` 36-char lowercase UUIDv8 per-`:Type` wire digest with identical `200` / `404` / `409` `#4 :AmbiguousWireTypeError` semantics.

### 5. Local Sandbox Rebinding & Reset (`LOCAL_SANDBOX`)
* **`PUT /api/v1/sandbox/schemas/{name}`**: Returns `404` in `IMMUTABLE` mode. In `LOCAL_SANDBOX` mode, requires `If-Match-CAS: <existing_64_hex>` (`409` `#2 #Right` `#STALE_SANDBOX_CAS` on stale hash), protects active 2/64 shards on same-hash rebinds while archiving superseded hashes to `.sandbox_superseded/`, appends `'SANDBOX_REBIND'`, and returns `200 OK` `:SandboxRebindReceipt`.
* **`POST /api/v1/sandbox/reset`**: Returns `404` in `IMMUTABLE` mode. In `LOCAL_SANDBOX` mode, requires `X-STVN-Confirm-Sandbox-Reset: true` (`400` otherwise), archives active shards to `.sandbox_superseded/`, clears catalog tables cleanly, and returns `200 OK` `:SandboxResetReceipt`.

### 6. HTTP Error Mapping Taxonomy (`:RepoErrorEnvelope`)
| Status Code | `:RepoErrorEnvelope` Branch | Root Cause |
|:------------|:----------------------------|:-----------|
| `400`       | `#5 :ProtocolError` (`"BAD_REQUEST"`) | Empty binary payload, invalid magic header, malformed 64-hex hash or UUID, invalid pagination parameters, missing `If-Match-CAS`, or missing `X-STVN-Confirm-Sandbox-Reset: true`. |
| `401`       | `#5 :ProtocolError` (`"UNAUTHORIZED"`) | Missing or invalid Bearer token when `AuthMode.API_TOKEN` governs the route. |
| `403`       | `#3 :DomainForbiddenError` | Authenticated principal is not authorized to publish the schema's `:meta #domain`. |
| `404`       | `#5 :ProtocolError` (`"NOT_FOUND"`) | Unknown route, disabled sandbox route in `IMMUTABLE` mode, or missing schema / CAS hash / wire digest. |
| `406`       | `#5 :ProtocolError` (`"NOT_ACCEPTABLE"`) | `Accept` header excludes both `application/stvn-bin` and `application/stvn` (always returned as hermetic UTF-8 `application/stvn`). |
| `409`       | `#2 :ConflictError` or `#4 :AmbiguousWireTypeError` | Schema mutation (`#Right #SCHEMA_CONFLICT`), stale sandbox CAS (`#Right #STALE_SANDBOX_CAS`), alias collision (`#Left :AliasConflictDetail`), or `>= 2` schemas sharing a wire digest (`#4`). |
| `415`       | `#5 :ProtocolError` (`"UNSUPPORTED_MEDIA_TYPE"`) | Missing or unsupported write `Content-Type`. |
| `422`       | `#1 :NonEmptyDiagnosticList` | Capacity overflow (`E012`), Gate 1/2 compiler or identity error (`E001`–`E040`), CRC-32C/non-`0x08` binary error, `X-STVN-Expected-CAS` mismatch (`E031`), or `X-STVN-Supersedes-CAS` / child-lineage violation (`E031`). |
| `503`       | `#5 :ProtocolError` (`"STORAGE_UNAVAILABLE"`) or `:ServerHealth` | Physical `CasStorageIOException` on CAS write (`#5`), or degraded `/api/v1/health` probe (`:ServerHealth`). |

---

## 6. Background Projection Sweeper & Quarantine Pipeline

`RelationalProjectionSweeper` executes on a configurable interval (default `60,000 ms`) on a Java 21 Virtual Thread:
1. Scans `<CAS_ROOT>` via `FileSystemCasScanner`, enumerating strictly 64-character lowercase hex `.stvn_cas.stvn` envelopes while skipping dot-prefixed `.quarantine/` and `.sandbox_superseded/` directories.
2. Checks whether each CAS hash exists in `version_catalog`.
3. When missing:
   - Compiles the outer envelope under `StvnParserConfig.SYSTEM_DEFAULT` via `StvnCasPackager`, verifying `#domain "stvn_cas"`, `#kind #BODY`, `#name == casHash`, and `:Tuple(:SchemaName :StvnDef)`.
   - Validates the inner `.stvn_d` source via `StvnCatalogSchemaValidator.validateForRepository`.
   - Verifies that the computed 64-character SHA-256 Document CAS Hash matches the physical filename hash.
   - Restores the catalog, `schema_source_audit` (`event_type = 'SWEEPER_RESTORED'`), and `schema_symbol_catalog` (including Strategy `0x06`/`0x07` wire digests) rows.
4. When an envelope fails verification or collides with an existing catalog identity, relocates the file atomically into:
   `<CAS_ROOT>/.quarantine/<full_hash_64>.stvn_cas.stvn.<timestamp>.<REASON>.quarantine`

### Forensic Quarantine Reason Taxonomy
| Reason Tag                        | Verification Gate Trigger | Description                                                                                 |
|:----------------------------------|:--------------------------|:--------------------------------------------------------------------------------------------|
| `EMPTY_PAYLOAD`                   | Storage I/O               | CAS file exists on disk with 0 bytes.                                                       |
| `CORRUPT_ENVELOPE`                | Outer Envelope            | Outer envelope fails `SYSTEM_DEFAULT` pure-IR compilation or `#domain "stvn_cas"` check.    |
| `INVALID_TUPLE_FORMAT`            | Outer Envelope            | Envelope payload is not a 2-element `:Tuple(:SchemaName :StvnDef)` (`INVALID_TUPLE_ELEMENTS` if non-string slots). |
| `INVALID_FILENAME_EXTENSION`      | Gate 1 Hygiene            | Embedded schema filename fails `.stvn_d` Gate 1 hygiene.                                    |
| `ILLEGAL_INCLUDES_IN_FLAT_SCHEMA` | Gate 2 Structure          | Inner flat schema contains a prohibited `:include` directive (`E005`).                      |
| `MALFORMED_INNER_STRUCTURE`       | Gate 2 Structure          | Inner document contains `:type` or `:body`, or omits `:defs` (`E031`).                      |
| `INVALID_INNER_AST`               | Pure-IR Compilation       | Inner schema fails syntax or semantic validation or contains raw tab characters (`E001`).   |
| `IDENTITY_MISMATCH`               | Gate 2 Identity           | Inner schema omits `:meta`, `#name`, or `#domain`, or mismatches filename stem slot 0 or slot 1. |
| `FLATTENING_ERROR`                | Flattener Pipeline        | `StvnSchemaFlattener` fails to normalize definitions.                                       |
| `HASH_MISMATCH`                   | Cryptographic CAS         | Recalculated SHA-256 shape hash does not match the 64-character filename hash.              |
| `CATALOG_CONFLICT`                | Catalog Bijectivity       | Unindexed shard collides with an existing `schema_name` in `version_catalog`.               |
