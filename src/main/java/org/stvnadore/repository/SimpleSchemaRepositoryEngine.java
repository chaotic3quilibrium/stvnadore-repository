package org.stvnadore.repository;

import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnDiagnostic;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.binary.StvnBinaryDecoder.RootPointer;
import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnDocumentKind;
import org.stvnadore.core.ir.StvnDocumentMeta;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.repository.domain.CompileDiagnostic;
import org.stvnadore.repository.domain.DuplicateIndexException;
import org.stvnadore.repository.domain.PublishRequest;
import org.stvnadore.repository.domain.PublishResult;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.domain.SchemaRepositoryEngine;
import org.stvnadore.repository.infrastructure.StvnCasPackager;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.ports.IndexRepositoryPort;
import org.stvnadore.repository.ports.VersionCatalogCache;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Production implementation of {@link SchemaRepositoryEngine}.
 * Coordinates pure-IR schema validation, 2/64 CAS storage, lossless relational indexing,
 * and version catalog caching with zero ANTLR CST coupling.
 */
public class SimpleSchemaRepositoryEngine implements SchemaRepositoryEngine {
    private static final String EXT_TEXT_DEFS = ".stvn_d";
    private static final String EXT_BINARY_DEFS = ".stvn_bd";
    private static final String EXT_MODULAR_DEFS = ".stvn_di";

    private final CasStoragePort casStoragePort;
    private final IndexRepositoryPort indexRepositoryPort;
    private final VersionCatalogCache versionCatalogCache;

    /**
     * Constructs a {@link SimpleSchemaRepositoryEngine} with backing storage, index, and cache ports.
     *
     * @param casStoragePort      the CAS physical storage port
     * @param indexRepositoryPort the relational index repository port
     * @param versionCatalogCache the in-memory catalog cache port
     */
    public SimpleSchemaRepositoryEngine(
            CasStoragePort casStoragePort,
            IndexRepositoryPort indexRepositoryPort,
            VersionCatalogCache versionCatalogCache
    ) {
        this.casStoragePort = casStoragePort;
        this.indexRepositoryPort = indexRepositoryPort;
        this.versionCatalogCache = versionCatalogCache;
    }

    @Override
    public PublishResult publish(PublishRequest request) {
        String sourceText = request.sourceText();
        String schemaName = request.schemaName();

        if (sourceText == null && request.binaryPayload() != null) {
            byte[] payload = request.binaryPayload();
            if (payload.length < 5 ||
                payload[0] != (byte) 'S' || payload[1] != (byte) 'T' ||
                payload[2] != (byte) 'V' || payload[3] != (byte) 'N') {
                return new PublishResult.ValidationError(List.of(
                    CompileDiagnostic.ofCode(
                        "E028",
                        "MALFORMED_PAYLOAD",
                        "Invalid STVN binary header: magic preamble must equal 'STVN'",
                        1, 0, 0, Math.min(4, payload.length)
                    )
                ));
            }
            int strategyCode = payload[4] & 0x0F;
            if (strategyCode != 0x08) {
                return new PublishResult.ValidationError(List.of(
                    CompileDiagnostic.ofCode(
                        "E028",
                        "ERR_UNSUPPORTED_STRATEGY",
                        "Binary schema uploads must use Ephemeral Strategy (0x8); received: 0x" +
                            Integer.toHexString(strategyCode).toUpperCase(Locale.ROOT),
                        1, 4, 4, 5
                    )
                ));
            }
            try {
                RootPointer root = StvnBinaryDecoder.open(ByteBuffer.wrap(payload));
                return publishBinary(request, root);
            } catch (Exception e) {
                return new PublishResult.ValidationError(List.of(
                    CompileDiagnostic.ofCode(
                        "E028",
                        "MALFORMED_PAYLOAD",
                        "Binary frame decode failed: " + (e.getMessage() != null ? e.getMessage() : "invalid frame"),
                        1, 0, 0, payload.length
                    )
                ));
            }
        }

        if (sourceText == null || sourceText.isBlank()) {
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode("E002", "ERR_MALFORMED_SCHEMA", "Source text must not be empty", 1, 0, 0, 0)
            ));
        }

        // Perimeter Gate: Enforce CPU-bias-free BigInteger code-point bound (DEFAULT_MAX_SIZE) and 64 MiB UTF-8 frame limit
        BigInteger codePointCount = BigInteger.valueOf(sourceText.codePointCount(0, sourceText.length()));
        if (codePointCount.compareTo(StvnVocabulary.DEFAULT_MAX_SIZE) > 0) {
            int bound = StvnVocabulary.DEFAULT_MAX_SIZE.intValueExact();
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E012",
                    "ERR_CAPACITY_OVERFLOW",
                    "Payload exceeds maximum character cardinality: " + StvnVocabulary.DEFAULT_MAX_SIZE + " code points",
                    1, 0, Math.min(bound, sourceText.length()), sourceText.length()
                )
            ));
        }
        byte[] utf8Bytes = sourceText.getBytes(StandardCharsets.UTF_8);
        if (utf8Bytes.length > StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES) {
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E012",
                    "ERR_CAPACITY_OVERFLOW",
                    "UTF-8 payload exceeds maximum wire frame size: " + StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES + " bytes",
                    1, 0, 0, sourceText.length()
                )
            ));
        }

        // Accumulating Pure-IR Compilation Gate: Enforces E001..E040 via StvnParserConfig.DEFAULT
        StvnCompilationResult<StvnDocument> compileResult = StvnCompiler.compile(
            sourceText,
            schemaName,
            StvnParserConfig.DEFAULT
        );
        return validateAndPersistCompiledSchema(schemaName, sourceText, EXT_TEXT_DEFS, compileResult);
    }

    @Override
    public PublishResult publishBinary(PublishRequest request, RootPointer root) {
        String schemaName = request.schemaName();
        byte[] binaryPayload = request.binaryPayload();

        if (binaryPayload == null || binaryPayload.length == 0) {
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode("E028", "MALFORMED_PAYLOAD", "Binary payload must not be empty", 1, 0, 0, 0)
            ));
        }

        // Perimeter Gate: Enforce 64 MiB binary wire frame bound
        if (binaryPayload.length > StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES) {
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E012",
                    "ERR_CAPACITY_OVERFLOW",
                    "Binary payload exceeds maximum wire frame size: " + StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES + " bytes",
                    1, 0, StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES, binaryPayload.length
                )
            ));
        }

        // Perimeter Gate: Enforce positive Strategy 0x08 (SelfDescribingSchema) whitelist
        if (root.context().identityStrategy().isEmpty() ||
            !(root.context().identityStrategy().get() instanceof SchemaIdentityStrategy.SelfDescribingSchema self)) {
            int strategyCode = binaryPayload.length > 4 ? (binaryPayload[4] & 0x0F) : -1;
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E028",
                    "ERR_UNSUPPORTED_STRATEGY",
                    "Binary schema uploads must use Ephemeral Strategy (0x8); received: 0x" +
                        Integer.toHexString(strategyCode).toUpperCase(Locale.ROOT),
                    1, 4, 4, 5
                )
            ));
        }

        String innerSourceText = self.schemaSourceText();
        BigInteger codePointCount = BigInteger.valueOf(innerSourceText.codePointCount(0, innerSourceText.length()));
        if (codePointCount.compareTo(StvnVocabulary.DEFAULT_MAX_SIZE) > 0) {
            int bound = StvnVocabulary.DEFAULT_MAX_SIZE.intValueExact();
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E012",
                    "ERR_CAPACITY_OVERFLOW",
                    "Embedded schema exceeds maximum character cardinality: " + StvnVocabulary.DEFAULT_MAX_SIZE + " code points",
                    1, 0, Math.min(bound, innerSourceText.length()), innerSourceText.length()
                )
            ));
        }

        StvnCompilationResult<StvnDocument> compileResult = StvnCompiler.compile(
            binaryPayload,
            schemaName,
            StvnParserConfig.DEFAULT
        );
        if (!compileResult.hasErrors()) {
            try {
                RootPointer rawSlotRoot = new RootPointer(
                    new StvnBinaryDecoder.DecodeContext(
                        root.context().buffer(),
                        root.context().offsetSize(),
                        Optional.empty(),
                        root.context().encodingStrategy(),
                        root.context().payloadStart(),
                        root.context().meta(),
                        root.context().headerSpans()
                    ),
                    root.rootOffset(),
                    Optional.empty(),
                    root.meta()
                );
                String outlinedSourceText = StvnBinaryDecoder.extractDefinitionsSource(rawSlotRoot);
                if (!innerSourceText.equals(outlinedSourceText)) {
                    String flattenerEntry = schemaName.endsWith(EXT_BINARY_DEFS)
                        ? schemaName.substring(0, schemaName.length() - EXT_BINARY_DEFS.length()) + EXT_TEXT_DEFS
                        : schemaName;
                    StvnCompilationResult<StvnDocument> headerCompiled = StvnCompiler.compile(
                        innerSourceText,
                        flattenerEntry,
                        StvnParserConfig.DEFAULT
                    );
                    if (headerCompiled.hasErrors()) {
                        return new PublishResult.ValidationError(
                            headerCompiled.diagnostics().stream()
                                .filter(d -> d.severity() == StvnDiagnostic.DiagnosticSeverity.ERROR)
                                .map(CompileDiagnostic::from)
                                .toList()
                        );
                    }
                    String flatHeader = StvnSchemaFlattener.flatten(
                        Map.of(flattenerEntry, innerSourceText),
                        flattenerEntry
                    );
                    String flatOutlined = StvnSchemaFlattener.flatten(
                        Map.of(flattenerEntry, outlinedSourceText),
                        flattenerEntry
                    );
                    if (!flatHeader.equals(flatOutlined)) {
                        return new PublishResult.ValidationError(List.of(
                            CompileDiagnostic.ofCode(
                                "E028",
                                "MALFORMED_PAYLOAD",
                                "Binary Strategy 0x8 self-describing schema text diverges from outlined definitions payload",
                                1, 0, 0, binaryPayload.length
                            )
                        ));
                    }
                }
            } catch (Exception e) {
                return new PublishResult.ValidationError(List.of(
                    CompileDiagnostic.ofCode(
                        "E028",
                        "MALFORMED_PAYLOAD",
                        "Failed to extract outlined definitions payload: " +
                            (e.getMessage() != null ? e.getMessage() : "corrupt binary definitions slot"),
                        1, 0, 0, binaryPayload.length
                    )
                ));
            }
        }

        return validateAndPersistCompiledSchema(schemaName, innerSourceText, EXT_BINARY_DEFS, compileResult);
    }

    private PublishResult validateAndPersistCompiledSchema(
            String schemaName,
            String sourceText,
            String requiredExtension,
            StvnCompilationResult<StvnDocument> compileResult
    ) {
        // Gate 1 (Repository Modular Extension Rejection): .stvn_di must be flattened prior to publication
        if (schemaName.endsWith(EXT_MODULAR_DEFS)) {
            List<CompileDiagnostic> includeErrors = compileResult.diagnostics().stream()
                .filter(d -> d.symbolicId().filter("ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT"::equals).isPresent())
                .map(CompileDiagnostic::from)
                .toList();
            if (!includeErrors.isEmpty()) {
                return new PublishResult.ValidationError(includeErrors);
            }
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E005",
                    "ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT",
                    "Modular schema (" + EXT_MODULAR_DEFS + ") must be flattened into " + EXT_TEXT_DEFS + " before publication: " + schemaName,
                    1, 0, 0, schemaName.length()
                )
            ));
        }

        if (compileResult.hasErrors()) {
            String missingMetaPhrase = "Mandatory " + StvnVocabulary.KEYWORD_META + " block";
            List<CompileDiagnostic> compileDiagnostics = compileResult.diagnostics().stream()
                .filter(d -> d.severity() == StvnDiagnostic.DiagnosticSeverity.ERROR)
                .map(d -> {
                    CompileDiagnostic mapped = CompileDiagnostic.from(d);
                    if (mapped.message().contains(missingMetaPhrase)) {
                        return CompileDiagnostic.ofCode(
                            "E031",
                            "ERR_SCHEMA_IDENTITY_MISMATCH",
                            d.message(),
                            mapped.line(),
                            mapped.column(),
                            mapped.startOffset(),
                            mapped.endOffset()
                        );
                    }
                    return mapped;
                })
                .toList();
            return new PublishResult.ValidationError(compileDiagnostics);
        }

        // Gate 1 (Positive STVN 2.0.0 Hermetic Definitions Extension Whitelist)
        if (!schemaName.endsWith(requiredExtension)) {
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E031",
                    "ERR_DOCUMENT_KIND_MISMATCH",
                    "Schema filename must end with '" + requiredExtension + "': " + schemaName,
                    1, 0, 0, schemaName.length()
                )
            ));
        }

        // Gate 2: Promote W001 (WARN_DOCUMENT_NAME_MISMATCH) to fatal ERR_SCHEMA_IDENTITY_MISMATCH preserving exact token spans
        List<CompileDiagnostic> promotedIdentityErrors = compileResult.diagnostics().stream()
            .filter(d -> d.symbolicId().filter("WARN_DOCUMENT_NAME_MISMATCH"::equals).isPresent())
            .map(d -> CompileDiagnostic.ofCode(
                "E031",
                "ERR_SCHEMA_IDENTITY_MISMATCH",
                d.message(),
                d.line(),
                d.column(),
                d.startOffset(),
                d.endOffset()
            ))
            .toList();
        if (!promotedIdentityErrors.isEmpty()) {
            return new PublishResult.ValidationError(promotedIdentityErrors);
        }

        StvnDocument document = compileResult.document().orElse(null);
        if (document == null || document.meta().isEmpty()) {
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E031",
                    "ERR_SCHEMA_IDENTITY_MISMATCH",
                    "Mandatory " + StvnVocabulary.KEYWORD_META + " block missing from definitions schema: " + schemaName,
                    1, 0, 0, 1
                )
            ));
        }

        // Gate 2 (Pure-IR Identity Completeness & Structural Purity Verification — consumes StvnDocumentMeta.sourceSpan())
        StvnDocumentMeta meta = document.meta().get();
        if (meta.name().isEmpty() || meta.domain().isEmpty()) {
            int metaLine = meta.sourceSpan().map(StvnDocumentMeta.SourceSpan::line).orElse(1);
            int metaCol = meta.sourceSpan().map(StvnDocumentMeta.SourceSpan::column).orElse(0);
            int metaStart = meta.sourceSpan().map(StvnDocumentMeta.SourceSpan::startOffset).orElse(0);
            int metaEnd = meta.sourceSpan().map(StvnDocumentMeta.SourceSpan::endOffset).orElse(1);
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E031",
                    "ERR_SCHEMA_IDENTITY_MISMATCH",
                    "Repository schema must declare explicit " + StvnVocabulary.FACET_KW_META_NAME + " and " +
                        StvnVocabulary.FACET_KW_META_DOMAIN + " facets in " + StvnVocabulary.KEYWORD_META +
                        "; anonymous wildcards are prohibited",
                    metaLine, metaCol, metaStart, metaEnd
                )
            ));
        }

        if (meta.kind().isEmpty() || meta.kind().get() != StvnDocumentKind.DEFS) {
            int metaLine = meta.sourceSpan().map(StvnDocumentMeta.SourceSpan::line).orElse(1);
            int metaCol = meta.sourceSpan().map(StvnDocumentMeta.SourceSpan::column).orElse(0);
            int metaStart = meta.sourceSpan().map(StvnDocumentMeta.SourceSpan::startOffset).orElse(0);
            int metaEnd = meta.sourceSpan().map(StvnDocumentMeta.SourceSpan::endOffset).orElse(1);
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E031",
                    "ERR_DOCUMENT_KIND_MISMATCH",
                    "Definitions schema must declare " + StvnVocabulary.FACET_KW_META_KIND + " " + StvnVocabulary.KIND_KW_DEFS,
                    metaLine, metaCol, metaStart, metaEnd
                )
            ));
        }

        if (!document.hasDefsSection() || document.hasRootType() || document.hasPayload()) {
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E031",
                    "ERR_DOCUMENT_KIND_MISMATCH",
                    "Definitions schema must contain strictly a " + StvnVocabulary.KEYWORD_DEFS + " section without top-level " +
                        StvnVocabulary.KEYWORD_TYPE + " or " + StvnVocabulary.KEYWORD_BODY,
                    1, 0, 0, 1
                )
            ));
        }
        if (document.hasIncludes()) {
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E005",
                    "ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT",
                    "Hermetic definitions schema cannot contain " + StvnVocabulary.KEYWORD_INCLUDE + " directives",
                    1, 0, 0, 1
                )
            ));
        }
        if (containsPoisonedSchema(document.defs())) {
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E002",
                    "ERR_MALFORMED_SCHEMA",
                    "Definitions catalog contains unrecovered PoisonedSchema nodes",
                    1, 0, 0, 1
                )
            ));
        }

        // Accumulate non-fatal warnings (W002, W003) for HTTP header presentation
        List<CompileDiagnostic> warnings = compileResult.diagnostics().stream()
            .filter(d -> d.severity() == StvnDiagnostic.DiagnosticSeverity.WARNING)
            .map(CompileDiagnostic::from)
            .toList();

        String declaredDomain = meta.domain().get();
        String flattenerEntryName = schemaName.endsWith(EXT_BINARY_DEFS)
            ? schemaName.substring(0, schemaName.length() - EXT_BINARY_DEFS.length()) + EXT_TEXT_DEFS
            : schemaName;

        String shapeSignature;
        try {
            shapeSignature = StvnSchemaFlattener.flatten(Map.of(flattenerEntryName, sourceText), flattenerEntryName);
        } catch (Exception e) {
            return new PublishResult.ValidationError(List.of(
                CompileDiagnostic.ofCode(
                    "E002",
                    "ERR_MALFORMED_SCHEMA",
                    "Schema flattening failed: " + (e.getMessage() != null ? e.getMessage() : "flattening error"),
                    1, 0, 0, 1
                )
            ));
        }

        String casHash = sha256Hex(shapeSignature);
        SchemaMetadata metadata = new SchemaMetadata(schemaName, shapeSignature, casHash, declaredDomain);

        Optional<SchemaMetadata> existingOpt = indexRepositoryPort.findBySchemaName(schemaName);
        if (existingOpt.isPresent()) {
            SchemaMetadata existing = existingOpt.get();
            if (existing.casHash().equalsIgnoreCase(casHash)) {
                return new PublishResult.IdempotentCollision(metadata);
            }
            return new PublishResult.SchemaConflict(schemaName, existing.casHash(), casHash);
        }

        Optional<SchemaMetadata> existingByHash = indexRepositoryPort.findByCasHash(casHash);
        if (existingByHash.isPresent()) {
            return new PublishResult.AliasConflict(schemaName, existingByHash.get().schemaName(), casHash);
        }

        // Persist canonical textual .stvn_cas.stvn envelope so RelationalProjectionSweeper reconciles cleanly
        String envelopeText = StvnCasPackager.packageEnvelope(flattenerEntryName, casHash, sourceText);
        byte[] envelopeBytes = envelopeText.getBytes(StandardCharsets.UTF_8);

        try {
            casStoragePort.write(casHash, envelopeBytes);
        } catch (Exception e) {
            return new PublishResult.IndexingDeferred(metadata);
        }

        try {
            indexRepositoryPort.save(metadata, sourceText, document.defs());
            versionCatalogCache.put(metadata);
            return new PublishResult.Success(metadata, warnings);
        } catch (DuplicateIndexException e) {
            Optional<SchemaMetadata> concurrentOpt = indexRepositoryPort.findBySchemaName(schemaName);
            if (concurrentOpt.isPresent()) {
                if (concurrentOpt.get().casHash().equalsIgnoreCase(casHash)) {
                    return new PublishResult.IdempotentCollision(metadata);
                }
                return new PublishResult.SchemaConflict(schemaName, concurrentOpt.get().casHash(), casHash);
            }
            Optional<SchemaMetadata> hashOpt = indexRepositoryPort.findByCasHash(casHash);
            String existingName = hashOpt.map(SchemaMetadata::schemaName).orElse("unknown");
            return new PublishResult.AliasConflict(schemaName, existingName, casHash);
        } catch (Exception e) {
            return new PublishResult.IndexingDeferred(metadata);
        }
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

    /**
     * Returns {@code true} if the lowered definitions catalog contains any real
     * {@link StvnSchema.PoisonedSchema} node (excluding guarded recursive back-edge sentinels).
     *
     * @param catalog the lowered definitions catalog to inspect
     * @return {@code true} if a genuine poisoned schema node is present
     */
    public static boolean containsPoisonedSchema(StvnDefsCatalog catalog) {
        for (StvnSchema schema : catalog.nominalTypes().values()) {
            if (isPoisoned(schema)) {
                return true;
            }
        }
        return false;
    }

    private static final String RECURSIVE_BACK_EDGE_SENTINEL = "INTERNAL_RECURSIVE_NOMINAL_REF";

    private static boolean isPoisoned(StvnSchema schema) {
        return switch (schema) {
            case StvnSchema.PoisonedSchema p ->
                !RECURSIVE_BACK_EDGE_SENTINEL.equals(p.primaryDiagnosticCode())
                    && !"__RECURSIVE_BACK_EDGE__".equals(p.primaryDiagnosticCode());
            case StvnSchema.SeqSchema s -> isPoisoned(s.elementSchema());
            case StvnSchema.SetSchema s -> isPoisoned(s.elementSchema());
            case StvnSchema.OptionSchema o -> isPoisoned(o.valueSchema());
            case StvnSchema.MapSchema m -> isPoisoned(m.keySchema()) || isPoisoned(m.valueSchema());
            case StvnSchema.EitherSchema e -> isPoisoned(e.leftSchema()) || isPoisoned(e.rightSchema());
            case StvnSchema.TupleSchema t -> t.fieldSchemas().stream().anyMatch(SimpleSchemaRepositoryEngine::isPoisoned);
            case StvnSchema.UnionSchema u -> u.branchSchemas().stream().anyMatch(SimpleSchemaRepositoryEngine::isPoisoned);
            default -> false;
        };
    }

    private static String sha256Hex(String canonicalText) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(canonicalText.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashBytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm missing from environment", e);
        }
    }
}
