package org.stvnadore.repository.engine;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.domain.DuplicateIndexException;
import org.stvnadore.repository.domain.PublishRequest;
import org.stvnadore.repository.domain.PublishResult;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.FileSystemCasScanner;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.StvnCasPackager;
import org.stvnadore.repository.ports.CasDirectoryScannerPort;
import org.stvnadore.repository.ports.IndexRepositoryPort;
import org.stvnadore.repository.support.StvnBinaryTestFixtures;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RelationalProjectionSweeperTest {

    @TempDir
    Path tempCasRoot;

    private FileSystemCasStorage casStorage;
    private IndexRepositoryPort indexRepository;
    private CasDirectoryScannerPort scanner;
    private RelationalProjectionSweeper sweeper;

    @BeforeEach
    void setUp() {
        casStorage = new FileSystemCasStorage(tempCasRoot);
        indexRepository = mock(IndexRepositoryPort.class);
        scanner = mock(CasDirectoryScannerPort.class);
        sweeper = new RelationalProjectionSweeper(casStorage, indexRepository, scanner, tempCasRoot);
    }

    @Test
    void testSweeperSkipsAlreadyIndexed() {
        String hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        when(scanner.listAllCasHashes()).thenReturn(List.of(hash));
        when(indexRepository.existsByHash(hash)).thenReturn(true);

        sweeper.run();

        verify(indexRepository, never()).save(
            any(SchemaMetadata.class),
            anyString(),
            any(StvnDefsCatalog.class),
            anyString(),
            any(),
            anyString()
        );
    }

    @Test
    void testSweeperSuccessfullyReconcilesMissingWithSweeperRestoredAuditEvent()
            throws DuplicateIndexException, NoSuchAlgorithmException {
        String schemaName = "user_profile.test.stvn_d";
        String innerSourceText = """
            {
              :meta {
                #name "user_profile"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :UserId { #unsigned #size 64 } :Int
                :UserName { #minSize 1 } :String
              }
            }
            """;

        String shapeSig = StvnSchemaFlattener.flatten(Map.of(schemaName, innerSourceText), schemaName);
        byte[] hashBytes = MessageDigest.getInstance("SHA-256").digest(shapeSig.getBytes(StandardCharsets.UTF_8));
        String matchingHash = HexFormat.of().formatHex(hashBytes);

        String envelope = StvnCasPackager.packageEnvelope(schemaName, matchingHash, innerSourceText);
        casStorage.write(matchingHash, envelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(matchingHash));
        when(indexRepository.existsByHash(matchingHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository).save(
            argThat(metadata ->
                metadata.schemaName().equals(schemaName)
                    && metadata.casHash().equals(matchingHash)
                    && metadata.domain().equals("test")
                    && metadata.shapeSignature().contains(":defs")
            ),
            eq(innerSourceText.trim()),
            argThat(defs -> defs.findType(":UserId").isPresent() && defs.findType(":UserName").isPresent()),
            eq(IndexRepositoryPort.EVENT_SWEEPER_RESTORED),
            eq(Optional.empty()),
            eq("anonymous")
        );
    }

    @Test
    void testSweeperReconcilesBinaryPublishedSchemaWithoutFalseQuarantine() {
        String binaryName = "binary_order.commerce.stvn_bd";
        String canonicalDefsName = "binary_order.commerce.stvn_d";
        String innerSourceText = """
            {
              :meta {
                #name "binary_order"
                #domain "commerce"
                #kind #DEFS
              }
              :defs {
                :OrderId { #unsigned #size 64 } :Int
              }
            }
            """;
        byte[] binaryPayload = StvnBinaryTestFixtures.encodeSelfDescribingDefs(binaryName, innerSourceText);

        when(indexRepository.findBySchemaName(canonicalDefsName)).thenReturn(Optional.empty());
        when(indexRepository.findByCasHash(anyString())).thenReturn(Optional.empty());

        SimpleSchemaRepositoryEngine engine = new SimpleSchemaRepositoryEngine(
            casStorage,
            indexRepository,
            new ConcurrentHashMapCache()
        );
        PublishResult published = engine.publish(new PublishRequest(binaryName, binaryPayload));
        PublishResult.Success success = assertInstanceOf(PublishResult.Success.class, published);
        String casHash = success.metadata().casHash();

        reset(indexRepository);
        when(scanner.listAllCasHashes()).thenReturn(List.of(casHash));
        when(indexRepository.existsByHash(casHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository).save(
            argThat(meta -> meta.schemaName().equals(canonicalDefsName)
                && meta.casHash().equals(casHash)
                && meta.domain().equals("commerce")),
            eq(innerSourceText.trim()),
            argThat(defs -> defs.findType(":OrderId").isPresent()),
            eq(IndexRepositoryPort.EVENT_SWEEPER_RESTORED),
            eq(Optional.empty()),
            eq("anonymous")
        );

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(!Files.exists(quarantineDir) || isDirEmpty(quarantineDir),
            "Binary-published CAS envelope must reconcile cleanly without CORRUPT_ENVELOPE quarantine");
    }

    @Test
    void testSweeperWithRealScannerIgnoresSandboxSupersededShards() throws NoSuchAlgorithmException {
        String schemaName = "draft_order.commerce.stvn_d";
        String innerSourceText = """
            {
              :meta {
                #name "draft_order"
                #domain "commerce"
                #kind #DEFS
              }
              :defs {
                :OrderId :Int
              }
            }
            """;
        String shapeSig = StvnSchemaFlattener.flatten(Map.of(schemaName, innerSourceText), schemaName);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(shapeSig.getBytes(StandardCharsets.UTF_8)));
        casStorage.write(hash, StvnCasPackager.packageEnvelope(schemaName, hash, innerSourceText).getBytes(StandardCharsets.UTF_8));
        assertTrue(casStorage.archiveSuperseded(hash, "SANDBOX_REBIND"));

        RelationalProjectionSweeper realScannerSweeper = new RelationalProjectionSweeper(
            casStorage,
            indexRepository,
            new FileSystemCasScanner(tempCasRoot),
            tempCasRoot
        );
        realScannerSweeper.run();

        verify(indexRepository, never()).save(any(), anyString(), any(), anyString(), any(), anyString());
    }

    @Test
    void testSweeperQuarantinesEmptyPayload() throws IOException {
        String fakeHash = "00".repeat(32);
        casStorage.write(fakeHash, new byte[0]);

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(), anyString(), any(), anyString(), any(), anyString());
        assertQuarantinedReason("EMPTY_PAYLOAD");
    }

    @Test
    void testSweeperQuarantinesHashMismatch() throws IOException {
        String schemaName = "tampered_schema.test.stvn_d";
        String innerSourceText = """
            {
              :meta {
                #name "tampered_schema"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :UserId { #unsigned #size 64 } :Int
              }
            }
            """;
        String fakeHash = "11".repeat(32);

        String envelope = StvnCasPackager.packageEnvelope(schemaName, fakeHash, innerSourceText);
        casStorage.write(fakeHash, envelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(), anyString(), any(), anyString(), any(), anyString());
        assertQuarantinedReason("HASH_MISMATCH");
    }

    @Test
    void testSweeperQuarantinesCorruptEnvelope() throws IOException {
        String fakeHash = "22".repeat(32);
        casStorage.write(fakeHash, "this is not valid STVN syntax {{{".getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(), anyString(), any(), anyString(), any(), anyString());
        assertQuarantinedReason("CORRUPT_ENVELOPE");
    }

    @Test
    void testSweeperQuarantinesNonStvnCasOuterDomainAsCorruptEnvelope() throws IOException {
        String fakeHash = "23".repeat(32);
        String tag = "SHA256-" + fakeHash;
        String nonSystemDomainEnvelope = "{:meta{#name \"" + fakeHash + "\"#domain \"cas\"#kind #BODY}"
            + ":defs{:SchemaName :String :StvnDef{#preserveIndent #T}:String}"
            + ":type :Tuple(:SchemaName :StvnDef)"
            + ":body (\"user.test.stvn_d\" \"\"\"[" + tag + "]\n{:meta{#name \"user\"#domain \"test\"#kind #DEFS}:defs{:Id :Int}}\n[" + tag + "]\"\"\")}";

        casStorage.write(fakeHash, nonSystemDomainEnvelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(), anyString(), any(), anyString(), any(), anyString());
        assertQuarantinedReason("CORRUPT_ENVELOPE");
    }

    @Test
    void testSweeperQuarantinesNonStvnDFilename() throws IOException {
        String schemaName = "instance_payload.stvn";
        String innerSourceText = """
            {
              :meta {
                #name "instance_payload"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :UserId { #unsigned #size 64 } :Int
              }
            }
            """;
        String fakeHash = "33".repeat(32);
        String tag = "SHA256-" + fakeHash;
        String envelope = "{:meta{#name \"" + fakeHash + "\"#domain \"stvn_cas\"#kind #BODY}"
            + ":defs{:SchemaName :String :StvnDef{#preserveIndent #T}:String}"
            + ":type :Tuple(:SchemaName :StvnDef)"
            + ":body (\"" + schemaName + "\" \"\"\"[" + tag + "]\n"
            + innerSourceText + "\n"
            + "[" + tag + "]\"\"\")}";
        casStorage.write(fakeHash, envelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(), anyString(), any(), anyString(), any(), anyString());
        assertQuarantinedReason("INVALID_FILENAME_EXTENSION");
    }

    @Test
    void testSweeperQuarantinesIllegalIncludes() throws IOException {
        String schemaName = "illegal_include.test.stvn_d";
        String innerSourceText = """
            {
              :meta {
                #name "illegal_include"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :include [ "other.stvn_di" ]
                :UserId { #unsigned #size 64 } :Int
              }
            }
            """;
        String fakeHash = "44".repeat(32);
        casStorage.write(fakeHash, StvnCasPackager.packageEnvelope(schemaName, fakeHash, innerSourceText).getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(), anyString(), any(), anyString(), any(), anyString());
        assertQuarantinedReason("ILLEGAL_INCLUDES_IN_FLAT_SCHEMA");
    }

    @Test
    void testSweeperQuarantinesMalformedInnerStructure() throws IOException {
        String schemaName = "body_structure.test.stvn_d";
        String innerSourceText = """
            {
              :meta {
                #name "body_structure"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :UserId { #unsigned #size 64 } :Int
              }
              :type :UserId
              :body 100
            }
            """;
        String fakeHash = "55".repeat(32);
        casStorage.write(fakeHash, StvnCasPackager.packageEnvelope(schemaName, fakeHash, innerSourceText).getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(), anyString(), any(), anyString(), any(), anyString());
        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(Files.exists(quarantineDir));
        try (var stream = Files.list(quarantineDir)) {
            List<Path> files = stream.toList();
            assertEquals(1, files.size());
            String name = files.getFirst().getFileName().toString();
            assertTrue(name.contains("MALFORMED_INNER_STRUCTURE") || name.contains("INVALID_INNER_AST"));
        }
    }

    @Test
    void testSweeperQuarantinesEnvelopeWithTabAsInvalidInnerAst() throws IOException {
        String schemaName = "tabbed_schema.test.stvn_d";
        String innerSourceText = "{\n  :meta {\n    #name \"tabbed_schema\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n\t:defs {\n\t\t:UserId { #unsigned #size 64 } :Int\n\t}\n}";
        String fakeHash = "99".repeat(32);
        casStorage.write(fakeHash, StvnCasPackager.packageEnvelope(schemaName, fakeHash, innerSourceText).getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(), anyString(), any(), anyString(), any(), anyString());
        assertQuarantinedReason("INVALID_INNER_AST");
    }

    @Test
    void testSweeperReconcilesTemporalPrimitivesWithoutQuarantine() throws DuplicateIndexException, NoSuchAlgorithmException {
        String schemaName = "temporal_reconciliation.test.stvn_d";
        String innerSourceText = """
            {
              :meta {
                #name "temporal_reconciliation"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :Timestamp { #ms #minIncl 1000 #maxExcl 2000 } :TimeEpoch
                :EventTime { #offset #minIncl "2026-01-01T00:00:00Z" #maxExcl "2027-01-01T00:00:00Z" } :DateTime
              }
            }
            """;

        String shapeSig = StvnSchemaFlattener.flatten(Map.of(schemaName, innerSourceText), schemaName);
        String matchingHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(shapeSig.getBytes(StandardCharsets.UTF_8)));

        casStorage.write(matchingHash, StvnCasPackager.packageEnvelope(schemaName, matchingHash, innerSourceText).getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(matchingHash));
        when(indexRepository.existsByHash(matchingHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository).save(
            argThat(metadata ->
                metadata.schemaName().equals(schemaName)
                    && metadata.casHash().equals(matchingHash)
                    && metadata.domain().equals("test")
                    && metadata.shapeSignature().contains("{#ms #minIncl 1000 #maxExcl 2000}:TimeEpoch")
                    && metadata.shapeSignature().contains("{#offset #minIncl \"2026-01-01T00:00:00Z\" #maxExcl \"2027-01-01T00:00:00Z\"}:DateTime")
            ),
            eq(innerSourceText.trim()),
            any(StvnDefsCatalog.class),
            eq(IndexRepositoryPort.EVENT_SWEEPER_RESTORED),
            eq(Optional.empty()),
            eq("anonymous")
        );
    }

    @Test
    void testSweeperAcceptsEnvelopeWithW003WarningsWithoutQuarantine() throws NoSuchAlgorithmException {
        String schemaName = "tautological_sensor.test.stvn_d";
        String innerSourceText = """
            {
              :meta {
                #name "tautological_sensor"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :SensorReading { #unsigned #size 16 #minIncl 0 } :Int
              }
            }
            """;
        String shapeSignature = StvnSchemaFlattener.flatten(Map.of(schemaName, innerSourceText), schemaName);
        String expectedHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(shapeSignature.getBytes(StandardCharsets.UTF_8)));

        casStorage.write(expectedHash, StvnCasPackager.packageEnvelope(schemaName, expectedHash, innerSourceText).getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(expectedHash));
        when(indexRepository.existsByHash(expectedHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, times(1)).save(
            argThat(metadata -> metadata.schemaName().equals(schemaName)
                && metadata.casHash().equals(expectedHash)
                && !metadata.shapeSignature().contains("#minIncl 0")),
            eq(innerSourceText.trim()),
            any(StvnDefsCatalog.class),
            eq(IndexRepositoryPort.EVENT_SWEEPER_RESTORED),
            eq(Optional.empty()),
            eq("anonymous")
        );

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(!Files.exists(quarantineDir) || isDirEmpty(quarantineDir));
    }

    private void assertQuarantinedReason(String expectedReason) throws IOException {
        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(Files.exists(quarantineDir));
        try (var stream = Files.list(quarantineDir)) {
            List<Path> files = stream.toList();
            assertEquals(1, files.size());
            assertTrue(files.getFirst().getFileName().toString().contains(expectedReason));
        }
    }

    private static boolean isDirEmpty(Path path) {
        try (var stream = Files.list(path)) {
            return stream.findAny().isEmpty();
        } catch (IOException e) {
            return true;
        }
    }
}
