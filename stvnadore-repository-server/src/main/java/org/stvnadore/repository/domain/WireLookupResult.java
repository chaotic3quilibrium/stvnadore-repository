package org.stvnadore.repository.domain;

import org.stvnadore.repository.protocol.AmbiguousWireTypeError;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;

/**
 * Sealed algebraic outcome of resolving a Strategy {@code 0x06} UUIDv8 or Strategy {@code 0x07}
 * SHA-256 per-{@code :Type} wire digest against the relational symbol catalog and 2/64 CAS store.
 *
 * @since 2.1.0
 */
public sealed interface WireLookupResult
    permits WireLookupResult.UniqueMatch,
            WireLookupResult.NotFound,
            WireLookupResult.Ambiguous,
            WireLookupResult.StorageUnavailable {

    /**
     * Exactly one cataloged schema matched the queried wire digest ({@code HTTP 200}).
     *
     * @param entry             uniquely matched catalog entry
     * @param matchedSymbolFqni canonical {@code :Type} FQNI matching the wire digest
     * @param definitionsSource unwrapped {@code .stvn_d} UTF-8 schema source text
     */
    record UniqueMatch(
        SchemaCatalogEntry entry,
        String matchedSymbolFqni,
        String definitionsSource
    ) implements WireLookupResult {
    }

    /**
     * Zero cataloged schemas matched the queried wire digest ({@code HTTP 404}).
     *
     * @param lookupKey queried 64-hex SHA-256 or 36-char UUIDv8 digest
     */
    record NotFound(String lookupKey) implements WireLookupResult {
    }

    /**
     * Two or more distinct cataloged schemas export the queried helper {@code :Type} wire digest ({@code HTTP 409}).
     *
     * @param error disambiguation error carrying candidate catalog entries
     */
    record Ambiguous(AmbiguousWireTypeError error) implements WireLookupResult {
    }

    /**
     * Catalog index or physical CAS storage failed while reading the matched schema ({@code HTTP 503}).
     *
     * @param message Simplified Technical English failure description
     */
    record StorageUnavailable(String message) implements WireLookupResult {
    }
}
