package org.stvnadore.repository.client;

import org.stvnadore.repository.protocol.SandboxResetReceipt;

/**
 * Tier 1 sealed VOP outcome hierarchy for {@code POST /api/v1/sandbox/reset}.
 *
 * @since 2.1.0
 */
public sealed interface SandboxResetOutcome permits
    SandboxResetOutcome.Reset,
    SandboxResetOutcome.SandboxDisabled,
    SandboxResetOutcome.AuthenticationFailed,
    SandboxResetOutcome.InsecureTransportBlocked,
    SandboxResetOutcome.ServerStorageFailure,
    SandboxResetOutcome.TransportFailure {

    /**
     * {@code HTTP 200 OK}: Active sandbox shards were archived to {@code .sandbox_superseded/} and catalog tables were cleared.
     *
     * @param receipt decoded {@link SandboxResetReceipt}
     * @since 2.1.0
     */
    record Reset(SandboxResetReceipt receipt) implements SandboxResetOutcome {
    }

    /**
     * {@code HTTP 404 Not Found}: Target registry is operating in {@code IMMUTABLE} mode.
     *
     * @param endpoint target sandbox reset endpoint URL
     * @since 2.1.0
     */
    record SandboxDisabled(String endpoint) implements SandboxResetOutcome {
    }

    /**
     * {@code HTTP 401 Unauthorized}: Missing or invalid Bearer token.
     *
     * @param message Simplified Technical English authentication failure message
     * @since 2.1.0
     */
    record AuthenticationFailed(String message) implements SandboxResetOutcome {
    }

    /**
     * Offline security rejection: Non-empty Bearer token was configured for a non-loopback {@code http://} URL.
     *
     * @param targetUrl blocked request URL
     * @since 2.1.0
     */
    record InsecureTransportBlocked(String targetUrl) implements SandboxResetOutcome {
    }

    /**
     * {@code HTTP 503 Service Unavailable} or {@code 5xx} storage failure during sandbox archival.
     *
     * @param statusCode HTTP {@code 5xx} status code
     * @param message    Simplified Technical English storage error message
     * @since 2.1.0
     */
    record ServerStorageFailure(int statusCode, String message) implements SandboxResetOutcome {
    }

    /**
     * Network transport timeout, connection failure, cancellation, or wire protocol error.
     *
     * @param endpoint target endpoint URL
     * @param reason   Simplified Technical English failure description
     * @since 2.1.0
     */
    record TransportFailure(String endpoint, String reason) implements SandboxResetOutcome {
    }
}
