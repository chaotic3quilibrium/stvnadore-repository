package org.stvnadore.repository.edge;

import io.javalin.http.Context;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.repository.domain.CompileDiagnostic;
import org.stvnadore.repository.domain.PublishRequest;
import org.stvnadore.repository.domain.PublishResult;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.domain.SchemaRepositoryEngine;
import org.stvnadore.repository.infrastructure.StvnCasPackager;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.support.StvnBinaryTestFixtures;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.CRC32C;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

public class SchemaPublishHandlerTest {

    private static final String VALID_SCHEMA_SOURCE = """
        {
          :meta {
            #name "customer_profile"
            #domain "crm"
            #kind #DEFS
          }
          :defs {
            :CustomerId { #unsigned #size 64 } :Int
          }
        }
        """;

    private SchemaRepositoryEngine engine;
    private CasStoragePort casStoragePort;
    private SchemaPublishHandler handler;
    private Context ctx;

    @BeforeEach
    public void setUp() {
        engine = mock(SchemaRepositoryEngine.class);
        casStoragePort = mock(CasStoragePort.class);
        handler = new SchemaPublishHandler(engine, casStoragePort);
        ctx = mock(Context.class);
    }

    @Test
    public void testPublishSuccess() throws Exception {
        String name = "customer_profile.crm.stvn_d";
        SchemaMetadata metadata = new SchemaMetadata(
            name,
            "{:meta{#name \"customer_profile\"#domain \"crm\"#kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int}}",
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "crm"
        );
        PublishResult result = new PublishResult.Success(metadata);

        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(VALID_SCHEMA_SOURCE);
        when(engine.publish(new PublishRequest(name, VALID_SCHEMA_SOURCE))).thenReturn(result);

        handler.handle(ctx);

        verify(ctx).status(201);
        verify(ctx).json(metadata);
    }

    @Test
    public void testPublishSuccessWithWarningsEmitsWarningHeader() throws Exception {
        String name = "customer_profile.crm.stvn_d";
        SchemaMetadata metadata = new SchemaMetadata(
            name,
            "{:meta{#name \"customer_profile\"#domain \"crm\"#kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int}}",
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "crm"
        );
        List<CompileDiagnostic> warnings = List.of(
            CompileDiagnostic.ofCode("W003", "WARN_REDUNDANT_METADATA_FACET", "Facet '#minIncl 0' is redundant", 8, 18, 120, 130)
        );
        PublishResult result = new PublishResult.Success(metadata, warnings);

        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(VALID_SCHEMA_SOURCE);
        when(engine.publish(new PublishRequest(name, VALID_SCHEMA_SOURCE))).thenReturn(result);

        handler.handle(ctx);

        verify(ctx).status(201);
        verify(ctx).header("X-STVN-Warnings-Count", "1");
        verify(ctx).json(metadata);
    }

    @Test
    public void testPublishUnsupportedMediaType() throws Exception {
        when(ctx.contentType()).thenReturn("application/json");

        handler.handle(ctx);

        verify(ctx).status(415);
        verifyNoInteractions(engine);
    }

    @Test
    public void testPublishIdempotentCollision() throws Exception {
        String name = "customer_profile.crm.stvn_d";
        SchemaMetadata metadata = new SchemaMetadata(
            name,
            "{:meta{#name \"customer_profile\"#domain \"crm\"#kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int}}",
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "crm"
        );
        PublishResult result = new PublishResult.IdempotentCollision(metadata);

        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(VALID_SCHEMA_SOURCE);
        when(engine.publish(new PublishRequest(name, VALID_SCHEMA_SOURCE))).thenReturn(result);

        handler.handle(ctx);

        verify(ctx).status(200);
        verify(ctx).json(metadata);
    }

    @Test
    public void testPublishSchemaConflictThrows409() throws Exception {
        String name = "customer_profile.crm.stvn_d";
        PublishResult result = new PublishResult.SchemaConflict(name, "1111111111111111111111111111111111111111111111111111111111111111", "2222222222222222222222222222222222222222222222222222222222222222");

        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(VALID_SCHEMA_SOURCE);
        when(engine.publish(new PublishRequest(name, VALID_SCHEMA_SOURCE))).thenReturn(result);

        handler.handle(ctx);

        verify(ctx).status(409);
    }

    @Test
    public void testPublishAliasConflictReturns409() throws Exception {
        String name = "alias_schema.crm.stvn_d";
        String casHash = "3333333333333333333333333333333333333333333333333333333333333333";
        PublishResult result = new PublishResult.AliasConflict(name, "existing_schema.crm.stvn_d", casHash);

        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(VALID_SCHEMA_SOURCE);
        when(engine.publish(new PublishRequest(name, VALID_SCHEMA_SOURCE))).thenReturn(result);

        handler.handle(ctx);

        verify(ctx).status(409);
        verify(ctx).json(Map.of(
            "error", "Conflict",
            "message", "CAS hash '" + casHash + "' is already registered under schema 'existing_schema.crm.stvn_d'. Cannot register duplicate content as 'alias_schema.crm.stvn_d'."
        ));
    }

    @Test
    public void testPublishValidationError() throws Exception {
        String name = "bad_schema.crm.stvn_d";
        String body = "{ :meta {} }";
        List<CompileDiagnostic> diagnostics = List.of(
            CompileDiagnostic.ofCode("E039", "ERR_EMPTY_META_BLOCK", "Empty :meta block is prohibited", 1, 8, 8, 10),
            CompileDiagnostic.ofCode("E031", "ERR_DOCUMENT_KIND_MISMATCH", "Mandatory ':defs' section missing", 1, 0, 0, 1)
        );
        PublishResult result = new PublishResult.ValidationError(diagnostics);

        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(body);
        when(engine.publish(new PublishRequest(name, body))).thenReturn(result);

        handler.handle(ctx);

        verify(ctx).status(422);
        verify(ctx).json(diagnostics);
    }

    @Test
    public void testPublishIndexingDeferred() throws Exception {
        String name = "customer_profile.crm.stvn_d";
        SchemaMetadata metadata = new SchemaMetadata(
            name,
            "{:meta{#name \"customer_profile\"#domain \"crm\"#kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int}}",
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "crm"
        );
        PublishResult result = new PublishResult.IndexingDeferred(metadata);

        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(VALID_SCHEMA_SOURCE);
        when(engine.publish(new PublishRequest(name, VALID_SCHEMA_SOURCE))).thenReturn(result);

        handler.handle(ctx);

        verify(ctx).status(202);
        verify(ctx).json(metadata);
    }

    @Test
    public void testGetSchemaSuccess() {
        String name = "customer_profile.crm.stvn_d";
        String signature = "{:meta{#name \"customer_profile\"#domain \"crm\"#kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int}}";
        SchemaMetadata metadata = new SchemaMetadata(name, signature, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "crm");

        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.pathParam("signature")).thenReturn(signature);
        when(engine.getSchemaMetadata(name, signature)).thenReturn(Optional.of(metadata));

        handler.handleGetSchema(ctx);

        verify(ctx).status(200);
        verify(ctx).json(metadata);
    }

    @Test
    public void testGetSchemaNotFound() {
        String name = "non_existent.crm.stvn_d";
        String signature = "{:meta{#name \"non_existent\"#domain \"crm\"#kind #DEFS}:defs{:Id :Int}}";

        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.pathParam("signature")).thenReturn(signature);
        when(engine.getSchemaMetadata(name, signature)).thenReturn(Optional.empty());

        handler.handleGetSchema(ctx);

        verify(ctx).status(404);
        verify(ctx, never()).json(any());
    }

    @Test
    public void testGetCasPayloadSuccessText() {
        String casHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        String innerSourceText = VALID_SCHEMA_SOURCE.trim();
        String envelope = StvnCasPackager.packageEnvelope("customer_profile.crm.stvn_d", casHash, innerSourceText);

        when(ctx.pathParam("hash")).thenReturn(casHash);
        when(casStoragePort.read(casHash)).thenReturn(envelope.getBytes(StandardCharsets.UTF_8));

        handler.handleGetCasPayload(ctx);

        verify(ctx).contentType("application/stvn");
        verify(ctx).result(innerSourceText);
    }

    @Test
    public void testGetCasPayloadNotFound() {
        String casHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        when(ctx.pathParam("hash")).thenReturn(casHash);
        when(casStoragePort.read(casHash)).thenReturn(null);

        handler.handleGetCasPayload(ctx);

        verify(ctx).status(404);
    }

    @Test
    public void testPublishBinarySuccess() throws Exception {
        String name = "customer_profile.crm.stvn_bd";
        byte[] payload = StvnBinaryTestFixtures.encodeSelfDescribingDefs(name, VALID_SCHEMA_SOURCE);
        SchemaMetadata metadata = new SchemaMetadata(
            name,
            "{:meta{#name \"customer_profile\"#domain \"crm\"#kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int}}",
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "crm"
        );
        PublishResult result = new PublishResult.Success(metadata);

        when(ctx.contentType()).thenReturn("application/stvn-bin");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.bodyAsBytes()).thenReturn(payload);
        when(engine.publishBinary(any(), any())).thenReturn(result);

        handler.handle(ctx);

        verify(ctx).status(201);
        verify(ctx).json(metadata);
    }

    @Test
    public void testPublishBinaryEmptyPayloadThrows400() throws Exception {
        String name = "empty.stvn_bd";
        when(ctx.contentType()).thenReturn("application/stvn-bin");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.bodyAsBytes()).thenReturn(new byte[0]);

        handler.handle(ctx);

        verify(ctx).status(400);
        verifyNoInteractions(engine);
    }

    @Test
    public void testPublishBinaryInvalidMagicBytesThrows400() throws Exception {
        String name = "bad_magic.stvn_bd";
        byte[] badMagic = new byte[]{0x00, 0x01, 0x02, 0x03, 0x04, 0x05};
        when(ctx.contentType()).thenReturn("application/stvn-bin");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.bodyAsBytes()).thenReturn(badMagic);

        handler.handle(ctx);

        verify(ctx).status(400);
        verifyNoInteractions(engine);
    }

    @Test
    public void testPublishBinaryMalformedCrc32cThrows422() throws Exception {
        String name = "tampered_crc.stvn_bd";
        byte[] tampered = Files.readAllBytes(Paths.get("target/test-classes/fixtures/syntax/invalid/scalars/binary_crc32c_payload_tampered.stvn_b"));
        when(ctx.contentType()).thenReturn("application/stvn-bin");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.bodyAsBytes()).thenReturn(tampered);

        handler.handle(ctx);

        verify(ctx).status(422);
        verifyNoInteractions(engine);
    }

    @Test
    public void testPublishBinarySentinel0x7Throws422() throws Exception {
        String name = "sentinel_0x7.stvn_bd";
        byte[] sentinel = Files.readAllBytes(Paths.get("target/test-classes/fixtures/syntax/invalid/scalars/binary_strategy_sentinel_0x7.stvn_b"));
        when(ctx.contentType()).thenReturn("application/stvn-bin");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.bodyAsBytes()).thenReturn(sentinel);

        handler.handle(ctx);

        verify(ctx).status(422);
        verifyNoInteractions(engine);
    }

    @Test
    public void testPublishRejectsCodePointCapacityOverflowWithHttp422() throws Exception {
        String name = "large.crm.stvn_d";
        String oversizedBody = "x".repeat(StvnVocabulary.DEFAULT_MAX_SIZE.intValueExact() + 10);

        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(oversizedBody);

        handler.handle(ctx);

        verify(ctx).status(422);
        verifyNoInteractions(engine);
    }

    @Test
    public void testPublishBinaryRejectsWireFrameCapacityOverflowWithHttp422() {
        String name = "large.crm.stvn_bd";
        byte[] oversizedBytes = new byte[StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES + 10];

        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.bodyAsBytes()).thenReturn(oversizedBytes);

        handler.handleBinaryUpload(ctx);

        verify(ctx).status(422);
        verifyNoInteractions(engine);
    }

    @Test
    public void testPublishBinaryStrategy0x0RejectedThrows422() throws Exception {
        String name = "strat_0x0.stvn_bd";
        byte[] payload = Files.readAllBytes(Paths.get("target/test-classes/fixtures/syntax/valid/scalars/crc32c_trailer_valid.stvn_b"));
        when(ctx.contentType()).thenReturn("application/stvn-bin");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.bodyAsBytes()).thenReturn(payload);

        handler.handle(ctx);

        verify(ctx).status(422);
        verifyNoInteractions(engine);
    }

    @Test
    public void testPublishBinaryStrategy0x7RejectedThrows422() throws Exception {
        String name = "strat_0x7.stvn_bd";
        byte[] payload = new byte[]{
            'S', 'T', 'V', 'N',
            (byte) 0x87, // Strategy 0x7 ExplicitSha256 with trailer flag
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0
        };
        CRC32C crc = new CRC32C();
        crc.update(payload, 0, payload.length - 4);
        int crcVal = (int) crc.getValue();
        payload[payload.length - 4] = (byte) (crcVal & 0xFF);
        payload[payload.length - 3] = (byte) ((crcVal >>> 8) & 0xFF);
        payload[payload.length - 2] = (byte) ((crcVal >>> 16) & 0xFF);
        payload[payload.length - 1] = (byte) ((crcVal >>> 24) & 0xFF);

        when(ctx.contentType()).thenReturn("application/stvn-bin");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.bodyAsBytes()).thenReturn(payload);

        handler.handle(ctx);

        verify(ctx).status(422);
        verifyNoInteractions(engine);
    }

    @Test
    public void testGetCasPayloadAcceptBinaryEncodesStrategy0x08DefsFrameOnDemand() {
        String casHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        String schemaText = VALID_SCHEMA_SOURCE.trim();
        String canonicalEnvelope = StvnCasPackager.packageEnvelope("customer_profile.crm.stvn_d", casHash, schemaText);

        when(ctx.pathParam("hash")).thenReturn(casHash);
        when(ctx.header("Accept")).thenReturn("application/stvn-bin");
        when(casStoragePort.read(casHash)).thenReturn(canonicalEnvelope.getBytes(StandardCharsets.UTF_8));

        handler.handleGetCasPayload(ctx);

        verify(ctx).contentType("application/stvn-bin");
        ArgumentCaptor<byte[]> byteCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(ctx).result(byteCaptor.capture());

        byte[] wireBytes = byteCaptor.getValue();
        assertTrue(wireBytes.length > 9);
        assertEquals((byte) 0x88, wireBytes[4], "Byte 4 must encode CRC-32C trailer bit (0x80) | Strategy 0x08 (0x08)");

        StvnCompilationResult<StvnDocument> decoded = StvnCompiler.compile(
            wireBytes,
            "customer_profile.crm.stvn_bd",
            StvnParserConfig.DEFAULT
        );
        assertFalse(decoded.hasErrors(), "On-demand binary CAS frame must decode cleanly as .stvn_bd: " + decoded.diagnostics());
        assertTrue(decoded.document().orElseThrow().defs().findType(":CustomerId").isPresent());
    }

    @Test
    public void testGate1RejectsPurgedExtensions() throws Exception {
        String name = "service.stvn_incl";
        String body = "{:meta{#name \"service\"#domain \"test\"#kind #DEFS}:defs{:A :Int}}";
        List<CompileDiagnostic> diagnostics = List.of(
            CompileDiagnostic.ofCode("E034", "ERR_LEGACY_FILE_EXTENSION_PURGED", "Purged file extension is prohibited: " + name, 1, 0, 0, 1)
        );
        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(body);
        when(engine.publish(new PublishRequest(name, body))).thenReturn(new PublishResult.ValidationError(diagnostics));

        handler.handle(ctx);

        verify(ctx).status(422);
        verify(ctx).json(diagnostics);
    }

    @Test
    public void testGate2RejectsReservedSystemDomains() throws Exception {
        String name = "service.stvn_d";
        String body = "{:meta{#name \"service\"#domain \"stvn_core\"#kind #DEFS}:defs{:A :Int}}";
        List<CompileDiagnostic> diagnostics = List.of(
            CompileDiagnostic.ofCode("E038", "ERR_RESERVED_DOMAIN_PROHIBITED", "User document cannot declare reserved system domain 'stvn_core'", 1, 24, 24, 35)
        );
        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(body);
        when(engine.publish(new PublishRequest(name, body))).thenReturn(new PublishResult.ValidationError(diagnostics));

        handler.handle(ctx);

        verify(ctx).status(422);
        verify(ctx).json(diagnostics);
    }
}
