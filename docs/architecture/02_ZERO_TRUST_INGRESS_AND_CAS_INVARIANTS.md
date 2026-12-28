# STVN Architectural Specification: Zero-Trust Ingress Verification, Byte 4 Wire Governance, and Enum Subset CAS Invariants

- **Document ID**: STVN-SPEC-REPO-01B
- **Status**: Canonical Architecture Specification
- **Version**: 2.1.0
- **Compliance**: Mandatory for all STVN ecosystem server and repository implementations.
- **Governing Standard**: Simplified Technical English (STE-01 through STE-07)

---

**Table of Contents**

<!-- TOC -->
* [STVN Architectural Specification: Zero-Trust Ingress Verification, Byte 4 Wire Governance, and Enum Subset CAS Invariants](#stvn-architectural-specification-zero-trust-ingress-verification-byte-4-wire-governance-and-enum-subset-cas-invariants)
  * [1. Architectural Purpose & Scope](#1-architectural-purpose--scope)
  * [2. Three-Gate Ingress Boundary for Hermetic Schemas (.stvn_d, .stvn_bd)](#2-three-gate-ingress-boundary-for-hermetic-schemas-stvn_d-stvn_bd)
    * [2.1 Perimeter Capacity Bound](#21-perimeter-capacity-bound)
    * [2.2 Gate 1: Filename Extension Hygiene](#22-gate-1-filename-extension-hygiene)
    * [2.3 Headless Semantic Compilation & Zero-Tab Invariant](#23-headless-semantic-compilation--zero-tab-invariant)
    * [2.4 Gate 2: Document Identity, Structure & Domain ACL Invariants](#24-gate-2-document-identity-structure--domain-acl-invariants)
    * [2.5 Gate 3: Canonical Flattening, Expected CAS & Evolutionary Lineage](#25-gate-3-canonical-flattening-expected-cas--evolutionary-lineage)
  * [3. Zero-Trust Ingress Verification & Wire Framing Governance](#3-zero-trust-ingress-verification--wire-framing-governance)
    * [3.1 Wire Framing Specification](#31-wire-framing-specification)
    * [3.2 Byte 4 Control Byte Bitfield Layout](#32-byte-4-control-byte-bitfield-layout)
      * [1. Trailer Flag (Bit 7, Mask `0x80`): `HAS_TRAILER_CRC32C`](#1-trailer-flag-bit-7-mask-0x80-has_trailer_crc32c)
      * [2. Wire Strategy (Bits 6..4, Mask `0x70`): `BinaryEncodingStrategy`](#2-wire-strategy-bits-64-mask-0x70-binaryencodingstrategy)
      * [3. Schema Identity Strategy (Bits 3..0, Mask `0x0F`): `SchemaIdentityStrategy`](#3-schema-identity-strategy-bits-30-mask-0x0f-schemaidentitystrategy)
    * [3.3 Byte 5 MetaControlByte & Header Layout](#33-byte-5-metacontrolbyte--header-layout)
    * [3.4 Hardware-Accelerated CRC-32C & Pure-STVN Error Framing](#34-hardware-accelerated-crc-32c--pure-stvn-error-framing)
    * [3.5 RootPointer Table Gating Parity](#35-rootpointer-table-gating-parity)
  * [4. Enum Subset CAS Hashing Invariants & Non-Collision Guarantees](#4-enum-subset-cas-hashing-invariants--non-collision-guarantees)
    * [4.1 Mathematical Model & Non-Collision Property](#41-mathematical-model--non-collision-property)
    * [4.2 Invariants Enforced](#42-invariants-enforced)
  * [5. Pure-STVN REST Boundary & 12-Route Matrix](#5-pure-stvn-rest-boundary--12-route-matrix)
    * [5.1 Endpoint Signatures](#51-endpoint-signatures)
  * [6. HTTP Error Mapping Taxonomy Matrix](#6-http-error-mapping-taxonomy-matrix)
  * [7. Concurrency & Background Sweeper Invariants](#7-concurrency--background-sweeper-invariants)
<!-- TOC -->

---

## 1. Architectural Purpose & Scope

This document specifies the ingress boundary security invariants, Pure-STVN wire governance, and Content-Addressable Storage (CAS) non-collision guarantees for `stvnadore-repository` baseline `2.1.0`.

The server enforces five core perimeter invariants:
1. **100% Pure-STVN Wire Perimeter:** Eliminates `application/json` and `com.fasterxml.jackson.*` from the HTTP edge. Control-plane metadata and `:RepoErrorEnvelope` errors serialize strictly via `RepoApiWireCodec` (`repo_api_v1.stvn_repo.stvn_d`) as Strategy `0x07` (`0x87`) `application/stvn-bin; proto=1` frames or zero-warning hermetic `application/stvn; charset=utf-8` `#BODY` documents.
2. **Perimeter Payload Capacity Bound:** Enforces `16,777,216` Unicode code points (`StvnVocabulary.DEFAULT_MAX_SIZE`) on schema source text and `67,108,864` bytes (`64 MiB`, `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES`) on UTF-8 and binary wire frames prior to full compilation.
3. **Shared Core Three-Gate Ingress Boundary:** Delegates Gate 1 (`.stvn_d` / `.stvn_bd` filename hygiene) and Gate 2 (`:meta` identity, slot-0 `E031` / slot-1 `E033` promotion, and flat `#DEFS` structural purity) directly to `StvnCatalogSchemaValidator`, enforces per-`#domain` publish ACLs (`403` `#3 :DomainForbiddenError`), and verifies Gate 3 `X-STVN-Expected-CAS` and `X-STVN-Supersedes-CAS` assertions before touching persistence tiers.
4. **Zero-Trust Binary Ingress & Strategy `0x06`/`0x07` Wire Resolution:** Intercepts corrupted frames, tampered CRC-32C checksums, truncated buffers, and non-`0x08` upload strategies at the network edge while indexing per-`:Type` Strategy `0x07` SHA-256 and Strategy `0x06` UUIDv8 wire digests for runtime decoder schema resolution.
5. **Enum Subset Cryptographic Isolation:** Nominal enum subsets (`#filterIncl`, `#filterExcl`) derive distinct SHA-256 CAS addresses from canonical flattened shape signatures, preventing storage overwrites and catalog collisions.

---

## 2. Three-Gate Ingress Boundary for Hermetic Schemas (.stvn_d, .stvn_bd)

### 2.1 Perimeter Capacity Bound
Every inbound schema payload (text or binary) must satisfy the centralized capacity bounds enforced by `SchemaPublishHandler` and `StvnCatalogSchemaValidator`:
* Textual `.stvn_d` payloads must not exceed `16,777,216` Unicode code points (`StvnVocabulary.DEFAULT_MAX_SIZE`) or `67,108,864` UTF-8 bytes (`64 MiB`, `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES`).
* Binary `.stvn_bd` streams must not exceed `67,108,864` bytes (`StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES`), and embedded Strategy `0x08` schema source text must not exceed `16,777,216` Unicode code points (`StvnVocabulary.DEFAULT_MAX_SIZE`).
* Overflows reject immediately with HTTP 422 (`:RepoErrorEnvelope` `#1`, `E012` / `ERR_CAPACITY_OVERFLOW`).

### 2.2 Gate 1: Filename Extension Hygiene
Every schema submitted to `/api/v1/schemas/{name}`, `/api/v1/artifacts/binary/{name}`, or `/api/v1/sandbox/schemas/{name}` must carry an authorized hermetic schema extension:
* Text schemas must carry `.stvn_d` (`1`-stem `<name>.stvn_d` or `2`-stem `<name>.<domain>.stvn_d`), normalizing to canonical `<name>.<domain>.stvn_d`.
* Binary schemas must carry `.stvn_bd` (or `.stvn_d` when `POST /api/v1/schemas/{name}` receives `Content-Type: application/stvn-bin`), normalizing to canonical `<name>.<domain>.stvn_d`.
* Modular `.stvn_di` extensions fail closed with HTTP 422 (`E005` / `ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT`).
* Purged legacy `1.x` extensions fail closed with HTTP 422 (`E034` / `ERR_LEGACY_FILE_EXTENSION_PURGED`).
* Bare dotfiles, non-POSIX stem characters, or `>= 3` stem segments fail closed with HTTP 422 (`E032` / `ERR_INVALID_FILENAME_STEM`), and instance extensions (`.stvn`, `.stvn_b`, `.stvn_i`) fail closed with HTTP 422 (`E031` / `ERR_DOCUMENT_KIND_MISMATCH`).

### 2.3 Headless Semantic Compilation & Zero-Tab Invariant
`StvnCatalogSchemaValidator` compiles incoming schemas under `StvnParserConfig.DEFAULT` (while `StvnCasPackager.unpackSourceText` compiles outer `"stvn_cas"` envelopes under `StvnParserConfig.SYSTEM_DEFAULT`):
* Raw horizontal tab characters (`\t`, `U+0009`) outside tagged fenced string bodies fail compilation with `E001` (`ERR_TAB_CHARACTER_FORBIDDEN`).
* Prohibited signed negative-zero literals (`-0`, `-0x0`, `-0b0`, `-0o0`, `-0.0`, `-0.00`, `-0.0e0`) and continuous IEEE-754 `roundTiesToEven` subnormal zero-ties fail closed with `E009` (`ERR_INVALID_NUMERIC_LITERAL`) and zero disk or relational writes.
* Closed reserved-namespace and system-package rules across `:org/stvnadore/prelude`, `:org/stvnadore/prelude/meta`, `:org/stvnadore/prelude/ieee754`, `:org/stvnadore/prelude/ieee754/bits`, and `:org/stvnadore/repo/v1` fail closed at ingress (`E008`, `E009`, `E012`, `E027`, `E030`, `E035`, `E037`, `E038`).
* Non-blocking compiler warnings (such as `W003` / `WARN_REDUNDANT_METADATA_FACET`) pass validation cleanly and emit `X-STVN-Warnings-Count`.

### 2.4 Gate 2: Document Identity, Structure & Domain ACL Invariants
Hermetic schema leaf modules stored in CAS must satisfy Document Identity and domain authorization invariants:
1. Every schema must declare a mandatory `:meta` block with non-empty `#name` and `#domain` matching `^[a-zA-Z0-9_-]{1,64}$` and `#kind #DEFS`. Missing or wildcard identities fail closed with `E031` (`ERR_SCHEMA_IDENTITY_MISMATCH`).
2. Declared `#name` must match stem slot 0 (`E031` / `ERR_SCHEMA_IDENTITY_MISMATCH` on mismatch).
3. When stem slot 1 is present (`<name>.<domain>.stvn_d`), declared `#domain` must match stem slot 1 (`E033` / `ERR_DOCUMENT_DOMAIN_MISMATCH` on mismatch).
4. The root document context must contain strictly `:defs` (`0` `:include` directives -> `E005`; `0` `:type` or `:body` sections -> `E031`).
5. Under `AuthMode.API_TOKEN`, `principal.canPublishDomain(domain)` must hold; unauthorized domain attempts fail closed at Gate 2 with HTTP 403 (`:RepoErrorEnvelope` `#3 :DomainForbiddenError`).

### 2.5 Gate 3: Canonical Flattening, Expected CAS & Evolutionary Lineage
* **Deterministic CAS Addressing:** `StvnSchemaFlattener.flatten` emits the canonical zero-bracket preimage (retaining all exported `:defs` declarations without dead-code elimination and excluding bundled Prelude and `repo_api_v1` symbols), hashed with SHA-256:
  $$\text{CAS Hash} = \text{SHA-256}(\text{shapeSignature.getBytes(StandardCharsets.UTF\_8)})$$
* **Preimage & Lineage Assertions:** `X-STVN-Expected-CAS` mismatches reject with HTTP 422 (`E031` / `ERR_CAS_PREIMAGE_MISMATCH`, `#None` span), and invalid or cross-domain `X-STVN-Supersedes-CAS` headers reject with HTTP 422 (`E031` / `ERR_INVALID_SUPERSEDES_LINEAGE`, `#None` span).
* **Dry-Run Short-Circuit:** `X-STVN-Dry-Run: true` executes full authentication, Gate 1/2/3 verification, and catalog conflict checks without writing `.stvn_cas.stvn` shards or database rows, returning HTTP 200 `:DryRunVerdict`.

---

## 3. Zero-Trust Ingress Verification & Wire Framing Governance

### 3.1 Wire Framing Specification
Every incoming or outgoing STVN binary frame follows a strict layout:

```
+-------------------+---------------+--------------------+-----------------------+---------------+--------------------+--------------------+
| Bytes 0-3 (4B)    | Byte 4 (1B)   | Byte 5 (1B)        | Bytes 6..N (0..Var B) | Byte N+1 (1B) | Bytes N+2.. (1..8B)| Trailing (0 or 4B) |
| "STVN" Magic      | Control Byte  | MetaControlByte    | Schema Identity Data  | Flags (Offset)| Root Node Pointer  | [CRC-32C Trailer]  |
+-------------------+---------------+--------------------+-----------------------+---------------+--------------------+--------------------+
```

### 3.2 Byte 4 Control Byte Bitfield Layout
Byte 4 governs stream decoding and integrity verification:

```
Bit 7           Bit 6   Bit 5   Bit 4   Bit 3   Bit 2   Bit 1   Bit 0
+---------------+-----------------------+-------------------------------+
| HAS_TRAILER   |   WIRE STRATEGY       |   SCHEMA IDENTITY STRATEGY    |
| (0x80)        |   (0x70)              |   (0x0F)                      |
+---------------+-----------------------+-------------------------------+
```

#### 1. Trailer Flag (Bit 7, Mask `0x80`): `HAS_TRAILER_CRC32C`
* When `1`, a 4-byte Little-Endian CRC-32C checksum occupies `limit - 4`.
* Strategy `0x07` (`ExplicitSha256`) control-plane frames always set Bit 7 (`controlByte = 0x87`).

#### 2. Wire Strategy (Bits 6..4, Mask `0x70`): `BinaryEncodingStrategy`
* Code `0x0`: `ZERO_COPY_POST_ORDER`
* Codes `0x1` through `0x6`: Reserved (`HTTP 422`)
* Code `0x7`: Reserved multi-byte header extension sentinel (`UnsupportedEncodingStrategyException` -> `HTTP 422`).

#### 3. Schema Identity Strategy (Bits 3..0, Mask `0x0F`): `SchemaIdentityStrategy`
* Code `0x08`: `SelfDescribingSchema` (`0x88` with CRC-32C). Mandatory for all `.stvn_bd` binary schema uploads and binary schema downloads.
* Code `0x07`: `ExplicitSha256` (`0x87` with CRC-32C). Used for all `application/stvn-bin; proto=1` control-plane responses and `:RepoErrorEnvelope` payloads governed by `StvnRepoApi.repoApiWireRegistry()`. Non-`0x08` strategies on schema upload routes fail closed with `E028` / `ERR_UNSUPPORTED_STRATEGY` (HTTP 422).

### 3.3 Byte 5 MetaControlByte & Header Layout
* Byte 5 is the authoritative `MetaControlByte` governing metadata flags and document kind (`0b00` `#BODY`, `0b01` `#DEFS`, `0b10` `#BODY_INCLUDE`, `0b11` `#DEFS_INCLUDE`).
* Reserved high bits `7..4` must equal `0b0000`; corrupted high bits raise `StvnCorruptedBitPatternException` (`HTTP 422`).

### 3.4 Hardware-Accelerated CRC-32C & Pure-STVN Error Framing
`SchemaPublishHandler` and `StvnCatalogSchemaValidator` verify binary framing at the network edge and serialize every error through `RepoApiWireCodec` (zero `ctx.json(...)` calls):

```java
// 1. Empty payload & magic preamble guard -> HTTP 400 (#5 :ProtocolError)
if (binaryBytes.length == 0) {
    sendProtocolError(ctx, representation, 400, "BAD_REQUEST", "Binary payload must not be empty");
    return;
}
if (binaryBytes.length < 5
    || binaryBytes[0] != (byte) 'S' || binaryBytes[1] != (byte) 'T'
    || binaryBytes[2] != (byte) 'V' || binaryBytes[3] != (byte) 'N') {
    sendProtocolError(
        ctx,
        representation,
        400,
        "BAD_REQUEST",
        "Invalid STVN binary preamble: expected 4-byte ASCII 'STVN' magic header"
    );
    return;
}

// 2. Delegate CRC-32C, Byte 4 Strategy 0x08, Byte 5 #DEFS, and Gate 1/2 validation to Core
CatalogValidationOutcome outcome = StvnCatalogSchemaValidator.validateBinaryForRepository(
    ByteBuffer.wrap(binaryBytes),
    schemaName
);
if (outcome instanceof CatalogValidationOutcome.Rejected rejected) {
    sendValidationFailed(ctx, representation, toProtocolDiagnostics(rejected.diagnostics()));
    return;
}
```

### 3.5 RootPointer Table Gating Parity
Within `StvnCatalogSchemaValidator.validateBinaryForRepository`:
1. Compiled `:defs` definitions catalog must be present (`E031` / `ERR_DOCUMENT_KIND_MISMATCH`).
2. Top-level `:type` and `:body` instance slots are prohibited (`E031` / `ERR_DOCUMENT_KIND_MISMATCH`).
3. Header `SelfDescribingSchema` text and outlined definitions slot text (`StvnBinaryDecoder.extractDefinitionsSource`) must flatten to identical canonical definitions (`E028` / `MALFORMED_PAYLOAD` on divergence), with valid `:meta` and zero `:include` directives (`E005`).
4. Strategy `0x08` union-branch layout-distinctness verification accepts discriminated multi-tuple `:Union` definitions (`:Ieee754BitExact32`, `:Ieee754BitExact64`) and recursive `:JsonValue` definitions while rejecting layout-ambiguous overlapping tuple union branches.

---

## 4. Enum Subset CAS Hashing Invariants & Non-Collision Guarantees

### 4.1 Mathematical Model & Non-Collision Property
Under `STVN_LANGUAGE_SPEC.md` § 4.8, an enum subset derives a constrained variant view (`#filterIncl` / `#filterExcl`) from a parent enum definition. Because the subset nominal name, parent reference, filter mode, and variant list feed into the canonical flattened preimage along with `:meta`:
$$\text{CAS}(:\text{Status}) \ne \text{CAS}(:\text{ActiveStatus}) \ne \text{CAS}(:\text{NonDeleted})$$

### 4.2 Invariants Enforced
1. **Root-Subset Isolation:** A root enum and any derived subset produce divergent CAS addresses.
2. **Sibling Isolation:** Sibling subsets with different variant selections produce divergent CAS addresses.
3. **Transitive Lineage Isolation:** Each tier in a transitive derivation chain produces a unique canonical shape and distinct CAS address.
4. **Storage Invariant:** Distinct addresses map to distinct files under `2/64` sharding (`<prefix_2>/<full_hash_64>.stvn_cas.stvn`).

---

## 5. Pure-STVN REST Boundary & 12-Route Matrix

### 5.1 Endpoint Signatures

| Route Path | HTTP Method | Request Body | Success Response (`application/stvn-bin` or `application/stvn`) |
|:---|:---:|:---|:---|
| `/api/v1/health` | `GET` | None | `200` / `503` `:ServerHealth` (`0x87` or hermetic `#BODY`) |
| `/api/v1/schemas/{name}` | `POST` | `.stvn_d` (`application/stvn`) or `.stvn_bd` (`application/stvn-bin`) | `201` / `200` / `202` `:SchemaCatalogEntry` or `200` `:DryRunVerdict` |
| `/api/v1/artifacts/binary/{name}` | `POST` | Strategy `0x08` `.stvn_bd` (`application/stvn-bin` / `application/octet-stream`) | `201` / `200` / `202` `:SchemaCatalogEntry` or `200` `:DryRunVerdict` |
| `/api/v1/schemas` | `GET` | Query `domain?`, `q?`, `limit?`, `offset?` | `200` `:CatalogPage` |
| `/api/v1/schemas/{name}` | `GET` | None | `200` `:SchemaDetail` (entry, `supersededByCasHashes`, `:SymbolSummary` list) |
| `/api/v1/schemas/{name}/source` | `GET` | None | `200` `.stvn_d` or `0x88` `.stvn_bd` + `X-STVN-Document-CAS` |
| `/api/v1/schemas/{name}/shapes/{signature}` | `GET` | None | `200` `:SchemaCatalogEntry` |
| `/api/v1/schemas/cas/{hash}` | `GET` | None | `200` `.stvn_d` or `0x88` `.stvn_bd` + `X-STVN-Document-CAS` |
| `/api/v1/schemas/wire-sha256/{typeHash}` | `GET` | Query `domain?`, `fqni?` | `200` `.stvn_d` or `0x88` `.stvn_bd` + `X-STVN-Document-CAS` + `X-STVN-Symbol-FQNI` (`409` `#4` if ambiguous) |
| `/api/v1/schemas/wire-uuid/{uuid}` | `GET` | Query `domain?`, `fqni?` | `200` `.stvn_d` or `0x88` `.stvn_bd` + `X-STVN-Document-CAS` + `X-STVN-Symbol-FQNI` (`409` `#4` if ambiguous) |
| `/api/v1/sandbox/schemas/{name}` | `PUT` | `.stvn_d` or `.stvn_bd` + `If-Match-CAS` (`LOCAL_SANDBOX` only) | `200` `:SandboxRebindReceipt` (`404` in `IMMUTABLE` mode) |
| `/api/v1/sandbox/reset` | `POST` | `X-STVN-Confirm-Sandbox-Reset: true` (`LOCAL_SANDBOX` only) | `200` `:SandboxResetReceipt` (`404` in `IMMUTABLE` mode) |

---

## 6. HTTP Error Mapping Taxonomy Matrix

| Status Code | Status Name | Trigger Condition | Wire Response Schema (`repo_api_v1`) |
|:---|:---|:---|:---|
| `400` | Bad Request | Empty binary body, invalid `"STVN"` magic header, malformed 64-hex hash or 36-char UUID, invalid pagination bounds, missing `If-Match-CAS`, or missing `X-STVN-Confirm-Sandbox-Reset: true`. | `:RepoErrorEnvelope` `#5 :ProtocolError` (`"BAD_REQUEST"`) |
| `401` | Unauthorized | Missing or invalid `Authorization: Bearer <token>` under `AuthMode.API_TOKEN`. | `:RepoErrorEnvelope` `#5 :ProtocolError` (`"UNAUTHORIZED"`) |
| `403` | Forbidden | Principal lacks publish authorization for the schema's `:meta #domain`. | `:RepoErrorEnvelope` `#3 :DomainForbiddenError` |
| `404` | Not Found | Unknown route, sandbox route when `RegistryMode.IMMUTABLE`, or missing schema / CAS hash / wire digest. | `:RepoErrorEnvelope` `#5 :ProtocolError` (`"NOT_FOUND"`) |
| `406` | Not Acceptable | `Accept` header excludes both `application/stvn-bin` and `application/stvn`. | Hermetic UTF-8 `:RepoErrorEnvelope` `#5 :ProtocolError` (`"NOT_ACCEPTABLE"`) |
| `409` | Conflict | Schema name mutation (`#SCHEMA_CONFLICT`), stale `If-Match-CAS` (`#STALE_SANDBOX_CAS`), alias collision (`:AliasConflictDetail`), or ambiguous per-`:Type` wire digest (`>= 2` schemas). | `:RepoErrorEnvelope` `#2 :ConflictError` or `#4 :AmbiguousWireTypeError` |
| `415` | Unsupported Media Type | Missing or unsupported write `Content-Type` header. | `:RepoErrorEnvelope` `#5 :ProtocolError` (`"UNSUPPORTED_MEDIA_TYPE"`) |
| `422` | Unprocessable Entity | Capacity overflow (`E012`), Gate 1/2 compiler or identity error (`E001`–`E040`), CRC-32C / non-`0x08` binary error, `X-STVN-Expected-CAS` mismatch (`E031`), or `X-STVN-Supersedes-CAS` / child-lineage violation (`E031`). | `:RepoErrorEnvelope` `#1 :NonEmptyDiagnosticList` |
| `503` | Service Unavailable | Physical `CasStorageIOException` during CAS shard persistence, or degraded `/api/v1/health` probe. | `:RepoErrorEnvelope` `#5 :ProtocolError` (`"STORAGE_UNAVAILABLE"`) or `:ServerHealth` |
| `200` | OK | Idempotent duplicate submission (`:SchemaCatalogEntry`), dry-run preflight (`:DryRunVerdict`), catalog read, or sandbox operation. | Negotiated `repo_api_v1` payload or `.stvn_d` / `0x88` `.stvn_bd` |
| `201` | Created | New schema verified, persisted to 2/64 `.stvn_cas.stvn`, and projected into relational tables (`X-STVN-Warnings-Count` emitted). | `:SchemaCatalogEntry` |
| `202` | Accepted | Physical CAS envelope write succeeded on disk; relational projection faulted and was deferred to `RelationalProjectionSweeper`. | `:SchemaCatalogEntry` |

---

## 7. Concurrency & Background Sweeper Invariants

1. **Virtual Thread Execution:** Every HTTP request executes on an unpinned Java 21 Virtual Thread. `CRC32C` and `MessageDigest` state stays stack-confined, preventing carrier thread pinning.
2. **Zero-Trust Disk Isolation & Fail-Closed Durability:** Payloads failing authentication, `#domain` ACLs, perimeter bounds, CRC-32C verification, Gate 1/2 compilation, or Gate 3 preimage/lineage assertions never touch the filesystem. Conversely, if `FileSystemCasStorage` encounters an `IOException`, the engine fails closed with `HTTP 503` (`STORAGE_UNAVAILABLE`) rather than misleading clients with `HTTP 202`.
3. **Quarantine & Sandbox Superseded Isolation:** `FileSystemCasScanner` skips both `.quarantine/` and `.sandbox_superseded/`. Corrupt or conflicting active shards relocate atomically to `<CAS_ROOT>/.quarantine/<full_hash_64>.stvn_cas.stvn.<timestamp>.<REASON>.quarantine` (`EMPTY_PAYLOAD`, `CORRUPT_ENVELOPE`, `INVALID_TUPLE_FORMAT`, `INVALID_TUPLE_ELEMENTS`, `INVALID_FILENAME_EXTENSION`, `MALFORMED_INNER_STRUCTURE`, `ILLEGAL_INCLUDES_IN_FLAT_SCHEMA`, `INVALID_INNER_AST`, `IDENTITY_MISMATCH`, `FLATTENING_ERROR`, `HASH_MISMATCH`, `CATALOG_CONFLICT`), while valid unindexed shards restore cleanly with `event_type = 'SWEEPER_RESTORED'`.
