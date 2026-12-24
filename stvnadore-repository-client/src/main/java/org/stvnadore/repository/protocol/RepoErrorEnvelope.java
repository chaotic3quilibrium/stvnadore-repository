package org.stvnadore.repository.protocol;

import java.util.List;

/**
 * Closed 5-branch control-plane error coproduct governing every {@code 4xx} and {@code 5xx}
 * HTTP error response ({@code :org/stvnadore/repo/v1/RepoErrorEnvelope}).
 *
 * @since 2.1.0
 */
public sealed interface RepoErrorEnvelope permits
    RepoErrorEnvelope.ValidationFailed,
    RepoErrorEnvelope.Conflict,
    RepoErrorEnvelope.DomainForbidden,
    RepoErrorEnvelope.AmbiguousWireType,
    RepoErrorEnvelope.Protocol {

    /**
     * Branch {@code #1}: {@code HTTP 422} Gate 1/2/3 validation, CAS preimage, or supersession lineage rejection
     * ({@code :NonEmptyDiagnosticList}).
     *
     * @param diagnostics one or more {@link CompileDiagnostic} records ({@code 1..1024})
     * @since 2.1.0
     */
    record ValidationFailed(List<CompileDiagnostic> diagnostics) implements RepoErrorEnvelope {
        /**
         * Validates non-empty diagnostics and freezes the list.
         *
         * @param diagnostics validation error diagnostics
         * @throws IllegalArgumentException if {@code diagnostics} is empty
         */
        public ValidationFailed {
            if (diagnostics.isEmpty()) {
                throw new IllegalArgumentException("ValidationFailed requires at least 1 CompileDiagnostic");
            }
            diagnostics = List.copyOf(diagnostics);
        }
    }

    /**
     * Branch {@code #2}: {@code HTTP 409} schema mutation, alias collision, or stale sandbox CAS conflict
     * ({@code :ConflictError}).
     *
     * @param conflict right-biased {@link ConflictError}
     * @since 2.1.0
     */
    record Conflict(ConflictError conflict) implements RepoErrorEnvelope {
    }

    /**
     * Branch {@code #3}: {@code HTTP 403} unauthorized {@code #domain} publication rejection
     * ({@code :DomainForbiddenError}).
     *
     * @param error domain ACL failure details
     * @since 2.1.0
     */
    record DomainForbidden(DomainForbiddenError error) implements RepoErrorEnvelope {
    }

    /**
     * Branch {@code #4}: {@code HTTP 409} ambiguous Strategy {@code 0x06}/{@code 0x07} wire digest match
     * ({@code :AmbiguousWireTypeError}).
     *
     * @param error ambiguous candidate schemas
     * @since 2.1.0
     */
    record AmbiguousWireType(AmbiguousWireTypeError error) implements RepoErrorEnvelope {
    }

    /**
     * Branch {@code #5}: {@code HTTP 400}, {@code 401}, {@code 404}, {@code 406}, {@code 415}, or {@code 503}
     * protocol error ({@code :ProtocolError}).
     *
     * @param error protocol error code and message
     * @since 2.1.0
     */
    record Protocol(ProtocolError error) implements RepoErrorEnvelope {
    }
}
