package org.stvnadore.repository.edge;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.binary.exceptions.UnsupportedEncodingStrategyException;
import org.stvnadore.core.validation.DiagnosticBag;
import org.stvnadore.core.validation.MalformedPayloadException;
import org.stvnadore.core.validation.StvnCatalogSchemaValidator;
import org.stvnadore.repository.codec.RepoApiWireCodec;
import org.stvnadore.repository.codec.RepoContentNegotiation;
import org.stvnadore.repository.codec.RepoContentNegotiation.AcceptDecision;
import org.stvnadore.repository.codec.RepoContentNegotiation.WireRepresentation;
import org.stvnadore.repository.codec.RepoContentNegotiation.WriteContentTypeDecision;
import org.stvnadore.repository.codec.RepoHttpHeaders;
import org.stvnadore.repository.codec.RepoMediaTypes;
import org.stvnadore.repository.domain.AuthDecision;
import org.stvnadore.repository.domain.AuthPrincipal;
import org.stvnadore.repository.domain.CompileDiagnostic;
import org.stvnadore.repository.domain.PublishRequest;
import org.stvnadore.repository.domain.PublishResult;
import org.stvnadore.repository.domain.SandboxRebindRequest;
import org.stvnadore.repository.domain.SandboxRebindResult;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.domain.SchemaRepositoryEngine;
import org.stvnadore.repository.domain.WireLookupResult;
import org.stvnadore.repository.infrastructure.NoOpRegistryAuthAdapter;
import org.stvnadore.repository.infrastructure.StvnCasPackager;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.ports.RegistryAuthPort;
import org.stvnadore.repository.protocol.AliasConflictDetail;
import org.stvnadore.repository.protocol.CatalogPage;
import org.stvnadore.repository.protocol.ConflictError;
import org.stvnadore.repository.protocol.ProtocolError;
import org.stvnadore.repository.protocol.ProtocolErrorCode;
import org.stvnadore.repository.protocol.RegistryMode;
import org.stvnadore.repository.protocol.RepoErrorEnvelope;
import org.stvnadore.repository.protocol.SandboxResetReceipt;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;
import org.stvnadore.repository.protocol.SchemaDetail;
import org.stvnadore.repository.protocol.ServerHealth;

import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.zip.CRC32C;

/**
 * Tier 2 Javalin HTTP edge handler serving all 12 Pure-STVN control-plane and data-plane routes
 * defined in {@code STVN-SPEC-REPO-03} ({@code 2.1.0}) with zero {@code application/json} framing.
 *
 * @since 2.0.0
 */
public class SchemaPublishHandler implements Handler {

    /** Canonical base media type for UTF-8 textual STVN documents ({@code application/stvn}). */
    public static final String MEDIA_TYPE_STVN = RepoMediaTypes.APPLICATION_STVN;

    /** Canonical base media type for binary STVN frames ({@code application/stvn-bin}). */
    public static final String MEDIA_TYPE_STVN_BIN = RepoMediaTypes.APPLICATION_STVN_BIN;

    /** Running repository server Semantic Version reported by {@code GET /api/v1/health}. */
    public static final String SERVER_VERSION = "2.1.0";

    /** Governed STVN language and repository specification Semantic Version. */
    public static final String STVN_SPEC_VERSION = "2.1.0";

    private static final String ATTR_RESPONSE_WRITTEN = "org.stvnadore.repository.responseWritten";
    private static final int DEFAULT_PAGE_LIMIT = 100;
    private static final int MAX_PAGE_LIMIT = 1024;
    private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Pattern LOWERCASE_UUID_PATTERN =
        Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    private final SchemaRepositoryEngine engine;
    private final CasStoragePort casStoragePort;
    private final RegistryAuthPort authPort;

    /**
     * Constructs a {@link SchemaPublishHandler} defaulting to open {@link NoOpRegistryAuthAdapter} authentication.
     *
     * @param engine         schema repository engine
     * @param casStoragePort physical 2/64 CAS storage port
     */
    public SchemaPublishHandler(SchemaRepositoryEngine engine, CasStoragePort casStoragePort) {
        this(engine, casStoragePort, NoOpRegistryAuthAdapter.INSTANCE);
    }

    /**
     * Constructs a {@link SchemaPublishHandler} with an explicit {@link RegistryAuthPort}.
     *
     * @param engine         schema repository engine
     * @param casStoragePort physical 2/64 CAS storage port
     * @param authPort       hexagonal authentication and domain ACL port
     */
    public SchemaPublishHandler(
            SchemaRepositoryEngine engine,
            CasStoragePort casStoragePort,
            RegistryAuthPort authPort
    ) {
        this.engine = engine;
        this.casStoragePort = casStoragePort;
        this.authPort = authPort;
    }

    /**
     * Registers all 12 normative Pure-STVN routes and the Pure-STVN {@code 404} fallback handler on {@code app}.
     *
     * @param app target Javalin application instance
     */
    public void configureRoutes(Javalin app) {
        app.get("/api/v1/health", this::handleHealth);
        app.post("/api/v1/schemas/{name}", this);
        app.post("/api/v1/artifacts/binary/{name}", this::handleBinaryUpload);
        app.get("/api/v1/schemas", this::handleListSchemas);
        app.get("/api/v1/schemas/cas/{hash}", this::handleGetCasPayload);
        app.get("/api/v1/schemas/wire-sha256/{typeHash}", this::handleGetByWireSha256);
        app.get("/api/v1/schemas/wire-uuid/{uuid}", this::handleGetByWireUuid);
        app.get("/api/v1/schemas/{name}/source", this::handleGetSchemaSource);
        app.get("/api/v1/schemas/{name}/shapes/{signature}", this::handleGetSchema);
        app.get("/api/v1/schemas/{name}", this::handleGetSchemaDetail);
        app.put("/api/v1/sandbox/schemas/{name}", this::handleSandboxRebind);
        app.post("/api/v1/sandbox/reset", this::handleSandboxReset);
        app.error(404, this::handleFallbackNotFound);
    }

    // =========================================================================
    // ROUTE 1: GET /api/v1/health
    // =========================================================================

    /**
     * Handles {@code GET /api/v1/health}, returning {@code 200 OK} or {@code 503 Service Unavailable}
     * with a negotiated {@link ServerHealth} payload.
     *
     * @param ctx Javalin HTTP context
     */
    public void handleHealth(Context ctx) {
        Optional<WireRepresentation> repOpt = negotiateOrSend406(ctx);
        if (repOpt.isEmpty()) {
            return;
        }
        WireRepresentation rep = repOpt.get();

        AuthDecision authDecision = authPort.authenticate(readHeader(ctx, RepoHttpHeaders.AUTHORIZATION), false);
        Optional<String> authenticatedPrincipal;
        List<String> allowedDomains;
        switch (authDecision) {
            case AuthDecision.Authenticated(var principal) -> {
                authenticatedPrincipal = Optional.of(principal.principalId());
                allowedDomains = principal.wireAllowedDomains();
            }
            case AuthDecision.UnauthenticatedAnonymous() -> {
                authenticatedPrincipal = Optional.empty();
                allowedDomains = List.of();
            }
            case AuthDecision.Unauthorized(var reason) -> {
                sendProtocolError(ctx, rep, 401, ProtocolErrorCode.UNAUTHORIZED, reason);
                return;
            }
        }

        boolean dbHealthy = engine.isDatabaseHealthy();
        boolean casWritable = engine.isCasWritable();
        int status = (dbHealthy && casWritable) ? 200 : 503;

        ServerHealth health = new ServerHealth(
            SERVER_VERSION,
            STVN_SPEC_VERSION,
            engine.registryMode(),
            authPort.authMode(),
            authPort.readAuthRequired(),
            dbHealthy,
            casWritable,
            authenticatedPrincipal,
            allowedDomains
        );
        sendControlPlane(ctx, status, rep, RepoApiWireCodec.encodeServerHealth(rep, health));
    }

    // =========================================================================
    // ROUTE 2 & 3: POST /api/v1/schemas/{name} & POST /api/v1/artifacts/binary/{name}
    // =========================================================================

    @Override
    public void handle(Context ctx) {
        Optional<WireRepresentation> repOpt = negotiateOrSend406(ctx);
        if (repOpt.isEmpty()) {
            return;
        }
        WireRepresentation rep = repOpt.get();

        Optional<AuthPrincipal> principalOpt = authenticateOrSend401(ctx, rep, true);
        if (principalOpt.isEmpty()) {
            return;
        }
        AuthPrincipal principal = principalOpt.get();

        WriteContentTypeDecision ctDecision = RepoContentNegotiation.classifyDualWriteContentType(readContentType(ctx));
        switch (ctDecision) {
            case WriteContentTypeDecision.Unsupported() -> {
                sendProtocolError(
                    ctx,
                    rep,
                    415,
                    ProtocolErrorCode.UNSUPPORTED_MEDIA_TYPE,
                    "Request Content-Type must be application/stvn or application/stvn-bin."
                );
                return;
            }
            case WriteContentTypeDecision.BinarySchema() -> {
                processBinaryPublication(ctx, rep, principal);
                return;
            }
            case WriteContentTypeDecision.TextSchema() -> {
                // Handled below
            }
        }

        Optional<Boolean> dryRunOpt = parseDryRunHeaderOrSend400(ctx, rep);
        if (dryRunOpt.isEmpty()) {
            return;
        }

        String schemaName = ctx.pathParam("name");
        String sourceText = readBodyText(ctx);

        Optional<CompileDiagnostic> perimeterFault = checkTextPerimeterBounds(sourceText);
        if (perimeterFault.isPresent()) {
            sendValidationFailed(ctx, rep, List.of(perimeterFault.get()));
            return;
        }

        PublishRequest request = new PublishRequest(
            schemaName,
            Optional.of(sourceText),
            Optional.empty(),
            readHeader(ctx, RepoHttpHeaders.X_STVN_EXPECTED_CAS),
            readHeader(ctx, RepoHttpHeaders.X_STVN_SUPERSEDES_CAS),
            dryRunOpt.get(),
            principal
        );
        PublishResult result = engine.publish(request);
        processPublishResult(ctx, rep, result);
    }

    /**
     * Handles {@code POST /api/v1/artifacts/binary/{name}} for dedicated Strategy {@code 0x08}
     * {@code .stvn_bd} binary schema uploads.
     *
     * @param ctx Javalin HTTP context
     */
    public void handleBinaryUpload(Context ctx) {
        Optional<WireRepresentation> repOpt = negotiateOrSend406(ctx);
        if (repOpt.isEmpty()) {
            return;
        }
        WireRepresentation rep = repOpt.get();

        Optional<AuthPrincipal> principalOpt = authenticateOrSend401(ctx, rep, true);
        if (principalOpt.isEmpty()) {
            return;
        }

        WriteContentTypeDecision ctDecision =
            RepoContentNegotiation.classifyDedicatedBinaryContentType(readContentType(ctx));
        if (ctDecision instanceof WriteContentTypeDecision.Unsupported) {
            sendProtocolError(
                ctx,
                rep,
                415,
                ProtocolErrorCode.UNSUPPORTED_MEDIA_TYPE,
                "Binary artifact upload Content-Type must be application/stvn-bin or application/octet-stream."
            );
            return;
        }

        processBinaryPublication(ctx, rep, principalOpt.get());
    }

    private void processBinaryPublication(Context ctx, WireRepresentation rep, AuthPrincipal principal) {
        Optional<Boolean> dryRunOpt = parseDryRunHeaderOrSend400(ctx, rep);
        if (dryRunOpt.isEmpty()) {
            return;
        }

        String schemaName = ctx.pathParam("name");
        byte[] binaryBytes = readBodyBytes(ctx);

        Optional<StvnBinaryDecoder.RootPointer> rootOpt = verifyBinaryIngressOrSendError(ctx, rep, binaryBytes);
        if (rootOpt.isEmpty()) {
            return;
        }

        PublishRequest request = new PublishRequest(
            schemaName,
            Optional.empty(),
            Optional.of(binaryBytes),
            readHeader(ctx, RepoHttpHeaders.X_STVN_EXPECTED_CAS),
            readHeader(ctx, RepoHttpHeaders.X_STVN_SUPERSEDES_CAS),
            dryRunOpt.get(),
            principal
        );
        PublishResult result = engine.publishBinary(request, rootOpt.get());
        processPublishResult(ctx, rep, result);
    }

    // =========================================================================
    // ROUTE 4: GET /api/v1/schemas
    // =========================================================================

    /**
     * Handles {@code GET /api/v1/schemas?domain=&q=&limit=100&offset=0}.
     *
     * @param ctx Javalin HTTP context
     */
    public void handleListSchemas(Context ctx) {
        Optional<WireRepresentation> repOpt = negotiateOrSend406(ctx);
        if (repOpt.isEmpty()) {
            return;
        }
        WireRepresentation rep = repOpt.get();

        if (authenticateOrSend401(ctx, rep, false).isEmpty()) {
            return;
        }

        int limit = DEFAULT_PAGE_LIMIT;
        Optional<String> limitRaw = readQueryParam(ctx, "limit");
        if (limitRaw.isPresent() && !limitRaw.get().isBlank()) {
            try {
                limit = Integer.parseInt(limitRaw.get().trim());
                if (limit < 1 || limit > MAX_PAGE_LIMIT) {
                    sendProtocolError(
                        ctx,
                        rep,
                        400,
                        ProtocolErrorCode.BAD_REQUEST,
                        "Query parameter 'limit' must be an integer between 1 and " + MAX_PAGE_LIMIT + "."
                    );
                    return;
                }
            } catch (NumberFormatException ex) {
                sendProtocolError(
                    ctx,
                    rep,
                    400,
                    ProtocolErrorCode.BAD_REQUEST,
                    "Query parameter 'limit' must be a valid integer."
                );
                return;
            }
        }

        int offset = 0;
        Optional<String> offsetRaw = readQueryParam(ctx, "offset");
        if (offsetRaw.isPresent() && !offsetRaw.get().isBlank()) {
            try {
                offset = Integer.parseInt(offsetRaw.get().trim());
                if (offset < 0) {
                    sendProtocolError(
                        ctx,
                        rep,
                        400,
                        ProtocolErrorCode.BAD_REQUEST,
                        "Query parameter 'offset' must be >= 0."
                    );
                    return;
                }
            } catch (NumberFormatException ex) {
                sendProtocolError(
                    ctx,
                    rep,
                    400,
                    ProtocolErrorCode.BAD_REQUEST,
                    "Query parameter 'offset' must be a valid non-negative integer."
                );
                return;
            }
        }

        CatalogPage page = engine.listSchemas(
            readQueryParam(ctx, "domain"),
            readQueryParam(ctx, "q"),
            limit,
            offset
        );
        sendControlPlane(ctx, 200, rep, RepoApiWireCodec.encodeCatalogPage(rep, page));
    }

    // =========================================================================
    // ROUTE 5, 6, 7: GET /api/v1/schemas/{name}, /source, /shapes/{signature}
    // =========================================================================

    /**
     * Handles {@code GET /api/v1/schemas/{name}}, returning {@link SchemaDetail}.
     *
     * @param ctx Javalin HTTP context
     */
    public void handleGetSchemaDetail(Context ctx) {
        Optional<WireRepresentation> repOpt = negotiateOrSend406(ctx);
        if (repOpt.isEmpty()) {
            return;
        }
        WireRepresentation rep = repOpt.get();

        if (authenticateOrSend401(ctx, rep, false).isEmpty()) {
            return;
        }

        String schemaName = ctx.pathParam("name");
        Optional<SchemaDetail> detailOpt = engine.getSchemaDetail(schemaName);
        if (detailOpt.isEmpty()) {
            sendProtocolError(
                ctx,
                rep,
                404,
                ProtocolErrorCode.NOT_FOUND,
                "Schema '" + schemaName + "' was not found in version_catalog."
            );
            return;
        }
        sendControlPlane(ctx, 200, rep, RepoApiWireCodec.encodeSchemaDetail(rep, detailOpt.get()));
    }

    /**
     * Handles {@code GET /api/v1/schemas/{name}/source}, returning unwrapped {@code .stvn_d} text
     * or Strategy {@code 0x08} ({@code 0x88}) {@code .stvn_bd} binary with {@code X-STVN-Document-CAS}.
     *
     * @param ctx Javalin HTTP context
     */
    public void handleGetSchemaSource(Context ctx) {
        Optional<WireRepresentation> repOpt = negotiateOrSend406(ctx);
        if (repOpt.isEmpty()) {
            return;
        }
        WireRepresentation rep = repOpt.get();

        if (authenticateOrSend401(ctx, rep, false).isEmpty()) {
            return;
        }

        String schemaName = ctx.pathParam("name");
        Optional<SchemaMetadata> metaOpt = engine.findBySchemaName(schemaName);
        if (metaOpt.isEmpty()) {
            sendProtocolError(
                ctx,
                rep,
                404,
                ProtocolErrorCode.NOT_FOUND,
                "Schema '" + schemaName + "' was not found in version_catalog."
            );
            return;
        }

        SchemaMetadata meta = metaOpt.get();
        serveCasShardPayload(ctx, rep, meta.casHash(), meta.schemaName(), Optional.empty());
    }

    /**
     * Handles {@code GET /api/v1/schemas/{name}/shapes/{signature}}, returning {@link SchemaCatalogEntry}.
     *
     * @param ctx Javalin HTTP context
     */
    public void handleGetSchema(Context ctx) {
        Optional<WireRepresentation> repOpt = negotiateOrSend406(ctx);
        if (repOpt.isEmpty()) {
            return;
        }
        WireRepresentation rep = repOpt.get();

        if (authenticateOrSend401(ctx, rep, false).isEmpty()) {
            return;
        }

        String schemaName = ctx.pathParam("name");
        String shapeSignature = ctx.pathParam("signature");
        Optional<SchemaMetadata> metadataOpt = engine.getSchemaMetadata(schemaName, shapeSignature);

        if (metadataOpt.isPresent()) {
            SchemaCatalogEntry entry = metadataOpt.get().toCatalogEntry();
            sendControlPlane(ctx, 200, rep, RepoApiWireCodec.encodeSchemaCatalogEntry(rep, entry));
        } else {
            sendProtocolError(
                ctx,
                rep,
                404,
                ProtocolErrorCode.NOT_FOUND,
                "No schema matching '" + schemaName + "' and the requested shape signature was found."
            );
        }
    }

    // =========================================================================
    // ROUTE 8: GET /api/v1/schemas/cas/{hash}
    // =========================================================================

    /**
     * Handles {@code GET /api/v1/schemas/cas/{hash}}, returning unwrapped {@code .stvn_d} text or
     * Strategy {@code 0x08} ({@code 0x88}) {@code .stvn_bd} binary by 64-hex Document CAS Hash.
     *
     * @param ctx Javalin HTTP context
     */
    public void handleGetCasPayload(Context ctx) {
        Optional<WireRepresentation> repOpt = negotiateOrSend406(ctx);
        if (repOpt.isEmpty()) {
            return;
        }
        WireRepresentation rep = repOpt.get();

        if (authenticateOrSend401(ctx, rep, false).isEmpty()) {
            return;
        }

        String casHash = ctx.pathParam("hash");
        if (!HEX_64_PATTERN.matcher(casHash).matches()) {
            sendProtocolError(
                ctx,
                rep,
                400,
                ProtocolErrorCode.BAD_REQUEST,
                "Invalid Document CAS hash; expected a 64-character hexadecimal SHA-256 string."
            );
            return;
        }

        serveCasShardPayload(
            ctx,
            rep,
            casHash.toLowerCase(Locale.ROOT),
            "cas_schema" + StvnVocabulary.EXT_STVN_D,
            Optional.empty()
        );
    }

    // =========================================================================
    // ROUTE 9 & 10: GET /api/v1/schemas/wire-sha256/{typeHash} & /wire-uuid/{uuid}
    // =========================================================================

    /**
     * Handles {@code GET /api/v1/schemas/wire-sha256/{typeHash}?domain=&fqni=} for Strategy {@code 0x07}
     * per-{@code :Type} wire digest resolution.
     *
     * @param ctx Javalin HTTP context
     */
    public void handleGetByWireSha256(Context ctx) {
        Optional<WireRepresentation> repOpt = negotiateOrSend406(ctx);
        if (repOpt.isEmpty()) {
            return;
        }
        WireRepresentation rep = repOpt.get();

        if (authenticateOrSend401(ctx, rep, false).isEmpty()) {
            return;
        }

        String typeHash = ctx.pathParam("typeHash");
        if (!HEX_64_PATTERN.matcher(typeHash).matches()) {
            sendProtocolError(
                ctx,
                rep,
                400,
                ProtocolErrorCode.BAD_REQUEST,
                "Invalid Strategy 0x07 wire digest; expected a 64-character hexadecimal SHA-256 string."
            );
            return;
        }

        WireLookupResult result = engine.resolveByWireSha256(
            typeHash.toLowerCase(Locale.ROOT),
            readQueryParam(ctx, "domain"),
            readQueryParam(ctx, "fqni")
        );
        processWireLookupResult(ctx, rep, result);
    }

    /**
     * Handles {@code GET /api/v1/schemas/wire-uuid/{uuid}?domain=&fqni=} for Strategy {@code 0x06}
     * per-{@code :Type} UUIDv8 wire digest resolution.
     *
     * @param ctx Javalin HTTP context
     */
    public void handleGetByWireUuid(Context ctx) {
        Optional<WireRepresentation> repOpt = negotiateOrSend406(ctx);
        if (repOpt.isEmpty()) {
            return;
        }
        WireRepresentation rep = repOpt.get();

        if (authenticateOrSend401(ctx, rep, false).isEmpty()) {
            return;
        }

        String uuid = ctx.pathParam("uuid");
        if (!LOWERCASE_UUID_PATTERN.matcher(uuid).matches()) {
            sendProtocolError(
                ctx,
                rep,
                400,
                ProtocolErrorCode.BAD_REQUEST,
                "Invalid Strategy 0x06 wire UUIDv8; expected a 36-character lowercase hexadecimal UUID."
            );
            return;
        }

        WireLookupResult result = engine.resolveByWireUuid(
            uuid,
            readQueryParam(ctx, "domain"),
            readQueryParam(ctx, "fqni")
        );
        processWireLookupResult(ctx, rep, result);
    }

    // =========================================================================
    // ROUTE 11 & 12: PUT /api/v1/sandbox/schemas/{name} & POST /api/v1/sandbox/reset
    // =========================================================================

    /**
     * Handles {@code PUT /api/v1/sandbox/schemas/{name}} in {@link RegistryMode#LOCAL_SANDBOX} mode
     * (returning {@code 404 Not Found} when running in {@link RegistryMode#IMMUTABLE}).
     *
     * @param ctx Javalin HTTP context
     */
    public void handleSandboxRebind(Context ctx) {
        Optional<WireRepresentation> repOpt = negotiateOrSend406(ctx);
        if (repOpt.isEmpty()) {
            return;
        }
        WireRepresentation rep = repOpt.get();

        if (engine.registryMode() != RegistryMode.LOCAL_SANDBOX) {
            sendProtocolError(
                ctx,
                rep,
                404,
                ProtocolErrorCode.NOT_FOUND,
                "Sandbox endpoints are disabled in IMMUTABLE registry mode."
            );
            return;
        }

        Optional<AuthPrincipal> principalOpt = authenticateOrSend401(ctx, rep, true);
        if (principalOpt.isEmpty()) {
            return;
        }
        AuthPrincipal principal = principalOpt.get();

        Optional<String> ifMatchOpt = readHeader(ctx, RepoHttpHeaders.IF_MATCH_CAS);
        if (ifMatchOpt.isEmpty() || !HEX_64_PATTERN.matcher(ifMatchOpt.get().trim()).matches()) {
            sendProtocolError(
                ctx,
                rep,
                400,
                ProtocolErrorCode.BAD_REQUEST,
                "Sandbox rebind requires a valid 64-character hexadecimal If-Match-CAS header."
            );
            return;
        }
        String ifMatchCas = ifMatchOpt.get().trim().toLowerCase(Locale.ROOT);

        WriteContentTypeDecision ctDecision = RepoContentNegotiation.classifyDualWriteContentType(readContentType(ctx));
        String schemaName = ctx.pathParam("name");
        SandboxRebindRequest rebindRequest;

        switch (ctDecision) {
            case WriteContentTypeDecision.Unsupported() -> {
                sendProtocolError(
                    ctx,
                    rep,
                    415,
                    ProtocolErrorCode.UNSUPPORTED_MEDIA_TYPE,
                    "Request Content-Type must be application/stvn or application/stvn-bin."
                );
                return;
            }
            case WriteContentTypeDecision.BinarySchema() -> {
                byte[] binaryBytes = readBodyBytes(ctx);
                if (verifyBinaryIngressOrSendError(ctx, rep, binaryBytes).isEmpty()) {
                    return;
                }
                rebindRequest = new SandboxRebindRequest(
                    schemaName,
                    ifMatchCas,
                    Optional.empty(),
                    Optional.of(binaryBytes),
                    readHeader(ctx, RepoHttpHeaders.X_STVN_EXPECTED_CAS),
                    readHeader(ctx, RepoHttpHeaders.X_STVN_SUPERSEDES_CAS),
                    principal
                );
            }
            case WriteContentTypeDecision.TextSchema() -> {
                String sourceText = readBodyText(ctx);
                Optional<CompileDiagnostic> perimeterFault = checkTextPerimeterBounds(sourceText);
                if (perimeterFault.isPresent()) {
                    sendValidationFailed(ctx, rep, List.of(perimeterFault.get()));
                    return;
                }
                rebindRequest = new SandboxRebindRequest(
                    schemaName,
                    ifMatchCas,
                    Optional.of(sourceText),
                    Optional.empty(),
                    readHeader(ctx, RepoHttpHeaders.X_STVN_EXPECTED_CAS),
                    readHeader(ctx, RepoHttpHeaders.X_STVN_SUPERSEDES_CAS),
                    principal
                );
            }
        }

        SandboxRebindResult result = engine.rebindSandboxSchema(rebindRequest);
        switch (result) {
            case SandboxRebindResult.Rebound(var receipt) -> {
                ctx.header(RepoHttpHeaders.X_STVN_WARNINGS_COUNT, String.valueOf(receipt.warnings().size()));
                sendControlPlane(ctx, 200, rep, RepoApiWireCodec.encodeSandboxRebindReceipt(rep, receipt));
            }
            case SandboxRebindResult.NotFound(var message) ->
                sendProtocolError(ctx, rep, 404, ProtocolErrorCode.NOT_FOUND, message);
            case SandboxRebindResult.StaleCas(var detail) ->
                sendErrorEnvelope(ctx, rep, 409, new RepoErrorEnvelope.Conflict(new ConflictError.SchemaConflict(detail)));
            case SandboxRebindResult.AliasConflict(var detail) ->
                sendErrorEnvelope(ctx, rep, 409, new RepoErrorEnvelope.Conflict(new ConflictError.AliasConflict(detail)));
            case SandboxRebindResult.ValidationError(var diagnostics) ->
                sendValidationFailed(ctx, rep, diagnostics);
            case SandboxRebindResult.DomainForbidden(var error) ->
                sendErrorEnvelope(ctx, rep, 403, new RepoErrorEnvelope.DomainForbidden(error));
            case SandboxRebindResult.StorageUnavailable(var message) ->
                sendProtocolError(ctx, rep, 503, ProtocolErrorCode.STORAGE_UNAVAILABLE, message);
        }
    }

    /**
     * Handles {@code POST /api/v1/sandbox/reset} in {@link RegistryMode#LOCAL_SANDBOX} mode
     * (returning {@code 404 Not Found} when running in {@link RegistryMode#IMMUTABLE}).
     *
     * @param ctx Javalin HTTP context
     */
    public void handleSandboxReset(Context ctx) {
        Optional<WireRepresentation> repOpt = negotiateOrSend406(ctx);
        if (repOpt.isEmpty()) {
            return;
        }
        WireRepresentation rep = repOpt.get();

        if (engine.registryMode() != RegistryMode.LOCAL_SANDBOX) {
            sendProtocolError(
                ctx,
                rep,
                404,
                ProtocolErrorCode.NOT_FOUND,
                "Sandbox endpoints are disabled in IMMUTABLE registry mode."
            );
            return;
        }

        if (authenticateOrSend401(ctx, rep, true).isEmpty()) {
            return;
        }

        Optional<String> confirmOpt = readHeader(ctx, RepoHttpHeaders.X_STVN_CONFIRM_SANDBOX_RESET);
        if (confirmOpt.isEmpty() || !"true".equalsIgnoreCase(confirmOpt.get().trim())) {
            sendProtocolError(
                ctx,
                rep,
                400,
                ProtocolErrorCode.BAD_REQUEST,
                "Sandbox reset requires header 'X-STVN-Confirm-Sandbox-Reset: true'."
            );
            return;
        }

        try {
            SandboxResetReceipt receipt = engine.resetSandbox();
            sendControlPlane(ctx, 200, rep, RepoApiWireCodec.encodeSandboxResetReceipt(rep, receipt));
        } catch (UncheckedIOException e) {
            sendProtocolError(
                ctx,
                rep,
                503,
                ProtocolErrorCode.STORAGE_UNAVAILABLE,
                "Physical CAS storage failed while archiving sandbox shards."
            );
        } catch (RuntimeException e) {
            sendProtocolError(
                ctx,
                rep,
                503,
                ProtocolErrorCode.STORAGE_UNAVAILABLE,
                "Relational catalog failed while resetting sandbox tables."
            );
        }
    }

    /**
     * Pure-STVN {@code 404} fallback handler formatting unmatched routes as {@link ProtocolErrorCode#NOT_FOUND}.
     *
     * @param ctx Javalin HTTP context
     */
    public void handleFallbackNotFound(Context ctx) {
        if (Boolean.TRUE.equals(ctx.attribute(ATTR_RESPONSE_WRITTEN))) {
            return;
        }
        Optional<WireRepresentation> repOpt = negotiateOrSend406(ctx);
        if (repOpt.isEmpty()) {
            return;
        }
        sendProtocolError(
            ctx,
            repOpt.get(),
            404,
            ProtocolErrorCode.NOT_FOUND,
            "Requested repository endpoint '" + ctx.path() + "' was not found."
        );
    }

    // =========================================================================
    // INTERNAL PURE-STVN NEGOTIATION, VALIDATION & RESPONSE HELPERS
    // =========================================================================

    private void processPublishResult(Context ctx, WireRepresentation rep, PublishResult result) {
        switch (result) {
            case PublishResult.Success(var metadata, var warnings) -> {
                SchemaCatalogEntry entry = metadata.withWarningsCount(warnings.size()).toCatalogEntry();
                ctx.header(RepoHttpHeaders.LOCATION, "/api/v1/schemas/" + entry.schemaName());
                ctx.header(RepoHttpHeaders.X_STVN_WARNINGS_COUNT, String.valueOf(entry.warningsCount()));
                sendControlPlane(ctx, 201, rep, RepoApiWireCodec.encodeSchemaCatalogEntry(rep, entry));
            }
            case PublishResult.IdempotentCollision(var metadata) -> {
                SchemaCatalogEntry entry = metadata.toCatalogEntry();
                ctx.header(RepoHttpHeaders.X_STVN_WARNINGS_COUNT, String.valueOf(entry.warningsCount()));
                sendControlPlane(ctx, 200, rep, RepoApiWireCodec.encodeSchemaCatalogEntry(rep, entry));
            }
            case PublishResult.DryRun(var verdict) -> {
                ctx.header(RepoHttpHeaders.X_STVN_WARNINGS_COUNT, String.valueOf(verdict.nonBlockingWarnings().size()));
                sendControlPlane(ctx, 200, rep, RepoApiWireCodec.encodeDryRunVerdict(rep, verdict));
            }
            case PublishResult.IndexingDeferred(var metadata) -> {
                SchemaCatalogEntry entry = metadata.toCatalogEntry();
                ctx.header(RepoHttpHeaders.X_STVN_WARNINGS_COUNT, String.valueOf(entry.warningsCount()));
                sendControlPlane(ctx, 202, rep, RepoApiWireCodec.encodeSchemaCatalogEntry(rep, entry));
            }
            case PublishResult.SchemaConflict conflict ->
                sendErrorEnvelope(
                    ctx,
                    rep,
                    409,
                    new RepoErrorEnvelope.Conflict(new ConflictError.SchemaConflict(conflict.toProtocolDetail()))
                );
            case PublishResult.AliasConflict(var submitted, var existing, var hash) ->
                sendErrorEnvelope(
                    ctx,
                    rep,
                    409,
                    new RepoErrorEnvelope.Conflict(
                        new ConflictError.AliasConflict(new AliasConflictDetail(submitted, existing, hash))
                    )
                );
            case PublishResult.ValidationError(var diagnostics) ->
                sendValidationFailed(ctx, rep, diagnostics);
            case PublishResult.DomainForbidden(var error) ->
                sendErrorEnvelope(ctx, rep, 403, new RepoErrorEnvelope.DomainForbidden(error));
            case PublishResult.StorageUnavailable(var message) ->
                sendProtocolError(ctx, rep, 503, ProtocolErrorCode.STORAGE_UNAVAILABLE, message);
        }
    }

    private void processWireLookupResult(Context ctx, WireRepresentation rep, WireLookupResult result) {
        switch (result) {
            case WireLookupResult.UniqueMatch(var entry, var matchedFqni, var definitionsSource) ->
                sendDefinitionsPayload(ctx, rep, entry.casHash(), entry.schemaName(), definitionsSource, Optional.of(matchedFqni));
            case WireLookupResult.NotFound(var lookupKey) ->
                sendProtocolError(
                    ctx,
                    rep,
                    404,
                    ProtocolErrorCode.NOT_FOUND,
                    "No cataloged schema exports a nominal type matching wire digest '" + lookupKey + "'."
                );
            case WireLookupResult.Ambiguous(var error) ->
                sendErrorEnvelope(ctx, rep, 409, new RepoErrorEnvelope.AmbiguousWireType(error));
            case WireLookupResult.StorageUnavailable(var message) ->
                sendProtocolError(ctx, rep, 503, ProtocolErrorCode.STORAGE_UNAVAILABLE, message);
        }
    }

    private void serveCasShardPayload(
            Context ctx,
            WireRepresentation rep,
            String casHash,
            String fallbackSchemaName,
            Optional<String> matchedSymbolFqni
    ) {
        Optional<byte[]> envelopeOpt;
        try {
            envelopeOpt = casStoragePort.read(casHash);
        } catch (UncheckedIOException e) {
            sendProtocolError(
                ctx,
                rep,
                503,
                ProtocolErrorCode.STORAGE_UNAVAILABLE,
                "Physical CAS storage failed while reading shard '" + casHash + "'."
            );
            return;
        }

        if (envelopeOpt.isEmpty()) {
            sendProtocolError(
                ctx,
                rep,
                404,
                ProtocolErrorCode.NOT_FOUND,
                "CAS shard '" + casHash + "' was not found."
            );
            return;
        }

        String envelopeText = new String(envelopeOpt.get(), StandardCharsets.UTF_8);
        String definitionsSource = StvnCasPackager.unpackSourceText(envelopeText).orElse(envelopeText);
        sendDefinitionsPayload(ctx, rep, casHash, fallbackSchemaName, definitionsSource, matchedSymbolFqni);
    }

    private void sendDefinitionsPayload(
            Context ctx,
            WireRepresentation rep,
            String casHash,
            String schemaFileName,
            String definitionsSource,
            Optional<String> matchedSymbolFqni
    ) {
        ctx.attribute(ATTR_RESPONSE_WRITTEN, Boolean.TRUE);
        ctx.header(RepoHttpHeaders.X_STVN_DOCUMENT_CAS, casHash);
        ctx.header(RepoHttpHeaders.ETAG, "\"" + casHash + "\"");
        matchedSymbolFqni.ifPresent(fqni -> ctx.header(RepoHttpHeaders.X_STVN_SYMBOL_FQNI, fqni));

        if (rep == WireRepresentation.STVN_BINARY) {
            byte[] binaryResponse = RepoApiWireCodec.encodeDefinitionsBinary0x88(definitionsSource, schemaFileName);
            ctx.status(200);
            ctx.contentType(RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1);
            ctx.result(binaryResponse);
        } else {
            ctx.status(200);
            ctx.contentType(RepoMediaTypes.APPLICATION_STVN_UTF8);
            ctx.result(definitionsSource);
        }
    }

    private Optional<StvnBinaryDecoder.RootPointer> verifyBinaryIngressOrSendError(
            Context ctx,
            WireRepresentation rep,
            byte[] binaryBytes
    ) {
        if (binaryBytes.length == 0) {
            sendProtocolError(
                ctx,
                rep,
                400,
                ProtocolErrorCode.BAD_REQUEST,
                "Binary payload must not be empty."
            );
            return Optional.empty();
        }

        if (binaryBytes.length > StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES) {
            sendValidationFailed(ctx, rep, List.of(CompileDiagnostic.ofCode(
                "E012",
                DiagnosticBag.ERR_CAPACITY_OVERFLOW,
                "Binary payload exceeds maximum wire frame size: " + StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES + " bytes",
                1,
                0,
                StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES,
                binaryBytes.length
            )));
            return Optional.empty();
        }

        if (binaryBytes.length < 5
            || binaryBytes[0] != (byte) 'S'
            || binaryBytes[1] != (byte) 'T'
            || binaryBytes[2] != (byte) 'V'
            || binaryBytes[3] != (byte) 'N') {
            sendProtocolError(
                ctx,
                rep,
                400,
                ProtocolErrorCode.BAD_REQUEST,
                "Invalid STVN binary preamble; magic bytes must equal 'STVN'."
            );
            return Optional.empty();
        }

        try {
            byte controlByte = binaryBytes[4];
            boolean hasTrailer = (controlByte & 0x80) != 0;
            if (hasTrailer) {
                if (binaryBytes.length < 9) {
                    throw new MalformedPayloadException(
                        "Buffer too small for STVN binary with CRC-32C trailer: requires at least 9 bytes, found "
                            + binaryBytes.length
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
                throw new UnsupportedEncodingStrategyException(
                    "Strategy 0x7 is reserved for multi-byte header extension"
                );
            }

            int identityStrategyCode = controlByte & 0x0F;
            if (identityStrategyCode != 0x08) {
                sendValidationFailed(ctx, rep, List.of(CompileDiagnostic.ofCode(
                    "E028",
                    StvnCatalogSchemaValidator.ERR_UNSUPPORTED_STRATEGY,
                    "Binary schema uploads must use Ephemeral Strategy (0x8); received: 0x"
                        + Integer.toHexString(identityStrategyCode).toUpperCase(Locale.ROOT),
                    1,
                    4,
                    4,
                    5
                )));
                return Optional.empty();
            }

            return Optional.of(StvnBinaryDecoder.open(ByteBuffer.wrap(binaryBytes)));
        } catch (MalformedPayloadException e) {
            String msg = Optional.ofNullable(e.getMessage()).filter(m -> !m.isEmpty())
                .orElse("Malformed binary payload");
            sendValidationFailed(ctx, rep, List.of(CompileDiagnostic.ofCode(
                "E028",
                StvnVocabulary.ERR_MALFORMED_PAYLOAD,
                msg,
                1,
                0,
                0,
                binaryBytes.length
            )));
            return Optional.empty();
        } catch (UnsupportedEncodingStrategyException e) {
            String msg = Optional.ofNullable(e.getMessage()).filter(m -> !m.isEmpty())
                .orElse("Unsupported binary encoding strategy");
            sendValidationFailed(ctx, rep, List.of(CompileDiagnostic.ofCode(
                "E028",
                StvnCatalogSchemaValidator.ERR_UNSUPPORTED_STRATEGY,
                msg,
                1,
                4,
                4,
                5
            )));
            return Optional.empty();
        } catch (IllegalArgumentException e) {
            String msg = Optional.ofNullable(e.getMessage()).filter(m -> !m.isEmpty())
                .orElse("Invalid STVN binary payload");
            sendProtocolError(ctx, rep, 400, ProtocolErrorCode.BAD_REQUEST, msg);
            return Optional.empty();
        } catch (RuntimeException e) {
            String msg = Optional.ofNullable(e.getMessage()).filter(m -> !m.isEmpty())
                .orElse("Failed to decode binary payload");
            sendValidationFailed(ctx, rep, List.of(CompileDiagnostic.ofCode(
                "E028",
                StvnVocabulary.ERR_MALFORMED_PAYLOAD,
                msg,
                1,
                0,
                0,
                binaryBytes.length
            )));
            return Optional.empty();
        }
    }

    private static Optional<CompileDiagnostic> checkTextPerimeterBounds(String sourceText) {
        int usvCount = sourceText.codePointCount(0, sourceText.length());
        if (BigInteger.valueOf(usvCount).compareTo(StvnVocabulary.DEFAULT_MAX_SIZE) > 0) {
            int bound = StvnVocabulary.DEFAULT_MAX_SIZE.intValueExact();
            return Optional.of(CompileDiagnostic.ofCode(
                "E012",
                DiagnosticBag.ERR_CAPACITY_OVERFLOW,
                "Payload exceeds maximum character cardinality: " + StvnVocabulary.DEFAULT_MAX_SIZE + " code points",
                1,
                0,
                Math.min(bound, usvCount),
                usvCount
            ));
        }
        if (sourceText.getBytes(StandardCharsets.UTF_8).length > StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES) {
            return Optional.of(CompileDiagnostic.ofCode(
                "E012",
                DiagnosticBag.ERR_CAPACITY_OVERFLOW,
                "UTF-8 payload exceeds maximum wire frame size: " + StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES + " bytes",
                1,
                0,
                0,
                usvCount
            ));
        }
        return Optional.empty();
    }

    private Optional<WireRepresentation> negotiateOrSend406(Context ctx) {
        AcceptDecision decision = RepoContentNegotiation.negotiateAccept(readHeader(ctx, RepoHttpHeaders.ACCEPT));
        return switch (decision) {
            case AcceptDecision.Selected(var representation) -> Optional.of(representation);
            case AcceptDecision.NotAcceptable(var rawAccept) -> {
                // Refinement #3: Respond with HTTP 406, Content-Type: application/stvn; charset=utf-8, and textual #5 :ProtocolError
                RepoErrorEnvelope envelope = new RepoErrorEnvelope.Protocol(
                    ProtocolError.of(
                        ProtocolErrorCode.NOT_ACCEPTABLE,
                        "Requested Accept media type '" + rawAccept
                            + "' is not supported; use application/stvn-bin or application/stvn."
                    )
                );
                ctx.attribute(ATTR_RESPONSE_WRITTEN, Boolean.TRUE);
                ctx.status(406);
                ctx.contentType(RepoMediaTypes.APPLICATION_STVN_UTF8);
                ctx.result(RepoApiWireCodec.encodeErrorEnvelopeText(envelope));
                yield Optional.empty();
            }
        };
    }

    private Optional<AuthPrincipal> authenticateOrSend401(
            Context ctx,
            WireRepresentation rep,
            boolean writeOperation
    ) {
        AuthDecision decision = authPort.authenticate(readHeader(ctx, RepoHttpHeaders.AUTHORIZATION), writeOperation);
        return switch (decision) {
            case AuthDecision.Authenticated(var principal) -> Optional.of(principal);
            case AuthDecision.UnauthenticatedAnonymous() -> Optional.of(AuthPrincipal.ANONYMOUS);
            case AuthDecision.Unauthorized(var reason) -> {
                sendProtocolError(ctx, rep, 401, ProtocolErrorCode.UNAUTHORIZED, reason);
                yield Optional.empty();
            }
        };
    }

    private Optional<Boolean> parseDryRunHeaderOrSend400(Context ctx, WireRepresentation rep) {
        Optional<String> rawOpt = readHeader(ctx, RepoHttpHeaders.X_STVN_DRY_RUN);
        if (rawOpt.isEmpty() || rawOpt.get().isBlank()) {
            return Optional.of(Boolean.FALSE);
        }
        String trimmed = rawOpt.get().trim();
        if ("true".equalsIgnoreCase(trimmed)) {
            return Optional.of(Boolean.TRUE);
        }
        if ("false".equalsIgnoreCase(trimmed)) {
            return Optional.of(Boolean.FALSE);
        }
        sendProtocolError(
            ctx,
            rep,
            400,
            ProtocolErrorCode.BAD_REQUEST,
            "Header 'X-STVN-Dry-Run' must equal 'true' or 'false'."
        );
        return Optional.empty();
    }

    private void sendValidationFailed(Context ctx, WireRepresentation rep, List<CompileDiagnostic> diagnostics) {
        List<org.stvnadore.repository.protocol.CompileDiagnostic> wireList = diagnostics.isEmpty()
            ? List.of(org.stvnadore.repository.protocol.CompileDiagnostic.unlocated(
                "E002",
                StvnVocabulary.ERR_MALFORMED_SCHEMA,
                "Schema validation failed."
            ))
            : diagnostics.stream().map(CompileDiagnostic::toProtocol).toList();
        sendErrorEnvelope(ctx, rep, 422, new RepoErrorEnvelope.ValidationFailed(wireList));
    }

    private void sendProtocolError(
            Context ctx,
            WireRepresentation rep,
            int status,
            ProtocolErrorCode code,
            String message
    ) {
        sendErrorEnvelope(ctx, rep, status, new RepoErrorEnvelope.Protocol(ProtocolError.of(code, message)));
    }

    private void sendErrorEnvelope(
            Context ctx,
            WireRepresentation rep,
            int status,
            RepoErrorEnvelope envelope
    ) {
        sendControlPlane(ctx, status, rep, RepoApiWireCodec.encodeErrorEnvelope(rep, envelope));
    }

    private void sendControlPlane(
            Context ctx,
            int status,
            WireRepresentation rep,
            byte[] encodedBytes
    ) {
        ctx.attribute(ATTR_RESPONSE_WRITTEN, Boolean.TRUE);
        ctx.status(status);
        if (rep == WireRepresentation.STVN_BINARY) {
            ctx.contentType(RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1);
            ctx.result(encodedBytes);
        } else {
            ctx.contentType(RepoMediaTypes.APPLICATION_STVN_UTF8);
            ctx.result(new String(encodedBytes, StandardCharsets.UTF_8));
        }
    }

    // Tier 2 external Javalin Context null-quarantine accessors
    private static Optional<String> readContentType(Context ctx) {
        return Optional.ofNullable(ctx.contentType());
    }

    private static Optional<String> readHeader(Context ctx, String headerName) {
        return Optional.ofNullable(ctx.header(headerName));
    }

    private static Optional<String> readQueryParam(Context ctx, String paramName) {
        return Optional.ofNullable(ctx.queryParam(paramName));
    }

    private static String readBodyText(Context ctx) {
        return Optional.ofNullable(ctx.body()).orElse("");
    }

    private static byte[] readBodyBytes(Context ctx) {
        return Optional.ofNullable(ctx.bodyAsBytes()).orElseGet(() -> new byte[0]);
    }
}
