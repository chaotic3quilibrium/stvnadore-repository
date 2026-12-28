package org.stvnadore.repository.domain;

/**
 * Sealed outcome of evaluating an inbound {@code Authorization} HTTP header via
 * {@link org.stvnadore.repository.ports.RegistryAuthPort}.
 *
 * @since 2.1.0
 */
public sealed interface AuthDecision
    permits AuthDecision.Authenticated,
            AuthDecision.UnauthenticatedAnonymous,
            AuthDecision.Unauthorized {

    /**
     * Caller supplied a valid Bearer token resolving to an {@link AuthPrincipal}.
     *
     * @param principal verified caller principal
     * @since 2.1.0
     */
    record Authenticated(AuthPrincipal principal) implements AuthDecision {
    }

    /**
     * No token was required ({@code AuthMode.NONE} or unauthenticated public read route),
     * resolving to anonymous access without an authenticated principal badge.
     *
     * @since 2.1.0
     */
    record UnauthenticatedAnonymous() implements AuthDecision {
    }

    /**
     * Authentication failed due to a missing, malformed, or unrecognized Bearer token ({@code HTTP 401}).
     *
     * @param message Simplified Technical English failure message containing zero raw token text
     * @since 2.1.0
     */
    record Unauthorized(String message) implements AuthDecision {
    }
}
