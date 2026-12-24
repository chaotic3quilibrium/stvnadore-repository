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
import org.stvnadore.repository.codec.RepoApiWireCodec;
import org.stvnadore.repository.codec.RepoHttpHeaders;
import org.stvnadore.repository.codec.RepoMediaTypes;
import org.stvnadore.repository.domain.CompileDiagnostic;
import org.stvnadore.repository.domain.PublishRequest;
import org.stvnadore.repository.domain.PublishResult;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.domain.SchemaRepositoryEngine;
import org.stvnadore.repository.infrastructure.StvnCasPackager;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.protocol.ConflictError;
import org.stvnadore.repository.protocol.ProtocolErrorCode;
import org.stvnadore.repository.protocol.RepoErrorEnvelope;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;
import org.stvnadore.repository.support.StvnBinaryTestFixtures;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.zip.CRC32C;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SchemaPublishHandlerTest {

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
    void setUp() {
        engine = mock(SchemaRepositoryEngine.class);
        casStoragePort = mock(CasStoragePort.class);
        handler = new SchemaPublishHandler(engine, casStoragePort);
        ctx = mock(Context.class);
    }

    @Test
    void testPublishSuccessHermeticTextAndBinary0x87() {
        String name = "customer_profile.crm.stvn_d";
        String casHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        SchemaMetadata metadata = new SchemaMetadata(
            name,
            "{:meta{#name \"customer_profile\"#domain \"crm\"#kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int}}",
            casHash,
            "crm"
        );
        PublishResult result = new PublishResult.Success(metadata);

        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(VALID_SCHEMA_SOURCE);
        when(engine.publish(new PublishRequest(name, VALID_SCHEMA_SOURCE))).thenReturn(result);

        handler.handle(ctx);

        verify(ctx).status(201);
        verify(ctx).contentType(RepoMediaTypes.APPLICATION_STVN_UTF8);
        verify(ctx, never()).json(any());
        ArgumentCaptor<String> textCaptor = ArgumentCaptor.forClass(String.class);
        verify(ctx).result(textCaptor.capture());

        SchemaCatalogEntry decoded = RepoApiWireCodec.decodeSchemaCatalogEntryText(textCaptor.getValue());
        assertEquals(name, decoded.schemaName());
        assertEquals(casHash, decoded.casHash());

        // Also verify Accept: application/stvn-bin emits 0x87 frame
        Context binCtx = mock(Context.class);
        when(binCtx.header(RepoHttpHeaders.ACCEPT)).thenReturn(RepoMediaTypes.APPLICATION_STVN_BIN);
        when(binCtx.contentType()).thenReturn("application/stvn");
        when(binCtx.pathParam("name")).thenReturn(name);
        when(binCtx.body()).thenReturn(VALID_SCHEMA_SOURCE);

        handler.handle(binCtx);
        verify(binCtx).status(201);
        verify(binCtx).contentType(RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1);
        ArgumentCaptor<byte[]> binCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(binCtx).result(binCaptor.capture());
        assertEquals((byte) 0x87, binCaptor.getValue()[4]);
        assertEquals(decoded, RepoApiWireCodec.decodeSchemaCatalogEntryBinary(binCaptor.getValue()));
    }

    @Test
    void testAcceptJsonReturns406TextualNotAcceptableEnvelope() {
        when(ctx.header(RepoHttpHeaders.ACCEPT)).thenReturn("application/json");

        handler.handle(ctx);

        verify(ctx).status(406);
        verify(ctx).contentType(RepoMediaTypes.APPLICATION_STVN_UTF8);
        verify(ctx, never()).json(any());
        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(ctx).result(bodyCaptor.capture());
        RepoErrorEnvelope.Protocol protocol = assertInstanceOf(
            RepoErrorEnvelope.Protocol.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(bodyCaptor.getValue())
        );
        assertEquals(ProtocolErrorCode.NOT_ACCEPTABLE.name(), protocol.error().errorCode());
        verifyNoInteractions(engine);
    }

    @Test
    void testPublishSuccessWithWarningsEmitsWarningHeader() {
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
    }

    @Test
    void testPublishUnsupportedMediaType() {
        when(ctx.contentType()).thenReturn("application/json");

        handler.handle(ctx);

        verify(ctx).status(415);
        verify(ctx).contentType(RepoMediaTypes.APPLICATION_STVN_UTF8);
        verifyNoInteractions(engine);
    }

    @Test
    void testPublishIdempotentCollision() {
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
        verify(ctx).contentType(RepoMediaTypes.APPLICATION_STVN_UTF8);
    }

    @Test
    void testPublishSchemaConflictReturns409RightSchemaConflictDetail() {
        String name = "customer_profile.crm.stvn_d";
        PublishResult result = new PublishResult.SchemaConflict(name, "11".repeat(32), "22".repeat(32));

        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(VALID_SCHEMA_SOURCE);
        when(engine.publish(new PublishRequest(name, VALID_SCHEMA_SOURCE))).thenReturn(result);

        handler.handle(ctx);

        verify(ctx).status(409);
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(ctx).result(captor.capture());
        RepoErrorEnvelope.Conflict conflict = assertInstanceOf(
            RepoErrorEnvelope.Conflict.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(captor.getValue())
        );
        assertInstanceOf(ConflictError.SchemaConflict.class, conflict.conflict());
    }

    @Test
    void testPublishAliasConflictReturns409LeftAliasConflictDetail() {
        String name = "alias_schema.crm.stvn_d";
        String casHash = "33".repeat(32);
        PublishResult result = new PublishResult.AliasConflict(name, "existing_schema.crm.stvn_d", casHash);

        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(VALID_SCHEMA_SOURCE);
        when(engine.publish(new PublishRequest(name, VALID_SCHEMA_SOURCE))).thenReturn(result);

        handler.handle(ctx);

        verify(ctx).status(409);
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(ctx).result(captor.capture());
        RepoErrorEnvelope.Conflict conflict = assertInstanceOf(
            RepoErrorEnvelope.Conflict.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(captor.getValue())
        );
        ConflictError.AliasConflict alias = assertInstanceOf(ConflictError.AliasConflict.class, conflict.conflict());
        assertEquals(name, alias.detail().submittedSchemaName());
        assertEquals("existing_schema.crm.stvn_d", alias.detail().existingSchemaName());
        assertEquals(casHash, alias.detail().casHash());
    }

    @Test
    void testPublishValidationError() {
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
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(ctx).result(captor.capture());
        RepoErrorEnvelope.ValidationFailed failed = assertInstanceOf(
            RepoErrorEnvelope.ValidationFailed.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(captor.getValue())
        );
        assertEquals(2, failed.diagnostics().size());
    }

    @Test
    void testPublishIndexingDeferredVsStorageUnavailable() {
        String name = "customer_profile.crm.stvn_d";
        SchemaMetadata metadata = new SchemaMetadata(
            name,
            "{:meta{#name \"customer_profile\"#domain \"crm\"#kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int}}",
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "crm"
        );

        when(ctx.contentType()).thenReturn("application/stvn");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.body()).thenReturn(VALID_SCHEMA_SOURCE);
        when(engine.publish(new PublishRequest(name, VALID_SCHEMA_SOURCE)))
            .thenReturn(new PublishResult.IndexingDeferred(metadata));

        handler.handle(ctx);
        verify(ctx).status(202);

        Context unavailableCtx = mock(Context.class);
        when(unavailableCtx.contentType()).thenReturn("application/stvn");
        when(unavailableCtx.pathParam("name")).thenReturn(name);
        when(unavailableCtx.body()).thenReturn(VALID_SCHEMA_SOURCE);
        when(engine.publish(new PublishRequest(name, VALID_SCHEMA_SOURCE)))
            .thenReturn(new PublishResult.StorageUnavailable("CAS disk full"));

        handler.handle(unavailableCtx);
        verify(unavailableCtx).status(503);
    }

    @Test
    void testGetSchemaSuccessAndNotFound() {
        String name = "customer_profile.crm.stvn_d";
        String signature = "{:meta{#name \"customer_profile\"#domain \"crm\"#kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int}}";
        SchemaMetadata metadata = new SchemaMetadata(name, signature, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "crm");

        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.pathParam("signature")).thenReturn(signature);
        when(engine.getSchemaMetadata(name, signature)).thenReturn(Optional.of(metadata));

        handler.handleGetSchema(ctx);
        verify(ctx).status(200);

        Context missCtx = mock(Context.class);
        when(missCtx.pathParam("name")).thenReturn(name);
        when(missCtx.pathParam("signature")).thenReturn(signature);
        when(engine.getSchemaMetadata(name, signature)).thenReturn(Optional.empty());

        handler.handleGetSchema(missCtx);
        verify(missCtx).status(404);
        verify(missCtx, never()).json(any());
    }

    @Test
    void testGetCasPayloadSuccessTextAndNotFound() {
        String casHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        String innerSourceText = VALID_SCHEMA_SOURCE.trim();
        String envelope = StvnCasPackager.packageEnvelope("customer_profile.crm.stvn_d", casHash, innerSourceText);

        when(ctx.pathParam("hash")).thenReturn(casHash);
        when(casStoragePort.read(casHash)).thenReturn(Optional.of(envelope.getBytes(StandardCharsets.UTF_8)));

        handler.handleGetCasPayload(ctx);

        verify(ctx).contentType(RepoMediaTypes.APPLICATION_STVN_UTF8);
        verify(ctx).header(RepoHttpHeaders.X_STVN_DOCUMENT_CAS, casHash);
        verify(ctx).result(innerSourceText);

        Context notFoundCtx = mock(Context.class);
        when(notFoundCtx.pathParam("hash")).thenReturn(casHash);
        when(casStoragePort.read(casHash)).thenReturn(Optional.empty());
        handler.handleGetCasPayload(notFoundCtx);
        verify(notFoundCtx).status(404);
    }

    @Test
    void testPublishBinarySuccessAndPerimeterRejections() throws Exception {
        String name = "customer_profile.crm.stvn_bd";
        byte[] payload = StvnBinaryTestFixtures.encodeSelfDescribingDefs(name, VALID_SCHEMA_SOURCE);
        SchemaMetadata metadata = new SchemaMetadata(
            "customer_profile.crm.stvn_d",
            "{:meta{#name \"customer_profile\"#domain \"crm\"#kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int}}",
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "crm"
        );
        when(ctx.contentType()).thenReturn("application/stvn-bin");
        when(ctx.pathParam("name")).thenReturn(name);
        when(ctx.bodyAsBytes()).thenReturn(payload);
        when(engine.publishBinary(any(), any())).thenReturn(new PublishResult.Success(metadata));

        handler.handle(ctx);
        verify(ctx).status(201);

        // Empty binary -> 400
        Context emptyCtx = mock(Context.class);
        when(emptyCtx.contentType()).thenReturn("application/stvn-bin");
        when(emptyCtx.pathParam("name")).thenReturn("empty.stvn_bd");
        when(emptyCtx.bodyAsBytes()).thenReturn(new byte[0]);
        handler.handle(emptyCtx);
        verify(emptyCtx).status(400);

        // Invalid magic -> 400
        Context magicCtx = mock(Context.class);
        when(magicCtx.contentType()).thenReturn("application/stvn-bin");
        when(magicCtx.pathParam("name")).thenReturn("bad_magic.stvn_bd");
        when(magicCtx.bodyAsBytes()).thenReturn(new byte[]{0x00, 0x01, 0x02, 0x03, 0x04, 0x05});
        handler.handle(magicCtx);
        verify(magicCtx).status(400);

        Path fixturesRoot = StvnBinaryTestFixtures.resolveUnpackedFixturesRoot();

        // Tampered CRC-32C -> 422
        Context crcCtx = mock(Context.class);
        byte[] tampered = Files.readAllBytes(fixturesRoot.resolve("syntax/invalid/scalars/binary_crc32c_payload_tampered.stvn_b"));
        when(crcCtx.contentType()).thenReturn("application/stvn-bin");
        when(crcCtx.pathParam("name")).thenReturn("tampered_crc.stvn_bd");
        when(crcCtx.bodyAsBytes()).thenReturn(tampered);
        handler.handle(crcCtx);
        verify(crcCtx).status(422);

        // Sentinel 0x7 -> 422
        Context sentinelCtx = mock(Context.class);
        byte[] sentinel = Files.readAllBytes(fixturesRoot.resolve("syntax/invalid/scalars/binary_strategy_sentinel_0x7.stvn_b"));
        when(sentinelCtx.contentType()).thenReturn("application/stvn-bin");
        when(sentinelCtx.pathParam("name")).thenReturn("sentinel_0x7.stvn_bd");
        when(sentinelCtx.bodyAsBytes()).thenReturn(sentinel);
        handler.handle(sentinelCtx);
        verify(sentinelCtx).status(422);

        // Strategy 0x0 -> 422
        Context strat0Ctx = mock(Context.class);
        byte[] strat0 = Files.readAllBytes(fixturesRoot.resolve("syntax/valid/scalars/crc32c_trailer_valid.stvn_b"));
        when(strat0Ctx.contentType()).thenReturn("application/stvn-bin");
        when(strat0Ctx.pathParam("name")).thenReturn("strat_0x0.stvn_bd");
        when(strat0Ctx.bodyAsBytes()).thenReturn(strat0);
        handler.handle(strat0Ctx);
        verify(strat0Ctx).status(422);

        // Strategy 0x7 -> 422
        Context strat7Ctx = mock(Context.class);
        byte[] strat7 = new byte[41];
        strat7[0] = 'S';
        strat7[1] = 'T';
        strat7[2] = 'V';
        strat7[3] = 'N';
        strat7[4] = (byte) 0x87;
        CRC32C crc = new CRC32C();
        crc.update(strat7, 0, strat7.length - 4);
        int crcVal = (int) crc.getValue();
        strat7[strat7.length - 4] = (byte) (crcVal & 0xFF);
        strat7[strat7.length - 3] = (byte) ((crcVal >>> 8) & 0xFF);
        strat7[strat7.length - 2] = (byte) ((crcVal >>> 16) & 0xFF);
        strat7[strat7.length - 1] = (byte) ((crcVal >>> 24) & 0xFF);
        when(strat7Ctx.contentType()).thenReturn("application/stvn-bin");
        when(strat7Ctx.pathParam("name")).thenReturn("strat_0x7.stvn_bd");
        when(strat7Ctx.bodyAsBytes()).thenReturn(strat7);
        handler.handle(strat7Ctx);
        verify(strat7Ctx).status(422);
    }

    @Test
    void testPublishRejectsCapacityOverflowsWithHttp422() {
        Context textOverflowCtx = mock(Context.class);
        when(textOverflowCtx.contentType()).thenReturn("application/stvn");
        when(textOverflowCtx.pathParam("name")).thenReturn("large.crm.stvn_d");
        when(textOverflowCtx.body()).thenReturn("x".repeat(StvnVocabulary.DEFAULT_MAX_SIZE.intValueExact() + 10));
        handler.handle(textOverflowCtx);
        verify(textOverflowCtx).status(422);

        Context binOverflowCtx = mock(Context.class);
        when(binOverflowCtx.pathParam("name")).thenReturn("large.crm.stvn_bd");
        when(binOverflowCtx.bodyAsBytes()).thenReturn(new byte[StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES + 10]);
        handler.handleBinaryUpload(binOverflowCtx);
        verify(binOverflowCtx).status(422);
    }

    @Test
    void testGetCasPayloadAcceptBinaryEncodesStrategy0x08DefsFrameOnDemand() {
        String casHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        String schemaText = VALID_SCHEMA_SOURCE.trim();
        String canonicalEnvelope = StvnCasPackager.packageEnvelope("customer_profile.crm.stvn_d", casHash, schemaText);

        when(ctx.pathParam("hash")).thenReturn(casHash);
        when(ctx.header("Accept")).thenReturn("application/stvn-bin");
        when(casStoragePort.read(casHash)).thenReturn(Optional.of(canonicalEnvelope.getBytes(StandardCharsets.UTF_8)));

        handler.handleGetCasPayload(ctx);

        verify(ctx).contentType(RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1);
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
}
