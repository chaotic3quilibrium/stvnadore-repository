package org.stvnadore.repository.infrastructure;

import org.stvnadore.repository.domain.AuthDecision;
import org.stvnadore.repository.ports.RegistryAuthPort;
import org.stvnadore.repository.protocol.AuthMode;

import java.util.Optional;

/**
 * Open-access implementation of {@link RegistryAuthPort} active when {@code STVN_AUTH_MODE=NONE}.
 *
 * @since 2.1.0
 */
public final class NoOpRegistryAuthAdapter implements RegistryAuthPort {

    /** Singleton stateless open-access adapter. */
    public static final NoOpRegistryAuthAdapter INSTANCE = new NoOpRegistryAuthAdapter();

    /**
     * Constructs a {@link NoOpRegistryAuthAdapter}.
     */
    public NoOpRegistryAuthAdapter() {
    }

    @Override
    public AuthMode authMode() {
        return AuthMode.NONE;
    }

    @Override
    public boolean readAuthRequired() {
        return false;
    }

    @Override
    public AuthDecision authenticate(Optional<String> authorizationHeader, boolean writeOperation) {
        return new AuthDecision.UnauthenticatedAnonymous();
    }
}
