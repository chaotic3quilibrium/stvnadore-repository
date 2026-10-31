package org.stvnadore.repository.ports;

import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.repository.domain.DuplicateIndexException;
import org.stvnadore.repository.domain.SchemaMetadata;

import java.util.Optional;

/**
 * Port interface for indexing schema metadata and pure-IR symbol projections in the relational catalog.
 */
public interface IndexRepositoryPort {
    /**
     * Inserts a new schema metadata record and records the author source audit.
     *
     * @param metadata   the compiled schema metadata
     * @param sourceText original author-submitted source text
     * @throws DuplicateIndexException if a schema_name or cas_hash unique constraint is violated
     */
    void save(SchemaMetadata metadata, String sourceText) throws DuplicateIndexException;

    /**
     * Inserts a new schema metadata record, records the author source audit, and atomically projects
     * all nominal types and typed constants from the lowered {@link StvnDefsCatalog} into
     * {@code schema_symbol_catalog} without 32-bit or 64-bit numeric truncation.
     *
     * @param metadata    the compiled schema metadata
     * @param sourceText  canonical or author-submitted STVN definitions source text
     * @param defsCatalog lowered pure-IR definitions catalog containing nominal types and constants
     * @throws DuplicateIndexException if a schema_name or cas_hash unique constraint is violated
     */
    default void save(SchemaMetadata metadata, String sourceText, StvnDefsCatalog defsCatalog)
            throws DuplicateIndexException {
        save(metadata, sourceText);
    }

    /**
     * Checks if a schema record exists with the given 64-character CAS hash.
     *
     * @param casHash 64-character lowercase hex hash
     * @return true if an entry exists
     */
    boolean existsByHash(String casHash);

    /**
     * Looks up schema metadata by schema name and shape signature.
     *
     * @param schemaName     the nominal schema identifier
     * @param shapeSignature the flattened shape definitions signature
     * @return Optional containing SchemaMetadata if hit, empty otherwise
     */
    Optional<SchemaMetadata> findByShape(String schemaName, String shapeSignature);

    /**
     * Looks up schema metadata by nominal schema name.
     *
     * @param schemaName the schema name
     * @return Optional containing SchemaMetadata if found, empty otherwise
     */
    Optional<SchemaMetadata> findBySchemaName(String schemaName);

    /**
     * Looks up schema metadata by 64-character cryptographic CAS hash.
     *
     * @param casHash the 64-character hex hash
     * @return Optional containing SchemaMetadata if found, empty otherwise
     */
    Optional<SchemaMetadata> findByCasHash(String casHash);
}
