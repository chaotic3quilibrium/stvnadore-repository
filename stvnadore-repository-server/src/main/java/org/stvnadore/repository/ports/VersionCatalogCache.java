package org.stvnadore.repository.ports;

import org.stvnadore.repository.domain.SchemaMetadata;

import java.util.Optional;

/**
 * Port interface for caching schema version metadata to reduce relational lookup overhead.
 *
 * @since 2.0.0
 */
public interface VersionCatalogCache {

    /**
     * Retrieves cached metadata by schema name and canonical flattened shape signature.
     *
     * @param schemaName     authoritative schema filename
     * @param shapeSignature canonical flattened shape signature
     * @return {@link Optional} containing cached {@link SchemaMetadata} on hit, or empty on miss
     */
    Optional<SchemaMetadata> get(String schemaName, String shapeSignature);

    /**
     * Caches the given schema metadata record.
     *
     * @param metadata schema metadata record to cache
     */
    void put(SchemaMetadata metadata);

    /**
     * Evicts all cached entries for {@code schemaName} (invoked on {@code LOCAL_SANDBOX} rebind).
     *
     * @param schemaName schema filename to evict
     */
    default void invalidate(String schemaName) {
    }

    /**
     * Clears all cached entries (invoked on {@code POST /api/v1/sandbox/reset}).
     */
    default void clear() {
    }
}
