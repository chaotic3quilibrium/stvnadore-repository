package org.stvnadore.repository.domain;

import org.stvnadore.core.binary.StvnBinaryDecoder.RootPointer;
import org.stvnadore.repository.protocol.CatalogPage;
import org.stvnadore.repository.protocol.RegistryMode;
import org.stvnadore.repository.protocol.SandboxResetReceipt;
import org.stvnadore.repository.protocol.SchemaDetail;

import java.util.Optional;

/**
 * Core application engine interface coordinating Pure-IR schema validation, 2/64 CAS persistence,
 * relational catalog discovery, Strategy {@code 0x06}/{@code 0x07} wire lookup, and {@code LOCAL_SANDBOX} governance.
 *
 * @since 2.0.0
 */
public interface SchemaRepositoryEngine {

    /**
     * Validates, packages, persists, and indexes a textual or binary schema publication request.
     *
     * @param request schema publication or dry-run command
     * @return typed {@link PublishResult}
     */
    PublishResult publish(PublishRequest request);

    /**
     * Validates, packages, persists, and indexes a pre-opened Strategy {@code 0x08} binary schema frame.
     *
     * @param request schema publication or dry-run command containing binary payload bytes
     * @param root    pre-opened {@link RootPointer}
     * @return typed {@link PublishResult}
     */
    PublishResult publishBinary(PublishRequest request, RootPointer root);

    /**
     * Looks up schema metadata matching an authoritative schema name and canonical flattened shape signature.
     *
     * @param schemaName     schema filename
     * @param shapeSignature canonical flattened shape signature
     * @return {@link Optional} containing {@link SchemaMetadata} if found
     */
    Optional<SchemaMetadata> getSchemaMetadata(String schemaName, String shapeSignature);

    /**
     * Returns the active {@link RegistryMode} of this engine ({@link RegistryMode#IMMUTABLE} by default).
     *
     * @return active {@link RegistryMode}
     */
    default RegistryMode registryMode() {
        return RegistryMode.IMMUTABLE;
    }

    /**
     * Lists cataloged schemas filtered by optional domain and substring query with deterministic pagination.
     *
     * @param domain optional exact POSIX {@code #domain} filter
     * @param query  optional case-insensitive schema name substring filter
     * @param limit  maximum page items ({@code 1..1024})
     * @param offset zero-based row offset ({@code >= 0})
     * @return paginated {@link CatalogPage}
     */
    default CatalogPage listSchemas(Optional<String> domain, Optional<String> query, int limit, int offset) {
        return new CatalogPage(java.util.List.of(), 0, limit, offset);
    }

    /**
     * Looks up full metadata, reverse supersession lineage, and exported symbols for {@code schemaName}.
     *
     * @param schemaName authoritative schema filename
     * @return {@link Optional} containing {@link SchemaDetail} if registered
     */
    default Optional<SchemaDetail> getSchemaDetail(String schemaName) {
        return Optional.empty();
    }

    /**
     * Looks up basic catalog metadata by authoritative schema filename.
     *
     * @param schemaName authoritative schema filename
     * @return {@link Optional} containing {@link SchemaMetadata} if registered
     */
    default Optional<SchemaMetadata> findBySchemaName(String schemaName) {
        return Optional.empty();
    }

    /**
     * Resolves an owning schema document by a 64-character lowercase Strategy {@code 0x07} per-{@code :Type} SHA-256 wire digest.
     *
     * @param typeSha256 64-character lowercase hexadecimal Strategy {@code 0x07} wire digest
     * @param domain     optional POSIX {@code #domain} disambiguator
     * @param fqni       optional canonical {@code :Type} FQNI disambiguator
     * @return typed {@link WireLookupResult}
     */
    default WireLookupResult resolveByWireSha256(String typeSha256, Optional<String> domain, Optional<String> fqni) {
        return new WireLookupResult.NotFound(typeSha256);
    }

    /**
     * Resolves an owning schema document by a 36-character lowercase Strategy {@code 0x06} per-{@code :Type} UUIDv8 wire digest.
     *
     * @param typeUuidV8 36-character lowercase RFC 9562 UUIDv8 wire digest
     * @param domain     optional POSIX {@code #domain} disambiguator
     * @param fqni       optional canonical {@code :Type} FQNI disambiguator
     * @return typed {@link WireLookupResult}
     */
    default WireLookupResult resolveByWireUuid(String typeUuidV8, Optional<String> domain, Optional<String> fqni) {
        return new WireLookupResult.NotFound(typeUuidV8);
    }

    /**
     * Atomically rebinds an existing draft schema under {@code If-Match-CAS} when running in {@link RegistryMode#LOCAL_SANDBOX}.
     *
     * @param request sandbox compare-and-swap rebind command
     * @return typed {@link SandboxRebindResult}
     */
    default SandboxRebindResult rebindSandboxSchema(SandboxRebindRequest request) {
        return new SandboxRebindResult.NotFound("Sandbox endpoints are disabled in IMMUTABLE registry mode.");
    }

    /**
     * Archives active 2/64 shards to {@code .sandbox_superseded/} and clears catalog tables in {@link RegistryMode#LOCAL_SANDBOX}.
     *
     * @return {@link SandboxResetReceipt}
     */
    default SandboxResetReceipt resetSandbox() {
        throw new UnsupportedOperationException("Sandbox reset is disabled in IMMUTABLE registry mode.");
    }

    /**
     * Probes relational database liveness for {@code GET /api/v1/health}.
     *
     * @return {@code true} when the relational catalog is reachable
     */
    default boolean isDatabaseHealthy() {
        return true;
    }

    /**
     * Probes physical 2/64 CAS root writability for {@code GET /api/v1/health}.
     *
     * @return {@code true} when the CAS root directory is writable
     */
    default boolean isCasWritable() {
        return true;
    }
}
