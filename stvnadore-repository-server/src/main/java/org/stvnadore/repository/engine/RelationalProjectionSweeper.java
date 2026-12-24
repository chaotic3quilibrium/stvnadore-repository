package org.stvnadore.repository.engine;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnDiagnostic;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnDocumentKind;
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.core.validation.CatalogValidationOutcome;
import org.stvnadore.core.validation.DiagnosticBag;
import org.stvnadore.core.validation.StvnCatalogSchemaValidator;
import org.stvnadore.repository.domain.AuthPrincipal;
import org.stvnadore.repository.domain.DuplicateIndexException;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.infrastructure.StvnCasPackager;
import org.stvnadore.repository.ports.CasDirectoryScannerPort;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.ports.IndexRepositoryPort;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Background sweeper reconciling physical 2/64 CAS {@code <hash_64>.stvn_cas.stvn} shards with the
 * relational catalog index.
 * <p>
 * Unpacks outer CAS envelopes under {@link StvnParserConfig#SYSTEM_DEFAULT}, delegates inner schema
 * verification to {@link StvnCatalogSchemaValidator#validateForRepository(String, String)}, records
 * {@code SWEEPER_RESTORED} audit attribution on valid unindexed shards, and quarantines corrupted
 * shards inside {@code .quarantine/}.
 *
 * @since 2.0.0
 */
public class RelationalProjectionSweeper implements Runnable {

    private static final Logger logger = LoggerFactory.getLogger(RelationalProjectionSweeper.class);
    private static final String CAS_ENVELOPE_SUFFIX = ".stvn_cas.stvn";
    private static final String SYSTEM_CAS_DOMAIN = StvnCasPackager.SYSTEM_CAS_DOMAIN;

    private final CasStoragePort casStorage;
    private final IndexRepositoryPort indexRepository;
    private final CasDirectoryScannerPort scanner;
    private final Path casRoot;

    /**
     * Constructs a {@link RelationalProjectionSweeper} rooted at {@code casRoot}.
     *
     * @param casStorage      physical CAS storage port
     * @param indexRepository relational catalog index port
     * @param scanner         active 2/64 CAS directory scanner port
     * @param casRoot         root filesystem directory of the CAS store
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

        logger.info("Discovered {} active CAS files to sweep.", hashes.size());

        for (String casHash : hashes) {
            try {
                if (indexRepository.existsByHash(casHash)) {
                    continue;
                }

                logger.info("CAS hash {} is missing from index. Restoring projection...", casHash);

                Optional<byte[]> envelopeOpt = casStorage.read(casHash);
                if (envelopeOpt.isEmpty() || envelopeOpt.get().length == 0) {
                    quarantine(casHash, "EMPTY_PAYLOAD");
                    continue;
                }

                String envelopeText = new String(envelopeOpt.get(), StandardCharsets.UTF_8);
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
                    || doc.meta().get().kind().filter(k -> k == StvnDocumentKind.BODY).isEmpty()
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

                if (!(tuple.elements().get(0) instanceof StvnValue.StvnString nameVal)
                    || !(tuple.elements().get(1) instanceof StvnValue.StvnString sourceVal)) {
                    quarantine(casHash, "INVALID_TUPLE_ELEMENTS");
                    continue;
                }

                String schemaName = nameVal.value();
                String innerSourceText = sourceVal.value().trim();

                if (!schemaName.endsWith(StvnVocabulary.EXT_STVN_D)) {
                    logger.error("CAS schema filename does not end with .stvn_d: {}", schemaName);
                    quarantine(casHash, "INVALID_FILENAME_EXTENSION");
                    continue;
                }

                CatalogValidationOutcome validation = StvnCatalogSchemaValidator.validateForRepository(
                    innerSourceText,
                    schemaName
                );
                if (validation instanceof CatalogValidationOutcome.Rejected rejected) {
                    String reason = classifyQuarantineReason(rejected.errors());
                    logger.error(
                        "Inner CAS schema {} failed Gate 1/2 verification ({}): {}",
                        schemaName,
                        reason,
                        rejected.errors()
                    );
                    quarantine(casHash, reason);
                    continue;
                }

                CatalogValidationOutcome.Valid valid = (CatalogValidationOutcome.Valid) validation;
                if (!valid.casHash().equalsIgnoreCase(casHash)) {
                    logger.error(
                        "Cryptographic mismatch detected for schema {}! File hash: {}, Computed hash: {}",
                        schemaName,
                        casHash,
                        valid.casHash()
                    );
                    quarantine(casHash, "HASH_MISMATCH");
                    continue;
                }

                SchemaMetadata metadata = new SchemaMetadata(
                    valid.canonicalSchemaName(),
                    valid.canonicalFlattened(),
                    casHash.toLowerCase(Locale.ROOT),
                    valid.domain()
                );
                indexRepository.save(
                    metadata,
                    innerSourceText,
                    valid.document().defs(),
                    IndexRepositoryPort.EVENT_SWEEPER_RESTORED,
                    Optional.empty(),
                    AuthPrincipal.ANONYMOUS.principalId()
                );
                logger.info("Restored relational projection for schema: {} (hash: {})", metadata.schemaName(), casHash);
            } catch (DuplicateIndexException e) {
                logger.warn(
                    "Duplicate database index detected for CAS hash {} during reconciliation; quarantining conflicting shard.",
                    casHash,
                    e
                );
                quarantine(casHash, "DUPLICATE_INDEX_CONFLICT");
            } catch (Exception e) {
                logger.error("Error reconciling CAS hash {} into relational index", casHash, e);
            }
        }

        logger.info("CAS-to-Relational catalog projection sweep finished.");
    }

    private static String classifyQuarantineReason(List<StvnDiagnostic> errors) {
        boolean hasIllegalInclude = errors.stream()
            .anyMatch(d -> d.symbolicId()
                .filter(DiagnosticBag.ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT::equals)
                .isPresent());
        if (hasIllegalInclude) {
            return "ILLEGAL_INCLUDES_IN_FLAT_SCHEMA";
        }

        boolean hasIdentityMismatch = errors.stream()
            .anyMatch(d -> d.symbolicId()
                .filter(id -> StvnCatalogSchemaValidator.ERR_SCHEMA_IDENTITY_MISMATCH.equals(id)
                    || StvnCatalogSchemaValidator.ERR_DOCUMENT_DOMAIN_MISMATCH.equals(id))
                .isPresent());
        if (hasIdentityMismatch) {
            return "IDENTITY_MISMATCH";
        }

        boolean hasSectionMismatch = errors.stream()
            .anyMatch(d -> d.symbolicId().filter(DiagnosticBag.ERR_DOCUMENT_KIND_MISMATCH::equals).isPresent()
                && (d.message().contains(StvnVocabulary.KEYWORD_TYPE)
                    || d.message().contains(StvnVocabulary.KEYWORD_BODY)
                    || d.message().contains(StvnVocabulary.KEYWORD_DEFS)));
        if (hasSectionMismatch) {
            return "MALFORMED_INNER_STRUCTURE";
        }

        boolean hasKindMismatch = errors.stream()
            .anyMatch(d -> d.symbolicId().filter(DiagnosticBag.ERR_DOCUMENT_KIND_MISMATCH::equals).isPresent());
        if (hasKindMismatch) {
            return "IDENTITY_MISMATCH";
        }

        return "INVALID_INNER_AST";
    }

    private void quarantine(String casHash, String failureReason) {
        String normalized = casHash.toLowerCase(Locale.ROOT);
        String prefix = normalized.substring(0, 2);
        Path sourceFile = casRoot.resolve(prefix).resolve(normalized + CAS_ENVELOPE_SUFFIX);
        Path quarantineDir = casRoot.resolve(".quarantine");
        long timestamp = System.currentTimeMillis();
        String quarantineFilename = normalized + CAS_ENVELOPE_SUFFIX + "." + timestamp + "." + failureReason + ".quarantine";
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
