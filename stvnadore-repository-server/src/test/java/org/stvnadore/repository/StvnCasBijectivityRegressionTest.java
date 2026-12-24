package org.stvnadore.repository;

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
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnDocumentKind;
import org.stvnadore.repository.codec.RepoApiWireCodec;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.edge.SchemaPublishHandler;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.protocol.ConflictError;
import org.stvnadore.repository.protocol.ConflictKind;
import org.stvnadore.repository.protocol.RepoErrorEnvelope;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;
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
 * Zero-Jackson integration regression test suite verifying the STVN Nominal Bijectivity Invariant
 * (1:1 Law), CAS preimage divergence, pre-write conflict rejection disk invariance, Strategy 0x08
 * ({@code .stvn_bd}) binary wire content negotiation, and diamond include flattening.
 */
class StvnCasBijectivityRegressionTest {

    private static Path tempCasRoot = Paths.get("target/temp_cas_bijectivity");
    private static Javalin app = Javalin.create();
    private static int port;
    private static HikariDataSource dataSource = new HikariDataSource();
    private static CasStoragePort casStorage = new FileSystemCasStorage(tempCasRoot);
    private static JdbcIndexRepository indexRepo = new JdbcIndexRepository(dataSource);
    private static HttpClient httpClient = HttpClient.newHttpClient();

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

        indexRepo = new JdbcIndexRepository(dataSource);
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
    @DisplayName("BIJECT-01: Bijective CAS lookups across STVN types (sized ints, temporal scales/modes, sized strings)")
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

        for (Map.Entry<String, String> item : schemas.entrySet()) {
            String name = item.getKey();
            String source = item.getValue();

            HttpResponse<String> response = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + name))
                    .header("Content-Type", "application/stvn")
                    .POST(HttpRequest.BodyPublishers.ofString(source))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(201, response.statusCode(), "Failed to publish " + name + ": " + response.body());

            SchemaCatalogEntry catalogEntry = RepoApiWireCodec.decodeSchemaCatalogEntryText(response.body());
            String casHash = catalogEntry.casHash();
            assertEquals(64, casHash.length());

            String shape = StvnSchemaFlattener.flatten(Map.of(name, source), name);
            String expectedHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(shape.getBytes(StandardCharsets.UTF_8))
            );
            assertEquals(expectedHash, casHash);

            publishedHashes.put(name, casHash);
        }

        Set<String> distinctHashes = new HashSet<>(publishedHashes.values());
        assertEquals(schemas.size(), distinctHashes.size());

        for (Map.Entry<String, String> item : schemas.entrySet()) {
            String name = item.getKey();
            String source = item.getValue();
            String casHash = publishedHashes.get(name);

            HttpResponse<String> getResponse = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
                    .header("Accept", "application/stvn")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, getResponse.statusCode());
            assertEquals(source.trim(), getResponse.body().trim());

            Path shardedFile = tempCasRoot.resolve(casHash.substring(0, 2)).resolve(casHash + ".stvn_cas.stvn");
            assertTrue(Files.exists(shardedFile));
        }
    }

    @Test
    @DisplayName("BIJECT-02: Pre-write conflict rejection (SchemaConflict & AliasConflict) and strict physical CAS disk invariance")
    void testPreWriteConflictRejectionAndDiskInvariance() throws Exception {
        String singleStemName = "CanonicalOrder.stvn_d";
        String canonicalName = "CanonicalOrder.orders.stvn_d";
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

        // 1. Publish 1-stem -> normalizes to CanonicalOrder.orders.stvn_d (201 Created)
        HttpResponse<String> res1 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + singleStemName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(sharedSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, res1.statusCode());
        SchemaCatalogEntry entry1 = RepoApiWireCodec.decodeSchemaCatalogEntryText(res1.body());
        assertEquals(canonicalName, entry1.schemaName());

        // Re-publishing under 2-stem converges idempotently (200 OK) with 0 extra CAS shards
        HttpResponse<String> resIdemp = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + canonicalName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(sharedSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, resIdemp.statusCode());

        long baselineCount;
        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            baselineCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
        }
        assertEquals(1L, baselineCount);

        // 2. Mutation under same schema name -> 409 #2 #Right #SCHEMA_CONFLICT, 0 disk writes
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

        HttpResponse<String> resMutation = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + canonicalName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(mutatedSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(409, resMutation.statusCode());
        RepoErrorEnvelope.Conflict mutConflict = assertInstanceOf(
            RepoErrorEnvelope.Conflict.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(resMutation.body())
        );
        ConflictError.SchemaConflict schemaConflict = assertInstanceOf(
            ConflictError.SchemaConflict.class,
            mutConflict.conflict()
        );
        assertEquals(ConflictKind.SCHEMA_CONFLICT, schemaConflict.detail().conflictKind());

        // 3. Seed legacy un-normalized alias row claiming mutated hash -> 409 #2 #Left :AliasConflictDetail, 0 disk writes
        String mutatedFlat = StvnSchemaFlattener.flatten(Map.of("LegacyOrder.orders.stvn_d", mutatedSource), "LegacyOrder.orders.stvn_d");
        String mutatedHash = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(mutatedFlat.getBytes(StandardCharsets.UTF_8))
        );
        resetState();
        indexRepo.save(new SchemaMetadata("legacy_alias.orders.stvn_d", mutatedFlat, mutatedHash, "orders"), mutatedSource);

        HttpResponse<String> resAlias = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + canonicalName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(mutatedSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(409, resAlias.statusCode());
        RepoErrorEnvelope.Conflict aliasEnv = assertInstanceOf(
            RepoErrorEnvelope.Conflict.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(resAlias.body())
        );
        ConflictError.AliasConflict aliasDetail = assertInstanceOf(ConflictError.AliasConflict.class, aliasEnv.conflict());
        assertEquals(canonicalName, aliasDetail.detail().submittedSchemaName());
        assertEquals("legacy_alias.orders.stvn_d", aliasDetail.detail().existingSchemaName());

        long casCountAfterAlias;
        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            casCountAfterAlias = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
        }
        assertEquals(0L, casCountAfterAlias, "Alias conflict must NEVER persist a physical CAS shard");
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

        HttpResponse<String> pubRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(schemaSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, pubRes.statusCode());
        String casHash = RepoApiWireCodec.decodeSchemaCatalogEntryText(pubRes.body()).casHash();

        HttpResponse<byte[]> binRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
                .header("Accept", "application/stvn-bin")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(200, binRes.statusCode());
        assertTrue(binRes.headers().firstValue("Content-Type").orElse("").contains("application/stvn-bin"));

        byte[] wireBytes = binRes.body();
        assertEquals((byte) 'S', wireBytes[0]);
        assertEquals((byte) 'T', wireBytes[1]);
        assertEquals((byte) 'V', wireBytes[2]);
        assertEquals((byte) 'N', wireBytes[3]);
        assertEquals((byte) 0x88, wireBytes[4]);

        StvnBinaryDecoder.RootPointer root = StvnBinaryDecoder.open(ByteBuffer.wrap(wireBytes));
        SchemaIdentityStrategy.SelfDescribingSchema selfStrategy =
            assertInstanceOf(SchemaIdentityStrategy.SelfDescribingSchema.class, root.context().identityStrategy().orElseThrow());
        assertEquals(schemaSource, selfStrategy.schemaSourceText());

        StvnCompilationResult<StvnDocument> compiledWire = StvnCompiler.compile(
            wireBytes,
            "DeviceTelemetry.stvn_bd",
            StvnParserConfig.DEFAULT
        );
        assertFalse(compiledWire.hasErrors());
        assertEquals(StvnDocumentKind.DEFS, compiledWire.document().orElseThrow().requireMeta().kind().orElseThrow());

        // Strategy 0x7 upload rejected with 422
        byte[] strategy0x7Bytes = new byte[41];
        strategy0x7Bytes[0] = 'S';
        strategy0x7Bytes[1] = 'T';
        strategy0x7Bytes[2] = 'V';
        strategy0x7Bytes[3] = 'N';
        strategy0x7Bytes[4] = (byte) 0x87;
        CRC32C crc = new CRC32C();
        crc.update(strategy0x7Bytes, 0, strategy0x7Bytes.length - 4);
        int crcVal = (int) crc.getValue();
        strategy0x7Bytes[strategy0x7Bytes.length - 4] = (byte) (crcVal & 0xFF);
        strategy0x7Bytes[strategy0x7Bytes.length - 3] = (byte) ((crcVal >>> 8) & 0xFF);
        strategy0x7Bytes[strategy0x7Bytes.length - 2] = (byte) ((crcVal >>> 16) & 0xFF);
        strategy0x7Bytes[strategy0x7Bytes.length - 1] = (byte) ((crcVal >>> 24) & 0xFF);

        HttpResponse<String> uploadRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/artifacts/binary/telemetry_artifact.stvn_bd"))
                .POST(HttpRequest.BodyPublishers.ofByteArray(strategy0x7Bytes))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, uploadRes.statusCode());
        assertTrue(uploadRes.body().contains("ERR_UNSUPPORTED_STRATEGY"));

        // Strategy 0x8 upload -> 201 and idempotent replay -> 200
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

        HttpResponse<String> firstUploadRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/artifacts/binary/BinaryDeviceTelemetry.stvn_bd"))
                .POST(HttpRequest.BodyPublishers.ofByteArray(valid0x8Payload))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, firstUploadRes.statusCode());
        String binaryCasHash = RepoApiWireCodec.decodeSchemaCatalogEntryText(firstUploadRes.body()).casHash();

        HttpResponse<String> idempUploadRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/artifacts/binary/BinaryDeviceTelemetry.stvn_bd"))
                .POST(HttpRequest.BodyPublishers.ofByteArray(valid0x8Payload))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, idempUploadRes.statusCode());
        assertEquals(binaryCasHash, RepoApiWireCodec.decodeSchemaCatalogEntryText(idempUploadRes.body()).casHash());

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
        HttpResponse<String> uploadDistinctRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/artifacts/binary/SensorTelemetry.stvn_bd"))
                .POST(HttpRequest.BodyPublishers.ofByteArray(distinctPayload))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, uploadDistinctRes.statusCode());
        String distinctCasHash = RepoApiWireCodec.decodeSchemaCatalogEntryText(uploadDistinctRes.body()).casHash();

        HttpResponse<byte[]> fetchArtifactRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + distinctCasHash))
                .header("Accept", "application/stvn-bin")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(200, fetchArtifactRes.statusCode());
        assertArrayEquals(distinctPayload, fetchArtifactRes.body());
    }

    @Test
    @DisplayName("BIJECT-04: Transitive diamond include graph flattens and publishes without NamespaceCollisionException")
    void testDiamondIncludeModularSchemaFlatteningAndRegistration() throws Exception {
        String dSource = """
            {
              :meta { #name "D" #domain "diamond" #kind #DEFS_INCLUDE }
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
              :meta { #name "B" #domain "diamond" #kind #DEFS_INCLUDE }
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
              :meta { #name "C" #domain "diamond" #kind #DEFS_INCLUDE }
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
              :meta { #name "DiamondAggregate" #domain "diamond" #kind #DEFS_INCLUDE }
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

        HttpResponse<String> response = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/DiamondAggregate.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(flattened))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, response.statusCode());
        String casHash = RepoApiWireCodec.decodeSchemaCatalogEntryText(response.body()).casHash();

        HttpResponse<String> getRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
                .header("Accept", "application/stvn")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, getRes.statusCode());
        assertEquals(flattened.trim(), getRes.body().trim());

        HttpResponse<byte[]> binRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
                .header("Accept", "application/stvn-bin")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(200, binRes.statusCode());
        assertEquals((byte) 0x88, binRes.body()[4]);

        StvnCompilationResult<StvnDocument> decodedDiamond = StvnCompiler.compile(
            binRes.body(),
            "DiamondAggregate.stvn_bd",
            StvnParserConfig.DEFAULT
        );
        assertFalse(decodedDiamond.hasErrors());
        assertTrue(decodedDiamond.document().orElseThrow().defs().findType(":com/example/diamond/root/DiamondAggregate").isPresent());
    }

    @Test
    @DisplayName("BIJECT-05: Multi-tenant nominal namespace isolation guarantees distinct CAS addresses")
    void testMultiTenantNamespaceIsolation() throws Exception {
        String tenantASource = "{\n  :meta {\n    #name \"tenant_alpha\"\n    #domain \"alpha\"\n    #kind #DEFS\n  }\n  :defs {\n    :package :tenant/alpha {\n      :Token :Int\n    }\n  }\n}";
        String tenantBSource = "{\n  :meta {\n    #name \"tenant_beta\"\n    #domain \"beta\"\n    #kind #DEFS\n  }\n  :defs {\n    :package :tenant/beta {\n      :Token :Int\n    }\n  }\n}";

        HttpResponse<String> resA = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/tenant_alpha.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(tenantASource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, resA.statusCode());
        String hashA = RepoApiWireCodec.decodeSchemaCatalogEntryText(resA.body()).casHash();

        HttpResponse<String> resB = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/tenant_beta.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(tenantBSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, resB.statusCode());
        String hashB = RepoApiWireCodec.decodeSchemaCatalogEntryText(resB.body()).casHash();

        assertNotEquals(hashA, hashB);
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
            resetState();
            String schemaName = tc.name() + ".test.stvn_d";
            String cleanSource = "{\n  :meta {\n    #name \"" + tc.name() + "\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    " + tc.cleanDefs() + "\n  }\n}";
            String tautSource = "{\n  :meta {\n    #name \"" + tc.name() + "\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    " + tc.tautDefs() + "\n  }\n}";

            HttpResponse<String> resClean = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
                    .header("Content-Type", "application/stvn")
                    .POST(HttpRequest.BodyPublishers.ofString(cleanSource))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(201, resClean.statusCode());
            String hashClean = RepoApiWireCodec.decodeSchemaCatalogEntryText(resClean.body()).casHash();

            HttpResponse<String> resTaut = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
                    .header("Content-Type", "application/stvn")
                    .POST(HttpRequest.BodyPublishers.ofString(tautSource))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, resTaut.statusCode());
            String hashTaut = RepoApiWireCodec.decodeSchemaCatalogEntryText(resTaut.body()).casHash();

            assertEquals(hashClean, hashTaut);
        }
    }
}
