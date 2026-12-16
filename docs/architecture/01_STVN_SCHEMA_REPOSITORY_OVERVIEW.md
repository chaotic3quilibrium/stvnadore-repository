# STVN Architectural Specification: Schema Repository Server Overview

- **Document ID**: STVN-SPEC-REPO-01
- **Status**: Canonical Architecture Specification
- **Version**: 2.0.1
- **Compliance**: Mandatory for all STVN ecosystem server implementations.

---

**Table of Contents**

<!-- TOC -->
* [STVN Architectural Specification: Schema Repository Server Overview](#stvn-architectural-specification-schema-repository-server-overview)
  * [1. Purpose & Core Responsibilities](#1-purpose--core-responsibilities)
  * [2. Double-Gate Pure-IR Ingress Boundary](#2-double-gate-pure-ir-ingress-boundary)
    * [Perimeter Capacity Bounds](#perimeter-capacity-bounds)
    * [Gate 1: Filename Extension Hygiene](#gate-1-filename-extension-hygiene)
    * [Accumulating Pure-IR Compilation & Zero-Tab Invariant](#accumulating-pure-ir-compilation--zero-tab-invariant)
    * [Gate 2: Pure-IR Structure and Identity Invariants](#gate-2-pure-ir-structure-and-identity-invariants)
    * [Canonical Flattening & Exported Interface Retention](#canonical-flattening--exported-interface-retention)
  * [3. Content-Addressable Storage (CAS) Specification](#3-content-addressable-storage-cas-specification)
    * [2/64 Filesystem Sharding Layout](#264-filesystem-sharding-layout)
    * [Enum Subset CAS Invariant](#enum-subset-cas-invariant)
    * [CAS Envelope Document Format](#cas-envelope-document-format)
  * [4. Relational Schema Catalog (PostgreSQL & H2)](#4-relational-schema-catalog-postgresql--h2)
    * [Table: version_catalog](#table-version_catalog)
    * [Table: schema_source_audit](#table-schema_source_audit)
    * [Table: schema_symbol_catalog](#table-schema_symbol_catalog)
  * [5. REST API Specification](#5-rest-api-specification)
    * [1. Publish Schema (Dual-Mode Text or Binary)](#1-publish-schema-dual-mode-text-or-binary)
    * [2. Publish Binary Artifact (Dedicated Route)](#2-publish-binary-artifact-dedicated-route)
    * [3. Lookup Schema by Shape Signature](#3-lookup-schema-by-shape-signature)
    * [4. Retrieve CAS Schema Payload (Text or On-Demand Binary)](#4-retrieve-cas-schema-payload-text-or-on-demand-binary)
    * [5. HTTP Error Mapping Taxonomy](#5-http-error-mapping-taxonomy)
  * [6. Background Projection Sweeper & Quarantine Pipeline](#6-background-projection-sweeper--quarantine-pipeline)
    * [Forensic Quarantine Reason Taxonomy](#forensic-quarantine-reason-taxonomy)
<!-- TOC -->

---

## 1. Purpose & Core Responsibilities

The STVN Schema Repository is a high-throughput, non-blocking Content-Addressable Storage (CAS) and Relational Schema Catalog service. It provides:

1. **CPU-Bias-Free Perimeter Capacity Enforcement**: Validates textual payload character cardinality against `StvnVocabulary.DEFAULT_MAX_SIZE` (`16,777,216` Unicode code points) and wire frame byte length against `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES` (`67,108,864` UTF-8 bytes) before compilation.
2. **Double-Gate Pure-IR Ingress Boundary**: Enforces filename extension hygiene (`.stvn_d` and `.stvn_bd`), rejects modular schemas (`.stvn_di`) and unrecognized extensions, verifies Document Identity (`:meta`), compiles schemas into pure-IR `org.stvnadore.core.ir.StvnDocument` records with zero raw tabs (`E001` / `ERR_TAB_CHARACTER_FORBIDDEN`), and enforces flat definitions invariants (`:defs` only, zero `:include`, zero `:type`, zero `:body`).
3. **Accumulating Pure-IR Compilation**: Compiles schema definitions with zero ANTLR CST coupling through `StvnCompiler.compile(..., StvnParserConfig.DEFAULT)` for user ingress and `StvnCompiler.compile(..., StvnParserConfig.SYSTEM_DEFAULT)` for `#domain "stvn_cas"` envelope unpacking.
4. **Canonical Flattening & CAS Digesting**: Expands `:package` enclosures into Fully Qualified Nominal Identifiers (FQNIs), retains exported interfaces without dead-code pruning, applies unary `#strip`, elides `W003` tautological facets, derives structural shape signatures, and hashes the canonical output via SHA-256 with zero-bracket padding.
5. **Clean-Sheet 2/64 Content-Addressable Storage (CAS)**: Stores immutable `.stvn_cas.stvn` schema envelopes sharded across the filesystem using a deterministic 2/64 `<prefix_2>/<full_hash_64>.stvn_cas.stvn` layout.
6. **Lossless Relational Catalog & Pure-IR Symbol Projection**: Indexes nominal schema names, domains, flattened structural shape signatures, and pure-IR `StvnDefsCatalog` nominal types and typed constants (`BigInteger`, `BigDecimal`, 128-bit `#ns` `:TimeEpoch`, tripartite `:DateTime`) without 32-bit or 64-bit SQL numeric or timestamp truncation.
7. **Strict Immutability & Nominal Bijectivity ($1:1$ Law)**: Prohibits schema mutations and alias conflicts. Publishing an existing schema name with a different cryptographic hash or an existing hash under a different name returns `HTTP 409 Conflict`.
8. **Zero-Trust Binary Ingress & On-Demand Binary Retrieval**: Verifies hardware-accelerated CRC-32C trailers, Byte 4 wire framing (requiring Ephemeral Strategy `0x8` `SelfDescribingSchema` on ingress), Byte 5 `MetaControlByte` identity (`0b01` `#DEFS`), and header-versus-payload canonical equivalence; serves on-demand Strategy `0x8` `.stvn_bd` frames when clients request `Accept: application/stvn-bin`.
9. **Self-Healing Background Projection Sweeper**: Runs on a Java 21 Virtual Thread, scans 2/64 `.stvn_cas.stvn` envelopes, re-verifies pure-IR invariants and SHA-256 digests, restores missing relational rows across `version_catalog`, `schema_source_audit`, and `schema_symbol_catalog`, and isolates invalid files in `.quarantine/`.

Live Link: [POST /api/v1/schemas/{name}](https://mermaid.live/view#pako:eNqNVmtv4joQ_Ssj9wtI4RUooeg-RCG9ILULS2iv9jYr5CZD8N3EztoOW7bb_75yHhTQrfZ-ih_jM8dzxjN5IYEIkQzJJhbfgi2VGlYTX_ocAGAcM-T60SfFAISE2cSFRZxFjPvkMzQaf_zwyWLuraBFU9badVoq2GJCVeuF0wRfffIDppSHMcpHn3j53iJ7ipnalstQe2BSZzSG1VYiDVXdJ58rApVN6ac4uMSvGSpdMw4sSOk-FjSsG08ujxhH44glaYyFuyWmQjEt5L7YLuErFyp7iiRNtzDjkUSl4NEnE5E9xdj4i2qERSaxMVsetq9FxkMq90cs81DR9MUnC5QsQY2yMFND-O136PQdx7E7fRiLEGEhGNcKKA_NXt_ptAeDfg-u9xrVnz55PQY1BDovPsmJdIbgPmvkigkO033EkCPUmkrv-Do00hTDp7B-DjMWScriPC56x8uZbAbFAGpmdUGlQjkWfMOi5sS9Gd3frupndzQ07IqOPXwLTYhcM72H2jBBTS24KKS5CEVCGbfg4gvjIVxM3BvPgmGIGwVzHu9PiCIPj2UptDLCm9AeEpKmZS7MdyhNyuaySzmm6aNPpqvVAnq2DQ80ZiHVTHBXSiGh5rY7NrjL5Xo8WozGs9Wn9fzBXd7czv8-vuQbfA5gsHMJqv18UlrciTCLqTzSpNKC1UtSdyL8Ban2ZU5q9mF8ez9xvfViOZ_Ormcrd7KefVjf3I5W68l8fH_nfjgR45jHPZcYiIiz7xgekTFPle-MR_A0JiUj91n_glG3Y4Hb7tqWQXDb3d57fg8RKvPpEMMyqwqrCaMRF0qzQBnAFX1SlWKHpHyfzigIsiSLqcawwn0DhFum9Il6J57HMVKepyjMlpWS9vFN7NLykL5CgoeB8Q93TCVUB9uS7Cz8ZdjKeHXL7-A8bvZ53G5iqjXyojDqHS-q1WG1uSlGUFvQ4AuNUFlwobRkqQX5M6ufFbLDyeLRjLwJi1AZvb3pqGFf9mFMueAsoDEUW1Dr9xqm5sMWnyGgakrV9iSiFUgF-eiTGxajt1cakzFVnhaSRgg1u9XvgbelMmQ8GkIqccOe13ZrS9V23e8VLyOgKh-cucjBJ9ePPlkIpSOJ3sdbE8WpDbUdSpPO64BqGovIgqK9rJXIZIBrmoVMvy3ukycRV7b19wr9NQ2-RNLUZ1Prj2anjeis-HnfENNcrCXGufg0Xkjxb5Ew5e5bT_QCyuH02mBCl6f_eOT9B3SVuGUazzPTR7xP3sq9W5cVOW8bM25ELlcMXOX8XcgyNfLTDyjZZg9lTvyv40tUWkiEcRHYHMbLYw1L8S2_0eT6_eN5u7ihLDZv0ehK1fbkgX3MqKRcF627-fUwax1JgDwkFokkC8lQywwtkqBMqJmSF2PiE73FBH0yBJ9IDLPnRiBiIX3i81dikZTyf4RIqtNSZNGWDDc0VmiRLA2pzmuLpG8myEPTEjOuyfAyRyDDF_JMhg170GwP-ldX7a5z1bnsO3bPInsybFz2mlc9p9ftdhzbdjqXzqtFvude7ebVwHGcfr9tD3q24_QtgqH5K7krfr_yv7DXnzk_F38)

TinyURL Link: [POST /api/v1/schemas/{name}](https://tinyurl.com/4t5ad3hj)

```mermaid
flowchart TD
    Client["Client or IDE Plugin"] -->|"POST /api/v1/schemas/{name}"| Handler["SchemaPublishHandler (Virtual Threads)"]
    Handler -->|"PublishRequest(name, payload)"| Engine["SimpleSchemaRepositoryEngine"]

    subgraph Ingress ["Double-Gate Pure-IR Ingress Boundary"]
        Cap{"Perimeter Bounds: <= 16777216 Code Points and <= 67108864 Bytes?"}
        Gate1{"Gate 1: Extension Hygiene (.stvn_d or .stvn_bd)?"}
        Compile["StvnCompiler.compile (StvnParserConfig.DEFAULT)"]
        Gate2{"Gate 2: Pure-IR Identity (:meta, #name, #domain, #kind #DEFS, :defs Only)?"}
    end

    Engine --> Cap
    Cap -->|"Overflow"| ErrCap["HTTP 422 ValidationError (E012 ERR_CAPACITY_OVERFLOW)"]
    Cap -->|"Valid"| Gate1
    Gate1 -->|"Modular Extension (.stvn_di)"| ErrMod["HTTP 422 ValidationError (E005 ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT)"]
    Gate1 -->|"Unrecognized Extension or Invalid Stem"| ErrExt["HTTP 422 ValidationError (E031, E032, or E034)"]
    Gate1 -->|"Valid"| Compile
    Compile -->|"Diagnostics or Tabs"| ErrCompile["HTTP 422 ValidationError (Accumulated CompileDiagnostic List)"]
    Compile -->|"Clean Pure IR"| Gate2
    Gate2 -->|"Identity or Section Mismatch"| ErrId["HTTP 422 ValidationError (E031 or E033 or E038)"]
    Gate2 -->|"Valid"| Flattener["StvnSchemaFlattener.flatten (Packages, #strip, :meta)"]

    Flattener --> CASDigest["SHA-256 Canonical Digest (64-char hex casHash)"]
    CASDigest --> CAS["FileSystemCasStorage (2/64 Sharding: prefix_2/hash_64.stvn_cas.stvn)"]
    CAS --> DB["PostgreSQL or H2 (version_catalog, schema_source_audit, schema_symbol_catalog)"]

    subgraph Background ["Background Virtual Thread"]
        Sweeper["RelationalProjectionSweeper"] -->|"Scan .stvn_cas.stvn Files"| CAS
        Sweeper -->|"Compile Outer SYSTEM_DEFAULT and Inner DEFAULT"| Sweeper
        Sweeper -->|"Flatten and Verify SHA-256"| Sweeper
        Sweeper -->|"Restore Catalog and Symbol Rows"| DB
        Sweeper -->|"Gate Failure or Hash Mismatch"| Quarantine[".quarantine/"]
    end
```

---

## 2. Double-Gate Pure-IR Ingress Boundary

### Perimeter Capacity Bounds
All incoming schema payloads satisfy CPU-bias-free STVN 2.0.0 perimeter bounds prior to compilation:
* Textual `.stvn_d` documents must not exceed `StvnVocabulary.DEFAULT_MAX_SIZE` (`16,777,216` Unicode code points) or `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES` (`67,108,864` UTF-8 bytes).
* Binary `.stvn_bd` frames must not exceed `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES` (`67,108,864` bytes, `64 MiB`), and embedded Strategy `0x8` schema text must not exceed `StvnVocabulary.DEFAULT_MAX_SIZE` code points.
* Payloads exceeding either bound return `PublishResult.ValidationError` (`HTTP 422`) with `CompileDiagnostic` `E012` (`ERR_CAPACITY_OVERFLOW`).

### Gate 1: Filename Extension Hygiene
All incoming flat schemas must carry an approved hermetic schema extension:
* `schemaName.endsWith(".stvn_d")` for textual schemas or `schemaName.endsWith(".stvn_bd")` for binary schemas.
* Submissions carrying modular definition extension `.stvn_di` fail closed with `E005` (`ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT`).
* Submissions carrying unrecognized or purged extensions fail closed with `E034` (`ERR_LEGACY_FILE_EXTENSION_PURGED`).
* Submissions carrying instance extensions (`.stvn`, `.stvn_b`, `.stvn_i`) fail closed with `E031` (`ERR_DOCUMENT_KIND_MISMATCH`).
* Submissions carrying bare dotfiles or `>= 3` stem segments fail closed with `E032` (`ERR_INVALID_FILENAME_STEM`).

### Accumulating Pure-IR Compilation & Zero-Tab Invariant
The engine compiles textual schemas via `StvnCompiler.compile(sourceText, schemaName, StvnParserConfig.DEFAULT)` and binary frames via `StvnCompiler.compile(binaryPayload, schemaName, StvnParserConfig.DEFAULT)`:
* Multi-error accumulation reports all independent syntax and semantic diagnostics (`E001`–`E040`) in a single response with exact 1-based line, 0-based column, and half-open `[startOffset, endOffset)` coordinates.
* Raw horizontal tab characters (`\t`, `U+0009`) outside fenced string literals fail compilation with `E001` (`ERR_TAB_CHARACTER_FORBIDDEN`).
* Reserved `stvn_*` system domains fail closed under `StvnParserConfig.DEFAULT` with `E038` (`ERR_RESERVED_DOMAIN_PROHIBITED`).
* Signed negative-zero literals (`-0`, `-0x0`, `-0b0`, `-0o0`, `-0.0`, `-0.00`, `-0.0e0`) and continuous IEEE-754 `roundTiesToEven` subnormal zero-ties (`0 < |v| <= 2^-150` on `{ #size 32 } :Float`; `0 < |v| <= 2^-1075` on 64-bit `:Float`) across metadata facets and `#CONST` declarations fail closed with `E009` (`ERR_INVALID_NUMERIC_LITERAL`) prior to CAS or relational persistence.
* Direct-package `:use` sub-package isolation (`E030` / `UNDEFINED_TYPE`), unknown reserved `:use` package targets (`E035` / `ERR_UNRESOLVED_PACKAGE_IN_HERMETIC_DOCUMENT`), spoofed `:package :org/stvnadore/*` enclosures (`E037` / `ERR_RESERVED_PACKAGE_PROHIBITED`), and Two-Tier IEEE-754 & RFC 8259 JSON Prelude constraints (`E008` `TRAIT_VIOLATION`, `E009` `ERR_INTEGER_OVERFLOW`, `E012` `ERR_CONSTRAINT_VIOLATION`, `E027` `ERR_INCOMPATIBLE_NOMINAL_TYPE`) fail closed across the four-package (`55`-symbol) Standard Library Prelude (`:org/stvnadore/prelude`, `:org/stvnadore/prelude/meta`, `:org/stvnadore/prelude/ieee754`, `:org/stvnadore/prelude/ieee754/bits`).

### Gate 2: Pure-IR Structure and Identity Invariants
Following compilation into `org.stvnadore.core.ir.StvnDocument`, the engine verifies Document Identity and structural invariants:
* **Mandatory `:meta` Block:** Every schema document must declare an explicit `:meta` block. Missing `:meta` blocks fail closed with `E031` (`ERR_SCHEMA_IDENTITY_MISMATCH`).
* **Explicit `#name` and `#domain`:** `:meta` must declare non-empty `#name` and `#domain` values matching `^[a-zA-Z0-9_-]{1,64}$`. Anonymous `:meta` blocks fail closed with `E031` (`ERR_SCHEMA_IDENTITY_MISMATCH`) pinned directly to `StvnDocumentMeta.sourceSpan()`.
* **Kind Enforcement:** `:meta` must declare `#kind #DEFS` (`StvnDocumentKind.DEFS`). Top-level `#kind #BODY` fails closed with `E031` (`ERR_DOCUMENT_KIND_MISMATCH`).
* **Stem Slot 0 Matching:** Declared `#name` must equal stem slot 0 of the filename. Core warning `W001` (`WARN_DOCUMENT_NAME_MISMATCH`) promotes to repository Gate 2 error `E031` (`ERR_SCHEMA_IDENTITY_MISMATCH`) preserving exact token coordinates.
* **Stem Slot 1 Matching:** When the filename includes a domain segment in stem slot 1 (`<name>.<domain>.stvn_d`), declared `#domain` must match stem slot 1 (`E033` / `ERR_DOCUMENT_DOMAIN_MISMATCH`).
* **Structural Purity:** `StvnDocument` must satisfy `hasDefsSection() && !hasRootType() && !hasPayload() && !hasIncludes()`.

### Canonical Flattening & Exported Interface Retention
* `StvnSchemaFlattener.flatten(Map.of(flattenerName, sourceText), flattenerName)` resolves `:package` enclosures and `:use` bindings (`#strip` and explicit alias maps) into Fully Qualified Nominal Identifiers (FQNIs), excludes all `55` implicit Standard Library Prelude symbols (`47` nominal types and `8` regex constants), elides `W003` tautological facets, and incorporates the collapsed `:meta` block.
* Flat definition schemas (`.stvn_d`) retain all exported package interface definitions without dead-code elimination.
* The 64-character lowercase hexadecimal CAS address is computed as:
  $$\text{CAS Hash} = \text{SHA-256}(\text{shapeSignature.getBytes(StandardCharsets.UTF\_8)})$$

---

## 3. Content-Addressable Storage (CAS) Specification

### 2/64 Filesystem Sharding Layout
All schemas (including binary `.stvn_bd` uploads) persist to disk as canonical `.stvn_cas.stvn` envelopes addressed by their 64-character lowercase hexadecimal SHA-256 hash:
* **Directory Prefix (2 hex characters)**: `<CAS_ROOT>/<hash[0..2]>/`
* **Filename (64 hex characters + extension)**: `<hash[0..64]>.stvn_cas.stvn`
* **Example Path**: `data/cas/ba/ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad.stvn_cas.stvn`

### Enum Subset CAS Invariant
`StvnSchemaFlattener` normalizes enum subset metadata (`#filterIncl`, `#filterExcl`, variant lists) into the deterministic shape signature. This guarantees:
$$\text{CAS}(:\text{RootEnum}) \ne \text{CAS}(:\text{SubsetEnum})$$
Physical CAS envelopes for subsets and parents remain isolated under distinct 2/64 sharded paths.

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
| Column            | Type                     | Constraints                | Description                                       |
|:------------------|:-------------------------|:---------------------------|:--------------------------------------------------|
| `schema_name`     | VARCHAR(255)             | PRIMARY KEY                | Nominal schema identifier (`*.stvn_d` / `*.stvn_bd`) |
| `domain`          | VARCHAR(255)             | NOT NULL DEFAULT 'default' | Bounded logical identity namespace                |
| `shape_signature` | TEXT                     | NOT NULL                   | Canonical flattened structural shape signature    |
| `cas_hash`        | VARCHAR(64)              | NOT NULL, UNIQUE           | Cryptographic SHA-256 CAS address                 |
| `created_at`      | TIMESTAMP WITH TIME ZONE | DEFAULT CURRENT_TIMESTAMP  | Initial registration timestamp                    |

Indexes:
* `CREATE INDEX IF NOT EXISTS idx_version_catalog_domain_name ON version_catalog (domain, schema_name);`
* `CREATE INDEX IF NOT EXISTS idx_version_catalog_cas_hash ON version_catalog (cas_hash);`
* `CREATE INDEX IF NOT EXISTS idx_version_catalog_shape ON version_catalog (shape_signature);`

### Table: schema_source_audit
| Column        | Type                             | Constraints               | Description                     |
|:--------------|:---------------------------------|:--------------------------|:--------------------------------|
| `audit_id`    | BIGINT GENERATED ALWAYS AS IDENTITY | PRIMARY KEY            | Monotonic audit sequence number |
| `schema_name` | VARCHAR(255)                     | NOT NULL, FOREIGN KEY     | Registered schema name (`ON DELETE RESTRICT`) |
| `cas_hash`    | VARCHAR(64)                      | NOT NULL                  | Content hash                    |
| `source_text` | TEXT                             | NOT NULL                  | Author-submitted source code    |
| `created_at`  | TIMESTAMP WITH TIME ZONE         | DEFAULT CURRENT_TIMESTAMP | Publication timestamp           |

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

Index:
* `CREATE INDEX IF NOT EXISTS idx_schema_symbol_catalog_fqni ON schema_symbol_catalog (symbol_fqni);`

`JdbcIndexRepository.save` projects strictly user-declared `:Type` and `#CONST` entries (including definitions referencing `:org/stvnadore/prelude/ieee754` and `:org/stvnadore/prelude/ieee754/bits`), inserting `0` of the `55` Standard Library Prelude symbols and rolling back atomically with `IllegalStateException` on any forged Prelude FQNI or prohibited non-finite / negative-zero `StvnValue.StvnFloat` state.

---

## 5. REST API Specification

### 1. Publish Schema (Dual-Mode Text or Binary)
* **Method**: `POST`
* **Path**: `/api/v1/schemas/{name}`
* **Headers**: `Content-Type: application/stvn` OR `application/stvn-bin` (or `application/octet-stream`)
* **Body**: Raw STVN schema source code (`.stvn_d`) or Strategy `0x8` compiled binary definitions frame (`.stvn_bd`).
* **Status Codes**:
  * `201 Created`: Schema published, packaged into 2/64 `.stvn_cas.stvn`, and projected into relational tables.
  * `200 OK`: Idempotent publication (exact name and hash match).
  * `202 Accepted`: CAS write succeeded; relational indexing queued for background sweeper.
  * `400 Bad Request`: Empty binary payload, corrupt magic header bytes, or framing decode failure.
  * `409 Conflict`: Mutation rejected (name exists with different hash) or alias collision (hash exists under different name).
  * `415 Unsupported Media Type`: Request `Content-Type` is not supported.
  * `422 Unprocessable Entity`: Capacity overflow (`E012`), Gate 1 or Gate 2 violation, compiler diagnostics, CRC-32C mismatch, or non-`0x8` binary strategy.

### 2. Publish Binary Artifact (Dedicated Route)
* **Method**: `POST`
* **Path**: `/api/v1/artifacts/binary/{name}`
* **Headers**: `Content-Type: application/stvn-bin` (or `application/octet-stream`)
* **Body**: Strategy `0x8` compiled STVN binary definitions stream (`.stvn_bd`).
* **Status Codes**: Identical to binary mode on `POST /api/v1/schemas/{name}`.

### 3. Lookup Schema by Shape Signature
* **Method**: `GET`
* **Path**: `/api/v1/schemas/{name}/shapes/{signature}`
* **Status Codes**:
  * `200 OK`: Returns JSON `{"schemaName": "...", "shapeSignature": "...", "casHash": "...", "domain": "..."}`.
  * `404 Not Found`: No schema registered with given name and shape.

### 4. Retrieve CAS Schema Payload (Text or On-Demand Binary)
* **Method**: `GET`
* **Path**: `/api/v1/schemas/cas/{hash}`
* **Headers**:
  * `Accept: application/stvn` (default): Returns unwrapped UTF-8 `.stvn_d` schema source (`Content-Type: application/stvn`).
  * `Accept: application/stvn-bin`: Returns an on-demand Strategy `0x8` `.stvn_bd` binary definitions frame with CRC-32C trailer (`Content-Type: application/stvn-bin`), including schemas referencing `:QuietNanTag` / `:SignalingNanTag` discriminated multi-tuple `:Ieee754BitExact32` and `:Ieee754BitExact64` unions and recursive `:JsonValue` definitions.
* **Status Codes**:
  * `200 OK`: Schema payload returned in the negotiated media type.
  * `400 Bad Request`: Hash parameter is not a 64-character hexadecimal string.
  * `404 Not Found`: CAS file not found on disk.

### 5. HTTP Error Mapping Taxonomy
| Status Code | Status Name            | Root Cause                                                                                                            |
|:------------|:-----------------------|:----------------------------------------------------------------------------------------------------------------------|
| `400`       | Bad Request            | Empty payload, invalid STVN magic header bytes, or non-64 hex char hash.                                              |
| `404`       | Not Found              | Schema shape signature or CAS hash not found.                                                                         |
| `409`       | Conflict               | Schema name exists with different hash, or hash exists under different name ($1:1$ Nominal Bijectivity violation).   |
| `415`       | Unsupported Media Type | Missing or unsupported `Content-Type` header.                                                                         |
| `422`       | Unprocessable Entity   | Capacity overflow (`E012`), Gate 1/2 violation, compiler errors (`E001`–`E040`), CRC-32C mismatch, or non-`0x8` frame.|
| `200`       | OK                     | Idempotent duplicate submission.                                                                                      |
| `201`       | Created                | Successful schema registration, CAS write, and lossless pure-IR relational projection.                                |
| `202`       | Accepted               | CAS write succeeded; relational catalog update deferred to background sweeper.                                        |

---

## 6. Background Projection Sweeper & Quarantine Pipeline

`RelationalProjectionSweeper` executes every 60 seconds on a Java 21 Virtual Thread:
1. Scans `<CAS_ROOT>` via `FileSystemCasScanner`, enumerating strictly 64-character lowercase hex `.stvn_cas.stvn` envelopes outside `.quarantine/`.
2. Checks whether each CAS hash exists in `version_catalog`.
3. When missing:
   - Compiles the outer envelope via `StvnCompiler.compile(envelopeText, casHash + ".stvn_cas.stvn", StvnParserConfig.SYSTEM_DEFAULT)`, verifying `#domain "stvn_cas"`, `#kind #BODY`, `#name == casHash`, and `:Tuple(:SchemaName :StvnDef)`.
   - Enforces **Gate 1**: embedded schema filename must end with `.stvn_d`.
   - Performs **Pure-IR Compilation**: compiles inner source via `StvnCompiler.compile(innerSourceText, schemaName, StvnParserConfig.DEFAULT)`.
   - Enforces **Gate 2**: verifies explicit `#name`, `#domain`, `#kind #DEFS`, zero `W001` name mismatch, and `hasDefsSection() && !hasRootType() && !hasPayload() && !hasIncludes()`.
   - Derives canonical shape signature via `StvnSchemaFlattener.flatten(...)` and computes its SHA-256 CAS address.
   - Verifies that the computed SHA-256 digest matches the 64-character filename hash.
   - Restores the catalog, source audit, and `schema_symbol_catalog` rows via `indexRepository.save(metadata, innerSourceText, innerDoc.defs())`.
4. When an envelope fails any verification step, relocates the file atomically into:
   `<CAS_ROOT>/.quarantine/<full_hash_64>.stvn_cas.stvn.<timestamp>.<REASON>.quarantine`

### Forensic Quarantine Reason Taxonomy
| Reason Tag                        | Verification Gate Trigger | Description                                                                                 |
|:----------------------------------|:--------------------------|:--------------------------------------------------------------------------------------------|
| `EMPTY_PAYLOAD`                   | Storage I/O               | CAS file exists on disk with 0 bytes.                                                       |
| `CORRUPT_ENVELOPE`                | Outer Envelope            | Outer envelope fails `SYSTEM_DEFAULT` pure-IR compilation or `#domain "stvn_cas"` check.    |
| `INVALID_TUPLE_FORMAT`            | Outer Envelope            | Envelope payload is not a 2-element `:Tuple(:SchemaName :StvnDef)` (`INVALID_TUPLE_ELEMENTS` if non-string slots). |
| `INVALID_FILENAME_EXTENSION`      | Gate 1 Hygiene            | Embedded schema filename does not end with `.stvn_d`.                                       |
| `ILLEGAL_INCLUDES_IN_FLAT_SCHEMA` | Gate 2 Structure          | Inner flat schema contains a prohibited `:include` directive (`E005`).                      |
| `MALFORMED_INNER_STRUCTURE`       | Gate 2 Structure          | Inner document contains `:type` or `:body`, or omits `:defs` (`E031`).                      |
| `INVALID_INNER_AST`               | Pure-IR Compilation       | Inner schema fails syntax or semantic validation or contains raw tab characters (`E001`).   |
| `IDENTITY_MISMATCH`               | Gate 2 Identity           | Inner schema omits `:meta`, `#name`, or `#domain`, or mismatches filename stem slot 0.      |
| `FLATTENING_ERROR`                | Flattener Pipeline        | `StvnSchemaFlattener` fails to normalize definitions.                                       |
| `HASH_MISMATCH`                   | Cryptographic CAS         | Recalculated SHA-256 shape hash does not match the 64-character filename hash.              |
