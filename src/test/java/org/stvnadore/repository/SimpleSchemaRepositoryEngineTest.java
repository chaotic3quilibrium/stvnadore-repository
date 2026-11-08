package org.stvnadore.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.binary.StvnBinaryEncoder;
import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnDocumentKind;
import org.stvnadore.core.ir.StvnDocumentMeta;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.printer.StvnSourceFormatter;
import org.stvnadore.repository.domain.CompileDiagnostic;
import org.stvnadore.repository.domain.DuplicateIndexException;
import org.stvnadore.repository.domain.PublishRequest;
import org.stvnadore.repository.domain.PublishResult;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.ports.IndexRepositoryPort;
import org.stvnadore.repository.ports.VersionCatalogCache;
import org.stvnadore.repository.support.StvnBinaryTestFixtures;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

public class SimpleSchemaRepositoryEngineTest {

    private CasStoragePort casStoragePort;
    private IndexRepositoryPort indexRepositoryPort;
    private VersionCatalogCache versionCatalogCache;
    private SimpleSchemaRepositoryEngine engine;

    @BeforeEach
    public void setUp() {
        casStoragePort = mock(CasStoragePort.class);
        indexRepositoryPort = mock(IndexRepositoryPort.class);
        versionCatalogCache = mock(VersionCatalogCache.class);
        engine = new SimpleSchemaRepositoryEngine(casStoragePort, indexRepositoryPort, versionCatalogCache);
    }

    @Test
    public void testPublishSuccess() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n    :UserName { #minSize 1 } :String\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.stvn_d", sourceText);
        when(indexRepositoryPort.findBySchemaName("user_profile.stvn_d")).thenReturn(Optional.empty());

        PublishResult result = engine.publish(request);

        PublishResult.Success success = assertInstanceOf(PublishResult.Success.class, result);
        SchemaMetadata metadata = success.metadata();

        assertEquals("user_profile.stvn_d", metadata.schemaName());
        assertEquals("test", metadata.domain());
        assertNotNull(metadata.casHash());
        assertTrue(metadata.shapeSignature().contains(":defs"));

        verify(casStoragePort).write(eq(metadata.casHash()), any(byte[].class));
        verify(indexRepositoryPort).save(eq(metadata), eq(sourceText), any(StvnDefsCatalog.class));
        verify(versionCatalogCache).put(metadata);
    }

    @Test
    public void testGate1RejectsPurgedExtension() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.stvn_incl", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals("E034", error.diagnostics().getFirst().canonicalCode());
        assertEquals("ERR_LEGACY_FILE_EXTENSION_PURGED", error.diagnostics().getFirst().symbolicId());
        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    public void testGate1RejectsModularStvnDi() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.stvn_di", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals("E005", error.diagnostics().getFirst().canonicalCode());
        assertEquals("ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT", error.diagnostics().getFirst().symbolicId());
        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    public void testGate1RejectsNonStvnDFilename() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.stvn", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals("E031", error.diagnostics().getFirst().canonicalCode());
        assertEquals("ERR_DOCUMENT_KIND_MISMATCH", error.diagnostics().getFirst().symbolicId());
        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    public void testGate2RejectsMissingMeta() {
        String sourceText = "{\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals("E031", error.diagnostics().getFirst().canonicalCode());
        assertEquals("ERR_SCHEMA_IDENTITY_MISMATCH", error.diagnostics().getFirst().symbolicId());
        assertTrue(error.diagnostics().getFirst().message().contains("Mandatory :meta block missing"));
    }

    @Test
    public void testGate2RejectsMissingNameOrDomainAndPinsExactMetaSourceSpan() {
        String sourceText = """
            // Header comment line 1
            // Header comment line 2
            {
              :meta {
                #name "user_profile"
                #kind #DEFS
              }
              :defs {
                :UserId { #unsigned #size 64 } :Int
              }
            }
            """;
        PublishRequest request = new PublishRequest("user_profile.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        CompileDiagnostic diag = error.diagnostics().getFirst();
        assertEquals("E031", diag.canonicalCode());
        assertEquals("ERR_SCHEMA_IDENTITY_MISMATCH", diag.symbolicId());
        assertTrue(diag.message().contains("anonymous wildcards are prohibited"));
        // Verify StvnDocumentMeta.sourceSpan() pins the diagnostic to line 4 (:meta { ... }) rather than (1, 0, 0, 1)
        assertEquals(4, diag.line());
        assertTrue(diag.startOffset() > 40);
        assertTrue(sourceText.substring(diag.startOffset(), diag.endOffset()).startsWith(":meta"));
    }

    @Test
    public void testGate2RejectsNameMismatchAgainstStemAndPreservesExactTokenSpan() {
        String sourceText = """
            {
              :meta {
                #name "different_name"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :UserId { #unsigned #size 64 } :Int
              }
            }
            """;
        PublishRequest request = new PublishRequest("user_profile.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        CompileDiagnostic diag = error.diagnostics().getFirst();
        assertEquals("E031", diag.canonicalCode());
        assertEquals("ERR_SCHEMA_IDENTITY_MISMATCH", diag.symbolicId());
        assertEquals(3, diag.line());
        assertTrue(sourceText.substring(diag.startOffset(), diag.endOffset()).contains("different_name"));
    }

    @Test
    public void testGate2StemSlot1DomainMismatch() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"wrong_domain\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.crm.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals("E031", error.diagnostics().getFirst().canonicalCode());
        assertEquals("ERR_SCHEMA_IDENTITY_MISMATCH", error.diagnostics().getFirst().symbolicId());
    }

    @Test
    public void testGate2StemSlot1DomainMatchSuccess() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"crm\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.crm.stvn_d", sourceText);
        when(indexRepositoryPort.findBySchemaName("user_profile.crm.stvn_d")).thenReturn(Optional.empty());

        PublishResult result = engine.publish(request);

        PublishResult.Success success = assertInstanceOf(PublishResult.Success.class, result);
        assertEquals("crm", success.metadata().domain());
    }

    @Test
    public void testGate2RejectsNonPosixIdentifier() {
        String sourceText = "{\n  :meta {\n    #name \"bad name!\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("bad_name.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d ->
            "ERR_INVALID_METADATA_FACET".equals(d.symbolicId()) || "ERR_SCHEMA_IDENTITY_MISMATCH".equals(d.symbolicId())));
    }

    @Test
    public void testGate2RejectsKindMismatch() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"test\"\n    #kind #BODY\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals("E031", error.diagnostics().getFirst().canonicalCode());
        assertEquals("ERR_DOCUMENT_KIND_MISMATCH", error.diagnostics().getFirst().symbolicId());
    }

    @Test
    public void testPublishRejectsSchemaContainingIncludes() {
        String sourceText = "{\n  :meta {\n    #name \"invalid_include\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :include [ \"other.stvn_di\" ]\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("invalid_include.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d ->
            "E005".equals(d.canonicalCode()) && "ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT".equals(d.symbolicId())));
        verifyNoInteractions(casStoragePort);
    }

    @Test
    public void testPublishRejectsSchemaContainingBodyOrType() {
        String sourceText = "{\n  :meta {\n    #name \"invalid_body\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n  :type :UserId\n  :body 100\n}";
        PublishRequest request = new PublishRequest("invalid_body.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d ->
            "E031".equals(d.canonicalCode()) && "ERR_DOCUMENT_KIND_MISMATCH".equals(d.symbolicId())));
        verifyNoInteractions(casStoragePort);
    }

    @Test
    public void testPublishAccumulatesMultipleDiagnosticsInSinglePass() {
        String multiErrorSource = """
            {
              :meta {
                #name "multi_defect"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :EmptyMeta {} :Int
                :BadString { #size 16 } :String
                :BareEpoch :TimeEpoch
              }
            }
            """;
        PublishRequest request = new PublishRequest("multi_defect.stvn_d", multiErrorSource);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().size() >= 3,
            "StvnParserConfig.DEFAULT must accumulate all semantic diagnostics in one pass: " + error.diagnostics());
        assertTrue(error.diagnostics().stream().anyMatch(d -> "E003".equals(d.canonicalCode())));
        assertTrue(error.diagnostics().stream().anyMatch(d -> "ERR_STRING_CARDINALITY_PROHIBITED".equals(d.symbolicId())));
        assertTrue(error.diagnostics().stream().anyMatch(d -> "ERR_MISSING_TEMPORAL_FACET".equals(d.symbolicId())));
    }

    @Test
    public void testUserPresentationGateZeroRawAntlrJargonOnMalformedSyntax() {
        List<String> malformedInputs = List.of(
            "{ :meta { #name \"bad\" #domain \"test\" #kind #DEFS } :defs { @@@ } }",
            "{ :meta { #name \"bad\" #domain \"test\" #kind #DEFS } :defs { :UserId { #unsigned #size 64 }",
            "{ :meta { #name \"bad\" #domain \"test\" #kind #DEFS } :defs { $invalidToken :Int } }",
            "unrecognized bare words without braces"
        );
        List<String> prohibitedJargon = List.of(
            "token recognition error",
            "LexerNoViableAltException",
            "no viable alternative",
            "mismatched input"
        );

        for (String malformed : malformedInputs) {
            PublishResult result = engine.publish(new PublishRequest("bad.test.stvn_d", malformed));
            PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
            assertFalse(error.diagnostics().isEmpty());
            for (CompileDiagnostic diagnostic : error.diagnostics()) {
                for (String jargon : prohibitedJargon) {
                    assertFalse(diagnostic.message().contains(jargon),
                        "User-facing diagnostic leaked raw parser generator jargon '" + jargon + "': " + diagnostic.message());
                }
            }
        }
    }

    @Test
    public void testPublishPackageEnclosureAndFqniExpansion() {
        String sourceText = "{\n  :meta {\n    #name \"packaged\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :package :org/example {\n      :UserId { #unsigned #size 64 } :Int\n    }\n  }\n}";
        PublishRequest request = new PublishRequest("packaged.stvn_d", sourceText);
        when(indexRepositoryPort.findBySchemaName("packaged.stvn_d")).thenReturn(Optional.empty());

        PublishResult result = engine.publish(request);

        PublishResult.Success success = assertInstanceOf(PublishResult.Success.class, result);
        assertTrue(success.metadata().shapeSignature().contains(":org/example/UserId"));
        verify(casStoragePort).write(eq(success.metadata().casHash()), any(byte[].class));
        verify(indexRepositoryPort).save(eq(success.metadata()), eq(sourceText), any(StvnDefsCatalog.class));
    }

    @Test
    public void testPublishMutationConflictReturnsSchemaConflict() {
        String sourceText = "{\n  :meta {\n    #name \"user\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user.stvn_d", sourceText);
        SchemaMetadata existing = new SchemaMetadata("user.stvn_d", "existingSig", "differentHash11111111111111111111111111111111111111111111111111111111", "test");
        when(indexRepositoryPort.findBySchemaName("user.stvn_d")).thenReturn(Optional.of(existing));

        PublishResult result = engine.publish(request);

        PublishResult.SchemaConflict conflict = assertInstanceOf(PublishResult.SchemaConflict.class, result);
        assertEquals("user.stvn_d", conflict.schemaName());
        assertEquals("differentHash11111111111111111111111111111111111111111111111111111111", conflict.existingHash());
        assertNotEquals(conflict.existingHash(), conflict.submittedHash());

        verifyNoInteractions(casStoragePort);
        verify(indexRepositoryPort, never()).save(any(SchemaMetadata.class), anyString(), any(StvnDefsCatalog.class));
    }

    @Test
    public void testPublishIdempotentCollision() {
        String sourceText = "{\n  :meta {\n    #name \"user\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user.stvn_d", sourceText);

        PublishResult first = engine.publish(request);
        PublishResult.Success firstSuccess = assertInstanceOf(PublishResult.Success.class, first);
        String actualHash = firstSuccess.metadata().casHash();

        SchemaMetadata existing = new SchemaMetadata("user.stvn_d", "sig", actualHash, "test");
        when(indexRepositoryPort.findBySchemaName("user.stvn_d")).thenReturn(Optional.of(existing));

        PublishResult second = engine.publish(request);
        PublishResult.IdempotentCollision collision = assertInstanceOf(PublishResult.IdempotentCollision.class, second);
        assertEquals(actualHash, collision.metadata().casHash());
    }

    @Test
    public void testPublishAliasConflictReturnsAliasConflict() {
        String sourceText = "{\n  :meta {\n    #name \"alias_user\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("alias_user.stvn_d", sourceText);

        PublishResult probe = engine.publish(request);
        String actualHash = assertInstanceOf(PublishResult.Success.class, probe).metadata().casHash();

        reset(casStoragePort, indexRepositoryPort, versionCatalogCache);
        when(indexRepositoryPort.findBySchemaName("alias_user.stvn_d")).thenReturn(Optional.empty());
        when(indexRepositoryPort.findByCasHash(actualHash)).thenReturn(
            Optional.of(new SchemaMetadata("canonical_user.stvn_d", "sig", actualHash, "test"))
        );

        PublishResult result = engine.publish(request);

        PublishResult.AliasConflict aliasConflict = assertInstanceOf(PublishResult.AliasConflict.class, result);
        assertEquals("alias_user.stvn_d", aliasConflict.submittedSchemaName());
        assertEquals("canonical_user.stvn_d", aliasConflict.existingSchemaName());
        assertEquals(actualHash, aliasConflict.casHash());

        verifyNoInteractions(casStoragePort);
        verify(indexRepositoryPort, never()).save(any(SchemaMetadata.class), anyString(), any(StvnDefsCatalog.class));
    }

    @Test
    public void testPublishConcurrentRaceAliasConflictFallback() {
        String sourceText = "{\n  :meta {\n    #name \"race_alias\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("race_alias.stvn_d", sourceText);
        PublishResult probe = engine.publish(request);
        String actualHash = assertInstanceOf(PublishResult.Success.class, probe).metadata().casHash();

        reset(casStoragePort, indexRepositoryPort, versionCatalogCache);
        when(indexRepositoryPort.findBySchemaName("race_alias.stvn_d")).thenReturn(Optional.empty());
        when(indexRepositoryPort.findByCasHash(actualHash))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(new SchemaMetadata("winner.stvn_d", "sig", actualHash, "test")));
        doThrow(new DuplicateIndexException("uq_version_catalog_cas_hash"))
            .when(indexRepositoryPort).save(any(SchemaMetadata.class), eq(sourceText), any(StvnDefsCatalog.class));

        PublishResult result = engine.publish(request);

        PublishResult.AliasConflict conflict = assertInstanceOf(PublishResult.AliasConflict.class, result);
        assertEquals("race_alias.stvn_d", conflict.submittedSchemaName());
        assertEquals("winner.stvn_d", conflict.existingSchemaName());
    }

    @Test
    public void testPublishConcurrentRaceSchemaConflictFallback() {
        String sourceText = "{\n  :meta {\n    #name \"race_schema\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("race_schema.stvn_d", sourceText);

        PublishResult probe = engine.publish(new PublishRequest("race_schema.stvn_d", sourceText));
        String actualHash = assertInstanceOf(PublishResult.Success.class, probe).metadata().casHash();

        reset(casStoragePort, indexRepositoryPort, versionCatalogCache);
        when(indexRepositoryPort.findBySchemaName("race_schema.stvn_d"))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(new SchemaMetadata("race_schema.stvn_d", "sig", "concurrentOtherHash111111111111111111111111111111111111111111111111", "test")));
        when(indexRepositoryPort.findByCasHash(actualHash)).thenReturn(Optional.empty());
        doThrow(new DuplicateIndexException("uq_version_catalog_schema_name"))
            .when(indexRepositoryPort).save(any(SchemaMetadata.class), eq(sourceText), any(StvnDefsCatalog.class));

        PublishResult result = engine.publish(request);

        PublishResult.SchemaConflict conflict = assertInstanceOf(PublishResult.SchemaConflict.class, result);
        assertEquals("race_schema.stvn_d", conflict.schemaName());
        assertEquals("concurrentOtherHash111111111111111111111111111111111111111111111111", conflict.existingHash());
    }

    @Test
    public void testPublishConcurrentRaceIdempotentCollisionFallback() {
        String sourceText = "{\n  :meta {\n    #name \"race_idemp\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("race_idemp.stvn_d", sourceText);

        PublishResult probe = engine.publish(new PublishRequest("race_idemp.stvn_d", sourceText));
        String actualHash = assertInstanceOf(PublishResult.Success.class, probe).metadata().casHash();

        reset(casStoragePort, indexRepositoryPort, versionCatalogCache);
        when(indexRepositoryPort.findBySchemaName("race_idemp.stvn_d"))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(new SchemaMetadata("race_idemp.stvn_d", "sig", actualHash, "test")));
        when(indexRepositoryPort.findByCasHash(actualHash)).thenReturn(Optional.empty());
        doThrow(new DuplicateIndexException("uq_version_catalog_schema_name"))
            .when(indexRepositoryPort).save(any(SchemaMetadata.class), eq(sourceText), any(StvnDefsCatalog.class));

        PublishResult result = engine.publish(request);

        PublishResult.IdempotentCollision collision = assertInstanceOf(PublishResult.IdempotentCollision.class, result);
        assertEquals(actualHash, collision.metadata().casHash());
    }

    @Test
    public void testPublishAcceptsSchemaWithW003WarningsAndNormalizesCasHash() {
        String cleanSource = """
            {
              :meta {
                #name "tautology_test"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :Val { #unsigned #size 16 } :Int
              }
            }
            """;
        String tautologySource = """
            {
              :meta {
                #name "tautology_test"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :Val { #unsigned #size 16 #minIncl 0 } :Int
              }
            }
            """;
        PublishRequest cleanRequest = new PublishRequest("tautology_test.test.stvn_d", cleanSource);
        PublishRequest tautRequest = new PublishRequest("tautology_test.test.stvn_d", tautologySource);

        when(indexRepositoryPort.findBySchemaName("tautology_test.test.stvn_d")).thenReturn(Optional.empty());
        when(indexRepositoryPort.findByCasHash(anyString())).thenReturn(Optional.empty());

        PublishResult tautResult = engine.publish(tautRequest);
        PublishResult.Success success = assertInstanceOf(PublishResult.Success.class, tautResult);
        assertFalse(success.warnings().isEmpty(), "Expected non-blocking W003 warning in PublishResult.Success");
        assertTrue(success.warnings().stream().anyMatch(w ->
            "W003".equals(w.canonicalCode()) && "WARN_REDUNDANT_METADATA_FACET".equals(w.symbolicId())));

        String tautHash = success.metadata().casHash();

        when(indexRepositoryPort.findBySchemaName("tautology_test.test.stvn_d")).thenReturn(Optional.empty());
        PublishResult cleanResult = engine.publish(cleanRequest);
        PublishResult.Success cleanSuccess = assertInstanceOf(PublishResult.Success.class, cleanResult);
        assertTrue(cleanSuccess.warnings().isEmpty(), "Clean schema should have zero warnings");
        String cleanHash = cleanSuccess.metadata().casHash();

        assertEquals(cleanHash, tautHash, "Schemas differing only in redundant facets must produce identical CAS hash");

        when(indexRepositoryPort.findBySchemaName("tautology_test.test.stvn_d")).thenReturn(Optional.of(success.metadata()));
        PublishResult secondResult = engine.publish(cleanRequest);
        assertInstanceOf(PublishResult.IdempotentCollision.class, secondResult);
        assertEquals(tautHash, ((PublishResult.IdempotentCollision) secondResult).metadata().casHash());
    }

    @Test
    public void testPublishValidationErrorEmpty() {
        PublishRequest request = new PublishRequest("user.stvn_d", "");
        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals(1, error.diagnostics().size());
        assertEquals("E002", error.diagnostics().getFirst().canonicalCode());
        assertEquals("ERR_MALFORMED_SCHEMA", error.diagnostics().getFirst().symbolicId());
        assertTrue(error.diagnostics().getFirst().message().contains("Source text must not be empty"));

        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    public void testPublishValidationErrorSyntax() {
        PublishRequest request = new PublishRequest("user.stvn_d", "{ :defs { :UserId { #unsigned #size 64 } :Int");
        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertFalse(error.diagnostics().isEmpty());

        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    public void testPublishIndexingDeferredOnDatabaseError() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.stvn_d", sourceText);
        when(indexRepositoryPort.findBySchemaName("user_profile.stvn_d")).thenReturn(Optional.empty());

        doThrow(new RuntimeException("Database connection error"))
            .when(indexRepositoryPort).save(any(SchemaMetadata.class), anyString(), any(StvnDefsCatalog.class));

        PublishResult result = engine.publish(request);

        PublishResult.IndexingDeferred deferred = assertInstanceOf(PublishResult.IndexingDeferred.class, result);
        assertNotNull(deferred.metadata().casHash());

        verify(casStoragePort).write(eq(deferred.metadata().casHash()), any(byte[].class));
    }

    @Test
    public void testPublishRejectsRawTabCharacter() {
        String sourceWithTab = "{\n\t:meta {\n\t\t#name \"user_tab\"\n\t\t#domain \"test\"\n\t\t#kind #DEFS\n\t}\n\t:defs {\n\t\t:UserId { #unsigned #size 64 } :Int\n\t}\n}";
        PublishRequest request = new PublishRequest("user_tab.stvn_d", sourceWithTab);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d ->
            "E001".equals(d.canonicalCode()) && "ERR_TAB_CHARACTER_FORBIDDEN".equals(d.symbolicId())),
            "Diagnostic must report E001 / ERR_TAB_CHARACTER_FORBIDDEN");
        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    public void testPublishRejectsPayloadExceedingCodePointCapacityBound() {
        String largePayload = "a".repeat(StvnVocabulary.DEFAULT_MAX_SIZE.intValueExact() + 1);
        PublishRequest request = new PublishRequest("overflow.stvn_d", largePayload);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals("E012", error.diagnostics().getFirst().canonicalCode());
        assertEquals("ERR_CAPACITY_OVERFLOW", error.diagnostics().getFirst().symbolicId());
        verifyNoInteractions(casStoragePort);
    }

    @Test
    public void testPublishBinaryRejectsPayloadExceedingWireFrameBound() {
        byte[] oversizedBytes = new byte[StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES + 1];
        PublishRequest request = new PublishRequest("overflow.stvn_bd", oversizedBytes);

        PublishResult result = engine.publishBinary(request, mock(StvnBinaryDecoder.RootPointer.class));

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals("E012", error.diagnostics().getFirst().canonicalCode());
        assertEquals("ERR_CAPACITY_OVERFLOW", error.diagnostics().getFirst().symbolicId());
    }

    @Test
    public void testPublishBinaryRejectsNonEphemeralStrategy() {
        byte[] payload = new byte[]{'S', 'T', 'V', 'N', 0x00, 0x00, 0x00, 0x00, 0x00, 0x00};
        PublishRequest request = new PublishRequest("schema.stvn_bd", payload);
        var mockRoot = mock(StvnBinaryDecoder.RootPointer.class);
        var mockContext = mock(StvnBinaryDecoder.DecodeContext.class);
        when(mockRoot.context()).thenReturn(mockContext);
        when(mockContext.identityStrategy()).thenReturn(Optional.of(new SchemaIdentityStrategy.UniversalDefault()));

        PublishResult result = engine.publishBinary(request, mockRoot);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals("E028", error.diagnostics().getFirst().canonicalCode());
        assertEquals("ERR_UNSUPPORTED_STRATEGY", error.diagnostics().getFirst().symbolicId());
    }

    @Test
    public void testPublishBinaryRejectsNonStvnBdFilename() {
        String schemaText = "{\n  :meta {\n    #name \"schema\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserRecord :String\n  }\n}";
        byte[] payload = StvnBinaryTestFixtures.encodeSelfDescribingDefs("schema.stvn_bd", schemaText);
        PublishRequest request = new PublishRequest("schema.stvn_b", payload);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals("E031", error.diagnostics().getFirst().canonicalCode());
        assertEquals("ERR_DOCUMENT_KIND_MISMATCH", error.diagnostics().getFirst().symbolicId());
    }

    @Test
    public void testPublishBinaryRejectsBodyDocumentFrameUploadedAsSchema() {
        String defsHeader = "{:meta{#name \"instance_doc\"#domain \"test\"#kind #BODY}:defs{:Payload :String}:type :Payload}";
        String bodyInstance = "{:meta{#name \"instance_doc\"#domain \"test\"#kind #BODY}:defs{:Payload :String}:type :Payload :body \"hello\"}";
        StvnCompilationResult<StvnDocument> compiledBody = StvnCompiler.compile(
            bodyInstance,
            "instance_doc.stvn",
            StvnParserConfig.DEFAULT
        );
        assertFalse(compiledBody.hasErrors());
        var encoder = new StvnBinaryEncoder(
            true,
            new SchemaIdentityStrategy.SelfDescribingSchema(defsHeader),
            true
        );
        ByteBuffer buf = encoder.encode(compiledBody.document().orElseThrow());
        byte[] bodyFrameBytes = new byte[buf.remaining()];
        buf.get(bodyFrameBytes);

        PublishResult result = engine.publish(new PublishRequest("instance_doc.stvn_bd", bodyFrameBytes));

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d -> "E031".equals(d.canonicalCode())),
            "Binary #BODY instance frame must fail closed with E031 on schema ingress: " + error.diagnostics());
    }

    @Test
    public void testPublishBinaryRejectsHeaderVsOutlinedPayloadDivergence() {
        String headerSchema = "{:meta{#name \"spoofed\"#domain \"test\"#kind #DEFS}:defs{:Field :String}}";
        String outlinedSchema = "{:meta{#name \"spoofed\"#domain \"test\"#kind #DEFS}:defs{:Field :Int}}";
        var encoder = new StvnBinaryEncoder(
            true,
            new SchemaIdentityStrategy.SelfDescribingSchema(headerSchema),
            true
        );
        ByteBuffer buf = encoder.encodeDefinitionsText(
            outlinedSchema,
            new StvnDocumentMeta(Optional.of("spoofed"), Optional.of("test"), Optional.of(StvnDocumentKind.DEFS))
        );
        byte[] spoofedBytes = new byte[buf.remaining()];
        buf.get(spoofedBytes);

        PublishResult result = engine.publish(new PublishRequest("spoofed.stvn_bd", spoofedBytes));

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals("E028", error.diagnostics().getFirst().canonicalCode());
        assertEquals("MALFORMED_PAYLOAD", error.diagnostics().getFirst().symbolicId());
        assertTrue(error.diagnostics().getFirst().message().contains("diverges"));
    }

    @Test
    public void testPublishBinaryRejectsReservedSystemDomain() {
        String reservedSchema = "{:meta{#name \"sys_leak\"#domain \"stvn_core\"#kind #DEFS}:defs{:Val :Int}}";
        var encoder = new StvnBinaryEncoder(
            true,
            new SchemaIdentityStrategy.SelfDescribingSchema(reservedSchema),
            true
        );
        ByteBuffer buf = encoder.encodeDefinitionsText(
            reservedSchema,
            new StvnDocumentMeta(Optional.of("sys_leak"), Optional.of("stvn_core"), Optional.of(StvnDocumentKind.DEFS))
        );
        byte[] bytes = new byte[buf.remaining()];
        buf.get(bytes);

        PublishResult result = engine.publish(new PublishRequest("sys_leak.stvn_core.stvn_bd", bytes));

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d ->
            "E038".equals(d.canonicalCode()) && "ERR_RESERVED_DOMAIN_PROHIBITED".equals(d.symbolicId())),
            "Binary .stvn_bd declaring stvn_core must fail closed with E038: " + error.diagnostics());
    }

    @Test
    public void testPublishBinarySuccessMatchesTextualCasHash() {
        String schemaText = "{\n  :meta {\n    #name \"binary_biject\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserRecord :String\n  }\n}";
        PublishRequest textReq = new PublishRequest("binary_biject.stvn_d", schemaText);
        when(indexRepositoryPort.findBySchemaName("binary_biject.stvn_d")).thenReturn(Optional.empty());

        PublishResult textResult = engine.publish(textReq);
        String expectedHash = assertInstanceOf(PublishResult.Success.class, textResult).metadata().casHash();

        byte[] payload = StvnBinaryTestFixtures.encodeSelfDescribingDefs("binary_biject.stvn_bd", schemaText);
        PublishRequest binReq = new PublishRequest("binary_biject.stvn_bd", payload);

        PublishResult binResult = engine.publish(binReq);
        String binHash = assertInstanceOf(PublishResult.Success.class, binResult).metadata().casHash();

        assertEquals(expectedHash, binHash, "Binary publish CAS hash must equal text publish CAS hash (1:1 Law)");
    }

    @Test
    public void testPublishTemporalSchemaSuccess() {
        String sourceText = """
            {
              :meta {
                #name "temporal_schema"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :Timestamp { #ms #minIncl 1000 #maxExcl 2000 } :TimeEpoch
                :EventTime { #offset #minIncl "2026-01-01T00:00:00Z" #maxExcl "2027-01-01T00:00:00Z" } :DateTime
              }
            }
            """;
        PublishRequest request = new PublishRequest("temporal_schema.stvn_d", sourceText);
        when(indexRepositoryPort.findBySchemaName("temporal_schema.stvn_d")).thenReturn(Optional.empty());

        PublishResult result = engine.publish(request);

        PublishResult.Success success = assertInstanceOf(PublishResult.Success.class, result);
        SchemaMetadata metadata = success.metadata();

        assertEquals("temporal_schema.stvn_d", metadata.schemaName());
        assertEquals("test", metadata.domain());
        assertNotNull(metadata.casHash());
        assertTrue(metadata.shapeSignature().contains("{#ms #minIncl 1000 #maxExcl 2000}:TimeEpoch"));
        assertTrue(metadata.shapeSignature().contains("{#offset #minIncl \"2026-01-01T00:00:00Z\" #maxExcl \"2027-01-01T00:00:00Z\"}:DateTime"));

        verify(casStoragePort).write(eq(metadata.casHash()), any(byte[].class));
        verify(indexRepositoryPort).save(eq(metadata), eq(sourceText), any(StvnDefsCatalog.class));
        verify(versionCatalogCache).put(metadata);
    }

    @Test
    public void testPublishRejectsBareTimeEpoch() {
        String sourceText = """
            {
              :meta {
                #name "bare_epoch"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :Timestamp :TimeEpoch
              }
            }
            """;
        PublishRequest request = new PublishRequest("bare_epoch.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d -> "ERR_MISSING_TEMPORAL_FACET".equals(d.symbolicId())),
            "ValidationError must contain ERR_MISSING_TEMPORAL_FACET: " + error.diagnostics());
        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    public void testPublishRejectsBareDateTime() {
        String sourceText = """
            {
              :meta {
                #name "bare_datetime"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :Timestamp :DateTime
              }
            }
            """;
        PublishRequest request = new PublishRequest("bare_datetime.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d -> "ERR_MISSING_TEMPORAL_FACET".equals(d.symbolicId())),
            "ValidationError must contain ERR_MISSING_TEMPORAL_FACET: " + error.diagnostics());
        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    public void testPublishRejectsClosedBoundsOnTimeEpoch() {
        String sourceText = """
            {
              :meta {
                #name "closed_epoch"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :Timestamp { #s #maxIncl 1000 } :TimeEpoch
              }
            }
            """;
        PublishRequest request = new PublishRequest("closed_epoch.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d -> "ERR_DISCRETE_BOUND_KIND_PROHIBITED".equals(d.symbolicId())),
            "ValidationError must contain ERR_DISCRETE_BOUND_KIND_PROHIBITED: " + error.diagnostics());
        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    public void testPublishRejectsClosedBoundsOnDateTime() {
        String sourceText = """
            {
              :meta {
                #name "closed_datetime"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :Timestamp { #zoned #minExcl "2026-01-01T00:00:00Z[UTC]" } :DateTime
              }
            }
            """;
        PublishRequest request = new PublishRequest("closed_datetime.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d -> "ERR_DISCRETE_BOUND_KIND_PROHIBITED".equals(d.symbolicId())),
            "ValidationError must contain ERR_DISCRETE_BOUND_KIND_PROHIBITED: " + error.diagnostics());
        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    public void testGate1RejectsUnrecognizedAndPurgedExtensionsViaCompiler() {
        String[] purgedExtensions = new String[] {
            "schema.stvn_incl", "schema.stvn_inclf", "schema.stvn_cas",
            "schema.stvn_bin", "schema.stvn_f", "schema.stvn_df",
            "schema.stvn_bf", "schema.stvn_bdf"
        };
        String sourceText = "{\n  :meta {\n    #name \"schema\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 16 } :Int\n  }\n}";

        for (String badName : purgedExtensions) {
            PublishRequest request = new PublishRequest(badName, sourceText);
            PublishResult result = engine.publish(request);

            PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result,
                "Must reject non-2.0.0 extension: " + badName);
            assertEquals("E034", error.diagnostics().getFirst().canonicalCode());
            assertEquals("ERR_LEGACY_FILE_EXTENSION_PURGED", error.diagnostics().getFirst().symbolicId());
        }
        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    public void testGate2RejectsReservedSystemDomainsInMeta() {
        String[] reservedDomains = new String[] { "stvn_core", "stvn_ir", "stvn_cas", "stvn_custom" };

        for (String domain : reservedDomains) {
            String sourceText = "{\n  :meta {\n    #name \"reserved_test\"\n    #domain \"" + domain + "\"\n    #kind #DEFS\n  }\n  :defs {\n    :Val { #size 16 } :Int\n  }\n}";
            PublishRequest request = new PublishRequest("reserved_test." + domain + ".stvn_d", sourceText);
            PublishResult result = engine.publish(request);

            PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result,
                "Must reject reserved system domain: " + domain);
            assertTrue(error.diagnostics().stream().anyMatch(d ->
                "E038".equals(d.canonicalCode()) && "ERR_RESERVED_DOMAIN_PROHIBITED".equals(d.symbolicId())),
                "ValidationError must report E038 / ERR_RESERVED_DOMAIN_PROHIBITED for domain: " + domain);
        }
        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    public void testPublishAcceptsGuardedRecursiveNominalSchema() {
        String recursiveSchema = """
            {
              :meta {
                #name "tree_node"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :TreeLabel { #minSize 1 #maxSize 64 } :String
                :TreeNode :Tuple( :TreeLabel :Seq(:TreeNode) )
              }
            }
            """;
        PublishRequest request = new PublishRequest("tree_node.test.stvn_d", recursiveSchema);
        when(indexRepositoryPort.findBySchemaName("tree_node.test.stvn_d")).thenReturn(Optional.empty());
        when(indexRepositoryPort.findByCasHash(anyString())).thenReturn(Optional.empty());

        PublishResult result = engine.publish(request);

        PublishResult.Success success = assertInstanceOf(PublishResult.Success.class, result,
            "Guarded recursive schema must succeed without false-positive PoisonedSchema rejection: " + result);
        assertTrue(success.warnings().isEmpty());
        assertTrue(success.metadata().shapeSignature().contains(":TreeNode")
            && success.metadata().shapeSignature().contains(":Seq(:TreeNode)"),
            "Flattened shape signature must contain recursive :TreeNode definition: " + success.metadata().shapeSignature());
        verify(casStoragePort).write(eq(success.metadata().casHash()), any(byte[].class));
        verify(indexRepositoryPort).save(eq(success.metadata()), eq(recursiveSchema), any(StvnDefsCatalog.class));
    }

    @Test
    public void testContainsPoisonedSchemaDistinguishesBackEdgeGroundedAndUngroundedNodes() {
        StvnSchema.TraitProfile defaultTraits = StvnSchema.TraitProfile.ofDefault(true, true);
        StvnSchema.PoisonedSchema backEdge = new StvnSchema.PoisonedSchema(
            Optional.of(":TreeNode"),
            "__RECURSIVE_BACK_EDGE__",
            Optional.empty(),
            defaultTraits
        );
        StvnDefsCatalog cleanRecursiveCatalog = new StvnDefsCatalog(
            Map.of(":TreeNode", new StvnSchema.SeqSchema(
                Optional.of(":TreeNode"),
                BigInteger.ZERO,
                BigInteger.valueOf(100),
                backEdge,
                defaultTraits
            )),
            Map.of()
        );
        assertFalse(SimpleSchemaRepositoryEngine.containsPoisonedSchema(cleanRecursiveCatalog),
            "Guarded recursive back-edge sentinel must not be treated as a poisoned schema");

        StvnSchema.PoisonedSchema groundedPoison = new StvnSchema.PoisonedSchema(
            Optional.of(":Broken"),
            "E009",
            Optional.of(new StvnSchema.BooleanSchema(Optional.empty(), defaultTraits)),
            defaultTraits
        );
        assertTrue(groundedPoison.isGrounded());
        assertFalse(groundedPoison.isUngrounded());
        StvnDefsCatalog groundedCatalog = new StvnDefsCatalog(
            Map.of(":Broken", groundedPoison),
            Map.of()
        );
        assertTrue(SimpleSchemaRepositoryEngine.containsPoisonedSchema(groundedCatalog));

        StvnSchema.PoisonedSchema ungroundedPoison = new StvnSchema.PoisonedSchema(
            Optional.of(":CycleAlpha"),
            "E007",
            Optional.empty(),
            defaultTraits
        );
        assertTrue(ungroundedPoison.isUngrounded());
        assertFalse(ungroundedPoison.isGrounded());
        StvnDefsCatalog ungroundedCatalog = new StvnDefsCatalog(
            Map.of(":CycleAlpha", ungroundedPoison),
            Map.of()
        );
        assertTrue(SimpleSchemaRepositoryEngine.containsPoisonedSchema(ungroundedCatalog));
    }

    @Test
    public void testPublishMultiLineFormattedMetadataConvergesToIdenticalCasHash() {
        String multiLineSource = """
            {
              :meta {
                #name "multiline_meta"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :AccountId {
                  #unsigned
                  #size 64
                  #minIncl 1
                } :Int
              }
            }
            """;
        String formattedMultiLine = StvnSourceFormatter.format(multiLineSource);
        assertTrue(formattedMultiLine.contains("#unsigned\n"),
            "StvnSourceFormatter must preserve multi-line metadataMap layout");

        String singleLineSource = "{ :meta { #name \"multiline_meta\" #domain \"test\" #kind #DEFS } :defs { :AccountId { #unsigned #size 64 #minIncl 1 } :Int } }";
        String shapeFromMultiLine = StvnSchemaFlattener.flatten(
            Map.of("multiline_meta.test.stvn_d", formattedMultiLine), "multiline_meta.test.stvn_d");
        String shapeFromSingleLine = StvnSchemaFlattener.flatten(
            Map.of("multiline_meta.test.stvn_d", singleLineSource), "multiline_meta.test.stvn_d");
        assertEquals(shapeFromSingleLine, shapeFromMultiLine);
    }

    @Test
    public void testPublishRejectsOutOfOrderMultiLineMetadataFacets() {
        String outOfOrderMultiLine = """
            {
              :meta {
                #name "bad_order"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :AccountId {
                  #minIncl 1
                  #size 64
                  #unsigned
                } :Int
              }
            }
            """;
        PublishResult result = engine.publish(new PublishRequest("bad_order.test.stvn_d", outOfOrderMultiLine));
        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d ->
            "E008".equals(d.canonicalCode()) && "ERR_FACET_ORDER_VIOLATION".equals(d.symbolicId())),
            "Expected E008 / ERR_FACET_ORDER_VIOLATION diagnostic: " + error.diagnostics());
    }
}
