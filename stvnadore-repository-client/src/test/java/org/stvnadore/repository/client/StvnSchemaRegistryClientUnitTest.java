package org.stvnadore.repository.client;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.binary.StvnBinaryEncoder;
import org.stvnadore.core.binary.StvnSchemaHasher;
import org.stvnadore.core.binary.exceptions.PoisonedRegistryPayloadException;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.ir.StvnValue.StvnInt;
import org.stvnadore.core.stdlib.StvnRepoApi;
import org.stvnadore.repository.codec.RepoApiWireCodec;
import org.stvnadore.repository.codec.RepoHttpHeaders;
import org.stvnadore.repository.codec.RepoMediaTypes;
import org.stvnadore.repository.protocol.AuthMode;
import org.stvnadore.repository.protocol.CompileDiagnostic;
import org.stvnadore.repository.protocol.DiagnosticSpan;
import org.stvnadore.repository.protocol.RegistryMode;
import org.stvnadore.repository.protocol.RepoErrorEnvelope;
import org.stvnadore.repository.protocol.ServerHealth;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit suite certifying {@link StvnSchemaRegistryClient} and {@link RemoteStvnSchemaRegistry}:
 * offline {@code InsecureTransportBlocked} cleartext HTTP protection, timeout and cancellation
 * STE sanitization ({@code 0} {@code "null"} strings), diagnostic brace and {@code #None} span
 * round-trips, client-side Document CAS preimage verification ({@code TamperedPayloadRejected}),
 * and zero-trust wire digest poison rejection ({@link PoisonedRegistryPayloadException}).
 */
class StvnSchemaRegistryClientUnitTest {

    private static final String SECRET_TOKEN = "stvn_unit_secret_token_88412";
    private static final String VALID_ORDERS_SCHEMA = """
        {
          :meta {
            #name "orders"
            #domain "commerce"
            #kind #DEFS
          }
          :defs {
            :OrderId { #unsigned #size 64 } :Int
          }
        }
        """;
    private static final String OTHER_LEDGER_SCHEMA = """
        {
          :meta {
            #name "ledger"
            #domain "finance"
            #kind #DEFS
          }
          :defs {
            :LedgerAmount { #unsigned #size 64 } :Int
          }
        }
        """;

    private LoopbackHttpStubServer mockServer;
    private int mockPort;

    @BeforeEach
    void setUp() throws IOException {
        mockServer = new LoopbackHttpStubServer();
        mockPort = mockServer.port();
    }

    @AfterEach
    void tearDown() {
        if (mockServer != null) {
            mockServer.close();
        }
    }

    @Test
    @DisplayName("CLIENT-UNIT-01: Offline InsecureTransportBlocked blocks non-loopback http:// + token across all operations while allowing loopback and https://")
    void testOfflineInsecureTransportBlockedMatrixAndZeroTokenLeakage() {
        StvnRegistryClientConfig blockedCfg = StvnRegistryClientConfig.builder("http://registry.example.com:8080")
            .bearerToken(SECRET_TOKEN)
            .build();
        assertFalse(blockedCfg.toString().contains(SECRET_TOKEN), "Config toString() must redact Bearer credentials");
        assertTrue(blockedCfg.isInsecureCleartextAuthBlocked(blockedCfg.resolveBearerToken()));

        try (StvnSchemaRegistryClient client = new StvnSchemaRegistryClient(blockedCfg)) {
            HealthOutcome.InsecureTransportBlocked hBlocked = assertInstanceOf(
                HealthOutcome.InsecureTransportBlocked.class,
                client.checkHealth()
            );
            assertFalse(hBlocked.targetUrl().contains(SECRET_TOKEN));

            assertInstanceOf(
                PublishOutcome.InsecureTransportBlocked.class,
                client.publishTextSchema("orders.commerce.stvn_d", VALID_ORDERS_SCHEMA)
            );
            assertInstanceOf(
                PublishOutcome.InsecureTransportBlocked.class,
                client.publishBinarySchema("orders.commerce.stvn_bd", new byte[]{1, 2, 3})
            );
            assertInstanceOf(
                CatalogListOutcome.InsecureTransportBlocked.class,
                client.listSchemas()
            );
            assertInstanceOf(
                SchemaDetailOutcome.InsecureTransportBlocked.class,
                client.fetchSchemaDetail("orders.commerce.stvn_d")
            );
            assertInstanceOf(
                SchemaDetailOutcome.InsecureTransportBlocked.class,
                client.fetchSchemaByShape("orders.commerce.stvn_d", "{}")
            );
            assertInstanceOf(
                SchemaFetchOutcome.InsecureTransportBlocked.class,
                client.fetchSchemaSource("orders.commerce.stvn_d")
            );
            assertInstanceOf(
                SchemaFetchOutcome.InsecureTransportBlocked.class,
                client.fetchByCasHash("a".repeat(64))
            );
            assertInstanceOf(
                SchemaFetchOutcome.InsecureTransportBlocked.class,
                client.fetchByWireSha256("b".repeat(64), WireLookupHints.NONE)
            );
            assertInstanceOf(
                SchemaFetchOutcome.InsecureTransportBlocked.class,
                client.fetchByWireUuid("264f1614-1b0c-8327-b848-06026c9f22ba", WireLookupHints.NONE)
            );
            assertInstanceOf(
                SandboxRebindOutcome.InsecureTransportBlocked.class,
                client.rebindSandboxDraft(
                    "orders.commerce.stvn_d",
                    VALID_ORDERS_SCHEMA,
                    SandboxRebindOptions.ofIfMatch("c".repeat(64))
                )
            );
            assertInstanceOf(
                SandboxResetOutcome.InsecureTransportBlocked.class,
                client.resetSandbox()
            );
        }

        // Loopback IPv4, localhost, IPv6 [::1], https://, and explicit allowInsecureHttpAuth=true must NOT block
        for (String allowedUrl : List.of(
            "http://127.0.0.1:" + mockPort,
            "http://localhost:" + mockPort,
            "http://[::1]:" + mockPort,
            "https://registry.example.com"
        )) {
            StvnRegistryClientConfig cfg = StvnRegistryClientConfig.builder(allowedUrl)
                .bearerToken(SECRET_TOKEN)
                .build();
            assertFalse(
                cfg.isInsecureCleartextAuthBlocked(cfg.resolveBearerToken()),
                "Expected allowed transport for " + allowedUrl
            );
        }

        StvnRegistryClientConfig explicitOverride = StvnRegistryClientConfig.builder("http://registry.example.com")
            .bearerToken(SECRET_TOKEN)
            .allowInsecureHttpAuth(true)
            .build();
        assertFalse(explicitOverride.isInsecureCleartextAuthBlocked(explicitOverride.resolveBearerToken()));

        // Verify live loopback http://127.0.0.1:<port> with token transmits Bearer header cleanly
        AtomicBoolean sawAuthHeader = new AtomicBoolean(false);
        ServerHealth healthy = new ServerHealth(
            "2.1.0", "2.1.0", RegistryMode.IMMUTABLE, AuthMode.API_TOKEN,
            false, true, true, Optional.of("unit_bot"), List.of("commerce")
        );
        mockServer.onPath("/api/v1/health", req -> {
            String auth = req.header(RepoHttpHeaders.AUTHORIZATION);
            sawAuthHeader.set(("Bearer " + SECRET_TOKEN).equals(auth));
            byte[] bin = RepoApiWireCodec.encodeServerHealthBinary(healthy);
            return StubResponse.of(200, Map.of(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1), bin);
        });

        try (StvnSchemaRegistryClient loopbackClient = new StvnSchemaRegistryClient(
            StvnRegistryClientConfig.builder("http://127.0.0.1:" + mockPort).bearerToken(SECRET_TOKEN).build()
        )) {
            HealthOutcome.Healthy res = assertInstanceOf(HealthOutcome.Healthy.class, loopbackClient.checkHealth());
            assertTrue(sawAuthHeader.get());
            assertEquals(Optional.of("unit_bot"), res.server().authenticatedPrincipal());
        }
    }

    @Test
    @DisplayName("CLIENT-UNIT-02: Read timeout, refused socket, and 50 ms BooleanSupplier cancellation map to clean STE messages with 0 'null' tokens")
    void testTimeoutConnectionRefusedAndResponsiveCancellationHygiene() throws Exception {
        // 1. Connection refused on closed ephemeral port
        int closedPort;
        try (ServerSocket probe = new ServerSocket(0)) {
            closedPort = probe.getLocalPort();
        }
        try (StvnSchemaRegistryClient refusedClient = new StvnSchemaRegistryClient(
            StvnRegistryClientConfig.builder("http://127.0.0.1:" + closedPort)
                .connectTimeoutMillis(500L)
                .readTimeoutMillis(500L)
                .build()
        )) {
            PublishOutcome.TransportFailure refused = assertInstanceOf(
                PublishOutcome.TransportFailure.class,
                refusedClient.publishTextSchema("orders.commerce.stvn_d", VALID_ORDERS_SCHEMA)
            );
            assertFalse(refused.reason().toLowerCase(Locale.ROOT).contains("null"),
                "TransportFailure reason must never contain 'null': " + refused.reason());
            assertTrue(refused.reason().contains("Cannot connect") || refused.reason().contains("timed out"),
                "Expected STE connection explanation, got: " + refused.reason());
        }

        // 2. Read timeout against silent accepted TCP socket
        CountDownLatch releaseSilentSocket = new CountDownLatch(1);
        try (ServerSocket silentServer = new ServerSocket(0)) {
            int silentPort = silentServer.getLocalPort();
            Thread acceptThread = Thread.ofVirtual().start(() -> {
                try (Socket accepted = silentServer.accept()) {
                    assertNotNullSocket(accepted);
                    releaseSilentSocket.await(3, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            });

            try (StvnSchemaRegistryClient timeoutClient = new StvnSchemaRegistryClient(
                StvnRegistryClientConfig.builder("http://127.0.0.1:" + silentPort)
                    .connectTimeoutMillis(500L)
                    .readTimeoutMillis(150L)
                    .build()
            )) {
                HealthOutcome.Unreachable timedOut = assertInstanceOf(
                    HealthOutcome.Unreachable.class,
                    timeoutClient.checkHealth()
                );
                assertFalse(timedOut.reason().toLowerCase(Locale.ROOT).contains("null"));
                assertTrue(timedOut.reason().contains("timed out"), "Expected timeout STE message: " + timedOut.reason());
            } finally {
                releaseSilentSocket.countDown();
                acceptThread.join(1000L);
            }
        }

        // 3. Responsive BooleanSupplier cancellation (simulating IntelliJ ProgressIndicator.isCanceled())
        CountDownLatch requestArrived = new CountDownLatch(1);
        CountDownLatch releaseHandler = new CountDownLatch(1);
        mockServer.onPath("/api/v1/schemas", req -> {
            requestArrived.countDown();
            try {
                releaseHandler.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            return StubResponse.of(200, Map.of(), new byte[0]);
        });

        AtomicBoolean cancelledFlag = new AtomicBoolean(false);
        Thread canceller = Thread.ofVirtual().start(() -> {
            try {
                if (requestArrived.await(2, TimeUnit.SECONDS)) {
                    Thread.sleep(60L);
                    cancelledFlag.set(true);
                }
            } catch (InterruptedException ignored) {
            }
        });

        long startNanos = System.nanoTime();
        try (StvnSchemaRegistryClient cancelClient = new StvnSchemaRegistryClient(
            StvnRegistryClientConfig.builder("http://127.0.0.1:" + mockPort)
                .connectTimeout(Duration.ofSeconds(3))
                .readTimeout(Duration.ofSeconds(8))
                .build()
        )) {
            CatalogListOutcome.TransportFailure cancelled = assertInstanceOf(
                CatalogListOutcome.TransportFailure.class,
                cancelClient.listSchemas(CatalogQuery.firstPage(), cancelledFlag::get)
            );
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            assertTrue(elapsedMs < 2000L, "Expected fast cancellation well below 8000 ms readTimeout, took " + elapsedMs + " ms");
            assertEquals("Request was cancelled before completion.", cancelled.reason());
        } finally {
            releaseHandler.countDown();
            canceller.join(1000L);
        }
    }

    @Test
    @DisplayName("CLIENT-UNIT-03: HTTP 422 diagnostics containing nested '{ ... }' braces and '#None' unlocated spans decode losslessly")
    void testDiagnosticBracesAndUnlocatedNoneSpanRoundTrip() {
        CompileDiagnostic braceLocated = CompileDiagnostic.located(
            "E012",
            "CAPACITY_OVERFLOW",
            "Facet block { #minSize 1 #maxSize 64 } rejected empty literal \"\" inside { :defs { :Code :String } }",
            7, 14, 112, 114
        );
        CompileDiagnostic headerUnlocated = CompileDiagnostic.unlocated(
            "E031",
            "ERR_CAS_PREIMAGE_MISMATCH",
            "Expected CAS hash in header { X-STVN-Expected-CAS } did not match canonical preimage."
        );
        RepoErrorEnvelope env = new RepoErrorEnvelope.ValidationFailed(List.of(braceLocated, headerUnlocated));

        mockServer.onPath("/api/v1/schemas/orders.commerce.stvn_d", req -> {
            byte[] payload = RepoApiWireCodec.encodeErrorEnvelopeBinary(env);
            return StubResponse.of(
                422,
                Map.of(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1),
                payload
            );
        });

        try (StvnSchemaRegistryClient client = new StvnSchemaRegistryClient(
            StvnRegistryClientConfig.of("http://127.0.0.1:" + mockPort)
        )) {
            PublishOutcome.ValidationRejected rejected = assertInstanceOf(
                PublishOutcome.ValidationRejected.class,
                client.publishTextSchema("orders.commerce.stvn_d", VALID_ORDERS_SCHEMA)
            );
            assertEquals(2, rejected.diagnostics().size());
            assertEquals(braceLocated.message(), rejected.diagnostics().get(0).message());
            assertEquals(Optional.of(new DiagnosticSpan(7, 14, 112, 114)), rejected.diagnostics().get(0).span());
            assertEquals(headerUnlocated.message(), rejected.diagnostics().get(1).message());
            assertTrue(rejected.diagnostics().get(1).span().isEmpty());
        }
    }

    @Test
    @DisplayName("CLIENT-UNIT-04: Client-side cryptographic preimage gate returns TamperedPayloadRejected on mutated .stvn_d or .stvn_bd bytes")
    void testClientSideCryptographicCasPreimageVerificationRejectsTampering() throws Exception {
        String authenticOrdersFlat = StvnSchemaFlattener.flatten(
            Map.of("orders.commerce.stvn_d", VALID_ORDERS_SCHEMA),
            "orders.commerce.stvn_d"
        );
        String authenticOrdersCas = sha256Hex(authenticOrdersFlat);

        String mutatedCompilableOrders = VALID_ORDERS_SCHEMA.replace(
            "{ #unsigned #size 64 } :Int",
            "{ #minSize 1 #maxSize 64 } :String"
        );
        String mutatedOrdersFlat = StvnSchemaFlattener.flatten(
            Map.of("orders.commerce.stvn_d", mutatedCompilableOrders),
            "orders.commerce.stvn_d"
        );
        String mutatedOrdersCas = sha256Hex(mutatedOrdersFlat);

        byte[] ledgerBdBytes = RepoApiWireCodec.encodeDefinitionsBinary0x88(OTHER_LEDGER_SCHEMA, "ledger.finance.stvn_d");

        String textCasRoute = "/api/v1/schemas/cas/" + authenticOrdersCas;
        AtomicInteger casAttempt = new AtomicInteger(0);
        mockServer.onPath(textCasRoute, req -> {
            int attempt = casAttempt.getAndIncrement();
            if (attempt == 0) {
                byte[] mutatedBytes = mutatedCompilableOrders.getBytes(StandardCharsets.UTF_8);
                return StubResponse.of(
                    200,
                    Map.of(
                        RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN_UTF8,
                        RepoHttpHeaders.X_STVN_DOCUMENT_CAS, authenticOrdersCas
                    ),
                    mutatedBytes
                );
            }
            if (attempt == 1) {
                return StubResponse.of(
                    200,
                    Map.of(
                        RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1,
                        RepoHttpHeaders.X_STVN_DOCUMENT_CAS, authenticOrdersCas
                    ),
                    ledgerBdBytes
                );
            }
            byte[] authenticBytes = VALID_ORDERS_SCHEMA.getBytes(StandardCharsets.UTF_8);
            return StubResponse.of(
                200,
                Map.of(
                    RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN_UTF8,
                    RepoHttpHeaders.X_STVN_DOCUMENT_CAS, authenticOrdersCas
                ),
                authenticBytes
            );
        });

        mockServer.onPath("/api/v1/schemas/orders.commerce.stvn_d/source", req -> {
            byte[] authenticBytes = VALID_ORDERS_SCHEMA.getBytes(StandardCharsets.UTF_8);
            return StubResponse.of(
                200,
                Map.of(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN_UTF8),
                authenticBytes
            );
        });

        try (StvnSchemaRegistryClient client = new StvnSchemaRegistryClient(
            StvnRegistryClientConfig.of("http://127.0.0.1:" + mockPort)
        )) {
            SchemaFetchOutcome.TamperedPayloadRejected tamperedText = assertInstanceOf(
                SchemaFetchOutcome.TamperedPayloadRejected.class,
                client.fetchByCasHash(authenticOrdersCas)
            );
            assertEquals(authenticOrdersCas, tamperedText.expectedHash());
            assertEquals(mutatedOrdersCas, tamperedText.computedHash());

            SchemaFetchOutcome.TamperedPayloadRejected tamperedBin = assertInstanceOf(
                SchemaFetchOutcome.TamperedPayloadRejected.class,
                client.fetchBinaryByCasHash(authenticOrdersCas)
            );
            assertEquals(authenticOrdersCas, tamperedBin.expectedHash());

            SchemaFetchOutcome.FoundText verifiedText = assertInstanceOf(
                SchemaFetchOutcome.FoundText.class,
                client.fetchByCasHash(authenticOrdersCas)
            );
            assertEquals("orders.commerce.stvn_d", verifiedText.schemaName());
            assertEquals(authenticOrdersCas, verifiedText.casHash());

            assertInstanceOf(
                SchemaFetchOutcome.TamperedPayloadRejected.class,
                client.fetchSchemaSource("orders.commerce.stvn_d")
            );
        }
    }

    @Test
    @DisplayName("CLIENT-UNIT-05: RemoteStvnSchemaRegistry resolves bundled StvnRepoApi types in O(1) and throws PoisonedRegistryPayloadException on mismatched wire digests")
    void testRemoteStvnSchemaRegistryZeroTrustPoisonGuard() throws Exception {
        StvnDocument ordersDoc = StvnCompiler.compile(VALID_ORDERS_SCHEMA, "orders.commerce.stvn_d", StvnParserConfig.DEFAULT)
            .document().orElseThrow();
        StvnSchema orderIdSchema = ordersDoc.defs().findType(":OrderId").orElseThrow();
        byte[] orderIdSha = StvnSchemaHasher.computeSha256(orderIdSchema);
        String orderIdShaHex = HexFormat.of().formatHex(orderIdSha);
        UUID orderIdUuid = StvnSchemaHasher.hashSchema(orderIdSchema);

        StvnBinaryEncoder encoder = new StvnBinaryEncoder(
            true,
            new SchemaIdentityStrategy.ExplicitSha256(orderIdSha),
            true
        );
        ByteBuffer encodedBuf = encoder.encode(new StvnInt(orderIdSchema, BigInteger.valueOf(42L)));
        byte[] orderFrameBytes = new byte[encodedBuf.remaining()];
        encodedBuf.get(orderFrameBytes);

        String ledgerFlat = StvnSchemaFlattener.flatten(
            Map.of("ledger.finance.stvn_d", OTHER_LEDGER_SCHEMA),
            "ledger.finance.stvn_d"
        );
        String authenticLedgerCas = sha256Hex(ledgerFlat);
        byte[] ledgerBdBytes = RepoApiWireCodec.encodeDefinitionsBinary0x88(OTHER_LEDGER_SCHEMA, "ledger.finance.stvn_d");

        AtomicInteger wireRequests = new AtomicInteger(0);
        mockServer.onPath("/api/v1/schemas/wire-sha256/" + orderIdShaHex, req -> {
            wireRequests.incrementAndGet();
            return StubResponse.of(
                200,
                Map.of(
                    RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1,
                    RepoHttpHeaders.X_STVN_DOCUMENT_CAS, authenticLedgerCas
                ),
                ledgerBdBytes
            );
        });

        String ordersFlat = StvnSchemaFlattener.flatten(
            Map.of("orders.commerce.stvn_d", VALID_ORDERS_SCHEMA),
            "orders.commerce.stvn_d"
        );
        String authenticOrdersCas = sha256Hex(ordersFlat);
        byte[] ordersBdBytes = RepoApiWireCodec.encodeDefinitionsBinary0x88(VALID_ORDERS_SCHEMA, "orders.commerce.stvn_d");
        mockServer.onPath("/api/v1/schemas/wire-uuid/" + orderIdUuid.toString().toLowerCase(Locale.ROOT), req -> {
            wireRequests.incrementAndGet();
            return StubResponse.of(
                200,
                Map.of(
                    RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1,
                    RepoHttpHeaders.X_STVN_DOCUMENT_CAS, authenticOrdersCas,
                    RepoHttpHeaders.X_STVN_SYMBOL_FQNI, ":ForgedMissingSymbol"
                ),
                ordersBdBytes
            );
        });

        try (StvnSchemaRegistryClient client = new StvnSchemaRegistryClient(
            StvnRegistryClientConfig.of("http://127.0.0.1:" + mockPort)
        )) {
            RemoteStvnSchemaRegistry remoteRegistry = new RemoteStvnSchemaRegistry(client);

            StvnSchema serverHealthSchema = StvnRepoApi.findControlPlaneType("ServerHealth").orElseThrow();
            assertEquals(
                serverHealthSchema,
                remoteRegistry.resolveBySha256(StvnSchemaHasher.computeSha256(serverHealthSchema))
            );
            assertEquals(
                serverHealthSchema,
                remoteRegistry.resolveByUuid(StvnSchemaHasher.hashSchema(serverHealthSchema))
            );
            assertEquals(0, wireRequests.get(), "Bundled control-plane types must never trigger HTTP wire lookups");

            assertThrows(
                PoisonedRegistryPayloadException.class,
                () -> StvnBinaryDecoder.open(ByteBuffer.wrap(orderFrameBytes), remoteRegistry)
            );
            assertEquals(0, remoteRegistry.cachedTypeCount(), "Poisoned responses must never populate verified caches");

            assertThrows(
                PoisonedRegistryPayloadException.class,
                () -> remoteRegistry.resolveByUuid(orderIdUuid)
            );
            assertEquals(0, remoteRegistry.cachedTypeCount());
        }
    }

    private static void assertNotNullSocket(Socket socket) {
        assertTrue(socket.isBound());
    }

    private static String sha256Hex(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }

    // =========================================================================
    // ZERO-DEPENDENCY JAVA.BASE LOOPBACK HTTP/1.1 STUB SERVER
    // =========================================================================

    private record StubRequest(String method, String path, Map<String, String> headers, byte[] body) {
        String header(String name) {
            return headers.getOrDefault(name.toLowerCase(Locale.ROOT), "");
        }
    }

    private record StubResponse(int statusCode, Map<String, String> headers, byte[] body) {
        static StubResponse of(int statusCode, Map<String, String> headers, byte[] body) {
            return new StubResponse(statusCode, headers, body);
        }
    }

    @FunctionalInterface
    private interface StubHandler {
        StubResponse handle(StubRequest request);
    }

    private static final class LoopbackHttpStubServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final Map<String, StubHandler> routes = new ConcurrentHashMap<>();
        private final AtomicBoolean running = new AtomicBoolean(true);
        private final Thread acceptThread;

        LoopbackHttpStubServer() throws IOException {
            this.serverSocket = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
            this.acceptThread = Thread.ofVirtual().start(this::acceptLoop);
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        void onPath(String rawPath, StubHandler handler) {
            routes.put(rawPath, handler);
        }

        private void acceptLoop() {
            while (running.get()) {
                try {
                    Socket client = serverSocket.accept();
                    Thread.ofVirtual().start(() -> serviceConnection(client));
                } catch (IOException closed) {
                    if (!running.get()) {
                        return;
                    }
                }
            }
        }

        private void serviceConnection(Socket socket) {
            try (
                Socket s = socket;
                InputStream in = new BufferedInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream()
            ) {
                while (running.get()) {
                    String requestLine = readCrLfLine(in);
                    if (requestLine == null || requestLine.isEmpty()) {
                        return;
                    }
                    String[] parts = requestLine.split(" ");
                    String method = parts.length > 0 ? parts[0] : "GET";
                    String fullTarget = parts.length > 1 ? parts[1] : "/";
                    int qIdx = fullTarget.indexOf('?');
                    String cleanPath = qIdx >= 0 ? fullTarget.substring(0, qIdx) : fullTarget;

                    Map<String, String> headers = new LinkedHashMap<>();
                    int contentLength = 0;
                    while (true) {
                        String headerLine = readCrLfLine(in);
                        if (headerLine == null || headerLine.isEmpty()) {
                            break;
                        }
                        int colon = headerLine.indexOf(':');
                        if (colon > 0) {
                            String hName = headerLine.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                            String hVal = headerLine.substring(colon + 1).trim();
                            headers.put(hName, hVal);
                            if ("content-length".equals(hName)) {
                                contentLength = Integer.parseInt(hVal);
                            }
                        }
                    }

                    byte[] body = contentLength > 0 ? in.readNBytes(contentLength) : new byte[0];
                    StubHandler handler = routes.get(cleanPath);
                    StubResponse resp = handler != null
                        ? handler.handle(new StubRequest(method, cleanPath, headers, body))
                        : StubResponse.of(404, Map.of(), new byte[0]);

                    StringBuilder head = new StringBuilder();
                    head.append("HTTP/1.1 ").append(resp.statusCode()).append(" Response\r\n");
                    head.append("Content-Length: ").append(resp.body().length).append("\r\n");
                    head.append("Connection: close\r\n");
                    for (Map.Entry<String, String> entry : resp.headers().entrySet()) {
                        head.append(entry.getKey()).append(": ").append(entry.getValue()).append("\r\n");
                    }
                    head.append("\r\n");
                    out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
                    if (resp.body().length > 0) {
                        out.write(resp.body());
                    }
                    out.flush();
                    return;
                }
            } catch (IOException ignored) {
            }
        }

        private static String readCrLfLine(InputStream in) throws IOException {
            ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
            int prev = -1;
            while (true) {
                int b = in.read();
                if (b == -1) {
                    return buf.size() == 0 ? null : buf.toString(StandardCharsets.ISO_8859_1);
                }
                if (b == '\n') {
                    byte[] raw = buf.toByteArray();
                    int len = (prev == '\r' && raw.length > 0) ? raw.length - 1 : raw.length;
                    return new String(raw, 0, len, StandardCharsets.ISO_8859_1);
                }
                buf.write(b);
                prev = b;
            }
        }

        @Override
        public void close() {
            running.set(false);
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            try {
                acceptThread.join(500L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
