package org.stvnadore.repository.client;

import org.stvnadore.repository.protocol.SchemaCatalogEntry;
import org.stvnadore.repository.protocol.SchemaDetail;

/**
 * Tier 1 sealed VOP outcome hierarchy for {@code GET /api/v1/schemas/{name}}
 * and {@code GET /api/v1/schemas/{name}/shapes/{signature}}.
 *
 * @since 2.1.0
 */
public sealed interface SchemaDetailOutcome permits
    SchemaDetailOutcome.Found,
    SchemaDetailOutcome.CatalogEntryFound,
    SchemaDetailOutcome.NotFound,
    SchemaDetailOutcome.AuthenticationFailed,
    SchemaDetailOutcome.InsecureTransportBlocked,
    SchemaDetailOutcome.TransportFailure {

    /**
     * {@code HTTP 200 OK} ({@code GET /api/v1/schemas/{name}}): Full schema metadata, reverse lineage,
     * and projected symbol manifest were found.
     *
     * @param detail decoded {@link SchemaDetail}
     * @since 2.1.0
     */
    record Found(SchemaDetail detail) implements SchemaDetailOutcome {
    }

    /**
     * {@code HTTP 200 OK} ({@code GET /api/v1/schemas/{name}/shapes/{signature}}): Matching catalog entry was found.
     *
     * @param entry decoded {@link SchemaCatalogEntry}
     * @since 2.1.0
     */
    record CatalogEntryFound(SchemaCatalogEntry entry) implements SchemaDetailOutcome {
    }

    /**
     * {@code HTTP 404 Not Found}: Target schema name (or shape signature) was not registered in {@code version_catalog}.
     *
     * @param schemaName queried schema name
     * @since 2.1.0
     */
    record NotFound(String schemaName) implements SchemaDetailOutcome {
    }

    /**
     * {@code HTTP 401 Unauthorized}: Read authentication is required and Bearer credentials were missing or invalid.
     *
     * @param message Simplified Technical English authentication failure message
     * @since 2.1.0
     */
    record AuthenticationFailed(String message) implements SchemaDetailOutcome {
    }

    /**
     * Offline security rejection: Non-empty Bearer token was configured for a non-loopback {@code http://} URL.
     *
     * @param targetUrl blocked request URL
     * @since 2.1.0
     */
    record InsecureTransportBlocked(String targetUrl) implements SchemaDetailOutcome {
    }

    /**
     * Network transport timeout, connection failure, cancellation, or wire protocol error.
     *
     * @param endpoint target endpoint URL
     * @param reason   Simplified Technical English failure description
     * @since 2.1.0
     */
    record TransportFailure(String endpoint, String reason) implements SchemaDetailOutcome {
    }
}
