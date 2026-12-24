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
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryEncoder;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnDocumentKind;
import org.stvnadore.core.ir.StvnDocumentMeta;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.codec.RepoApiWireCodec;
import org.stvnadore.repository.edge.SchemaPublishHandler;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.protocol.RepoErrorEnvelope;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;
import org.stvnadore.repository.support.StvnBinaryTestFixtures;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Comparator;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.CRC32C;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Zero-Jackson security perimeter integration test verifying zero-trust binary ingress stream verification.
 */
class BinaryIngressSecurityIntegrationTest {

    private static Path tempCasRoot = Paths.get("target/temp_cas_sec");
    private static Javalin app = Javalin.create();
    private static int port;
    private static HikariDataSource dataSource = new HikariDataSource();
    private static CasStoragePort casStorage = new FileSystemCasStorage(tempCasRoot);
    private static HttpClient httpClient = HttpClient.newHttpClient();
    private static Path fixturesRoot = Paths.get("target/test-classes/fixtures");

    @BeforeAll
    static void initAll() throws IOException {
        fixturesRoot = StvnBinaryTestFixtures.resolveUnpackedFixturesRoot();
        tempCasRoot = Files.createTempDirectory("stvn_security_test_cas_");
        casStorage = new FileSystemCasStorage(tempCasRoot);

        String dbName = "stvn_sec_" + UUID.randomUUID().toString().replace("-", "");
        String jdbcUrl = "jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE";

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setMaximumPoolSize(5);
        config.setMinimumIdle(1);

        dataSource = new HikariDataSource(config);
        DatabaseInitializer.initialize(dataSource, true);

        var indexRepo = new JdbcIndexRepository(dataSource);
        var catalogCache = new ConcurrentHashMapCache();
        var engine = new SimpleSchemaRepositoryEngine(casStorage, indexRepo, catalogCache);
        var handler = new SchemaPublishHandler(engine, casStorage);

        app = Javalin.create(cfg -> cfg.http.maxRequestSize = StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES + 1_048_576L).start(0);
        handler.configureRoutes(app);
        port = app.port();
        httpClient = HttpClient.newHttpClient();
    }

    @BeforeEach
    void resetState() throws Exception {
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
    @DisplayName("SEC-01..04: Tampered CRC-32C, truncated frames, and Strategy Sentinel 0x7 rejected with HTTP 422 and zero disk persistence")
    void testTamperedTruncatedAndSentinelBinaryPayloadsRejectedWithoutPersistence() throws Exception {
        byte[] tampered = Files.readAllBytes(fixturesRoot.resolve("syntax/invalid/scalars/binary_crc32c_payload_tampered.stvn_b"));
        HttpResponse<String> resTampered = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/tampered_test.stvn_bd"))
                .header("Content-Type", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(tampered))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, resTampered.statusCode());
        RepoErrorEnvelope.ValidationFailed vf1 = assertInstanceOf(
            RepoErrorEnvelope.ValidationFailed.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(resTampered.body())
        );
        assertTrue(vf1.diagnostics().getFirst().message().contains("CRC-32C trailer mismatch"));

        byte[] truncated = Files.readAllBytes(fixturesRoot.resolve("syntax/invalid/scalars/binary_crc32c_truncated.stvn_b"));
        HttpResponse<String> resTruncated = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/truncated_test.stvn_bd"))
                .header("Content-Type", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(truncated))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, resTruncated.statusCode());
        assertTrue(resTruncated.body().contains("Buffer too small for STVN binary with CRC-32C trailer"));

        byte[] sentinel = Files.readAllBytes(fixturesRoot.resolve("syntax/invalid/scalars/binary_strategy_sentinel_0x7.stvn_b"));
        HttpResponse<String> resSentinel = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/sentinel_test.stvn_bd"))
                .header("Content-Type", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(sentinel))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, resSentinel.statusCode());
        assertTrue(resSentinel.body().contains("Strategy 0x7 is reserved for multi-byte header extension"));

        HttpResponse<String> resDedicated = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/artifacts/binary/dedicated_tampered_test.stvn_bd"))
                .POST(HttpRequest.BodyPublishers.ofByteArray(tampered))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, resDedicated.statusCode());
        assertZeroCasShards();
    }

    @Test
    @DisplayName("SEC-05..08: Non-ephemeral Strategies 0x0, 0x1, 0x7, and 0xF rejected fail-closed with HTTP 422 ERR_UNSUPPORTED_STRATEGY")
    void testNonEphemeralStrategiesRejectedFailClosed() throws Exception {
        byte[] strat0 = Files.readAllBytes(fixturesRoot.resolve("syntax/valid/scalars/crc32c_trailer_valid.stvn_b"));
        byte[] strat7 = new byte[41];
        strat7[0] = 'S';
        strat7[1] = 'T';
        strat7[2] = 'V';
        strat7[3] = 'N';
        strat7[4] = (byte) 0x87;
        appendCrc32c(strat7);

        byte[] strat1 = new byte[25];
        strat1[0] = 'S';
        strat1[1] = 'T';
        strat1[2] = 'V';
        strat1[3] = 'N';
        strat1[4] = (byte) 0x81;
        appendCrc32c(strat1);

        byte[] stratF = new byte[14];
        stratF[0] = 'S';
        stratF[1] = 'T';
        stratF[2] = 'V';
        stratF[3] = 'N';
        stratF[4] = (byte) 0x8F;
        appendCrc32c(stratF);

        for (byte[] frame : new byte[][] { strat0, strat7, strat1, stratF }) {
            HttpResponse<byte[]> res = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/non_ephemeral.stvn_bd"))
                    .header("Content-Type", "application/stvn-bin")
                    .header("Accept", "application/stvn-bin")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(frame))
                    .build(),
                HttpResponse.BodyHandlers.ofByteArray()
            );
            assertEquals(422, res.statusCode());
            assertEquals((byte) 0x87, res.body()[4]);
            RepoErrorEnvelope.ValidationFailed vf = assertInstanceOf(
                RepoErrorEnvelope.ValidationFailed.class,
                RepoApiWireCodec.decodeErrorEnvelopeBinary(res.body())
            );
            assertEquals(Optional.of("ERR_UNSUPPORTED_STRATEGY"), vf.diagnostics().getFirst().symbolicId());
        }
        assertZeroCasShards();
    }

    @Test
    @DisplayName("SEC-09..11: Valid Strategy 0x8 accepted as .stvn_cas.stvn, Gate 2 binary rejections enforced, and 0x88 negotiation round-trips")
    void testValidStrategy0x8Gate2RejectionsAndContentNegotiation() throws Exception {
        // SEC-10A: Binary DEFS containing :type and :body
        String illegalDefsWithTypeAndBody = "{\n  :meta { #name \"type_nonzero\" #domain \"test\" #kind #DEFS }\n  :defs { :UserRecord :String }\n  :type :UserRecord\n  :body \"illegal_instance\"\n}";
        var encA = new StvnBinaryEncoder(true, new SchemaIdentityStrategy.SelfDescribingSchema(illegalDefsWithTypeAndBody), true);
        ByteBuffer bufA = encA.encodeDefinitionsText(
            illegalDefsWithTypeAndBody,
            new StvnDocumentMeta(Optional.of("type_nonzero"), Optional.of("test"), Optional.of(StvnDocumentKind.DEFS))
        );
        byte[] bytesA = new byte[bufA.remaining()];
        bufA.get(bytesA);
        HttpResponse<String> resA = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/type_nonzero.stvn_bd"))
                .header("Content-Type", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytesA))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, resA.statusCode());
        assertTrue(resA.body().contains("E031"));

        // SEC-10B: Binary #BODY instance frame
        String headerSchema = "{:meta{#name \"body_frame\"#domain \"test\"#kind #BODY}:defs{:UserRecord :String}:type :UserRecord}";
        String bodyDoc = "{:meta{#name \"body_frame\"#domain \"test\"#kind #BODY}:defs{:UserRecord :String}:type :UserRecord :body \"alice\"}";
        StvnCompilationResult<StvnDocument> compiledBody = StvnCompiler.compile(bodyDoc, "body_frame.stvn", StvnParserConfig.DEFAULT);
        var encB = new StvnBinaryEncoder(true, new SchemaIdentityStrategy.SelfDescribingSchema(headerSchema), true);
        ByteBuffer bufB = encB.encode(compiledBody.document().orElseThrow());
        byte[] bytesB = new byte[bufB.remaining()];
        bufB.get(bytesB);
        HttpResponse<String> resB = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/body_frame.stvn_bd"))
                .header("Content-Type", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytesB))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, resB.statusCode());

        // SEC-10C: Missing :defs section
        String defsLessSchema = "{:meta{#name \"defs_zero\"#domain \"test\"#kind #DEFS}}";
        var encC = new StvnBinaryEncoder(true, new SchemaIdentityStrategy.SelfDescribingSchema(defsLessSchema), true);
        ByteBuffer bufC = encC.encodeDefinitionsText(
            defsLessSchema,
            new StvnDocumentMeta(Optional.of("defs_zero"), Optional.of("test"), Optional.of(StvnDocumentKind.DEFS))
        );
        byte[] bytesC = new byte[bufC.remaining()];
        bufC.get(bytesC);
        HttpResponse<String> resC = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/defs_zero.stvn_bd"))
                .header("Content-Type", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytesC))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, resC.statusCode());
        assertZeroCasShards();

        // SEC-09 & SEC-11: Valid Strategy 0x8 upload + text & binary content negotiation round-trip
        String schemaText = "{\n  :meta {\n    #name \"account_owner\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :AccountOwner :String\n  }\n}";
        byte[] binaryPayload = StvnBinaryTestFixtures.encodeSelfDescribingDefs("account_owner.stvn_bd", schemaText);

        HttpResponse<String> uploadRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/account_owner.stvn_bd"))
                .header("Content-Type", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(binaryPayload))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, uploadRes.statusCode());
        SchemaCatalogEntry entry = RepoApiWireCodec.decodeSchemaCatalogEntryText(uploadRes.body());
        assertEquals("account_owner.test.stvn_d", entry.schemaName());
        String casHash = entry.casHash();

        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            Path casFile = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).findFirst().orElseThrow();
            assertTrue(Files.readString(casFile).contains("#domain \"stvn_cas\""));
        }

        HttpResponse<String> textRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
                .header("Accept", "application/stvn")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, textRes.statusCode());
        assertEquals(schemaText, textRes.body());

        HttpResponse<byte[]> binRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
                .header("Accept", "application/stvn-bin")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(200, binRes.statusCode());
        assertArrayEquals(binaryPayload, binRes.body());
    }

    private static void assertZeroCasShards() throws IOException {
        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            long casFileCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
            assertEquals(0L, casFileCount);
        }
    }

    private static void appendCrc32c(byte[] payload) {
        CRC32C crc = new CRC32C();
        crc.update(payload, 0, payload.length - 4);
        int crcVal = (int) crc.getValue();
        payload[payload.length - 4] = (byte) (crcVal & 0xFF);
        payload[payload.length - 3] = (byte) ((crcVal >>> 8) & 0xFF);
        payload[payload.length - 2] = (byte) ((crcVal >>> 16) & 0xFF);
        payload[payload.length - 1] = (byte) ((crcVal >>> 24) & 0xFF);
    }
}
