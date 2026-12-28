package org.stvnadore.repository.client;

import org.stvnadore.repository.protocol.ServerHealth;

/**
 * Tier 1 sealed VOP outcome hierarchy for {@code GET /api/v1/health}.
 *
 * @since 2.1.0
 */
public sealed interface HealthOutcome permits
    HealthOutcome.Healthy,
    HealthOutcome.Unhealthy,
    HealthOutcome.AuthRequired,
    HealthOutcome.InsecureTransportBlocked,
    HealthOutcome.Unreachable,
    HealthOutcome.ProtocolMismatch {

    /**
     * {@code HTTP 200 OK}: Server responded with a healthy {@link ServerHealth} snapshot
     * ({@code databaseHealthy && casWritable}).
     *
     * @param server decoded {@link ServerHealth} snapshot
     * @since 2.1.0
     */
    record Healthy(ServerHealth server) implements HealthOutcome {
    }

    /**
     * {@code HTTP 503 Service Unavailable} (or degraded {@code 200}): Server returned a structured
     * {@link ServerHealth} snapshot reporting {@code !databaseHealthy || !casWritable}.
     *
     * @param server decoded degraded {@link ServerHealth} snapshot
     * @since 2.1.0
     */
    record Unhealthy(ServerHealth server) implements HealthOutcome {
    }

    /**
     * {@code HTTP 401 Unauthorized}: Supplied Bearer token was rejected by the server.
     *
     * @param message Simplified Technical English authentication failure message
     * @since 2.1.0
     */
    record AuthRequired(String message) implements HealthOutcome {
    }

    /**
     * Offline security rejection: Non-empty Bearer token was configured for a non-loopback {@code http://} URL
     * without {@code allowInsecureHttpAuth = true}.
     *
     * @param targetUrl blocked request URL
     * @since 2.1.0
     */
    record InsecureTransportBlocked(String targetUrl) implements HealthOutcome {
    }

    /**
     * Network transport failure, timeout, or caller cancellation before receiving an HTTP response.
     *
     * @param endpoint target endpoint URL
     * @param reason   Simplified Technical English failure description
     * @since 2.1.0
     */
    record Unreachable(String endpoint, String reason) implements HealthOutcome {
    }

    /**
     * Server returned an unexpected HTTP status code, non-STVN media type, or malformed STVN payload.
     *
     * @param statusCode received HTTP status code
     * @param details    Simplified Technical English protocol mismatch explanation
     * @since 2.1.0
     */
    record ProtocolMismatch(int statusCode, String details) implements HealthOutcome {
    }
}
