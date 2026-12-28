package org.stvnadore.repository.client;

import java.util.Optional;

/**
 * Tier 1 optional disambiguation hints for Strategy {@code 0x06} ({@code /api/v1/schemas/wire-uuid/{uuid}})
 * and Strategy {@code 0x07} ({@code /api/v1/schemas/wire-sha256/{typeHash}}) schema lookups.
 *
 * @param domain     optional POSIX domain query parameter ({@code ?domain=})
 * @param symbolFqni optional fully qualified nominal type identifier query parameter ({@code ?fqni=})
 * @since 2.1.0
 */
public record WireLookupHints(
    Optional<String> domain,
    Optional<String> symbolFqni
) {
    /** Empty wire lookup hints performing unambiguous global digest resolution. */
    public static final WireLookupHints NONE = new WireLookupHints(Optional.empty(), Optional.empty());

    /**
     * Trims and normalizes blank hints to {@link Optional#empty()}.
     *
     * @param domain     optional POSIX domain filter
     * @param symbolFqni optional nominal type FQNI filter
     */
    public WireLookupHints {
        domain = domain.map(String::trim).filter(d -> !d.isEmpty());
        symbolFqni = symbolFqni.map(String::trim).filter(f -> !f.isEmpty());
    }

    /**
     * Creates wire lookup hints narrowed to a specific POSIX {@code domain}.
     *
     * @param domain POSIX domain identifier
     * @return domain-scoped {@link WireLookupHints}
     */
    public static WireLookupHints ofDomain(String domain) {
        return new WireLookupHints(Optional.of(domain), Optional.empty());
    }

    /**
     * Creates wire lookup hints narrowed to a specific nominal type {@code symbolFqni}.
     *
     * @param symbolFqni fully qualified nominal type identifier
     * @return FQNI-scoped {@link WireLookupHints}
     */
    public static WireLookupHints ofFqni(String symbolFqni) {
        return new WireLookupHints(Optional.empty(), Optional.of(symbolFqni));
    }

    /**
     * Creates wire lookup hints narrowed by both {@code domain} and {@code symbolFqni}.
     *
     * @param domain     POSIX domain identifier
     * @param symbolFqni fully qualified nominal type identifier
     * @return combined {@link WireLookupHints}
     */
    public static WireLookupHints of(String domain, String symbolFqni) {
        return new WireLookupHints(Optional.of(domain), Optional.of(symbolFqni));
    }
}
