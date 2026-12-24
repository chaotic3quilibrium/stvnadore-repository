package org.stvnadore.repository.client;

import java.util.Optional;

/**
 * Companion wire-lookup outcome pairing a verified {@link SchemaFetchOutcome} with the optional
 * {@code X-STVN-Symbol-FQNI} response header emitted by {@code /api/v1/schemas/wire-sha256/{typeHash}}
 * and {@code /api/v1/schemas/wire-uuid/{uuid}}.
 *
 * @param outcome           verified {@link SchemaFetchOutcome}
 * @param matchedSymbolFqni optional nominal {@code :Type} FQNI reported by {@code X-STVN-Symbol-FQNI}
 * @since 2.1.0
 */
public record WireSchemaFetchResult(
    SchemaFetchOutcome outcome,
    Optional<String> matchedSymbolFqni
) {
    /**
     * Normalizes blank {@code matchedSymbolFqni} values to {@link Optional#empty()}.
     *
     * @param outcome           verified {@link SchemaFetchOutcome}
     * @param matchedSymbolFqni optional matched symbol FQNI
     */
    public WireSchemaFetchResult {
        matchedSymbolFqni = matchedSymbolFqni.map(String::trim).filter(f -> !f.isEmpty());
    }
}
