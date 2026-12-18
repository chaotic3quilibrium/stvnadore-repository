# STVN Architecture Specification: Schema Repository Server & CAS Catalog Invariants

**Document ID:** `STVN-SPEC-REPO-02`  
**Status:** Canonical Architecture Specification  
**Version:** `2.0.1`  
**Target Repository:** `ij_stvnadore_repository` (`stvnadore-repository`)  
**Target Version Baseline:** `2.0.1`  
**Governing Standard:** Simplified Technical English (STE-01 through STE-07)  
**Foundational Baselines:** `STVN_LANGUAGE_SPEC.md` (v2.0.1), `STVN-VOP-MANIFESTO.md`  

---

**Table of Contents**

<!-- TOC -->
* [STVN Architecture Specification: Schema Repository Server & CAS Catalog Invariants](#stvn-architecture-specification-schema-repository-server--cas-catalog-invariants)
  * [1. Scope & Ecosystem Authority](#1-scope--ecosystem-authority)
    * [1.1 The Ecosystem Role of the Schema Repository](#11-the-ecosystem-role-of-the-schema-repository)
    * [1.2 Division of Architectural Authority](#12-division-of-architectural-authority)
    * [1.3 Strict Payload & Intermediate File Exclusions (Non-Goals)](#13-strict-payload--intermediate-file-exclusions-non-goals)
  * [2. The Nominal Bijectivity Invariant ($1:1$ Law)](#2-the-nominal-bijectivity-invariant-11-law)
    * [2.1 The Bijectivity Theorem](#21-the-bijectivity-theorem)
    * [2.2 Opaque Nominal Preimage Invariant](#22-opaque-nominal-preimage-invariant)
    * [2.3 Binary Strategy `0x7` Resolution & Content Negotiation Invariant](#23-binary-strategy-0x7-resolution--content-negotiation-invariant)
    * [2.4 Non-Blocking Tautology Governance (W003) & CAS Invariance](#24-non-blocking-tautology-governance-w003--cas-invariance)
  * [3. Dual-Tier Storage Architecture](#3-dual-tier-storage-architecture)
    * [3.1 Physical CAS Storage Tier](#31-physical-cas-storage-tier)
      * [3.1.1 2/64 Hexadecimal Sharding Layout](#311-264-hexadecimal-sharding-layout)
      * [3.1.2 CAS Envelope Document Format](#312-cas-envelope-document-format)
    * [3.2 Relational Catalog Tier](#32-relational-catalog-tier)
      * [3.2.1 Table: `version_catalog`](#321-table-version_catalog)
      * [3.2.2 Mandate for `uq_version_catalog_cas_hash`](#322-mandate-for-uq_version_catalog_cas_hash)
      * [3.2.3 Table: `schema_source_audit`](#323-table-schema_source_audit)
      * [3.2.4 Table: `schema_symbol_catalog`](#324-table-schema_symbol_catalog)
  * [4. Ingress State Machine & Conflict Calculus](#4-ingress-state-machine--conflict-calculus)
    * [4.1 Ingress Conflict Calculus Matrix](#41-ingress-conflict-calculus-matrix)
  * [5. Ingress Gates & Presentation Sanitization](#5-ingress-gates--presentation-sanitization)
    * [5.1 Perimeter Capacity Bounds](#51-perimeter-capacity-bounds)
    * [5.2 Gate 1: Filename Extension Hygiene](#52-gate-1-filename-extension-hygiene)
    * [5.3 Gate 2: Pure-IR Document Identity & Bijectivity Enforcement](#53-gate-2-pure-ir-document-identity--bijectivity-enforcement)
    * [5.4 Gate 3: Canonical CAS Hashing & Preimage Calculation](#54-gate-3-canonical-cas-hashing--preimage-calculation)
    * [5.5 Flat Schema Pure-IR Structure Invariant](#55-flat-schema-pure-ir-structure-invariant)
  * [6. Forensic Reconciliation & Projection Sweeper](#6-forensic-reconciliation--projection-sweeper)
    * [6.1 Sweeper Reconciliation Lifecycle](#61-sweeper-reconciliation-lifecycle)
    * [6.2 Forensic Quarantine Isolation](#62-forensic-quarantine-isolation)
      * [Quarantine Failure Reasons:](#quarantine-failure-reasons)
  * [7. Compliance Verification Checklist](#7-compliance-verification-checklist)
<!-- TOC -->

---

## 1. Scope & Ecosystem Authority

### 1.1 The Ecosystem Role of the Schema Repository

The STVN Schema Repository (`stvnadore-repository`) provides authoritative Content-Addressable Storage (CAS) and relational indexing services for the Strongly Typed Value Notation (STVN) ecosystem. The repository acts as the single source of truth for compiled schemas, nominal type declarations, Document Identity (`:meta`), lossless pure-IR symbol projection, and binary wire framing contracts.

Live Link: [The Ecosystem Role of the Schema Repository](https://mermaid.live/view#pako:eNp1k9Fum0AQRX9lNE-OBA6xMbZ5iOQ6xLGUxNRLLbXZKprCBJBg110gDU3y7xW4VlKpedzZmXPv3dU8Y6wTRh8fCv0rzsjUEF1IIxUAwDWpVOw5vpMoot3t_fXidvVlsQruRRgsh2UCA9Gqmp4sWBkqSzIWhI1hWG8tWOqE4-pE4newh_b5i8SVfmSjKojaPUOUsTatxBfY8l6_F9kG4Uaso83265vMciFA1NpQyhYsqaZCpxasVWq4qmBFNfdKR9-7TfiXZu82oX2zuF1fBiLaHFiktMpjKmBHRcMQ_GzyRypYxfw_t2v1SCYnVVfvzXZKR7VjDWz7HAKV5oo79bzcFyzijEvqOqq81qY9XL-z-s_wciHuJIZZW_X-utSXecF9dIbB6NRzQWRkklylJx9CDs9zJ3HLBdW5Vh3qUIRBqKs6NSw-X8MpXI0-pARJ2qfo_YfNjyKvsitSScEGBttARPBJNyoh03YItDA1eYJ-bRq2sGRTUnfE5w4tsc64ZIk-SDScNE92rAttJEr1ihbuSX3TujxOG92kGfoPVFRsYbNPqOaLnFJDby2sEjZL3aga_UlPQP8Zn9CfusPJeDabuFNvPBp7ztjCFv3peOhMpjPHddyx43kj99XC372kM5xN3fl8Pp-eOWezmedZyEn3VTeHtei34_UPebkCWw)

TinyURL Link: [The Ecosystem Role of the Schema Repository](https://tinyurl.com/3jcbzemy)

```mermaid
flowchart TD
    LangSpec["STVN_LANGUAGE_SPEC.md (Syntax, Grammar, Pure IR, Codecs)"] -.->|"Governs Type Theory"| RepoSpec["STVN_REPOSITORY_SPEC.md (CAS Storage, Catalog, Ingress Gates)"]
    VOP["STVN-VOP-MANIFESTO.md (Canonical Value Equivalence)"] -.->|"Governs Invariants"| RepoSpec

    RepoSpec --> Engine["SimpleSchemaRepositoryEngine"]
    RepoSpec --> CAS["Physical CAS File Store (2/64 Sharding)"]
    RepoSpec --> Catalog["Relational Catalog (PostgreSQL / H2)"]
    RepoSpec --> Edge["SchemaPublishHandler (REST Boundary)"]
```

### 1.2 Division of Architectural Authority

The STVN ecosystem divides architectural governance between two authoritative specifications:

1. **`STVN_LANGUAGE_SPEC.md` Governance Scope:**
   - Syntax and formal ANTLR grammar definitions (`StvnLexer.g4`, `StvnParser.g4`).
   - Pure Canonical Intermediate Representation (`org.stvnadore.core.ir.StvnDocument`, `StvnDefsCatalog`, `StvnSchema`, `StvnValue`) and lowering rules.
   - Document Identity (`:meta`) grammar, metadata control bytes, and hermetic definition schemas.
   - Four-package (`55`-symbol) Standard Library Prelude declarations (`:org/stvnadore/prelude`, `:org/stvnadore/prelude/meta`, `:org/stvnadore/prelude/ieee754`, and `:org/stvnadore/prelude/ieee754/bits`).
   - Binary serialization strategies (`BinaryEncodingStrategy`), Byte 4 and Byte 5 framing, and memory-mapped reader APIs.

2. **`STVN_REPOSITORY_SPEC.md` Governance Scope:**
   - Physical Content-Addressable Storage (CAS) envelope formatting and sharded directory layouts (`.stvn_cas.stvn`).
   - Relational catalog schema design (`version_catalog`, `schema_source_audit`, `schema_symbol_catalog`), lossless pure-IR symbol projection, domain indexing, and unique constraint invariants.
   - HTTP ingress boundary gates (Gate 1 filename hygiene, Gate 2 document identity verification), payload sanitization, capacity bounds, and diagnostic status mappings.
   - Nominal identity hashing and the Nominal Bijectivity Invariant ($1:1$ Law).
   - Forensic recovery, projection sweeping, and quarantine protocols (`.quarantine`).

### 1.3 Strict Payload & Intermediate File Exclusions (Non-Goals)

The schema repository is strictly a Content-Addressable Storage (CAS) registry for nominal schema definitions. It is NOT an arbitrary document or payload database.

The following document categories are strictly excluded from repository ingestion:
1. **Instance Data Documents (`.stvn`, `.stvn_b`):** Contain runtime data values. Data instances must never be registered in the schema catalog.
2. **Modular Schema Definitions (`.stvn_di`):** Contain `:include` directives. Clients must flatten modular schemas into hermetic definition units prior to publication (`E005` / `ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT`).
3. **Unrecognized Non-Standard Extensions:** Any extension outside `.stvn_d` and `.stvn_bd` fails closed at Gate 1 (`E031` / `E034`).

The repository accepts exclusively hermetic, flattened definition schema units:
- `.stvn_d` for canonical text definitions.
- `.stvn_bd` for self-describing binary definitions.

---

## 2. The Nominal Bijectivity Invariant ($1:1$ Law)

### 2.1 The Bijectivity Theorem

In the STVN ecosystem, nominal typing makes schema identity an intrinsic component of the schema value. Physical wire formats, specifically Binary Encoding Strategy `0x7` (`ExplicitSha256`), transmit a 32-byte cryptographic hash in the stream header to identify the framing schema. Wire decoders resolve the schema by looking up this hash in the repository.

To guarantee deterministic wire decoding and prevent type confusion, the repository enforces a strict bijection between nominal schemas and CAS hashes:

$$f: \text{NominalSchema} \longleftrightarrow \text{CAS Hash}$$

Under this theorem:
1. Every distinct nominal schema maps to exactly one deterministic SHA-256 CAS hash.
2. Every SHA-256 CAS hash maps to exactly one authoritative nominal schema name.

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

Both schemas define a 64-bit unsigned integer. However, `:UserId` and `:AccountId` represent distinct domain concepts. Furthermore, their `:meta` blocks declare distinct `#name` values.

The repository mandates that `StvnSchemaFlattener` incorporate the collapsed hermetic `:meta` block, fully qualified nominal identifier, namespace path, and metadata facets into the SHA-256 digest preimage using zero-bracket padding. Consequently:

$$\text{SHA-256}(\text{UserIdentity.identity.stvn\_d}) \neq \text{SHA-256}(\text{AccountIdentity.identity.stvn\_d})$$

### 2.3 Binary Strategy `0x7` Resolution & Content Negotiation Invariant

Binary Strategy `0x7` wire framing requires exact schema resolution. When a decoder receives a binary payload with Byte 4 Bit 7 set and an `ExplicitSha256` header, the decoder executes:

$$\text{GET /api/v1/schemas/cas/}\{hash\}$$

The endpoint supports content negotiation across canonical textual and binary definition representations:
- `Accept: application/stvn` returns the unwrapped `.stvn_d` UTF-8 schema source text.
- `Accept: application/stvn-bin` encodes and returns a Strategy `0x8` (`SelfDescribingSchema`) `.stvn_bd` binary definitions frame with CRC-32C trailer on demand via `StvnBinaryEncoder.encodeDefinitionsText`.

If the repository permitted multiple nominal schema names to register the same content hash, resolution would become non-deterministic. Non-deterministic resolution violates Value-Oriented Programming (VOP) Canonical Equivalence and causes deserialization failures.

### 2.4 Non-Blocking Tautology Governance (W003) & CAS Invariance

Under STVN 2.0.0, redundant or tautological metadata facets (for example `#size 32` on signed `:Int` or `{ #unsigned } :Int`, `#minIncl 0` on unsigned integers, `#size 64` on continuous `:Float`, or default traits) emit non-blocking warning `W003` (`WARN_REDUNDANT_METADATA_FACET`). During pure-IR lowering (`StvnCompiler.compile`) and canonical flattening (`StvnSchemaFlattener`), semantic normalization elides these redundant facets. Consequently, nominal schemas containing redundant surface syntax converge to bitwise-identical SHA-256 CAS addresses as their clean canonical counterparts. Re-submitting a schema with redundant surface syntax resolves idempotently (`HTTP 200 OK`) without violating `CONSTRAINT uq_version_catalog_cas_hash UNIQUE (cas_hash)`.

---

## 3. Dual-Tier Storage Architecture

The repository coordinates two persistence tiers: the immutable physical Content-Addressable Storage (CAS) tier and the relational metadata catalog tier.

Live Link: [Dual-Tier Storage Architecture](https://mermaid.live/view#pako:eNqNlG9v0zAQxr-KdbwBKc1C038ECamkCapgo0s3ENSocuNrY-Hame2Mla7fHSVtR7UB4l3ucve7x09y3kKuOUIES6l_5AUzjlyNqKGKEEJyyawd4ZLkzJKlkDJ6lgzSbvLKs87o7xg9ayf9Udg-hK0fgrsiapd3r58Q-OIICNN2OnoAvOz2unHwH4BcClTuAEnTNEyCB0iS9uLgL5AjKG76ZxTGamXQ2kOCwrcoig7wVuvNPYVJtZDCFiTDmwqto3BPErUSCmcUpmJdSpzmBa5ZhqW2wmmz2b-m8O04bJ848F765LMRDsm0YIYjJ4m6RalLrMnxcDqjMCk2VuRM1iFJhUQyddrgQRyzf-S2fTJWFo0j10rcVEgyzLXhNXX0dkYhQ8mc0IpJMmKOLZhFEjPHpF7twXxxapCtFivDyoI8knMl0FA4VjVWDqe1hP15JswVMwqcOXaWM3u2LQ0uxd28vTvbLisp5wWzxbzX2fnW3ap5zmzz8ORop-DLihmm3N7yB7J_85D-J9rfOrvzt1kynH682J10PZmJiv_FgRPvDpb9wYfR20btp3hG4RaNFboWsa9-PsnG58PsC3mffCG2-V_miq3RI9cX48vrpF6pRv-L02_xiDwdzigcmq2uTI5zVnHhyPP0Y5aM3108pv8TFp_ANuuFlr_FftDWynopJpXB1jgjV5sSLWGKk1gr65hy9gkbFQcPVkZwiJyp0IM1mjWrQ9jWJRRcgWukEBEKBnl118q11LWLagcelEx91Xp97Da6WhUQLZm06EFVcuZwJNjKsN8lqDiaWFfKQdRtCBBt4Q6ifsfvhoNBt9Pvhe2wF4QebCDqh37Q7Q-CTtAJg16v3dl58LMZGfiDftcD5PUCn--vwOYm3P0C0vSnmg)

TinyURL Link: [Dual-Tier Storage Architecture](https://tinyurl.com/244s55ep)

```mermaid
flowchart TD
    classDef cas fill:#E8F5E9,stroke:#2E7D32,stroke-width:2px;
    classDef db fill:#E3F2FD,stroke:#1565C0,stroke-width:2px;
    classDef client fill:#FFF3E0,stroke:#EF6C00,stroke-width:2px;

    Client["Ingress Client"]:::client -->|"Publish Request"| Engine["SimpleSchemaRepositoryEngine"]
    Engine -->|"1. Write Sharded Envelope"| CAS["Physical CAS File Store"]:::cas
    Engine -->|"2. Insert Unique Record"| DB["Relational Database Catalog"]:::db

    subgraph "Physical CAS Tier"
        CAS --> ShardPath["data/cas/{prefix_2}/{full_hash_64}.stvn_cas.stvn"]:::cas
        CAS --> Quarantine["data/cas/.quarantine/{full_hash_64}.stvn_cas.stvn.{ts}.{REASON}.quarantine"]:::cas
    end

    subgraph "Relational Catalog Tier"
        DB --> VC["version_catalog (PRIMARY KEY schema_name, UNIQUE cas_hash)"]:::db
        DB --> SA["schema_source_audit (FOREIGN KEY schema_name)"]:::db
        DB --> SC["schema_symbol_catalog (Lossless Pure-IR Types and Constants)"]:::db
    end
```

### 3.1 Physical CAS Storage Tier

The physical CAS tier stores immutable schema envelope files on the filesystem. Both `.stvn_d` textual uploads and `.stvn_bd` binary uploads persist canonical `.stvn_cas.stvn` envelopes so background reconciliation operates uniformly.

#### 3.1.1 2/64 Hexadecimal Sharding Layout
CAS addresses consist of 64-character lowercase hexadecimal SHA-256 digests. To avoid filesystem directory scaling limits, the storage engine partitions files into a two-level hierarchy using full 64-character hash stems:
- **Prefix Directory:** The first 2 characters of the hash (`[0-9a-f]{2}`).
- **Payload File:** The full 64-character hash with the `.stvn_cas.stvn` extension (`[0-9a-f]{64}.stvn_cas.stvn`).

```
<CAS_ROOT>/
├── 9c/
│   └── 9c5d148fdaa68e5541f8953db7035c6893018fe023e93a171e7952941c2d305b.stvn_cas.stvn
├── 7b/
│   └── 7b09c2a1e4d5f60718293a4b5c6d7e8f90123456789abcdef0123456789a4412.stvn_cas.stvn
└── .quarantine/
    └── 9e28a0b1c2d3e4f5061728394a5b6c7d8e9f00112233445566778899aabbcc11.stvn_cas.stvn.1791663751.CORRUPT_ENVELOPE.quarantine
```

#### 3.1.2 CAS Envelope Document Format
Physical CAS files do not store bare source code. Files store an authoritative STVN document called the CAS envelope. The envelope records Document Identity (`#domain "stvn_cas"`, `#kind #BODY`), the nominal `.stvn_d` schema filename, verification tag, and source code:

```stvn
// 9c5d148fdaa68e5541f8953db7035c6893018fe023e93a171e7952941c2d305b.stvn_cas.stvn
{:meta{#name "9c5d148fdaa68e5541f8953db7035c6893018fe023e93a171e7952941c2d305b"#domain "stvn_cas"#kind #BODY}:defs{:SchemaName :String :StvnDef{#preserveIndent #T}:String}:type :Tuple(:SchemaName :StvnDef):body ("customer_profile.crm.stvn_d" """[SHA256-9c5d148fdaa68e5541f8953db7035c6893018fe023e93a171e7952941c2d305b]
{:meta{#name "customer_profile" #domain "crm" #kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int :CustomerName{#minSize 1 #maxSize 128}:String}}
[SHA256-9c5d148fdaa68e5541f8953db7035c6893018fe023e93a171e7952941c2d305b]""")}
```

Envelope documents conform to STVN 2.0.0 standards:
- Root `:meta` declares `#name "<full_hash_64>"`, `#domain "stvn_cas"`, and `#kind #BODY`.
- System unpackers compile envelopes exclusively via `StvnCompiler.compile(..., StvnParserConfig.SYSTEM_DEFAULT)`.
- Boolean facets use canonical short forms (`#T`).
- Braces are zero-bracket padded without internal whitespace padding.

### 3.2 Relational Catalog Tier

The relational catalog indexes schema identities and pure-IR symbols to support fast metadata queries and enforce ecosystem uniqueness constraints without 32-bit or 64-bit SQL numeric or timestamp truncation.

#### 3.2.1 Table: `version_catalog`
The `version_catalog` table maintains the active index of registered schemas:

```sql
CREATE TABLE IF NOT EXISTS version_catalog (
    schema_name      VARCHAR(255) NOT NULL,
    domain           VARCHAR(255) NOT NULL DEFAULT 'default',
    shape_signature  TEXT         NOT NULL,
    cas_hash         VARCHAR(64)  NOT NULL,
    created_at       TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_version_catalog PRIMARY KEY (schema_name),
    CONSTRAINT uq_version_catalog_cas_hash UNIQUE (cas_hash)
);

CREATE INDEX IF NOT EXISTS idx_version_catalog_domain_name ON version_catalog (domain, schema_name);
CREATE INDEX IF NOT EXISTS idx_version_catalog_cas_hash ON version_catalog (cas_hash);
CREATE INDEX IF NOT EXISTS idx_version_catalog_shape ON version_catalog (shape_signature);
```

#### 3.2.2 Mandate for `uq_version_catalog_cas_hash`
The `CONSTRAINT uq_version_catalog_cas_hash UNIQUE (cas_hash)` constraint is mandatory. It enforces the Nominal Bijectivity Invariant ($1:1$ Law) at the database tier:
1. **Namespace Spoofing Prevention:** Prevents a malicious actor from publishing an existing schema's content under an unauthorized schema name.
2. **Alias Hijacking Defense:** Ensures that a single cryptographic hash maps to exactly one nominal schema name.
3. **Deterministic Wire Resolution:** Guarantees that downstream binary decoders resolve Strategy `0x7` wire frames to a unique schema.

#### 3.2.3 Table: `schema_source_audit`
The `schema_source_audit` table maintains an immutable historical audit log of every publish operation:

```sql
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
```

#### 3.2.4 Table: `schema_symbol_catalog`
The `schema_symbol_catalog` table stores lossless, CPU-bias-free projections of pure-IR `StvnDefsCatalog` nominal types (`TYPE`) and typed constants (`CONSTANT`), preserving arbitrary-precision `BigInteger`, `BigDecimal`, 128-bit `#ns` `:TimeEpoch` ticks, and tripartite `:DateTime` IANA zone metadata as exact `TEXT` columns:

```sql
CREATE TABLE IF NOT EXISTS schema_symbol_catalog (
    schema_name           VARCHAR(255) NOT NULL,
    symbol_fqni           VARCHAR(512) NOT NULL,
    symbol_category       VARCHAR(16)  NOT NULL,
    root_kind             VARCHAR(64)  NOT NULL,
    is_unsigned           BOOLEAN      NOT NULL DEFAULT FALSE,
    is_exact_decimal      BOOLEAN      NOT NULL DEFAULT FALSE,
    numeric_capacity_text TEXT,
    temporal_qualifier    VARCHAR(32),
    iana_zone             VARCHAR(128),
    exact_numeric_text    TEXT,
    canonical_value_text  TEXT,
    CONSTRAINT pk_schema_symbol_catalog PRIMARY KEY (schema_name, symbol_fqni),
    CONSTRAINT fk_schema_symbol_catalog_schema FOREIGN KEY (schema_name)
        REFERENCES version_catalog (schema_name) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_schema_symbol_catalog_fqni ON schema_symbol_catalog (symbol_fqni);
```

`JdbcIndexRepository` enforces both non-Prelude catalog isolation and the Universal Unsigned Zero & Finite Numeric Domain Invariant during `schema_symbol_catalog` projection: `save` projects strictly user-declared `:Type` and `#CONST` entries (`0` of the `55` Standard Library Prelude symbols inserted, rolling back the transaction and throwing `IllegalStateException` on any forged `:org/stvnadore/prelude/*` or `#org/stvnadore/prelude/*` symbol FQNI), while `resolveExactNumericText` verifies `floatValue.specialKind() == Ieee754SpecialKind.FINITE && !floatValue.negativeZero()` (rolling back and throwing `IllegalStateException` on any prohibited non-finite or signed negative-zero IR state) and persists finite values via `BigDecimal.toPlainString()`, preserving exact `{ #exact } :Float` fractional zero scale (`0.0` vs. `0.00`).

---

## 4. Ingress State Machine & Conflict Calculus

When a client submits a schema to `POST /api/v1/schemas/{name}`, the repository executes the Ingress State Machine.

Live Link: [Ingress State Machine & Conflict Calculus](https://mermaid.live/view#pako:eNqNldtu4zYQhl9lQN84gGLL8lEstouNLLVBkQPsbYs2KgpGHNtEJNIgKceu1-9eUD4mawd7JXFI_jP_R460JpniSCiZ5Oo1mzFt4esw1akEAMhyZswQJ2Csm5iIPKe1uJV0k9gzVqsXpDU_GAyGrd3w-lVwO6PBfPnTdxrZDLOXnUaSJGHUOWgkN5EfDH9Ag2VWKLkvZJB04_Ag0h4M4nb0AyKotdKHQuKb-Ghm2A6SIDmvsdcZOxZPKXl8GH-FJpuL5qLVNNkMC2aaa8kK3KTkH0rpFtr19c_wC7PYWqfEPaFFIRE5uoUQLy1K4yzVG8Yu5L8clIbt6zO_SsmGUlqB22evpJzot5Q8ajUTz8IiPwql5BvEWlfLnlIyQltqCZ0ggN_lXKsMjWHPOUI9UsVc5DgUbCqVsSKD2Pe70ITYb7e2j87V1kgF7FwBf7BccJfRBYO9wYDCY6nx-nYEtxylFXYFdVqgZR7UnG0PalwVTEgPai9CcqgN42TsAeU4MfAg89V756fJg13yO2EKZrOZI7Yzo511pU8YBB8yqOpn7kpV-y7ZDd7bfdRYlXbPClynZCIkv1mNqyvgQnVn8urzBQ-nm3fCiSplJRy5iV-Zmd05Z-uU4FIYK-S0kTHj4vDpE5jyuRDWIneBz2fuyFuVXY6_0LgMI7S3HIu5sijtEU7g-_DwG9SPc5HKc-Fu1I7KtvU-THGvduTvSltRPYHvhxApOclFZqG-RbUfv8f-Aah7ZeEAaz_vyjicQrTlVN_xujrH53Tj-xOItf6SC2YulV5NXqr8gvibqv_UwmL0ZfyUkoyZsVWaTbHx6qL7oj1AucBczfE79vsse5Xq8zJmCxzePKVESI7LEc6VEVbpVcOwBdZd43Hmms-oUmfogWuziFmWq-nZw93qVdIjtJFGZpGf3pUW7IJQH5eZ66c3OsQjUy04oVaX6JECdcHckKydfkrsDAtMCYWUaOTl8jpTuevaVG6IR-ZM_q1Usd-tVTmdETphuUGPlHPObPXR0uy4BCVHHalSWkK7lQKha7IktNMbNPxev-u3WoOeH3Z7HlkR2uk2wrDfbvs9v9Prt_u9jUf-q1L6jUG_E4Zh2A-7LT_0_b5HkDuYd9u_ZPWz3PwPEM9hcA)

TinyURL Link: [Ingress State Machine & Conflict Calculus](https://tinyurl.com/3xnayxbm)

```mermaid
flowchart TD
    classDef start fill:#E1F5FE,stroke:#0288D1,stroke-width:2px;
    classDef check fill:#FFF9C4,stroke:#FBC02D,stroke-width:2px;
    classDef action fill:#E8F5E9,stroke:#388E3C,stroke-width:2px;
    classDef error fill:#FFEBEE,stroke:#D32F2F,stroke-width:2px;

    Start["POST /api/v1/schemas/{name}"]:::start --> Gate1{"Gate 1: Filename Extension (.stvn_d or .stvn_bd)"}:::check
    Gate1 -->|"Prohibited Extension"| ErrGate1["Return 422 Unprocessable (CompileDiagnostic E005 / E031 / E034)"]:::error
    Gate1 -->|"Valid"| Gate2{"Gate 2: Pure-IR Identity (:meta, #name, #domain, #kind #DEFS, :defs Only)"}:::check

    Gate2 -->|"Mismatch or Compiler Error"| ErrGate2["Return 422 Unprocessable (ValidationError)"]:::error
    Gate2 -->|"Valid"| PrecheckName{"findBySchemaName(name)?"}:::check

    PrecheckName -->|"Found"| CheckHashMatch{"existing.casHash == submittedHash?"}:::check
    CheckHashMatch -->|"Yes"| RetIdempotent["Return 200 OK (IdempotentCollision)"]:::action
    CheckHashMatch -->|"No"| ErrMutation["Return 409 Conflict (SchemaConflict)"]:::error

    PrecheckName -->|"Not Found"| PrecheckHash{"findByCasHash(casHash)?"}:::check
    PrecheckHash -->|"Found"| ErrAlias["Return 409 Conflict (AliasConflict)"]:::error
    PrecheckHash -->|"Not Found"| WriteCAS["casStorage.write(casHash, envelope)"]:::action

    WriteCAS --> SaveDB["indexRepository.save(metadata, source, defsCatalog)"]:::action
    SaveDB --> RetCreated["Return 201 Created (Success)"]:::action
```

### 4.1 Ingress Conflict Calculus Matrix

The table below specifies the outcome for every combination of `schema_name` and `cas_hash` in `version_catalog`:

| Existing `schema_name` | Existing `cas_hash` | Outcome Variant | HTTP Status | Relational Action | Explanation |
|:---|:---|:---|:---|:---|:---|
| **Absent** | **Absent** | `PublishResult.Success` | `201 Created` | Insert catalog, audit, and symbol rows; write CAS envelope blob. | New unique schema registered successfully. |
| **Present** | **Identical** | `PublishResult.IdempotentCollision` | `200 OK` | No database write; return existing metadata. | Re-submitting identical schema is an idempotent success. |
| **Present** | **Different** | `PublishResult.SchemaConflict` | `409 Conflict` | Reject; rollback transaction. | Schemas are immutable. Updating existing names is prohibited. |
| **Absent** | **Present** | `PublishResult.AliasConflict` | `409 Conflict` | Reject; rollback transaction. | CAS hash already claimed by another schema name ($1:1$ Law violation). |
| **N/A** | **Corrupt / Invalid** | `PublishResult.ValidationError` | `422 Unprocessable` | Reject; zero disk or database modifications. | Schema failed compiler or structural validation gates. |

---

## 5. Ingress Gates & Presentation Sanitization

The repository enforces a multi-stage defense perimeter before computing digests or touching persistence tiers.

### 5.1 Perimeter Capacity Bounds
Ingress handlers enforce CPU-bias-free STVN 2.0.0 perimeter bounds prior to compilation:
- Textual `.stvn_d` documents exceeding `StvnVocabulary.DEFAULT_MAX_SIZE` ($16{,}777{,}216$ Unicode code points) or `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES` ($67{,}108{,}864$ UTF-8 bytes) fail closed with HTTP 422 (`E012` / `ERR_CAPACITY_OVERFLOW`).
- Binary `.stvn_bd` frames exceeding `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES` ($67{,}108{,}864$ bytes, $64\text{ MiB}$) fail closed with HTTP 422 (`E012` / `ERR_CAPACITY_OVERFLOW`).

```json
[
  {
    "message": "ERR_CAPACITY_OVERFLOW: Payload exceeds maximum character cardinality: 16777216 code points",
    "line": 1,
    "column": 0,
    "startOffset": 16777216,
    "endOffset": 16777226,
    "canonicalCode": "E012",
    "symbolicId": "ERR_CAPACITY_OVERFLOW"
  }
]
```

### 5.2 Gate 1: Filename Extension Hygiene

Schema filenames must strictly end with `.stvn_d` (for text) or `.stvn_bd` (for binary). The repository enforces fail-closed perimeter rejection on all other extensions:
- `.stvn_di` $\rightarrow$ Rejected (`E005` / `ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT`).
- Unrecognized or purged extensions $\rightarrow$ Rejected (`E034` / `ERR_LEGACY_FILE_EXTENSION_PURGED`).
- Instance payloads (`.stvn`, `.stvn_b`, `.stvn_i`) $\rightarrow$ Rejected (`E031` / `ERR_DOCUMENT_KIND_MISMATCH`).
- Bare dotfiles or `>= 3` stem segments $\rightarrow$ Rejected (`E032` / `ERR_INVALID_FILENAME_STEM`).

### 5.3 Gate 2: Pure-IR Document Identity & Bijectivity Enforcement

Schemas undergo accumulating pure-IR compilation via `StvnCompiler.compile(..., StvnParserConfig.DEFAULT)` and must satisfy Document Identity invariants:
1. **Mandatory `:meta` Block:** Schemas must declare a `:meta` block. If absent, the engine rejects the submission with `E031` (`ERR_SCHEMA_IDENTITY_MISMATCH`).
2. **Explicit `#name` and `#domain`:** Both `#name` and `#domain` must be non-empty strings matching `^[a-zA-Z0-9_-]{1,64}$`. Anonymous `:meta` blocks trigger `E031` (`ERR_SCHEMA_IDENTITY_MISMATCH`) pinned to `StvnDocumentMeta.sourceSpan()`. Reserved `stvn_*` domains fail closed under `StvnParserConfig.DEFAULT` (`E038` / `ERR_RESERVED_DOMAIN_PROHIBITED`).
3. **Mandatory `#kind #DEFS`:** Schemas must declare `#kind #DEFS`. Omitting or mismatching `#kind` triggers `E031` (`ERR_DOCUMENT_KIND_MISMATCH`).
4. **Stem Slot 0 Matching:** The declared `#name` must match filename stem slot 0 (`<name>` in `<name>.<domain>.stvn_d` or `<name>.stvn_d`). Core warning `W001` (`WARN_DOCUMENT_NAME_MISMATCH`) is promoted to repository Gate 2 error `E031` (`ERR_SCHEMA_IDENTITY_MISMATCH`) preserving exact token coordinates.
5. **Stem Slot 1 Domain Verification:** If the schema filename includes domain in slot 1 (`<name>.<domain>.stvn_d`), the declared `#domain` must match slot 1 (`E033` / `ERR_DOCUMENT_DOMAIN_MISMATCH`).
6. **Universal Unsigned Zero & Finite Numeric Domain Gate (`E009`):** Schemas containing signed negative-zero literals (`-0`, `-0x0`, `-0b0`, `-0o0`, `-0.0`, `-0.00`, `-0.0e0`) or continuous IEEE-754 `roundTiesToEven` subnormal zero-ties (`0 < |v| <= 2^-150` on `{ #size 32 } :Float`; `0 < |v| <= 2^-1075` on 64-bit `:Float`) in metadata facets or `#CONST` definitions fail closed during pure-IR compilation with HTTP `422` (`E009` / `ERR_INVALID_NUMERIC_LITERAL`), writing zero `.stvn_cas.stvn` shards and committing zero catalog rows.
7. **Standard Library Prelude & Closed Reserved Namespace Gate (`E008`, `E009`, `E012`, `E027`, `E030`, `E035`, `E037`):** Schemas violating direct-package `:use` sub-package isolation (`E030`), referencing unknown `:org/stvnadore/*` `:use` targets (`E035`), spoofing `:package :org/stvnadore/*` namespaces (`E037`), or violating IEEE-754 and RFC 8259 JSON Prelude trait, capacity, sentinel-subset, non-zero signaling-NaN payload, or nominal-brand rules (`E008`, `E009`, `E012`, `E027`) fail closed with HTTP `422`, writing zero `.stvn_cas.stvn` shards and committing zero catalog rows.

### 5.4 Gate 3: Canonical CAS Hashing & Preimage Calculation

The CAS hash preimage is computed over the canonical flattened schema text including `:meta` using the frozen `SHORT_FORM`, `FORCE_EXPLICIT`, zero-bracket padded profile emitted by `StvnSchemaFlattener`.

### 5.5 Flat Schema Pure-IR Structure Invariant

Schemas published to the repository must declare flat definitions only (`StvnDocument.hasDefsSection() && !hasRootType() && !hasPayload() && !hasIncludes()`):
- The root document must contain strictly a `:defs` section.
- Top-level `:type` and `:body` sections are prohibited (`E031` / `ERR_DOCUMENT_KIND_MISMATCH`).
- `:include` directives inside flat schemas are prohibited (`E005` / `ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT`).

---

## 6. Forensic Reconciliation & Projection Sweeper

The repository includes a background worker (`RelationalProjectionSweeper`) to reconcile on-disk CAS files with the relational catalog.

### 6.1 Sweeper Reconciliation Lifecycle

The projection sweeper operates on a virtual thread:
1. **Directory Enumeration:** Scans `<CAS_ROOT>` and enumerates exclusively 2/64 `<full_hash_64>.stvn_cas.stvn` envelope files.
2. **Index Check:** Checks `indexRepository.existsByHash(casHash)`. If present, skips the file.
3. **Envelope Parsing:** Compiles the physical envelope via `StvnCompiler.compile(envelopeText, casHash + ".stvn_cas.stvn", StvnParserConfig.SYSTEM_DEFAULT)`, verifying `#domain "stvn_cas"`, `#kind #BODY`, and `:Tuple(:SchemaName :StvnDef)`.
4. **Pure-IR Validation Re-run:** Compiles `innerSourceText` via `StvnCompiler.compile(innerSourceText, schemaName, StvnParserConfig.DEFAULT)`.
5. **Pure-IR Verification:** Verifies `StvnDocument` (`hasDefsSection()`, `!hasRootType()`, `!hasPayload()`, `!hasIncludes()`), mandatory `:meta`, and recalculates the flattened SHA-256 digest.
6. **Hash Confirmation:** Compares the computed digest with the filename hash.
7. **Projection Restoration:** If valid, writes the restored record to `version_catalog`, `schema_source_audit`, and `schema_symbol_catalog`.

### 6.2 Forensic Quarantine Isolation

If a file in CAS storage fails any verification step, the sweeper isolates the file immediately. The sweeper moves the file to `<CAS_ROOT>/.quarantine/` using an atomic file move:

$$\text{<CAS\_ROOT>/.quarantine/<full\_hash\_64>.stvn\_cas.stvn.<timestamp>.<REASON>.quarantine}$$

#### Quarantine Failure Reasons:
- `EMPTY_PAYLOAD`: Physical file contains zero bytes.
- `CORRUPT_ENVELOPE`: File failed pure-IR `SYSTEM_DEFAULT` envelope compilation or `#domain "stvn_cas"` identity verification.
- `INVALID_TUPLE_FORMAT`: Envelope payload structure does not match `:Tuple(:SchemaName :StvnDef)`.
- `INVALID_FILENAME_EXTENSION`: Embedded schema name does not end with `.stvn_d`.
- `INVALID_INNER_AST`: Inner schema failed pure-IR compilation or contains raw tabs.
- `ILLEGAL_INCLUDES_IN_FLAT_SCHEMA`: Inner schema contains prohibited `:include` directives.
- `MALFORMED_INNER_STRUCTURE`: Inner schema contains top-level `:type` or `:body`, or omits `:defs`.
- `IDENTITY_MISMATCH`: Inner schema omits `#name` or `#domain`, mismatches stem slot 0, or fails `#kind #DEFS`.
- `FLATTENING_ERROR`: Flattening engine failed to produce canonical shape signature.
- `HASH_MISMATCH`: Recalculated SHA-256 digest does not match the physical filename hash.

---

## 7. Compliance Verification Checklist

Implementations of `stvnadore-repository` must satisfy this verification checklist to achieve compliance with `STVN-SPEC-REPO-02`:

- [x] **Check 1 (Nominal Bijectivity):** Enforce `CONSTRAINT uq_version_catalog_cas_hash UNIQUE (cas_hash)` in database DDL.
- [x] **Check 2 (Alias Conflict Pre-check):** Check `findByCasHash(casHash)` during publication. Return `PublishResult.AliasConflict` (HTTP 409) if hash exists under a different name.
- [x] **Check 3 (Idempotent Collision):** Return `PublishResult.IdempotentCollision` (HTTP 200) only when both schema name and hash match.
- [x] **Check 4 (Schema Mutation Conflict):** Return `PublishResult.SchemaConflict` (HTTP 409) when schema name exists with a different hash.
- [x] **Check 5 (Fail-Closed Pure-IR Intake):** Compile exclusively via `StvnCompiler.compile` into `org.stvnadore.core.ir.StvnDocument` with zero ANTLR CST coupling, rejecting raw tabs (`E001`), signed negative zero and continuous IEEE-754 subnormal zero-ties (`E009`), direct-package `:use` leaks and closed `:org/stvnadore/*` namespace violations (`E030`, `E035`, `E037`), IEEE-754 / RFC 8259 JSON Prelude illegal states (`E008`, `E009`, `E012`, `E027`), reserved `stvn_*` domains (`E038`), and `#size` on `:String` with HTTP 422.
- [x] **Check 6 (Clean-Sheet 2/64 Envelope Persistence):** Package envelopes exclusively as `<prefix_2>/<full_hash_64>.stvn_cas.stvn` using `:meta{#name "<casHash>"#domain "stvn_cas"#kind #BODY}`, `:Tuple(:SchemaName :StvnDef)`, and `.stvn_d`.
- [x] **Check 7 (Forensic Quarantine):** Relocate corrupt or tampered CAS files to `.quarantine/` with sanitized diagnostic tags.
- [x] **Check 8 (Lossless Pure-IR Relational Projection):** Persist domain metadata and lossless non-Prelude `StvnDefsCatalog` nominal types and constants into `schema_symbol_catalog` without 32-bit or 64-bit SQL numeric or timestamp truncation, failing closed with `IllegalStateException` and JDBC transaction rollback on any forged `:org/stvnadore/prelude/*` or `#org/stvnadore/prelude/*` symbol or any prohibited non-finite or signed negative-zero `StvnValue.StvnFloat` state.
