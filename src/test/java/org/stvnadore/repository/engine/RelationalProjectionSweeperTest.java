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

public class RelationalProjectionSweeperTest {

    @TempDir
    Path tempCasRoot;

    private FileSystemCasStorage casStorage;
    private IndexRepositoryPort indexRepository;
    private CasDirectoryScannerPort scanner;
    private RelationalProjectionSweeper sweeper;

    @BeforeEach
    public void setUp() {
        casStorage = new FileSystemCasStorage(tempCasRoot);
        indexRepository = mock(IndexRepositoryPort.class);
        scanner = mock(CasDirectoryScannerPort.class);
        sweeper = new RelationalProjectionSweeper(casStorage, indexRepository, scanner, tempCasRoot);
    }

    @Test
    public void testSweeperSkipsAlreadyIndexed() {
        String hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        when(scanner.listAllCasHashes()).thenReturn(List.of(hash));
        when(indexRepository.existsByHash(hash)).thenReturn(true);

        sweeper.run();

        verify(indexRepository, never()).save(any(SchemaMetadata.class), anyString(), any(StvnDefsCatalog.class));
    }

    @Test
    public void testSweeperSuccessfullyReconcilesMissing() throws DuplicateIndexException, NoSuchAlgorithmException {
        String schemaName = "user_profile.stvn_d";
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
                metadata.schemaName().equals(schemaName) &&
                metadata.casHash().equals(matchingHash) &&
                metadata.domain().equals("test") &&
                metadata.shapeSignature().contains(":defs")
            ),
            eq(innerSourceText.trim()),
            argThat(defs -> defs.findType(":UserId").isPresent() && defs.findType(":UserName").isPresent())
        );
    }

    @Test
    public void testSweeperReconcilesBinaryPublishedSchemaWithoutFalseQuarantine() {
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

        when(indexRepository.findBySchemaName(binaryName)).thenReturn(Optional.empty());
        when(indexRepository.findByCasHash(anyString())).thenReturn(Optional.empty());

        SimpleSchemaRepositoryEngine engine = new SimpleSchemaRepositoryEngine(
            casStorage,
            indexRepository,
            new ConcurrentHashMapCache()
        );
        PublishResult published = engine.publish(new PublishRequest(binaryName, null, binaryPayload));
        PublishResult.Success success = assertInstanceOf(PublishResult.Success.class, published);
        String casHash = success.metadata().casHash();

        // Simulate missing relational catalog entry and run sweeper over CAS file written by publishBinary
        reset(indexRepository);
        when(scanner.listAllCasHashes()).thenReturn(List.of(casHash));
        when(indexRepository.existsByHash(casHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository).save(
            argThat(meta -> meta.schemaName().equals(canonicalDefsName)
                && meta.casHash().equals(casHash)
                && meta.domain().equals("commerce")),
            eq(innerSourceText.trim()),
            argThat(defs -> defs.findType(":OrderId").isPresent())
        );

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(!Files.exists(quarantineDir) || isDirEmpty(quarantineDir),
            "Binary-published CAS envelope must reconcile cleanly without CORRUPT_ENVELOPE quarantine");
    }

    @Test
    public void testSweeperQuarantinesEmptyPayload() throws IOException {
        String fakeHash = "0000000000000000000000000000000000000000000000000000000000000000";
        casStorage.write(fakeHash, new byte[0]);

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(SchemaMetadata.class), anyString(), any(StvnDefsCatalog.class));
        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(Files.exists(quarantineDir));
        try (var stream = Files.list(quarantineDir)) {
            List<Path> files = stream.toList();
            assertEquals(1, files.size());
            assertTrue(files.getFirst().getFileName().toString().contains("EMPTY_PAYLOAD"));
        }
    }

    @Test
    public void testSweeperQuarantinesHashMismatch() throws IOException {
        String schemaName = "tampered_schema.stvn_d";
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
        String fakeHash = "1111111111111111111111111111111111111111111111111111111111111111";

        String envelope = StvnCasPackager.packageEnvelope(schemaName, fakeHash, innerSourceText);
        casStorage.write(fakeHash, envelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(SchemaMetadata.class), anyString(), any(StvnDefsCatalog.class));

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(Files.exists(quarantineDir));
        try (var stream = Files.list(quarantineDir)) {
            List<Path> files = stream.toList();
            assertEquals(1, files.size());
            assertTrue(files.getFirst().getFileName().toString().contains("HASH_MISMATCH"));
        }
    }

    @Test
    public void testSweeperQuarantinesCorruptEnvelope() throws IOException {
        String fakeHash = "2222222222222222222222222222222222222222222222222222222222222222";
        String brokenEnvelope = "this is not valid STVN syntax {{{";

        casStorage.write(fakeHash, brokenEnvelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(SchemaMetadata.class), anyString(), any(StvnDefsCatalog.class));

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(Files.exists(quarantineDir));
        try (var stream = Files.list(quarantineDir)) {
            List<Path> files = stream.toList();
            assertEquals(1, files.size());
            assertTrue(files.getFirst().getFileName().toString().contains("CORRUPT_ENVELOPE"));
        }
    }

    @Test
    public void testSweeperQuarantinesNonStvnCasOuterDomainAsCorruptEnvelope() throws IOException {
        String fakeHash = "2323232323232323232323232323232323232323232323232323232323232323";
        String tag = "SHA256-" + fakeHash;
        String nonSystemDomainEnvelope = "{:meta{#name \"" + fakeHash + "\"#domain \"cas\"#kind #BODY}" +
            ":defs{:SchemaName :String :StvnDef{#preserveIndent #T}:String}" +
            ":type :Tuple(:SchemaName :StvnDef)" +
            ":body (\"user.stvn_d\" \"\"\"[" + tag + "]\n{:meta{#name \"user\"#domain \"test\"#kind #DEFS}:defs{:Id :Int}}\n[" + tag + "]\"\"\")}";

        casStorage.write(fakeHash, nonSystemDomainEnvelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(SchemaMetadata.class), anyString(), any(StvnDefsCatalog.class));
        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(Files.exists(quarantineDir));
        try (var stream = Files.list(quarantineDir)) {
            List<Path> files = stream.toList();
            assertEquals(1, files.size());
            assertTrue(files.getFirst().getFileName().toString().contains("CORRUPT_ENVELOPE"));
        }
    }

    @Test
    public void testSweeperQuarantinesNonStvnDFilename() throws IOException {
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
        String fakeHash = "3333333333333333333333333333333333333333333333333333333333333333";

        String tag = "SHA256-" + fakeHash;
        String envelope = "{:meta{#name \"" + fakeHash + "\"#domain \"stvn_cas\"#kind #BODY}" +
               ":defs{:SchemaName :String :StvnDef{#preserveIndent #T}:String}" +
               ":type :Tuple(:SchemaName :StvnDef)" +
               ":body (\"" + schemaName + "\" \"\"\"[" + tag + "]\n" +
               innerSourceText + "\n" +
               "[" + tag + "]\"\"\")}";
        casStorage.write(fakeHash, envelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(SchemaMetadata.class), anyString(), any(StvnDefsCatalog.class));

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(Files.exists(quarantineDir));
        try (var stream = Files.list(quarantineDir)) {
            List<Path> files = stream.toList();
            assertEquals(1, files.size());
            assertTrue(files.getFirst().getFileName().toString().contains("INVALID_FILENAME_EXTENSION"));
        }
    }

    @Test
    public void testSweeperQuarantinesIllegalIncludes() throws IOException {
        String schemaName = "illegal_include.stvn_d";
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
        String fakeHash = "4444444444444444444444444444444444444444444444444444444444444444";

        String envelope = StvnCasPackager.packageEnvelope(schemaName, fakeHash, innerSourceText);
        casStorage.write(fakeHash, envelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(SchemaMetadata.class), anyString(), any(StvnDefsCatalog.class));

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(Files.exists(quarantineDir));
        try (var stream = Files.list(quarantineDir)) {
            List<Path> files = stream.toList();
            assertEquals(1, files.size());
            assertTrue(files.getFirst().getFileName().toString().contains("ILLEGAL_INCLUDES_IN_FLAT_SCHEMA"));
        }
    }

    @Test
    public void testSweeperQuarantinesMalformedInnerStructure() throws IOException {
        String schemaName = "body_structure.stvn_d";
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
        String fakeHash = "5555555555555555555555555555555555555555555555555555555555555555";

        String envelope = StvnCasPackager.packageEnvelope(schemaName, fakeHash, innerSourceText);
        casStorage.write(fakeHash, envelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(SchemaMetadata.class), anyString(), any(StvnDefsCatalog.class));

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(Files.exists(quarantineDir));
        try (var stream = Files.list(quarantineDir)) {
            List<Path> files = stream.toList();
            assertEquals(1, files.size());
            assertTrue(files.getFirst().getFileName().toString().contains("MALFORMED_INNER_STRUCTURE")
                || files.getFirst().getFileName().toString().contains("INVALID_INNER_AST"));
        }
    }

    @Test
    public void testSweeperQuarantinesEnvelopeWithTabAsInvalidInnerAst() throws IOException {
        String schemaName = "tabbed_schema.stvn_d";
        String innerSourceText = "{\n  :meta {\n    #name \"tabbed_schema\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n\t:defs {\n\t\t:UserId { #unsigned #size 64 } :Int\n\t}\n}";
        String fakeHash = "9999999999999999999999999999999999999999999999999999999999999999";

        String envelope = StvnCasPackager.packageEnvelope(schemaName, fakeHash, innerSourceText);
        casStorage.write(fakeHash, envelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(fakeHash));
        when(indexRepository.existsByHash(fakeHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, never()).save(any(SchemaMetadata.class), anyString(), any(StvnDefsCatalog.class));
        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(Files.exists(quarantineDir));
        try (var stream = Files.list(quarantineDir)) {
            Path quarantinedFile = stream.findFirst().orElseThrow();
            assertTrue(quarantinedFile.toString().contains("INVALID_INNER_AST"),
                "Quarantine tag must report INVALID_INNER_AST on raw tab characters");
        }
    }

    @Test
    public void testSweeperReconcilesTemporalPrimitivesWithoutQuarantine() throws DuplicateIndexException, NoSuchAlgorithmException {
        String schemaName = "temporal_reconciliation.stvn_d";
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
        byte[] hashBytes = MessageDigest.getInstance("SHA-256").digest(shapeSig.getBytes(StandardCharsets.UTF_8));
        String matchingHash = HexFormat.of().formatHex(hashBytes);

        String envelope = StvnCasPackager.packageEnvelope(schemaName, matchingHash, innerSourceText);
        casStorage.write(matchingHash, envelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(matchingHash));
        when(indexRepository.existsByHash(matchingHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository).save(
            argThat(metadata ->
                metadata.schemaName().equals(schemaName) &&
                metadata.casHash().equals(matchingHash) &&
                metadata.domain().equals("test") &&
                metadata.shapeSignature().contains("{#ms #minIncl 1000 #maxExcl 2000}:TimeEpoch") &&
                metadata.shapeSignature().contains("{#offset #minIncl \"2026-01-01T00:00:00Z\" #maxExcl \"2027-01-01T00:00:00Z\"}:DateTime")
            ),
            eq(innerSourceText.trim()),
            any(StvnDefsCatalog.class)
        );

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(!Files.exists(quarantineDir) || isDirEmpty(quarantineDir),
            "Temporal schema must reconcile without false-positive quarantines");
    }

    @Test
    public void testSweeperReconcilesEnvelopeWithStvnCasSystemDomain() throws NoSuchAlgorithmException {
        String schemaName = "sys_profile.stvn_d";
        String innerSourceText = """
            {
              :meta {
                #name "sys_profile"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :UserId { #unsigned #size 64 } :Int
              }
            }
            """;

        String shapeSig = StvnSchemaFlattener.flatten(Map.of(schemaName, innerSourceText), schemaName);
        byte[] hashBytes = MessageDigest.getInstance("SHA-256").digest(shapeSig.getBytes(StandardCharsets.UTF_8));
        String matchingHash = HexFormat.of().formatHex(hashBytes);

        String tag = "SHA256-" + matchingHash;
        String systemEnvelope = "{:meta{#name \"" + matchingHash + "\"#domain \"stvn_cas\"#kind #BODY}" +
            StvnVocabulary.KEYWORD_DEFS + "{:SchemaName " + StvnVocabulary.TYPE_STRING + " " +
            ":StvnDef{" + StvnVocabulary.FACET_KW_PRESERVE_INDENT + " " + StvnVocabulary.VAL_TRUE_SHORT + "}" + StvnVocabulary.TYPE_STRING + "}" +
            StvnVocabulary.KEYWORD_TYPE + " " + StvnVocabulary.TYPE_TUPLE + "(:SchemaName :StvnDef)" +
            StvnVocabulary.KEYWORD_BODY + " (\"" + schemaName + "\" \"\"\"[" + tag + "]\n" +
            innerSourceText + "\n" +
            "[" + tag + "]\"\"\")}";

        casStorage.write(matchingHash, systemEnvelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(matchingHash));
        when(indexRepository.existsByHash(matchingHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository).save(
            argThat(metadata ->
                metadata.schemaName().equals(schemaName) &&
                metadata.casHash().equals(matchingHash) &&
                metadata.domain().equals("test")
            ),
            eq(innerSourceText.trim()),
            any(StvnDefsCatalog.class)
        );

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(!Files.exists(quarantineDir) || isDirEmpty(quarantineDir),
            "System domain envelope must reconcile without quarantine");
    }

    @Test
    public void testSweeperAcceptsEnvelopeWithW003WarningsWithoutQuarantine() throws NoSuchAlgorithmException {
        String schemaName = "tautological_sensor.stvn_d";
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
        byte[] hashBytes = MessageDigest.getInstance("SHA-256").digest(shapeSignature.getBytes(StandardCharsets.UTF_8));
        String expectedHash = HexFormat.of().formatHex(hashBytes);

        String envelope = StvnCasPackager.packageEnvelope(schemaName, expectedHash, innerSourceText);
        casStorage.write(expectedHash, envelope.getBytes(StandardCharsets.UTF_8));

        when(scanner.listAllCasHashes()).thenReturn(List.of(expectedHash));
        when(indexRepository.existsByHash(expectedHash)).thenReturn(false);

        sweeper.run();

        verify(indexRepository, times(1)).save(
            argThat(metadata -> metadata.schemaName().equals(schemaName)
                && metadata.casHash().equals(expectedHash)
                && !metadata.shapeSignature().contains("#minIncl 0")),
            eq(innerSourceText.trim()),
            any(StvnDefsCatalog.class)
        );

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(!Files.exists(quarantineDir) || isDirEmpty(quarantineDir),
            "Envelope with W003 warning must not be quarantined");
    }

    private static boolean isDirEmpty(Path path) {
        try (var stream = Files.list(path)) {
            return stream.findAny().isEmpty();
        } catch (IOException e) {
            return true;
        }
    }
}
