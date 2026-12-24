package org.stvnadore.repository.integration;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.printer.StvnSourceFormatter;
import org.stvnadore.core.validation.DiagnosticBag;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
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
import org.stvnadore.repository.protocol.SchemaDetail;
import org.stvnadore.repository.support.StvnBinaryTestFixtures;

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
import java.sql.Statement;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end integration test suite verifying Pure-STVN Core &amp; Repository alignment,
 * canonical {@code <name>.<domain>.stvn_d} catalog normalization across 1-stem, 2-stem, and binary
 * {@code .stvn_bd} uploads, 1:1 Nominal Bijectivity conflicts, and 2/64 CAS envelope persistence.
 */
class StvnCoreV200AlignmentIntegrationTest {

    private static Path tempCasRoot = Paths.get("target/temp_cas_v200");
    private static Javalin app = Javalin.create();
    private static int port;
    private static HikariDataSource dataSource = new HikariDataSource();
    private static CasStoragePort casStorage = new FileSystemCasStorage(tempCasRoot);
    private static JdbcIndexRepository indexRepo = new JdbcIndexRepository(dataSource);
    private static HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeAll
    static void initAll() throws IOException {
        tempCasRoot = Files.createTempDirectory("stvn_v200_cas_");
        casStorage = new FileSystemCasStorage(tempCasRoot);

        String dbName = "stvn_v200_" + UUID.randomUUID().toString().replace("-", "");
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
    void resetDatabaseAndCasRoot() throws Exception {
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
    @DisplayName("V200-ALIGN-01: Pristine schema publication returns HTTP 201 :SchemaCatalogEntry, indexes symbols in :SchemaDetail, and persists 2/64 CAS shard")
    void testPristineSchemaPublication201Created() throws Exception {
        String submittedName = "CustomerDomain.stvn_d";
        String canonicalName = "CustomerDomain.crm.stvn_d";
        String schemaSource = """
            {
              :meta {
                #name "CustomerDomain"
                #domain "crm"
                #kind #DEFS
              }
              :defs {
                :package :com/example/crm {
                  :CustomerId { #unsigned #size 64 } :Int
                  :CustomerName { #minSize 1 } :String
                }
              }
            }
            """;

        HttpResponse<String> response = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + submittedName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(schemaSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, response.statusCode());

        String expectedShape = StvnSchemaFlattener.flatten(Map.of(submittedName, schemaSource), submittedName);
        String expectedCasHash = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(expectedShape.getBytes(StandardCharsets.UTF_8))
        );

        SchemaCatalogEntry entry = RepoApiWireCodec.decodeSchemaCatalogEntryText(response.body());
        assertEquals(canonicalName, entry.schemaName());
        assertEquals("crm", entry.domain());
        assertEquals(expectedCasHash, entry.casHash());

        HttpResponse<String> detailRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + canonicalName))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, detailRes.statusCode());
        SchemaDetail detail = RepoApiWireCodec.decodeSchemaDetailText(detailRes.body());
        assertTrue(detail.symbols().stream().anyMatch(s -> s.symbolFqni().equals(":com/example/crm/CustomerId")));

        Path shardedFile = tempCasRoot.resolve(expectedCasHash.substring(0, 2))
            .resolve(expectedCasHash + ".stvn_cas.stvn");
        assertTrue(Files.exists(shardedFile));
    }

    @Test
    @DisplayName("V200-ALIGN-02: Idempotent replay across 1-stem, 2-stem, and binary .stvn_bd (.stvn_bd or .stvn_d target) returns HTTP 200 OK")
    void testIdempotentCollision200OkOnReplayAndFilenameNormalization() throws Exception {
        String singleStemName = "IdempotentTest.stvn_d";
        String twoStemName = "IdempotentTest.test.stvn_d";
        String binaryName = "IdempotentTest.test.stvn_bd";
        String schemaSource = """
            {
              :meta {
                #name "IdempotentTest"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :OrderId { #unsigned #size 64 } :Int
              }
            }
            """;

        HttpResponse<String> res1 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + singleStemName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(schemaSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, res1.statusCode());
        SchemaCatalogEntry firstEntry = RepoApiWireCodec.decodeSchemaCatalogEntryText(res1.body());
        assertEquals(twoStemName, firstEntry.schemaName());

        // 2-stem text replay -> 200 OK
        HttpResponse<String> res2 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + twoStemName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(schemaSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, res2.statusCode());
        assertEquals(firstEntry.casHash(), RepoApiWireCodec.decodeSchemaCatalogEntryText(res2.body()).casHash());

        // Strategy 0x08 binary replay with .stvn_bd and .stvn_d targets on POST /api/v1/schemas/{name} -> 200 OK
        byte[] binaryFrame = StvnBinaryTestFixtures.encodeSelfDescribingDefs(binaryName, schemaSource);
        for (String binTarget : new String[] { binaryName, twoStemName }) {
            HttpResponse<String> binRes = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + binTarget))
                    .header("Content-Type", "application/stvn-bin")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(binaryFrame))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, binRes.statusCode());
            assertEquals(twoStemName, RepoApiWireCodec.decodeSchemaCatalogEntryText(binRes.body()).schemaName());
        }
    }

    @Test
    @DisplayName("V200-ALIGN-03: Mutation under same schema name returns HTTP 409 Conflict (#2 #Right #SCHEMA_CONFLICT)")
    void testSchemaConflict409OnMutationUnderSameName() throws Exception {
        String schemaName = "MutableSchema.test.stvn_d";
        String originalSource = "{\n  :meta {\n    #name \"MutableSchema\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :RecordId { #unsigned #size 64 } :Int\n  }\n}";
        String mutatedSource = "{\n  :meta {\n    #name \"MutableSchema\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :RecordId { #unsigned #size 16 } :Int\n  }\n}";

        HttpResponse<String> res1 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(originalSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, res1.statusCode());

        HttpResponse<String> res2 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(mutatedSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(409, res2.statusCode());
        RepoErrorEnvelope.Conflict env = assertInstanceOf(
            RepoErrorEnvelope.Conflict.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(res2.body())
        );
        ConflictError.SchemaConflict sc = assertInstanceOf(ConflictError.SchemaConflict.class, env.conflict());
        assertEquals(ConflictKind.SCHEMA_CONFLICT, sc.detail().conflictKind());
        assertEquals(schemaName, sc.detail().existingSchemaName());
    }

    @Test
    @DisplayName("V200-ALIGN-04: Nominal alias conflict returns HTTP 409 Conflict (#2 #Left :AliasConflictDetail) and prevents CAS write")
    void testAliasConflict409OnExistingCasHashUnderDistinctCatalogName() throws Exception {
        String existingAliasRowName = "LegacyCanonicalService.stvn_d";
        String submittedName = "CanonicalService.test.stvn_d";
        String sharedSource = "{\n  :meta {\n    #name \"CanonicalService\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :ServiceToken :String\n  }\n}";

        String flat = StvnSchemaFlattener.flatten(Map.of(submittedName, sharedSource), submittedName);
        String casHash = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(flat.getBytes(StandardCharsets.UTF_8))
        );
        indexRepo.save(new SchemaMetadata(existingAliasRowName, flat, casHash, "test"), sharedSource);

        HttpResponse<String> res = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + submittedName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(sharedSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(409, res.statusCode());
        RepoErrorEnvelope.Conflict env = assertInstanceOf(
            RepoErrorEnvelope.Conflict.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(res.body())
        );
        ConflictError.AliasConflict ac = assertInstanceOf(ConflictError.AliasConflict.class, env.conflict());
        assertEquals(submittedName, ac.detail().submittedSchemaName());
        assertEquals(existingAliasRowName, ac.detail().existingSchemaName());
        assertEquals(casHash, ac.detail().casHash());

        long casFilesAfter;
        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            casFilesAfter = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
        }
        assertEquals(0L, casFilesAfter);
    }

    @Test
    @DisplayName("V200-ALIGN-05..08: Ingress rejects tabs (E001), undefined types, #size on :String, and DEFAULT_MAX_SIZE overflow (E012) with HTTP 422")
    void testGate1AndGate2ValidationRejections422() throws Exception {
        String tabbedSchema = "{\n  :meta {\n    #name \"tabbed_account\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n\t:defs {\n\t\t:UserId { #unsigned #size 64 } :Int\n\t}\n}";
        HttpResponse<String> tabRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/tabbed_account.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(tabbedSchema))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, tabRes.statusCode());
        assertTrue(tabRes.body().contains("E001") && tabRes.body().contains("ERR_TAB_CHARACTER_FORBIDDEN"));

        String invalidTypeSchema = "{\n  :meta {\n    #name \"unknown_token\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :BadId :NonExistentType\n  }\n}";
        HttpResponse<String> unknownRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/unknown_token.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(invalidTypeSchema))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, unknownRes.statusCode());

        String invalidMetaSchema = "{\n  :meta {\n    #name \"invalid_meta\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :BadString { #size 255 } :String\n  }\n}";
        HttpResponse<String> metaRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/invalid_meta.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(invalidMetaSchema))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, metaRes.statusCode());
        assertTrue(metaRes.body().contains("ERR_STRING_CARDINALITY_PROHIBITED"));

        String oversized = "a".repeat(StvnVocabulary.DEFAULT_MAX_SIZE.intValueExact() + 10);
        HttpResponse<String> overflowRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/oversized.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(oversized))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, overflowRes.statusCode());
        assertTrue(overflowRes.body().contains("E012") && overflowRes.body().contains(DiagnosticBag.ERR_CAPACITY_OVERFLOW));
    }

    @Test
    @DisplayName("V200-ALIGN-09..15: Raw CAS retrieval, 5-tier temporal order, bare temporal rejections, recursive :TreeNode, and multi-line facet convergence")
    void testCasRetrievalTemporalRecursiveAndFormatterConvergence() throws Exception {
        // V200-ALIGN-09: Raw CAS retrieval
        String retName = "RetrievalTest.test.stvn_d";
        String retSource = "{\n  :meta {\n    #name \"RetrievalTest\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :TokenId { #unsigned #size 16 } :Int\n  }\n}";
        HttpResponse<String> pubRet = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + retName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(retSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, pubRet.statusCode());
        String retHash = RepoApiWireCodec.decodeSchemaCatalogEntryText(pubRet.body()).casHash();

        HttpResponse<String> getRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + retHash))
                .header("Accept", "application/stvn")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, getRes.statusCode());
        assertEquals(retSource.trim(), getRes.body().trim());

        // V200-ALIGN-10..13: Temporal publication & rejections
        String temporalSource = """
            {
              :meta { #name "TemporalDomain" #domain "test" #kind #DEFS }
              :defs {
                :EventId :String
                :EventTime { #ms #minIncl 1000 #maxExcl 2000 } :TimeEpoch
                :AuditTime { #offset #minIncl "2026-01-01T00:00:00Z" #maxExcl "2027-01-01T00:00:00Z" } :DateTime
              }
            }
            """;
        HttpResponse<String> tempRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/TemporalDomain.test.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(temporalSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, tempRes.statusCode());

        for (String badTemporal : new String[] {
            "{ :meta { #name \"bare_epoch\" #domain \"test\" #kind #DEFS } :defs { :Ts :TimeEpoch } }",
            "{ :meta { #name \"closed_bound_epoch\" #domain \"test\" #kind #DEFS } :defs { :Ts { #ms #maxIncl 5000 } :TimeEpoch } }",
            "{ :meta { #name \"bare_datetime\" #domain \"test\" #kind #DEFS } :defs { :Dt :DateTime } }"
        }) {
            HttpResponse<String> badTempRes = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/bad_temporal.stvn_d"))
                    .header("Content-Type", "application/stvn")
                    .POST(HttpRequest.BodyPublishers.ofString(badTemporal))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(422, badTempRes.statusCode());
        }

        // V200-ALIGN-14: Guarded recursive :TreeNode
        String recursiveSchema = """
            {
              :meta { #name "tree_node" #domain "test" #kind #DEFS }
              :defs {
                :TreeLabel { #minSize 1 #maxSize 64 } :String
                :TreeNode :Tuple( :TreeLabel :Seq(:TreeNode) )
              }
            }
            """;
        HttpResponse<String> recRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/tree_node.test.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(recursiveSchema))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, recRes.statusCode());

        // V200-ALIGN-15: Multi-line formatted convergence
        String multiLineAuthored = """
            {
              :meta { #name "multiline_facet" #domain "test" #kind #DEFS }
              :defs {
                :TransferAmount {
                  #unsigned
                  #size 64
                  #minIncl 100
                  #maxExcl 1000000
                } :Int
              }
            }
            """;
        String formattedSource = StvnSourceFormatter.format(multiLineAuthored);
        HttpResponse<String> mlRes1 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/multiline_facet.test.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(formattedSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, mlRes1.statusCode());

        String singleLineEq = "{ :meta { #name \"multiline_facet\" #domain \"test\" #kind #DEFS } :defs { :TransferAmount { #unsigned #size 64 #minIncl 100 #maxExcl 1000000 } :Int } }";
        HttpResponse<String> mlRes2 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/multiline_facet.test.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(singleLineEq))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, mlRes2.statusCode());
    }
}
