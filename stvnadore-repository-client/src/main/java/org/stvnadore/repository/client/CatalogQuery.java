package org.stvnadore.repository.client;

import java.util.Optional;

/**
 * Tier 1 paginated catalog query filter for {@code GET /api/v1/schemas}.
 *
 * @param domain      optional POSIX domain filter ({@code domain} query parameter)
 * @param searchQuery optional case-insensitive substring filter ({@code q} query parameter)
 * @param limit       requested page size ({@code 1..1024} accepted by the server)
 * @param offset      requested zero-based row offset ({@code >= 0} accepted by the server)
 * @since 2.1.0
 */
public record CatalogQuery(
    Optional<String> domain,
    Optional<String> searchQuery,
    int limit,
    int offset
) {
    /** Default page size ({@code 100}) matching server pagination defaults. */
    public static final int DEFAULT_LIMIT = 100;

    /**
     * Normalizes blank filter strings to {@link Optional#empty()}.
     *
     * @param domain      optional POSIX domain filter
     * @param searchQuery optional substring filter
     * @param limit       requested page size
     * @param offset      requested zero-based row offset
     */
    public CatalogQuery {
        domain = domain.map(String::trim).filter(d -> !d.isEmpty());
        searchQuery = searchQuery.map(String::trim).filter(q -> !q.isEmpty());
    }

    /**
     * Returns an unfiltered query for the first {@code 100} catalog entries.
     *
     * @return first-page {@link CatalogQuery}
     */
    public static CatalogQuery firstPage() {
        return new CatalogQuery(Optional.empty(), Optional.empty(), DEFAULT_LIMIT, 0);
    }

    /**
     * Returns a first-page query filtered by {@code domain}.
     *
     * @param domain target POSIX domain identifier
     * @return domain-filtered {@link CatalogQuery}
     */
    public static CatalogQuery byDomain(String domain) {
        return new CatalogQuery(Optional.of(domain), Optional.empty(), DEFAULT_LIMIT, 0);
    }

    /**
     * Returns a first-page query filtered by {@code searchQuery}.
     *
     * @param searchQuery substring filter
     * @return search-filtered {@link CatalogQuery}
     */
    public static CatalogQuery search(String searchQuery) {
        return new CatalogQuery(Optional.empty(), Optional.of(searchQuery), DEFAULT_LIMIT, 0);
    }

    /**
     * Creates a custom {@link CatalogQuery}.
     *
     * @param domain      optional POSIX domain filter
     * @param searchQuery optional substring filter
     * @param limit       page limit
     * @param offset      zero-based page offset
     * @return immutable {@link CatalogQuery}
     */
    public static CatalogQuery of(
        Optional<String> domain,
        Optional<String> searchQuery,
        int limit,
        int offset
    ) {
        return new CatalogQuery(domain, searchQuery, limit, offset);
    }
}
