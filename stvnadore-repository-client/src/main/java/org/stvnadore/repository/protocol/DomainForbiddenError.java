package org.stvnadore.repository.protocol;

import java.util.List;

/**
 * Authorization failure payload emitted on {@code HTTP 403 Forbidden} when an authenticated
 * principal attempts to publish or rebind a schema in an unauthorized {@code #domain}
 * ({@code :org/stvnadore/repo/v1/DomainForbiddenError}).
 *
 * @param principalId     authenticated principal identifier
 * @param attemptedDomain target POSIX {@code #domain} declared in {@code :meta}
 * @param allowedDomains  explicit POSIX domains authorized for {@code principalId}
 * @param message         Simplified Technical English remediation message
 * @since 2.1.0
 */
public record DomainForbiddenError(
    String principalId,
    String attemptedDomain,
    List<String> allowedDomains,
    String message
) {
    /**
     * Freezes {@code allowedDomains} and validates non-empty message text.
     *
     * @param principalId     authenticated principal identifier
     * @param attemptedDomain target POSIX domain
     * @param allowedDomains  authorized POSIX domain list
     * @param message         STE explanation message
     * @throws IllegalArgumentException if {@code message} is empty
     */
    public DomainForbiddenError {
        if (message.isEmpty()) {
            throw new IllegalArgumentException("DomainForbiddenError message must not be empty");
        }
        allowedDomains = List.copyOf(allowedDomains);
    }
}
