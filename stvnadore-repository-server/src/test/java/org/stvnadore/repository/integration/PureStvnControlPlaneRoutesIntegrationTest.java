package org.stvnadore.repository.integration;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.binary.StvnSchemaHasher;
import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.repository.RepositoryApplication;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.codec.RepoApiWireCodec;
import org.stvnadore.repository.codec.RepoHttpHeaders;
import org.stvnadore.repository.codec.RepoMediaTypes;
import org.stvnadore.repository.domain.CasStorageIOException;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.engine.RelationalProjectionSweeper;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasScanner;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.infrastructure.NoOpRegistryAuthAdapter;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.ports.IndexRepositoryPort;
import org.stvnadore.repository.protocol.AuthMode;
import org.stvnadore.repository.protocol.CatalogPage;
import org.stvnadore.repository.protocol.CompileDiagnostic;
import org.stvnadore.repository.protocol.DryRunVerdict;
import org.stvnadore.repository.protocol.ProtocolErrorCode;
import org.stvnadore.repository.protocol.RegistryMode;
import org.stvnadore.repository.protocol.RepoErrorEnvelope;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;
import org.stvnadore.repository.protocol.SchemaDetail;
import org.stvnadore.repository.protocol.ServerHealth;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end HTTP integration suite verifying Pure-STVN content negotiation ({@code 0x87} binary
 * and zero-warning hermetic {@code .stvn} text), {@code 406}/{@code 415} guards, {@code X-STVN-Expected-CAS},
 * {@code X-STVN-Dry-Run}, {@code 503} vs. {@code 202} CAS durability, {@code X-STVN-Supersedes-CAS}
 * lineage DAGs, catalog discovery pagination, and Strategy {@code 0x06}/{@code 0x07} wire digest resolution.
 */
class PureStvnControlPlaneRoutesIntegrationTest {

    private static Path tempCasRoot = Paths.get("target/temp_cas_routes_210");
    private static Javalin app = Javalin.create();
    private static int port;
    private static HikariDataSource dataSource = new HikariDataSource();
    private static FileSystemCasStorage delegateCasStorage = new FileSystemCasStorage(tempCasRoot);
    private static JdbcIndexRepository delegateIndexRepo = new JdbcIndexRepository(dataSource);
    private static final AtomicBoolean failCasWrite = new AtomicBoolean(false);
    private static final AtomicBoolean failCasWritableProbe = new AtomicBoolean(false);
    private static final AtomicBoolean failDbSave = new AtomicBoolean(false);
    private static HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeAll
    static void initAll() throws IOException {
        tempCasRoot = Files.createTempDirectory("stvn_routes_210_");
        delegateCasStorage = new FileSystemCasStorage(tempCasRoot);

        String dbName = "stvn_routes_" + UUID.randomUUID().toString().replace("-", "");
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE");
        config.setMaximumPoolSize(5);
        config.setMinimumIdle(1);

        dataSource = new HikariDataSource(config);
        DatabaseInitializer.initialize(dataSource, true);
        delegateIndexRepo = new JdbcIndexRepository(dataSource);

        CasStoragePort faultInjectableCas = new CasStoragePort() {
            @Override
            public void write(String casHash, byte[] content) {
                if (failCasWrite.get()) {
                    throw new CasStorageIOException("Simulated CAS disk write failure", new IOException("ENOSPC"));
                }
                delegateCasStorage.write(casHash, content);
            }

            @Override
            public Optional<byte[]> read(String casHash) {
                return delegateCasStorage.read(casHash);
            }

            @Override
            public boolean isWritable() {
                return !failCasWritableProbe.get() && delegateCasStorage.isWritable();
            }
        };

        IndexRepositoryPort faultInjectableIndex = new IndexRepositoryPort() {
            @Override
            public void save(SchemaMetadata metadata, String sourceText) {
                if (failDbSave.get()) {
                    throw new RuntimeException("Simulated JDBC connection outage");
                }
                delegateIndexRepo.save(metadata, sourceText);
            }

            @Override
            public void save(
                    SchemaMetadata metadata,
                    String sourceText,
                    StvnDefsCatalog defsCatalog,
                    String eventType,
                    Optional<String> previousCasHash,
                    String principalId
            ) {
                if (failDbSave.get()) {
                    throw new RuntimeException("Simulated JDBC connection outage");
                }
                delegateIndexRepo.save(metadata, sourceText, defsCatalog, eventType, previousCasHash, principalId);
            }

            @Override
            public boolean existsByHash(String casHash) {
                return delegateIndexRepo.existsByHash(casHash);
            }

            @Override
            public Optional<SchemaMetadata> findByShape(String schemaName, String shapeSignature) {
                return delegateIndexRepo.findByShape(schemaName, shapeSignature);
            }

            @Override
            public Optional<SchemaMetadata> findBySchemaName(String schemaName) {
                return delegateIndexRepo.findBySchemaName(schemaName);
            }

            @Override
            public Optional<SchemaMetadata> findByCasHash(String casHash) {
                return delegateIndexRepo.findByCasHash(casHash);
            }

            @Override
            public CatalogPage listSchemas(Optional<String> domain, Optional<String> query, int limit, int offset) {
                return delegateIndexRepo.listSchemas(domain, query, limit, offset);
            }

            @Override
            public Optional<SchemaDetail> findSchemaDetail(String schemaName) {
                return delegateIndexRepo.findSchemaDetail(schemaName);
            }

            @Override
            public List<org.stvnadore.repository.domain.WireSchemaMatch> findByWireSha256(
                    String typeSha256,
                    Optional<String> domain,
                    Optional<String> fqni
            ) {
                return delegateIndexRepo.findByWireSha256(typeSha256, domain, fqni);
            }

            @Override
            public List<org.stvnadore.repository.domain.WireSchemaMatch> findByWireUuid(
                    String typeUuidV8,
                    Optional<String> domain,
                    Optional<String> fqni
            ) {
                return delegateIndexRepo.findByWireUuid(typeUuidV8, domain, fqni);
            }

            @Override
            public boolean isHealthy() {
                return delegateIndexRepo.isHealthy();
            }
        };

        var engine = new SimpleSchemaRepositoryEngine(
            faultInjectableCas,
            faultInjectableIndex,
            new ConcurrentHashMapCache(),
            RegistryMode.IMMUTABLE
        );
        app = RepositoryApplication.createJavalinApp(engine, faultInjectableCas, NoOpRegistryAuthAdapter.INSTANCE).start(0);
        port = app.port();
        httpClient = HttpClient.newHttpClient();
    }

    @BeforeEach
    void resetState() throws Exception {
        failCasWrite.set(false);
        failCasWritableProbe.set(false);
        failDbSave.set(false);

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("DELETE FROM schema_symbol_catalog");
            stmt.execute("DELETE FROM schema_source_audit");
            stmt.execute("UPDATE version_catalog SET supersedes_cas_hash = NULL");
            stmt.execute("DELETE FROM version_catalog");
        }
        if (Files.exists(tempCasRoot)) {
            try (Stream<Path> stream = Files.walk(tempCasRoot)) {
                stream.filter(p -> !p.equals(tempCasRoot))
                    .sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                        }
                    });
            }
        }
    }

    @AfterAll
    static void tearDownAll() throws IOException {
        app.stop();
        if (!dataSource.isClosed()) {
            dataSource.close();
        }
        if (Files.exists(tempCasRoot)) {
            try (Stream<Path> stream = Files.walk(tempCasRoot)) {
                stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (Exception ignored) {
                    }
                });
            }
        }
    }

    @Test
    @DisplayName("ROUTES-01: /api/v1/health 200 vs 503, dual 0x87 binary / zero-warning STRICT .stvn text negotiation, and 406/415 media guards")
    void testHealthDualNegotiationAnd406And415Guards() throws Exception {
        // 1. Default / application/stvn health -> 200 zero-warning STRICT hermetic .stvn
        HttpResponse<String> healthTextRes = httpClient.send(
            HttpRequest.newBuilder().uri(URI.create("http://localhost:" + port + "/api/v1/health")).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, healthTextRes.statusCode());
        assertEquals(RepoMediaTypes.APPLICATION_STVN_UTF8, healthTextRes.headers().firstValue("Content-Type").orElse(""));
        assertZeroWarningStrictStvn(healthTextRes.body());

        ServerHealth healthText = RepoApiWireCodec.decodeServerHealthText(healthTextRes.body());
        assertEquals("2.1.0", healthText.serverVersion());
        assertEquals(RegistryMode.IMMUTABLE, healthText.registryMode());
        assertEquals(AuthMode.NONE, healthText.authMode());
        assertTrue(healthText.databaseHealthy());
        assertTrue(healthText.casWritable());

        // 2. Accept: application/stvn-bin; proto=1 -> 200 Strategy 0x07 (0x87) binary frame
        HttpResponse<byte[]> healthBinRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/health"))
                .header(RepoHttpHeaders.ACCEPT, RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(200, healthBinRes.statusCode());
        assertEquals(RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1, healthBinRes.headers().firstValue("Content-Type").orElse(""));
        assertEquals((byte) 0x87, healthBinRes.body()[4]);
        assertEquals(healthText, RepoApiWireCodec.decodeServerHealthBinary(healthBinRes.body()));

        // 3. Unwritable CAS -> 503 Service Unavailable with casWritable = false
        failCasWritableProbe.set(true);
        HttpResponse<String> degradedRes = httpClient.send(
            HttpRequest.newBuilder().uri(URI.create("http://localhost:" + port + "/api/v1/health")).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(503, degradedRes.statusCode());
        assertFalse(RepoApiWireCodec.decodeServerHealthText(degradedRes.body()).casWritable());
        failCasWritableProbe.set(false);

        // 4. Refinement #3: Accept: application/json -> 406 Not Acceptable with textual application/stvn; charset=utf-8 #5 :ProtocolError
        HttpResponse<String> notAcceptableRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/health"))
                .header(RepoHttpHeaders.ACCEPT, "application/json")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(406, notAcceptableRes.statusCode());
        assertEquals(RepoMediaTypes.APPLICATION_STVN_UTF8, notAcceptableRes.headers().firstValue("Content-Type").orElse(""));
        assertZeroWarningStrictStvn(notAcceptableRes.body());
        RepoErrorEnvelope.Protocol err406 = assertInstanceOf(
            RepoErrorEnvelope.Protocol.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(notAcceptableRes.body())
        );
        assertEquals(ProtocolErrorCode.NOT_ACCEPTABLE.name(), err406.error().errorCode());

        // 5. Content-Type: application/json on POST -> 415 Unsupported Media Type
        HttpResponse<byte[]> err415Res = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/orders.commerce.stvn_d"))
                .header(RepoHttpHeaders.CONTENT_TYPE, "application/json")
                .header(RepoHttpHeaders.ACCEPT, RepoMediaTypes.APPLICATION_STVN_BIN)
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(415, err415Res.statusCode());
        RepoErrorEnvelope.Protocol err415 = assertInstanceOf(
            RepoErrorEnvelope.Protocol.class,
            RepoApiWireCodec.decodeErrorEnvelopeBinary(err415Res.body())
        );
        assertEquals(ProtocolErrorCode.UNSUPPORTED_MEDIA_TYPE.name(), err415.error().errorCode());
    }

    @Test
    @DisplayName("ROUTES-02: X-STVN-Expected-CAS (#None span on mismatch), X-STVN-Dry-Run zero-write pre-flight, and 503 vs 202 CAS durability")
    void testExpectedCasDryRunAnd503Vs202Durability() throws Exception {
        String name = "invoice.billing.stvn_d";
        String source = """
            {
              :meta {
                #name "invoice"
                #domain "billing"
                #kind #DEFS
              }
              :defs {
                :InvoiceId { #unsigned #size 64 } :Int
                :RedundantCount { #unsigned #size 16 #minIncl 0 } :Int
              }
            }
            """;
        String flat = StvnSchemaFlattener.flatten(Map.of(name, source), name);
        String authenticCas = sha256Hex(flat);

        // 1. X-STVN-Expected-CAS mismatch -> 422 #1 E031 / ERR_CAS_PREIMAGE_MISMATCH with #None span and 0 writes
        HttpResponse<String> mismatchRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + name))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.X_STVN_EXPECTED_CAS, "0".repeat(64))
                .POST(HttpRequest.BodyPublishers.ofString(source))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, mismatchRes.statusCode());
        assertZeroWarningStrictStvn(mismatchRes.body());
        RepoErrorEnvelope.ValidationFailed mismatchVf = assertInstanceOf(
            RepoErrorEnvelope.ValidationFailed.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(mismatchRes.body())
        );
        CompileDiagnostic mismatchDiag = mismatchVf.diagnostics().getFirst();
        assertTrue(mismatchDiag.span().isEmpty(), "Header preimage mismatch must encode #None span");
        assertEquals(Optional.of("E031"), mismatchDiag.canonicalCode());
        assertEquals(Optional.of("ERR_CAS_PREIMAGE_MISMATCH"), mismatchDiag.symbolicId());
        assertFalse(delegateIndexRepo.existsByHash(authenticCas));

        // 2. X-STVN-Dry-Run: true -> 200 :DryRunVerdict (wouldCreate = true, W003 warning included, 0 disk/DB writes)
        HttpResponse<String> dryNewRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + name))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.X_STVN_EXPECTED_CAS, authenticCas)
                .header(RepoHttpHeaders.X_STVN_DRY_RUN, "true")
                .POST(HttpRequest.BodyPublishers.ofString(source))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, dryNewRes.statusCode());
        assertZeroWarningStrictStvn(dryNewRes.body());
        DryRunVerdict dryNew = RepoApiWireCodec.decodeDryRunVerdictText(dryNewRes.body());
        assertTrue(dryNew.wouldCreate());
        assertEquals(authenticCas, dryNew.projectedEntry().casHash());
        assertEquals(1, dryNew.nonBlockingWarnings().size());
        assertFalse(delegateIndexRepo.existsByHash(authenticCas));
        assertTrue(delegateCasStorage.read(authenticCas).isEmpty());

        // 3. Physical CAS write IOException -> 503 Service Unavailable (#5 STORAGE_UNAVAILABLE), NEVER 202!
        failCasWrite.set(true);
        HttpResponse<String> casFailRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + name))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .POST(HttpRequest.BodyPublishers.ofString(source))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(503, casFailRes.statusCode());
        RepoErrorEnvelope.Protocol err503 = assertInstanceOf(
            RepoErrorEnvelope.Protocol.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(casFailRes.body())
        );
        assertEquals(ProtocolErrorCode.STORAGE_UNAVAILABLE.name(), err503.error().errorCode());
        failCasWrite.set(false);

        // 4. Physical CAS write succeeds + JDBC save fails -> 202 Accepted, followed by RelationalProjectionSweeper SWEEPER_RESTORED
        failDbSave.set(true);
        HttpResponse<String> deferredRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + name))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.X_STVN_EXPECTED_CAS, authenticCas)
                .POST(HttpRequest.BodyPublishers.ofString(source))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(202, deferredRes.statusCode());
        assertEquals("1", deferredRes.headers().firstValue(RepoHttpHeaders.X_STVN_WARNINGS_COUNT).orElse(""));
        SchemaCatalogEntry deferredEntry = RepoApiWireCodec.decodeSchemaCatalogEntryText(deferredRes.body());
        assertEquals(authenticCas, deferredEntry.casHash());
        assertTrue(delegateCasStorage.read(authenticCas).isPresent());
        assertFalse(delegateIndexRepo.existsByHash(authenticCas));
        failDbSave.set(false);

        RelationalProjectionSweeper sweeper = new RelationalProjectionSweeper(
            delegateCasStorage,
            delegateIndexRepo,
            new FileSystemCasScanner(tempCasRoot),
            tempCasRoot
        );
        sweeper.run();
        assertTrue(delegateIndexRepo.existsByHash(authenticCas));

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT event_type FROM schema_source_audit WHERE cas_hash = '" + authenticCas + "'")) {
            assertTrue(rs.next());
            assertEquals("SWEEPER_RESTORED", rs.getString("event_type"));
        }

        // 5. Dry-run on existing idempotent schema -> wouldCreate = false
        HttpResponse<byte[]> dryIdempRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + name))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.ACCEPT, RepoMediaTypes.APPLICATION_STVN_BIN)
                .header(RepoHttpHeaders.X_STVN_DRY_RUN, "true")
                .POST(HttpRequest.BodyPublishers.ofString(source))
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(200, dryIdempRes.statusCode());
        DryRunVerdict dryIdemp = RepoApiWireCodec.decodeDryRunVerdictBinary(dryIdempRes.body());
        assertFalse(dryIdemp.wouldCreate());
    }

    @Test
    @DisplayName("ROUTES-03: X-STVN-Supersedes-CAS lineage DAG, catalog pagination, source/shape lookups, and Strategy 0x06/0x07 wire ambiguity (409 #4) vs disambiguation (200)")
    void testSupersedesLineageDiscoveryAndWireDigestResolution() throws Exception {
        String v1Name = "orders_v1.commerce.stvn_d";
        String v1Source = "{\n  :meta { #name \"orders_v1\" #domain \"commerce\" #kind #DEFS }\n  :defs {\n    :SharedCurrency :Enum[#USD #EUR]\n    :OrderV1 :Tuple(:SharedCurrency :Int)\n  }\n}";
        String v2Name = "orders_v2.commerce.stvn_d";
        String v2Source = "{\n  :meta { #name \"orders_v2\" #domain \"commerce\" #kind #DEFS }\n  :defs {\n    :SharedCurrency :Enum[#USD #EUR]\n    :OrderV2 :Tuple(:SharedCurrency :Int :String)\n  }\n}";
        String otherDomainSource = "{\n  :meta { #name \"ledger_v1\" #domain \"finance\" #kind #DEFS }\n  :defs {\n    :LedgerEntry :Int\n  }\n}";

        // Publish v1
        HttpResponse<String> r1 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + v1Name))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .POST(HttpRequest.BodyPublishers.ofString(v1Source))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, r1.statusCode());
        SchemaCatalogEntry e1 = RepoApiWireCodec.decodeSchemaCatalogEntryText(r1.body());

        // Publish v2 superseding v1
        HttpResponse<String> r2 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + v2Name))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.X_STVN_SUPERSEDES_CAS, e1.casHash())
                .POST(HttpRequest.BodyPublishers.ofString(v2Source))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, r2.statusCode());
        SchemaCatalogEntry e2 = RepoApiWireCodec.decodeSchemaCatalogEntryText(r2.body());
        assertEquals(Optional.of(e1.casHash()), e2.supersedesCasHash());

        // Cross-domain supersedes must fail closed with 422 E031 / ERR_INVALID_SUPERSEDES_LINEAGE
        HttpResponse<String> crossDomainRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/ledger_v1.finance.stvn_d"))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.X_STVN_SUPERSEDES_CAS, e1.casHash())
                .POST(HttpRequest.BodyPublishers.ofString(otherDomainSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, crossDomainRes.statusCode());
        RepoErrorEnvelope.ValidationFailed crossVf = assertInstanceOf(
            RepoErrorEnvelope.ValidationFailed.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(crossDomainRes.body())
        );
        assertEquals(Optional.of("ERR_INVALID_SUPERSEDES_LINEAGE"), crossVf.diagnostics().getFirst().symbolicId());
        assertTrue(crossVf.diagnostics().getFirst().span().isEmpty());

        // Unknown supersedes hash -> 422
        HttpResponse<String> unknownSupRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/ledger_v1.finance.stvn_d"))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.X_STVN_SUPERSEDES_CAS, "f".repeat(64))
                .POST(HttpRequest.BodyPublishers.ofString(otherDomainSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, unknownSupRes.statusCode());

        // Valid finance schema without supersedes -> 201
        HttpResponse<String> r3 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/ledger_v1.finance.stvn_d"))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .POST(HttpRequest.BodyPublishers.ofString(otherDomainSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, r3.statusCode());

        // Verify GET /api/v1/schemas/{name} reverse supersededByCasHashes on v1
        HttpResponse<String> v1DetailRes = httpClient.send(
            HttpRequest.newBuilder().uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + v1Name)).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, v1DetailRes.statusCode());
        assertZeroWarningStrictStvn(v1DetailRes.body());
        SchemaDetail v1Detail = RepoApiWireCodec.decodeSchemaDetailText(v1DetailRes.body());
        assertEquals(List.of(e2.casHash()), v1Detail.supersededByCasHashes());

        // Verify GET /api/v1/schemas/{name}/source in text and 0x88 binary
        HttpResponse<String> v1SourceRes = httpClient.send(
            HttpRequest.newBuilder().uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + v1Name + "/source")).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, v1SourceRes.statusCode());
        assertEquals(e1.casHash(), v1SourceRes.headers().firstValue(RepoHttpHeaders.X_STVN_DOCUMENT_CAS).orElse(""));
        assertEquals(v1Source.trim(), v1SourceRes.body().trim());

        // Verify GET /api/v1/schemas pagination & query validation
        HttpResponse<String> pageRes = httpClient.send(
            HttpRequest.newBuilder().uri(URI.create("http://localhost:" + port + "/api/v1/schemas?domain=commerce&limit=1&offset=0")).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, pageRes.statusCode());
        assertZeroWarningStrictStvn(pageRes.body());
        CatalogPage page = RepoApiWireCodec.decodeCatalogPageText(pageRes.body());
        assertEquals(2, page.totalCount());
        assertEquals(1, page.items().size());
        assertEquals(v1Name, page.items().getFirst().schemaName());

        HttpResponse<String> badLimitRes = httpClient.send(
            HttpRequest.newBuilder().uri(URI.create("http://localhost:" + port + "/api/v1/schemas?limit=2048")).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badLimitRes.statusCode());

        // Verify Strategy 0x07 /wire-sha256/ and Strategy 0x06 /wire-uuid/:
        // 1. Unique root type :OrderV2 resolves uniquely (200 OK + X-STVN-Document-CAS + X-STVN-Symbol-FQNI)
        StvnDocument v2Doc = StvnCompiler.compile(v2Source, v2Name, StvnParserConfig.DEFAULT).document().orElseThrow();
        StvnSchema orderV2Schema = v2Doc.defs().findType(":OrderV2").orElseThrow();
        String orderV2Sha = HexFormat.of().formatHex(StvnSchemaHasher.computeSha256(orderV2Schema));
        String orderV2Uuid = StvnSchemaHasher.hashSchema(orderV2Schema).toString().toLowerCase(Locale.ROOT);

        HttpResponse<String> uniqueShaRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/wire-sha256/" + orderV2Sha))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, uniqueShaRes.statusCode());
        assertEquals(e2.casHash(), uniqueShaRes.headers().firstValue(RepoHttpHeaders.X_STVN_DOCUMENT_CAS).orElse(""));
        assertEquals(":OrderV2", uniqueShaRes.headers().firstValue(RepoHttpHeaders.X_STVN_SYMBOL_FQNI).orElse(""));
        assertEquals(v2Source.trim(), uniqueShaRes.body().trim());

        HttpResponse<byte[]> uniqueUuidBinRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/wire-uuid/" + orderV2Uuid))
                .header(RepoHttpHeaders.ACCEPT, RepoMediaTypes.APPLICATION_STVN_BIN)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(200, uniqueUuidBinRes.statusCode());
        assertEquals((byte) 0x88, uniqueUuidBinRes.body()[4]);
        assertEquals(v2Source.trim(), RepoApiWireCodec.decodeDefinitionsBinary0x88(uniqueUuidBinRes.body()).trim());

        // 2. Shared helper type :SharedCurrency exported by BOTH orders_v1 and orders_v2 -> 409 #4 :AmbiguousWireTypeError
        StvnSchema sharedCurrencySchema = v2Doc.defs().findType(":SharedCurrency").orElseThrow();
        String sharedSha = HexFormat.of().formatHex(StvnSchemaHasher.computeSha256(sharedCurrencySchema));
        String sharedUuid = StvnSchemaHasher.hashSchema(sharedCurrencySchema).toString().toLowerCase(Locale.ROOT);

        HttpResponse<String> ambigShaRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/wire-sha256/" + sharedSha))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(409, ambigShaRes.statusCode());
        assertZeroWarningStrictStvn(ambigShaRes.body());
        RepoErrorEnvelope.AmbiguousWireType ambigErr = assertInstanceOf(
            RepoErrorEnvelope.AmbiguousWireType.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(ambigShaRes.body())
        );
        assertEquals(sharedSha, ambigErr.error().lookupKey());
        assertEquals(2, ambigErr.error().candidateSchemas().size());

        HttpResponse<byte[]> ambigUuidRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/wire-uuid/" + sharedUuid))
                .header(RepoHttpHeaders.ACCEPT, RepoMediaTypes.APPLICATION_STVN_BIN)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(409, ambigUuidRes.statusCode());
        assertInstanceOf(
            RepoErrorEnvelope.AmbiguousWireType.class,
            RepoApiWireCodec.decodeErrorEnvelopeBinary(ambigUuidRes.body())
        );

        // 3. Malformed wire digests -> 400 BAD_REQUEST; unknown wire digests -> 404 NOT_FOUND
        HttpResponse<String> badWireSha = httpClient.send(
            HttpRequest.newBuilder().uri(URI.create("http://localhost:" + port + "/api/v1/schemas/wire-sha256/not-hex")).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badWireSha.statusCode());

        HttpResponse<String> badWireUuid = httpClient.send(
            HttpRequest.newBuilder().uri(URI.create("http://localhost:" + port + "/api/v1/schemas/wire-uuid/NOT-LOWER-UUID")).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badWireUuid.statusCode());

        HttpResponse<String> missingWireSha = httpClient.send(
            HttpRequest.newBuilder().uri(URI.create("http://localhost:" + port + "/api/v1/schemas/wire-sha256/" + "a".repeat(64))).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(404, missingWireSha.statusCode());
    }

    private static void assertZeroWarningStrictStvn(String stvnDocumentText) {
        StvnCompilationResult<StvnDocument> compiled = StvnCompiler.compile(
            stvnDocumentText,
            "control_plane_response.stvn",
            StvnParserConfig.STRICT
        );
        assertFalse(compiled.hasErrors(), () -> "Control-plane hermetic .stvn failed STRICT compile: " + compiled.diagnostics());
        assertFalse(compiled.hasWarnings(), () -> "Control-plane hermetic .stvn emitted warnings: " + compiled.diagnostics());
    }

    private static String sha256Hex(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }
}
