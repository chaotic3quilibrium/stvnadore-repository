# STVN Architectural Specification: Zero-Trust Ingress Verification, Byte 4 Wire Governance, and Enum Subset CAS Invariants

- **Document ID**: STVN-SPEC-REPO-01B
- **Status**: Canonical Architecture Specification
- **Version**: 2.0.1
- **Compliance**: Mandatory for all STVN ecosystem server and repository implementations.
- **Governing Standard**: Simplified Technical English (STE-01 through STE-07)

---

**Table of Contents**

<!-- TOC -->
* [STVN Architectural Specification: Zero-Trust Ingress Verification, Byte 4 Wire Governance, and Enum Subset CAS Invariants](#stvn-architectural-specification-zero-trust-ingress-verification-byte-4-wire-governance-and-enum-subset-cas-invariants)
  * [1. Architectural Purpose & Scope](#1-architectural-purpose--scope)
  * [2. Double-Gate Ingress Boundary for Hermetic Schemas (.stvn_d, .stvn_bd)](#2-double-gate-ingress-boundary-for-hermetic-schemas-stvn_d-stvn_bd)
    * [2.1 Perimeter Capacity Bound](#21-perimeter-capacity-bound)
    * [2.2 Gate 1: Filename Extension Hygiene](#22-gate-1-filename-extension-hygiene)
    * [2.3 Headless Semantic Compilation & Zero-Tab Invariant](#23-headless-semantic-compilation--zero-tab-invariant)
    * [2.4 Gate 2: Document Identity & AST Structure Invariants](#24-gate-2-document-identity--ast-structure-invariants)
    * [2.5 Canonical Flattening & Exported Interface Retention](#25-canonical-flattening--exported-interface-retention)
  * [3. Zero-Trust Ingress Verification & Wire Framing Governance](#3-zero-trust-ingress-verification--wire-framing-governance)
    * [3.1 Wire Framing Specification](#31-wire-framing-specification)
    * [3.2 Byte 4 Control Byte Bitfield Layout](#32-byte-4-control-byte-bitfield-layout)
      * [1. Trailer Flag (Bit 7, Mask `0x80`): `HAS_TRAILER_CRC32C`](#1-trailer-flag-bit-7-mask-0x80-has_trailer_crc32c)
      * [2. Wire Strategy (Bits 6..4, Mask `0x70`): `BinaryEncodingStrategy`](#2-wire-strategy-bits-64-mask-0x70-binaryencodingstrategy)
      * [3. Schema Identity Strategy (Bits 3..0, Mask `0x0F`): `SchemaIdentityStrategy`](#3-schema-identity-strategy-bits-30-mask-0x0f-schemaidentitystrategy)
    * [3.3 Byte 5 MetaControlByte & Header Layout](#33-byte-5-metacontrolbyte--header-layout)
    * [3.4 Hardware-Accelerated CRC-32C Validation Algorithm](#34-hardware-accelerated-crc-32c-validation-algorithm)
    * [3.5 RootPointer Table Gating Parity](#35-rootpointer-table-gating-parity)
  * [4. Enum Subset CAS Hashing Invariants & Non-Collision Guarantees](#4-enum-subset-cas-hashing-invariants--non-collision-guarantees)
    * [4.1 Mathematical Model & Non-Collision Property](#41-mathematical-model--non-collision-property)
    * [4.2 Invariants Enforced](#42-invariants-enforced)
  * [5. REST Ingress Boundary & Dual-Mode Routing](#5-rest-ingress-boundary--dual-mode-routing)
    * [5.1 Endpoint Signatures](#51-endpoint-signatures)
  * [6. HTTP Error Mapping Taxonomy Matrix](#6-http-error-mapping-taxonomy-matrix)
  * [7. Concurrency & Background Sweeper Invariants](#7-concurrency--background-sweeper-invariants)
<!-- TOC -->

---

## 1. Architectural Purpose & Scope

This document specifies the ingress boundary security invariants, wire governance, and Content-Addressable Storage (CAS) non-collision guarantees for `stvnadore-repository` baseline `2.0.1`.

The server enforces four core perimeter invariants:
1. **Perimeter Payload Capacity Bound:** Enforces strict `SchemaPublishHandler` and `SimpleSchemaRepositoryEngine` perimeter limits — `16,777,216` Unicode code points (`16 MiB` single-byte ingress payload limit, `StvnVocabulary.DEFAULT_MAX_SIZE`) on schema source text and `67,108,864` bytes (`64 MiB`, `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES`) on UTF-8 and binary wire frames — before parsing.
2. **Double-Gate Textual Ingress Boundary:** Enforces filename hygiene (`.stvn_d`), rejects modular files (`.stvn_di`), fails closed on purged legacy extensions, validates Document Identity (`:meta`), requires pure-IR compilation with zero raw tabs (`E001` / `ERR_TAB_CHARACTER_FORBIDDEN`), and verifies structural invariants (strictly `:defs`, zero `:include`, zero `:type`, zero `:body`) prior to CAS commitment.
3. **Zero-Trust Binary Ingress Boundary:** Corrupted frames, tampered checksums, truncated buffers, and unauthorized strategy extensions are intercepted at the network edge and rejected prior to disk persistence. Ingress requires Ephemeral Strategy `0x8` (`SelfDescribingSchema`) with valid Byte 5 `MetaControlByte`.
4. **Enum Subset Cryptographic Isolation:** Nominal enum subsets (`#filterIncl`, `#filterExcl`) derive distinct SHA-256 CAS addresses from canonical flattened shape signatures, preventing storage overwrites and catalog collisions.

---

## 2. Double-Gate Ingress Boundary for Hermetic Schemas (.stvn_d, .stvn_bd)

### 2.1 Perimeter Capacity Bound
Every inbound schema payload (text or binary) must satisfy the centralized capacity bounds enforced by `SchemaPublishHandler` and `SimpleSchemaRepositoryEngine`:
* Textual `.stvn_d` payloads must not exceed `16,777,216` Unicode code points (`16 MiB` single-byte ingress payload limit, `StvnVocabulary.DEFAULT_MAX_SIZE`) or `67,108,864` UTF-8 bytes (`64 MiB`, `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES`).
* Binary `.stvn_bd` streams must not exceed `67,108,864` bytes (`StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES`), and embedded Strategy `0x08` schema source text must not exceed `16,777,216` Unicode code points (`StvnVocabulary.DEFAULT_MAX_SIZE`).
* Overflows reject immediately with HTTP 422 (`E012` / `ERR_CAPACITY_OVERFLOW`).

### 2.2 Gate 1: Filename Extension Hygiene
Every schema submitted to `/api/v1/schemas/{name}` must carry an authorized hermetic schema extension:
* Text schemas must carry the `.stvn_d` extension.
* Binary schemas must carry the `.stvn_bd` extension.
* Submissions carrying modular schema extension `.stvn_di` fail closed immediately with HTTP 422 (`E005` / `ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT`).
* Submissions carrying purged legacy `1.x` file extensions fail closed with HTTP 422 (`E034` / `ERR_LEGACY_FILE_EXTENSION_PURGED`).
* Bare dotfiles or filenames containing three or more stem segments fail closed with HTTP 422 (`E032` / `ERR_INVALID_FILENAME_STEM`), and all other unauthorized extensions fail closed with HTTP 422 (`E031` / `ERR_DOCUMENT_KIND_MISMATCH`).

### 2.3 Headless Semantic Compilation & Zero-Tab Invariant
The engine compiles incoming source text into pure-IR `StvnDocument` records before executing Gate 2 structural checks:
* The engine calls `StvnCompiler.compile(sourceText, schemaName, StvnParserConfig.DEFAULT)` for textual schemas and `StvnCompiler.compile(binaryPayload, schemaName, StvnParserConfig.DEFAULT)` for binary frames (while `StvnCasPackager.unpackSourceText` compiles outer `"stvn_cas"` envelopes under `StvnParserConfig.SYSTEM_DEFAULT`).
* Raw horizontal tab characters (`\t`, `U+0009`) outside tagged fenced string bodies fail compilation and produce diagnostic `E001` (`ERR_TAB_CHARACTER_FORBIDDEN`).
* Prohibited signed negative-zero literals (`-0`, `-0x0`, `-0b0`, `-0o0`, `-0.0`, `-0.00`, `-0.0e0`) across `:Int`, `:TimeEpoch`, and `:Float` (`{ #size 32 } :Float`, 64-bit `:Float`, and `{ #exact } :Float`), together with continuous IEEE-754 `roundTiesToEven` subnormal zero-ties (`0 < |v| <= 2^-150` on `{ #size 32 } :Float` and `0 < |v| <= 2^-1075` on 64-bit `:Float`), fail closed with `E009` (`ERR_INVALID_NUMERIC_LITERAL`) and zero `.stvn_cas.stvn` or relational writes.
* Standard Library Prelude and reserved-namespace violations across the four-package (`55`-symbol) Prelude (`:org/stvnadore/prelude`, `:org/stvnadore/prelude/meta`, `:org/stvnadore/prelude/ieee754`, `:org/stvnadore/prelude/ieee754/bits`) fail closed at ingress: direct-package `:use` child-leak attempts (`E030` / `UNDEFINED_TYPE`), unknown `:org/stvnadore/*` `:use` targets (`E035` / `ERR_UNRESOLVED_PACKAGE_IN_HERMETIC_DOCUMENT`), spoofed `:package :org/stvnadore/*` declarations (`E037` / `ERR_RESERVED_PACKAGE_PROHIBITED`), non-equatable `:Set` element types such as `:Set(:Ieee754Float64)` (`E008` / `TRAIT_VIOLATION`), excluded enum-subset sentinels or zero signaling-NaN payloads (`E012` / `ERR_CONSTRAINT_VIOLATION`), 22-bit/51-bit NaN payload overflows (`E009` / `ERR_INTEGER_OVERFLOW`), and unbranded `:Float` `#CONST` assignments (`E027` / `ERR_INCOMPATIBLE_NOMINAL_TYPE`).
* Non-blocking compiler warnings (such as `W003` / `WARN_REDUNDANT_METADATA_FACET`) do not halt compilation. `compileResult.hasErrors()` evaluates strictly to `false` on warnings. Valid schemas carrying `W003` diagnostics pass validation cleanly and emit `X-STVN-Warnings-Count`.
* This ordering prevents partial recovery from masking tab and syntax diagnostics.

### 2.4 Gate 2: Document Identity & AST Structure Invariants
Hermetic schema leaf modules stored in CAS must maintain strict structural cleanliness and Document Identity:
1. Every schema must declare a mandatory `:meta` block. Missing `:meta` blocks fail closed with `E031` (`ERR_SCHEMA_IDENTITY_MISMATCH`).
2. `#name` and `#domain` must be non-empty POSIX strings matching regex `^[a-zA-Z0-9_-]{1,64}$`. Wildcard identities (`*`) fail closed.
3. `#kind` must be `#DEFS`.
4. Declared `#name` must strictly match stem slot 0 of the filename. Mismatches fail closed with `E031` (`ERR_SCHEMA_IDENTITY_MISMATCH`).
5. If stem slot 1 exists (`<name>.<domain>.stvn_d`), declared `#domain` must strictly match stem slot 1. Mismatches fail closed with `E033` (`ERR_DOCUMENT_DOMAIN_MISMATCH`).
6. The root document context must contain strictly a `:defs` section. Top-level `:type` and `:body` sections are strictly prohibited (`E031` / `ERR_DOCUMENT_KIND_MISMATCH`).
7. Embedded `:include` directives are strictly prohibited in hermetic schemas (`E005` / `ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT`).

### 2.5 Canonical Flattening & Exported Interface Retention
* **Canonical Flattening & Pure-IR Normalization:** `StvnSchemaFlattener.flatten(Map.of(schemaName, sourceText), schemaName)` lowers definitions via `StvnDefsLowerer`, unpacks `:package` enclosures into Fully Qualified Nominal Identifiers (FQNIs), applies `#strip` and rename projections, incorporates the collapsed `:meta` block, and purges `W003` tautological facets so semantically equivalent surface schemas converge to bitwise-identical CAS hashes.
* **Exported Interface Retention:** Hermetic definition schemas (`.stvn_d`) lack a root `:type` seed; therefore, `StvnReachabilityAndCasVerifier` and `StvnSchemaFlattener` retain all exported `:defs` declarations in deterministic topological order without dead-code elimination.
* **Deterministic CAS Addressing:** The 64-character CAS hash is computed by applying SHA-256 to the UTF-8 bytes of the flattened shape signature:
  $$\text{CAS Hash} = \text{SHA-256}(\text{shapeSignature.getBytes(StandardCharsets.UTF\_8)})$$

---

## 3. Zero-Trust Ingress Verification & Wire Framing Governance

### 3.1 Wire Framing Specification
Every incoming binary frame follows a strict binary layout:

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
* When `1`, a 4-byte Little-Endian CRC-32C checksum is appended to the stream at `limit - 4`.
* The buffer must contain at least 9 bytes (5 header bytes + 4 trailer bytes).
* If the buffer contains fewer than 9 bytes, the parser raises `MalformedPayloadException`.

#### 2. Wire Strategy (Bits 6..4, Mask `0x70`): `BinaryEncodingStrategy`
* Code `0x0`: `ZERO_COPY_POST_ORDER`
* Codes `0x1` through `0x6`: Reserved
* Code `0x7`: Reserved sentinel for multi-byte header extension. Encountering `0x7` raises `UnsupportedEncodingStrategyException`.

#### 3. Schema Identity Strategy (Bits 3..0, Mask `0x0F`): `SchemaIdentityStrategy`
* Code `0x8`: `SelfDescribingSchema` (Ephemeral Strategy). Mandatory for all binary schema ingress (`.stvn_bd`).
* Codes `0x0` through `0x7`, `0x9` through `0xF`: Non-ephemeral strategies. Strictly prohibited for schema ingress; rejected fail-closed with `E028` / `ERR_UNSUPPORTED_STRATEGY` (HTTP 422).

### 3.3 Byte 5 MetaControlByte & Header Layout
* Byte 5 is the authoritative `MetaControlByte` governing metadata flags and document identity in binary frames.
* When transcoding or parsing Binary Encoding Strategy `0x7` (`ExplicitSha256`), the 32-byte cryptographic SHA-256 schema hash follows Byte 5 `MetaControlByte` (and any optional length-prefixed `:meta` strings).
* Overwriting or corrupting reserved high bits in Byte 5 corrupts `MetaControlByte` and triggers a zero-trust `StvnCorruptedBitPatternException`.

### 3.4 Hardware-Accelerated CRC-32C Validation Algorithm
The server executes the integrity verification algorithm within `SchemaPublishHandler`:

```java
// 1. Magic byte verification
if (binaryBytes.length < 5 ||
    binaryBytes[0] != (byte) 'S' || binaryBytes[1] != (byte) 'T' ||
    binaryBytes[2] != (byte) 'V' || binaryBytes[3] != (byte) 'N') {
    ctx.status(400);
    ctx.json(Map.of("error", "Bad Request", "message", "Invalid STVN binary: Magic preamble mismatch (expected 'STVN')"));
    return;
}

// 2. Inspect Byte 4 Control Byte
byte controlByte = binaryBytes[4];
boolean hasTrailer = (controlByte & 0x80) != 0;
if (hasTrailer) {
    if (binaryBytes.length < 9) {
        throw new MalformedPayloadException(
            "Buffer too small for STVN binary with CRC-32C trailer: requires at least 9 bytes, found " + binaryBytes.length
        );
    }
    CRC32C crc32c = new CRC32C();
    crc32c.update(binaryBytes, 0, binaryBytes.length - 4);
    long computedCrc = crc32c.getValue();
    ByteBuffer trailerBuf = ByteBuffer.wrap(binaryBytes).order(ByteOrder.LITTLE_ENDIAN);
    long expectedCrc = Integer.toUnsignedLong(trailerBuf.getInt(binaryBytes.length - 4));
    if (computedCrc != expectedCrc) {
        throw new MalformedPayloadException("CRC-32C trailer mismatch: payload corrupted or truncated");
    }
}

int encodingStrategy = (controlByte & 0x70) >>> 4;
if (encodingStrategy == 7) {
    throw new UnsupportedEncodingStrategyException("Strategy 0x7 is reserved for multi-byte header extension");
}

// 3. Positive Whitelist Gate: Strategy 0x8 (Ephemeral) Only
int identityStrategyCode = controlByte & 0x0F;
if (identityStrategyCode != 0x08) {
    ctx.status(422);
    ctx.json(List.of(CompileDiagnostic.ofCode(
        "E028",
        "ERR_UNSUPPORTED_STRATEGY",
        "Binary schema uploads must use Ephemeral Strategy (0x8); received: 0x" +
            Integer.toHexString(identityStrategyCode).toUpperCase(Locale.ROOT),
        1, 4, 4, 5
    )));
    return;
}
```

### 3.5 RootPointer Table Gating Parity
Within `SimpleSchemaRepositoryEngine.publishBinary`, the engine inspects the self-describing binary structure decoded via `StvnBinaryDecoder.open`:
1. Compiled `:defs` definitions catalog must be present (`E031` / `ERR_DOCUMENT_KIND_MISMATCH`).
2. Top-level `:type` instance declaration is strictly prohibited (`E031` / `ERR_DOCUMENT_KIND_MISMATCH`).
3. Top-level `:body` instance payload is strictly prohibited (`E031` / `ERR_DOCUMENT_KIND_MISMATCH`).
4. Header `SelfDescribingSchema` text and outlined definitions slot text (`StvnBinaryDecoder.extractDefinitionsSource`) must flatten to identical canonical definitions (`E028` / `MALFORMED_PAYLOAD` on divergence), with valid `:meta` and zero `:include` directives (`E005` / `ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT`).
5. Strategy `0x08` union-branch layout-distinctness verification (`StvnBinaryDecoder`) accepts discriminated multi-tuple `:Union` definitions such as `:Ieee754BitExact32` and `:Ieee754BitExact64` (disjoint via singleton `:QuietNanTag` vs. `:SignalingNanTag` enum subsets) and recursive `:JsonValue` definitions while failing closed on layout-ambiguous overlapping tuple union branches.

---

## 4. Enum Subset CAS Hashing Invariants & Non-Collision Guarantees

### 4.1 Mathematical Model & Non-Collision Property
Under `STVN_LANGUAGE_SPEC.md` § 4.8, an enum subset derives a constrained variant view (`#filterIncl` / `#filterExcl`) from a parent enum definition.

`StvnSchemaFlattener` flattens definitions into canonical pure-IR shape signatures, and the CAS address is derived via:
$$\text{CAS Hash} = \text{SHA-256}(\text{shapeSignature.getBytes(StandardCharsets.UTF\_8)})$$

Because the subset nominal name, parent reference, filter mode, and variant list feed into the canonical shape signature along with the `:meta` identity block:
$$\text{CAS}(:\text{Status}) \ne \text{CAS}(:\text{ActiveStatus}) \ne \text{CAS}(:\text{NonDeleted})$$

### 4.2 Invariants Enforced
1. **Root-Subset Isolation:** A root enum and any derived subset produce divergent CAS addresses.
2. **Sibling Isolation:** Sibling subsets with different variant selections produce divergent CAS addresses.
3. **Transitive Lineage Isolation:** In transitive chains (`:ExecutionStatus` $\to$ `:WorkableStatus` $\to$ `:ActiveStatus` $\to$ `:TaskStatus`), each tier produces a unique canonical shape and distinct CAS address.
4. **Storage Invariant:** Distinct addresses map to distinct files under the `2/64` filesystem CAS layout (`<prefix_2>/<full_hash_64>.stvn_cas.stvn`), preventing file overwrite.

---

## 5. REST Ingress Boundary & Dual-Mode Routing

### 5.1 Endpoint Signatures

| Route Path                            | HTTP Method | Supported Content-Type / Accept Header               | Pipeline Executed                                                                                   |
|:--------------------------------------|:-----------:|:-----------------------------------------------------|:----------------------------------------------------------------------------------------------------|
| `/api/v1/schemas/{name}`              |   `POST`    | `application/stvn`                                   | Double-Gate pure-IR ingress verification via `StvnCompiler.compile` and `StvnSchemaFlattener`.      |
| `/api/v1/schemas/{name}`              |   `POST`    | `application/stvn-bin` / `application/octet-stream`  | Zero-trust Byte 4/5 + CRC-32C check via `StvnBinaryDecoder.open` and `engine.publishBinary`.        |
| `/api/v1/artifacts/binary/{name}`     |   `POST`    | `application/stvn-bin` / `application/octet-stream`  | Direct Strategy `0x08` `.stvn_bd` binary ingress via `StvnBinaryDecoder.open` and `engine.publishBinary`. |
| `/api/v1/schemas/{name}/shapes/{sig}` |    `GET`    | N/A                                                  | Queries catalog metadata by nominal name and flattened shape signature.                             |
| `/api/v1/schemas/cas/{hash}`          |    `GET`    | `Accept: application/stvn` or `application/stvn-bin` | Returns unpacked `.stvn_d` text via `StvnCasPackager.unpackSourceText` or Strategy `0x08` `.stvn_bd` binary. |

---

## 6. HTTP Error Mapping Taxonomy Matrix

The server maps boundary and compilation events to HTTP status codes:

| Status Code | Status Name            | Trigger Condition                                                                                              | Source Exception / Outcome                                                               | Response Body Schema                                                                    |
|:------------|:-----------------------|:---------------------------------------------------------------------------------------------------------------|:-----------------------------------------------------------------------------------------|:----------------------------------------------------------------------------------------|
| `400`       | Bad Request            | Binary body is empty (`0 bytes`), magic bytes invalid, or CAS hash length `!= 64`.                             | `IllegalArgumentException`                                                               | `{"error": "Bad Request", "message": "<reason>"}`                                       |
| `404`       | Not Found              | Schema shape signature or CAS file hash does not exist.                                                        | Query miss                                                                               | Empty body                                                                              |
| `409`       | Conflict               | Schema name exists with a different hash, or hash exists under different name (Nominal Bijectivity violation). | `PublishResult.SchemaConflict`, `PublishResult.AliasConflict`                            | `{"error": "Conflict", "message": "Schema name '...' already exists..."}`               |
| `415`       | Unsupported Media Type | Request `Content-Type` is null or not supported.                                                               | Media type guard                                                                         | `{"error": "Unsupported Media Type", "message": "..."}`                                 |
| `422`       | Unprocessable Entity   | Capacity overflow (`E012` / `ERR_CAPACITY_OVERFLOW`), Gate 1/2 violation, compiler error (or raw tabs), CRC-32C mismatch, buffer < 9 bytes, non-`0x08` strategy (`E028`), or invalid `MetaControlByte`. | `CompileDiagnostic`, `MalformedPayloadException`, `UnsupportedEncodingStrategyException` | List of `CompileDiagnostic` records or `{"error": "<Category>", "message": "<reason>"}` |
| `200`       | OK                     | Idempotent publication. Schema name and hash match existing registration.                                      | `PublishResult.IdempotentCollision`                                                      | `SchemaMetadata` JSON object                                                            |
| `201`       | Created                | New schema verified, persisted to CAS, and cataloged. Emits `X-STVN-Warnings-Count: <N>` if warnings (e.g. `W003`) are present. | `PublishResult.Success`                                                                  | `SchemaMetadata` JSON object                                                            |
| `202`       | Accepted               | CAS write succeeded; catalog indexing deferred to background sweeper.                                          | `PublishResult.IndexingDeferred`                                                         | `SchemaMetadata` JSON object                                                            |

---

## 7. Concurrency & Background Sweeper Invariants

1. **Virtual Thread Execution:** Every HTTP request executes on an unpinned Java 21 Virtual Thread. Calculations for `CRC32C` and `MessageDigest` allocate state on the stack, preventing thread pinning.
2. **Zero-Trust Disk Isolation:** A payload that exceeds perimeter capacity bounds (`E012` / `ERR_CAPACITY_OVERFLOW`), fails CRC-32C validation, carries a non-`0x08` strategy, or violates Gate 1 or Gate 2 never touches the filesystem. The handler rejects the request before invoking `FileSystemCasStorage`.
3. **Relational Sweeper Quarantine:** If a physical file in the CAS directory suffers bit corruption, invalid filenames, illegal includes, missing `:meta`, or forbidden raw tabs, `RelationalProjectionSweeper` atomically relocates it to:
   `<CAS_ROOT>/.quarantine/<full_hash_64>.stvn_cas.stvn.<timestamp>.<REASON>.quarantine`
   The sweeper compiles outer `"stvn_cas"` envelopes under `StvnParserConfig.SYSTEM_DEFAULT` and compiles inner `.stvn_d` schemas via `StvnCompiler.compile(..., StvnParserConfig.DEFAULT)` before projecting pure-IR symbols.
   Supported reasons include: `EMPTY_PAYLOAD`, `CORRUPT_ENVELOPE`, `INVALID_TUPLE_FORMAT` (with `INVALID_TUPLE_ELEMENTS` if tuple elements are non-string), `INVALID_FILENAME_EXTENSION`, `MALFORMED_INNER_STRUCTURE`, `ILLEGAL_INCLUDES_IN_FLAT_SCHEMA`, `INVALID_INNER_AST`, `IDENTITY_MISMATCH`, `FLATTENING_ERROR`, and `HASH_MISMATCH`.
