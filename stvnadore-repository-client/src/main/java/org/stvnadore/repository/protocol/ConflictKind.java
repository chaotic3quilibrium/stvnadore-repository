package org.stvnadore.repository.protocol;

/**
 * Discriminator classifying catalog conflict causes ({@code :org/stvnadore/repo/v1/ConflictKind}).
 *
 * @since 2.1.0
 */
public enum ConflictKind {
    /**
     * Submitted schema name already exists in {@code version_catalog} with a different Document CAS Hash.
     */
    SCHEMA_CONFLICT,

    /**
     * Submitted Document CAS Hash is already registered under a different authoritative schema name (1:1 Law).
     */
    ALIAS_CONFLICT,

    /**
     * {@code If-Match-CAS} precondition on a {@code LOCAL_SANDBOX} rebind did not match the current catalog CAS hash.
     */
    STALE_SANDBOX_CAS
}
