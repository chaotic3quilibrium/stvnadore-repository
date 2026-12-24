package org.stvnadore.repository.protocol;

/**
 * Conflict detail emitted when a submitted Document CAS Hash is already claimed by a different
 * authoritative schema name under the 1:1 Nominal Bijectivity Law ({@code :org/stvnadore/repo/v1/AliasConflictDetail}).
 *
 * @param submittedSchemaName candidate schema filename submitted by the caller
 * @param existingSchemaName  existing authoritative schema filename claiming {@code casHash}
 * @param casHash             64-character lowercase SHA-256 Document CAS Hash
 * @since 2.1.0
 */
public record AliasConflictDetail(
    String submittedSchemaName,
    String existingSchemaName,
    String casHash
) {
}
