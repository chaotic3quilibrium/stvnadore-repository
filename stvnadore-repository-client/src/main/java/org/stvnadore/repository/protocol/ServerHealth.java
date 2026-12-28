package org.stvnadore.repository.protocol;

import java.util.List;
import java.util.Optional;

/**
 * Server capability, health, and caller authorization snapshot returned by {@code GET /api/v1/health}
 * ({@code :org/stvnadore/repo/v1/ServerHealth}).
 *
 * @param serverVersion          Semantic Version of the running repository server
 * @param stvnSpecVersion        governed STVN specification Semantic Version
 * @param registryMode           active {@link RegistryMode} ({@code #IMMUTABLE} or {@code #LOCAL_SANDBOX})
 * @param authMode               active {@link AuthMode} ({@code #NONE} or {@code #API_TOKEN})
 * @param readAuthRequired       {@code true} when read routes require a valid Bearer token
 * @param databaseHealthy        {@code true} when the relational catalog responds to health probes
 * @param casWritable            {@code true} when the physical 2/64 CAS root directory is writable
 * @param authenticatedPrincipal authenticated principal identifier when a valid Bearer token was supplied
 * @param allowedDomains         explicit POSIX domain identifiers authorized for publication (empty when unrestricted or anonymous)
 * @since 2.1.0
 */
public record ServerHealth(
    String serverVersion,
    String stvnSpecVersion,
    RegistryMode registryMode,
    AuthMode authMode,
    boolean readAuthRequired,
    boolean databaseHealthy,
    boolean casWritable,
    Optional<String> authenticatedPrincipal,
    List<String> allowedDomains
) {
    /**
     * Freezes the {@code allowedDomains} sequence defensively.
     *
     * @param serverVersion          server Semantic Version
     * @param stvnSpecVersion        STVN specification Semantic Version
     * @param registryMode           active immutability mode
     * @param authMode               active authentication mode
     * @param readAuthRequired       whether read routes require authentication
     * @param databaseHealthy        database liveness state
     * @param casWritable            CAS directory writability state
     * @param authenticatedPrincipal optional authenticated principal identifier
     * @param allowedDomains         explicit allowed POSIX domain identifiers
     */
    public ServerHealth {
        allowedDomains = List.copyOf(allowedDomains);
    }
}
