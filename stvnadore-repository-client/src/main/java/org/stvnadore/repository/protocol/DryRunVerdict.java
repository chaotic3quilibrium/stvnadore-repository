package org.stvnadore.repository.protocol;

import java.util.List;

/**
 * Side-effect-free validation and conflict pre-check receipt returned when {@code X-STVN-Dry-Run: true}
 * is supplied ({@code :org/stvnadore/repo/v1/DryRunVerdict}).
 *
 * @param wouldCreate         {@code true} when publication would create a new {@code 201} catalog entry;
 *                            {@code false} when publication matches an existing {@code 200} idempotent entry
 * @param projectedEntry      projected or existing {@link SchemaCatalogEntry}
 * @param nonBlockingWarnings non-blocking compiler warnings ({@code W002}, {@code W003})
 * @since 2.1.0
 */
public record DryRunVerdict(
    boolean wouldCreate,
    SchemaCatalogEntry projectedEntry,
    List<CompileDiagnostic> nonBlockingWarnings
) {
    /**
     * Freezes the non-blocking warning list defensively.
     *
     * @param wouldCreate         whether publication would create a new entry
     * @param projectedEntry      projected or existing catalog entry
     * @param nonBlockingWarnings non-blocking compiler warnings
     */
    public DryRunVerdict {
        nonBlockingWarnings = List.copyOf(nonBlockingWarnings);
    }
}
