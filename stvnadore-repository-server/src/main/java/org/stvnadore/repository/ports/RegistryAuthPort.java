package org.stvnadore.repository.ports;

import org.stvnadore.repository.domain.AuthDecision;
import org.stvnadore.repository.protocol.AuthMode;

import java.util.Optional;

/**
 * Hexagonal authentication and authorization port evaluating RFC 6750 {@code Authorization: Bearer <token>}
 * credentials and domain publication ACLs.
 *
 * @since 2.1.0
 */
public interface RegistryAuthPort {

    /**
     * Returns the configured {@link AuthMode} ({@link AuthMode#NONE} or {@link AuthMode#API_TOKEN}).
     *
     * @return active {@link AuthMode}
     */
    AuthMode authMode();

    /**
     * Returns {@code true} when read/discovery routes also require a valid Bearer token.
     *
     * @return {@code true} if read authentication is mandatory
     */
    boolean readAuthRequired();

    /**
     * Evaluates an optional inbound {@code Authorization} header for a read or write operation.
     *
     * @param authorizationHeader optional raw {@code Authorization} HTTP header value
     * @param writeOperation      {@code true} for write/mutation routes ({@code POST}, {@code PUT}); {@code false} for {@code GET}
     * @return total {@link AuthDecision} containing zero raw token text
     */
    AuthDecision authenticate(Optional<String> authorizationHeader, boolean writeOperation);
}
