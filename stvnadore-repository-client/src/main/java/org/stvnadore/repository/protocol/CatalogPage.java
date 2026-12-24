package org.stvnadore.repository.protocol;

import java.util.List;

/**
 * Deterministically ordered page of cataloged schemas returned by {@code GET /api/v1/schemas}
 * ({@code :org/stvnadore/repo/v1/CatalogPage}).
 *
 * @param items      catalog entries in the current page window ({@code <= 1024})
 * @param totalCount total matching catalog entries across all pages ({@code >= 0})
 * @param limit      applied page size limit ({@code 1..1024})
 * @param offset     applied zero-based page offset ({@code >= 0})
 * @since 2.1.0
 */
public record CatalogPage(
    List<SchemaCatalogEntry> items,
    int totalCount,
    int limit,
    int offset
) {
    /**
     * Validates non-negative pagination counts and freezes {@code items}.
     *
     * @param items      page items
     * @param totalCount total matching schema count
     * @param limit      applied page size limit
     * @param offset     applied zero-based row offset
     * @throws IllegalArgumentException if {@code totalCount < 0}, {@code limit < 0}, or {@code offset < 0}
     */
    public CatalogPage {
        if (totalCount < 0 || limit < 0 || offset < 0) {
            throw new IllegalArgumentException(
                "Invalid pagination bounds: totalCount=" + totalCount + ", limit=" + limit + ", offset=" + offset
            );
        }
        items = List.copyOf(items);
    }
}
