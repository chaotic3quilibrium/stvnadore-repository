package org.stvnadore.repository.protocol;

/**
 * Right-biased binary sum modeling {@code HTTP 409} catalog conflicts
 * ({@code :ConflictError :Either(:AliasConflictDetail :SchemaConflictDetail)}).
 * <p>
 * {@link AliasConflict} maps to {@code #Left}, and {@link SchemaConflict} maps to {@code #Right}.
 *
 * @since 2.1.0
 */
public sealed interface ConflictError
    permits ConflictError.AliasConflict, ConflictError.SchemaConflict {

    /**
     * Left branch ({@code #Left}) indicating a 1:1 Nominal Bijectivity alias collision.
     *
     * @param detail alias conflict metadata
     * @since 2.1.0
     */
    record AliasConflict(AliasConflictDetail detail) implements ConflictError {
    }

    /**
     * Right branch ({@code #Right}) indicating a schema mutation conflict or stale sandbox {@code If-Match-CAS}.
     *
     * @param detail schema or stale-CAS conflict metadata
     * @since 2.1.0
     */
    record SchemaConflict(SchemaConflictDetail detail) implements ConflictError {
    }
}
