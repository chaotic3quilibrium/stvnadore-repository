package org.stvnadore.repository.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import org.jspecify.annotations.NullMarked;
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
import org.stvnadore.repository.edge.SchemaPublishHandler;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.ports.CasStoragePort;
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
import java.util.Comparator;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.CRC32C;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Security perimeter integration test verifying zero-trust binary ingress stream verification.
 * Confirms that corrupted CRC-32C streams, truncated buffers, sentinel 0x7 payloads,
 * non-DEFS frames, and spoofed Strategy 0x08 headers are rejected with HTTP 422 and never persisted.
 */
@NullMarked
public class BinaryIngressSecurityIntegrationTest {

    private static Path tempCasRoot = Paths.get("target/temp_cas_sec");
    private static Javalin app = Javalin.create();
    private static int port;
    private static HikariDataSource dataSource = new HikariDataSource();
    private static CasStoragePort casStorage = new FileSystemCasStorage(tempCasRoot);
    private static HttpClient httpClient = HttpClient.newHttpClient();
    private static final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeAll
    static void initAll() throws IOException {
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
    void cleanCasRoot() throws IOException {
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
        if (app != null) {
            app.stop();
        }
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
        if (tempCasRoot != null && Files.exists(tempCasRoot)) {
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
    @DisplayName("SEC-01: Tampered binary payload with CRC-32C trailer rejected with HTTP 422 and zero disk persistence")
    void testTamperedPayloadRejectedWithoutPersistence() throws Exception {
        Path tamperedFixture = Paths.get("target/test-classes/fixtures/syntax/invalid/scalars/binary_crc32c_payload_tampered.stvn_b");
        byte[] payload = Files.readAllBytes(tamperedFixture);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/tampered_test.stvn_bd"))
            .header("Content-Type", "application/stvn-bin")
            .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("CRC-32C trailer mismatch"),
            "Response body must report CRC-32C trailer mismatch: " + response.body());

        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            long casFileCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
            assertEquals(0, casFileCount, "Tampered payload must NEVER be persisted to CAS storage");
        }
    }

    @Test
    @DisplayName("SEC-02: Truncated binary payload below 9 bytes rejected with HTTP 422")
    void testTruncatedPayloadRejected() throws Exception {
        Path truncatedFixture = Paths.get("target/test-classes/fixtures/syntax/invalid/scalars/binary_crc32c_truncated.stvn_b");
        byte[] payload = Files.readAllBytes(truncatedFixture);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/truncated_test.stvn_bd"))
            .header("Content-Type", "application/stvn-bin")
            .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("Buffer too small for STVN binary with CRC-32C trailer"),
            "Response body must report buffer size violation: " + response.body());

        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            long casFileCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
            assertEquals(0, casFileCount, "Truncated payload must NEVER be persisted to CAS storage");
        }
    }

    @Test
    @DisplayName("SEC-03: Strategy Sentinel 0x7 rejected fail-fast with HTTP 422")
    void testSentinelStrategy0x7Rejected() throws Exception {
        Path sentinelFixture = Paths.get("target/test-classes/fixtures/syntax/invalid/scalars/binary_strategy_sentinel_0x7.stvn_b");
        byte[] payload = Files.readAllBytes(sentinelFixture);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/sentinel_test.stvn_bd"))
            .header("Content-Type", "application/stvn-bin")
            .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("Strategy 0x7 is reserved for multi-byte header extension"),
            "Response body must report strategy 0x7 rejection: " + response.body());

        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            long casFileCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
            assertEquals(0, casFileCount, "Sentinel payload must NEVER be persisted to CAS storage");
        }
    }

    @Test
    @DisplayName("SEC-04: Dedicated artifact binary upload router rejects tampered CRC-32C payloads")
    void testDedicatedArtifactRouterRejectsTamperedPayload() throws Exception {
        Path tamperedFixture = Paths.get("target/test-classes/fixtures/syntax/invalid/scalars/binary_crc32c_payload_tampered.stvn_b");
        byte[] payload = Files.readAllBytes(tamperedFixture);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/artifacts/binary/dedicated_tampered_test.stvn_bd"))
            .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("CRC-32C trailer mismatch"));
    }

    @Test
    @DisplayName("SEC-05: Non-ephemeral Strategy 0x0 payload rejected fail-closed with HTTP 422")
    void testStrategy0x0RejectedWithHttp422() throws Exception {
        Path defaultStrategyFixture = Paths.get("target/test-classes/fixtures/syntax/valid/scalars/crc32c_trailer_valid.stvn_b");
        byte[] payload = Files.readAllBytes(defaultStrategyFixture);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/default_strat.stvn_bd"))
            .header("Content-Type", "application/stvn-bin")
            .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("ERR_UNSUPPORTED_STRATEGY"), "Must report ERR_UNSUPPORTED_STRATEGY: " + response.body());
        assertTrue(response.body().contains("Ephemeral Strategy (0x8)"), "Must require Ephemeral Strategy: " + response.body());

        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            long casFileCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
            assertEquals(0, casFileCount, "Strategy 0x0 payload must NEVER be persisted to CAS storage");
        }
    }

    @Test
    @DisplayName("SEC-06: Non-ephemeral Strategy 0x7 payload rejected fail-closed with HTTP 422")
    void testStrategy0x7RejectedWithHttp422() throws Exception {
        byte[] payload = new byte[]{
            'S', 'T', 'V', 'N',
            (byte) 0x87,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0
        };
        appendCrc32c(payload);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/strat_0x7.stvn_bd"))
            .header("Content-Type", "application/stvn-bin")
            .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("ERR_UNSUPPORTED_STRATEGY"));

        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            long casFileCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
            assertEquals(0, casFileCount, "Strategy 0x7 payload must NEVER be persisted to CAS storage");
        }
    }

    @Test
    @DisplayName("SEC-07: Non-ephemeral Strategy 0x1 payload rejected fail-closed with HTTP 422")
    void testStrategy0x1RejectedWithHttp422() throws Exception {
        byte[] payload = new byte[]{
            'S', 'T', 'V', 'N',
            (byte) 0x81,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0
        };
        appendCrc32c(payload);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/strat_0x1.stvn_bd"))
            .header("Content-Type", "application/stvn-bin")
            .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("ERR_UNSUPPORTED_STRATEGY"));
    }

    @Test
    @DisplayName("SEC-08: Non-ephemeral Strategy 0xF payload rejected fail-closed with HTTP 422")
    void testStrategy0xFRejectedWithHttp422() throws Exception {
        byte[] payload = new byte[]{
            'S', 'T', 'V', 'N',
            (byte) 0x8F,
            0, 0, 0, 0, 0,
            0, 0, 0, 0
        };
        appendCrc32c(payload);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/strat_0xF.stvn_bd"))
            .header("Content-Type", "application/stvn-bin")
            .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("ERR_UNSUPPORTED_STRATEGY"));
    }

    @Test
    @DisplayName("SEC-09: Valid Ephemeral Strategy 0x8 binary schema accepted and committed as canonical .stvn_cas.stvn envelope with HTTP 201")
    void testValidEphemeralStrategy0x8Accepted() throws Exception {
        String schemaText = "{\n  :meta {\n    #name \"valid_user\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserRecord {\n      #maxSize 100\n    } :String\n  }\n}";
        byte[] binaryPayload = StvnBinaryTestFixtures.encodeSelfDescribingDefs("valid_user.stvn_bd", schemaText);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/valid_user.stvn_bd"))
            .header("Content-Type", "application/stvn-bin")
            .POST(HttpRequest.BodyPublishers.ofByteArray(binaryPayload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, response.statusCode(), "Valid binary payload must return HTTP 201: " + response.body());

        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            Path casFile = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).findFirst().orElseThrow();
            String persistedText = Files.readString(casFile);
            assertTrue(persistedText.contains("#domain \"stvn_cas\""),
                "Binary upload must persist canonical textual .stvn_cas.stvn envelope rather than raw binary bytes");
        }
    }

    @Test
    @DisplayName("SEC-10A: Pure-IR Gate 2 rejects binary .stvn_bd frame embedding prohibited :type and :body sections with HTTP 422")
    void testGate2BinaryDefsContainingTypeOrBodyRejected() throws Exception {
        String illegalDefsWithTypeAndBody = """
            {
              :meta {
                #name "type_nonzero"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :UserRecord :String
              }
              :type :UserRecord
              :body "illegal_instance"
            }
            """;
        var encoder = new StvnBinaryEncoder(
            true,
            new SchemaIdentityStrategy.SelfDescribingSchema(illegalDefsWithTypeAndBody),
            true
        );
        ByteBuffer buf = encoder.encodeDefinitionsText(
            illegalDefsWithTypeAndBody,
            new StvnDocumentMeta(Optional.of("type_nonzero"), Optional.of("test"), Optional.of(StvnDocumentKind.DEFS))
        );
        byte[] binaryPayload = new byte[buf.remaining()];
        buf.get(binaryPayload);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/type_nonzero.stvn_bd"))
            .header("Content-Type", "application/stvn-bin")
            .POST(HttpRequest.BodyPublishers.ofByteArray(binaryPayload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("E031") && response.body().contains("ERR_DOCUMENT_KIND_MISMATCH"),
            "Must report E031 / ERR_DOCUMENT_KIND_MISMATCH: " + response.body());

        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            long casFileCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
            assertEquals(0, casFileCount, "Invalid Gate 2 payload must NEVER be persisted to CAS storage");
        }
    }

    @Test
    @DisplayName("SEC-10B: Pure-IR Gate 2 rejects binary #BODY (.stvn_b) instance frame uploaded as schema with HTTP 422")
    void testGate2BinaryBodyInstanceFrameRejected() throws Exception {
        String headerSchema = "{:meta{#name \"body_frame\"#domain \"test\"#kind #BODY}:defs{:UserRecord :String}:type :UserRecord}";
        String bodyDoc = "{:meta{#name \"body_frame\"#domain \"test\"#kind #BODY}:defs{:UserRecord :String}:type :UserRecord :body \"alice\"}";
        StvnCompilationResult<StvnDocument> compiledBody = StvnCompiler.compile(bodyDoc, "body_frame.stvn", StvnParserConfig.DEFAULT);
        assertFalse(compiledBody.hasErrors());

        var encoder = new StvnBinaryEncoder(
            true,
            new SchemaIdentityStrategy.SelfDescribingSchema(headerSchema),
            true
        );
        ByteBuffer buf = encoder.encode(compiledBody.document().orElseThrow());
        byte[] binaryPayload = new byte[buf.remaining()];
        buf.get(binaryPayload);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/body_frame.stvn_bd"))
            .header("Content-Type", "application/stvn-bin")
            .POST(HttpRequest.BodyPublishers.ofByteArray(binaryPayload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("E031"), "Must reject #BODY frame with E031: " + response.body());

        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            long casFileCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
            assertEquals(0, casFileCount, "Binary #BODY instance must NEVER be persisted to schema CAS storage");
        }
    }

    @Test
    @DisplayName("SEC-10C: Pure-IR Gate 2 rejects binary .stvn_bd lacking mandatory :defs section or spoofing Strategy 0x08 header")
    void testGate2MissingDefsSectionAndHeaderSpoofingRejected() throws Exception {
        String defsLessSchema = "{:meta{#name \"defs_zero\"#domain \"test\"#kind #DEFS}}";
        var encoder = new StvnBinaryEncoder(
            true,
            new SchemaIdentityStrategy.SelfDescribingSchema(defsLessSchema),
            true
        );
        ByteBuffer buf = encoder.encodeDefinitionsText(
            defsLessSchema,
            new StvnDocumentMeta(Optional.of("defs_zero"), Optional.of("test"), Optional.of(StvnDocumentKind.DEFS))
        );
        byte[] binaryPayload = new byte[buf.remaining()];
        buf.get(binaryPayload);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/defs_zero.stvn_bd"))
            .header("Content-Type", "application/stvn-bin")
            .POST(HttpRequest.BodyPublishers.ofByteArray(binaryPayload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("E031"), "Missing :defs section must report E031: " + response.body());

        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            long casFileCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
            assertEquals(0, casFileCount, "Definitions-less payload must NEVER be persisted to CAS storage");
        }
    }

    @Test
    @DisplayName("SEC-11: Content negotiation serves unwrapped UTF-8 text for application/stvn and Strategy 0x08 .stvn_bd binary for application/stvn-bin")
    void testContentNegotiationTextAndStrategy0x08BinaryRoundTrip() throws Exception {
        String schemaText = "{\n  :meta {\n    #name \"account_owner\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :AccountOwner :String\n  }\n}";
        byte[] binaryPayload = StvnBinaryTestFixtures.encodeSelfDescribingDefs("account_owner.stvn_bd", schemaText);

        HttpRequest uploadReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/account_owner.stvn_bd"))
            .header("Content-Type", "application/stvn-bin")
            .POST(HttpRequest.BodyPublishers.ofByteArray(binaryPayload))
            .build();

        HttpResponse<String> uploadRes = httpClient.send(uploadReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, uploadRes.statusCode(), "Binary schema upload failed: " + uploadRes.body());

        JsonNode json = objectMapper.readTree(uploadRes.body());
        String casHash = json.get("casHash").asText();

        // 1. Fetch requesting application/stvn text
        HttpRequest fetchTextReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
            .header("Accept", "application/stvn")
            .GET()
            .build();

        HttpResponse<String> textRes = httpClient.send(fetchTextReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, textRes.statusCode());
        assertTrue(textRes.headers().firstValue("Content-Type").orElse("").contains("application/stvn"));
        assertEquals(schemaText, textRes.body());

        // 2. Fetch requesting application/stvn-bin binary
        HttpRequest fetchBinReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
            .header("Accept", "application/stvn-bin")
            .GET()
            .build();

        HttpResponse<byte[]> binRes = httpClient.send(fetchBinReq, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, binRes.statusCode());
        assertTrue(binRes.headers().firstValue("Content-Type").orElse("").contains("application/stvn-bin"));
        assertArrayEquals(binaryPayload, binRes.body());

        StvnCompilationResult<StvnDocument> roundTrip = StvnCompiler.compile(
            binRes.body(),
            "account_owner.stvn_bd",
            StvnParserConfig.DEFAULT
        );
        assertFalse(roundTrip.hasErrors());
        assertTrue(roundTrip.document().orElseThrow().defs().findType(":AccountOwner").isPresent());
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
