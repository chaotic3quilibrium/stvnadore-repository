package org.stvnadore.repository.domain;

import org.stvnadore.repository.protocol.AliasConflictDetail;
import org.stvnadore.repository.protocol.DomainForbiddenError;
import org.stvnadore.repository.protocol.SandboxRebindReceipt;
import org.stvnadore.repository.protocol.SchemaConflictDetail;

import java.util.List;

/**
 * Sealed algebraic outcome of an optimistic compare-and-swap {@code LOCAL_SANDBOX} schema rebind.
 *
 * @since 2.1.0
 */
public sealed interface SandboxRebindResult
    permits SandboxRebindResult.Rebound,
            SandboxRebindResult.NotFound,
            SandboxRebindResult.StaleCas,
            SandboxRebindResult.AliasConflict,
            SandboxRebindResult.ValidationError,
            SandboxRebindResult.DomainForbidden,
            SandboxRebindResult.StorageUnavailable {

    /**
     * Sandbox schema was atomically rebound ({@code HTTP 200}).
     *
     * @param receipt sandbox rebind receipt
     */
    record Rebound(SandboxRebindReceipt receipt) implements SandboxRebindResult {
    }

    /**
     * Target schema does not exist in {@code version_catalog}, or server runs in {@code IMMUTABLE} mode ({@code HTTP 404}).
     *
     * @param message Simplified Technical English not-found message
     */
    record NotFound(String message) implements SandboxRebindResult {
    }

    /**
     * {@code If-Match-CAS} precondition did not match the current catalog {@code cas_hash} ({@code HTTP 409}).
     *
     * @param detail {@code #STALE_SANDBOX_CAS} conflict payload
     */
    record StaleCas(SchemaConflictDetail detail) implements SandboxRebindResult {
    }

    /**
     * Submitted {@code cas_hash} is already claimed by another schema in {@code version_catalog} ({@code HTTP 409}).
     *
     * @param detail alias conflict payload
     */
    record AliasConflict(AliasConflictDetail detail) implements SandboxRebindResult {
    }

    /**
     * Submitted schema failed Gate 1/2/3 validation or target schema is already referenced by a child {@code supersedes_cas_hash} ({@code HTTP 422}).
     *
     * @param diagnostics non-empty list of error diagnostics
     */
    record ValidationError(List<CompileDiagnostic> diagnostics) implements SandboxRebindResult {
        /**
         * Freezes the diagnostic list.
         *
         * @param diagnostics validation error diagnostics
         */
        public ValidationError {
            diagnostics = List.copyOf(diagnostics);
        }
    }

    /**
     * Caller principal lacks permission for the target {@code #domain} ({@code HTTP 403}).
     *
     * @param error domain ACL rejection payload
     */
    record DomainForbidden(DomainForbiddenError error) implements SandboxRebindResult {
    }

    /**
     * Physical CAS or database storage failed during sandbox rebind ({@code HTTP 503}).
     *
     * @param message Simplified Technical English storage failure description
     */
    record StorageUnavailable(String message) implements SandboxRebindResult {
    }
}
