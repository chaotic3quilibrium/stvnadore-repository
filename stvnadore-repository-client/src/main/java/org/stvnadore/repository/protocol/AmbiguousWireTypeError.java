package org.stvnadore.repository.protocol;

import java.util.List;

/**
 * Disambiguation failure emitted on {@code HTTP 409 Conflict} when two or more distinct cataloged
 * schemas export an identical Strategy {@code 0x06} or Strategy {@code 0x07} wire type digest
 * ({@code :org/stvnadore/repo/v1/AmbiguousWireTypeError}).
 *
 * @param lookupKey        queried 64-character SHA-256 wire digest or 36-character RFC 9562 UUIDv8
 * @param candidateSchemas two or more matching {@link SchemaCatalogEntry} records ({@code 2..1024})
 * @since 2.1.0
 */
public record AmbiguousWireTypeError(
    String lookupKey,
    List<SchemaCatalogEntry> candidateSchemas
) {
    /**
     * Enforces {@code >= 2} matching candidate schemas to satisfy {@code :AmbiguousCandidateList}.
     *
     * @param lookupKey        queried wire hash or UUIDv8
     * @param candidateSchemas matching catalog entries
     * @throws IllegalArgumentException if {@code lookupKey} is empty or fewer than 2 candidates are supplied
     */
    public AmbiguousWireTypeError {
        if (lookupKey.isEmpty()) {
            throw new IllegalArgumentException("lookupKey must not be empty");
        }
        if (candidateSchemas.size() < 2) {
            throw new IllegalArgumentException(
                "AmbiguousWireTypeError requires at least 2 candidate schemas, got: " + candidateSchemas.size()
            );
        }
        candidateSchemas = List.copyOf(candidateSchemas);
    }
}
