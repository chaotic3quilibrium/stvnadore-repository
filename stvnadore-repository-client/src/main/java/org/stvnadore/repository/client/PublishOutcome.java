package org.stvnadore.repository.client;

import org.stvnadore.repository.protocol.AliasConflictDetail;
import org.stvnadore.repository.protocol.CompileDiagnostic;
import org.stvnadore.repository.protocol.DomainForbiddenError;
import org.stvnadore.repository.protocol.DryRunVerdict;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;
import org.stvnadore.repository.protocol.SchemaConflictDetail;

import java.util.List;

/**
 * Tier 1 sealed VOP outcome hierarchy for schema publication and dry-run verification
 * ({@code POST /api/v1/schemas/{name}} and {@code POST /api/v1/artifacts/binary/{name}}).
 *
 * @since 2.1.0
 */
public sealed interface PublishOutcome permits
    PublishOutcome.Created,
    PublishOutcome.IdempotentMatch,
    PublishOutcome.DryRunReady,
    PublishOutcome.IndexingDeferred,
    PublishOutcome.SchemaConflict,
    PublishOutcome.AliasConflict,
    PublishOutcome.ValidationRejected,
    PublishOutcome.AuthenticationFailed,
    PublishOutcome.DomainForbidden,
    PublishOutcome.InsecureTransportBlocked,
    PublishOutcome.ServerStorageFailure,
    PublishOutcome.TransportFailure {

    /**
     * {@code HTTP 201 Created}: Schema was durably stored in 2/64 CAS and projected into the relational catalog.
     *
     * @param entry    registered {@link SchemaCatalogEntry}
     * @param warnings non-blocking compiler warnings ({@code W002}, {@code W003}) captured during pre-flight
     * @since 2.1.0
     */
    record Created(SchemaCatalogEntry entry, List<CompileDiagnostic> warnings) implements PublishOutcome {
        /**
         * Freezes the non-blocking warning sequence defensively.
         *
         * @param entry    registered catalog entry
         * @param warnings non-blocking compiler warnings
         */
        public Created {
            warnings = List.copyOf(warnings);
        }
    }

    /**
     * {@code HTTP 200 OK}: Identical schema name and Document CAS Hash were already registered.
     *
     * @param entry existing {@link SchemaCatalogEntry}
     * @since 2.1.0
     */
    record IdempotentMatch(SchemaCatalogEntry entry) implements PublishOutcome {
    }

    /**
     * {@code HTTP 200 OK} ({@code X-STVN-Dry-Run: true}): Side-effect-free validation and conflict pre-check passed.
     *
     * @param verdict decoded {@link DryRunVerdict}
     * @since 2.1.0
     */
    record DryRunReady(DryRunVerdict verdict) implements PublishOutcome {
    }

    /**
     * {@code HTTP 202 Accepted}: Physical 2/64 CAS shard is durable on disk, while relational indexing
     * was deferred to {@code RelationalProjectionSweeper}.
     *
     * @param entry durable {@link SchemaCatalogEntry}
     * @since 2.1.0
     */
    record IndexingDeferred(SchemaCatalogEntry entry) implements PublishOutcome {
    }

    /**
     * {@code HTTP 409 Conflict} ({@code #2 #Right}): Target schema name is already registered with a different Document CAS Hash.
     *
     * @param conflict decoded {@link SchemaConflictDetail}
     * @since 2.1.0
     */
    record SchemaConflict(SchemaConflictDetail conflict) implements PublishOutcome {
    }

    /**
     * {@code HTTP 409 Conflict} ({@code #2 #Left}): Submitted Document CAS Hash is already claimed by a different schema name.
     *
     * @param conflict decoded {@link AliasConflictDetail}
     * @since 2.1.0
     */
    record AliasConflict(AliasConflictDetail conflict) implements PublishOutcome {
    }

    /**
     * Offline Gate 1/2 pre-flight failure or {@code HTTP 422 Unprocessable Content} ({@code #1}):
     * Schema failed compilation, identity, preimage, or supersession lineage validation.
     *
     * @param diagnostics non-empty coordinate-pinned or header-level {@link CompileDiagnostic} list
     * @since 2.1.0
     */
    record ValidationRejected(List<CompileDiagnostic> diagnostics) implements PublishOutcome {
        /**
         * Validates non-empty diagnostics and freezes the list defensively.
         *
         * @param diagnostics validation rejection diagnostics
         * @throws IllegalArgumentException if {@code diagnostics} is empty
         */
        public ValidationRejected {
            if (diagnostics.isEmpty()) {
                throw new IllegalArgumentException("ValidationRejected requires at least 1 CompileDiagnostic.");
            }
            diagnostics = List.copyOf(diagnostics);
        }
    }

    /**
     * {@code HTTP 401 Unauthorized} ({@code #5}): Missing or invalid Bearer token.
     *
     * @param message Simplified Technical English authentication failure message
     * @since 2.1.0
     */
    record AuthenticationFailed(String message) implements PublishOutcome {
    }

    /**
     * {@code HTTP 403 Forbidden} ({@code #3}): Authenticated principal is not authorized for the schema domain.
     *
     * @param error decoded {@link DomainForbiddenError}
     * @since 2.1.0
     */
    record DomainForbidden(DomainForbiddenError error) implements PublishOutcome {
    }

    /**
     * Offline security rejection: Non-empty Bearer token was configured for a non-loopback {@code http://} URL.
     *
     * @param targetUrl blocked request URL
     * @since 2.1.0
     */
    record InsecureTransportBlocked(String targetUrl) implements PublishOutcome {
    }

    /**
     * {@code HTTP 503 Service Unavailable} ({@code #5 STORAGE_UNAVAILABLE}) or {@code 5xx} server storage failure.
     *
     * @param statusCode HTTP {@code 5xx} status code
     * @param message    Simplified Technical English storage error message
     * @since 2.1.0
     */
    record ServerStorageFailure(int statusCode, String message) implements PublishOutcome {
    }

    /**
     * Network transport timeout, connection failure, cancellation, or wire protocol error.
     *
     * @param endpoint target endpoint URL
     * @param reason   Simplified Technical English failure description
     * @since 2.1.0
     */
    record TransportFailure(String endpoint, String reason) implements PublishOutcome {
    }
}
