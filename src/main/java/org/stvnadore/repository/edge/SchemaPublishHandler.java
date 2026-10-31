package org.stvnadore.repository.edge;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.binary.StvnBinaryEncoder;
import org.stvnadore.core.binary.exceptions.UnsupportedEncodingStrategyException;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.validation.MalformedPayloadException;
import org.stvnadore.repository.domain.CompileDiagnostic;
import org.stvnadore.repository.domain.PublishRequest;
import org.stvnadore.repository.domain.PublishResult;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.domain.SchemaRepositoryEngine;
import org.stvnadore.repository.infrastructure.StvnCasPackager;
import org.stvnadore.repository.ports.CasStoragePort;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.zip.CRC32C;

/**
 * HTTP request handler managing schema publication and retrieval REST endpoints.
 */
public class SchemaPublishHandler implements Handler {
    /** Canonical media type for UTF-8 textual STVN documents ({@code application/stvn}). */
    public static final String MEDIA_TYPE_STVN = "application/stvn";

    /** Canonical media type for binary STVN streams ({@code application/stvn-bin}). */
    public static final String MEDIA_TYPE_STVN_BIN = "application/stvn-bin";

    private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");

    private final SchemaRepositoryEngine engine;
    private final CasStoragePort casStoragePort;

    /**
     * Constructs a {@link SchemaPublishHandler} with an engine and CAS storage port.
     *
     * @param engine         the schema repository engine
     * @param casStoragePort the CAS storage port
     */
    public SchemaPublishHandler(SchemaRepositoryEngine engine, CasStoragePort casStoragePort) {
        this.engine = engine;
        this.casStoragePort = casStoragePort;
    }

    /**
     * Registers REST API routes on the provided Javalin application.
     *
     * @param app the Javalin application instance
     */
    public void configureRoutes(Javalin app) {
        app.post("/api/v1/schemas/{name}", this);
        app.post("/api/v1/artifacts/binary/{name}", this::handleBinaryUpload);
        app.get("/api/v1/schemas/{name}/shapes/{signature}", this::handleGetSchema);
        app.get("/api/v1/schemas/cas/{hash}", this::handleGetCasPayload);
    }

    @Override
    public void handle(Context ctx) throws Exception {
        String contentType = ctx.contentType();
        if (contentType == null) {
            ctx.status(415);
            ctx.json(Map.of(
                "error", "Unsupported Media Type",
                "message", "Request Content-Type must be application/stvn or application/stvn-bin"
            ));
            return;
        }

        String lowerContentType = contentType.toLowerCase(Locale.ROOT);
        if (lowerContentType.startsWith(MEDIA_TYPE_STVN_BIN) || lowerContentType.startsWith("application/octet-stream")) {
            handleBinaryUpload(ctx);
            return;
        }

        if (!lowerContentType.startsWith(MEDIA_TYPE_STVN)) {
            ctx.status(415);
            ctx.json(Map.of(
                "error", "Unsupported Media Type",
                "message", "Request Content-Type must be " + MEDIA_TYPE_STVN + " or " + MEDIA_TYPE_STVN_BIN
            ));
            return;
        }

        String schemaName = ctx.pathParam("name");
        String sourceText = ctx.body();

        BigInteger codePoints = BigInteger.valueOf(sourceText.codePointCount(0, sourceText.length()));
        if (codePoints.compareTo(StvnVocabulary.DEFAULT_MAX_SIZE) > 0) {
            int bound = StvnVocabulary.DEFAULT_MAX_SIZE.intValueExact();
            ctx.status(422);
            ctx.json(List.of(
                CompileDiagnostic.ofCode(
                    "E012",
                    "ERR_CAPACITY_OVERFLOW",
                    "Payload exceeds maximum character cardinality: " + StvnVocabulary.DEFAULT_MAX_SIZE + " code points",
                    1, 0, Math.min(bound, sourceText.length()), sourceText.length()
                )
            ));
            return;
        }
        if (sourceText.getBytes(StandardCharsets.UTF_8).length > StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES) {
            ctx.status(422);
            ctx.json(List.of(
                CompileDiagnostic.ofCode(
                    "E012",
                    "ERR_CAPACITY_OVERFLOW",
                    "UTF-8 payload exceeds maximum wire frame size: " + StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES + " bytes",
                    1, 0, 0, sourceText.length()
                )
            ));
            return;
        }

        PublishRequest request = new PublishRequest(schemaName, sourceText);
        PublishResult result = engine.publish(request);
        processPublishResult(ctx, result);
    }

    /**
     * Ingests and verifies incoming binary STVN payload streams.
     * Enforces hardware-accelerated CRC-32C verification and Byte 4 wire governance.
     *
     * @param ctx the Javalin HTTP context
     */
    public void handleBinaryUpload(Context ctx) {
        String schemaName = ctx.pathParam("name");
        byte[] binaryBytes = ctx.bodyAsBytes();

        if (binaryBytes == null || binaryBytes.length == 0) {
            ctx.status(400);
            ctx.json(Map.of("error", "Bad Request", "message", "Binary payload cannot be empty"));
            return;
        }

        if (binaryBytes.length > StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES) {
            ctx.status(422);
            ctx.json(List.of(
                CompileDiagnostic.ofCode(
                    "E012",
                    "ERR_CAPACITY_OVERFLOW",
                    "Binary payload exceeds maximum wire frame size: " + StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES + " bytes",
                    1, 0, StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES, binaryBytes.length
                )
            ));
            return;
        }

        // Zero-Trust Perimeter Verification:
        // Enforces magic bytes, CRC-32C trailer validation (Byte 4 Bit 7), and Strategy 0x8 whitelist
        try {
            if (binaryBytes.length < 5 ||
                binaryBytes[0] != (byte) 'S' || binaryBytes[1] != (byte) 'T' ||
                binaryBytes[2] != (byte) 'V' || binaryBytes[3] != (byte) 'N') {
                ctx.status(400);
                ctx.json(Map.of("error", "Bad Request", "message", "Invalid STVN binary: Magic preamble mismatch (expected 'STVN')"));
                return;
            }

            byte controlByte = binaryBytes[4];
            boolean hasTrailer = (controlByte & 0x80) != 0;
            if (hasTrailer) {
                if (binaryBytes.length < 9) {
                    throw new MalformedPayloadException(
                        "Buffer too small for STVN binary with CRC-32C trailer: requires at least 9 bytes, found " + binaryBytes.length
                    );
                }
                CRC32C crc32c = new CRC32C();
                crc32c.update(binaryBytes, 0, binaryBytes.length - 4);
                long computedCrc = crc32c.getValue();
                ByteBuffer trailerBuf = ByteBuffer.wrap(binaryBytes).order(ByteOrder.LITTLE_ENDIAN);
                long expectedCrc = Integer.toUnsignedLong(trailerBuf.getInt(binaryBytes.length - 4));
                if (computedCrc != expectedCrc) {
                    throw new MalformedPayloadException("CRC-32C trailer mismatch: payload corrupted or truncated");
                }
            }

            int encodingStrategy = (controlByte & 0x70) >>> 4;
            if (encodingStrategy == 7) {
                throw new UnsupportedEncodingStrategyException("Strategy 0x7 is reserved for multi-byte header extension");
            }

            int identityStrategyCode = controlByte & 0x0F;
            if (identityStrategyCode != 0x08) {
                ctx.status(422);
                ctx.json(List.of(CompileDiagnostic.ofCode(
                    "E028",
                    "ERR_UNSUPPORTED_STRATEGY",
                    "Binary schema uploads must use Ephemeral Strategy (0x8); received: 0x" +
                        Integer.toHexString(identityStrategyCode).toUpperCase(Locale.ROOT),
                    1, 4, 4, 5
                )));
                return;
            }

            var root = StvnBinaryDecoder.open(ByteBuffer.wrap(binaryBytes));

            PublishRequest request = new PublishRequest(schemaName, binaryBytes);
            PublishResult result = engine.publishBinary(request, root);
            processPublishResult(ctx, result);
        } catch (MalformedPayloadException e) {
            ctx.status(422);
            ctx.json(Map.of(
                "error", "Malformed Payload",
                "message", e.getMessage() != null ? e.getMessage() : "Malformed binary payload"
            ));
        } catch (UnsupportedEncodingStrategyException e) {
            ctx.status(422);
            ctx.json(Map.of(
                "error", "Unsupported Encoding Strategy",
                "message", e.getMessage() != null ? e.getMessage() : "Unsupported binary encoding strategy"
            ));
        } catch (IllegalArgumentException e) {
            ctx.status(400);
            ctx.json(Map.of(
                "error", "Bad Request",
                "message", e.getMessage() != null ? e.getMessage() : "Invalid STVN binary"
            ));
        } catch (Exception e) {
            ctx.status(422);
            ctx.json(Map.of(
                "error", "Malformed Payload",
                "message", e.getMessage() != null ? e.getMessage() : "Failed to decode binary payload"
            ));
        }
    }

    private void processPublishResult(Context ctx, PublishResult result) {
        switch (result) {
            case PublishResult.Success(var metadata, var warnings) -> {
                ctx.status(201);
                if (!warnings.isEmpty()) {
                    ctx.header("X-STVN-Warnings-Count", String.valueOf(warnings.size()));
                }
                ctx.json(metadata);
            }
            case PublishResult.IdempotentCollision(var metadata) -> {
                ctx.status(200);
                ctx.json(metadata);
            }
            case PublishResult.SchemaConflict(var name, var existingHash, var submittedHash) -> {
                ctx.status(409);
                ctx.json(Map.of(
                    "error", "Conflict",
                    "message", "Schema name '" + name + "' already exists with hash " + existingHash + ". Mutations are prohibited."
                ));
            }
            case PublishResult.AliasConflict(var submitted, var existing, var hash) -> {
                ctx.status(409);
                ctx.json(Map.of(
                    "error", "Conflict",
                    "message", "CAS hash '" + hash + "' is already registered under schema '" + existing + "'. Cannot register duplicate content as '" + submitted + "'."
                ));
            }
            case PublishResult.ValidationError(var diagnostics) -> {
                ctx.status(422);
                ctx.json(diagnostics);
            }
            case PublishResult.IndexingDeferred(var metadata) -> {
                ctx.status(202);
                ctx.json(metadata);
            }
        }
    }

    /**
     * Handles GET requests for schema metadata lookup by nominal name and shape signature.
     *
     * @param ctx the Javalin HTTP context
     */
    public void handleGetSchema(Context ctx) {
        String schemaName = ctx.pathParam("name");
        String shapeSignature = ctx.pathParam("signature");
        Optional<SchemaMetadata> metadataOpt = engine.getSchemaMetadata(schemaName, shapeSignature);

        if (metadataOpt.isPresent()) {
            ctx.status(200);
            ctx.json(metadataOpt.get());
        } else {
            ctx.status(404);
        }
    }

    /**
     * Handles GET requests for retrieving canonical schema definitions by 64-character CAS hash
     * as either {@code application/stvn} text or on-demand Strategy {@code 0x08} {@code .stvn_bd}
     * binary ({@code Accept: application/stvn-bin}).
     *
     * @param ctx the Javalin HTTP context
     */
    public void handleGetCasPayload(Context ctx) {
        String casHash = ctx.pathParam("hash");
        if (!HEX_64_PATTERN.matcher(casHash).matches()) {
            ctx.status(400);
            ctx.json(Map.of("error", "Invalid CAS hash. Expected 64-character hexadecimal string."));
            return;
        }

        if (casStoragePort == null) {
            ctx.status(500);
            ctx.json(Map.of("error", "CAS storage port is not configured."));
            return;
        }

        byte[] envelopeBytes = casStoragePort.read(casHash);
        if (envelopeBytes == null) {
            ctx.status(404);
            return;
        }

        String acceptHeader = ctx.header("Accept");
        boolean requestsBinary = acceptHeader != null && acceptHeader.toLowerCase(Locale.ROOT).contains(MEDIA_TYPE_STVN_BIN);

        String envelopeText = new String(envelopeBytes, StandardCharsets.UTF_8);
        Optional<String> unpacked = StvnCasPackager.unpackSourceText(envelopeText);
        String responsePayload = unpacked.orElse(envelopeText);

        if (requestsBinary) {
            try {
                StvnCompilationResult<StvnDocument> compiled = StvnCompiler.compile(
                    responsePayload,
                    null,
                    StvnParserConfig.DEFAULT
                );
                if (!compiled.hasErrors() && compiled.document().isPresent()) {
                    StvnDocument doc = compiled.document().get();
                    var encoder = new StvnBinaryEncoder(
                        true,
                        new SchemaIdentityStrategy.SelfDescribingSchema(responsePayload),
                        true
                    );
                    ByteBuffer encoded = doc.meta().isPresent()
                        ? encoder.encodeDefinitionsText(responsePayload, doc.meta().get())
                        : encoder.encode(doc);
                    byte[] binaryResponse = new byte[encoded.remaining()];
                    encoded.get(binaryResponse);
                    ctx.contentType(MEDIA_TYPE_STVN_BIN);
                    ctx.result(binaryResponse);
                    return;
                }
            } catch (Exception ignored) {
                // Fall through to UTF-8 STVN text response if binary transcoding fails
            }
        }

        ctx.contentType(MEDIA_TYPE_STVN);
        ctx.result(responsePayload);
    }
}
