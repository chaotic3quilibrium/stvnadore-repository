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
import org.stvnadore.repository.domain.CasStorageIOException;
import org.stvnadore.repository.domain.CompileDiagnostic;
import org.stvnadore.repository.domain.DuplicateIndexException;
import org.stvnadore.repository.domain.PublishRequest;
import org.stvnadore.repository.domain.PublishResult;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.ports.IndexRepositoryPort;
import org.stvnadore.repository.ports.VersionCatalogCache;
import org.stvnadore.repository.support.StvnBinaryTestFixtures;

import java.io.IOException;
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

class SimpleSchemaRepositoryEngineTest {

    private CasStoragePort casStoragePort;
    private IndexRepositoryPort indexRepositoryPort;
    private VersionCatalogCache versionCatalogCache;
    private SimpleSchemaRepositoryEngine engine;

    @BeforeEach
    void setUp() {
        casStoragePort = mock(CasStoragePort.class);
        indexRepositoryPort = mock(IndexRepositoryPort.class);
        versionCatalogCache = mock(VersionCatalogCache.class);
        engine = new SimpleSchemaRepositoryEngine(casStoragePort, indexRepositoryPort, versionCatalogCache);
    }

    @Test
    void testPublishSuccessNormalizesSingleStemToCanonicalTwoStemCatalogName() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n    :UserName { #minSize 1 } :String\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.stvn_d", sourceText);
        when(indexRepositoryPort.findBySchemaName("user_profile.test.stvn_d")).thenReturn(Optional.empty());

        PublishResult result = engine.publish(request);

        PublishResult.Success success = assertInstanceOf(PublishResult.Success.class, result);
        SchemaMetadata metadata = success.metadata();

        assertEquals("user_profile.test.stvn_d", metadata.schemaName());
        assertEquals("test", metadata.domain());
        assertNotNull(metadata.casHash());
        assertTrue(metadata.shapeSignature().contains(":defs"));

        verify(casStoragePort).write(eq(metadata.casHash()), any(byte[].class));
        verify(indexRepositoryPort).save(
            eq(metadata),
            eq(sourceText),
            any(StvnDefsCatalog.class),
            eq(IndexRepositoryPort.EVENT_PUBLISHED),
            eq(Optional.empty()),
            eq("anonymous")
        );
        verify(versionCatalogCache).put(metadata);
    }

    @Test
    void testGate1RejectsPurgedExtension() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.stvn_incl", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals(Optional.of("E034"), error.diagnostics().getFirst().canonicalCode());
        assertEquals(Optional.of("ERR_LEGACY_FILE_EXTENSION_PURGED"), error.diagnostics().getFirst().symbolicId());
        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    void testGate1RejectsModularStvnDi() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.stvn_di", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals(Optional.of("E005"), error.diagnostics().getFirst().canonicalCode());
        assertEquals(Optional.of("ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT"), error.diagnostics().getFirst().symbolicId());
        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    void testGate1RejectsNonStvnDFilename() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.stvn", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals(Optional.of("E031"), error.diagnostics().getFirst().canonicalCode());
        assertEquals(Optional.of("ERR_DOCUMENT_KIND_MISMATCH"), error.diagnostics().getFirst().symbolicId());
        verifyNoInteractions(casStoragePort);
        verifyNoInteractions(indexRepositoryPort);
    }

    @Test
    void testGate2RejectsMissingMeta() {
        String sourceText = "{\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals(Optional.of("E031"), error.diagnostics().getFirst().canonicalCode());
        assertEquals(Optional.of("ERR_SCHEMA_IDENTITY_MISMATCH"), error.diagnostics().getFirst().symbolicId());
        assertTrue(error.diagnostics().getFirst().message().contains("Mandatory :meta block missing"));
    }

    @Test
    void testGate2RejectsMissingNameOrDomainAndPinsExactMetaSourceSpan() {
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
        assertEquals(Optional.of("E031"), diag.canonicalCode());
        assertEquals(Optional.of("ERR_SCHEMA_IDENTITY_MISMATCH"), diag.symbolicId());
        assertTrue(diag.message().contains("anonymous wildcards are prohibited"));
        assertEquals(4, diag.line());
        assertTrue(diag.startOffset() > 40);
        assertTrue(sourceText.substring(diag.startOffset(), diag.endOffset()).startsWith(":meta"));
    }

    @Test
    void testGate2RejectsNameMismatchAgainstStemAndPreservesExactTokenSpan() {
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
        assertEquals(Optional.of("E031"), diag.canonicalCode());
        assertEquals(Optional.of("ERR_SCHEMA_IDENTITY_MISMATCH"), diag.symbolicId());
        assertEquals(3, diag.line());
        assertTrue(sourceText.substring(diag.startOffset(), diag.endOffset()).contains("different_name"));
    }

    @Test
    void testGate2StemSlot1DomainMismatchPromotesToE033() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"wrong_domain\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.crm.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals(Optional.of("E033"), error.diagnostics().getFirst().canonicalCode());
        assertEquals(Optional.of("ERR_DOCUMENT_DOMAIN_MISMATCH"), error.diagnostics().getFirst().symbolicId());
    }

    @Test
    void testGate2StemSlot1DomainMatchSuccess() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"crm\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.crm.stvn_d", sourceText);
        when(indexRepositoryPort.findBySchemaName("user_profile.crm.stvn_d")).thenReturn(Optional.empty());

        PublishResult result = engine.publish(request);

        PublishResult.Success success = assertInstanceOf(PublishResult.Success.class, result);
        assertEquals("crm", success.metadata().domain());
    }

    @Test
    void testGate2RejectsNonPosixIdentifier() {
        String sourceText = "{\n  :meta {\n    #name \"bad name!\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("bad_name.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d ->
            Optional.of("ERR_INVALID_METADATA_FACET").equals(d.symbolicId())
                || Optional.of("ERR_SCHEMA_IDENTITY_MISMATCH").equals(d.symbolicId())));
    }

    @Test
    void testGate2RejectsKindMismatch() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"test\"\n    #kind #BODY\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertEquals(Optional.of("E031"), error.diagnostics().getFirst().canonicalCode());
        assertEquals(Optional.of("ERR_DOCUMENT_KIND_MISMATCH"), error.diagnostics().getFirst().symbolicId());
    }

    @Test
    void testPublishRejectsSchemaContainingIncludes() {
        String sourceText = "{\n  :meta {\n    #name \"invalid_include\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :include [ \"other.stvn_di\" ]\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("invalid_include.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d ->
            Optional.of("E005").equals(d.canonicalCode())
                && Optional.of("ERR_INCLUDES_PROHIBITED_IN_FLAT_DOCUMENT").equals(d.symbolicId())));
        verifyNoInteractions(casStoragePort);
    }

    @Test
    void testPublishRejectsSchemaContainingBodyOrType() {
        String sourceText = "{\n  :meta {\n    #name \"invalid_body\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n  :type :UserId\n  :body 100\n}";
        PublishRequest request = new PublishRequest("invalid_body.stvn_d", sourceText);

        PublishResult result = engine.publish(request);

        PublishResult.ValidationError error = assertInstanceOf(PublishResult.ValidationError.class, result);
        assertTrue(error.diagnostics().stream().anyMatch(d ->
            Optional.of("E031").equals(d.canonicalCode())
                && Optional.of("ERR_DOCUMENT_KIND_MISMATCH").equals(d.symbolicId())));
        verifyNoInteractions(casStoragePort);
    }

    @Test
    void testPublishAccumulatesMultipleDiagnosticsInSinglePass() {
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
        assertTrue(error.diagnostics().size() >= 3);
        assertTrue(error.diagnostics().stream().anyMatch(d -> Optional.of("E003").equals(d.canonicalCode())));
        assertTrue(error.diagnostics().stream().anyMatch(d -> Optional.of("ERR_STRING_CARDINALITY_PROHIBITED").equals(d.symbolicId())));
        assertTrue(error.diagnostics().stream().anyMatch(d -> Optional.of("ERR_MISSING_TEMPORAL_FACET").equals(d.symbolicId())));
    }

    @Test
    void testUserPresentationGateZeroRawAntlrJargonOnMalformedSyntax() {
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
    void testPublishPackageEnclosureAndFqniExpansion() {
        String sourceText = "{\n  :meta {\n    #name \"packaged\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :package :org/example {\n      :UserId { #unsigned #size 64 } :Int\n    }\n  }\n}";
        PublishRequest request = new PublishRequest("packaged.stvn_d", sourceText);
        when(indexRepositoryPort.findBySchemaName("packaged.test.stvn_d")).thenReturn(Optional.empty());

        PublishResult result = engine.publish(request);

        PublishResult.Success success = assertInstanceOf(PublishResult.Success.class, result);
        assertTrue(success.metadata().shapeSignature().contains(":org/example/UserId"));
        verify(casStoragePort).write(eq(success.metadata().casHash()), any(byte[].class));
    }

    @Test
    void testPublishMutationConflictReturnsSchemaConflict() {
        String sourceText = "{\n  :meta {\n    #name \"user\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user.test.stvn_d", sourceText);
        SchemaMetadata existing = new SchemaMetadata("user.test.stvn_d", "existingSig", "1".repeat(64), "test");
        when(indexRepositoryPort.findBySchemaName("user.test.stvn_d")).thenReturn(Optional.of(existing));

        PublishResult result = engine.publish(request);

        PublishResult.SchemaConflict conflict = assertInstanceOf(PublishResult.SchemaConflict.class, result);
        assertEquals("user.test.stvn_d", conflict.schemaName());
        assertEquals("1".repeat(64), conflict.existingHash());
        assertNotEquals(conflict.existingHash(), conflict.submittedHash());

        verifyNoInteractions(casStoragePort);
        verify(indexRepositoryPort, never()).save(any(), anyString(), any(), anyString(), any(), anyString());
    }

    @Test
    void testPublishIdempotentCollision() {
        String sourceText = "{\n  :meta {\n    #name \"user\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user.test.stvn_d", sourceText);

        PublishResult first = engine.publish(request);
        PublishResult.Success firstSuccess = assertInstanceOf(PublishResult.Success.class, first);
        String actualHash = firstSuccess.metadata().casHash();

        SchemaMetadata existing = new SchemaMetadata("user.test.stvn_d", "sig", actualHash, "test");
        when(indexRepositoryPort.findBySchemaName("user.test.stvn_d")).thenReturn(Optional.of(existing));

        PublishResult second = engine.publish(request);
        PublishResult.IdempotentCollision collision = assertInstanceOf(PublishResult.IdempotentCollision.class, second);
        assertEquals(actualHash, collision.metadata().casHash());
    }

    @Test
    void testPublishAliasConflictReturnsAliasConflict() {
        String sourceText = "{\n  :meta {\n    #name \"alias_user\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("alias_user.test.stvn_d", sourceText);

        PublishResult probe = engine.publish(request);
        String actualHash = assertInstanceOf(PublishResult.Success.class, probe).metadata().casHash();

        reset(casStoragePort, indexRepositoryPort, versionCatalogCache);
        when(indexRepositoryPort.findBySchemaName("alias_user.test.stvn_d")).thenReturn(Optional.empty());
        when(indexRepositoryPort.findByCasHash(actualHash)).thenReturn(
            Optional.of(new SchemaMetadata("canonical_user.test.stvn_d", "sig", actualHash, "test"))
        );

        PublishResult result = engine.publish(request);

        PublishResult.AliasConflict aliasConflict = assertInstanceOf(PublishResult.AliasConflict.class, result);
        assertEquals("alias_user.test.stvn_d", aliasConflict.submittedSchemaName());
        assertEquals("canonical_user.test.stvn_d", aliasConflict.existingSchemaName());
        assertEquals(actualHash, aliasConflict.casHash());

        verifyNoInteractions(casStoragePort);
        verify(indexRepositoryPort, never()).save(any(), anyString(), any(), anyString(), any(), anyString());
    }

    @Test
    void testPublishConcurrentRaceFallbacks() {
        String sourceText = "{\n  :meta {\n    #name \"race_alias\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("race_alias.test.stvn_d", sourceText);
        PublishResult probe = engine.publish(request);
        String actualHash = assertInstanceOf(PublishResult.Success.class, probe).metadata().casHash();

        // 1. Concurrent AliasConflict
        reset(casStoragePort, indexRepositoryPort, versionCatalogCache);
        when(indexRepositoryPort.findBySchemaName("race_alias.test.stvn_d")).thenReturn(Optional.empty());
        when(indexRepositoryPort.findByCasHash(actualHash))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(new SchemaMetadata("winner.test.stvn_d", "sig", actualHash, "test")));
        doThrow(new DuplicateIndexException("uq_version_catalog_cas_hash"))
            .when(indexRepositoryPort).save(any(), eq(sourceText), any(), anyString(), any(), anyString());

        PublishResult.AliasConflict alias = assertInstanceOf(PublishResult.AliasConflict.class, engine.publish(request));
        assertEquals("winner.test.stvn_d", alias.existingSchemaName());

        // 2. Concurrent SchemaConflict
        reset(casStoragePort, indexRepositoryPort, versionCatalogCache);
        when(indexRepositoryPort.findBySchemaName("race_alias.test.stvn_d"))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(new SchemaMetadata("race_alias.test.stvn_d", "sig", "2".repeat(64), "test")));
        when(indexRepositoryPort.findByCasHash(actualHash)).thenReturn(Optional.empty());
        doThrow(new DuplicateIndexException("pk_version_catalog"))
            .when(indexRepositoryPort).save(any(), eq(sourceText), any(), anyString(), any(), anyString());

        PublishResult.SchemaConflict schemaConflict = assertInstanceOf(PublishResult.SchemaConflict.class, engine.publish(request));
        assertEquals("2".repeat(64), schemaConflict.existingHash());

        // 3. Concurrent IdempotentCollision
        reset(casStoragePort, indexRepositoryPort, versionCatalogCache);
        when(indexRepositoryPort.findBySchemaName("race_alias.test.stvn_d"))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(new SchemaMetadata("race_alias.test.stvn_d", "sig", actualHash, "test")));
        when(indexRepositoryPort.findByCasHash(actualHash)).thenReturn(Optional.empty());
        doThrow(new DuplicateIndexException("pk_version_catalog"))
            .when(indexRepositoryPort).save(any(), eq(sourceText), any(), anyString(), any(), anyString());

        PublishResult.IdempotentCollision idemp = assertInstanceOf(PublishResult.IdempotentCollision.class, engine.publish(request));
        assertEquals(actualHash, idemp.metadata().casHash());
    }

    @Test
    void testPublishAcceptsSchemaWithW003WarningsAndNormalizesCasHash() {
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
        assertFalse(success.warnings().isEmpty());
        assertTrue(success.warnings().stream().anyMatch(w ->
            Optional.of("W003").equals(w.canonicalCode())
                && Optional.of("WARN_REDUNDANT_METADATA_FACET").equals(w.symbolicId())));

        String tautHash = success.metadata().casHash();
        PublishResult.Success cleanSuccess = assertInstanceOf(PublishResult.Success.class, engine.publish(cleanRequest));
        assertEquals(cleanSuccess.metadata().casHash(), tautHash);
    }

    @Test
    void testPublishCasWriteIOExceptionReturnsStorageUnavailable503NeverIndexingDeferred202() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.test.stvn_d", sourceText);
        when(indexRepositoryPort.findBySchemaName("user_profile.test.stvn_d")).thenReturn(Optional.empty());

        doThrow(new CasStorageIOException("No space left on device", new IOException("ENOSPC")))
            .when(casStoragePort).write(anyString(), any(byte[].class));

        PublishResult result = engine.publish(request);
        assertInstanceOf(PublishResult.StorageUnavailable.class, result);
        verify(indexRepositoryPort, never()).save(any(), anyString(), any(), anyString(), any(), anyString());
    }

    @Test
    void testPublishIndexingDeferredOnDatabaseErrorOnlyAfterSuccessfulCasWrite() {
        String sourceText = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        PublishRequest request = new PublishRequest("user_profile.test.stvn_d", sourceText);
        when(indexRepositoryPort.findBySchemaName("user_profile.test.stvn_d")).thenReturn(Optional.empty());

        doThrow(new RuntimeException("Database connection error"))
            .when(indexRepositoryPort).save(any(), anyString(), any(), anyString(), any(), anyString());

        PublishResult result = engine.publish(request);
        PublishResult.IndexingDeferred deferred = assertInstanceOf(PublishResult.IndexingDeferred.class, result);
        verify(casStoragePort).write(eq(deferred.metadata().casHash()), any(byte[].class));
    }

    @Test
    void testPublishValidationEmptySyntaxTabAndCapacityBounds() {
        PublishResult.ValidationError emptyErr = assertInstanceOf(
            PublishResult.ValidationError.class,
            engine.publish(new PublishRequest("user.stvn_d", ""))
        );
        assertEquals(Optional.of("E002"), emptyErr.diagnostics().getFirst().canonicalCode());

        PublishResult.ValidationError syntaxErr = assertInstanceOf(
            PublishResult.ValidationError.class,
            engine.publish(new PublishRequest("user.stvn_d", "{ :defs { :UserId { #unsigned #size 64 } :Int"))
        );
        assertFalse(syntaxErr.diagnostics().isEmpty());

        String sourceWithTab = "{\n\t:meta {\n\t\t#name \"user_tab\"\n\t\t#domain \"test\"\n\t\t#kind #DEFS\n\t}\n\t:defs {\n\t\t:UserId :Int\n\t}\n}";
        PublishResult.ValidationError tabErr = assertInstanceOf(
            PublishResult.ValidationError.class,
            engine.publish(new PublishRequest("user_tab.stvn_d", sourceWithTab))
        );
        assertTrue(tabErr.diagnostics().stream().anyMatch(d -> Optional.of("E001").equals(d.canonicalCode())));

        String largePayload = "a".repeat(StvnVocabulary.DEFAULT_MAX_SIZE.intValueExact() + 1);
        PublishResult.ValidationError capErr = assertInstanceOf(
            PublishResult.ValidationError.class,
            engine.publish(new PublishRequest("overflow.stvn_d", largePayload))
        );
        assertEquals(Optional.of("E012"), capErr.diagnostics().getFirst().canonicalCode());

        byte[] oversizedBytes = new byte[StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES + 1];
        PublishResult.ValidationError binCapErr = assertInstanceOf(
            PublishResult.ValidationError.class,
            engine.publishBinary(new PublishRequest("overflow.stvn_bd", oversizedBytes), mock(StvnBinaryDecoder.RootPointer.class))
        );
        assertEquals(Optional.of("E012"), binCapErr.diagnostics().getFirst().canonicalCode());
    }

    @Test
    void testPublishBinaryPerimeterAndBijectivityChecks() {
        // 1. Non-ephemeral strategy 0x0
        byte[] strat0 = new byte[]{'S', 'T', 'V', 'N', 0x00, 0x00, 0x00, 0x00, 0x00, 0x00};
        PublishResult.ValidationError stratErr = assertInstanceOf(
            PublishResult.ValidationError.class,
            engine.publishBinary(new PublishRequest("schema.stvn_bd", strat0), mock(StvnBinaryDecoder.RootPointer.class))
        );
        assertEquals(Optional.of("E028"), stratErr.diagnostics().getFirst().canonicalCode());

        // 2. Non-.stvn_bd/.stvn_d extension (.stvn_b) rejected
        String schemaText = "{\n  :meta {\n    #name \"schema\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserRecord :String\n  }\n}";
        byte[] validBin = StvnBinaryTestFixtures.encodeSelfDescribingDefs("schema.stvn_bd", schemaText);
        PublishResult.ValidationError extErr = assertInstanceOf(
            PublishResult.ValidationError.class,
            engine.publish(new PublishRequest("schema.stvn_b", validBin))
        );
        assertEquals(Optional.of("E031"), extErr.diagnostics().getFirst().canonicalCode());

        // 3. #BODY binary frame rejected
        String defsHeader = "{:meta{#name \"instance_doc\"#domain \"test\"#kind #BODY}:defs{:Payload :String}:type :Payload}";
        String bodyInstance = "{:meta{#name \"instance_doc\"#domain \"test\"#kind #BODY}:defs{:Payload :String}:type :Payload :body \"hello\"}";
        StvnCompilationResult<StvnDocument> compiledBody = StvnCompiler.compile(bodyInstance, "instance_doc.stvn", StvnParserConfig.DEFAULT);
        StvnBinaryEncoder bodyEncoder = new StvnBinaryEncoder(true, new SchemaIdentityStrategy.SelfDescribingSchema(defsHeader), true);
        ByteBuffer bodyBuf = bodyEncoder.encode(compiledBody.document().orElseThrow());
        byte[] bodyBytes = new byte[bodyBuf.remaining()];
        bodyBuf.get(bodyBytes);
        PublishResult.ValidationError bodyErr = assertInstanceOf(
            PublishResult.ValidationError.class,
            engine.publish(new PublishRequest("instance_doc.stvn_bd", bodyBytes))
        );
        assertTrue(bodyErr.diagnostics().stream().anyMatch(d -> Optional.of("E031").equals(d.canonicalCode())));

        // 4. Header vs outlined divergence rejected
        String headerSchema = "{:meta{#name \"spoofed\"#domain \"test\"#kind #DEFS}:defs{:Field :String}}";
        String outlinedSchema = "{:meta{#name \"spoofed\"#domain \"test\"#kind #DEFS}:defs{:Field :Int}}";
        StvnBinaryEncoder spoofEncoder = new StvnBinaryEncoder(true, new SchemaIdentityStrategy.SelfDescribingSchema(headerSchema), true);
        ByteBuffer spoofBuf = spoofEncoder.encodeDefinitionsText(
            outlinedSchema,
            new StvnDocumentMeta(Optional.of("spoofed"), Optional.of("test"), Optional.of(StvnDocumentKind.DEFS))
        );
        byte[] spoofBytes = new byte[spoofBuf.remaining()];
        spoofBuf.get(spoofBytes);
        PublishResult.ValidationError spoofErr = assertInstanceOf(
            PublishResult.ValidationError.class,
            engine.publish(new PublishRequest("spoofed.stvn_bd", spoofBytes))
        );
        assertEquals(Optional.of("E028"), spoofErr.diagnostics().getFirst().canonicalCode());
        assertTrue(spoofErr.diagnostics().getFirst().message().contains("diverges"));

        // 5. Reserved system domains (including stvn_repo) rejected with E038
        for (String reserved : List.of("stvn_core", "stvn_ir", "stvn_cas", "stvn_repo")) {
            String reservedSchema = "{:meta{#name \"sys_leak\"#domain \"" + reserved + "\"#kind #DEFS}:defs{:Val :Int}}";
            StvnBinaryEncoder resEnc = new StvnBinaryEncoder(true, new SchemaIdentityStrategy.SelfDescribingSchema(reservedSchema), true);
            ByteBuffer resBuf = resEnc.encodeDefinitionsText(
                reservedSchema,
                new StvnDocumentMeta(Optional.of("sys_leak"), Optional.of(reserved), Optional.of(StvnDocumentKind.DEFS))
            );
            byte[] resBytes = new byte[resBuf.remaining()];
            resBuf.get(resBytes);
            PublishResult.ValidationError resErr = assertInstanceOf(
                PublishResult.ValidationError.class,
                engine.publish(new PublishRequest("sys_leak." + reserved + ".stvn_bd", resBytes))
            );
            assertTrue(resErr.diagnostics().stream().anyMatch(d -> Optional.of("E038").equals(d.canonicalCode())));
        }

        // 6. Binary CAS hash equals text CAS hash and both normalize to <name>.<domain>.stvn_d
        when(indexRepositoryPort.findBySchemaName("schema.test.stvn_d")).thenReturn(Optional.empty());
        PublishResult.Success textSuccess = assertInstanceOf(
            PublishResult.Success.class,
            engine.publish(new PublishRequest("schema.stvn_d", schemaText))
        );
        PublishResult.Success binSuccess = assertInstanceOf(
            PublishResult.Success.class,
            engine.publish(new PublishRequest("schema.stvn_bd", validBin))
        );
        assertEquals(textSuccess.metadata().casHash(), binSuccess.metadata().casHash());
        assertEquals("schema.test.stvn_d", binSuccess.metadata().schemaName());
    }

    @Test
    void testTemporalPurgedExtensionsRecursiveAndFacetOrderChecks() {
        String temporalSource = """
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
        when(indexRepositoryPort.findBySchemaName("temporal_schema.test.stvn_d")).thenReturn(Optional.empty());
        PublishResult.Success temporalOk = assertInstanceOf(
            PublishResult.Success.class,
            engine.publish(new PublishRequest("temporal_schema.stvn_d", temporalSource))
        );
        assertEquals("temporal_schema.test.stvn_d", temporalOk.metadata().schemaName());

        // Purged extensions
        for (String badName : List.of(
            "schema.stvn_incl", "schema.stvn_inclf", "schema.stvn_cas",
            "schema.stvn_bin", "schema.stvn_f", "schema.stvn_df",
            "schema.stvn_bf", "schema.stvn_bdf"
        )) {
            PublishResult.ValidationError err = assertInstanceOf(
                PublishResult.ValidationError.class,
                engine.publish(new PublishRequest(badName, "{:meta{#name \"schema\"#domain \"test\"#kind #DEFS}:defs{:Id :Int}}"))
            );
            assertEquals(Optional.of("E034"), err.diagnostics().getFirst().canonicalCode());
        }

        // Guarded recursive :TreeNode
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
        when(indexRepositoryPort.findBySchemaName("tree_node.test.stvn_d")).thenReturn(Optional.empty());
        assertInstanceOf(PublishResult.Success.class, engine.publish(new PublishRequest("tree_node.test.stvn_d", recursiveSchema)));

        // containsPoisonedSchema back-edge vs grounded/ungrounded poison
        StvnSchema.TraitProfile defaultTraits = StvnSchema.TraitProfile.ofDefault(true, true);
        StvnSchema.PoisonedSchema backEdge = new StvnSchema.PoisonedSchema(
            Optional.of(":TreeNode"), "__RECURSIVE_BACK_EDGE__", Optional.empty(), defaultTraits
        );
        assertFalse(SimpleSchemaRepositoryEngine.containsPoisonedSchema(new StvnDefsCatalog(
            Map.of(":TreeNode", new StvnSchema.SeqSchema(Optional.of(":TreeNode"), BigInteger.ZERO, BigInteger.valueOf(100), backEdge, defaultTraits)),
            Map.of()
        )));
        StvnSchema.PoisonedSchema realPoison = new StvnSchema.PoisonedSchema(
            Optional.of(":Broken"), "E009", Optional.empty(), defaultTraits
        );
        assertTrue(SimpleSchemaRepositoryEngine.containsPoisonedSchema(new StvnDefsCatalog(Map.of(":Broken", realPoison), Map.of())));

        // Multi-line facet formatting convergence & out-of-order rejection
        String multiLineSource = "{\n  :meta {\n    #name \"multiline_meta\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :AccountId {\n      #unsigned\n      #size 64\n      #minIncl 1\n    } :Int\n  }\n}";
        String formattedMultiLine = StvnSourceFormatter.format(multiLineSource);
        String singleLineSource = "{ :meta { #name \"multiline_meta\" #domain \"test\" #kind #DEFS } :defs { :AccountId { #unsigned #size 64 #minIncl 1 } :Int } }";
        assertEquals(
            StvnSchemaFlattener.flatten(Map.of("multiline_meta.test.stvn_d", singleLineSource), "multiline_meta.test.stvn_d"),
            StvnSchemaFlattener.flatten(Map.of("multiline_meta.test.stvn_d", formattedMultiLine), "multiline_meta.test.stvn_d")
        );

        String outOfOrder = "{\n  :meta {\n    #name \"bad_order\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :AccountId {\n      #minIncl 1\n      #size 64\n      #unsigned\n    } :Int\n  }\n}";
        PublishResult.ValidationError orderErr = assertInstanceOf(
            PublishResult.ValidationError.class,
            engine.publish(new PublishRequest("bad_order.test.stvn_d", outOfOrder))
        );
        assertTrue(orderErr.diagnostics().stream().anyMatch(d -> Optional.of("ERR_FACET_ORDER_VIOLATION").equals(d.symbolicId())));
    }
}
