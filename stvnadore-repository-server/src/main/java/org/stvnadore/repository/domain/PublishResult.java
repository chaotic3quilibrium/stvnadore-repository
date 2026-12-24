package org.stvnadore.repository.domain;

import org.stvnadore.repository.protocol.ConflictKind;
import org.stvnadore.repository.protocol.DomainForbiddenError;
import org.stvnadore.repository.protocol.DryRunVerdict;
import org.stvnadore.repository.protocol.SchemaConflictDetail;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Sealed algebraic hierarchy modeling all total outcomes of publishing or dry-run validating a schema.
 *
 * @since 2.0.0
 */
public sealed interface PublishResult
    permits PublishResult.Success,
            PublishResult.IdempotentCollision,
            PublishResult.DryRun,
            PublishResult.SchemaConflict,
            PublishResult.AliasConflict,
            PublishResult.ValidationError,
            PublishResult.DomainForbidden,
            PublishResult.IndexingDeferred,
            PublishResult.StorageUnavailable {

    /**
     * Schema was validated, written to 2/64 physical CAS, and projected into the relational catalog ({@code HTTP 201}).
     *
     * @param metadata published schema metadata
     * @param warnings non-blocking compiler warnings ({@code W002}, {@code W003})
     */
    record Success(SchemaMetadata metadata, List<CompileDiagnostic> warnings) implements PublishResult {
        /**
         * Freezes the non-blocking warning list.
         *
         * @param metadata published schema metadata
         * @param warnings non-blocking compiler warnings
         */
        public Success {
            warnings = List.copyOf(warnings);
        }

        /**
         * Convenience constructor defaulting warnings to an empty list.
         *
         * @param metadata published schema metadata
         */
        public Success(SchemaMetadata metadata) {
            this(metadata, List.of());
        }
    }

    /**
     * Authoritative schema name and 64-hex Document CAS Hash already exist ({@code HTTP 200}).
     *
     * @param metadata existing catalog schema metadata
     */
    record IdempotentCollision(SchemaMetadata metadata) implements PublishResult {
    }

    /**
     * Dry-run validation succeeded with zero filesystem or relational writes ({@code HTTP 200}).
     *
     * @param verdict dry-run projection receipt
     */
    record DryRun(DryRunVerdict verdict) implements PublishResult {
    }

    /**
     * Schema name already exists in {@code version_catalog} with a different Document CAS Hash ({@code HTTP 409}).
     *
     * @param existingSchemaName  registered schema name in {@code version_catalog}
     * @param existingDomain      registered POSIX domain in {@code version_catalog}
     * @param existingCasHash     existing 64-hex Document CAS Hash
     * @param existingCreatedAt   registration timestamp of the existing catalog entry
     * @param submittedSchemaName submitted schema name
     * @param submittedCasHash    submitted 64-hex Document CAS Hash
     */
    record SchemaConflict(
        String existingSchemaName,
        String existingDomain,
        String existingCasHash,
        OffsetDateTime existingCreatedAt,
        String submittedSchemaName,
        String submittedCasHash
    ) implements PublishResult {

        /**
         * Backward-compatible 3-argument constructor for unit tests.
         *
         * @param schemaName    conflicting schema name
         * @param existingHash  existing 64-hex Document CAS Hash
         * @param submittedHash submitted 64-hex Document CAS Hash
         */
        public SchemaConflict(String schemaName, String existingHash, String submittedHash) {
            this(
                schemaName,
                "default",
                existingHash,
                OffsetDateTime.now(ZoneOffset.UTC),
                schemaName,
                submittedHash
            );
        }

        /**
         * Constructs a {@link SchemaConflict} from an existing {@link SchemaMetadata} row.
         *
         * @param existing            existing catalog row
         * @param submittedSchemaName submitted schema name
         * @param submittedCasHash    submitted 64-hex Document CAS Hash
         * @return immutable {@link SchemaConflict}
         */
        public static SchemaConflict fromExisting(
            SchemaMetadata existing,
            String submittedSchemaName,
            String submittedCasHash
        ) {
            return new SchemaConflict(
                existing.schemaName(),
                existing.domain(),
                existing.casHash(),
                existing.createdAt(),
                submittedSchemaName,
                submittedCasHash
            );
        }

        /**
         * Returns the conflicting catalog schema name.
         *
         * @return conflicting catalog schema name
         */
        public String schemaName() {
            return existingSchemaName;
        }

        /**
         * Returns the existing 64-hex Document CAS Hash.
         *
         * @return existing 64-hex Document CAS Hash
         */
        public String existingHash() {
            return existingCasHash;
        }

        /**
         * Returns the submitted 64-hex Document CAS Hash.
         *
         * @return submitted 64-hex Document CAS Hash
         */
        public String submittedHash() {
            return submittedCasHash;
        }

        /**
         * Projects this conflict to the wire {@link SchemaConflictDetail} tuple.
         *
         * @return wire {@link SchemaConflictDetail} with {@link ConflictKind#SCHEMA_CONFLICT}
         */
        public SchemaConflictDetail toProtocolDetail() {
            return new SchemaConflictDetail(
                ConflictKind.SCHEMA_CONFLICT,
                existingSchemaName,
                existingDomain,
                existingCasHash,
                existingCreatedAt,
                submittedSchemaName,
                submittedCasHash
            );
        }
    }

    /**
     * Submitted 64-hex Document CAS Hash is already claimed by another catalog schema name ({@code HTTP 409}).
     *
     * @param submittedSchemaName candidate schema name
     * @param existingSchemaName  existing schema name claiming {@code casHash}
     * @param casHash             conflicting 64-hex Document CAS Hash
     */
    record AliasConflict(
        String submittedSchemaName,
        String existingSchemaName,
        String casHash
    ) implements PublishResult {
    }

    /**
     * Schema failed Gate 1, Gate 2, {@code X-STVN-Expected-CAS}, or {@code X-STVN-Supersedes-CAS} validation ({@code HTTP 422}).
     *
     * @param diagnostics non-empty list of error diagnostics
     */
    record ValidationError(List<CompileDiagnostic> diagnostics) implements PublishResult {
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
     * Authenticated caller is not authorized to publish to the declared {@code :meta #domain} ({@code HTTP 403}).
     *
     * @param error domain ACL rejection payload
     */
    record DomainForbidden(DomainForbiddenError error) implements PublishResult {
    }

    /**
     * Physical 2/64 CAS shard write succeeded on disk, and only the relational database projection failed ({@code HTTP 202}).
     *
     * @param metadata durably stored schema metadata awaiting background sweeper projection
     */
    record IndexingDeferred(SchemaMetadata metadata) implements PublishResult {
    }

    /**
     * Physical 2/64 CAS storage failed before durable persistence could complete ({@code HTTP 503}).
     *
     * @param message Simplified Technical English storage failure description
     */
    record StorageUnavailable(String message) implements PublishResult {
    }
}
