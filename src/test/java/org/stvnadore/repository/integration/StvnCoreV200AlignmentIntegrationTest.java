package org.stvnadore.repository.integration;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.printer.StvnSourceFormatter;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.edge.SchemaPublishHandler;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.ports.CasStoragePort;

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
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end integration test suite verifying STVN Core 2.0.0 pure-IR alignment.
 * Confirms strict ingress contracts, Nominal Bijectivity Invariant ($1:1$ Law),
 * HTTP status codes (201, 200, 409, 422), tab rejection, 5-tier metadata facet validation,
 * CPU-bias-free capacity bounds, and 2/64 physical CAS envelope persistence and retrieval.
 */
@NullMarked
public class StvnCoreV200AlignmentIntegrationTest {

    private static Path tempCasRoot = Paths.get("target/temp_cas_v200");
    private static Javalin app = Javalin.create();
    private static int port;
    private static HikariDataSource dataSource = new HikariDataSource();
    private static CasStoragePort casStorage = new FileSystemCasStorage(tempCasRoot);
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
    @DisplayName("V200-ALIGN-01: Pristine schema publication returns HTTP 201 Created and persists sharded CAS envelope")
    void testPristineSchemaPublication201Created() throws Exception {
        String schemaName = "CustomerDomain.stvn_d";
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

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(schemaSource))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, response.statusCode());

        String expectedShape = StvnSchemaFlattener.flatten(Map.of(schemaName, schemaSource), schemaName);
        byte[] expectedHashBytes = MessageDigest.getInstance("SHA-256").digest(expectedShape.getBytes(StandardCharsets.UTF_8));
        String expectedCasHash = HexFormat.of().formatHex(expectedHashBytes);

        assertTrue(response.body().contains(expectedCasHash));
        assertTrue(response.body().contains(":com/example/crm/CustomerId"));

        Path shardedFile = tempCasRoot.resolve(expectedCasHash.substring(0, 2))
                                     .resolve(expectedCasHash + ".stvn_cas.stvn");
        assertTrue(Files.exists(shardedFile), "Physical CAS envelope must exist at 2/64 sharded path");
    }

    @Test
    @DisplayName("V200-ALIGN-02: Idempotent replay with identical schema name and content returns HTTP 200 OK")
    void testIdempotentCollision200OkOnReplay() throws Exception {
        String schemaName = "IdempotentTest.stvn_d";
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

        HttpRequest req1 = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(schemaSource))
            .build();

        HttpResponse<String> res1 = httpClient.send(req1, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, res1.statusCode(), "Initial publication must return 201 Created");

        HttpResponse<String> res2 = httpClient.send(req1, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, res2.statusCode(), "Identical replay must return 200 OK");
        assertEquals(res1.body(), res2.body(), "Response payload must match original metadata");
    }

    @Test
    @DisplayName("V200-ALIGN-03: Mutation under same schema name returns HTTP 409 Conflict (SchemaConflict)")
    void testSchemaConflict409OnMutationUnderSameName() throws Exception {
        String schemaName = "MutableSchema.stvn_d";
        String originalSource = """
            {
              :meta {
                #name "MutableSchema"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :RecordId { #unsigned #size 64 } :Int
              }
            }
            """;
        String mutatedSource = """
            {
              :meta {
                #name "MutableSchema"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :RecordId { #unsigned #size 16 } :Int
              }
            }
            """;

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
        assertEquals(409, res2.statusCode(), "Mutation under same name must return HTTP 409 Conflict");
        assertTrue(res2.body().contains("Conflict"));
        assertTrue(res2.body().contains("already exists with hash") || res2.body().contains("Mutations are prohibited."));
    }

    @Test
    @DisplayName("V200-ALIGN-04: Nominal alias conflict returns HTTP 409 Conflict (AliasConflict) and prevents CAS write")
    void testAliasConflict409OnNewSchemaNameWithIdenticalContent() throws Exception {
        String canonicalName = "CanonicalService.stvn_d";
        String aliasName = "CanonicalService.test.stvn_d";
        String sharedSource = """
            {
              :meta {
                #name "CanonicalService"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :ServiceToken :String
              }
            }
            """;

        HttpResponse<String> res1 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + canonicalName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(sharedSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, res1.statusCode(), "Canonical publication must succeed with 201");

        long casFilesBefore;
        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            casFilesBefore = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
        }

        HttpResponse<String> res2 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + aliasName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(sharedSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(409, res2.statusCode(), "Alias publication must return HTTP 409 Conflict");
        assertTrue(res2.body().contains("Conflict"));
        assertTrue(res2.body().contains(aliasName));
        assertTrue(res2.body().contains(canonicalName));

        long casFilesAfter;
        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            casFilesAfter = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
        }
        assertEquals(casFilesBefore, casFilesAfter, "Alias conflict must NOT write duplicate or orphaned CAS envelope");
    }

    @Test
    @DisplayName("V200-ALIGN-05: Ingress strictly rejects raw horizontal tab characters with HTTP 422 ERR_TAB_CHARACTER_FORBIDDEN")
    void testZeroTabRejectionAtHttpBoundary() throws Exception {
        String tabbedSchema = "{\n  :meta {\n    #name \"tabbed_account\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n\t:defs {\n\t\t:UserId { #unsigned #size 64 } :Int\n\t}\n}";
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/tabbed_account.stvn_d"))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(tabbedSchema))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("E001") && response.body().contains("ERR_TAB_CHARACTER_FORBIDDEN"),
            "Response body must report E001 / ERR_TAB_CHARACTER_FORBIDDEN diagnostic: " + response.body());
    }

    @Test
    @DisplayName("V200-ALIGN-06: Ingress strictly rejects non-2.0.0 type tokens with HTTP 422")
    void testUnknownTypeTokenRejection422() throws Exception {
        String invalidTypeSchema = "{\n  :meta {\n    #name \"unknown_token\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :BadId :NonExistentType\n  }\n}";
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/unknown_token.stvn_d"))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(invalidTypeSchema))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode(), "Undefined type token must be rejected with HTTP 422: " + response.body());
    }

    @Test
    @DisplayName("V200-ALIGN-07: Ingress strictly rejects invalid metadata combinations with HTTP 422")
    void testInvalidMetadataCombinationsRejection422() throws Exception {
        // #size is prohibited on :String (use #minSize and #maxSize)
        String invalidMetaSchema = "{\n  :meta {\n    #name \"invalid_meta\"\n    #domain \"test\"\n    #kind #DEFS\n  }\n  :defs {\n    :BadString { #size 255 } :String\n  }\n}";
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/invalid_meta.stvn_d"))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(invalidMetaSchema))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode(), "Invalid metadata combinations must return HTTP 422: " + response.body());
        assertTrue(response.body().contains("ERR_STRING_CARDINALITY_PROHIBITED"));
    }

    @Test
    @DisplayName("V200-ALIGN-08: Ingress rejects payloads exceeding DEFAULT_MAX_SIZE code-point bound with HTTP 422 ERR_CAPACITY_OVERFLOW")
    void testCapacityOverflowRejection() throws Exception {
        String oversized = "a".repeat(StvnVocabulary.DEFAULT_MAX_SIZE.intValueExact() + 10);
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/oversized.stvn_d"))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(oversized))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("E012") && response.body().contains("ERR_CAPACITY_OVERFLOW"),
            "Expected structured E012 / ERR_CAPACITY_OVERFLOW diagnostic: " + response.body());
    }

    @Test
    @DisplayName("V200-ALIGN-09: Raw schema retrieval via GET /api/v1/schemas/cas/{hash} returns unwrapped application/stvn")
    void testRawCasPayloadRetrieval() throws Exception {
        String schemaName = "RetrievalTest.stvn_d";
        String schemaSource = """
            {
              :meta {
                #name "RetrievalTest"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :TokenId { #unsigned #size 16 } :Int
              }
            }
            """;

        HttpRequest publishReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(schemaSource))
            .build();

        HttpResponse<String> publishRes = httpClient.send(publishReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, publishRes.statusCode());

        String shape = StvnSchemaFlattener.flatten(Map.of(schemaName, schemaSource), schemaName);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(shape.getBytes(StandardCharsets.UTF_8)));

        HttpRequest getReq = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + hash))
            .header("Accept", "application/stvn")
            .GET()
            .build();

        HttpResponse<String> getRes = httpClient.send(getReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, getRes.statusCode());
        assertTrue(getRes.headers().firstValue("Content-Type").orElse("").contains("application/stvn"));
        assertEquals(schemaSource.trim(), getRes.body().trim());
    }

    @Test
    @DisplayName("V200-ALIGN-10: Pristine publication of temporal schema returns HTTP 201 Created and reflects 5-tier facet order")
    void testTemporalSchemaPublication201CreatedAnd5TierOrder() throws Exception {
        String schemaName = "TemporalDomain.stvn_d";
        String schemaSource = """
            {
              :meta {
                #name "TemporalDomain"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :EventId :String
                :EventTime { #ms #minIncl 1000 #maxExcl 2000 } :TimeEpoch
                :AuditTime { #offset #minIncl "2026-01-01T00:00:00Z" #maxExcl "2027-01-01T00:00:00Z" } :DateTime
              }
            }
            """;

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(schemaSource))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, response.statusCode(), "Expected 201 Created but got " + response.statusCode() + ": " + response.body());

        // Derive expected shape signature via StvnSchemaFlattener (enforces 5-tier facet order)
        String expectedShape = StvnSchemaFlattener.flatten(Map.of(schemaName, schemaSource), schemaName);
        byte[] expectedHashBytes = MessageDigest.getInstance("SHA-256").digest(expectedShape.getBytes(StandardCharsets.UTF_8));
        String expectedCasHash = HexFormat.of().formatHex(expectedHashBytes);

        assertTrue(response.body().contains(expectedCasHash), "Response body must contain canonical CAS hash");

        assertTrue(expectedShape.contains("{#ms #minIncl 1000 #maxExcl 2000}:TimeEpoch"),
            "Shape signature must order Tier 1 (#ms) before Tier 3 (intervals): " + expectedShape);
        assertTrue(expectedShape.contains("{#offset #minIncl \"2026-01-01T00:00:00Z\" #maxExcl \"2027-01-01T00:00:00Z\"}:DateTime"),
            "Shape signature must order Tier 1 (#offset) before Tier 3 (intervals): " + expectedShape);

        Path shardedFile = tempCasRoot.resolve(expectedCasHash.substring(0, 2))
                                     .resolve(expectedCasHash + ".stvn_cas.stvn");
        assertTrue(Files.exists(shardedFile), "Physical CAS envelope must exist at 2/64 sharded path");
    }

    @Test
    @DisplayName("V200-ALIGN-11: Ingress strictly rejects bare :TimeEpoch lacking scale flags with HTTP 422")
    void testBareTimeEpochRejection422() throws Exception {
        String bareEpochSchema = """
            {
              :meta {
                #name "bare_epoch"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :CreatedTimestamp :TimeEpoch
              }
            }
            """;
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/bare_epoch.stvn_d"))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(bareEpochSchema))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("E008") && response.body().contains("ERR_MISSING_TEMPORAL_FACET"),
            "Response body must report E008 / ERR_MISSING_TEMPORAL_FACET diagnostic: " + response.body());
    }

    @Test
    @DisplayName("V200-ALIGN-12: Ingress strictly rejects closed bounds on :TimeEpoch with HTTP 422")
    void testClosedBoundsOnTemporalRejection422() throws Exception {
        String closedBoundSchema = """
            {
              :meta {
                #name "closed_bound_epoch"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :BoundedEpoch { #ms #maxIncl 5000 } :TimeEpoch
              }
            }
            """;
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/closed_bound_epoch.stvn_d"))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(closedBoundSchema))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("ERR_DISCRETE_BOUND_KIND_PROHIBITED"),
            "Response body must report ERR_DISCRETE_BOUND_KIND_PROHIBITED diagnostic: " + response.body());
    }

    @Test
    @DisplayName("V200-ALIGN-13: Ingress strictly rejects bare :DateTime lacking mode flag with HTTP 422")
    void testBareDateTimeRejection422() throws Exception {
        String bareDateTimeSchema = """
            {
              :meta {
                #name "bare_datetime"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :MeetingTime :DateTime
              }
            }
            """;
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/bare_datetime.stvn_d"))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(bareDateTimeSchema))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(422, response.statusCode());
        assertTrue(response.body().contains("E008") && response.body().contains("ERR_MISSING_TEMPORAL_FACET"),
            "Response body must report E008 / ERR_MISSING_TEMPORAL_FACET diagnostic: " + response.body());
    }

    @Test
    @DisplayName("V200-ALIGN-14: Guarded recursive schema (:TreeNode) publishes with HTTP 201 and persists 2/64 sharded CAS envelope")
    void testGuardedRecursiveSchemaPublishAndCasPersistence() throws Exception {
        String schemaName = "tree_node.test.stvn_d";
        String recursiveSchema = """
            {
              :meta {
                #name "tree_node"
                #domain "test"
                #kind #DEFS
              }
              :defs {
                :TreeLabel { #minSize 1 #maxSize 64 } :String
                :TreeNode :Tuple( :TreeLabel :Seq(:TreeNode) )
              }
            }
            """;

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
            .header("Content-Type", "application/stvn")
            .POST(HttpRequest.BodyPublishers.ofString(recursiveSchema))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, response.statusCode(),
            "Guarded recursive schema must return 201 Created: " + response.body());

        String expectedShape = StvnSchemaFlattener.flatten(Map.of(schemaName, recursiveSchema), schemaName);
        byte[] expectedHashBytes = MessageDigest.getInstance("SHA-256").digest(expectedShape.getBytes(StandardCharsets.UTF_8));
        String expectedCasHash = HexFormat.of().formatHex(expectedHashBytes);

        assertTrue(response.body().contains(expectedCasHash));
        Path shardedFile = tempCasRoot.resolve(expectedCasHash.substring(0, 2))
                                      .resolve(expectedCasHash + ".stvn_cas.stvn");
        assertTrue(Files.exists(shardedFile), "Physical CAS envelope must exist for recursive schema");
    }

    @Test
    @DisplayName("V200-ALIGN-15: Multi-line metadataMap formatted by StvnSourceFormatter preserves multi-line audit text and converges on CAS hash")
    void testMultiLineMetadataFormatterConvergence() throws Exception {
        String schemaName = "multiline_facet.test.stvn_d";
        String multiLineAuthored = """
            {
              :meta {
                #name "multiline_facet"
                #domain "test"
                #kind #DEFS
              }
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

        HttpResponse<String> res1 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(formattedSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, res1.statusCode());

        String singleLineEquivalent = """
            {
              :meta { #name "multiline_facet" #domain "test" #kind #DEFS }
              :defs { :TransferAmount { #unsigned #size 64 #minIncl 100 #maxExcl 1000000 } :Int }
            }
            """;
        HttpResponse<String> res2 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(singleLineEquivalent))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, res2.statusCode(),
            "Single-line equivalent must collide idempotently (HTTP 200 OK) with multi-line formatted schema");
    }
}
