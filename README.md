# STVN Schema Repository (`stvnadore-repository`)

[![STVN Schema Repository](https://img.shields.io/badge/STVN-2.1.0-blue.svg)](https://github.com/chaotic3quilibrium/stvnadore-repository/blob/main/docs/architecture/01_STVN_SCHEMA_REPOSITORY_OVERVIEW.md)
[![Java 21 LTS](https://img.shields.io/badge/Java-21%20LTS-blue.svg)](https://openjdk.org/projects/jdk/21/)
[![Javalin Framework](https://img.shields.io/badge/Javalin-6.3.0-purple.svg)](https://javalin.io/)
[![Storage Topology](https://img.shields.io/badge/Storage-2%2F64%20CAS%20Sharding-orange.svg)]()
[![Null Safety](https://img.shields.io/badge/NullMarked-JSpecify%201.0.0-brightgreen.svg)]()

Production Content-Addressable Storage (CAS), Pure-STVN Control-Plane Wire Protocol, Zero-Dependency Client SDK / Headless CLI, and Pure-IR Relational Schema Catalog reactor for Strongly Typed Value Notation (STVN) 2.1.0. The two-module Maven reactor builds `stvnadore-repository-client` (an unshaded JPMS module exporting the `repo_api_v1` Tier 1 domain model, reflection-free Strategy `0x07` `0x87` binary / hermetic `.stvn` wire codecs, Java 21 `StvnSchemaRegistryClient`, zero-trust caching `RemoteStvnSchemaRegistry`, and headless `StvnRegistryCli` with an attached `-cli` fat classifier JAR) and `stvnadore-repository-server` (a Javalin 6 and Java 21 Virtual-Thread HTTP registry backed by PostgreSQL or embedded H2 and deterministic 2/64 `.stvn_cas.stvn` filesystem storage, with zero `application/json` or Jackson dependencies).

---

- Version: 2.1.0 - 2026.12.29

---

**Table of Contents**

<!-- TOC -->
* [STVN Schema Repository (`stvnadore-repository`)](#stvn-schema-repository-stvnadore-repository)
  * [Architecture Overview](#architecture-overview)
  * [Pure-STVN REST API Specification](#pure-stvn-rest-api-specification)
    * [Pure-STVN Media Type & Content Negotiation Standard](#pure-stvn-media-type--content-negotiation-standard)
    * [1. Health & Governance Introspection (`GET /api/v1/health`)](#1-health--governance-introspection-get-apiv1health)
    * [2. Publish Schema (`POST /api/v1/schemas/{name}` & `POST /api/v1/artifacts/binary/{name}`)](#2-publish-schema-post-apiv1schemasname--post-apiv1artifactsbinaryname)
      * [Example Textual Request (`.stvn_d`)](#example-textual-request-stvn_d)
      * [Example Hermetic Pure-STVN `201 Created` Response (`:SchemaCatalogEntry`)](#example-hermetic-pure-stvn-201-created-response-schemacatalogentry)
    * [3. Catalog Discovery, Schema Detail, Source & Shape Lookup](#3-catalog-discovery-schema-detail-source--shape-lookup)
    * [4. Document CAS Retrieval vs. Strategy `0x07` / `0x06` Per-`:Type` Wire Resolution](#4-document-cas-retrieval-vs-strategy-0x07--0x06-per-type-wire-resolution)
    * [5. Local Sandbox Rebinding & Reset (`LOCAL_SANDBOX` Mode Only)](#5-local-sandbox-rebinding--reset-local_sandbox-mode-only)
    * [6. HTTP Error Mapping Taxonomy (`:RepoErrorEnvelope`)](#6-http-error-mapping-taxonomy-repoerrorenvelope)
  * [Zero-Trust Ingress Boundary Verification & Wire Governance](#zero-trust-ingress-boundary-verification--wire-governance)
    * [Byte 4 Control Byte & Byte 5 MetaControlByte Layout](#byte-4-control-byte--byte-5-metacontrolbyte-layout)
    * [Hardware-Accelerated CRC-32C Verification](#hardware-accelerated-crc-32c-verification)
  * [Storage, CAS Topology & Lossless Pure-IR Relational Projection](#storage-cas-topology--lossless-pure-ir-relational-projection)
    * [2/64 Sharding Layout](#264-sharding-layout)
    * [CAS Envelope Framing Format (`#domain "stvn_cas"`)](#cas-envelope-framing-format-domain-stvn_cas)
    * [Lossless Pure-IR Symbol Projection (`schema_symbol_catalog`)](#lossless-pure-ir-symbol-projection-schema_symbol_catalog)
    * [Enum Subset CAS Hashing Invariants & Non-Collision Guarantees](#enum-subset-cas-hashing-invariants--non-collision-guarantees)
  * [Pure-STVN Java 21 Client SDK & Headless CI/CD CLI](#pure-stvn-java-21-client-sdk--headless-cicd-cli)
    * [Java 21 `StvnSchemaRegistryClient` & Zero-Trust `RemoteStvnSchemaRegistry`](#java-21-stvnschemaregistryclient--zero-trust-remotestvnschemaregistry)
    * [Headless CI/CD CLI (`StvnRegistryCli` & `-cli` Classifier Archive)](#headless-cicd-cli-stvnregistrycli---cli-classifier-archive)
  * [Configuration & Environment Variables](#configuration--environment-variables)
    * [Server Environment Variables (`RepositoryServerConfig`)](#server-environment-variables-repositoryserverconfig)
    * [Server CLI Flags, Client CLI Environment & Fixed Runtime Limits](#server-cli-flags-client-cli-environment--fixed-runtime-limits)
  * [Building and Running](#building-and-running)
    * [Build with Maven](#build-with-maven)
    * [Embedded H2 `LOCAL_SANDBOX` Inner-Loop Quickstart (Zero-PostgreSQL / Zero-Docker)](#embedded-h2-local_sandbox-inner-loop-quickstart-zero-postgresql--zero-docker)
    * [Embedded H2 `IMMUTABLE` + Scoped `API_TOKEN` Quickstart & `StvnRegistryCli` Verification](#embedded-h2-immutable--scoped-api_token-quickstart--stvnregistrycli-verification)
    * [Production Execution with PostgreSQL & Docker](#production-execution-with-postgresql--docker)
* [Support](#support)
  * [License](#license)
    * [GNU AFFERO GENERAL PUBLIC LICENSE](#gnu-affero-general-public-license)
    * [REALLY HATE the GNU AFFERO GENERAL PUBLIC LICENSE, a.k.a. AGPLv3?](#really-hate-the-gnu-affero-general-public-license-aka-agplv3)
    * [FYI, I'd prefer to move stvnadore-repository to an Apache 2.0 license](#fyi-id-prefer-to-move-stvnadore-repository-to-an-apache-20-license)
    * [I'm not looking to win the lottery, I just don't want to work for free](#im-not-looking-to-win-the-lottery-i-just-dont-want-to-work-for-free)
* [Version History](#version-history)
  * [v2.1.0](#v210)
  * [v2.0.1](#v201)
  * [v2.0.0](#v200)
<!-- TOC -->

---

## Architecture Overview

The STVN Schema Repository separates immutable content-addressable storage, shared JPMS Pure-STVN wire codecs, and lossless pure-IR relational indexing:

1. **Two-Module Zero-Jackson Reactor**: `stvnadore-repository-client` (`@NullMarked module org.stvnadore.repository.client`) encapsulates the shared `repo_api_v1.stvn_repo.stvn_d` Tier 1 domain records, `RepoApiWireCodec`, `StvnSchemaRegistryClient`, zero-trust caching `RemoteStvnSchemaRegistry`, and headless `StvnRegistryCli` (with standalone `stvnadore-repository-client-2.1.0-cli.jar` attached under the `cli` classifier while keeping the primary library JAR 100% unshaded) with zero server or Jackson dependencies; `stvnadore-repository-server` hosts the 12-route Javalin 6 HTTP edge, HikariCP/JDBC catalog, and background sweeper.
2. **Clean-Sheet 2/64 Content-Addressable Storage (CAS) & Fail-Closed Durability**: Schema sources (both `.stvn_d` and Strategy `0x08` `.stvn_bd` uploads) persist as canonical `#domain "stvn_cas"` `.stvn_cas.stvn` envelopes sharded under `<CAS_ROOT>/<prefix_2>/<full_hash_64>.stvn_cas.stvn`. Physical CAS `IOException` faults fail immediately with `HTTP 503` (`STORAGE_UNAVAILABLE`), reserving `HTTP 202` strictly for post-CAS relational projection faults.
3. **Shared Core Gate 1/2 Validation & Gate 3 Preimage/Lineage**: Ingress validation delegates Gate 1 and Gate 2 directly to `StvnCatalogSchemaValidator` (`0`-based USV coordinates), enforces per-`#domain` publish ACLs via constant-time SHA-256 `RegistryAuthPort` adapters, verifies `X-STVN-Expected-CAS` and `X-STVN-Supersedes-CAS` DAG lineage, and supports zero-write `X-STVN-Dry-Run: true` preflight verdicts.
4. **Lossless Relational Catalog & Per-`:Type` Wire Digest Resolution**: PostgreSQL/H2 tables (`version_catalog`, `schema_source_audit`, `schema_symbol_catalog`) enforce the $1:1$ Nominal Bijectivity Invariant (`UNIQUE (cas_hash)`), track `supersedes_cas_hash` lineage and `principal_id` audit events, and index Strategy `0x07` (`type_sha256`) and Strategy `0x06` (`type_uuid_v8`) wire digests on every cataloged `:Type`.
5. **Governance Modes & Self-Healing Sweeper**: Supports `IMMUTABLE` production governance and loopback-default `LOCAL_SANDBOX` development governance (`If-Match-CAS` atomic rebinding with same-hash active shard protection and `.sandbox_superseded/` archival), paired with `RelationalProjectionSweeper` reconciliation and `.quarantine/` isolation.

```mermaid
flowchart TD
    Client["Client, CLI, or IDE Plugin"] -->|"POST /api/v1/schemas/{name}"| Handler["SchemaPublishHandler (Virtual Threads)"]
    Handler -->|"Authenticate Bearer Token"| Auth{"RegistryAuthPort"}
    Auth -->|"401 #5 UNAUTHORIZED"| RejectWire["RepoApiWireCodec (0x87 Binary or Hermetic .stvn)"]
    Auth -->|"Valid Principal"| CoreVal["StvnCatalogSchemaValidator (Gate 1 and Gate 2 Pure IR)"]
    CoreVal -->|"422 #1 CompileDiagnostic List"| RejectWire
    CoreVal -->|"Valid + Domain ACL + Gate 3"| Check{"Catalog Precheck?"}
    Check -->|"Dry-Run"| DryRun["HTTP 200 OK (:DryRunVerdict, Zero Writes)"]
    Check -->|"Same Name and Same Hash"| Idempotent["HTTP 200 OK (:SchemaCatalogEntry)"]
    Check -->|"Name Mutation or Alias Collision"| Conflict["HTTP 409 Conflict (#2 :ConflictError)"]
    Check -->|"New Schema"| Persist["Write 2/64 Shard (503 on IOException)"]
    Persist -->|"Project Metadata, Symbols, and 0x06/0x07 Wire Digests"| DB["PostgreSQL or H2 (version_catalog, schema_source_audit, schema_symbol_catalog)"]
    DB --> Complete["HTTP 201 Created (:SchemaCatalogEntry)"]

    subgraph Background ["Background Virtual Thread"]
        Sweeper["RelationalProjectionSweeper"] -->|"Scan Active 2/64 Shards (Skip .quarantine/ and .sandbox_superseded/)"| CAS["FileSystemCasStorage"]
        Sweeper -->|"Restore Missing Catalog Rows (SWEEPER_RESTORED)"| DB
        Sweeper -->|"Corrupt Shard or Hash Mismatch"| Quarantine[".quarantine/"]
    end
```

---

## Pure-STVN REST API Specification

### Pure-STVN Media Type & Content Negotiation Standard

Every endpoint speaks Pure-STVN across both the data plane and the control plane (`repo_api_v1.stvn_repo.stvn_d`, package `:org/stvnadore/repo/v1`):
* **`Accept: application/stvn-bin`**: Control-plane payloads and `:RepoErrorEnvelope` errors serialize as Strategy `0x07` (`ExplicitSha256`) + CRC-32C (`0x87`) `.stvn_b` frames (`Content-Type: application/stvn-bin; proto=1`); schema source downloads serialize as Strategy `0x08` (`0x88`) `.stvn_bd` frames.
* **`Accept: application/stvn`, `*/*`, or omitted `Accept`**: Control-plane payloads and `:RepoErrorEnvelope` errors serialize as 2-space hermetic `#BODY` `.stvn` documents (`Content-Type: application/stvn; charset=utf-8`); schema source downloads return unwrapped UTF-8 `.stvn_d` text.
* **Unsupported `Accept` (such as `Accept: application/json` without `*/*`)**: Returns `406 Not Acceptable` with a hermetic textual `:RepoErrorEnvelope` (`#5 :ProtocolError("NOT_ACCEPTABLE", ...)`).

---

### 1. Health & Governance Introspection (`GET /api/v1/health`)

Returns `200 OK` (or `503 Service Unavailable` when JDBC or `CAS_ROOT` is unhealthy) with `:ServerHealth` reporting `serverVersion`, `stvnSpecVersion`, `registryMode` (`#IMMUTABLE` or `#LOCAL_SANDBOX`), `authMode` (`#NONE` or `#API_TOKEN`), `readAuthRequired`, `databaseHealthy`, `casWritable`, `authenticatedPrincipal`, and `allowedDomains`.

---

### 2. Publish Schema (`POST /api/v1/schemas/{name}` & `POST /api/v1/artifacts/binary/{name}`)

Validates, packages, and indexes a hermetic `.stvn_d` (`Content-Type: application/stvn`) or Strategy `0x08` `.stvn_bd` (`Content-Type: application/stvn-bin` or `application/octet-stream`) schema. Supports optional headers `Authorization: Bearer <token>`, `X-STVN-Expected-CAS: <64_hex>`, `X-STVN-Supersedes-CAS: <prior_64_hex>`, and `X-STVN-Dry-Run: true`.

#### Example Textual Request (`.stvn_d`)

```bash
curl -X POST http://localhost:8080/api/v1/schemas/user_profile.crm.stvn_d \
  -H "Content-Type: application/stvn" \
  -H "Accept: application/stvn" \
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

#### Example Hermetic Pure-STVN `201 Created` Response (`:SchemaCatalogEntry`)

```stvn
// publish_response.stvn
{
  :meta {
    #kind #BODY
  }
  :defs {
    :use [ :org/stvnadore/repo/v1 { #strip } ]
  }
  :type :SchemaCatalogEntry
  :body (
    "user_profile.crm.stvn_d"
    "crm"
    "4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890"
    #None
    "2026-12-24T12:00:00Z"
    0
  )
}
```

---

### 3. Catalog Discovery, Schema Detail, Source & Shape Lookup

* **`GET /api/v1/schemas?domain=&q=&limit=100&offset=0`**: Paginated catalog listing (`1 <= limit <= 1024`) returning `:CatalogPage`.
* **`GET /api/v1/schemas/{name}`**: Returns `:SchemaDetail` containing `:SchemaCatalogEntry`, `supersededByCasHashes`, and all projected `:SymbolSummary` tuples (including `:SymbolRootKind` and optional `typeSha256` / `typeUuidV8` wire digests).
* **`GET /api/v1/schemas/{name}/source`**: Returns unwrapped `.stvn_d` source text or Strategy `0x08` (`0x88`) `.stvn_bd` binary definitions frame with `X-STVN-Document-CAS` and `ETag`.
* **`GET /api/v1/schemas/{name}/shapes/{signature}`**: Returns `:SchemaCatalogEntry` matching nominal schema name and flattened shape signature.

---

### 4. Document CAS Retrieval vs. Strategy `0x07` / `0x06` Per-`:Type` Wire Resolution

* **`GET /api/v1/schemas/cas/{hash}`**: Resolves a schema by its 64-character lowercase hexadecimal Document CAS Hash, returning `.stvn_d` text or an on-demand `0x88` `.stvn_bd` frame with `X-STVN-Document-CAS`.
* **`GET /api/v1/schemas/wire-sha256/{typeHash}?domain=&fqni=`**: Resolves the owning schema from a Strategy `0x07` 32-byte (64-hex) per-`:Type` wire digest (`StvnSchemaHasher.computeSha256`). Returns `200 OK` (`.stvn_d` or `0x88` `.stvn_bd` + `X-STVN-Document-CAS` + `X-STVN-Symbol-FQNI`) when uniquely matched, `404` when absent, or `409 Conflict` (`#4 :AmbiguousWireTypeError`) when `>= 2` distinct schemas export that wire digest.
* **`GET /api/v1/schemas/wire-uuid/{uuid}?domain=&fqni=`**: Resolves the owning schema from a Strategy `0x06` 36-char lowercase UUIDv8 per-`:Type` wire digest (`StvnSchemaHasher.hashSchema`) with identical `200` / `404` / `409` `#4` semantics.

```bash
# Retrieve canonical textual .stvn_d source by Document CAS Hash
curl -X GET http://localhost:8080/api/v1/schemas/cas/4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890 \
  -H "Accept: application/stvn"

# Retrieve Strategy 0x08 (0x88) .stvn_bd binary definitions frame
curl -X GET http://localhost:8080/api/v1/schemas/cas/4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890 \
  -H "Accept: application/stvn-bin" \
  --output user_profile.crm.stvn_bd
```

---

### 5. Local Sandbox Rebinding & Reset (`LOCAL_SANDBOX` Mode Only)

Disabled (`404 Not Found`) when `STVN_REGISTRY_MODE=IMMUTABLE` (default):
* **`PUT /api/v1/sandbox/schemas/{name}`**: Requires `If-Match-CAS: <existing_64_hex>` (`409` `#2 #Right` `#STALE_SANDBOX_CAS` on stale hash), preserves active 2/64 shards on same-hash rebinds while archiving superseded hashes to `.sandbox_superseded/`, appends `'SANDBOX_REBIND'` to `schema_source_audit`, and returns `200 OK` `:SandboxRebindReceipt`.
* **`POST /api/v1/sandbox/reset`**: Requires `X-STVN-Confirm-Sandbox-Reset: true`, archives active 2/64 shards to `.sandbox_superseded/`, clears catalog tables in foreign-key order, and returns `200 OK` `:SandboxResetReceipt`.

---

### 6. HTTP Error Mapping Taxonomy (`:RepoErrorEnvelope`)

| Status Code | Status Name            | Trigger Condition                                                                                                       | Wire Response Structure (`repo_api_v1`)                                  |
|:------------|:-----------------------|:------------------------------------------------------------------------------------------------------------------------|:-------------------------------------------------------------------------|
| `400`       | Bad Request            | Empty binary payload, invalid `"STVN"` magic header, invalid 64-hex hash or UUID, invalid pagination, or missing confirmation header. | `:RepoErrorEnvelope` `#5 :ProtocolError` (`"BAD_REQUEST"`)               |
| `401`       | Unauthorized           | Missing or invalid `Authorization: Bearer <token>` under `AuthMode.API_TOKEN`.                                          | `:RepoErrorEnvelope` `#5 :ProtocolError` (`"UNAUTHORIZED"`)              |
| `403`       | Forbidden              | Principal lacks publish permission for `:meta #domain`.                                                                 | `:RepoErrorEnvelope` `#3 :DomainForbiddenError`                          |
| `404`       | Not Found              | Unknown route, disabled sandbox route in `IMMUTABLE` mode, or missing schema / CAS hash / wire digest.                  | `:RepoErrorEnvelope` `#5 :ProtocolError` (`"NOT_FOUND"`)                 |
| `406`       | Not Acceptable         | `Accept` header excludes both `application/stvn-bin` and `application/stvn`.                                            | Hermetic UTF-8 `:RepoErrorEnvelope` `#5 :ProtocolError` (`"NOT_ACCEPTABLE"`) |
| `409`       | Conflict               | Name mutation (`#SCHEMA_CONFLICT`), stale sandbox CAS (`#STALE_SANDBOX_CAS`), alias collision, or ambiguous wire digest. | `:RepoErrorEnvelope` `#2 :ConflictError` or `#4 :AmbiguousWireTypeError` |
| `415`       | Unsupported Media Type | Missing or unsupported write `Content-Type` header.                                                                     | `:RepoErrorEnvelope` `#5 :ProtocolError` (`"UNSUPPORTED_MEDIA_TYPE"`)    |
| `422`       | Unprocessable Entity   | Capacity overflow (`E012`), Gate 1/2 compiler or identity error (`E001`–`E040`), CRC-32C / non-`0x08` error, or Gate 3 preimage/lineage mismatch (`E031`). | `:RepoErrorEnvelope` `#1 :NonEmptyDiagnosticList`                        |
| `503`       | Service Unavailable    | Physical `CasStorageIOException` on CAS write, or degraded `/api/v1/health` probe.                                      | `:RepoErrorEnvelope` `#5 :ProtocolError` (`"STORAGE_UNAVAILABLE"`) or `:ServerHealth` |
| `200`       | OK                     | Idempotent publication (`:SchemaCatalogEntry`), dry-run (`:DryRunVerdict`), catalog query, or sandbox operation.        | Negotiated `repo_api_v1` payload or `.stvn_d` / `0x88` `.stvn_bd`        |
| `201`       | Created                | New schema persisted to 2/64 `.stvn_cas.stvn` storage and projected into relational tables.                             | `:SchemaCatalogEntry` (`+ Location` & `X-STVN-Warnings-Count`)           |
| `202`       | Accepted               | Physical CAS write succeeded on disk; relational projection faulted and was deferred to `RelationalProjectionSweeper`.  | `:SchemaCatalogEntry` (`+ X-STVN-Warnings-Count`)                        |

---

## Zero-Trust Ingress Boundary Verification & Wire Governance

### Byte 4 Control Byte & Byte 5 MetaControlByte Layout

All STVN binary streams begin with the 4-byte magic sequence (`0x53 0x54 0x56 0x4E`, ASCII `"STVN"`), followed by Byte 4 (Control Byte `1:3:4` bitmask) and Byte 5 (`MetaControlByte`):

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

* **Byte 4 Bit 7 (`0x80 HAS_TRAILER_CRC32C`):** Appends a 4-byte Little-Endian CRC-32C trailer at `buffer.limit() - 4`. Strategy `0x07` control-plane frames always use `0x87`, and on-demand Strategy `0x08` `.stvn_bd` frames always use `0x88`.
* **Byte 4 Bits 6..4 (`0x70 ENCODING STRATEGY`):** Selects `BinaryEncodingStrategy` (`0x0` = `ZERO_COPY_POST_ORDER`). Unrecognized codes (`0x1`–`0x7`) fail closed with `HTTP 422`.
* **Byte 4 Bits 3..0 (`0x0F SCHEMA IDENTITY STRATEGY`):** Repository schema uploads require Strategy `0x08` (`SelfDescribingSchema`). Runtime data strategies (`0x00`–`0x07`) are rejected on schema upload routes (`E028` / `ERR_UNSUPPORTED_STRATEGY`).
* **Byte 5 (`MetaControlByte`):** Bits `7..4` must equal zero. Repository `.stvn_bd` ingress requires `0b01` (`#DEFS`) with explicit `#name` and `#domain` matching the embedded `:meta` block.

### Hardware-Accelerated CRC-32C Verification

When Byte 4 Bit 7 is set:
1. `StvnBinaryDecoder` verifies minimum buffer capacity covering magic bytes, control headers, and the 4-byte CRC-32C trailer.
2. `java.util.zip.CRC32C` computes the checksum over `[0, limit - 4)` using hardware CPU intrinsics (SSE4.2 on x86-64, ARMv8 CRC on aarch64).
3. Any trailer mismatch fails closed before payload allocation or disk I/O.

---

## Storage, CAS Topology & Lossless Pure-IR Relational Projection

### 2/64 Sharding Layout

Envelope files are written under `<CAS_ROOT>` using a 2-character lowercase hexadecimal directory prefix and the full 64-character SHA-256 stem with extension `.stvn_cas.stvn`, alongside `.quarantine/` and `.sandbox_superseded/`:

```
data/cas/
├── 4a/
│   └── 4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890.stvn_cas.stvn
├── .quarantine/
│   └── 9999999999999999999999999999999999999999999999999999999999999999.stvn_cas.stvn.1793483986333.INVALID_INNER_AST.quarantine
└── .sandbox_superseded/
    └── 7b09c2a1e4d5f60718293a4b5c6d7e8f90123456789abcdef0123456789a4412.1793484100000.stvn_cas.stvn
```

### CAS Envelope Framing Format (`#domain "stvn_cas"`)

Each `.stvn_cas.stvn` file is a valid STVN document declaring reserved system domain `#domain "stvn_cas"` (compiled exclusively under `StvnParserConfig.SYSTEM_DEFAULT`) and wrapping the canonical `.stvn_d` filename and `[SHA256-<hash>]`-fenced schema source:

```stvn
{:meta{#name "4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890"#domain "stvn_cas"#kind #BODY}:defs{:SchemaName :String :StvnDef{#preserveIndent #T}:String}:type :Tuple(:SchemaName :StvnDef):body ("user_profile.crm.stvn_d" """[SHA256-4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890]
{:meta{#name "user_profile"#domain "crm"#kind #DEFS}:defs{:UserId {#unsigned #size 64} :Int}}
[SHA256-4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890]""")}
```

### Lossless Pure-IR Symbol Projection (`schema_symbol_catalog`)

During publication, sandbox rebind, and sweeper recovery, `JdbcIndexRepository` projects every non-system nominal type (`TYPE`) and typed constant (`CONSTANT`) from `StvnDefsCatalog` into `schema_symbol_catalog` inside the same database transaction:
* Arbitrary bit-width integers (`{ #size 256 } :Int`, `{ #unsigned #size 64 } :Int`) persist as exact decimal text (`BigInteger.toString()`).
* Arbitrary-precision exact decimals (`{ #exact #maxSize 80 } :Float`) persist via `BigDecimal.toPlainString()` without IEEE-754 rounding, preserving fractional zero scale (`0.0` vs. `0.00`).
* 128-bit nanosecond `:TimeEpoch` constants persist exact tick counts and scale qualifier `#ns`, and tripartite `:DateTime` constants preserve `#offset`, `#zoned`, and `#audited` IANA zone identifiers.
* Every `TYPE` row indexes its Strategy `0x07` 64-hex SHA-256 wire digest (`type_sha256` via `StvnSchemaHasher.computeSha256`) and Strategy `0x06` 36-char lowercase UUIDv8 wire digest (`type_uuid_v8` via `StvnSchemaHasher.hashSchema`) for `O(1)` autonomous decoder schema lookup.
* **Bundled System-Symbol & Numeric Domain Isolation**: `JdbcIndexRepository` enforces a fail-closed `IllegalStateException` transaction-rollback guard against any forged `:org/stvnadore/prelude/*` (`55` Prelude symbols) or `:org/stvnadore/repo/v1/*` (`36` control-plane types) FQNI (`StvnRepoApi.isBundledSystemSymbolFqni`) and any prohibited non-finite or signed negative-zero `StvnValue.StvnFloat` state.

### Enum Subset CAS Hashing Invariants & Non-Collision Guarantees

`StvnSchemaFlattener` incorporates nominal enum subset declarations (`#filterIncl`, `#filterExcl`) and their resolved variant sets directly into the canonical flattened preimage:

$$\text{CAS}(:\text{Status}) \ne \text{CAS}(:\text{ActiveStatus}) \ne \text{CAS}(:\text{NonDeleted})$$

---

## Pure-STVN Java 21 Client SDK & Headless CI/CD CLI

### Java 21 `StvnSchemaRegistryClient` & Zero-Trust `RemoteStvnSchemaRegistry`

The unshaded `io.github.chaotic3quilibrium:stvnadore-repository-client:2.1.0` artifact depends exclusively on `stvnadore-core` and `org.jspecify:jspecify` (`java.net.http` from Java 21 LTS; zero Jackson or server classpath bloat):

* **Total Sealed VOP Outcomes (`org.stvnadore.repository.client`):** Every operation returns an exhaustive Tier 1 `@NullMarked` sealed outcome (`HealthOutcome`, `PublishOutcome`, `SandboxRebindOutcome`, `SandboxResetOutcome`, `CatalogListOutcome`, `SchemaDetailOutcome`, `SchemaFetchOutcome`) without throwing unchecked exceptions for HTTP status errors, validation rejections, conflicts, or network timeouts.
* **Offline Non-Loopback Cleartext Bearer Guard:** Blocks transmitting Bearer tokens over non-loopback `http://` endpoints offline (`InsecureTransportBlocked`) before opening any socket unless `allowInsecureHttpAuth(true)` is explicitly set.
* **Client-Side Cryptographic Preimage Verification:** Every schema download (`/schemas/{name}/source`, `/schemas/cas/{hash}`, `/wire-sha256/{typeHash}`, `/wire-uuid/{uuid}`) re-validates Gate 1/2 invariants and re-computes the canonical flattened SHA-256 digest locally, returning `SchemaFetchOutcome.TamperedPayloadRejected` on mismatch.
* **Autonomous Strategy `0x06` / `0x07` Wire Resolution (`RemoteStvnSchemaRegistry`):** Implements `StvnBinaryDecoder.StvnSchemaRegistry`, pre-checking `StvnRepoApi` control-plane types in `O(1)`, fetching unknown wire digests remotely, verifying `StvnSchemaHasher` per-`:Type` digests locally (throwing `PoisonedRegistryPayloadException` on mismatch), and caching verified `StvnSchema` instances across both UUIDv8 and SHA-256 keys.

```java
StvnRegistryClientConfig config = StvnRegistryClientConfig.builder("https://registry.example.org")
    .bearerTokenSupplier(() -> Optional.ofNullable(System.getenv("STVN_REGISTRY_TOKEN")))
    .build();

try (StvnSchemaRegistryClient client = new StvnSchemaRegistryClient(config)) {
    PublishOutcome outcome = client.publishPreparedFile(
        Path.of("schemas/checkout_root.commerce.stvn_di"),
        PublishOptions.DEFAULT
    );
    RemoteStvnSchemaRegistry wireRegistry = new RemoteStvnSchemaRegistry(client);
    StvnBinaryDecoder.RootPointer root = StvnBinaryDecoder.open(wirePayloadBuffer, wireRegistry);
}
```

### Headless CI/CD CLI (`StvnRegistryCli` & `-cli` Classifier Archive)

`maven-shade-plugin` attaches a standalone executable fat JAR under the `cli` classifier (`stvnadore-repository-client-2.1.0-cli.jar`) while leaving `stvnadore-repository-client-2.1.0.jar` unshaded. Bearer tokens are read exclusively from environment variable `STVN_REGISTRY_TOKEN`.

```bash
# 1. Offline recursive Gate 1/2 verification (.stvn_d and modular .stvn_di workspaces)
java -jar stvnadore-repository-client-2.1.0-cli.jar verify ./schemas --format text

# 2. Health probe emitting zero-warning STRICT hermetic .stvn
export STVN_REGISTRY_TOKEN="<ci-bearer-token>"
java -jar stvnadore-repository-client-2.1.0-cli.jar health \
  --url https://registry.example.org \
  --format stvn

# 3. Pre-flight verified CI publication with strict relational indexing
java -jar stvnadore-repository-client-2.1.0-cli.jar publish ./schemas \
  --url https://registry.example.org \
  --strict-index

# 4. Cryptographically verified Strategy 0x08 (.stvn_bd) binary fetch by Document CAS Hash
java -jar stvnadore-repository-client-2.1.0-cli.jar fetch \
  --cas 4a1f8b3c9d02e7716c5409f8a12b3e4d5f60718293a4b5c6d7e8f9012345e890 \
  --url https://registry.example.org \
  --binary \
  --out build/user_profile.crm.stvn_bd
```

Example hermetic `--format stvn` output from `health`:

```stvn
// health_response.stvn
{
  :meta {
    #kind #BODY
  }
  :defs {
    :use [ :org/stvnadore/repo/v1 { #strip } ]
  }
  :type :ServerHealth
  :body (
    "2.1.0"
    "2.1.0"
    #IMMUTABLE
    #API_TOKEN
    #FALSE
    #TRUE
    #TRUE
    #Some "ci_publisher"
    [
      "crm"
      "commerce"
    ]
  )
}
```

| Exit Code | Meaning | Trigger Conditions |
|:----------|:--------|:-------------------|
| `0` | Success | `200` healthy probe, clean offline `verify`, `201`/`200` (or `202` without `--strict-index`) `publish`, or verified `fetch`. |
| `2` | Validation or Usage Error | Invalid CLI flags, batch `--supersedes`, offline Gate 1/2 failure, or remote `HTTP 422 ValidationRejected`. |
| `3` | Catalog or Wire Conflict | `HTTP 409` (`SchemaConflict`, `AliasConflict`, or `AmbiguousWireType`). |
| `4` | Auth or Transport Security | `HTTP 401`, `HTTP 403 DomainForbidden`, or offline non-loopback cleartext HTTP `InsecureTransportBlocked`. |
| `5` | Storage, Integrity, or Transport | `HTTP 202` with `--strict-index`, `HTTP 503`/`5xx`, `HTTP 404` on `fetch`, `TamperedPayloadRejected`, or network timeout/error. |

---

## Configuration & Environment Variables

### Server Environment Variables (`RepositoryServerConfig`)

`RepositoryApplication` resolves all startup settings via `RepositoryServerConfig.fromEnvironment(System.getenv(), args)`. By default, the server fails closed toward production safety (`STVN_REGISTRY_MODE=IMMUTABLE`, `DB_URL=jdbc:postgresql://localhost:5432/stvnadore`, and `DB_AUTO_INIT=false`).

| Variable | Default | Accepted Values / Format | Fail-Fast Validation & Runtime Behavior |
|:---------|:--------|:-------------------------|:----------------------------------------|
| `STVN_REGISTRY_MODE` | `IMMUTABLE` | `IMMUTABLE` or `LOCAL_SANDBOX` (case-insensitive) | Rejects unknown values with `IllegalArgumentException`. `IMMUTABLE` disables `/api/v1/sandbox/**` (`404`); `LOCAL_SANDBOX` enables `If-Match-CAS` rebind and reset routes. |
| `STVN_HOST` | `0.0.0.0` (`IMMUTABLE`) or `127.0.0.1` (`LOCAL_SANDBOX`) | Non-blank hostname or IPv4/IPv6 literal | Rejects blank hosts. In `LOCAL_SANDBOX`, rejects non-loopback addresses (`IllegalArgumentException`) unless `--allow-non-loopback-sandbox` is passed on the command line. |
| `STVN_PORT` | `8080` | Integer `0..65535` (`0` selects an ephemeral OS port) | Rejects non-integers (`NumberFormatException`) and out-of-range ports (`IllegalArgumentException`). |
| `STVN_AUTH_MODE` | `NONE` | `NONE` or `API_TOKEN` (case-insensitive) | Rejects unknown values with `IllegalArgumentException`. Selects `NoOpRegistryAuthAdapter` (`NONE`) or constant-time SHA-256 `TokenRegistryAuthAdapter` (`API_TOKEN`). |
| `STVN_READ_AUTH_REQUIRED` | `false` | `true` or `false` | Evaluated when `STVN_AUTH_MODE=API_TOKEN`. When `false`, read routes (including `GET /api/v1/health`) allow anonymous reads; when `true`, all read routes (including `GET /api/v1/health`) require a valid Bearer token (`401` otherwise). |
| `STVN_AUTH_TOKENS` | *(unset)* | `<principalId>:<64_hex_sha256>:<domain1,domain2\|*>[;...]` | Required when `STVN_AUTH_MODE=API_TOKEN` (`IllegalArgumentException` if blank). `<principalId>` must match `^[a-zA-Z_][a-zA-Z0-9_-]{0,63}$`, `<64_hex_sha256>` must be the 64-character hex SHA-256 digest of the UTF-8 Bearer token (`^[0-9a-fA-F]{64}$`, never raw plaintext), and domains must be `*` or comma-separated `^[a-zA-Z0-9_-]{1,64}$`. |
| `CAS_ROOT` | `data/cas` | Local directory path | Root directory for 2/64 `<prefix_2>/<full_hash_64>.stvn_cas.stvn` shards, `.quarantine/`, and `.sandbox_superseded/`. Created automatically on write or health probe. |
| `DB_URL` | `jdbc:postgresql://localhost:5432/stvnadore` | PostgreSQL 15+ or H2 (`MODE=PostgreSQL`) JDBC URL | Verified eagerly by `HikariDataSource` at boot; fails closed with `HikariPool$PoolInitializationException` if unreachable. |
| `DB_USER` | `postgres` | Database username | Passed directly to HikariCP (`sa` recommended for embedded H2). |
| `DB_PASSWORD` | `password` | Database password | Passed directly to HikariCP (use a non-empty value such as `sa` for embedded H2; never assign `$env:DB_PASSWORD = ""` in Windows PowerShell). |
| `DB_AUTO_INIT` | `false` | `true` or `false` | When `true`, `DatabaseInitializer` executes classpath `/schema.sql` (`CREATE TABLE IF NOT EXISTS` and `CREATE INDEX IF NOT EXISTS`) idempotently on startup. Keep `false` in managed production PostgreSQL environments. |
| `SWEEPER_INTERVAL_MS` | `60000` | Positive integer (`> 0`) milliseconds | Rejects `<= 0` (`IllegalArgumentException`). Sleep interval between background `RelationalProjectionSweeper` reconciliation passes. |

### Server CLI Flags, Client CLI Environment & Fixed Runtime Limits

* **Server Command-Line Flag (`--allow-non-loopback-sandbox`):** Explicit override passed to `RepositoryApplication` permitting non-loopback `STVN_HOST` bindings (such as `0.0.0.0` inside an isolated container bridge) while `STVN_REGISTRY_MODE=LOCAL_SANDBOX` is active.
* **Client CLI Environment Variable (`STVN_REGISTRY_TOKEN`):** Read exclusively by `StvnRegistryCli` (`stvnadore-repository-client-2.1.0-cli.jar`) to supply the raw `Authorization: Bearer <token>` credential on `health`, `publish`, and `fetch` without exposing secrets in process argument lists.
* **Fixed Runtime Pool & Frame Constants (`RepositoryApplication`):** HikariCP runs with `maximumPoolSize=10`, `minimumIdle=2`, `idleTimeout=30000` ms, and `connectionTimeout=5000` ms. Javalin / Jetty runs on Java 21 Virtual Threads with `http.maxRequestSize = 68,157,440` bytes (`65 MiB`, `1 MiB` above `StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES`) so payloads exceeding `64 MiB` receive a structured Pure-STVN `HTTP 422` (`E012` / `ERR_CAPACITY_OVERFLOW`) diagnostic instead of a transport socket reset.

---

## Building and Running

### Build with Maven

**Windows PowerShell:**

```powershell
.\mvnw.cmd clean test
.\mvnw.cmd clean install -DskipTests
.\mvnw.cmd compile javadoc:jar -Prelease
```

**Linux / macOS (`bash`):**

```bash
./mvnw clean test
./mvnw clean install -DskipTests
./mvnw compile javadoc:jar -Prelease
```

### Embedded H2 `LOCAL_SANDBOX` Inner-Loop Quickstart (Zero-PostgreSQL / Zero-Docker)

> [!NOTE]
> **Reactor Install Prerequisite:** When running from a fresh source checkout, execute `.\mvnw.cmd clean install -DskipTests` (`./mvnw clean install -DskipTests` on Linux/macOS) once from the reactor root first so `stvnadore-repository-client` and the standalone `-cli` archive are built locally before invoking `-pl stvnadore-repository-server` or `StvnRegistryCli`.

Launching `RepositoryApplication` without `DB_*` variables connects to the fail-closed production default `jdbc:postgresql://localhost:5432/stvnadore` and exits with `Connection to localhost:5432 refused` if PostgreSQL is not running. For local schema authoring and live pairing with IntelliJ IDEA (**Settings | Tools | STVN Schema Registries** -> pre-seeded **Local Sandbox** at `http://127.0.0.1:8080`), run the server on embedded in-memory H2:

**Windows PowerShell:**

```powershell
$env:DB_URL = "jdbc:h2:mem:stvn_sandbox;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"
$env:DB_USER = "sa"
$env:DB_PASSWORD = "sa"
$env:DB_AUTO_INIT = "true"
$env:STVN_REGISTRY_MODE = "LOCAL_SANDBOX"
$env:STVN_AUTH_MODE = "NONE"
$env:STVN_HOST = "127.0.0.1"
$env:STVN_PORT = "8080"
$env:CAS_ROOT = "target/cas_sandbox"

# Option A: Run directly from the Maven reactor (quote the entire -D property in PowerShell)
.\mvnw.cmd -pl stvnadore-repository-server compile exec:java "-Dexec.mainClass=org.stvnadore.repository.RepositoryApplication"

# Option B: Run the packaged 2.1.0 server JAR directly on Java 21 without exec-maven-plugin
.\mvnw.cmd -pl stvnadore-repository-server dependency:copy-dependencies "-DincludeScope=runtime"
java -cp "stvnadore-repository-server\target\stvnadore-repository-server-2.1.0.jar;stvnadore-repository-server\target\dependency\*" org.stvnadore.repository.RepositoryApplication
```

**Linux / macOS (`bash`):**

```bash
export DB_URL="jdbc:h2:mem:stvn_sandbox;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"
export DB_USER="sa"
export DB_PASSWORD="sa"
export DB_AUTO_INIT="true"
export STVN_REGISTRY_MODE="LOCAL_SANDBOX"
export STVN_AUTH_MODE="NONE"
export STVN_HOST="127.0.0.1"
export STVN_PORT="8080"
export CAS_ROOT="target/cas_sandbox"

# Option A: Run directly from the Maven reactor
./mvnw -pl stvnadore-repository-server compile exec:java -Dexec.mainClass="org.stvnadore.repository.RepositoryApplication"

# Option B: Run the packaged 2.1.0 server JAR directly on Java 21 without exec-maven-plugin
./mvnw -pl stvnadore-repository-server dependency:copy-dependencies -DincludeScope=runtime
java -cp "stvnadore-repository-server/target/stvnadore-repository-server-2.1.0.jar:stvnadore-repository-server/target/dependency/*" org.stvnadore.repository.RepositoryApplication
```

**Required Embedded H2 & Shell Invariants:**
* **`DB_URL` Compatibility Flags:** `MODE=PostgreSQL` enables PostgreSQL 15+ DDL and temporal type compatibility for `schema.sql` and `JdbcIndexRepository`; `DB_CLOSE_DELAY=-1` keeps the in-memory H2 catalog alive across HikariCP idle-connection turnover for the lifetime of the server JVM; `DATABASE_TO_LOWER=TRUE` folds unquoted SQL identifiers to lowercase to match PostgreSQL metadata queries.
* **`DB_AUTO_INIT=true`:** Executes classpath `/schema.sql` idempotently at startup (`version_catalog`, `schema_source_audit`, `schema_symbol_catalog`). Without `DB_AUTO_INIT=true`, an in-memory H2 instance boots with zero tables.
* **Windows PowerShell Empty-String Deletion Pitfall (`DB_PASSWORD=sa`):** In Windows PowerShell, assigning `$env:DB_PASSWORD = ""` removes `DB_PASSWORD` from the process environment block (`System.getenv("DB_PASSWORD") == null`), causing `RepositoryServerConfig` to fall back to default `"password"`. Always supply an explicit non-empty credential such as `DB_USER=sa` and `DB_PASSWORD=sa`.

### Embedded H2 `IMMUTABLE` + Scoped `API_TOKEN` Quickstart & `StvnRegistryCli` Verification

`STVN_AUTH_TOKENS` stores pre-hashed 64-character hexadecimal SHA-256 digests (`<principalId>:<64_hex_sha256>:<domain1,domain2|*>`) rather than plaintext tokens. For sample token `stvn-local-commerce-token`, the UTF-8 SHA-256 digest (hashed without a trailing newline) is `5a4253f6080f7c1cae398cbe1a0aee01d043ffc4a9a17b055170b2924035a103`.

**1. Start the `IMMUTABLE` + `API_TOKEN` Server on Embedded H2 (Terminal 1):**

**Windows PowerShell (5.1 & 7+ compatible):**

```powershell
# Optional: Verify the 64-hex UTF-8 SHA-256 digest for "stvn-local-commerce-token"
$Sha = [System.Security.Cryptography.SHA256]::Create()
[System.BitConverter]::ToString($Sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes("stvn-local-commerce-token"))).Replace("-", "").ToLowerInvariant()
$Sha.Dispose()

$env:DB_URL = "jdbc:h2:mem:stvn_immutable;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"
$env:DB_USER = "sa"
$env:DB_PASSWORD = "sa"
$env:DB_AUTO_INIT = "true"
$env:STVN_REGISTRY_MODE = "IMMUTABLE"
$env:STVN_AUTH_MODE = "API_TOKEN"
$env:STVN_READ_AUTH_REQUIRED = "false"
$env:STVN_AUTH_TOKENS = "ci_publisher:5a4253f6080f7c1cae398cbe1a0aee01d043ffc4a9a17b055170b2924035a103:crm,commerce"
$env:STVN_HOST = "127.0.0.1"
$env:STVN_PORT = "8080"
$env:CAS_ROOT = "target/cas_immutable"

.\mvnw.cmd -pl stvnadore-repository-server compile exec:java "-Dexec.mainClass=org.stvnadore.repository.RepositoryApplication"
```

**Linux / macOS (`bash`):**

```bash
# Optional: Compute a 64-hex UTF-8 SHA-256 digest without a trailing newline (use printf '%s', not echo)
# Linux coreutils alternative: sha256sum
printf '%s' 'stvn-local-commerce-token' | shasum -a 256

export DB_URL="jdbc:h2:mem:stvn_immutable;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"
export DB_USER="sa"
export DB_PASSWORD="sa"
export DB_AUTO_INIT="true"
export STVN_REGISTRY_MODE="IMMUTABLE"
export STVN_AUTH_MODE="API_TOKEN"
export STVN_READ_AUTH_REQUIRED="false"
export STVN_AUTH_TOKENS="ci_publisher:5a4253f6080f7c1cae398cbe1a0aee01d043ffc4a9a17b055170b2924035a103:crm,commerce"
export STVN_HOST="127.0.0.1"
export STVN_PORT="8080"
export CAS_ROOT="target/cas_immutable"

./mvnw -pl stvnadore-repository-server compile exec:java -Dexec.mainClass="org.stvnadore.repository.RepositoryApplication"
```

**2. Verify Authenticated Health, Authorized Publish & `#domain` ACL Enforcement via `StvnRegistryCli` (Terminal 2):**

**Windows PowerShell:**

```powershell
New-Item -ItemType Directory -Force -Path "target/quickstart" | Out-Null
[System.IO.File]::WriteAllText(
    "$PWD/target/quickstart/user_profile.crm.stvn_d",
    "{`n  :meta {`n    #name `"user_profile`"`n    #domain `"crm`"`n    #kind #DEFS`n  }`n  :defs {`n    :UserId { #unsigned #size 64 } :Int`n  }`n}`n",
    [System.Text.UTF8Encoding]::new($false)
)
[System.IO.File]::WriteAllText(
    "$PWD/target/quickstart/ledger.finance.stvn_d",
    "{`n  :meta {`n    #name `"ledger`"`n    #domain `"finance`"`n    #kind #DEFS`n  }`n  :defs {`n    :LedgerId { #unsigned #size 64 } :Int`n  }`n}`n",
    [System.Text.UTF8Encoding]::new($false)
)

$env:STVN_REGISTRY_TOKEN = "stvn-local-commerce-token"

# 1. Authenticated health check -> exit code 0 (principal=ci_publisher)
java -jar stvnadore-repository-client/target/stvnadore-repository-client-2.1.0-cli.jar health --url http://127.0.0.1:8080 --format text

# 2. Authorized #domain "crm" publication -> exit code 0 (HTTP 201 Created)
java -jar stvnadore-repository-client/target/stvnadore-repository-client-2.1.0-cli.jar publish target/quickstart/user_profile.crm.stvn_d --url http://127.0.0.1:8080 --strict-index

# 3. Unauthorized #domain "finance" publication -> fails closed with exit code 4 (HTTP 403 DomainForbiddenError)
java -jar stvnadore-repository-client/target/stvnadore-repository-client-2.1.0-cli.jar publish target/quickstart/ledger.finance.stvn_d --url http://127.0.0.1:8080 --strict-index
```

**Linux / macOS (`bash`):**

```bash
mkdir -p target/quickstart
cat << 'EOF' > target/quickstart/user_profile.crm.stvn_d
{
  :meta {
    #name "user_profile"
    #domain "crm"
    #kind #DEFS
  }
  :defs {
    :UserId { #unsigned #size 64 } :Int
  }
}
EOF
cat << 'EOF' > target/quickstart/ledger.finance.stvn_d
{
  :meta {
    #name "ledger"
    #domain "finance"
    #kind #DEFS
  }
  :defs {
    :LedgerId { #unsigned #size 64 } :Int
  }
}
EOF

export STVN_REGISTRY_TOKEN="stvn-local-commerce-token"

# 1. Authenticated health check -> exit code 0 (principal=ci_publisher)
java -jar stvnadore-repository-client/target/stvnadore-repository-client-2.1.0-cli.jar health \
  --url http://127.0.0.1:8080 \
  --format text

# 2. Authorized #domain "crm" publication -> exit code 0 (HTTP 201 Created)
java -jar stvnadore-repository-client/target/stvnadore-repository-client-2.1.0-cli.jar publish \
  target/quickstart/user_profile.crm.stvn_d \
  --url http://127.0.0.1:8080 \
  --strict-index

# 3. Unauthorized #domain "finance" publication -> fails closed with exit code 4 (HTTP 403 DomainForbiddenError)
java -jar stvnadore-repository-client/target/stvnadore-repository-client-2.1.0-cli.jar publish \
  target/quickstart/ledger.finance.stvn_d \
  --url http://127.0.0.1:8080 \
  --strict-index
```

### Production Execution with PostgreSQL & Docker

```bash
# 1. Start PostgreSQL 16
docker run --name stvn-postgres -e POSTGRES_DB=stvnadore -e POSTGRES_PASSWORD=password -p 5432:5432 -d postgres:16-alpine

# 2. Initialize schema.sql once (or set DB_AUTO_INIT="true" on initial bootstrap only, then revert to "false")
export DB_URL="jdbc:postgresql://localhost:5432/stvnadore"
export DB_USER="postgres"
export DB_PASSWORD="password"
export DB_AUTO_INIT="false"
export STVN_REGISTRY_MODE="IMMUTABLE"
export STVN_AUTH_MODE="API_TOKEN"
# 64-hex SHA-256 digest computed via: printf '%s' '<secret-token>' | shasum -a 256 (Linux coreutils alternative: sha256sum)
export STVN_AUTH_TOKENS="ci_publisher:5a4253f6080f7c1cae398cbe1a0aee01d043ffc4a9a17b055170b2924035a103:crm,commerce"
./mvnw -pl stvnadore-repository-server compile exec:java -Dexec.mainClass="org.stvnadore.repository.RepositoryApplication"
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

## v2.1.0

- 2026.12.29
- Converted `stvnadore-repository` into a zero-Jackson two-module Maven reactor building unshaded JPMS module `stvnadore-repository-client` (`org.stvnadore.repository.client`, shared `repo_api_v1` Tier 1 `@NullMarked` domain records and Strategy `0x07` `0x87` binary / hermetic `.stvn` `RepoApiWireCodec`) and `stvnadore-repository-server`.
- Replaced all `application/json` endpoints and `com.fasterxml.jackson.*` dependencies with 12 Pure-STVN HTTP routes governed by `StvnRepoApi` (`repo_api_v1.stvn_repo.stvn_d`), including `/api/v1/health`, paginated `/api/v1/schemas`, `/api/v1/schemas/{name}`, `/api/v1/schemas/{name}/source`, `/api/v1/schemas/wire-sha256/{typeHash}`, `/api/v1/schemas/wire-uuid/{uuid}`, `X-STVN-Expected-CAS`, `X-STVN-Supersedes-CAS`, `X-STVN-Dry-Run: true`, and textual `406 Not Acceptable` (`#5 :ProtocolError`).
- Delegated Gate 1 and Gate 2 validation directly to `StvnCatalogSchemaValidator` (`stvnadore-core:2.1.0`), fixed physical CAS `IOException` handling to fail closed with `503 Service Unavailable` (`STORAGE_UNAVAILABLE`) instead of `202 Accepted`, and evolved `schema.sql` (`supersedes_cas_hash`, `updated_at`, `event_type`, `previous_cas_hash`, `principal_id`, `type_sha256`, `type_uuid_v8`, and extended system-symbol guard across Prelude and `:org/stvnadore/repo/v1`).
- Added `LOCAL_SANDBOX` governance (`PUT /api/v1/sandbox/schemas/{name}` with `If-Match-CAS` optimistic rebind, same-hash active shard protection, `.sandbox_superseded/` archival excluded from `RelationalProjectionSweeper`, loopback-default bind, and `POST /api/v1/sandbox/reset`) alongside hexagonal `RegistryAuthPort` constant-time SHA-256 Bearer authentication and per-`#domain` publish ACLs.
- Certified live HTTP server conformance against upstream `stvnadore-core` `shared-fixtures/repository/{valid,projection,rejected,wire}/**` vectors.
- Added unshaded Pure-STVN Java 21 `StvnSchemaRegistryClient` (7 Tier 1 sealed VOP outcome hierarchies, offline non-loopback cleartext HTTP auth guard, responsive `BooleanSupplier` cancellation, and local `StvnCatalogSchemaValidator` CAS preimage verification), zero-trust caching `RemoteStvnSchemaRegistry` (autonomous Strategy `0x06`/`0x07` wire resolution with `PoisonedRegistryPayloadException` digest enforcement), and headless CI/CD `StvnRegistryCli` (`health`, `verify`, `publish`, `fetch`, `STVN_REGISTRY_TOKEN`, attached `-cli` classifier fat JAR, and deterministic exit codes `0`/`2`/`3`/`4`/`5`).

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
