package org.stvnadore.repository.client;

import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.binary.StvnBinaryDecoder.RootPointer;
import org.stvnadore.core.binary.exceptions.StvnSerializationException;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnDocumentMeta;
import org.stvnadore.core.validation.CatalogValidationOutcome;
import org.stvnadore.core.validation.StvnCatalogSchemaValidator;
import org.stvnadore.repository.codec.RepoApiWireCodec;
import org.stvnadore.repository.codec.RepoContentNegotiation.WireRepresentation;
import org.stvnadore.repository.codec.RepoHttpHeaders;
import org.stvnadore.repository.codec.RepoMediaTypes;
import org.stvnadore.repository.protocol.CatalogPage;
import org.stvnadore.repository.protocol.CompileDiagnostic;
import org.stvnadore.repository.protocol.ConflictError;
import org.stvnadore.repository.protocol.DryRunVerdict;
import org.stvnadore.repository.protocol.RepoErrorEnvelope;
import org.stvnadore.repository.protocol.SandboxRebindReceipt;
import org.stvnadore.repository.protocol.SandboxResetReceipt;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;
import org.stvnadore.repository.protocol.SchemaDetail;
import org.stvnadore.repository.protocol.ServerHealth;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * Unshaded Pure-STVN Java 21 HTTP schema registry client covering all 12 {@code STVN-SPEC-REPO-03}
 * control-plane and data-plane routes with Tier 1 sealed VOP outcomes, offline cleartext Bearer
 * credential blocking, sub-{@code 100 ms} {@link BooleanSupplier} cancellation, and client-side
 * cryptographic Document CAS preimage verification.
 *
 * @since 2.1.0
 */
public final class StvnSchemaRegistryClient implements AutoCloseable {

    private static final long POLL_SLICE_MS = 50L;
    private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final BooleanSupplier THREAD_INTERRUPT_CHECK = () -> Thread.currentThread().isInterrupted();

    private final StvnRegistryClientConfig config;
    private final HttpClient httpClient;
    private final boolean ownsHttpClient;

    /**
     * Constructs a client owning a dedicated Java 21 {@link HttpClient} configured with
     * {@link StvnRegistryClientConfig#connectTimeout()} and {@link HttpClient.Redirect#NEVER}.
     *
     * @param config validated client configuration
     */
    public StvnSchemaRegistryClient(StvnRegistryClientConfig config) {
        this.config = config;
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(config.connectTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
        this.ownsHttpClient = true;
    }

    /**
     * Constructs a client delegating transport execution to a caller-managed {@link HttpClient}.
     * <p>
     * Calling {@link #close()} on this instance leaves {@code customHttpClient} open.
     *
     * @param config           validated client configuration
     * @param customHttpClient caller-managed HTTP client
     */
    public StvnSchemaRegistryClient(StvnRegistryClientConfig config, HttpClient customHttpClient) {
        this.config = config;
        this.httpClient = customHttpClient;
        this.ownsHttpClient = false;
    }

    /**
     * Returns the immutable configuration governing this client.
     *
     * @return client configuration
     */
    public StvnRegistryClientConfig config() {
        return config;
    }

    /**
     * Closes the underlying {@link HttpClient} when owned by this {@link StvnSchemaRegistryClient}.
     */
    @Override
    public void close() {
        if (!ownsHttpClient) {
            return;
        }
        if (Thread.currentThread().isInterrupted()) {
            httpClient.shutdownNow();
        } else {
            httpClient.close();
        }
    }

    // =========================================================================
    // 1. HEALTH & GOVERNANCE INTROSPECTION (GET /api/v1/health)
    // =========================================================================

    /**
     * Probes {@code GET /api/v1/health} using thread-interruption cancellation.
     *
     * @return total {@link HealthOutcome}
     */
    public HealthOutcome checkHealth() {
        return checkHealth(THREAD_INTERRUPT_CHECK);
    }

    /**
     * Probes {@code GET /api/v1/health} with responsive polling against {@code isCancelled}.
     *
     * @param isCancelled cancellation predicate (for example IntelliJ {@code ProgressIndicator::isCanceled})
     * @return total {@link HealthOutcome}
     */
    public HealthOutcome checkHealth(BooleanSupplier isCancelled) {
        URI uri = buildUri("/api/v1/health", List.of());
        Optional<String> tokenOpt = config.resolveBearerToken();
        if (config.isInsecureCleartextAuthBlocked(tokenOpt)) {
            return new HealthOutcome.InsecureTransportBlocked(uri.toString());
        }

        HttpRequest.Builder req = newBaseRequest(uri, config.preferredWireMode(), tokenOpt).GET();
        RawHttpOutcome raw = executeCancellable(uri, req.build(), tokenOpt, isCancelled);
        return switch (raw) {
            case RawHttpOutcome.Fault(var endpoint, var reason) ->
                new HealthOutcome.Unreachable(endpoint, reason);
            case RawHttpOutcome.Response(var endpoint, var response) ->
                decodeHealthResponse(endpoint, response);
        };
    }

    private HealthOutcome decodeHealthResponse(String endpoint, HttpResponse<byte[]> response) {
        int status = response.statusCode();
        Optional<WireRepresentation> modeOpt = resolveControlPlaneWireMode(response);

        if (status == 200 || status == 503) {
            if (modeOpt.isEmpty()) {
                return new HealthOutcome.ProtocolMismatch(
                    status,
                    "Registry health endpoint '" + endpoint + "' returned unsupported Content-Type."
                );
            }
            try {
                ServerHealth health = RepoApiWireCodec.decodeServerHealth(modeOpt.get(), response.body());
                if (status == 200 && health.databaseHealthy() && health.casWritable()) {
                    return new HealthOutcome.Healthy(health);
                }
                return new HealthOutcome.Unhealthy(health);
            } catch (StvnSerializationException | IllegalArgumentException ex) {
                return new HealthOutcome.ProtocolMismatch(
                    status,
                    "Failed to decode STVN ServerHealth response from '" + endpoint + "': " + sanitizeErrorDetail(ex)
                );
            }
        }

        if (status == 401) {
            return new HealthOutcome.AuthRequired(extractProtocolErrorMessage(
                response,
                modeOpt,
                "Registry rejected Bearer credentials with HTTP 401 Unauthorized."
            ));
        }

        String details = extractProtocolErrorMessage(
            response,
            modeOpt,
            "Unexpected HTTP status " + status + " from health endpoint '" + endpoint + "'."
        );
        return new HealthOutcome.ProtocolMismatch(status, details);
    }

    // =========================================================================
    // 2. SCHEMA PUBLICATION & DRY-RUN (POST /api/v1/schemas/{name} & /artifacts/binary/{name})
    // =========================================================================

    /**
     * Publishes a UTF-8 {@code .stvn_d} definitions schema with {@link PublishOptions#DEFAULT}.
     *
     * @param schemaName     target schema filename ({@code <name>.<domain>.stvn_d} or {@code <name>.stvn_d})
     * @param stvnDefsSource UTF-8 {@code .stvn_d} definitions source text
     * @return total {@link PublishOutcome}
     */
    public PublishOutcome publishTextSchema(String schemaName, String stvnDefsSource) {
        return publishTextSchema(schemaName, stvnDefsSource, PublishOptions.DEFAULT, THREAD_INTERRUPT_CHECK);
    }

    /**
     * Publishes or dry-runs a UTF-8 {@code .stvn_d} definitions schema with explicit {@link PublishOptions}.
     *
     * @param schemaName     target schema filename
     * @param stvnDefsSource UTF-8 {@code .stvn_d} definitions source text
     * @param options        expected CAS, supersession lineage, and dry-run options
     * @return total {@link PublishOutcome}
     */
    public PublishOutcome publishTextSchema(
        String schemaName,
        String stvnDefsSource,
        PublishOptions options
    ) {
        return publishTextSchema(schemaName, stvnDefsSource, options, THREAD_INTERRUPT_CHECK);
    }

    /**
     * Publishes or dry-runs a UTF-8 {@code .stvn_d} definitions schema with explicit {@link PublishOptions}
     * and {@code isCancelled} polling.
     *
     * @param schemaName     target schema filename
     * @param stvnDefsSource UTF-8 {@code .stvn_d} definitions source text
     * @param options        expected CAS, supersession lineage, and dry-run options
     * @param isCancelled    cancellation predicate
     * @return total {@link PublishOutcome}
     */
    public PublishOutcome publishTextSchema(
        String schemaName,
        String stvnDefsSource,
        PublishOptions options,
        BooleanSupplier isCancelled
    ) {
        return dispatchPublish(
            "/api/v1/schemas/" + encodeUriComponent(schemaName),
            RepoMediaTypes.APPLICATION_STVN_UTF8,
            stvnDefsSource.getBytes(StandardCharsets.UTF_8),
            options,
            List.of(),
            isCancelled
        );
    }

    /**
     * Executes offline Gate 1/2 validation and pretty-projection on a filesystem {@code .stvn_d}
     * or modular {@code .stvn_di} file before dispatching {@code POST /api/v1/schemas/{canonicalName}}
     * with {@code X-STVN-Expected-CAS}.
     *
     * @param schemaFile target {@code .stvn_d} or {@code .stvn_di} file on disk
     * @param options    publication options (client-computed {@code casHash} is supplied automatically when {@code expectedCasHash} is empty)
     * @return total {@link PublishOutcome} (returning {@link PublishOutcome.ValidationRejected} offline on Gate 1/2 errors)
     */
    public PublishOutcome publishPreparedFile(Path schemaFile, PublishOptions options) {
        return publishPreparedFile(schemaFile, options, THREAD_INTERRUPT_CHECK);
    }

    /**
     * Executes offline Gate 1/2 validation and pretty-projection on a filesystem {@code .stvn_d}
     * or modular {@code .stvn_di} file with {@code isCancelled} polling.
     *
     * @param schemaFile  target {@code .stvn_d} or {@code .stvn_di} file on disk
     * @param options     publication options
     * @param isCancelled cancellation predicate
     * @return total {@link PublishOutcome}
     */
    public PublishOutcome publishPreparedFile(
        Path schemaFile,
        PublishOptions options,
        BooleanSupplier isCancelled
    ) {
        CatalogValidationOutcome preflight;
        try {
            preflight = StvnCatalogSchemaValidator.prepareForPublication(schemaFile);
        } catch (IOException ioEx) {
            return new PublishOutcome.TransportFailure(
                schemaFile.toAbsolutePath().normalize().toString(),
                "Failed to read local schema file: " + sanitizeErrorDetail(ioEx)
            );
        }
        return publishValidatedOutcome(preflight, options, isCancelled);
    }

    /**
     * Executes offline Gate 1/2 validation and pretty-projection on an in-memory virtual workspace
     * (such as unsaved IntelliJ editor buffers) before publishing {@code <name>.<domain>.stvn_d}.
     *
     * @param workspace      virtual workspace mapping normalized file paths to UTF-8 STVN contents
     * @param entryPointPath target {@code .stvn_d} or {@code .stvn_di} entry point path inside {@code workspace}
     * @param options        publication options
     * @param isCancelled    cancellation predicate
     * @return total {@link PublishOutcome}
     */
    public PublishOutcome publishWorkspaceSchema(
        Map<String, String> workspace,
        String entryPointPath,
        PublishOptions options,
        BooleanSupplier isCancelled
    ) {
        CatalogValidationOutcome preflight;
        try {
            preflight = StvnCatalogSchemaValidator.prepareForPublication(workspace, entryPointPath);
        } catch (IllegalArgumentException ex) {
            return new PublishOutcome.ValidationRejected(List.of(
                CompileDiagnostic.unlocated("E002", StvnVocabulary.ERR_MALFORMED_SCHEMA, sanitizeErrorDetail(ex))
            ));
        }
        return publishValidatedOutcome(preflight, options, isCancelled);
    }

    private PublishOutcome publishValidatedOutcome(
        CatalogValidationOutcome preflight,
        PublishOptions options,
        BooleanSupplier isCancelled
    ) {
        return switch (preflight) {
            case CatalogValidationOutcome.Rejected rejected -> new PublishOutcome.ValidationRejected(
                rejected.errors().stream().map(CompileDiagnostic::fromStvnDiagnostic).toList()
            );
            case CatalogValidationOutcome.Valid valid -> {
                Optional<String> effectiveExpectedCas = options.expectedCasHash().isPresent()
                    ? options.expectedCasHash()
                    : Optional.of(valid.casHash());
                PublishOptions effectiveOptions = PublishOptions.of(
                    effectiveExpectedCas,
                    options.supersedesCasHash(),
                    options.dryRun()
                );
                List<CompileDiagnostic> localWarnings = valid.warnings().stream()
                    .map(CompileDiagnostic::fromStvnDiagnostic)
                    .toList();
                yield dispatchPublish(
                    "/api/v1/schemas/" + encodeUriComponent(valid.canonicalSchemaName()),
                    RepoMediaTypes.APPLICATION_STVN_UTF8,
                    valid.publishableSource().getBytes(StandardCharsets.UTF_8),
                    effectiveOptions,
                    localWarnings,
                    isCancelled
                );
            }
        };
    }

    /**
     * Publishes a Strategy {@code 0x08} ({@code 0x88}) {@code .stvn_bd} binary definitions frame
     * to {@code POST /api/v1/schemas/{name}} with {@link PublishOptions#DEFAULT}.
     *
     * @param schemaName  target schema filename ({@code <name>.<domain>.stvn_bd} or {@code .stvn_d})
     * @param stvnBdBytes Strategy {@code 0x08} binary definitions frame bytes
     * @return total {@link PublishOutcome}
     */
    public PublishOutcome publishBinarySchema(String schemaName, byte[] stvnBdBytes) {
        return publishBinarySchema(schemaName, stvnBdBytes, PublishOptions.DEFAULT, THREAD_INTERRUPT_CHECK);
    }

    /**
     * Publishes or dry-runs a Strategy {@code 0x08} ({@code 0x88}) {@code .stvn_bd} binary definitions frame
     * to {@code POST /api/v1/schemas/{name}}.
     *
     * @param schemaName  target schema filename
     * @param stvnBdBytes Strategy {@code 0x08} binary definitions frame bytes
     * @param options     publication options
     * @param isCancelled cancellation predicate
     * @return total {@link PublishOutcome}
     */
    public PublishOutcome publishBinarySchema(
        String schemaName,
        byte[] stvnBdBytes,
        PublishOptions options,
        BooleanSupplier isCancelled
    ) {
        return dispatchPublish(
            "/api/v1/schemas/" + encodeUriComponent(schemaName),
            RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1,
            stvnBdBytes,
            options,
            List.of(),
            isCancelled
        );
    }

    /**
     * Publishes or dry-runs a Strategy {@code 0x08} ({@code 0x88}) {@code .stvn_bd} binary definitions frame
     * to the dedicated binary ingress route {@code POST /api/v1/artifacts/binary/{name}}.
     *
     * @param schemaName  target binary schema filename ({@code <name>.<domain>.stvn_bd})
     * @param stvnBdBytes Strategy {@code 0x08} binary definitions frame bytes
     * @param options     publication options
     * @param isCancelled cancellation predicate
     * @return total {@link PublishOutcome}
     */
    public PublishOutcome publishDedicatedBinaryArtifact(
        String schemaName,
        byte[] stvnBdBytes,
        PublishOptions options,
        BooleanSupplier isCancelled
    ) {
        return dispatchPublish(
            "/api/v1/artifacts/binary/" + encodeUriComponent(schemaName),
            RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1,
            stvnBdBytes,
            options,
            List.of(),
            isCancelled
        );
    }

    private PublishOutcome dispatchPublish(
        String routePath,
        String requestContentType,
        byte[] requestBody,
        PublishOptions options,
        List<CompileDiagnostic> preflightWarnings,
        BooleanSupplier isCancelled
    ) {
        URI uri = buildUri(routePath, List.of());
        Optional<String> tokenOpt = config.resolveBearerToken();
        if (config.isInsecureCleartextAuthBlocked(tokenOpt)) {
            return new PublishOutcome.InsecureTransportBlocked(uri.toString());
        }

        HttpRequest.Builder req = newBaseRequest(uri, config.preferredWireMode(), tokenOpt)
            .header(RepoHttpHeaders.CONTENT_TYPE, requestContentType);
        options.expectedCasHash()
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .ifPresent(cas -> req.header(RepoHttpHeaders.X_STVN_EXPECTED_CAS, cas));
        options.supersedesCasHash()
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .ifPresent(sup -> req.header(RepoHttpHeaders.X_STVN_SUPERSEDES_CAS, sup));
        if (options.dryRun()) {
            req.header(RepoHttpHeaders.X_STVN_DRY_RUN, "true");
        }
        req.POST(HttpRequest.BodyPublishers.ofByteArray(requestBody));

        RawHttpOutcome raw = executeCancellable(uri, req.build(), tokenOpt, isCancelled);
        return switch (raw) {
            case RawHttpOutcome.Fault(var endpoint, var reason) ->
                new PublishOutcome.TransportFailure(endpoint, reason);
            case RawHttpOutcome.Response(var endpoint, var response) ->
                decodePublishResponse(endpoint, response, options.dryRun(), preflightWarnings);
        };
    }

    private PublishOutcome decodePublishResponse(
        String endpoint,
        HttpResponse<byte[]> response,
        boolean dryRunRequested,
        List<CompileDiagnostic> preflightWarnings
    ) {
        int status = response.statusCode();
        Optional<WireRepresentation> modeOpt = resolveControlPlaneWireMode(response);

        try {
            if (status == 201) {
                WireRepresentation mode = requireControlPlaneMode(modeOpt, endpoint, status);
                SchemaCatalogEntry entry = RepoApiWireCodec.decodeSchemaCatalogEntry(mode, response.body());
                return new PublishOutcome.Created(entry, preflightWarnings);
            }
            if (status == 200) {
                WireRepresentation mode = requireControlPlaneMode(modeOpt, endpoint, status);
                if (dryRunRequested) {
                    DryRunVerdict verdict = RepoApiWireCodec.decodeDryRunVerdict(mode, response.body());
                    return new PublishOutcome.DryRunReady(verdict);
                }
                SchemaCatalogEntry entry = RepoApiWireCodec.decodeSchemaCatalogEntry(mode, response.body());
                return new PublishOutcome.IdempotentMatch(entry);
            }
            if (status == 202) {
                WireRepresentation mode = requireControlPlaneMode(modeOpt, endpoint, status);
                SchemaCatalogEntry entry = RepoApiWireCodec.decodeSchemaCatalogEntry(mode, response.body());
                return new PublishOutcome.IndexingDeferred(entry);
            }

            Optional<RepoErrorEnvelope> envelopeOpt = tryDecodeErrorEnvelope(modeOpt, response.body());
            if (envelopeOpt.isPresent()) {
                return mapEnvelopeToPublishOutcome(endpoint, status, envelopeOpt.get());
            }

            if (status == 401) {
                return new PublishOutcome.AuthenticationFailed("Registry rejected Bearer credentials with HTTP 401 Unauthorized.");
            }
            if (status >= 500) {
                return new PublishOutcome.ServerStorageFailure(
                    status,
                    "Registry server failed with HTTP status " + status + "."
                );
            }
            return new PublishOutcome.TransportFailure(
                endpoint,
                "Unexpected non-STVN HTTP status " + status + " from registry endpoint."
            );
        } catch (StvnSerializationException | IllegalArgumentException ex) {
            return new PublishOutcome.TransportFailure(
                endpoint,
                "Failed to decode STVN control-plane publish response: " + sanitizeErrorDetail(ex)
            );
        }
    }

    private static PublishOutcome mapEnvelopeToPublishOutcome(
        String endpoint,
        int status,
        RepoErrorEnvelope envelope
    ) {
        return switch (envelope) {
            case RepoErrorEnvelope.ValidationFailed(var diagnostics) ->
                new PublishOutcome.ValidationRejected(diagnostics);
            case RepoErrorEnvelope.Conflict(var conflict) -> switch (conflict) {
                case ConflictError.SchemaConflict(var detail) -> new PublishOutcome.SchemaConflict(detail);
                case ConflictError.AliasConflict(var detail) -> new PublishOutcome.AliasConflict(detail);
            };
            case RepoErrorEnvelope.DomainForbidden(var error) ->
                new PublishOutcome.DomainForbidden(error);
            case RepoErrorEnvelope.AmbiguousWireType(var error) ->
                new PublishOutcome.TransportFailure(
                    endpoint,
                    "Unexpected AmbiguousWireTypeError on publish route for key '" + error.lookupKey() + "'."
                );
            case RepoErrorEnvelope.Protocol(var error) -> {
                if (status == 401) {
                    yield new PublishOutcome.AuthenticationFailed(error.message());
                }
                if (status >= 500) {
                    yield new PublishOutcome.ServerStorageFailure(status, error.message());
                }
                yield new PublishOutcome.TransportFailure(
                    endpoint,
                    "Protocol error [" + error.errorCode() + "] (HTTP " + status + "): " + error.message()
                );
            }
        };
    }

    // =========================================================================
    // 3. CATALOG DISCOVERY & SCHEMA DETAIL (GET /api/v1/schemas, /{name}, /shapes/{sig})
    // =========================================================================

    /**
     * Lists cataloged schemas via {@code GET /api/v1/schemas} using {@link CatalogQuery#firstPage()}.
     *
     * @return total {@link CatalogListOutcome}
     */
    public CatalogListOutcome listSchemas() {
        return listSchemas(CatalogQuery.firstPage(), THREAD_INTERRUPT_CHECK);
    }

    /**
     * Lists cataloged schemas via {@code GET /api/v1/schemas} with explicit pagination and filter parameters.
     *
     * @param query pagination and filter query
     * @return total {@link CatalogListOutcome}
     */
    public CatalogListOutcome listSchemas(CatalogQuery query) {
        return listSchemas(query, THREAD_INTERRUPT_CHECK);
    }

    /**
     * Lists cataloged schemas via {@code GET /api/v1/schemas} with {@code isCancelled} polling.
     *
     * @param query       pagination and filter query
     * @param isCancelled cancellation predicate
     * @return total {@link CatalogListOutcome}
     */
    public CatalogListOutcome listSchemas(CatalogQuery query, BooleanSupplier isCancelled) {
        List<QueryParam> params = new ArrayList<>(4);
        query.domain().ifPresent(d -> params.add(new QueryParam("domain", d)));
        query.searchQuery().ifPresent(q -> params.add(new QueryParam("q", q)));
        params.add(new QueryParam("limit", String.valueOf(query.limit())));
        params.add(new QueryParam("offset", String.valueOf(query.offset())));

        URI uri = buildUri("/api/v1/schemas", params);
        Optional<String> tokenOpt = config.resolveBearerToken();
        if (config.isInsecureCleartextAuthBlocked(tokenOpt)) {
            return new CatalogListOutcome.InsecureTransportBlocked(uri.toString());
        }

        HttpRequest req = newBaseRequest(uri, config.preferredWireMode(), tokenOpt).GET().build();
        RawHttpOutcome raw = executeCancellable(uri, req, tokenOpt, isCancelled);
        return switch (raw) {
            case RawHttpOutcome.Fault(var endpoint, var reason) ->
                new CatalogListOutcome.TransportFailure(endpoint, reason);
            case RawHttpOutcome.Response(var endpoint, var response) ->
                decodeCatalogListResponse(endpoint, response);
        };
    }

    private CatalogListOutcome decodeCatalogListResponse(String endpoint, HttpResponse<byte[]> response) {
        int status = response.statusCode();
        Optional<WireRepresentation> modeOpt = resolveControlPlaneWireMode(response);
        try {
            if (status == 200) {
                WireRepresentation mode = requireControlPlaneMode(modeOpt, endpoint, status);
                CatalogPage page = RepoApiWireCodec.decodeCatalogPage(mode, response.body());
                return new CatalogListOutcome.Listed(page);
            }
            if (status == 400) {
                return new CatalogListOutcome.BadRequest(extractProtocolErrorMessage(
                    response,
                    modeOpt,
                    "Invalid catalog query parameters."
                ));
            }
            if (status == 401) {
                return new CatalogListOutcome.AuthenticationFailed(extractProtocolErrorMessage(
                    response,
                    modeOpt,
                    "Registry rejected Bearer credentials with HTTP 401 Unauthorized."
                ));
            }
            return new CatalogListOutcome.TransportFailure(
                endpoint,
                extractProtocolErrorMessage(
                    response,
                    modeOpt,
                    "Catalog query failed with HTTP status " + status + "."
                )
            );
        } catch (StvnSerializationException | IllegalArgumentException ex) {
            return new CatalogListOutcome.TransportFailure(
                endpoint,
                "Failed to decode STVN CatalogPage response: " + sanitizeErrorDetail(ex)
            );
        }
    }

    /**
     * Fetches full schema metadata, reverse supersession lineage, and projected symbol summaries
     * via {@code GET /api/v1/schemas/{name}}.
     *
     * @param schemaName canonical schema filename ({@code <name>.<domain>.stvn_d})
     * @return total {@link SchemaDetailOutcome}
     */
    public SchemaDetailOutcome fetchSchemaDetail(String schemaName) {
        return fetchSchemaDetail(schemaName, THREAD_INTERRUPT_CHECK);
    }

    /**
     * Fetches full schema detail via {@code GET /api/v1/schemas/{name}} with {@code isCancelled} polling.
     *
     * @param schemaName  canonical schema filename
     * @param isCancelled cancellation predicate
     * @return total {@link SchemaDetailOutcome}
     */
    public SchemaDetailOutcome fetchSchemaDetail(String schemaName, BooleanSupplier isCancelled) {
        URI uri = buildUri("/api/v1/schemas/" + encodeUriComponent(schemaName), List.of());
        Optional<String> tokenOpt = config.resolveBearerToken();
        if (config.isInsecureCleartextAuthBlocked(tokenOpt)) {
            return new SchemaDetailOutcome.InsecureTransportBlocked(uri.toString());
        }

        HttpRequest req = newBaseRequest(uri, config.preferredWireMode(), tokenOpt).GET().build();
        RawHttpOutcome raw = executeCancellable(uri, req, tokenOpt, isCancelled);
        return switch (raw) {
            case RawHttpOutcome.Fault(var endpoint, var reason) ->
                new SchemaDetailOutcome.TransportFailure(endpoint, reason);
            case RawHttpOutcome.Response(var endpoint, var response) ->
                decodeSchemaDetailResponse(endpoint, schemaName, response, false);
        };
    }

    /**
     * Fetches a catalog entry matching exact nominal {@code schemaName} and flattened {@code shapeSignature}
     * via {@code GET /api/v1/schemas/{name}/shapes/{signature}}.
     *
     * @param schemaName     canonical schema filename
     * @param shapeSignature flattened zero-bracket shape signature
     * @return total {@link SchemaDetailOutcome} ({@link SchemaDetailOutcome.CatalogEntryFound} on {@code 200})
     */
    public SchemaDetailOutcome fetchSchemaByShape(String schemaName, String shapeSignature) {
        return fetchSchemaByShape(schemaName, shapeSignature, THREAD_INTERRUPT_CHECK);
    }

    /**
     * Fetches a catalog entry by {@code (schemaName, shapeSignature)} with {@code isCancelled} polling.
     *
     * @param schemaName     canonical schema filename
     * @param shapeSignature flattened zero-bracket shape signature
     * @param isCancelled    cancellation predicate
     * @return total {@link SchemaDetailOutcome}
     */
    public SchemaDetailOutcome fetchSchemaByShape(
        String schemaName,
        String shapeSignature,
        BooleanSupplier isCancelled
    ) {
        URI uri = buildUri(
            "/api/v1/schemas/" + encodeUriComponent(schemaName)
                + "/shapes/" + encodeUriComponent(shapeSignature),
            List.of()
        );
        Optional<String> tokenOpt = config.resolveBearerToken();
        if (config.isInsecureCleartextAuthBlocked(tokenOpt)) {
            return new SchemaDetailOutcome.InsecureTransportBlocked(uri.toString());
        }

        HttpRequest req = newBaseRequest(uri, config.preferredWireMode(), tokenOpt).GET().build();
        RawHttpOutcome raw = executeCancellable(uri, req, tokenOpt, isCancelled);
        return switch (raw) {
            case RawHttpOutcome.Fault(var endpoint, var reason) ->
                new SchemaDetailOutcome.TransportFailure(endpoint, reason);
            case RawHttpOutcome.Response(var endpoint, var response) ->
                decodeSchemaDetailResponse(endpoint, schemaName, response, true);
        };
    }

    private SchemaDetailOutcome decodeSchemaDetailResponse(
        String endpoint,
        String requestedName,
        HttpResponse<byte[]> response,
        boolean catalogEntryPayload
    ) {
        int status = response.statusCode();
        Optional<WireRepresentation> modeOpt = resolveControlPlaneWireMode(response);
        try {
            if (status == 200) {
                WireRepresentation mode = requireControlPlaneMode(modeOpt, endpoint, status);
                if (catalogEntryPayload) {
                    SchemaCatalogEntry entry = RepoApiWireCodec.decodeSchemaCatalogEntry(mode, response.body());
                    return new SchemaDetailOutcome.CatalogEntryFound(entry);
                }
                SchemaDetail detail = RepoApiWireCodec.decodeSchemaDetail(mode, response.body());
                return new SchemaDetailOutcome.Found(detail);
            }
            if (status == 404) {
                return new SchemaDetailOutcome.NotFound(requestedName);
            }
            if (status == 401) {
                return new SchemaDetailOutcome.AuthenticationFailed(extractProtocolErrorMessage(
                    response,
                    modeOpt,
                    "Registry rejected Bearer credentials with HTTP 401 Unauthorized."
                ));
            }
            return new SchemaDetailOutcome.TransportFailure(
                endpoint,
                extractProtocolErrorMessage(
                    response,
                    modeOpt,
                    "Schema detail lookup failed with HTTP status " + status + "."
                )
            );
        } catch (StvnSerializationException | IllegalArgumentException ex) {
            return new SchemaDetailOutcome.TransportFailure(
                endpoint,
                "Failed to decode STVN schema detail response: " + sanitizeErrorDetail(ex)
            );
        }
    }

    // =========================================================================
    // 4. SCHEMA ARTIFACT FETCH & CRYPTOGRAPHIC PREIMAGE VERIFICATION
    //    (/schemas/{name}/source, /schemas/cas/{hash}, /wire-sha256/, /wire-uuid/)
    // =========================================================================

    /**
     * Fetches and verifies the UTF-8 {@code .stvn_d} source for {@code schemaName}
     * via {@code GET /api/v1/schemas/{name}/source}.
     *
     * @param schemaName canonical schema filename ({@code <name>.<domain>.stvn_d})
     * @return verified {@link SchemaFetchOutcome}
     */
    public SchemaFetchOutcome fetchSchemaSource(String schemaName) {
        return fetchSchemaSource(schemaName, WireRepresentation.STVN_TEXT, THREAD_INTERRUPT_CHECK);
    }

    /**
     * Fetches and verifies the {@code .stvn_d} ({@link WireRepresentation#STVN_TEXT}) or
     * Strategy {@code 0x08} ({@code 0x88}) {@code .stvn_bd} ({@link WireRepresentation#STVN_BINARY})
     * definitions artifact for {@code schemaName} via {@code GET /api/v1/schemas/{name}/source}.
     *
     * @param schemaName     canonical schema filename
     * @param representation desired artifact wire format
     * @param isCancelled    cancellation predicate
     * @return verified {@link SchemaFetchOutcome}
     */
    public SchemaFetchOutcome fetchSchemaSource(
        String schemaName,
        WireRepresentation representation,
        BooleanSupplier isCancelled
    ) {
        URI uri = buildUri("/api/v1/schemas/" + encodeUriComponent(schemaName) + "/source", List.of());
        return executeDefinitionsFetch(
            uri,
            schemaName,
            Optional.of(schemaName),
            Optional.empty(),
            representation,
            isCancelled
        ).outcome();
    }

    /**
     * Fetches and cryptographically verifies a UTF-8 {@code .stvn_d} schema by its 64-character
     * SHA-256 Document CAS Hash via {@code GET /api/v1/schemas/cas/{hash}}.
     *
     * @param expectedCasHash 64-character hexadecimal SHA-256 Document CAS Hash
     * @return verified {@link SchemaFetchOutcome}
     */
    public SchemaFetchOutcome fetchByCasHash(String expectedCasHash) {
        return fetchByCasHash(expectedCasHash, WireRepresentation.STVN_TEXT, THREAD_INTERRUPT_CHECK);
    }

    /**
     * Fetches and cryptographically verifies a Strategy {@code 0x08} ({@code 0x88}) {@code .stvn_bd}
     * binary definitions frame by its 64-character SHA-256 Document CAS Hash via {@code GET /api/v1/schemas/cas/{hash}}.
     *
     * @param expectedCasHash 64-character hexadecimal SHA-256 Document CAS Hash
     * @return verified {@link SchemaFetchOutcome}
     */
    public SchemaFetchOutcome fetchBinaryByCasHash(String expectedCasHash) {
        return fetchByCasHash(expectedCasHash, WireRepresentation.STVN_BINARY, THREAD_INTERRUPT_CHECK);
    }

    /**
     * Fetches and cryptographically verifies a schema by its 64-character SHA-256 Document CAS Hash
     * in the requested {@code representation} with {@code isCancelled} polling.
     *
     * @param expectedCasHash 64-character hexadecimal SHA-256 Document CAS Hash
     * @param representation  {@link WireRepresentation#STVN_TEXT} ({@code .stvn_d}) or {@link WireRepresentation#STVN_BINARY} ({@code .stvn_bd})
     * @param isCancelled     cancellation predicate
     * @return verified {@link SchemaFetchOutcome}
     */
    public SchemaFetchOutcome fetchByCasHash(
        String expectedCasHash,
        WireRepresentation representation,
        BooleanSupplier isCancelled
    ) {
        String trimmedHash = expectedCasHash.trim();
        URI uri = buildUri("/api/v1/schemas/cas/" + encodeUriComponent(trimmedHash), List.of());
        Optional<String> localExpected = HEX_64_PATTERN.matcher(trimmedHash).matches()
            ? Optional.of(trimmedHash.toLowerCase(Locale.ROOT))
            : Optional.empty();
        return executeDefinitionsFetch(
            uri,
            trimmedHash,
            Optional.empty(),
            localExpected,
            representation,
            isCancelled
        ).outcome();
    }

    /**
     * Resolves and verifies the owning UTF-8 {@code .stvn_d} schema for a Strategy {@code 0x07}
     * 64-character SHA-256 per-type wire digest via {@code GET /api/v1/schemas/wire-sha256/{typeHash}}.
     *
     * @param typeSha256Hex 64-character hexadecimal {@code StvnSchemaHasher.computeSha256} wire digest
     * @param hints         optional domain and symbol FQNI disambiguation hints
     * @return verified {@link SchemaFetchOutcome}
     */
    public SchemaFetchOutcome fetchByWireSha256(String typeSha256Hex, WireLookupHints hints) {
        return fetchByWireSha256WithSymbol(
            typeSha256Hex,
            hints,
            WireRepresentation.STVN_TEXT,
            THREAD_INTERRUPT_CHECK
        ).outcome();
    }

    /**
     * Resolves and verifies the owning schema for a Strategy {@code 0x07} 64-character SHA-256 wire digest,
     * preserving the {@code X-STVN-Symbol-FQNI} header in {@link WireSchemaFetchResult}.
     *
     * @param typeSha256Hex  64-character hexadecimal wire digest
     * @param hints          optional domain and symbol FQNI disambiguation hints
     * @param representation desired artifact wire format ({@code .stvn_d} or {@code 0x88} {@code .stvn_bd})
     * @param isCancelled    cancellation predicate
     * @return verified {@link WireSchemaFetchResult}
     */
    public WireSchemaFetchResult fetchByWireSha256WithSymbol(
        String typeSha256Hex,
        WireLookupHints hints,
        WireRepresentation representation,
        BooleanSupplier isCancelled
    ) {
        String trimmedKey = typeSha256Hex.trim();
        URI uri = buildUri(
            "/api/v1/schemas/wire-sha256/" + encodeUriComponent(trimmedKey),
            buildWireHintParams(hints)
        );
        return executeDefinitionsFetch(
            uri,
            trimmedKey,
            Optional.empty(),
            Optional.empty(),
            representation,
            isCancelled
        );
    }

    /**
     * Resolves and verifies the owning UTF-8 {@code .stvn_d} schema for a Strategy {@code 0x06}
     * 36-character lowercase UUIDv8 wire digest via {@code GET /api/v1/schemas/wire-uuid/{uuid}}.
     *
     * @param typeUuidV8 36-character lowercase hexadecimal RFC 9562 UUIDv8 wire digest
     * @param hints      optional domain and symbol FQNI disambiguation hints
     * @return verified {@link SchemaFetchOutcome}
     */
    public SchemaFetchOutcome fetchByWireUuid(String typeUuidV8, WireLookupHints hints) {
        return fetchByWireUuidWithSymbol(
            typeUuidV8,
            hints,
            WireRepresentation.STVN_TEXT,
            THREAD_INTERRUPT_CHECK
        ).outcome();
    }

    /**
     * Resolves and verifies the owning schema for a Strategy {@code 0x06} 36-character lowercase UUIDv8 wire digest,
     * preserving the {@code X-STVN-Symbol-FQNI} header in {@link WireSchemaFetchResult}.
     *
     * @param typeUuidV8     36-character lowercase UUIDv8 wire digest
     * @param hints          optional domain and symbol FQNI disambiguation hints
     * @param representation desired artifact wire format ({@code .stvn_d} or {@code 0x88} {@code .stvn_bd})
     * @param isCancelled    cancellation predicate
     * @return verified {@link WireSchemaFetchResult}
     */
    public WireSchemaFetchResult fetchByWireUuidWithSymbol(
        String typeUuidV8,
        WireLookupHints hints,
        WireRepresentation representation,
        BooleanSupplier isCancelled
    ) {
        String trimmedKey = typeUuidV8.trim();
        URI uri = buildUri(
            "/api/v1/schemas/wire-uuid/" + encodeUriComponent(trimmedKey),
            buildWireHintParams(hints)
        );
        return executeDefinitionsFetch(
            uri,
            trimmedKey,
            Optional.empty(),
            Optional.empty(),
            representation,
            isCancelled
        );
    }

    private static List<QueryParam> buildWireHintParams(WireLookupHints hints) {
        List<QueryParam> params = new ArrayList<>(2);
        hints.domain().ifPresent(d -> params.add(new QueryParam("domain", d)));
        hints.symbolFqni().ifPresent(f -> params.add(new QueryParam("fqni", f)));
        return params;
    }

    private WireSchemaFetchResult executeDefinitionsFetch(
        URI uri,
        String lookupKey,
        Optional<String> requestedSchemaName,
        Optional<String> uriExpectedCasHash,
        WireRepresentation representation,
        BooleanSupplier isCancelled
    ) {
        Optional<String> tokenOpt = config.resolveBearerToken();
        if (config.isInsecureCleartextAuthBlocked(tokenOpt)) {
            return new WireSchemaFetchResult(
                new SchemaFetchOutcome.InsecureTransportBlocked(uri.toString()),
                Optional.empty()
            );
        }

        HttpRequest req = newBaseRequest(uri, representation, tokenOpt).GET().build();
        RawHttpOutcome raw = executeCancellable(uri, req, tokenOpt, isCancelled);
        return switch (raw) {
            case RawHttpOutcome.Fault(var endpoint, var reason) ->
                new WireSchemaFetchResult(
                    new SchemaFetchOutcome.TransportFailure(endpoint, reason),
                    Optional.empty()
                );
            case RawHttpOutcome.Response(var endpoint, var response) ->
                decodeDefinitionsFetchResponse(
                    endpoint,
                    lookupKey,
                    requestedSchemaName,
                    uriExpectedCasHash,
                    representation,
                    response
                );
        };
    }

    private WireSchemaFetchResult decodeDefinitionsFetchResponse(
        String endpoint,
        String lookupKey,
        Optional<String> requestedSchemaName,
        Optional<String> uriExpectedCasHash,
        WireRepresentation requestedMode,
        HttpResponse<byte[]> response
    ) {
        int status = response.statusCode();
        Optional<WireRepresentation> modeOpt = resolveControlPlaneWireMode(response);

        if (status == 200) {
            WireRepresentation effectiveMode = modeOpt.orElse(requestedMode);
            Optional<String> headerCas = response.headers().firstValue(RepoHttpHeaders.X_STVN_DOCUMENT_CAS);
            Optional<String> matchedFqni = response.headers().firstValue(RepoHttpHeaders.X_STVN_SYMBOL_FQNI);
            SchemaFetchOutcome verified = verifyDownloadedDefinitionsPayload(
                requestedSchemaName,
                uriExpectedCasHash,
                headerCas,
                effectiveMode,
                response.body()
            );
            return new WireSchemaFetchResult(verified, matchedFqni);
        }

        if (status == 404) {
            return new WireSchemaFetchResult(new SchemaFetchOutcome.NotFound(lookupKey), Optional.empty());
        }
        if (status == 401) {
            return new WireSchemaFetchResult(
                new SchemaFetchOutcome.AuthenticationFailed(extractProtocolErrorMessage(
                    response,
                    modeOpt,
                    "Registry rejected Bearer credentials with HTTP 401 Unauthorized."
                )),
                Optional.empty()
            );
        }
        if (status == 409) {
            Optional<RepoErrorEnvelope> envOpt = tryDecodeErrorEnvelope(modeOpt, response.body());
            if (envOpt.isPresent() && envOpt.get() instanceof RepoErrorEnvelope.AmbiguousWireType(var error)) {
                return new WireSchemaFetchResult(
                    new SchemaFetchOutcome.AmbiguousWireType(error),
                    Optional.empty()
                );
            }
        }

        String reason = extractProtocolErrorMessage(
            response,
            modeOpt,
            "Schema fetch failed with HTTP status " + status + "."
        );
        return new WireSchemaFetchResult(
            new SchemaFetchOutcome.TransportFailure(endpoint, reason),
            Optional.empty()
        );
    }

    private static SchemaFetchOutcome verifyDownloadedDefinitionsPayload(
        Optional<String> requestedSchemaName,
        Optional<String> uriExpectedCasHash,
        Optional<String> headerDocumentCas,
        WireRepresentation responseMode,
        byte[] bodyBytes
    ) {
        String expectedCasHash;
        if (uriExpectedCasHash.isPresent()) {
            expectedCasHash = uriExpectedCasHash.get().toLowerCase(Locale.ROOT);
            if (headerDocumentCas.isPresent()) {
                String normalizedHeader = headerDocumentCas.get().trim().toLowerCase(Locale.ROOT);
                if (!expectedCasHash.equals(normalizedHeader)) {
                    return new SchemaFetchOutcome.TamperedPayloadRejected(expectedCasHash, normalizedHeader);
                }
            }
        } else {
            Optional<String> validHeader = headerDocumentCas
                .map(String::trim)
                .filter(h -> HEX_64_PATTERN.matcher(h).matches())
                .map(h -> h.toLowerCase(Locale.ROOT));
            if (validHeader.isEmpty()) {
                return new SchemaFetchOutcome.TamperedPayloadRejected(
                    "missing-or-invalid-x-stvn-document-cas-header",
                    sha256Hex(bodyBytes)
                );
            }
            expectedCasHash = validHeader.get();
        }

        if (responseMode == WireRepresentation.STVN_BINARY) {
            return verifyBinaryDefinitionsPayload(requestedSchemaName, expectedCasHash, bodyBytes);
        }
        return verifyTextDefinitionsPayload(requestedSchemaName, expectedCasHash, bodyBytes);
    }

    private static SchemaFetchOutcome verifyBinaryDefinitionsPayload(
        Optional<String> requestedSchemaName,
        String expectedCasHash,
        byte[] bodyBytes
    ) {
        if (bodyBytes.length < 9 || bodyBytes[4] != (byte) 0x88) {
            return new SchemaFetchOutcome.TamperedPayloadRejected(
                expectedCasHash,
                "invalid-0x88-binary-frame-" + sha256Hex(bodyBytes)
            );
        }

        String validationBdName;
        if (requestedSchemaName.isPresent()) {
            validationBdName = toBdFileName(requestedSchemaName.get());
        } else {
            try {
                RootPointer root = StvnBinaryDecoder.open(ByteBuffer.wrap(bodyBytes));
                Optional<StvnDocumentMeta> metaOpt = root.meta();
                if (metaOpt.isEmpty() || metaOpt.get().name().isEmpty() || metaOpt.get().domain().isEmpty()) {
                    return new SchemaFetchOutcome.TamperedPayloadRejected(
                        expectedCasHash,
                        "missing-binary-meta-" + sha256Hex(bodyBytes)
                    );
                }
                validationBdName = metaOpt.get().name().get()
                    + '.'
                    + metaOpt.get().domain().get()
                    + StvnVocabulary.EXT_STVN_BD;
            } catch (RuntimeException decodeEx) {
                return new SchemaFetchOutcome.TamperedPayloadRejected(
                    expectedCasHash,
                    "corrupt-binary-frame-" + sha256Hex(bodyBytes)
                );
            }
        }

        CatalogValidationOutcome outcome =
            StvnCatalogSchemaValidator.validateBinaryForRepository(bodyBytes, validationBdName);
        return switch (outcome) {
            case CatalogValidationOutcome.Rejected ignored -> new SchemaFetchOutcome.TamperedPayloadRejected(
                expectedCasHash,
                "rejected-binary-schema-" + sha256Hex(bodyBytes)
            );
            case CatalogValidationOutcome.Valid valid -> {
                if (!expectedCasHash.equalsIgnoreCase(valid.casHash())) {
                    yield new SchemaFetchOutcome.TamperedPayloadRejected(expectedCasHash, valid.casHash());
                }
                yield new SchemaFetchOutcome.FoundBinary(valid.canonicalSchemaName(), valid.casHash(), bodyBytes);
            }
        };
    }

    private static SchemaFetchOutcome verifyTextDefinitionsPayload(
        Optional<String> requestedSchemaName,
        String expectedCasHash,
        byte[] bodyBytes
    ) {
        String sourceText = new String(bodyBytes, StandardCharsets.UTF_8);
        String validationStvnDName;

        if (requestedSchemaName.isPresent()) {
            validationStvnDName = requestedSchemaName.get();
        } else {
            StvnCompilationResult<StvnDocument> compiled = StvnCompiler.compile(sourceText);
            if (compiled.hasErrors() || compiled.document().isEmpty()) {
                return new SchemaFetchOutcome.TamperedPayloadRejected(
                    expectedCasHash,
                    "invalid-text-schema-" + sha256Hex(bodyBytes)
                );
            }
            Optional<StvnDocumentMeta> metaOpt = compiled.document().get().meta();
            if (metaOpt.isEmpty() || metaOpt.get().name().isEmpty() || metaOpt.get().domain().isEmpty()) {
                return new SchemaFetchOutcome.TamperedPayloadRejected(
                    expectedCasHash,
                    "missing-text-meta-" + sha256Hex(bodyBytes)
                );
            }
            validationStvnDName = metaOpt.get().name().get()
                + '.'
                + metaOpt.get().domain().get()
                + StvnVocabulary.EXT_STVN_D;
        }

        CatalogValidationOutcome outcome =
            StvnCatalogSchemaValidator.validateForRepository(sourceText, validationStvnDName);
        return switch (outcome) {
            case CatalogValidationOutcome.Rejected ignored -> new SchemaFetchOutcome.TamperedPayloadRejected(
                expectedCasHash,
                "rejected-text-schema-" + sha256Hex(bodyBytes)
            );
            case CatalogValidationOutcome.Valid valid -> {
                if (!expectedCasHash.equalsIgnoreCase(valid.casHash())) {
                    yield new SchemaFetchOutcome.TamperedPayloadRejected(expectedCasHash, valid.casHash());
                }
                yield new SchemaFetchOutcome.FoundText(valid.canonicalSchemaName(), valid.casHash(), sourceText);
            }
        };
    }

    private static String toBdFileName(String schemaName) {
        if (schemaName.endsWith(StvnVocabulary.EXT_STVN_BD)) {
            return schemaName;
        }
        if (schemaName.endsWith(StvnVocabulary.EXT_STVN_D)) {
            return schemaName.substring(0, schemaName.length() - StvnVocabulary.EXT_STVN_D.length())
                + StvnVocabulary.EXT_STVN_BD;
        }
        return schemaName + StvnVocabulary.EXT_STVN_BD;
    }

    // =========================================================================
    // 5. LOCAL SANDBOX REBIND & RESET (PUT /api/v1/sandbox/schemas/{name} & POST /sandbox/reset)
    // =========================================================================

    /**
     * Atomically rebinds a {@code LOCAL_SANDBOX} draft schema using optimistic {@code If-Match-CAS} verification.
     *
     * @param schemaName     target canonical schema filename ({@code <name>.<domain>.stvn_d})
     * @param stvnDefsSource replacement UTF-8 {@code .stvn_d} source text
     * @param options        {@code If-Match-CAS}, optional expected CAS, and optional supersession options
     * @return total {@link SandboxRebindOutcome}
     */
    public SandboxRebindOutcome rebindSandboxDraft(
        String schemaName,
        String stvnDefsSource,
        SandboxRebindOptions options
    ) {
        return rebindSandboxDraft(schemaName, stvnDefsSource, options, THREAD_INTERRUPT_CHECK);
    }

    /**
     * Atomically rebinds a {@code LOCAL_SANDBOX} draft schema with {@code isCancelled} polling.
     *
     * @param schemaName     target canonical schema filename
     * @param stvnDefsSource replacement UTF-8 {@code .stvn_d} source text
     * @param options        {@code If-Match-CAS} options
     * @param isCancelled    cancellation predicate
     * @return total {@link SandboxRebindOutcome}
     */
    public SandboxRebindOutcome rebindSandboxDraft(
        String schemaName,
        String stvnDefsSource,
        SandboxRebindOptions options,
        BooleanSupplier isCancelled
    ) {
        return dispatchSandboxRebind(
            schemaName,
            RepoMediaTypes.APPLICATION_STVN_UTF8,
            stvnDefsSource.getBytes(StandardCharsets.UTF_8),
            options,
            isCancelled
        );
    }

    /**
     * Atomically rebinds a {@code LOCAL_SANDBOX} draft schema from a Strategy {@code 0x08} ({@code 0x88})
     * {@code .stvn_bd} binary definitions frame with {@code isCancelled} polling.
     *
     * @param schemaName  target schema filename
     * @param stvnBdBytes replacement Strategy {@code 0x08} {@code .stvn_bd} frame bytes
     * @param options     {@code If-Match-CAS} options
     * @param isCancelled cancellation predicate
     * @return total {@link SandboxRebindOutcome}
     */
    public SandboxRebindOutcome rebindSandboxBinaryDraft(
        String schemaName,
        byte[] stvnBdBytes,
        SandboxRebindOptions options,
        BooleanSupplier isCancelled
    ) {
        return dispatchSandboxRebind(
            schemaName,
            RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1,
            stvnBdBytes,
            options,
            isCancelled
        );
    }

    private SandboxRebindOutcome dispatchSandboxRebind(
        String schemaName,
        String requestContentType,
        byte[] requestBody,
        SandboxRebindOptions options,
        BooleanSupplier isCancelled
    ) {
        URI uri = buildUri("/api/v1/sandbox/schemas/" + encodeUriComponent(schemaName), List.of());
        Optional<String> tokenOpt = config.resolveBearerToken();
        if (config.isInsecureCleartextAuthBlocked(tokenOpt)) {
            return new SandboxRebindOutcome.InsecureTransportBlocked(uri.toString());
        }

        HttpRequest.Builder req = newBaseRequest(uri, config.preferredWireMode(), tokenOpt)
            .header(RepoHttpHeaders.CONTENT_TYPE, requestContentType)
            .header(RepoHttpHeaders.IF_MATCH_CAS, options.ifMatchCasHash());
        options.expectedCasHash()
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .ifPresent(cas -> req.header(RepoHttpHeaders.X_STVN_EXPECTED_CAS, cas));
        options.supersedesCasHash()
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .ifPresent(sup -> req.header(RepoHttpHeaders.X_STVN_SUPERSEDES_CAS, sup));
        req.PUT(HttpRequest.BodyPublishers.ofByteArray(requestBody));

        RawHttpOutcome raw = executeCancellable(uri, req.build(), tokenOpt, isCancelled);
        return switch (raw) {
            case RawHttpOutcome.Fault(var endpoint, var reason) ->
                new SandboxRebindOutcome.TransportFailure(endpoint, reason);
            case RawHttpOutcome.Response(var endpoint, var response) ->
                decodeSandboxRebindResponse(endpoint, response);
        };
    }

    private SandboxRebindOutcome decodeSandboxRebindResponse(String endpoint, HttpResponse<byte[]> response) {
        int status = response.statusCode();
        Optional<WireRepresentation> modeOpt = resolveControlPlaneWireMode(response);
        try {
            if (status == 200) {
                WireRepresentation mode = requireControlPlaneMode(modeOpt, endpoint, status);
                SandboxRebindReceipt receipt = RepoApiWireCodec.decodeSandboxRebindReceipt(mode, response.body());
                return new SandboxRebindOutcome.Rebound(receipt);
            }
            if (status == 404) {
                return new SandboxRebindOutcome.SandboxDisabled(endpoint);
            }

            Optional<RepoErrorEnvelope> envOpt = tryDecodeErrorEnvelope(modeOpt, response.body());
            if (envOpt.isPresent()) {
                return switch (envOpt.get()) {
                    case RepoErrorEnvelope.ValidationFailed(var diagnostics) ->
                        new SandboxRebindOutcome.ValidationRejected(diagnostics);
                    case RepoErrorEnvelope.Conflict(var conflict) -> switch (conflict) {
                        case ConflictError.SchemaConflict(var detail) ->
                            new SandboxRebindOutcome.StaleCasPrecondition(detail);
                        case ConflictError.AliasConflict(var detail) ->
                            new SandboxRebindOutcome.AliasConflict(detail);
                    };
                    case RepoErrorEnvelope.DomainForbidden(var error) ->
                        new SandboxRebindOutcome.DomainForbidden(error);
                    case RepoErrorEnvelope.AmbiguousWireType(var error) ->
                        new SandboxRebindOutcome.TransportFailure(
                            endpoint,
                            "Unexpected AmbiguousWireTypeError on sandbox rebind route: " + error.lookupKey()
                        );
                    case RepoErrorEnvelope.Protocol(var error) -> {
                        if (status == 401) {
                            yield new SandboxRebindOutcome.AuthenticationFailed(error.message());
                        }
                        if (status >= 500) {
                            yield new SandboxRebindOutcome.ServerStorageFailure(status, error.message());
                        }
                        yield new SandboxRebindOutcome.TransportFailure(
                            endpoint,
                            "Protocol error [" + error.errorCode() + "] (HTTP " + status + "): " + error.message()
                        );
                    }
                };
            }

            if (status == 401) {
                return new SandboxRebindOutcome.AuthenticationFailed(
                    "Registry rejected Bearer credentials with HTTP 401 Unauthorized."
                );
            }
            if (status >= 500) {
                return new SandboxRebindOutcome.ServerStorageFailure(
                    status,
                    "Sandbox rebind failed with HTTP status " + status + "."
                );
            }
            return new SandboxRebindOutcome.TransportFailure(
                endpoint,
                "Unexpected non-STVN HTTP status " + status + " from sandbox rebind endpoint."
            );
        } catch (StvnSerializationException | IllegalArgumentException ex) {
            return new SandboxRebindOutcome.TransportFailure(
                endpoint,
                "Failed to decode STVN SandboxRebindReceipt response: " + sanitizeErrorDetail(ex)
            );
        }
    }

    /**
     * Resets a {@code LOCAL_SANDBOX} registry via {@code POST /api/v1/sandbox/reset}
     * sending {@code X-STVN-Confirm-Sandbox-Reset: true}.
     *
     * @return total {@link SandboxResetOutcome}
     */
    public SandboxResetOutcome resetSandbox() {
        return resetSandbox(THREAD_INTERRUPT_CHECK);
    }

    /**
     * Resets a {@code LOCAL_SANDBOX} registry with {@code isCancelled} polling.
     *
     * @param isCancelled cancellation predicate
     * @return total {@link SandboxResetOutcome}
     */
    public SandboxResetOutcome resetSandbox(BooleanSupplier isCancelled) {
        URI uri = buildUri("/api/v1/sandbox/reset", List.of());
        Optional<String> tokenOpt = config.resolveBearerToken();
        if (config.isInsecureCleartextAuthBlocked(tokenOpt)) {
            return new SandboxResetOutcome.InsecureTransportBlocked(uri.toString());
        }

        HttpRequest req = newBaseRequest(uri, config.preferredWireMode(), tokenOpt)
            .header(RepoHttpHeaders.X_STVN_CONFIRM_SANDBOX_RESET, "true")
            .POST(HttpRequest.BodyPublishers.noBody())
            .build();

        RawHttpOutcome raw = executeCancellable(uri, req, tokenOpt, isCancelled);
        return switch (raw) {
            case RawHttpOutcome.Fault(var endpoint, var reason) ->
                new SandboxResetOutcome.TransportFailure(endpoint, reason);
            case RawHttpOutcome.Response(var endpoint, var response) ->
                decodeSandboxResetResponse(endpoint, response);
        };
    }

    private SandboxResetOutcome decodeSandboxResetResponse(String endpoint, HttpResponse<byte[]> response) {
        int status = response.statusCode();
        Optional<WireRepresentation> modeOpt = resolveControlPlaneWireMode(response);
        try {
            if (status == 200) {
                WireRepresentation mode = requireControlPlaneMode(modeOpt, endpoint, status);
                SandboxResetReceipt receipt = RepoApiWireCodec.decodeSandboxResetReceipt(mode, response.body());
                return new SandboxResetOutcome.Reset(receipt);
            }
            if (status == 404) {
                return new SandboxResetOutcome.SandboxDisabled(endpoint);
            }
            if (status == 401) {
                return new SandboxResetOutcome.AuthenticationFailed(extractProtocolErrorMessage(
                    response,
                    modeOpt,
                    "Registry rejected Bearer credentials with HTTP 401 Unauthorized."
                ));
            }
            if (status >= 500) {
                return new SandboxResetOutcome.ServerStorageFailure(
                    status,
                    extractProtocolErrorMessage(
                        response,
                        modeOpt,
                        "Sandbox reset failed with HTTP status " + status + "."
                    )
                );
            }
            return new SandboxResetOutcome.TransportFailure(
                endpoint,
                extractProtocolErrorMessage(
                    response,
                    modeOpt,
                    "Sandbox reset failed with HTTP status " + status + "."
                )
            );
        } catch (StvnSerializationException | IllegalArgumentException ex) {
            return new SandboxResetOutcome.TransportFailure(
                endpoint,
                "Failed to decode STVN SandboxResetReceipt response: " + sanitizeErrorDetail(ex)
            );
        }
    }

    // =========================================================================
    // 6. TIER 2 TRANSPORT BOUNDARY, CANCELLATION & STE EXCEPTION SANITIZATION
    // =========================================================================

    private record QueryParam(String name, String value) {
    }

    private sealed interface RawHttpOutcome permits RawHttpOutcome.Response, RawHttpOutcome.Fault {
        record Response(String endpoint, HttpResponse<byte[]> response) implements RawHttpOutcome {
        }

        record Fault(String endpoint, String reason) implements RawHttpOutcome {
        }
    }

    private URI buildUri(String routePath, List<QueryParam> queryParams) {
        StringBuilder sb = new StringBuilder(config.baseUri().toString());
        sb.append(routePath);
        if (!queryParams.isEmpty()) {
            sb.append('?');
            for (int i = 0; i < queryParams.size(); i++) {
                if (i > 0) {
                    sb.append('&');
                }
                QueryParam param = queryParams.get(i);
                sb.append(encodeUriComponent(param.name()))
                    .append('=')
                    .append(encodeUriComponent(param.value()));
            }
        }
        return URI.create(sb.toString());
    }

    private HttpRequest.Builder newBaseRequest(
        URI uri,
        WireRepresentation acceptMode,
        Optional<String> bearerToken
    ) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(uri)
            .timeout(config.readTimeout())
            .header(RepoHttpHeaders.ACCEPT, acceptMode.responseContentType());
        bearerToken.ifPresent(token -> builder.header(RepoHttpHeaders.AUTHORIZATION, "Bearer " + token));
        return builder;
    }

    private RawHttpOutcome executeCancellable(
        URI uri,
        HttpRequest request,
        Optional<String> activeToken,
        BooleanSupplier isCancelled
    ) {
        String endpoint = uri.toString();
        if (isCancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            return new RawHttpOutcome.Fault(endpoint, "Request was cancelled before completion.");
        }

        CompletableFuture<HttpResponse<byte[]>> future;
        try {
            future = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (RuntimeException sendEx) {
            return new RawHttpOutcome.Fault(endpoint, describeTransportThrowable(sendEx, activeToken));
        }

        long totalBudgetMs = Math.max(
            POLL_SLICE_MS,
            safeAddMillis(config.connectTimeout().toMillis(), config.readTimeout().toMillis()) + 2000L
        );
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(totalBudgetMs);

        while (true) {
            if (isCancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                future.cancel(true);
                return new RawHttpOutcome.Fault(endpoint, "Request was cancelled before completion.");
            }
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                future.cancel(true);
                return new RawHttpOutcome.Fault(
                    endpoint,
                    "Registry response read timed out after " + config.readTimeout().toMillis() + " ms."
                );
            }
            long waitMs = Math.max(1L, Math.min(POLL_SLICE_MS, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
            try {
                HttpResponse<byte[]> response = future.get(waitMs, TimeUnit.MILLISECONDS);
                return new RawHttpOutcome.Response(endpoint, response);
            } catch (TimeoutException sliceExpired) {
                // Poll cancellation predicate on next 50 ms slice
            } catch (InterruptedException ie) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                return new RawHttpOutcome.Fault(endpoint, "Request was cancelled before completion.");
            } catch (CancellationException ce) {
                return new RawHttpOutcome.Fault(endpoint, "Request was cancelled before completion.");
            } catch (ExecutionException ee) {
                Throwable cause = Optional.ofNullable(ee.getCause()).orElse(ee);
                return new RawHttpOutcome.Fault(endpoint, describeTransportThrowable(cause, activeToken));
            }
        }
    }

    private String describeTransportThrowable(Throwable rawThrowable, Optional<String> activeToken) {
        Throwable root = unwrapThrowable(rawThrowable);
        if (root instanceof HttpConnectTimeoutException) {
            return "Connection to registry endpoint timed out after "
                + config.connectTimeout().toMillis() + " ms.";
        }
        if (root instanceof HttpTimeoutException) {
            return "Registry response read timed out after "
                + config.readTimeout().toMillis() + " ms.";
        }
        if (root instanceof ConnectException) {
            return "Cannot connect to registry endpoint; verify that the server is running and reachable.";
        }
        if (root instanceof UnresolvedAddressException || root instanceof UnknownHostException) {
            return "Cannot resolve registry host name.";
        }
        if (root instanceof SSLException) {
            return "TLS handshake with registry endpoint failed.";
        }
        if (root instanceof InterruptedException
            || root instanceof ClosedByInterruptException
            || root instanceof CancellationException) {
            return "Request was cancelled before completion.";
        }

        Optional<String> msgOpt = Optional.ofNullable(root.getMessage())
            .map(String::trim)
            .filter(m -> !m.isEmpty() && !"null".equalsIgnoreCase(m));
        if (msgOpt.isEmpty()) {
            return "Network I/O failure occurred while communicating with the registry.";
        }
        String sanitized = msgOpt.get();
        if (activeToken.isPresent()) {
            sanitized = sanitized.replace(activeToken.get(), "[REDACTED]");
        }
        return sanitized;
    }

    private static Throwable unwrapThrowable(Throwable throwable) {
        Throwable current = throwable;
        for (int depth = 0; depth < 8; depth++) {
            if (current instanceof ExecutionException || current instanceof CompletionException) {
                Optional<Throwable> next = Optional.ofNullable(current.getCause());
                if (next.isPresent() && next.get() != current) {
                    current = next.get();
                    continue;
                }
            }
            if (current instanceof IOException
                && !(current instanceof HttpTimeoutException)
                && !(current instanceof ConnectException)
                && !(current instanceof UnknownHostException)
                && !(current instanceof SSLException)) {
                Optional<Throwable> next = Optional.ofNullable(current.getCause());
                if (next.isPresent()
                    && (next.get() instanceof ConnectException
                        || next.get() instanceof UnresolvedAddressException
                        || next.get() instanceof UnknownHostException
                        || next.get() instanceof SSLException
                        || next.get() instanceof ClosedByInterruptException)) {
                    current = next.get();
                    continue;
                }
            }
            break;
        }
        return current;
    }

    private static Optional<WireRepresentation> resolveControlPlaneWireMode(HttpResponse<byte[]> response) {
        Optional<String> contentTypeOpt = response.headers().firstValue(RepoHttpHeaders.CONTENT_TYPE);
        if (contentTypeOpt.isEmpty()) {
            return Optional.empty();
        }
        String raw = contentTypeOpt.get();
        int semi = raw.indexOf(';');
        String baseType = (semi >= 0 ? raw.substring(0, semi) : raw).trim().toLowerCase(Locale.ROOT);
        if (RepoMediaTypes.APPLICATION_STVN_BIN.equals(baseType)) {
            return Optional.of(WireRepresentation.STVN_BINARY);
        }
        if (RepoMediaTypes.APPLICATION_STVN.equals(baseType)) {
            return Optional.of(WireRepresentation.STVN_TEXT);
        }
        return Optional.empty();
    }

    private static WireRepresentation requireControlPlaneMode(
        Optional<WireRepresentation> modeOpt,
        String endpoint,
        int statusCode
    ) {
        return modeOpt.orElseThrow(() -> new StvnSerializationException(
            "Endpoint '" + endpoint + "' returned HTTP " + statusCode + " without an STVN Content-Type header."
        ));
    }

    private static Optional<RepoErrorEnvelope> tryDecodeErrorEnvelope(
        Optional<WireRepresentation> modeOpt,
        byte[] bodyBytes
    ) {
        if (modeOpt.isEmpty() || bodyBytes.length == 0) {
            return Optional.empty();
        }
        try {
            return Optional.of(RepoApiWireCodec.decodeErrorEnvelope(modeOpt.get(), bodyBytes));
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private static String extractProtocolErrorMessage(
        HttpResponse<byte[]> response,
        Optional<WireRepresentation> modeOpt,
        String fallbackMessage
    ) {
        Optional<RepoErrorEnvelope> envOpt = tryDecodeErrorEnvelope(modeOpt, response.body());
        if (envOpt.isPresent()) {
            return switch (envOpt.get()) {
                case RepoErrorEnvelope.Protocol(var err) -> err.message();
                case RepoErrorEnvelope.DomainForbidden(var err) -> err.message();
                case RepoErrorEnvelope.ValidationFailed(var diags) -> diags.getFirst().message();
                case RepoErrorEnvelope.AmbiguousWireType(var err) ->
                    "Ambiguous wire type digest '" + err.lookupKey() + "'.";
                case RepoErrorEnvelope.Conflict ignored -> fallbackMessage;
            };
        }
        return fallbackMessage;
    }

    private static String sanitizeErrorDetail(Throwable ex) {
        return Optional.ofNullable(ex.getMessage())
            .map(String::trim)
            .filter(m -> !m.isEmpty() && !"null".equalsIgnoreCase(m))
            .orElse(ex.getClass().getSimpleName());
    }

    private static String encodeUriComponent(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static long safeAddMillis(long a, long b) {
        long sum = a + b;
        return sum < 0L ? Long.MAX_VALUE / 2L : sum;
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 MessageDigest unavailable", e);
        }
    }
}
