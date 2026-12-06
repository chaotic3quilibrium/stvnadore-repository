package org.stvnadore.repository;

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
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnDocumentKind;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.CRC32C;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Comprehensive integration regression test suite verifying the STVN Nominal Bijectivity Invariant
 * ($1:1$ Law), STVN 2.0.0 CAS preimage divergence, pre-write conflict rejection disk invariance,
 * Strategy 0x08 (.stvn_bd) binary wire content negotiation, and diamond include resolution.
 */
@NullMarked
public class StvnCasBijectivityRegressionTest {

    private static Path tempCasRoot = Paths.get("target/temp_cas_bijectivity");
    private static Javalin app = Javalin.create();
    private static int port;
    private static HikariDataSource dataSource = new HikariDataSource();
    private static CasStoragePort casStorage = new FileSystemCasStorage(tempCasRoot);
    private static HttpClient httpClient = HttpClient.newHttpClient();
    private static final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeAll
    static void initAll() throws IOException {
        tempCasRoot = Files.createTempDirectory("stvn_bijectivity_cas_");
        casStorage = new FileSystemCasStorage(tempCasRoot);

        String dbName = "stvn_bij_" + UUID.randomUUID().toString().replace("-", "");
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
        // Clear database records respecting foreign-key dependency order
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("DELETE FROM schema_symbol_catalog");
            stmt.execute("DELETE FROM schema_source_audit");
            stmt.execute("DELETE FROM version_catalog");
        }

        // Clean CAS filesystem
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
    @DisplayName("BIJECT-01: Bijective CAS lookups across STVN 2.0.0 types (sized ints, temporal scales/modes, sized strings)")
    void testBijectiveCasLookupsAcrossModernCanonicalTypes() throws Exception {
        Map<String, String> schemas = Map.ofEntries(
            Map.entry("schema_int_16.stvn_d", "{\n  :meta {\n    #name \"schema_int_16\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :Val { #size 16 } :Int\n  }\n}"),
            Map.entry("schema_int_64.stvn_d", "{\n  :meta {\n    #name \"schema_int_64\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :Val { #size 64 } :Int\n  }\n}"),
            Map.entry("schema_int_bare.stvn_d", "{\n  :meta {\n    #name \"schema_int_bare\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :Val :Int\n  }\n}"),
            Map.entry("schema_int_unsigned_48.stvn_d", "{\n  :meta {\n    #name \"schema_int_unsigned_48\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :Val { #unsigned #size 48 } :Int\n  }\n}"),

            Map.entry("schema_time_s.stvn_d", "{\n  :meta {\n    #name \"schema_time_s\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :Ts { #s } :TimeEpoch\n  }\n}"),
            Map.entry("schema_time_ms.stvn_d", "{\n  :meta {\n    #name \"schema_time_ms\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :Ts { #ms } :TimeEpoch\n  }\n}"),
            Map.entry("schema_time_us.stvn_d", "{\n  :meta {\n    #name \"schema_time_us\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :Ts { #us } :TimeEpoch\n  }\n}"),
            Map.entry("schema_time_ns.stvn_d", "{\n  :meta {\n    #name \"schema_time_ns\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :Ts { #ns } :TimeEpoch\n  }\n}"),

            Map.entry("schema_dt_offset.stvn_d", "{\n  :meta {\n    #name \"schema_dt_offset\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :Dt { #offset } :DateTime\n  }\n}"),
            Map.entry("schema_dt_zoned.stvn_d", "{\n  :meta {\n    #name \"schema_dt_zoned\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :Dt { #zoned } :DateTime\n  }\n}"),
            Map.entry("schema_dt_audited.stvn_d", "{\n  :meta {\n    #name \"schema_dt_audited\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :Dt { #audited } :DateTime\n  }\n}"),

            Map.entry("schema_str_bounded.stvn_d", "{\n  :meta {\n    #name \"schema_str_bounded\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :Str { #minSize 1 #maxSize 20 } :String\n  }\n}"),
            Map.entry("schema_str_bare.stvn_d", "{\n  :meta {\n    #name \"schema_str_bare\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :Str :String\n  }\n}")
        );

        Map<String, String> publishedHashes = new HashMap<>();

        for (Map.Entry<String, String> entry : schemas.entrySet()) {
            String name = entry.getKey();
            String source = entry.getValue();

            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + name))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(source))
                .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(201, response.statusCode(), "Failed to publish " + name + ": " + response.body());

            JsonNode json = objectMapper.readTree(response.body());
            String casHash = json.get("casHash").asText();
            assertNotNull(casHash);
            assertEquals(64, casHash.length());

            String shape = StvnSchemaFlattener.flatten(Map.of(name, source), name);
            byte[] expectedHashBytes = MessageDigest.getInstance("SHA-256").digest(shape.getBytes(StandardCharsets.UTF_8));
            String expectedHash = HexFormat.of().formatHex(expectedHashBytes);
            assertEquals(expectedHash, casHash, "Computed CAS hash mismatch for " + name);

            publishedHashes.put(name, casHash);
        }

        Set<String> distinctHashes = new HashSet<>(publishedHashes.values());
        assertEquals(schemas.size(), distinctHashes.size(),
            "All schemas must produce mutually distinct CAS hashes (no collisions across 2.0.0 types)");

        for (Map.Entry<String, String> entry : schemas.entrySet()) {
            String name = entry.getKey();
            String source = entry.getValue();
            String casHash = publishedHashes.get(name);

            HttpRequest getRequest = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
                .header("Accept", "application/stvn")
                .GET()
                .build();

            HttpResponse<String> getResponse = httpClient.send(getRequest, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, getResponse.statusCode(), "Failed to retrieve CAS hash for " + name);
            assertEquals(source.trim(), getResponse.body().trim(), "Retrieved content must match original source for " + name);

            Path shardedFile = tempCasRoot.resolve(casHash.substring(0, 2)).resolve(casHash + ".stvn_cas.stvn");
            assertTrue(Files.exists(shardedFile), "Physical CAS envelope must exist at 2/64 path for " + name);
        }
    }

    @Test
    @DisplayName("BIJECT-02: Pre-write conflict rejection and strict physical CAS disk invariance")
    void testPreWriteConflictRejectionAndDiskInvariance() throws Exception {
        String canonicalName = "CanonicalOrder.stvn_d";
        String aliasName = "CanonicalOrder.orders.stvn_d";
        String sharedSource = """
            {
              :meta {
                #name "CanonicalOrder"
                #domain "orders"
                #kind #DEFS
              }
              :defs {
                :package :com/example/orders {
                  :OrderId { #size 64 } :Int
                  :OrderNotes { #maxSize 255 } :String
                }
              }
            }
            """;

        HttpRequest req1 = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + canonicalName))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(sharedSource))
            .build();

        HttpResponse<String> res1 = httpClient.send(req1, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, res1.statusCode(), "Canonical publication must return 201 Created");

        long baselineCount;
        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            baselineCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
        }
        assertEquals(1L, baselineCount, "Exactly 1 CAS file must exist after initial publication");

        HttpRequest reqAlias = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + aliasName))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(sharedSource))
            .build();

        HttpResponse<String> resAlias = httpClient.send(reqAlias, HttpResponse.BodyHandlers.ofString());
        assertEquals(409, resAlias.statusCode(), "Alias conflict must return HTTP 409 Conflict");
        assertTrue(resAlias.body().contains("already registered under schema") || resAlias.body().contains("Conflict"),
            "Response must report alias conflict: " + resAlias.body());

        long afterAliasCount;
        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            afterAliasCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
        }
        assertEquals(baselineCount, afterAliasCount, "Alias conflict must NEVER persist a duplicate or orphaned CAS envelope");

        String mutatedSource = """
            {
              :meta {
                #name "CanonicalOrder"
                #domain "orders"
                #kind #DEFS
              }
              :defs {
                :package :com/example/orders {
                  :OrderId :Int
                  :OrderNotes { #maxSize 100 } :String
                }
              }
            }
            """;

        HttpRequest reqMutation = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + canonicalName))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(mutatedSource))
            .build();

        HttpResponse<String> resMutation = httpClient.send(reqMutation, HttpResponse.BodyHandlers.ofString());
        assertEquals(409, resMutation.statusCode(), "Schema mutation must return HTTP 409 Conflict");
        assertTrue(resMutation.body().contains("already exists with hash") || resMutation.body().contains("Mutations are prohibited"),
            "Response must report schema mutation conflict: " + resMutation.body());

        long afterMutationCount;
        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            afterMutationCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
        }
        assertEquals(baselineCount, afterMutationCount, "Mutation conflict must NEVER write to physical CAS storage");
    }

    @Test
    @DisplayName("BIJECT-03: Strategy 0x08 (0x88) .stvn_bd binary wire content negotiation, Strategy 0x07 ingress rejection, and binary round-trip")
    void testStrategy0x08BinaryContentNegotiationAndRoundTrip() throws Exception {
        String schemaName = "DeviceTelemetry.stvn_d";
        String schemaSource = """
            {
              :meta {
                #name "DeviceTelemetry"
                #domain "iot"
                #kind #DEFS
              }
              :defs {
                :package :com/example/iot {
                  :DeviceId { #unsigned #size 16 } :Int
                  :Reading { #exact } :Float
                }
              }
            }""";

        // 1. Publish schema via text endpoint
        HttpRequest pubReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(schemaSource))
            .build();

        HttpResponse<String> pubRes = httpClient.send(pubReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, pubRes.statusCode());

        JsonNode json = objectMapper.readTree(pubRes.body());
        String casHash = json.get("casHash").asText();

        // 2. Fetch CAS payload requesting binary wire envelope Accept: application/stvn-bin
        HttpRequest binReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
            .header("Accept", "application/stvn-bin")
            .GET()
            .build();

        HttpResponse<byte[]> binRes = httpClient.send(binReq, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, binRes.statusCode());
        assertTrue(binRes.headers().firstValue("Content-Type").orElse("").contains("application/stvn-bin"),
            "Content-Type header must indicate application/stvn-bin");

        byte[] wireBytes = binRes.body();
        assertTrue(wireBytes.length >= 20, "Binary payload must include 5-byte header, Byte 5 meta, SelfDescribingSchema, payload, and CRC-32C trailer");

        assertEquals((byte) 'S', wireBytes[0]);
        assertEquals((byte) 'T', wireBytes[1]);
        assertEquals((byte) 'V', wireBytes[2]);
        assertEquals((byte) 'N', wireBytes[3]);
        assertEquals((byte) 0x88, wireBytes[4], "Control byte must be 0x88 (Strategy 0x08 SelfDescribingSchema with CRC-32C trailer)");

        // 3. Verify pure-IR decoding via StvnBinaryDecoder.open and StvnCompiler.compile
        StvnBinaryDecoder.RootPointer root = StvnBinaryDecoder.open(ByteBuffer.wrap(wireBytes));
        assertNotNull(root);
        assertTrue(root.context().identityStrategy().isPresent());
        SchemaIdentityStrategy.SelfDescribingSchema selfStrategy =
            assertInstanceOf(SchemaIdentityStrategy.SelfDescribingSchema.class, root.context().identityStrategy().get());
        assertEquals(schemaSource, selfStrategy.schemaSourceText());

        StvnCompilationResult<StvnDocument> compiledWire = StvnCompiler.compile(
            wireBytes,
            "DeviceTelemetry.stvn_bd",
            StvnParserConfig.DEFAULT
        );
        assertFalse(compiledWire.hasErrors(), "Retrieved .stvn_bd frame must compile cleanly: " + compiledWire.diagnostics());
        assertEquals(StvnDocumentKind.DEFS, compiledWire.document().orElseThrow().requireMeta().kind().orElseThrow());

        // 4. Verify Strategy 0x7 binary artifact upload is rejected with HTTP 422 under Strategy 0x8 whitelist
        byte[] strategy0x7Bytes = new byte[]{
            'S', 'T', 'V', 'N',
            (byte) 0x87,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0
        };
        CRC32C crc = new CRC32C();
        crc.update(strategy0x7Bytes, 0, strategy0x7Bytes.length - 4);
        int crcVal = (int) crc.getValue();
        strategy0x7Bytes[strategy0x7Bytes.length - 4] = (byte) (crcVal & 0xFF);
        strategy0x7Bytes[strategy0x7Bytes.length - 3] = (byte) ((crcVal >>> 8) & 0xFF);
        strategy0x7Bytes[strategy0x7Bytes.length - 2] = (byte) ((crcVal >>> 16) & 0xFF);
        strategy0x7Bytes[strategy0x7Bytes.length - 1] = (byte) ((crcVal >>> 24) & 0xFF);

        HttpRequest uploadReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/artifacts/binary/telemetry_artifact.stvn_bd"))
            .POST(HttpRequest.BodyPublishers.ofByteArray(strategy0x7Bytes))
            .build();

        HttpResponse<String> uploadRes = httpClient.send(uploadReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(422, uploadRes.statusCode(), "Strategy 0x7 binary upload must be rejected with HTTP 422: " + uploadRes.body());
        assertTrue(uploadRes.body().contains("ERR_UNSUPPORTED_STRATEGY"));

        // 5. Verify uploading Strategy 0x8 binary schema returns HTTP 201 and re-upload returns HTTP 200 IdempotentCollision
        String binarySchemaText = """
            {
              :meta {
                #name "BinaryDeviceTelemetry"
                #domain "iot"
                #kind #DEFS
              }
              :defs {
                :package :com/example/iot {
                  :DeviceId { #unsigned #size 16 } :Int
                  :Reading { #exact } :Float
                }
              }
            }""";
        byte[] valid0x8Payload = StvnBinaryTestFixtures.encodeSelfDescribingDefs("BinaryDeviceTelemetry.stvn_bd", binarySchemaText);

        HttpRequest firstUploadReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/artifacts/binary/BinaryDeviceTelemetry.stvn_bd"))
            .POST(HttpRequest.BodyPublishers.ofByteArray(valid0x8Payload))
            .build();

        HttpResponse<String> firstUploadRes = httpClient.send(firstUploadReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, firstUploadRes.statusCode(), "Initial upload must return HTTP 201: " + firstUploadRes.body());

        JsonNode firstJson = objectMapper.readTree(firstUploadRes.body());
        String binaryCasHash = firstJson.get("casHash").asText();

        HttpRequest idempUploadReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/artifacts/binary/BinaryDeviceTelemetry.stvn_bd"))
            .POST(HttpRequest.BodyPublishers.ofByteArray(valid0x8Payload))
            .build();

        HttpResponse<String> idempUploadRes = httpClient.send(idempUploadReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, idempUploadRes.statusCode(), "Idempotent upload must return HTTP 200: " + idempUploadRes.body());

        JsonNode idempJson = objectMapper.readTree(idempUploadRes.body());
        assertEquals(binaryCasHash, idempJson.get("casHash").asText(), "Canonical CAS hash of idempotent upload must match");

        // 6. Verify distinct Strategy 0x8 binary schema upload returns HTTP 201 and round-trips byte-for-byte
        String distinctSchema = """
            {
              :meta {
                #name "SensorTelemetry"
                #domain "iot"
                #kind #DEFS
              }
              :defs {
                :package :com/example/iot {
                  :SensorId { #unsigned #size 64 } :Int
                }
              }
            }""";
        byte[] distinctPayload = StvnBinaryTestFixtures.encodeSelfDescribingDefs("SensorTelemetry.stvn_bd", distinctSchema);

        HttpRequest uploadDistinctReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/artifacts/binary/SensorTelemetry.stvn_bd"))
            .POST(HttpRequest.BodyPublishers.ofByteArray(distinctPayload))
            .build();

        HttpResponse<String> uploadDistinctRes = httpClient.send(uploadDistinctReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, uploadDistinctRes.statusCode(), "Distinct Strategy 0x8 upload must return HTTP 201: " + uploadDistinctRes.body());

        JsonNode distinctJson = objectMapper.readTree(uploadDistinctRes.body());
        String distinctCasHash = distinctJson.get("casHash").asText();

        HttpRequest fetchArtifactReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + distinctCasHash))
            .header("Accept", "application/stvn-bin")
            .GET()
            .build();

        HttpResponse<byte[]> fetchArtifactRes = httpClient.send(fetchArtifactReq, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, fetchArtifactRes.statusCode());
        assertTrue(fetchArtifactRes.headers().firstValue("Content-Type").orElse("").contains("application/stvn-bin"));
        assertArrayEquals(distinctPayload, fetchArtifactRes.body(), "On-demand Strategy 0x08 binary frame must match canonical encoding byte-for-byte");
    }

    @Test
    @DisplayName("BIJECT-04: Transitive diamond include graph flattens and publishes without NamespaceCollisionException")
    void testDiamondIncludeModularSchemaFlatteningAndRegistration() throws Exception {
        String dSource = """
            {
              :meta {
                #name "D"
                #domain "diamond"
                #kind #DEFS_INCLUDE
              }
              :defs {
                :package :com/example/diamond/core {
                  :EntityId { #size 64 } :Int
                  :CreationEpoch { #ms } :TimeEpoch
                }
              }
            }
            """;

        String bSource = """
            {
              :meta {
                #name "B"
                #domain "diamond"
                #kind #DEFS_INCLUDE
              }
              :defs {
                :include [ "D.stvn_di" ]
                :package :com/example/diamond/left {
                  :LeftPayload :Tuple( :com/example/diamond/core/EntityId :String )
                }
              }
            }
            """;

        String cSource = """
            {
              :meta {
                #name "C"
                #domain "diamond"
                #kind #DEFS_INCLUDE
              }
              :defs {
                :include [ "D.stvn_di" ]
                :package :com/example/diamond/right {
                  :RightPayload :Tuple( :com/example/diamond/core/EntityId :Boolean )
                }
              }
            }
            """;

        String aSource = """
            {
              :meta {
                #name "DiamondAggregate"
                #domain "diamond"
                #kind #DEFS_INCLUDE
              }
              :defs {
                :include [ "B.stvn_di" "C.stvn_di" ]
                :package :com/example/diamond/root {
                  :DiamondAggregate :Tuple( :com/example/diamond/left/LeftPayload :com/example/diamond/right/RightPayload :com/example/diamond/core/CreationEpoch )
                }
              }
            }
            """;

        Map<String, String> workspace = Map.of(
            "D.stvn_di", dSource,
            "B.stvn_di", bSource,
            "C.stvn_di", cSource,
            "A.stvn_di", aSource
        );

        String flattened = StvnSchemaFlattener.flatten(workspace, "A.stvn_di");
        assertNotNull(flattened);
        assertTrue(flattened.contains(":com/example/diamond/core/EntityId"));
        assertTrue(flattened.contains(":com/example/diamond/core/CreationEpoch"));
        assertTrue(flattened.contains(":com/example/diamond/left/LeftPayload"));
        assertTrue(flattened.contains(":com/example/diamond/right/RightPayload"));
        assertTrue(flattened.contains(":com/example/diamond/root/DiamondAggregate"));

        String publishedName = "DiamondAggregate.stvn_d";
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + publishedName))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(flattened))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, response.statusCode(), "Diamond flattened schema publication must succeed with 201 Created: " + response.body());

        JsonNode json = objectMapper.readTree(response.body());
        String casHash = json.get("casHash").asText();
        assertNotNull(casHash);
        assertEquals(64, casHash.length());

        HttpRequest getReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
            .header("Accept", "application/stvn")
            .GET()
            .build();

        HttpResponse<String> getRes = httpClient.send(getReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, getRes.statusCode());
        assertEquals(flattened.trim(), getRes.body().trim());

        // Retrieve on-demand Strategy 0x08 .stvn_bd binary definitions frame
        HttpRequest binReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
            .header("Accept", "application/stvn-bin")
            .GET()
            .build();

        HttpResponse<byte[]> binRes = httpClient.send(binReq, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, binRes.statusCode());
        byte[] bytes = binRes.body();
        assertEquals((byte) 0x88, bytes[4]);

        StvnCompilationResult<StvnDocument> decodedDiamond = StvnCompiler.compile(
            bytes,
            "DiamondAggregate.stvn_bd",
            StvnParserConfig.DEFAULT
        );
        assertFalse(decodedDiamond.hasErrors(), "Decoded diamond .stvn_bd must compile cleanly: " + decodedDiamond.diagnostics());
        assertTrue(decodedDiamond.document().orElseThrow().defs().findType(":com/example/diamond/root/DiamondAggregate").isPresent());
    }

    @Test
    @DisplayName("BIJECT-05: Multi-tenant nominal namespace isolation guarantees distinct CAS addresses")
    void testMultiTenantNamespaceIsolation() throws Exception {
        String tenantASource = """
            {
              :meta {
                #name "tenant_alpha"
                #domain "alpha"
                #kind #DEFS
              }
              :defs {
                :package :tenant/alpha {
                  :Token :Int
                }
              }
            }
            """;

        String tenantBSource = """
            {
              :meta {
                #name "tenant_beta"
                #domain "beta"
                #kind #DEFS
              }
              :defs {
                :package :tenant/beta {
                  :Token :Int
                }
              }
            }
            """;

        HttpResponse<String> resA = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/tenant_alpha.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(tenantASource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, resA.statusCode(), "Tenant alpha publish failed: " + resA.body());
        String hashA = objectMapper.readTree(resA.body()).get("casHash").asText();

        HttpResponse<String> resB = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/tenant_beta.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(tenantBSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, resB.statusCode(), "Tenant beta publish failed: " + resB.body());
        String hashB = objectMapper.readTree(resB.body()).get("casHash").asText();

        assertNotEquals(hashA, hashB, "Distinct tenant namespaces must produce divergent CAS hashes");

        HttpResponse<String> getA = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + hashA))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, getA.statusCode());
        assertTrue(getA.body().contains(":tenant/alpha"));

        HttpResponse<String> getB = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + hashB))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, getB.statusCode());
        assertTrue(getB.body().contains(":tenant/beta"));
    }

    @Test
    @DisplayName("BIJECT-06: Proves Invariant 6 CAS hash convergence between tautological and clean schemas across dimensions")
    void testCasHashConvergenceAcrossAllSixTautologyDimensions() throws Exception {
        record TestCase(String name, String cleanDefs, String tautDefs) {}

        List<TestCase> testCases = List.of(
            new TestCase("uint_bound", ":Id { #unsigned #size 16 } :Int", ":Id { #unsigned #size 16 #minIncl 0 #maxExcl 65536 } :Int"),
            new TestCase("sint_bound", ":Offset { #size 16 } :Int", ":Offset { #size 16 #minIncl -32768 #maxExcl 32768 } :Int"),
            new TestCase("int_size32", ":Count :Int", ":Count { #size 32 } :Int"),
            new TestCase("flt_size64", ":Score :Float", ":Score { #size 64 } :Float"),
            new TestCase("str_minsize", ":Label :String", ":Label { #minSize 0 } :String"),
            new TestCase("trait_defaults", ":Active :Boolean", ":Active { #equatable #TRUE #comparable #TRUE } :Boolean")
        );

        for (var tc : testCases) {
            String schemaName = tc.name() + ".test.stvn_d";
            String cleanSource = "{\n  :meta {\n    #name \"" + tc.name() + "\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    " + tc.cleanDefs() + "\n  }\n}";
            String tautSource = "{\n  :meta {\n    #name \"" + tc.name() + "\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    " + tc.tautDefs() + "\n  }\n}";

            HttpRequest reqClean = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(cleanSource))
                .build();
            HttpResponse<String> resClean = httpClient.send(reqClean, HttpResponse.BodyHandlers.ofString());
            assertEquals(201, resClean.statusCode(), "Clean schema publication must succeed with 201: " + tc.name());
            JsonNode jsonClean = objectMapper.readTree(resClean.body());
            String hashClean = jsonClean.get("casHash").asText();

            HttpRequest reqTaut = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(tautSource))
                .build();
            HttpResponse<String> resTaut = httpClient.send(reqTaut, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, resTaut.statusCode(), "Tautological submission must yield 200 IdempotentCollision: " + tc.name());
            JsonNode jsonTaut = objectMapper.readTree(resTaut.body());
            String hashTaut = jsonTaut.get("casHash").asText();

            assertEquals(hashClean, hashTaut, "CAS addresses must be identical under Invariant 6 for " + tc.name());

            try (Connection conn = dataSource.getConnection();
                 Statement stmt = conn.createStatement()) {
                stmt.execute("DELETE FROM schema_symbol_catalog");
                stmt.execute("DELETE FROM schema_source_audit");
                stmt.execute("DELETE FROM version_catalog");
            }
            if (Files.exists(tempCasRoot)) {
                try (Stream<Path> stream = Files.walk(tempCasRoot)) {
                    stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                    });
                }
            }
        }
    }
}
