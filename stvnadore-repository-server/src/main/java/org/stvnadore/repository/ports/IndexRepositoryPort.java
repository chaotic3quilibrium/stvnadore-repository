package org.stvnadore.repository.ports;

import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.repository.domain.DuplicateIndexException;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.domain.WireSchemaMatch;
import org.stvnadore.repository.protocol.CatalogPage;
import org.stvnadore.repository.protocol.SchemaDetail;

import java.util.List;
import java.util.Optional;

/**
 * Hexagonal port for indexing schema metadata, audit lineage, Pure-IR symbol projections,
 * Strategy {@code 0x06}/{@code 0x07} wire digests, and {@code LOCAL_SANDBOX} mutations in the relational catalog.
 *
 * @since 2.0.0
 */
public interface IndexRepositoryPort {

    /** Audit event type recorded on initial publication ({@code 'PUBLISHED'}). */
    String EVENT_PUBLISHED = "PUBLISHED";

    /** Audit event type recorded when {@code RelationalProjectionSweeper} restores an unindexed shard ({@code 'SWEEPER_RESTORED'}). */
    String EVENT_SWEEPER_RESTORED = "SWEEPER_RESTORED";

    /** Audit event type recorded on {@code PUT /api/v1/sandbox/schemas/{name}} ({@code 'SANDBOX_REBIND'}). */
    String EVENT_SANDBOX_REBIND = "SANDBOX_REBIND";

    /**
     * Inserts a new schema metadata record and records the author source audit.
     *
     * @param metadata   compiled schema metadata
     * @param sourceText original author-submitted or publishable STVN source text
     * @throws DuplicateIndexException if a {@code schema_name} or {@code cas_hash} unique constraint is violated
     */
    void save(SchemaMetadata metadata, String sourceText) throws DuplicateIndexException;

    /**
     * Inserts a new schema metadata record, records a {@code PUBLISHED} source audit, and atomically projects
     * all non-system nominal types and constants from {@code defsCatalog} into {@code schema_symbol_catalog}.
     *
     * @param metadata    compiled schema metadata
     * @param sourceText  publishable STVN definitions source text
     * @param defsCatalog lowered Pure-IR definitions catalog
     * @throws DuplicateIndexException if a {@code schema_name} or {@code cas_hash} unique constraint is violated
     */
    default void save(SchemaMetadata metadata, String sourceText, StvnDefsCatalog defsCatalog)
            throws DuplicateIndexException {
        save(metadata, sourceText);
    }

    /**
     * Inserts a new schema metadata record with explicit audit event attribution and projects {@code defsCatalog}.
     *
     * @param metadata        compiled schema metadata
     * @param sourceText      publishable STVN definitions source text
     * @param defsCatalog     lowered Pure-IR definitions catalog
     * @param eventType       audit event identifier ({@code PUBLISHED} or {@code SWEEPER_RESTORED})
     * @param previousCasHash optional prior Document CAS Hash
     * @param principalId     authenticated or anonymous principal identifier
     * @throws DuplicateIndexException if a {@code schema_name} or {@code cas_hash} unique constraint is violated
     */
    default void save(
            SchemaMetadata metadata,
            String sourceText,
            StvnDefsCatalog defsCatalog,
            String eventType,
            Optional<String> previousCasHash,
            String principalId
    ) throws DuplicateIndexException {
        save(metadata, sourceText, defsCatalog);
    }

    /**
     * Returns {@code true} if a catalog entry exists with the given 64-character Document CAS Hash.
     *
     * @param casHash 64-character lowercase SHA-256 hex digest
     * @return {@code true} if present in {@code version_catalog}
     */
    boolean existsByHash(String casHash);

    /**
     * Looks up schema metadata by schema name and canonical flattened shape signature.
     *
     * @param schemaName     nominal schema filename
     * @param shapeSignature canonical flattened shape signature
     * @return {@link Optional} containing {@link SchemaMetadata} if matched
     */
    Optional<SchemaMetadata> findByShape(String schemaName, String shapeSignature);

    /**
     * Looks up schema metadata by authoritative schema filename.
     *
     * @param schemaName authoritative schema filename
     * @return {@link Optional} containing {@link SchemaMetadata} if found
     */
    Optional<SchemaMetadata> findBySchemaName(String schemaName);

    /**
     * Looks up schema metadata by 64-character Document CAS Hash.
     *
     * @param casHash 64-character lowercase SHA-256 hex digest
     * @return {@link Optional} containing {@link SchemaMetadata} if found
     */
    Optional<SchemaMetadata> findByCasHash(String casHash);

    /**
     * Lists catalog entries with optional exact domain and substring filters in deterministic order.
     *
     * @param domain optional POSIX {@code #domain} filter
     * @param query  optional case-insensitive {@code schema_name} substring filter
     * @param limit  page size limit ({@code 1..1024})
     * @param offset zero-based row offset ({@code >= 0})
     * @return paginated {@link CatalogPage}
     */
    default CatalogPage listSchemas(Optional<String> domain, Optional<String> query, int limit, int offset) {
        return new CatalogPage(List.of(), 0, limit, offset);
    }

    /**
     * Assembles full {@link SchemaDetail} (entry, reverse {@code supersededByCasHashes}, and {@code SymbolSummary} list).
     *
     * @param schemaName authoritative schema filename
     * @return {@link Optional} containing {@link SchemaDetail} if registered
     */
    default Optional<SchemaDetail> findSchemaDetail(String schemaName) {
        return Optional.empty();
    }

    /**
     * Resolves distinct cataloged schemas exporting a {@code :Type} with the given 64-hex Strategy {@code 0x07} wire SHA-256.
     *
     * @param typeSha256 64-character lowercase hexadecimal wire digest
     * @param domain     optional POSIX {@code #domain} filter
     * @param fqni       optional canonical {@code :Type} FQNI filter
     * @return deterministically ordered matching schemas
     */
    default List<WireSchemaMatch> findByWireSha256(String typeSha256, Optional<String> domain, Optional<String> fqni) {
        return List.of();
    }

    /**
     * Resolves distinct cataloged schemas exporting a {@code :Type} with the given 36-char Strategy {@code 0x06} wire UUIDv8.
     *
     * @param typeUuidV8 36-character lowercase RFC 9562 UUIDv8 digest
     * @param domain     optional POSIX {@code #domain} filter
     * @param fqni       optional canonical {@code :Type} FQNI filter
     * @return deterministically ordered matching schemas
     */
    default List<WireSchemaMatch> findByWireUuid(String typeUuidV8, Optional<String> domain, Optional<String> fqni) {
        return List.of();
    }

    /**
     * Returns {@code true} when at least one child schema in {@code version_catalog} references {@code casHash}
     * via {@code supersedes_cas_hash}.
     *
     * @param casHash 64-character lowercase Document CAS Hash
     * @return {@code true} if {@code casHash} is already superseded by a child epoch
     */
    default boolean hasSupersedingChildren(String casHash) {
        return false;
    }

    /**
     * Atomically updates {@code version_catalog} under {@code WHERE schema_name = ? AND cas_hash = ?},
     * refreshes {@code schema_symbol_catalog}, and appends a {@code SANDBOX_REBIND} row to {@code schema_source_audit}.
     *
     * @param updatedMetadata    updated schema metadata
     * @param expectedOldCasHash required current {@code cas_hash} matched by {@code If-Match-CAS}
     * @param sourceText         updated publishable {@code .stvn_d} source text
     * @param defsCatalog        lowered Pure-IR definitions catalog
     * @param principalId        authenticated or anonymous principal identifier
     * @return {@code true} if the compare-and-swap {@code UPDATE} matched 1 row; {@code false} if stale or missing
     * @throws DuplicateIndexException if the new {@code cas_hash} collides with another schema
     */
    default boolean rebindSandboxSchema(
            SchemaMetadata updatedMetadata,
            String expectedOldCasHash,
            String sourceText,
            StvnDefsCatalog defsCatalog,
            String principalId
    ) throws DuplicateIndexException {
        return false;
    }

    /**
     * Clears {@code schema_symbol_catalog}, {@code schema_source_audit}, and {@code version_catalog}
     * cleanly in foreign-key dependency order during {@code POST /api/v1/sandbox/reset}.
     *
     * @return count of schema rows removed from {@code version_catalog}
     */
    default int resetSandboxCatalog() {
        return 0;
    }

    /**
     * Executes a lightweight relational health probe ({@code SELECT 1}).
     *
     * @return {@code true} when the database connection succeeds
     */
    default boolean isHealthy() {
        return true;
    }
}
