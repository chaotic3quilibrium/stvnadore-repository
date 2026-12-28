package org.stvnadore.repository.protocol;

import java.time.OffsetDateTime;
import java.util.Optional;

/**
 * Authoritative catalog receipt and summary row for a registered hermetic schema
 * ({@code :org/stvnadore/repo/v1/SchemaCatalogEntry}).
 *
 * @param schemaName        canonical catalog filename ({@code <name>.<domain>.stvn_d})
 * @param domain            non-reserved POSIX {@code #domain} namespace
 * @param casHash           64-character lowercase hexadecimal SHA-256 Document CAS Hash
 * @param supersedesCasHash optional 64-character lowercase SHA-256 Document CAS Hash superseded by this epoch
 * @param createdAt         offset-qualified registration timestamp ({@code { #offset } :DateTime})
 * @param warningsCount     non-negative count of non-blocking compiler warnings ({@code W002}, {@code W003})
 * @since 2.1.0
 */
public record SchemaCatalogEntry(
    String schemaName,
    String domain,
    String casHash,
    Optional<String> supersedesCasHash,
    OffsetDateTime createdAt,
    int warningsCount
) {
    /**
     * Validates non-negative warning count.
     *
     * @param schemaName        canonical catalog filename
     * @param domain            POSIX domain identifier
     * @param casHash           64-hex Document CAS Hash
     * @param supersedesCasHash optional prior epoch Document CAS Hash
     * @param createdAt         registration timestamp
     * @param warningsCount     non-negative warning count
     * @throws IllegalArgumentException if {@code warningsCount < 0}
     */
    public SchemaCatalogEntry {
        if (warningsCount < 0) {
            throw new IllegalArgumentException("warningsCount must be >= 0, got: " + warningsCount);
        }
    }
}
