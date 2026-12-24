package org.stvnadore.repository;

import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.StvnBinaryDecoder.RootPointer;
import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.validation.CatalogValidationOutcome;
import org.stvnadore.core.validation.StvnCatalogSchemaValidator;
import org.stvnadore.repository.domain.AuthPrincipal;
import org.stvnadore.repository.domain.CasStorageIOException;
import org.stvnadore.repository.domain.CompileDiagnostic;
import org.stvnadore.repository.domain.DuplicateIndexException;
import org.stvnadore.repository.domain.PublishRequest;
import org.stvnadore.repository.domain.PublishResult;
import org.stvnadore.repository.domain.SandboxRebindRequest;
import org.stvnadore.repository.domain.SandboxRebindResult;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.domain.SchemaRepositoryEngine;
import org.stvnadore.repository.domain.WireLookupResult;
import org.stvnadore.repository.domain.WireSchemaMatch;
import org.stvnadore.repository.infrastructure.StvnCasPackager;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.ports.IndexRepositoryPort;
import org.stvnadore.repository.ports.VersionCatalogCache;
import org.stvnadore.repository.protocol.AliasConflictDetail;
import org.stvnadore.repository.protocol.AmbiguousWireTypeError;
import org.stvnadore.repository.protocol.CatalogPage;
import org.stvnadore.repository.protocol.ConflictKind;
import org.stvnadore.repository.protocol.DomainForbiddenError;
import org.stvnadore.repository.protocol.DryRunVerdict;
import org.stvnadore.repository.protocol.RegistryMode;
import org.stvnadore.repository.protocol.SandboxRebindReceipt;
import org.stvnadore.repository.protocol.SandboxResetReceipt;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;
import org.stvnadore.repository.protocol.SchemaConflictDetail;
import org.stvnadore.repository.protocol.SchemaDetail;

import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Production implementation of {@link SchemaRepositoryEngine}.
 * <p>
 * Delegates Gate 1 and Gate 2 validation directly to {@link StvnCatalogSchemaValidator}, enforces
 * Gate 2 {@code #domain} ACLs and Gate 3 {@code X-STVN-Expected-CAS} / {@code X-STVN-Supersedes-CAS}
 * invariants, distinguishes physical CAS write faults ({@code 503}) from post-CAS relational faults
 * ({@code 202}), serves Strategy {@code 0x06}/{@code 0x07} wire digest queries, and governs
 * {@link RegistryMode#LOCAL_SANDBOX} compare-and-swap rebinding with same-hash shard protection.
 *
 * @since 2.0.0
 */
public class SimpleSchemaRepositoryEngine implements SchemaRepositoryEngine {

    /** Repository Gate 3 symbolic identifier for {@code X-STVN-Expected-CAS} preimage mismatch ({@code E031}). */
    public static final String ERR_CAS_PREIMAGE_MISMATCH = "ERR_CAS_PREIMAGE_MISMATCH";

    /** Repository Gate 3 symbolic identifier for invalid {@code X-STVN-Supersedes-CAS} or sandbox lineage ({@code E031}). */
    public static final String ERR_INVALID_SUPERSEDES_LINEAGE = "ERR_INVALID_SUPERSEDES_LINEAGE";

    private static final String CANONICAL_CODE_E031 = "E031";
    private static final String RECURSIVE_BACK_EDGE_SENTINEL = "INTERNAL_RECURSIVE_NOMINAL_REF";
    private static final String ALT_RECURSIVE_SENTINEL = "__RECURSIVE_BACK_EDGE__";
    private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");

    private final CasStoragePort casStoragePort;
    private final IndexRepositoryPort indexRepositoryPort;
    private final VersionCatalogCache versionCatalogCache;
    private final RegistryMode registryMode;

    /**
     * Constructs a {@link SimpleSchemaRepositoryEngine} in default {@link RegistryMode#IMMUTABLE} mode.
     *
     * @param casStoragePort      physical 2/64 CAS storage port
     * @param indexRepositoryPort relational catalog index port
     * @param versionCatalogCache in-memory catalog cache port
     */
    public SimpleSchemaRepositoryEngine(
            CasStoragePort casStoragePort,
            IndexRepositoryPort indexRepositoryPort,
            VersionCatalogCache versionCatalogCache
    ) {
        this(casStoragePort, indexRepositoryPort, versionCatalogCache, RegistryMode.IMMUTABLE);
    }

    /**
     * Constructs a {@link SimpleSchemaRepositoryEngine} with an explicit {@link RegistryMode}.
     *
     * @param casStoragePort      physical 2/64 CAS storage port
     * @param indexRepositoryPort relational catalog index port
     * @param versionCatalogCache in-memory catalog cache port
     * @param registryMode        active immutability mode ({@link RegistryMode#IMMUTABLE} or {@link RegistryMode#LOCAL_SANDBOX})
     */
    public SimpleSchemaRepositoryEngine(
            CasStoragePort casStoragePort,
            IndexRepositoryPort indexRepositoryPort,
            VersionCatalogCache versionCatalogCache,
            RegistryMode registryMode
    ) {
        this.casStoragePort = casStoragePort;
        this.indexRepositoryPort = indexRepositoryPort;
        this.versionCatalogCache = versionCatalogCache;
        this.registryMode = registryMode;
    }

    @Override
    public RegistryMode registryMode() {
        return registryMode;
    }

    @Override
    public PublishResult publish(PublishRequest request) {
        CatalogValidationOutcome outcome;
        if (request.sourceText().isEmpty() && request.binaryPayload().isPresent()) {
            outcome = StvnCatalogSchemaValidator.validateBinaryForRepository(
                request.binaryPayload().get(),
                normalizeBinaryValidatorTarget(request.schemaName())
            );
        } else {
            outcome = StvnCatalogSchemaValidator.validateForRepository(
                request.sourceText().orElse(""),
                request.schemaName()
            );
        }
        return evaluateAndPersistPublication(request, outcome);
    }

    @Override
    public PublishResult publishBinary(PublishRequest request, RootPointer root) {
        byte[] binaryPayload = request.binaryPayload().orElseGet(() -> new byte[0]);
        CatalogValidationOutcome outcome = StvnCatalogSchemaValidator.validateBinaryForRepository(
            binaryPayload,
            normalizeBinaryValidatorTarget(request.schemaName())
        );
        return evaluateAndPersistPublication(request, outcome);
    }

    private PublishResult evaluateAndPersistPublication(
            PublishRequest request,
            CatalogValidationOutcome outcome
    ) {
        if (outcome instanceof CatalogValidationOutcome.Rejected rejected) {
            return new PublishResult.ValidationError(
                rejected.errors().stream().map(CompileDiagnostic::from).toList()
            );
        }

        CatalogValidationOutcome.Valid valid = (CatalogValidationOutcome.Valid) outcome;
        AuthPrincipal principal = request.principal();

        // Gate 2 Authorization: Enforce principal #domain ACL before any database or CAS interaction
        if (!principal.canPublishToDomain(valid.domain())) {
            return new PublishResult.DomainForbidden(new DomainForbiddenError(
                principal.principalId(),
                valid.domain(),
                principal.wireAllowedDomains(),
                "Principal '" + principal.principalId()
                    + "' is not authorized to publish schemas in domain '" + valid.domain() + "'."
            ));
        }

        // Gate 3a: Optional X-STVN-Expected-CAS preimage assertion (#None unlocated span on mismatch)
        Optional<CompileDiagnostic> expectedCasMismatch = verifyExpectedCasHeader(request.expectedCasHash(), valid.casHash());
        if (expectedCasMismatch.isPresent()) {
            return new PublishResult.ValidationError(List.of(expectedCasMismatch.get()));
        }

        String authoritativeName = valid.canonicalSchemaName();
        List<CompileDiagnostic> warnings = valid.warnings().stream().map(CompileDiagnostic::from).toList();
        List<org.stvnadore.repository.protocol.CompileDiagnostic> wireWarnings =
            warnings.stream().map(CompileDiagnostic::toProtocol).toList();

        Optional<String> normalizedSupersedes = normalizeOptionalHexHeader(request.supersedesCasHash());

        // Check existing catalog entry by authoritative <name>.<domain>.stvn_d identity
        Optional<SchemaMetadata> existingOpt = indexRepositoryPort.findBySchemaName(authoritativeName);
        if (existingOpt.isPresent()) {
            SchemaMetadata existing = existingOpt.get();
            if (existing.casHash().equalsIgnoreCase(valid.casHash())) {
                if (normalizedSupersedes.isPresent()
                    && !existing.supersedesCasHash().map(s -> s.equalsIgnoreCase(normalizedSupersedes.get())).orElse(false)) {
                    return new PublishResult.ValidationError(List.of(CompileDiagnostic.unlocated(
                        CANONICAL_CODE_E031,
                        ERR_INVALID_SUPERSEDES_LINEAGE,
                        "Idempotent replay for schema '" + authoritativeName
                            + "' supplied X-STVN-Supersedes-CAS '" + normalizedSupersedes.get()
                            + "' conflicting with recorded lineage '"
                            + existing.supersedesCasHash().orElse("none") + "'."
                    )));
                }
                SchemaMetadata idempotentMeta = existing.withWarningsCount(warnings.size());
                if (request.dryRun()) {
                    return new PublishResult.DryRun(new DryRunVerdict(
                        false,
                        idempotentMeta.toCatalogEntry(),
                        wireWarnings
                    ));
                }
                return new PublishResult.IdempotentCollision(idempotentMeta);
            }
            return PublishResult.SchemaConflict.fromExisting(existing, authoritativeName, valid.casHash());
        }

        // Enforce 1:1 Nominal Bijectivity Law against alias collisions
        Optional<SchemaMetadata> existingByHash = indexRepositoryPort.findByCasHash(valid.casHash());
        if (existingByHash.isPresent()) {
            return new PublishResult.AliasConflict(
                authoritativeName,
                existingByHash.get().schemaName(),
                valid.casHash()
            );
        }

        // Gate 3b: Optional X-STVN-Supersedes-CAS evolutionary lineage verification
        Optional<CompileDiagnostic> lineageError = verifySupersedesLineage(
            normalizedSupersedes,
            valid.casHash(),
            valid.domain(),
            Optional.empty()
        );
        if (lineageError.isPresent()) {
            return new PublishResult.ValidationError(List.of(lineageError.get()));
        }

        SchemaMetadata metadata = new SchemaMetadata(
            authoritativeName,
            valid.canonicalFlattened(),
            valid.casHash(),
            valid.domain(),
            normalizedSupersedes,
            OffsetDateTime.now(ZoneOffset.UTC),
            warnings.size()
        );

        // Dry-run mode terminates cleanly before any disk or database mutation
        if (request.dryRun()) {
            return new PublishResult.DryRun(new DryRunVerdict(
                true,
                metadata.toCatalogEntry(),
                wireWarnings
            ));
        }

        // Durable Step 1: Write physical 2/64 CAS envelope; fail closed with 503 (never 202) on I/O failure
        String envelopeText = StvnCasPackager.packageEnvelope(
            authoritativeName,
            valid.casHash(),
            valid.publishableSource()
        );
        byte[] envelopeBytes = envelopeText.getBytes(StandardCharsets.UTF_8);
        try {
            casStoragePort.write(valid.casHash(), envelopeBytes);
        } catch (CasStorageIOException e) {
            return new PublishResult.StorageUnavailable(
                "Physical CAS storage failed to persist schema shard for '" + authoritativeName + "'."
            );
        } catch (UncheckedIOException e) {
            return new PublishResult.StorageUnavailable(
                "Physical CAS storage encountered an I/O fault for '" + authoritativeName + "'."
            );
        }

        // Durable Step 2: Project into relational catalog; defer to sweeper (202) only on non-constraint DB faults
        try {
            indexRepositoryPort.save(
                metadata,
                valid.publishableSource(),
                valid.document().defs(),
                IndexRepositoryPort.EVENT_PUBLISHED,
                Optional.empty(),
                principal.principalId()
            );
            versionCatalogCache.put(metadata);
            return new PublishResult.Success(metadata, warnings);
        } catch (DuplicateIndexException e) {
            Optional<SchemaMetadata> concurrentOpt = indexRepositoryPort.findBySchemaName(authoritativeName);
            if (concurrentOpt.isPresent()) {
                SchemaMetadata concurrent = concurrentOpt.get();
                if (concurrent.casHash().equalsIgnoreCase(valid.casHash())) {
                    return new PublishResult.IdempotentCollision(concurrent.withWarningsCount(warnings.size()));
                }
                return PublishResult.SchemaConflict.fromExisting(concurrent, authoritativeName, valid.casHash());
            }
            Optional<SchemaMetadata> hashOpt = indexRepositoryPort.findByCasHash(valid.casHash());
            String existingName = hashOpt.map(SchemaMetadata::schemaName).orElse("unknown");
            return new PublishResult.AliasConflict(authoritativeName, existingName, valid.casHash());
        } catch (RuntimeException e) {
            return new PublishResult.IndexingDeferred(metadata);
        }
    }

    @Override
    public SandboxRebindResult rebindSandboxSchema(SandboxRebindRequest request) {
        if (registryMode != RegistryMode.LOCAL_SANDBOX) {
            return new SandboxRebindResult.NotFound("Sandbox endpoints are disabled in IMMUTABLE registry mode.");
        }

        CatalogValidationOutcome outcome;
        if (request.sourceText().isEmpty() && request.binaryPayload().isPresent()) {
            outcome = StvnCatalogSchemaValidator.validateBinaryForRepository(
                request.binaryPayload().get(),
                normalizeBinaryValidatorTarget(request.schemaName())
            );
        } else {
            outcome = StvnCatalogSchemaValidator.validateForRepository(
                request.sourceText().orElse(""),
                request.schemaName()
            );
        }

        if (outcome instanceof CatalogValidationOutcome.Rejected rejected) {
            return new SandboxRebindResult.ValidationError(
                rejected.errors().stream().map(CompileDiagnostic::from).toList()
            );
        }

        CatalogValidationOutcome.Valid valid = (CatalogValidationOutcome.Valid) outcome;
        AuthPrincipal principal = request.principal();

        if (!principal.canPublishToDomain(valid.domain())) {
            return new SandboxRebindResult.DomainForbidden(new DomainForbiddenError(
                principal.principalId(),
                valid.domain(),
                principal.wireAllowedDomains(),
                "Principal '" + principal.principalId()
                    + "' is not authorized to rebind sandbox schemas in domain '" + valid.domain() + "'."
            ));
        }

        Optional<CompileDiagnostic> expectedCasMismatch = verifyExpectedCasHeader(request.expectedCasHash(), valid.casHash());
        if (expectedCasMismatch.isPresent()) {
            return new SandboxRebindResult.ValidationError(List.of(expectedCasMismatch.get()));
        }

        String authoritativeName = valid.canonicalSchemaName();
        Optional<SchemaMetadata> existingOpt = indexRepositoryPort.findBySchemaName(authoritativeName);
        if (existingOpt.isEmpty()) {
            return new SandboxRebindResult.NotFound("Schema '" + authoritativeName + "' was not found in version_catalog.");
        }

        SchemaMetadata existing = existingOpt.get();
        String expectedOldCas = request.ifMatchCasHash().trim().toLowerCase(Locale.ROOT);
        if (!existing.casHash().equalsIgnoreCase(expectedOldCas)) {
            return new SandboxRebindResult.StaleCas(new SchemaConflictDetail(
                ConflictKind.STALE_SANDBOX_CAS,
                existing.schemaName(),
                existing.domain(),
                existing.casHash(),
                existing.createdAt(),
                authoritativeName,
                valid.casHash()
            ));
        }

        boolean sameCasHash = valid.casHash().equalsIgnoreCase(existing.casHash());
        if (!sameCasHash && indexRepositoryPort.hasSupersedingChildren(existing.casHash())) {
            return new SandboxRebindResult.ValidationError(List.of(CompileDiagnostic.unlocated(
                CANONICAL_CODE_E031,
                ERR_INVALID_SUPERSEDES_LINEAGE,
                "Cannot rebind sandbox schema '" + authoritativeName
                    + "' because child schemas reference its CAS hash '" + existing.casHash() + "'."
            )));
        }

        if (!sameCasHash) {
            Optional<SchemaMetadata> aliasOwner = indexRepositoryPort.findByCasHash(valid.casHash());
            if (aliasOwner.isPresent() && !aliasOwner.get().schemaName().equals(existing.schemaName())) {
                return new SandboxRebindResult.AliasConflict(new AliasConflictDetail(
                    authoritativeName,
                    aliasOwner.get().schemaName(),
                    valid.casHash()
                ));
            }
        }

        Optional<String> effectiveSupersedes = request.supersedesCasHash().isPresent()
            ? normalizeOptionalHexHeader(request.supersedesCasHash())
            : existing.supersedesCasHash();
        Optional<CompileDiagnostic> lineageError = verifySupersedesLineage(
            effectiveSupersedes,
            valid.casHash(),
            valid.domain(),
            sameCasHash ? Optional.empty() : Optional.of(existing.casHash())
        );
        if (lineageError.isPresent()) {
            return new SandboxRebindResult.ValidationError(List.of(lineageError.get()));
        }

        List<CompileDiagnostic> warnings = valid.warnings().stream().map(CompileDiagnostic::from).toList();
        List<org.stvnadore.repository.protocol.CompileDiagnostic> wireWarnings =
            warnings.stream().map(CompileDiagnostic::toProtocol).toList();

        SchemaMetadata updatedMetadata = new SchemaMetadata(
            authoritativeName,
            valid.canonicalFlattened(),
            valid.casHash(),
            valid.domain(),
            effectiveSupersedes,
            OffsetDateTime.now(ZoneOffset.UTC),
            warnings.size()
        );

        String envelopeText = StvnCasPackager.packageEnvelope(
            authoritativeName,
            valid.casHash(),
            valid.publishableSource()
        );
        byte[] envelopeBytes = envelopeText.getBytes(StandardCharsets.UTF_8);

        try {
            if (sameCasHash) {
                casStoragePort.writeOrReplaceSandboxShard(valid.casHash(), envelopeBytes);
            } else {
                casStoragePort.write(valid.casHash(), envelopeBytes);
            }
        } catch (UncheckedIOException e) {
            return new SandboxRebindResult.StorageUnavailable(
                "Physical CAS storage failed to write rebound sandbox shard for '" + authoritativeName + "'."
            );
        }

        try {
            boolean rebound = indexRepositoryPort.rebindSandboxSchema(
                updatedMetadata,
                existing.casHash(),
                valid.publishableSource(),
                valid.document().defs(),
                principal.principalId()
            );
            if (!rebound) {
                Optional<SchemaMetadata> latest = indexRepositoryPort.findBySchemaName(authoritativeName);
                if (latest.isEmpty()) {
                    return new SandboxRebindResult.NotFound(
                        "Schema '" + authoritativeName + "' was removed concurrently."
                    );
                }
                SchemaMetadata current = latest.get();
                return new SandboxRebindResult.StaleCas(new SchemaConflictDetail(
                    ConflictKind.STALE_SANDBOX_CAS,
                    current.schemaName(),
                    current.domain(),
                    current.casHash(),
                    current.createdAt(),
                    authoritativeName,
                    valid.casHash()
                ));
            }
        } catch (DuplicateIndexException e) {
            Optional<SchemaMetadata> aliasOwner = indexRepositoryPort.findByCasHash(valid.casHash());
            String existingName = aliasOwner.map(SchemaMetadata::schemaName).orElse("unknown");
            return new SandboxRebindResult.AliasConflict(new AliasConflictDetail(
                authoritativeName,
                existingName,
                valid.casHash()
            ));
        } catch (RuntimeException e) {
            return new SandboxRebindResult.StorageUnavailable(
                "Relational catalog failed to commit sandbox rebind for '" + authoritativeName + "'."
            );
        }

        versionCatalogCache.invalidate(authoritativeName);
        versionCatalogCache.put(updatedMetadata);

        // Refinement #1: Archive old shard ONLY when the canonical CAS hash actually changed
        if (!sameCasHash) {
            try {
                casStoragePort.archiveSuperseded(existing.casHash(), IndexRepositoryPort.EVENT_SANDBOX_REBIND);
            } catch (UncheckedIOException ignored) {
                // Catalog rebind already committed; stale shard will not affect active catalog lookups
            }
        }

        return new SandboxRebindResult.Rebound(new SandboxRebindReceipt(
            updatedMetadata.toCatalogEntry(),
            existing.casHash(),
            wireWarnings
        ));
    }

    @Override
    public SandboxResetReceipt resetSandbox() {
        if (registryMode != RegistryMode.LOCAL_SANDBOX) {
            throw new UnsupportedOperationException("Sandbox reset is disabled in IMMUTABLE registry mode.");
        }
        int archivedShards = casStoragePort.archiveAllActiveShards("SANDBOX_RESET");
        int clearedSchemas = indexRepositoryPort.resetSandboxCatalog();
        versionCatalogCache.clear();
        return new SandboxResetReceipt(clearedSchemas, archivedShards);
    }

    @Override
    public Optional<SchemaMetadata> getSchemaMetadata(String schemaName, String shapeSignature) {
        Optional<SchemaMetadata> cached = versionCatalogCache.get(schemaName, shapeSignature);
        if (cached.isPresent()) {
            return cached;
        }
        Optional<SchemaMetadata> dbResult = indexRepositoryPort.findByShape(schemaName, shapeSignature);
        dbResult.ifPresent(versionCatalogCache::put);
        return dbResult;
    }

    @Override
    public CatalogPage listSchemas(Optional<String> domain, Optional<String> query, int limit, int offset) {
        return indexRepositoryPort.listSchemas(domain, query, limit, offset);
    }

    @Override
    public Optional<SchemaDetail> getSchemaDetail(String schemaName) {
        return indexRepositoryPort.findSchemaDetail(schemaName);
    }

    @Override
    public Optional<SchemaMetadata> findBySchemaName(String schemaName) {
        return indexRepositoryPort.findBySchemaName(schemaName);
    }

    @Override
    public WireLookupResult resolveByWireSha256(String typeSha256, Optional<String> domain, Optional<String> fqni) {
        return resolveWireMatches(typeSha256, indexRepositoryPort.findByWireSha256(typeSha256, domain, fqni));
    }

    @Override
    public WireLookupResult resolveByWireUuid(String typeUuidV8, Optional<String> domain, Optional<String> fqni) {
        return resolveWireMatches(typeUuidV8, indexRepositoryPort.findByWireUuid(typeUuidV8, domain, fqni));
    }

    @Override
    public boolean isDatabaseHealthy() {
        return indexRepositoryPort.isHealthy();
    }

    @Override
    public boolean isCasWritable() {
        return casStoragePort.isWritable();
    }

    private WireLookupResult resolveWireMatches(String lookupKey, List<WireSchemaMatch> matches) {
        if (matches.isEmpty()) {
            return new WireLookupResult.NotFound(lookupKey);
        }
        if (matches.size() >= 2) {
            List<SchemaCatalogEntry> candidates = matches.stream()
                .map(WireSchemaMatch::entry)
                .toList();
            return new WireLookupResult.Ambiguous(new AmbiguousWireTypeError(lookupKey, candidates));
        }

        WireSchemaMatch unique = matches.getFirst();
        try {
            Optional<byte[]> envelopeOpt = casStoragePort.read(unique.entry().casHash());
            if (envelopeOpt.isEmpty()) {
                return new WireLookupResult.StorageUnavailable(
                    "Physical CAS shard is missing for cataloged schema '" + unique.entry().schemaName() + "'."
                );
            }
            String envelopeText = new String(envelopeOpt.get(), StandardCharsets.UTF_8);
            String unpacked = StvnCasPackager.unpackSourceText(envelopeText).orElse(envelopeText);
            return new WireLookupResult.UniqueMatch(unique.entry(), unique.matchedSymbolFqni(), unpacked);
        } catch (UncheckedIOException e) {
            return new WireLookupResult.StorageUnavailable(
                "Physical CAS storage failed while reading '" + unique.entry().schemaName() + "'."
            );
        }
    }

    private Optional<CompileDiagnostic> verifyExpectedCasHeader(
            Optional<String> expectedCasHeader,
            String computedCasHash
    ) {
        if (expectedCasHeader.isEmpty() || expectedCasHeader.get().isBlank()) {
            return Optional.empty();
        }
        String trimmed = expectedCasHeader.get().trim();
        if (!HEX_64_PATTERN.matcher(trimmed).matches() || !trimmed.equalsIgnoreCase(computedCasHash)) {
            return Optional.of(CompileDiagnostic.unlocated(
                CANONICAL_CODE_E031,
                ERR_CAS_PREIMAGE_MISMATCH,
                "Computed Document CAS hash '" + computedCasHash
                    + "' does not match X-STVN-Expected-CAS header '" + trimmed + "'."
            ));
        }
        return Optional.empty();
    }

    private Optional<CompileDiagnostic> verifySupersedesLineage(
            Optional<String> normalizedSupersedes,
            String submittedCasHash,
            String submittedDomain,
            Optional<String> disallowedRebindOldHash
    ) {
        if (normalizedSupersedes.isEmpty()) {
            return Optional.empty();
        }
        String targetHash = normalizedSupersedes.get();
        if (!HEX_64_PATTERN.matcher(targetHash).matches()) {
            return Optional.of(CompileDiagnostic.unlocated(
                CANONICAL_CODE_E031,
                ERR_INVALID_SUPERSEDES_LINEAGE,
                "X-STVN-Supersedes-CAS header '" + targetHash
                    + "' must be a 64-character lowercase hexadecimal SHA-256 digest."
            ));
        }
        if (targetHash.equalsIgnoreCase(submittedCasHash)) {
            return Optional.of(CompileDiagnostic.unlocated(
                CANONICAL_CODE_E031,
                ERR_INVALID_SUPERSEDES_LINEAGE,
                "Schema cannot supersede its own Document CAS hash '" + submittedCasHash + "'."
            ));
        }
        if (disallowedRebindOldHash.isPresent() && targetHash.equalsIgnoreCase(disallowedRebindOldHash.get())) {
            return Optional.of(CompileDiagnostic.unlocated(
                CANONICAL_CODE_E031,
                ERR_INVALID_SUPERSEDES_LINEAGE,
                "Sandbox rebind cannot declare X-STVN-Supersedes-CAS pointing to the replaced draft hash '"
                    + targetHash + "'."
            ));
        }
        Optional<SchemaMetadata> priorOpt = indexRepositoryPort.findByCasHash(targetHash);
        if (priorOpt.isEmpty()) {
            return Optional.of(CompileDiagnostic.unlocated(
                CANONICAL_CODE_E031,
                ERR_INVALID_SUPERSEDES_LINEAGE,
                "X-STVN-Supersedes-CAS target '" + targetHash + "' does not exist in version_catalog."
            ));
        }
        SchemaMetadata prior = priorOpt.get();
        if (!prior.domain().equals(submittedDomain)) {
            return Optional.of(CompileDiagnostic.unlocated(
                CANONICAL_CODE_E031,
                ERR_INVALID_SUPERSEDES_LINEAGE,
                "X-STVN-Supersedes-CAS target '" + targetHash + "' belongs to domain '"
                    + prior.domain() + "', which does not match submitted domain '" + submittedDomain + "'."
            ));
        }
        return Optional.empty();
    }

    private static Optional<String> normalizeOptionalHexHeader(Optional<String> headerOpt) {
        if (headerOpt.isEmpty() || headerOpt.get().isBlank()) {
            return Optional.empty();
        }
        return Optional.of(headerOpt.get().trim().toLowerCase(Locale.ROOT));
    }

    private static String normalizeBinaryValidatorTarget(String submittedName) {
        if (submittedName.endsWith(StvnVocabulary.EXT_STVN_D)) {
            return submittedName.substring(0, submittedName.length() - StvnVocabulary.EXT_STVN_D.length())
                + StvnVocabulary.EXT_STVN_BD;
        }
        return submittedName;
    }

    /**
     * Returns {@code true} if the lowered definitions catalog contains any real
     * {@link StvnSchema.PoisonedSchema} node (excluding guarded recursive back-edge sentinels).
     *
     * @param catalog lowered definitions catalog to inspect
     * @return {@code true} if an unrecovered poisoned schema node is present
     */
    public static boolean containsPoisonedSchema(StvnDefsCatalog catalog) {
        for (StvnSchema schema : catalog.nominalTypes().values()) {
            if (isPoisoned(schema, new HashSet<>())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPoisoned(StvnSchema schema, Set<StvnSchema> visited) {
        if (!visited.add(schema)) {
            return false;
        }
        return switch (schema) {
            case StvnSchema.PoisonedSchema p ->
                !RECURSIVE_BACK_EDGE_SENTINEL.equals(p.primaryDiagnosticCode())
                    && !ALT_RECURSIVE_SENTINEL.equals(p.primaryDiagnosticCode());
            case StvnSchema.SeqSchema s -> isPoisoned(s.elementSchema(), visited);
            case StvnSchema.SetSchema s -> isPoisoned(s.elementSchema(), visited);
            case StvnSchema.OptionSchema o -> isPoisoned(o.valueSchema(), visited);
            case StvnSchema.MapSchema m -> isPoisoned(m.keySchema(), visited) || isPoisoned(m.valueSchema(), visited);
            case StvnSchema.EitherSchema e -> isPoisoned(e.leftSchema(), visited) || isPoisoned(e.rightSchema(), visited);
            case StvnSchema.TupleSchema t -> t.fieldSchemas().stream().anyMatch(f -> isPoisoned(f, visited));
            case StvnSchema.UnionSchema u -> u.branchSchemas().stream().anyMatch(b -> isPoisoned(b, visited));
            default -> false;
        };
    }
}
