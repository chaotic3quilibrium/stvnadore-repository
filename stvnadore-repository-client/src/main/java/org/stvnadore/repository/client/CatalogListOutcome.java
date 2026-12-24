package org.stvnadore.repository.client;

import org.stvnadore.repository.protocol.CatalogPage;

/**
 * Tier 1 sealed VOP outcome hierarchy for {@code GET /api/v1/schemas}.
 *
 * @since 2.1.0
 */
public sealed interface CatalogListOutcome permits
    CatalogListOutcome.Listed,
    CatalogListOutcome.BadRequest,
    CatalogListOutcome.AuthenticationFailed,
    CatalogListOutcome.InsecureTransportBlocked,
    CatalogListOutcome.TransportFailure {

    /**
     * {@code HTTP 200 OK}: Returned a deterministically ordered {@link CatalogPage}.
     *
     * @param page decoded {@link CatalogPage}
     * @since 2.1.0
     */
    record Listed(CatalogPage page) implements CatalogListOutcome {
    }

    /**
     * {@code HTTP 400 Bad Request}: Invalid {@code limit} or {@code offset} pagination query bounds.
     *
     * @param message Simplified Technical English parameter validation message
     * @since 2.1.0
     */
    record BadRequest(String message) implements CatalogListOutcome {
    }

    /**
     * {@code HTTP 401 Unauthorized}: Read authentication is required and Bearer credentials were missing or invalid.
     *
     * @param message Simplified Technical English authentication failure message
     * @since 2.1.0
     */
    record AuthenticationFailed(String message) implements CatalogListOutcome {
    }

    /**
     * Offline security rejection: Non-empty Bearer token was configured for a non-loopback {@code http://} URL.
     *
     * @param targetUrl blocked request URL
     * @since 2.1.0
     */
    record InsecureTransportBlocked(String targetUrl) implements CatalogListOutcome {
    }

    /**
     * Network transport timeout, connection failure, cancellation, or wire protocol error.
     *
     * @param endpoint target endpoint URL
     * @param reason   Simplified Technical English failure description
     * @since 2.1.0
     */
    record TransportFailure(String endpoint, String reason) implements CatalogListOutcome {
    }
}
