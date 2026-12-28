package org.stvnadore.repository.domain;

import java.util.List;

/**
 * Immutable authenticated or anonymous caller identity carrying domain publication permissions.
 *
 * @param principalId         caller POSIX identifier (for example {@code "anonymous"} or {@code "ci_publisher"})
 * @param unrestrictedDomains {@code true} when the principal is authorized across all non-reserved domains
 * @param allowedDomains      explicit list of authorized POSIX {@code #domain} identifiers (empty on wire when unrestricted)
 * @since 2.1.0
 */
public record AuthPrincipal(
    String principalId,
    boolean unrestrictedDomains,
    List<String> allowedDomains
) {
    /** Canonical anonymous principal used when {@code AuthMode} is {@code NONE} or on public read endpoints. */
    public static final AuthPrincipal ANONYMOUS = new AuthPrincipal("anonymous", true, List.of());

    /**
     * Validates non-empty principal identifier and freezes {@code allowedDomains}.
     *
     * @param principalId         caller POSIX identifier
     * @param unrestrictedDomains whether all non-reserved domains are authorized
     * @param allowedDomains      explicit allowed POSIX domains
     * @throws IllegalArgumentException if {@code principalId} is blank
     */
    public AuthPrincipal {
        if (principalId.isBlank()) {
            throw new IllegalArgumentException("principalId must not be blank");
        }
        allowedDomains = List.copyOf(allowedDomains);
    }

    /**
     * Returns {@code true} when this principal is permitted to publish or rebind schemas in {@code targetDomain}.
     *
     * @param targetDomain verified non-reserved POSIX domain from {@code :meta #domain}
     * @return {@code true} if authorized for {@code targetDomain}
     */
    public boolean canPublishToDomain(String targetDomain) {
        return unrestrictedDomains || allowedDomains.contains(targetDomain);
    }

    /**
     * Returns the wire-safe {@code :AllowedDomainList} sequence (empty list when {@link #unrestrictedDomains()} is {@code true}).
     *
     * @return wire-safe list of explicit POSIX domain identifiers
     */
    public List<String> wireAllowedDomains() {
        return unrestrictedDomains ? List.of() : allowedDomains;
    }
}
