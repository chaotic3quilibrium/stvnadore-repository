package org.stvnadore.repository.protocol;

import java.util.List;

/**
 * Full metadata, reverse supersession lineage, and exported symbol manifest returned by
 * {@code GET /api/v1/schemas/{name}} ({@code :org/stvnadore/repo/v1/SchemaDetail}).
 *
 * @param entry                 authoritative {@link SchemaCatalogEntry}
 * @param supersededByCasHashes ordered 64-character SHA-256 Document CAS Hashes of child epochs superseding this schema
 * @param symbols               deterministically ordered {@link SymbolSummary} projections
 * @since 2.1.0
 */
public record SchemaDetail(
    SchemaCatalogEntry entry,
    List<String> supersededByCasHashes,
    List<SymbolSummary> symbols
) {
    /**
     * Freezes reverse lineage and symbol sequences defensively.
     *
     * @param entry                 catalog entry
     * @param supersededByCasHashes child epoch Document CAS Hashes
     * @param symbols               exported symbol summaries
     */
    public SchemaDetail {
        supersededByCasHashes = List.copyOf(supersededByCasHashes);
        symbols = List.copyOf(symbols);
    }
}
