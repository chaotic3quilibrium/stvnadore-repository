package org.stvnadore.repository.client;

import org.stvnadore.repository.protocol.AliasConflictDetail;
import org.stvnadore.repository.protocol.CompileDiagnostic;
import org.stvnadore.repository.protocol.DomainForbiddenError;
import org.stvnadore.repository.protocol.SandboxRebindReceipt;
import org.stvnadore.repository.protocol.SchemaConflictDetail;

import java.util.List;

/**
 * Tier 1 sealed VOP outcome hierarchy for {@code PUT /api/v1/sandbox/schemas/{name}}.
 *
 * @since 2.1.0
 */
public sealed interface SandboxRebindOutcome permits
    SandboxRebindOutcome.Rebound,
    SandboxRebindOutcome.StaleCasPrecondition,
    SandboxRebindOutcome.AliasConflict,
    SandboxRebindOutcome.SandboxDisabled,
    SandboxRebindOutcome.ValidationRejected,
    SandboxRebindOutcome.AuthenticationFailed,
    SandboxRebindOutcome.DomainForbidden,
    SandboxRebindOutcome.InsecureTransportBlocked,
    SandboxRebindOutcome.ServerStorageFailure,
    SandboxRebindOutcome.TransportFailure {

    /**
     * {@code HTTP 200 OK}: Local sandbox draft was atomically rebound under matching {@code If-Match-CAS}.
     *
     * @param receipt decoded {@link SandboxRebindReceipt}
     * @since 2.1.0
     */
    record Rebound(SandboxRebindReceipt receipt) implements SandboxRebindOutcome {
    }

    /**
     * {@code HTTP 409 Conflict} ({@code #2 #Right}): Supplied {@code If-Match-CAS} hash differed from the active catalog entry.
     *
     * @param current current catalog conflict details ({@code #STALE_SANDBOX_CAS})
     * @since 2.1.0
     */
    record StaleCasPrecondition(SchemaConflictDetail current) implements SandboxRebindOutcome {
    }

    /**
     * {@code HTTP 409 Conflict} ({@code #2 #Left}): New Document CAS Hash collides with a different registered schema name.
     *
     * @param conflict decoded {@link AliasConflictDetail}
     * @since 2.1.0
     */
    record AliasConflict(AliasConflictDetail conflict) implements SandboxRebindOutcome {
    }

    /**
     * {@code HTTP 404 Not Found} ({@code #5}): Target registry is running in {@code IMMUTABLE} mode or target draft does not exist.
     *
     * @param endpoint target sandbox endpoint URL
     * @since 2.1.0
     */
    record SandboxDisabled(String endpoint) implements SandboxRebindOutcome {
    }

    /**
     * Offline Gate 1/2 pre-flight failure or {@code HTTP 422 Unprocessable Content} ({@code #1}).
     *
     * @param diagnostics non-empty {@link CompileDiagnostic} list
     * @since 2.1.0
     */
    record ValidationRejected(List<CompileDiagnostic> diagnostics) implements SandboxRebindOutcome {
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
    record AuthenticationFailed(String message) implements SandboxRebindOutcome {
    }

    /**
     * {@code HTTP 403 Forbidden} ({@code #3}): Principal lacks publish permission for the target domain.
     *
     * @param error decoded {@link DomainForbiddenError}
     * @since 2.1.0
     */
    record DomainForbidden(DomainForbiddenError error) implements SandboxRebindOutcome {
    }

    /**
     * Offline security rejection: Non-empty Bearer token was configured for a non-loopback {@code http://} URL.
     *
     * @param targetUrl blocked request URL
     * @since 2.1.0
     */
    record InsecureTransportBlocked(String targetUrl) implements SandboxRebindOutcome {
    }

    /**
     * {@code HTTP 503 Service Unavailable} or {@code 5xx} storage failure.
     *
     * @param statusCode HTTP {@code 5xx} status code
     * @param message    Simplified Technical English storage error message
     * @since 2.1.0
     */
    record ServerStorageFailure(int statusCode, String message) implements SandboxRebindOutcome {
    }

    /**
     * Network transport timeout, connection failure, cancellation, or wire protocol error.
     *
     * @param endpoint target endpoint URL
     * @param reason   Simplified Technical English failure description
     * @since 2.1.0
     */
    record TransportFailure(String endpoint, String reason) implements SandboxRebindOutcome {
    }
}
