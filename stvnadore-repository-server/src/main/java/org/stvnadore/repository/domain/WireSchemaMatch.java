package org.stvnadore.repository.domain;

import org.stvnadore.repository.protocol.SchemaCatalogEntry;

/**
 * Projection row pairing a matching {@link SchemaCatalogEntry} with the specific {@code :Type}
 * FQNI that matched a Strategy {@code 0x06} UUIDv8 or Strategy {@code 0x07} SHA-256 wire digest query.
 *
 * @param entry             owning catalog entry
 * @param matchedSymbolFqni canonical {@code :Type} FQNI matching the queried wire digest
 * @since 2.1.0
 */
public record WireSchemaMatch(
    SchemaCatalogEntry entry,
    String matchedSymbolFqni
) {
}
