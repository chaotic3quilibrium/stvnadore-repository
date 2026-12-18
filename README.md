# STVN Schema Repository Server (`stvnadore-repository`)

[![STVN Schema Repository Server](https://img.shields.io/badge/STVN-2.0.1-blue.svg)](https://github.com/chaotic3quilibrium/stvnadore-repository/blob/main/docs/architecture/01_STVN_SCHEMA_REPOSITORY_OVERVIEW.md)
[![Java 21 LTS](https://img.shields.io/badge/Java-21%20LTS-blue.svg)](https://openjdk.org/projects/jdk/21/)
[![Javalin Framework](https://img.shields.io/badge/Javalin-6.3.0-purple.svg)](https://javalin.io/)
[![Storage Topology](https://img.shields.io/badge/Storage-2%2F64%20CAS%20Sharding-orange.svg)]()
[![Null Safety](https://img.shields.io/badge/NullMarked-JSpecify%201.0.0-brightgreen.svg)]()

Production Content-Addressable Storage (CAS) and Pure-IR Relational Schema Catalog service for Strongly Typed Value Notation (STVN) 2.0.1. The server exposes a high-throughput, non-blocking REST API powered by Javalin 6 and Java 21 Virtual Threads, backed by PostgreSQL (or embedded H2) and a deterministic 2/64 `.stvn_cas.stvn` filesystem CAS store.

---

- Version: 2.0.1 - 2026.12.18

---

**Table of Contents**

<!-- TOC -->
* [STVN Schema Repository Server (`stvnadore-repository`)](#stvn-schema-repository-server-stvnadore-repository)
  * [Architecture Overview](#architecture-overview)
  * [REST API Specification](#rest-api-specification)
    * [Media Type Standard](#media-type-standard)
    * [1. Publish Schema (Dual-Mode Text or Binary)](#1-publish-schema-dual-mode-text-or-binary)
      * [Response Status Codes](#response-status-codes)
      * [Example Textual Request (`.stvn_d`)](#example-textual-request-stvn_d)
      * [Example 201 Response Body](#example-201-response-body)
    * [2. Publish Binary Definitions Artifact (Dedicated Route)](#2-publish-binary-definitions-artifact-dedicated-route)
      * [Response Status Codes](#response-status-codes-1)
      * [Example Binary Request (`.stvn_bd`)](#example-binary-request-stvn_bd)
    * [3. Lookup Schema by Shape Signature](#3-lookup-schema-by-shape-signature)
      * [Example Request](#example-request)
    * [4. Retrieve CAS Schema Payload by Hash (Text or On-Demand Binary)](#4-retrieve-cas-schema-payload-by-hash-text-or-on-demand-binary)
      * [Example Requests](#example-requests)
    * [5. HTTP Error Mapping Taxonomy](#5-http-error-mapping-taxonomy)
  * [Zero-Trust Ingress Boundary Verification & Wire Governance](#zero-trust-ingress-boundary-verification--wire-governance)
    * [Byte 4 Control Byte & Byte 5 MetaControlByte Layout](#byte-4-control-byte--byte-5-metacontrolbyte-layout)
    * [Hardware-Accelerated CRC-32C Verification](#hardware-accelerated-crc-32c-verification)
  * [Storage, CAS Topology & Lossless Pure-IR Relational Projection](#storage-cas-topology--lossless-pure-ir-relational-projection)
    * [2/64 Sharding Layout](#264-sharding-layout)
    * [CAS Envelope Framing Format (`#domain "stvn_cas"`)](#cas-envelope-framing-format-domain-stvn_cas)
    * [Lossless Pure-IR Symbol Projection (`schema_symbol_catalog`)](#lossless-pure-ir-symbol-projection-schema_symbol_catalog)
    * [Enum Subset CAS Hashing Invariants & Non-Collision Guarantees](#enum-subset-cas-hashing-invariants--non-collision-guarantees)
  * [Configuration & Environment Variables](#configuration--environment-variables)
  * [Building and Running](#building-and-running)
    * [Build with Maven](#build-with-maven)
    * [Local Execution with Embedded H2](#local-execution-with-embedded-h2)
    * [Production Execution with PostgreSQL & Docker](#production-execution-with-postgresql--docker)
* [Support](#support)
  * [License](#license)
    * [GNU AFFERO GENERAL PUBLIC LICENSE](#gnu-affero-general-public-license)
    * [REALLY HATE the GNU AFFERO GENERAL PUBLIC LICENSE, a.k.a. AGPLv3?](#really-hate-the-gnu-affero-general-public-license-aka-agplv3)
    * [FYI, I'd prefer to move stvnadore-repository to an Apache 2.0 license](#fyi-id-prefer-to-move-stvnadore-repository-to-an-apache-20-license)
    * [I'm not looking to win the lottery, I just don't want to work for free](#im-not-looking-to-win-the-lottery-i-just-dont-want-to-work-for-free)
* [Version History](#version-history)
  * [v2.0.1](#v201)
  * [v2.0.0](#v200)
<!-- TOC -->

---

## Architecture Overview

The STVN Schema Repository separates immutable content-addressable storage from lossless pure-IR relational indexing:

1. **Clean-Sheet 2/64 Content-Addressable Storage (CAS)**: Immutable schema sources (both `.stvn_d` and `.stvn_bd` uploads) persist as canonical `#domain "stvn_cas"` `.stvn_cas.stvn` envelopes sharded by their 64-character lowercase SHA-256 hex digest (`<CAS_ROOT>/<prefix_2>/<full_hash_64>.stvn_cas.stvn`).
2. **Pure-IR Compilation & Zero ANTLR CST Coupling**: All ingress validation and background reconciliation execute exclusively through `StvnCompiler.compile` and immutable `org.stvnadore.core.ir.*` records (`StvnDocument`, `StvnDefsCatalog`, `StvnDocumentMeta`, `StvnSchema`, `StvnValue`) with zero ANTLR CST, lexer, or parser coupling.
3. **Lossless Relational Catalog**: PostgreSQL/H2 tables (`version_catalog`, `schema_source_audit`, `schema_symbol_catalog`) enforce the $1:1$ Nominal Bijectivity Invariant (`UNIQUE (cas_hash)`) and project `StvnDefsCatalog` nominal types and typed constants (`BigInteger`, `BigDecimal`, 128-bit `#ns` `:TimeEpoch`, tripartite `:DateTime`) without 32-bit or 64-bit SQL numeric or timestamp truncation.
4. **Virtual Thread Execution**: Every incoming HTTP request executes on an unpinned Java 21 Virtual Thread.
5. **Zero-Trust Binary Ingress & On-Demand Binary Retrieval**: The edge layer verifies 4-byte `"STVN"` magic headers, hardware-accelerated CRC-32C trailers, Byte 4 Strategy `0x8` (`SelfDescribingSchema`) framing, Byte 5 `MetaControlByte` `#DEFS` (`0b01`) identity, and header-versus-payload canonical equivalence, while serving Strategy `0x8` `.stvn_bd` binary frames on demand via `Accept: application/stvn-bin`.
6. **Self-Healing Relational Projection Sweeper**: A background virtual thread scans 2/64 `.stvn_cas.stvn` envelopes, compiles outer envelopes under `StvnParserConfig.SYSTEM_DEFAULT` and inner schemas under `StvnParserConfig.DEFAULT`, verifies canonical SHA-256 digests, restores missing relational rows, and isolates corrupt files in `.quarantine/`.

Live Link: [POST /api/v1/schemas/{name}](https://mermaid.live/view#pako:eNqVVm1z4jYQ_is76hduwotxeEn40E4wZJJpSDhMr9PDNxnFXox6suSTZBKay3_vSLYJaS5pywfQSqvneXZXK_FIYpkgGZE1l_fxhioDy0mkIgEAEHCGwqwiUg5AKricTGHOi5SJiHyBVuvn7xGZ34RL6NCcdbbdjo43mFHdeRQ0w6eIfIcLKhKOahWR0K3NizvO9KaahsYnpkxBOSw3CmmiP0TkSy2g9il5LoXOMTYQSGFQmNZyl6MlWMjCoHqMyJzuuKQJzDBhFOzyLxF5qsFKtwqL5jlnMTVMio42WwGNtv25TT5YxCU-mEBmOeNoZZutqCzVjssBNOzsnCqNKpBizdL2ZHp-9tvV8lD_u5StO7anvSt5x0xM0BakYh0zQdWunFJtmaOARrAIWsd-AEcQGkUNpjvwHk7gCMY7g9CHnybT8_BQxB600hFIpYrcwLmiGdqaXkvRshA1nssp_omxcS6riJTWCC6Wyzn0PM_u6vk-ND6jkjBh-ivMUWmmDYoY3yP_RDlLXip3JFX0_5Z0G-O4WK9RwRHcFIYzgQlMvxVsS7nlhmCD8ddDBQe1rDScxXGRFZwau1UpqfRzxBNG01cB20grCLsupDYshiumDUw9r9uaej3vH0H_P8a3tZb5mhcKW5cLsEmZyLjIUBiLcM6pMSiqdJXtVc2haq_LETTCi7OW3x9AQIUULKYc5gpZRlN8V_V_4q53V2Z9xmwV4FpmTFAOY2YDZVtm3Nlyi48RCaihXKZWTGynDpu1BCjBQntOr-0XFQk464LqjYW6TDDLpSlvKVcs3_Pg5ldoPK8EknOmmRSHwR7iO-hZYVxr2qN9xhnVsN_nNEux5iw2r5vhdL_2FjzeQ1kap9-atfyqaVYR-V0xgzAVW-QyRzASgrMQGn5n0BtBrnDNHm79zobqze2gV94ZMdVucBhWBVhfzEpaqTBDQxNqSv59PXfZneTuIE7Gq4jMpTapwvDjlU3BhQ-NrQWTlsjVqQnl3X6rZaFivKVFwszzpIOrfQ81TcZWDtizxdHgc6G6ECi0PVE51xt0cZcqmm9gTOOvqZKFSGAVkQPr5ZNxwGU_4T1i7t6bBXJXU8qrTDApqtXn1yuMqQCbZ3iZVlf1s3AVkXPGMdxpg1lAdWikoin-mLNuHFRsvYPwj3A5nd1W74JLfj22RYDLxQ_66DXaArWRCmHGtGYihbptXDO4rMNC3leFfBtmf-3bBrcVpnpjMTNqYncYPxZUUWGYsCVqf9tbnYNYUSSkSVLFEjIyqsAmyVBl1Jrk0bpExGzQXucjiIjCpHhoxZJLFZFIPJEmyan4LGVW71aySDdktKZcY5MUeUKNu2IVfXZBkdg3thCGjPoOgYweyQMZdYd--9g77nvD3sDrn_r-sEl2ZDQ4bg-8Y__0ZNj3-t1u92Tw1CR_OdJu--Sk3-2ddPvD04E_HHabBBNmpJqVf4Lcf6GnvwES2ASn)

TinyURL Link: [POST /api/v1/schemas/{name}](https://tinyurl.com/yaywu6af)

```mermaid
flowchart TD
    Client["Client or IDE Plugin"] -->|"POST /api/v1/schemas/{name}"| Handler["SchemaPublishHandler (Virtual Threads)"]
    Handler -->|"Inspect Content-Type"| Router{"Payload Media Type?"}
    Router -->|"application/stvn (.stvn_d)"| TextCompile["StvnCompiler.compile (StvnParserConfig.DEFAULT)"]
    Router -->|"application/stvn-bin (.stvn_bd)"| BinDecode["StvnBinaryDecoder.open (CRC-32C + Strategy 0x8 + Byte 5 #DEFS)"]
    BinDecode -->|"Corrupt Frame or Non-0x8 Strategy"| RejectFrame["Reject: HTTP 400 or 422 (Zero Disk Persistence)"]
    BinDecode -->|"Valid Strategy 0x8 Frame"| BinCompile["StvnCompiler.compile (ByteBuffer + Outlined Equivalence Check)"]
    TextCompile -->|"Accumulated Errors"| RejectDiag["Reject: HTTP 422 (CompileDiagnostic List E001-E040)"]
    BinCompile -->|"Accumulated Errors"| RejectDiag
    TextCompile -->|"Valid Pure-IR StvnDocument"| Flatten["StvnSchemaFlattener.flatten (SHA-256 Canonical Preimage)"]
    BinCompile -->|"Valid Pure-IR StvnDocument"| Flatten
    Flatten -->|"Check Nominal Bijectivity"| Check{"Catalog Precheck?"}
    Check -->|"Same Name and Same Hash"| Idempotent["HTTP 200 OK (IdempotentCollision)"]
    Check -->|"Name Mutation or Alias Collision"| Conflict["Reject: HTTP 409 Conflict"]
    Check -->|"New Schema and New Hash"| Persist["Write Envelope to CAS (2/64: prefix_2/hash_64.stvn_cas.stvn)"]
    Persist -->|"Project Metadata and Pure-IR Symbols"| DB["PostgreSQL or H2 (version_catalog, schema_source_audit, schema_symbol_catalog)"]
    DB --> Complete["HTTP 201 Created"]

    subgraph Background ["Background Virtual Thread"]
        Sweeper["RelationalProjectionSweeper"] -->|"Scan 2/64 .stvn_cas.stvn"| CAS["FileSystemCasStorage"]
        Sweeper -->|"Verify SYSTEM_DEFAULT and DEFAULT Pure IR"| Flatten
        Sweeper -->|"Restore Missing Catalog and Symbol Rows"| DB
        Sweeper -->|"Corrupt File or Hash Mismatch"| Quarantine[".quarantine/"]
    end
```

---

## REST API Specification

### Media Type Standard

Schema payload bodies use `application/stvn` (for textual `.stvn_d` schemas) or `application/stvn-bin` / `application/octet-stream` (for compiled `.stvn_bd` binary definitions frames).

---

### 1. Publish Schema (Dual-Mode Text or Binary)

Validates, packages, and indexes a hermetic STVN 2.0.0 definitions schema (`.stvn_d` or `.stvn_bd`). Enforces CPU-bias-free perimeter bounds (`StvnVocabulary.DEFAULT_MAX_SIZE = 16,777,216` Unicode code points and `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES = 67,108,864` UTF-8 bytes) and the $1:1$ Nominal Bijectivity Invariant.

* **Method**: `POST`
* **Path**: `/api/v1/schemas/{name}`
* **Headers**: `Content-Type: application/stvn` OR `Content-Type: application/stvn-bin`
* **Request Body**: Raw STVN `.stvn_d` schema source text OR Strategy `0x8` compiled `.stvn_bd` binary definitions stream.

#### Response Status Codes

* `201 Created`: Schema validated, written to 2/64 CAS storage, and projected into `version_catalog`, `schema_source_audit`, and `schema_symbol_catalog`.
* `200 OK`: Idempotent publication (exact schema name and canonical SHA-256 hash already registered, including `W003` tautological facet variants).
* `202 Accepted`: CAS write succeeded; relational indexing deferred to background sweeper.
* `400 Bad Request`: Empty binary payload, invalid `"STVN"` magic header bytes, or unreadable binary header frame.
* `409 Conflict`: Schema name already exists with a different hash (`SchemaConflict`), or CAS hash already exists under a different schema name (`AliasConflict`).
* `415 Unsupported Media Type`: Request `Content-Type` is missing or unsupported.
* `422 Unprocessable Entity`: Capacity overflow (`E012`), Gate 1 or Gate 2 violation, accumulated STVN 2.0.0 compiler diagnostics (`E001`–`E040`), CRC-32C trailer mismatch, or non-`0x8` binary strategy.

#### Example Textual Request (`.stvn_d`)

```bash
curl -X POST http://localhost:8080/api/v1/schemas/user_profile.crm.stvn_d \
  -H "Content-Type: application/stvn" \
  --data-binary @user_profile.crm.stvn_d
```

Where `user_profile.crm.stvn_d` contains:

```stvn
// user_profile.crm.stvn_d
{
  :meta {
    #name "user_profile"
    #domain "crm"
    #kind #DEFS
  }
  :defs {
    :UserId { #unsigned #size 64 } :Int
    :DisplayName { #minSize 1 #maxSize 128 } :String
    :UserProfile :Tuple(:UserId :DisplayName)
  }
}
```

#### Example 201 Response Body

```json
{
  "schemaName": "user_profile.crm.stvn_d",
  "shapeSignature": "{:meta{#name \"user_profile\"#domain \"crm\"#kind #DEFS}:defs{:DisplayName{#minSize 1 #maxSize 128}:String :UserId{#unsigned #size 64}:Int :UserProfile :Tuple(:UserId :DisplayName)}}",
  "casHash": "4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890",
  "domain": "crm"
}
```

---

### 2. Publish Binary Definitions Artifact (Dedicated Route)

Ingests and verifies Strategy `0x8` (`SelfDescribingSchema`) compiled STVN binary definitions frames (`.stvn_bd`). Persists canonical `.stvn_cas.stvn` envelopes to 2/64 CAS storage so textual and binary publications share identical SHA-256 CAS hashes and reconcile uniformly.

* **Method**: `POST`
* **Path**: `/api/v1/artifacts/binary/{name}`
* **Headers**: `Content-Type: application/stvn-bin` (or `application/octet-stream`)
* **Request Body**: Strategy `0x8` `.stvn_bd` binary stream containing the 4-byte `"STVN"` magic header, Byte 4 control byte, Byte 5 `MetaControlByte` (`0b01` `#DEFS`), outlined definitions payload, and optional Little-Endian CRC-32C trailer.

#### Response Status Codes

* `201 Created`: Binary definitions frame verified, packaged into `.stvn_cas.stvn`, and indexed.
* `200 OK`: Idempotent publication.
* `400 Bad Request`: Binary payload is empty (`0 bytes`) or header framing is malformed.
* `409 Conflict`: Schema name mutation or alias collision rejected.
* `422 Unprocessable Entity`: CRC-32C trailer mismatch, Byte 4 non-`0x8` strategy, Byte 5 `#BODY` instance upload (`E031`), header-versus-outlined definitions divergence (`E028`), or STVN 2.0.0 semantic error.

#### Example Binary Request (`.stvn_bd`)

```bash
curl -X POST http://localhost:8080/api/v1/artifacts/binary/user_profile.crm.stvn_bd \
  -H "Content-Type: application/stvn-bin" \
  --data-binary @user_profile.crm.stvn_bd
```

---

### 3. Lookup Schema by Shape Signature

Queries catalog metadata for a registered schema matching a nominal name and flattened structural shape signature.

* **Method**: `GET`
* **Path**: `/api/v1/schemas/{name}/shapes/{signature}`
* **Response Status Codes**:
  * `200 OK`: Match found. Returns JSON `SchemaMetadata`.
  * `404 Not Found`: No matching schema name and shape signature found.

#### Example Request

```bash
curl -X GET "http://localhost:8080/api/v1/schemas/user_profile.crm.stvn_d/shapes/%7B%3Ameta%7B%23name%20%22user_profile%22%23domain%20%22crm%22%23kind%20%23DEFS%7D%3Adefs%7B%3AUserId%7B%23unsigned%20%23size%2064%7D%3AInt%7D%7D"
```

---

### 4. Retrieve CAS Schema Payload by Hash (Text or On-Demand Binary)

Fetches an immutable schema by its 64-character lowercase SHA-256 CAS hash, supporting content negotiation for both textual `.stvn_d` source and Strategy `0x8` `.stvn_bd` binary definitions frames.

* **Method**: `GET`
* **Path**: `/api/v1/schemas/cas/{hash}`
* **Headers**:
  * `Accept: application/stvn` (default): Returns unwrapped UTF-8 `.stvn_d` schema source (`Content-Type: application/stvn`).
  * `Accept: application/stvn-bin`: Encodes and returns a Strategy `0x8` `.stvn_bd` binary definitions frame with CRC-32C trailer (`Content-Type: application/stvn-bin`).
* **Response Status Codes**:
  * `200 OK`: Schema returned in the requested representation.
  * `400 Bad Request`: Hash parameter is not a 64-character hexadecimal string.
  * `404 Not Found`: Hash does not exist in CAS storage.

#### Example Requests

```bash
# Retrieve canonical textual .stvn_d source
curl -X GET http://localhost:8080/api/v1/schemas/cas/4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890 \
  -H "Accept: application/stvn"

# Retrieve Strategy 0x8 .stvn_bd binary definitions frame
curl -X GET http://localhost:8080/api/v1/schemas/cas/4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890 \
  -H "Accept: application/stvn-bin" \
  --output user_profile.crm.stvn_bd
```

---

### 5. HTTP Error Mapping Taxonomy

| Status Code | Status Name            | Trigger Condition                                                                                                                                      | Source Outcome / Exception                                      | Response Structure                                                           |
|:------------|:-----------------------|:-------------------------------------------------------------------------------------------------------------------------------------------------------|:----------------------------------------------------------------|:-----------------------------------------------------------------------------|
| `400`       | Bad Request            | Empty binary payload, invalid magic header (`!= "STVN"`), or invalid CAS hash length (`!= 64` hex chars).                                              | `IllegalArgumentException`, framing `MalformedPayloadException` | `{"error": "Bad Request", "message": "..."}` or `{"error": "Malformed Payload", ...}` |
| `404`       | Not Found              | Schema shape signature not found in catalog, or CAS file missing on disk.                                                                              | `Optional.empty()`                                              | Empty body                                                                   |
| `409`       | Conflict               | Schema name exists with different hash (`SchemaConflict`), or CAS hash exists under different name (`AliasConflict`).                                  | `PublishResult.SchemaConflict`, `PublishResult.AliasConflict`   | `{"error": "Conflict", "message": "..."}`                                    |
| `415`       | Unsupported Media Type | Missing or unsupported `Content-Type` header.                                                                                                          | Content type guard                                              | `{"error": "Unsupported Media Type", "message": "..."}`                      |
| `422`       | Unprocessable Entity   | Capacity overflow (`E012`), Gate 1/2 failure, compiler errors (`E001`–`E040`), CRC-32C mismatch, Strategy `0x7` missing CRC, or non-`0x8` strategy.    | `PublishResult.ValidationError`, `StvnVersionException`         | JSON array of `CompileDiagnostic` records (`canonicalCode`, `symbolicId`, coordinates) |
| `200`       | OK                     | Idempotent publication where schema name and canonical SHA-256 hash match existing registration.                                                       | `PublishResult.IdempotentCollision`                             | `SchemaMetadata` JSON object                                                 |
| `201`       | Created                | Schema validated, persisted to 2/64 `.stvn_cas.stvn` storage, and projected into relational tables.                                                    | `PublishResult.Success`                                         | `SchemaMetadata` JSON object                                                 |
| `202`       | Accepted               | CAS write succeeded; relational database indexing deferred to background sweeper.                                                                      | `PublishResult.IndexingDeferred`                                | `SchemaMetadata` JSON object                                                 |

---

## Zero-Trust Ingress Boundary Verification & Wire Governance

### Byte 4 Control Byte & Byte 5 MetaControlByte Layout

All STVN 2.0.0 binary streams begin with the 4-byte magic sequence (`0x53 0x54 0x56 0x4E`, ASCII `"STVN"`), followed by Byte 4 (Control Byte `1:3:4` bitmask) and Byte 5 (`MetaControlByte`):

```
Byte 4 (Control Byte):
Bit 7           Bit 6   Bit 5   Bit 4   Bit 3   Bit 2   Bit 1   Bit 0
+---------------+-----------------------+-------------------------------+
| HAS_TRAILER   |   ENCODING STRATEGY   |   SCHEMA IDENTITY STRATEGY    |
| (0x80)        |   (0x70)              |   (0x0F)                      |
+---------------+-----------------------+-------------------------------+

Byte 5 (MetaControlByte):
Bit 7   Bit 6   Bit 5   Bit 4   Bit 3        Bit 2      Bit 1   Bit 0
+-------------------------------+------------+----------+---------------+
|   RESERVED (MUST BE 0b0000)   | HAS_DOMAIN | HAS_NAME | DOCUMENT_KIND |
|   (0xF0)                      | (0x08)     | (0x04)   | (0x03)        |
+-------------------------------+------------+----------+---------------+
```

* **Byte 4 Bit 7 (`0x80 HAS_TRAILER_CRC32C`):** When set to `1`, a 4-byte Little-Endian CRC-32C trailer occupies `buffer.limit() - 4`. Strategy `0x7` (`ExplicitSha256`) requires Bit 7 to be set (`0x87`); `0x07` without CRC-32C fails closed immediately.
* **Byte 4 Bits 6..4 (`0x70 ENCODING STRATEGY`):** Selects `BinaryEncodingStrategy` (`0x0` = `ZERO_COPY_POST_ORDER`). Unrecognized encoding codes (`0x1`–`0x7`) fail closed with `HTTP 422`.
* **Byte 4 Bits 3..0 (`0x0F SCHEMA IDENTITY STRATEGY`):** Repository schema ingress requires Strategy `0x8` (`SelfDescribingSchema`). Runtime data strategies (`0x0`–`0x7`) are rejected on schema upload endpoints (`E028` / `ERR_UNSUPPORTED_STRATEGY`).
* **Byte 5 (`MetaControlByte`):** Bits `7..4` must be zero (`StvnCorruptedBitPatternException` otherwise). Bits `1..0` encode `StvnDocumentKind` (`0b00` `#BODY`, `0b01` `#DEFS`, `0b10` `#BODY_INCLUDE`, `0b11` `#DEFS_INCLUDE`). Repository `.stvn_bd` ingress requires `0b01` (`#DEFS`) together with explicit length-prefixed UTF-8 `#name` (Bit 2) and `#domain` (Bit 3) headers matching the embedded `:meta` block.

### Hardware-Accelerated CRC-32C Verification

When Byte 4 Bit 7 is set:

1. `StvnBinaryDecoder` verifies minimum buffer capacity (`>= 10` bytes covering 4 magic bytes, Byte 4, Byte 5, and 4-byte CRC-32C trailer).
2. `java.util.zip.CRC32C` computes the checksum over bytes `[0, limit - 4)` using hardware CPU intrinsics (SSE4.2 on x86-64, ARMv8 CRC on aarch64).
3. The decoder compares the computed CRC-32C against the Little-Endian 32-bit integer at `limit - 4`. Any mismatch fails closed before payload allocation or disk I/O.

---

## Storage, CAS Topology & Lossless Pure-IR Relational Projection

### 2/64 Sharding Layout

Envelope files are written under `<CAS_ROOT>` using a 2-character lowercase hexadecimal directory prefix and the full 64-character SHA-256 stem with extension `.stvn_cas.stvn`:

```
data/cas/
├── 4a/
│   └── 4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890.stvn_cas.stvn
└── .quarantine/
    └── 9999999999999999999999999999999999999999999999999999999999999999.stvn_cas.stvn.1793483986333.INVALID_INNER_AST.quarantine
```

### CAS Envelope Framing Format (`#domain "stvn_cas"`)

Each `.stvn_cas.stvn` file is a valid STVN 2.0.0 document declaring reserved system domain `#domain "stvn_cas"` (compiled exclusively under `StvnParserConfig.SYSTEM_DEFAULT`) and wrapping the nominal `.stvn_d` filename and `[SHA256-<hash>]`-fenced schema source:

```stvn
{:meta{#name "4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890"#domain "stvn_cas"#kind #BODY}:defs{:SchemaName :String :StvnDef{#preserveIndent #T}:String}:type :Tuple(:SchemaName :StvnDef):body ("user_profile.crm.stvn_d" """[SHA256-4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890]
{:meta{#name "user_profile"#domain "crm"#kind #DEFS}:defs{:UserId {#unsigned #size 64} :Int}}
[SHA256-4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890]""")}
```

### Lossless Pure-IR Symbol Projection (`schema_symbol_catalog`)

During publication and sweeper recovery, `JdbcIndexRepository` projects every non-prelude nominal type (`TYPE`) and typed constant (`CONSTANT`) from `StvnDefsCatalog` into `schema_symbol_catalog` inside the same database transaction:
* Arbitrary bit-width integers (such as `{ #size 256 } :Int` and `{ #unsigned #size 64 } :Int` values exceeding signed 64-bit SQL `BIGINT`) persist as exact decimal text (`BigInteger.toString()`).
* Arbitrary-precision exact decimals (`{ #exact #maxSize 80 } :Float`) persist via `BigDecimal.toPlainString()` without IEEE-754 rounding, preserving exact fractional zero scale (`0.0` vs. `0.00`).
* 128-bit nanosecond `:TimeEpoch` constants (`{ #ns } :TimeEpoch`) persist exact tick counts (`BigInteger.toString()`) and scale qualifier `#ns`.
* Tripartite `:DateTime` constants (`#offset`, `#zoned`, `#audited`) preserve exact temporal mode qualifiers and IANA zone identifiers (such as `America/New_York`).
* **Universal Unsigned Zero & Finite Numeric Domain Enforcement (`E009`)**: Zero-Trust ingress rejects signed negative zero (`-0`, `-0x0`, `-0b0`, `-0o0`, `-0.0`) and continuous IEEE-754 subnormal zero-ties (`|v| <= 2^-150` on `{ #size 32 } :Float` and `|v| <= 2^-1075` on 64-bit `:Float`) with HTTP `422` (`E009` / `ERR_INVALID_NUMERIC_LITERAL`) and zero `.stvn_cas.stvn` or catalog writes, while `JdbcIndexRepository` enforces a fail-closed `IllegalStateException` guard against prohibited non-finite (`NaN`, `+Infinity`, `-Infinity`) or negative-zero `StvnValue.StvnFloat` states.
* **Four-Package Standard Library Prelude Bridge & Non-Prelude Catalog Isolation (`55` Symbols)**: Schemas importing `:org/stvnadore/prelude` (`17` types, `8` regex constants), `:org/stvnadore/prelude/meta` (`4` types), `:org/stvnadore/prelude/ieee754` (`11` coarse IEEE-754 and RFC 8259 JSON interchange types), and `:org/stvnadore/prelude/ieee754/bits` (`15` bit-exact 22-bit and 51-bit NaN payload types, including `:Ieee754BitExact32` and `:Ieee754BitExact64`) publish as `.stvn_d` and Strategy `0x8` `.stvn_bd` frames without inserting any of the `55` Prelude symbols into `schema_symbol_catalog`, backed by a fail-closed `IllegalStateException` transaction-rollback guard in `JdbcIndexRepository`.

### Enum Subset CAS Hashing Invariants & Non-Collision Guarantees

`StvnSchemaFlattener` incorporates nominal enum subset declarations (`#filterIncl`, `#filterExcl`) and their resolved variant sets directly into the canonical flattened preimage:

$$\text{CAS}(:\text{Status}) \ne \text{CAS}(:\text{ActiveStatus}) \ne \text{CAS}(:\text{NonDeleted})$$

* An enum subset never collides with or overwrites its parent enum in 2/64 CAS storage.
* Sibling subsets with distinct variant selections produce distinct 64-character SHA-256 CAS addresses.
* Transitive subset derivation chains retain distinct cryptographic fingerprints at every level.

---

## Configuration & Environment Variables

| Variable       | Default Value                                | Description                                                  |
|:---------------|:---------------------------------------------|:-------------------------------------------------------------|
| `CAS_ROOT`     | `data/cas`                                   | Root directory for 2/64 `.stvn_cas.stvn` CAS storage.        |
| `DB_URL`       | `jdbc:postgresql://localhost:5432/stvnadore` | JDBC connection URL (PostgreSQL or H2).                      |
| `DB_USER`      | `postgres`                                   | Database connection username.                                |
| `DB_PASSWORD`  | `password`                                   | Database connection password.                                |
| `DB_AUTO_INIT` | `false`                                      | When `true`, automatically executes `schema.sql` on startup. |

---

## Building and Running

### Build with Maven

```bash
./mvnw clean test
./mvnw javadoc:jar
```

### Local Execution with Embedded H2

```bash
export DB_URL="jdbc:h2:mem:stvnadore;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE"
export DB_AUTO_INIT="true"
export CAS_ROOT="target/cas_data"
./mvnw exec:java -Dexec.mainClass="org.stvnadore.repository.RepositoryApplication"
```

### Production Execution with PostgreSQL & Docker

```bash
# 1. Start PostgreSQL
docker run --name stvn-postgres -e POSTGRES_DB=stvnadore -e POSTGRES_PASSWORD=password -p 5432:5432 -d postgres:16-alpine

# 2. Run Repository Server
export DB_URL="jdbc:postgresql://localhost:5432/stvnadore"
export DB_USER="postgres"
export DB_PASSWORD="password"
export DB_AUTO_INIT="true"
./mvnw exec:java -Dexec.mainClass="org.stvnadore.repository.RepositoryApplication"
```

---

# Support

**Website:** <https://github.com/chaotic3quilibrium/stvnadore-repository>

**Email:** [jim.oflaherty.jr@gmail.com](mailto:jim.oflaherty.jr+srrms@gmail.com)

---

## License

### [GNU AFFERO GENERAL PUBLIC LICENSE](https://github.com/chaotic3quilibrium/stvnadore-repository/blob/main/LICENSE.md)

The stvnadore-repository files are free software: you can redistribute it and/or modify it under the terms of the GNU Affero General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.

You should have received a copy of the [GNU Affero General Public License](https://www.gnu.org/licenses/agpl-3.0.en.html) along with this program. If not, see <https://www.gnu.org/licenses/>.

---

### REALLY HATE the GNU AFFERO GENERAL PUBLIC LICENSE, a.k.a. AGPLv3?

- It was chosen entirely because of Amazon's/AWS's (and many other wealthy corporations) historic abuses and exploitation of FOSS (Free Open Source Software)
- No Worries, I'd Love to Work with You

If the AGPLv3 doesn't work for you, I would LOVE to work with you to generate a **custom/different/commercial/non-profit/government license** for stvnadore-repository.

Please email: <jim.oflaherty.jr+srrml@gmail.com>, letting us know what license you would prefer. I am happy to discuss this with you.

---

### FYI, I'd prefer to move stvnadore-repository to an Apache 2.0 license

---

### I'm not looking to win the lottery, I just don't want to work for free

---

# Version History

## v2.0.1

- 2026.12.18
- Aligned with the `stvnadore-core:2.0.1` four-package (`55`-symbol) Standard Library Prelude (`:org/stvnadore/prelude`, `:org/stvnadore/prelude/meta`, `:org/stvnadore/prelude/ieee754`, and `:org/stvnadore/prelude/ieee754/bits`), certifying Zero-Trust `.stvn_d` and Strategy `0x8` `.stvn_bd` ingress, on-demand `Accept: application/stvn-bin` Strategy `0x8` content negotiation for `:QuietNanTag` / `:SignalingNanTag` discriminated multi-tuple `:Union`s (`:Ieee754BitExact32`, `:Ieee754BitExact64`) and recursive `:JsonValue` schemas, and `RelationalProjectionSweeper` reconciliation.
- Added a fail-closed `IllegalStateException` defense-in-depth guard with explicit JDBC transaction rollback in `JdbcIndexRepository` rejecting any forged `:org/stvnadore/prelude/*` or `#org/stvnadore/prelude/*` symbol in `schema_symbol_catalog` while certifying lossless projection of user-declared IEEE-754 and RFC 8259 JSON `:Type` and `#CONST` definitions.
- Aligned with `stvnadore-core:2.0.1` to enforce the Universal Unsigned Zero & Finite Numeric Domain Invariant across Zero-Trust `.stvn_d` and Strategy `0x8` `.stvn_bd` schema ingress (`E009` / `ERR_INVALID_NUMERIC_LITERAL`) while preserving 100% SHA-256 CAS digest compatibility on existing valid schemas.
- Eliminated unreachable non-finite (`NaN`, `+Infinity`, `-Infinity`) and signed negative-zero (`-0.0`) branches in `JdbcIndexRepository` in favor of a fail-closed `IllegalStateException` defense-in-depth guard with explicit JDBC transaction rollback.
- Certified lossless `schema_symbol_catalog` projection across unsigned zero radices (`0`, `0x0`, `0b0`, `0o0`), scale-preserved `{ #exact } :Float` decimals (`0.0` vs. `0.00`, `-1.0e-400`), and smallest representable IEEE-754 subnormals (`±1.401298464324817e-45` on `{ #size 32 } :Float` and `±4.9406564584124654e-324` on 64-bit `:Float`).

## v2.0.0

- 2026.12.06
- Clean-sheet STVN 2.0.0 Pure-IR architecture synchronized with `stvnadore-core:2.0.0`.
- Replaced all ANTLR CST, lexer, parser, and legacy AST inspection with `StvnCompiler.compile` and immutable `org.stvnadore.core.ir.*` records (`StvnDocument`, `StvnDefsCatalog`, `StvnDocumentMeta`, `StvnSchema`, `StvnValue`).
- Enforced CPU-bias-free STVN 2.0.0 capacity bounds (`StvnVocabulary.DEFAULT_MAX_SIZE = 16,777,216` Unicode code points and `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES = 67,108,864` UTF-8 bytes) with structured `E012` (`ERR_CAPACITY_OVERFLOW`) `CompileDiagnostic` reporting.
- Standardized physical CAS storage exclusively on 2/64 `<prefix_2>/<full_hash_64>.stvn_cas.stvn` sharding with `#domain "stvn_cas"` envelopes unpacked via `StvnParserConfig.SYSTEM_DEFAULT`.
- Unified `.stvn_d` and `.stvn_bd` CAS persistence and added on-demand Strategy `0x8` `.stvn_bd` binary definitions retrieval on `GET /api/v1/schemas/cas/{hash}` (`Accept: application/stvn-bin`).
- Added lossless pure-IR relational symbol projection (`schema_symbol_catalog`) for arbitrary-precision `BigInteger`, `BigDecimal`, 128-bit `#ns` `:TimeEpoch`, and tripartite `:DateTime` nominal types and constants.
- Upgraded `CompileDiagnostic` with canonical codes (`E001`–`E040`, `W001`–`W003`), symbolic identifiers, multi-error accumulation, and exact `[startOffset, endOffset)` token and Byte 5+ binary header span pinning.
- Enforced strict compiler hygiene (`-Werror`, `-Xlint:all`), Javadoc lint compliance (`doclint=all`, `failOnWarnings=true`), and `HYGIENE-01`/`02`/`03` architectural boundary tests.
