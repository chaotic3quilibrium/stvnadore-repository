package org.stvnadore.repository.protocol;

import java.time.OffsetDateTime;

/**
 * Conflict detail emitted when an existing schema name holds a different Document CAS Hash
 * or when a {@code LOCAL_SANDBOX} {@code If-Match-CAS} precondition is stale
 * ({@code :org/stvnadore/repo/v1/SchemaConflictDetail}).
 *
 * @param conflictKind        {@link ConflictKind#SCHEMA_CONFLICT} or {@link ConflictKind#STALE_SANDBOX_CAS}
 * @param existingSchemaName  registered schema filename in {@code version_catalog}
 * @param existingDomain      registered POSIX {@code #domain} in {@code version_catalog}
 * @param existingCasHash     current 64-character lowercase SHA-256 Document CAS Hash in {@code version_catalog}
 * @param existingCreatedAt   registration timestamp of the current catalog entry
 * @param submittedSchemaName schema filename submitted by the caller
 * @param submittedCasHash    64-character lowercase SHA-256 Document CAS Hash of the submitted schema
 * @since 2.1.0
 */
public record SchemaConflictDetail(
    ConflictKind conflictKind,
    String existingSchemaName,
    String existingDomain,
    String existingCasHash,
    OffsetDateTime existingCreatedAt,
    String submittedSchemaName,
    String submittedCasHash
) {
}
