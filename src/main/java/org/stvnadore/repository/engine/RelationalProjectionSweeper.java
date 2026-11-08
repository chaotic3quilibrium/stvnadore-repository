package org.stvnadore.repository.engine;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnDocumentKind;
import org.stvnadore.core.ir.StvnDocumentMeta;
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.domain.CompileDiagnostic;
import org.stvnadore.repository.domain.DuplicateIndexException;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.ports.CasDirectoryScannerPort;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.ports.IndexRepositoryPort;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Background sweeper that reconciles physical 2/64 CAS envelope files with the relational catalog index.
 * Re-verifies pure-IR structural invariants and SHA-256 preimage hashes with zero ANTLR CST coupling,
 * relocating invalid or tampered files to {@code .quarantine/}.
 */
public class RelationalProjectionSweeper implements Runnable {
    private static final Logger logger = LoggerFactory.getLogger(RelationalProjectionSweeper.class);
    private static final String CAS_ENVELOPE_SUFFIX = ".stvn_cas.stvn";
    private static final String SYSTEM_CAS_DOMAIN = "stvn_cas";

    private final CasStoragePort casStorage;
    private final IndexRepositoryPort indexRepository;
    private final CasDirectoryScannerPort scanner;
    private final Path casRoot;

    /**
     * Constructs a {@link RelationalProjectionSweeper} with explicit root directory path.
     *
     * @param casStorage      the CAS storage port
     * @param indexRepository the relational index repository port
     * @param scanner         the CAS directory scanner port
     * @param casRoot         the root filesystem directory of the CAS store
     */
    public RelationalProjectionSweeper(
            CasStoragePort casStorage,
            IndexRepositoryPort indexRepository,
            CasDirectoryScannerPort scanner,
            Path casRoot
    ) {
        this.casStorage = casStorage;
        this.indexRepository = indexRepository;
        this.scanner = scanner;
        this.casRoot = casRoot;
    }

    @Override
    public void run() {
        logger.info("Starting CAS-to-Relational catalog projection sweep...");
        List<String> hashes;
        try {
            hashes = scanner.listAllCasHashes();
        } catch (Exception e) {
            logger.error("Failed to list CAS hashes. Aborting sweep.", e);
            return;
        }

        logger.info("Discovered {} CAS files to sweep.", hashes.size());

        for (String casHash : hashes) {
            try {
                if (indexRepository.existsByHash(casHash)) {
                    continue;
                }

                logger.info("CAS hash {} is missing from index. Restoring projection...", casHash);

                byte[] envelopeBytes = casStorage.read(casHash);
                if (envelopeBytes == null || envelopeBytes.length == 0) {
                    quarantine(casHash, "EMPTY_PAYLOAD");
                    continue;
                }

                String envelopeText = new String(envelopeBytes, StandardCharsets.UTF_8);

                StvnCompilationResult<StvnDocument> envelopeResult = StvnCompiler.compile(
                    envelopeText,
                    casHash + CAS_ENVELOPE_SUFFIX,
                    StvnParserConfig.SYSTEM_DEFAULT
                );
                if (envelopeResult.hasErrors() || envelopeResult.document().isEmpty()) {
                    quarantine(casHash, "CORRUPT_ENVELOPE");
                    continue;
                }

                StvnDocument doc = envelopeResult.document().get();
                if (doc.meta().isEmpty()
                    || !SYSTEM_CAS_DOMAIN.equals(doc.meta().get().domain().orElse(""))
                    || doc.meta().get().kind().orElse(null) != StvnDocumentKind.BODY
                    || !casHash.equalsIgnoreCase(doc.meta().get().name().orElse(""))
                    || doc.payload().isEmpty()) {
                    quarantine(casHash, "CORRUPT_ENVELOPE");
                    continue;
                }

                StvnValue value = doc.payload().get();
                if (!(value instanceof StvnValue.StvnTuple tuple) || tuple.elements().size() != 2) {
                    quarantine(casHash, "INVALID_TUPLE_FORMAT");
                    continue;
                }

                if (!(tuple.elements().get(0) instanceof StvnValue.StvnString nameVal) ||
                    !(tuple.elements().get(1) instanceof StvnValue.StvnString sourceVal)) {
                    quarantine(casHash, "INVALID_TUPLE_ELEMENTS");
                    continue;
                }

                String schemaName = nameVal.value();
                String innerSourceText = sourceVal.value().trim();

                // Gate 1 (Filename Hygiene): Embedded schema filename must end with .stvn_d
                if (!schemaName.endsWith(".stvn_d")) {
                    logger.error("CAS schema filename does not end with .stvn_d: {}", schemaName);
                    quarantine(casHash, "INVALID_FILENAME_EXTENSION");
                    continue;
                }

                // Pure-IR Compilation Gate: Accumulate all syntax and semantic diagnostics via DEFAULT
                StvnCompilationResult<StvnDocument> innerResult = StvnCompiler.compile(
                    innerSourceText,
                    schemaName,
                    StvnParserConfig.DEFAULT
                );
                if (innerResult.hasErrors()) {
                    boolean isIllegalInclude = innerResult.diagnostics().stream()
                        .anyMatch(d -> d.symbolicId().filter("ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT"::equals).isPresent());
                    boolean isSectionMismatch = innerResult.diagnostics().stream()
                        .anyMatch(d -> d.symbolicId().filter("ERR_DOCUMENT_KIND_MISMATCH"::equals).isPresent()
                            && (d.message().contains(StvnVocabulary.KEYWORD_TYPE) || d.message().contains(StvnVocabulary.KEYWORD_BODY)));
                    List<CompileDiagnostic> sanitizedDiagnostics = innerResult.diagnostics().stream()
                        .map(CompileDiagnostic::from)
                        .toList();
                    if (isIllegalInclude) {
                        logger.error("Inner schema contains illegal " + StvnVocabulary.KEYWORD_INCLUDE + " directive: {}", schemaName);
                        quarantine(casHash, "ILLEGAL_INCLUDES_IN_FLAT_SCHEMA");
                    } else if (isSectionMismatch) {
                        logger.error("Inner schema contains prohibited top-level section for {}: {}", schemaName, sanitizedDiagnostics);
                        quarantine(casHash, "MALFORMED_INNER_STRUCTURE");
                    } else {
                        logger.error("Inner schema compilation diagnostics detected for {}: {}", schemaName, sanitizedDiagnostics);
                        quarantine(casHash, "INVALID_INNER_AST");
                    }
                    continue;
                }

                StvnDocument innerDoc = innerResult.document().orElse(null);
                if (innerDoc == null || innerDoc.meta().isEmpty()) {
                    quarantine(casHash, "IDENTITY_MISMATCH");
                    continue;
                }
                boolean hasNameWarning = innerResult.diagnostics().stream()
                    .anyMatch(d -> d.symbolicId().filter("WARN_DOCUMENT_NAME_MISMATCH"::equals).isPresent());
                StvnDocumentMeta innerMeta = innerDoc.meta().get();
                if (innerMeta.name().isEmpty() || innerMeta.domain().isEmpty() ||
                    innerMeta.kind().isEmpty() || innerMeta.kind().get() != StvnDocumentKind.DEFS || hasNameWarning) {
                    quarantine(casHash, "IDENTITY_MISMATCH");
                    continue;
                }
                String domain = innerMeta.domain().get();

                // Gate 2 (Pure-IR Structure Invariant): Document must declare strictly :defs without :type, :body, or :include
                if (!innerDoc.hasDefsSection() || innerDoc.hasRootType() || innerDoc.hasPayload()) {
                    logger.error("Inner schema violated pure-IR structure invariant for {}: must contain strictly " + StvnVocabulary.KEYWORD_DEFS, schemaName);
                    quarantine(casHash, "MALFORMED_INNER_STRUCTURE");
                    continue;
                }
                if (innerDoc.hasIncludes()) {
                    logger.error("Inner schema contains illegal " + StvnVocabulary.KEYWORD_INCLUDE + " directive: {}", schemaName);
                    quarantine(casHash, "ILLEGAL_INCLUDES_IN_FLAT_SCHEMA");
                    continue;
                }
                if (SimpleSchemaRepositoryEngine.containsPoisonedSchema(innerDoc.defs())) {
                    logger.error("Inner schema contains unrecovered PoisonedSchema nodes for {}", schemaName);
                    quarantine(casHash, "INVALID_INNER_AST");
                    continue;
                }

                // Derive structural shape signature (resolving :package enclosures and applying #strip)
                String shapeSignature;
                try {
                    shapeSignature = StvnSchemaFlattener.flatten(Map.of(schemaName, innerSourceText), schemaName);
                } catch (Exception e) {
                    logger.error("Flattening failed for schema {}", schemaName, e);
                    quarantine(casHash, "FLATTENING_ERROR");
                    continue;
                }

                // Recalculate SHA-256 CAS hash from canonical flattened shape signature
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] calculatedHashBytes = digest.digest(shapeSignature.getBytes(StandardCharsets.UTF_8));
                String calculatedHash = HexFormat.of().formatHex(calculatedHashBytes);

                if (!calculatedHash.equalsIgnoreCase(casHash)) {
                    logger.error("Cryptographic mismatch detected for schema {}! File hash: {}, Computed hash: {}",
                            schemaName, casHash, calculatedHash);
                    quarantine(casHash, "HASH_MISMATCH");
                    continue;
                }

                // Save to relational catalog with original source text and pure-IR definitions catalog
                SchemaMetadata metadata = new SchemaMetadata(schemaName, shapeSignature, casHash, domain);
                indexRepository.save(metadata, innerSourceText, innerDoc.defs());
                logger.info("Successfully recovered projection for schema: {} (hash: {})", schemaName, casHash);

            } catch (DuplicateIndexException e) {
                logger.warn("Duplicate database index detected for CAS hash: {} during reconciliation. Skipping.", casHash, e);
            } catch (Exception e) {
                logger.error("Error reconciling CAS hash: {} into relational index", casHash, e);
            }
        }

        logger.info("CAS-to-Relational catalog projection sweep finished.");
    }

    private void quarantine(String casHash, String failureReason) {
        String normalized = casHash.toLowerCase(Locale.ROOT);
        String prefix = normalized.substring(0, 2);
        Path sourceFile = casRoot.resolve(prefix).resolve(normalized + CAS_ENVELOPE_SUFFIX);
        Path quarantineDir = casRoot.resolve(".quarantine");
        long timestamp = System.currentTimeMillis();
        String originalFilename = normalized + CAS_ENVELOPE_SUFFIX;
        String quarantineFilename = originalFilename + "." + timestamp + "." + failureReason + ".quarantine";
        Path targetFile = quarantineDir.resolve(quarantineFilename);

        try {
            Files.createDirectories(quarantineDir);
            if (Files.exists(sourceFile)) {
                try {
                    Files.move(sourceFile, targetFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(sourceFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
                }
                logger.warn("Quarantined corrupt CAS file {} -> {}", sourceFile, targetFile);
            }
        } catch (IOException e) {
            logger.error("Failed to relocate corrupt CAS file {} to quarantine directory {}", sourceFile, targetFile, e);
        }
    }
}
