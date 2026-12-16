package org.stvnadore.repository.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnDiagnostic;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.StvnSourceOffsets;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.binary.StvnBinaryEncoder;
import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnDocumentKind;
import org.stvnadore.core.ir.StvnDocumentMeta;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.core.stdlib.StvnPrelude;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.edge.SchemaPublishHandler;
import org.stvnadore.repository.engine.RelationalProjectionSweeper;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasScanner;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.infrastructure.StvnCasPackager;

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
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end integration verification suite certifying Zero-Trust {@code .stvn_d} and Strategy
 * {@code 0x08} {@code .stvn_bd} schema ingress, non-Prelude {@code schema_symbol_catalog}
 * projection, on-demand {@code Accept: application/stvn-bin} multi-tuple union content negotiation,
 * {@link RelationalProjectionSweeper} restoration and forensic quarantine, and upstream
 * {@code stvnadore-core:2.0.1-SNAPSHOT} shared-fixture parity across the four-package ({@code 55}-symbol)
 * Two-Tier IEEE-754 &amp; RFC 8259 JSON Standard Library Prelude Bridge.
 *
 * @since 2.0.1
 */
@NullMarked
class StvnIeee754AndJsonPreludeRepositoryIntegrationTest {

    private static final String TELEMETRY_TEXT_SCHEMA_NAME = "ieee754_json_telemetry.observability.stvn_d";
    private static final String TELEMETRY_BIN_SCHEMA_NAME = "ieee754_json_telemetry.observability.stvn_bd";

    private static final String TELEMETRY_SCHEMA_STRIP_SOURCE = String.join("\n",
        "{",
        "  :meta {",
        "    #name \"ieee754_json_telemetry\"",
        "    #domain \"observability\"",
        "    #kind #DEFS",
        "  }",
        "  :defs {",
        "    :use [",
        "      :org/stvnadore/prelude/ieee754 { #strip }",
        "      :org/stvnadore/prelude/ieee754/bits { #strip }",
        "    ]",
        "",
        "    #STD_F32      :FiniteFloat32 1.5",
        "    #STD_F64      :FiniteFloat64 20.0",
        "    #JSON_NEG_0   :JsonRfc8259Float64 #NEGATIVE_ZERO",
        "    #YAML_NAN     :Ieee754Float64 #NAN",
        "    #CANON_QNAN32 :QuietNan32 (#QUIET_NAN #POSITIVE 0)",
        "    #CANON_QNAN64 :QuietNan64 (#QUIET_NAN #POSITIVE 0)",
        "    #MAX_SNAN64   :Ieee754BitExact64 (#SIGNALING_NAN #NEGATIVE 2251799813685247)",
        "",
        "    :QuietNanCatalog64 :Set(:QuietNan64)",
        "    :JsonNull          :Enum[#NULL]",
        "    :JsonValue         :Union(",
        "      :JsonNull",
        "      :Boolean",
        "      :JsonRfc8259Float64",
        "      :String",
        "      :Seq(:JsonValue)",
        "      :Map(:String :JsonValue)",
        "    )",
        "    :TelemetryFrame    :Tuple(",
        "      :FiniteFloat32",
        "      :FiniteFloat64",
        "      :JsonRfc8259Float64",
        "      :Ieee754NonFiniteFloat64",
        "      :Ieee754Float64",
        "      :Ieee754BitExact32",
        "      :Ieee754BitExact64",
        "      :QuietNanCatalog64",
        "      :JsonValue",
        "    )",
        "  }",
        "}"
    );

    private static final String TELEMETRY_SCHEMA_EXPLICIT_ALIAS_SOURCE = String.join("\n",
        "{",
        "  :meta {",
        "    #name \"ieee754_json_telemetry\"",
        "    #domain \"observability\"",
        "    #kind #DEFS",
        "  }",
        "  :defs {",
        "    :use [",
        "      :org/stvnadore/prelude/ieee754 {",
        "        :FiniteFloat32 :F32",
        "        :FiniteFloat64 :F64",
        "        :JsonRfc8259Float64 :JsonFloat64",
        "        :Ieee754NonFiniteFloat64 :NfFloat64",
        "        :Ieee754Float64 :YamlFloat64",
        "      }",
        "      :org/stvnadore/prelude/ieee754/bits {",
        "        :QuietNan32 :Q32",
        "        :QuietNan64 :Q64",
        "        :Ieee754BitExact32 :Bits32",
        "        :Ieee754BitExact64 :Bits64",
        "      }",
        "    ]",
        "",
        "    #STD_F32      :F32 1.5",
        "    #STD_F64      :F64 20.0",
        "    #JSON_NEG_0   :JsonFloat64 #NEGATIVE_ZERO",
        "    #YAML_NAN     :YamlFloat64 #NAN",
        "    #CANON_QNAN32 :Q32 (#QUIET_NAN #POSITIVE 0)",
        "    #CANON_QNAN64 :Q64 (#QUIET_NAN #POSITIVE 0)",
        "    #MAX_SNAN64   :Bits64 (#SIGNALING_NAN #NEGATIVE 2251799813685247)",
        "",
        "    :QuietNanCatalog64 :Set(:Q64)",
        "    :JsonNull          :Enum[#NULL]",
        "    :JsonValue         :Union(",
        "      :JsonNull",
        "      :Boolean",
        "      :JsonFloat64",
        "      :String",
        "      :Seq(:JsonValue)",
        "      :Map(:String :JsonValue)",
        "    )",
        "    :TelemetryFrame    :Tuple(",
        "      :F32",
        "      :F64",
        "      :JsonFloat64",
        "      :NfFloat64",
        "      :YamlFloat64",
        "      :Bits32",
        "      :Bits64",
        "      :QuietNanCatalog64",
        "      :JsonValue",
        "    )",
        "  }",
        "}"
    );

    private static Path tempCasRoot = Paths.get("target/temp_cas_ieee754_prelude_201");
    private static Javalin app = Javalin.create();
    private static int port;
    private static HikariDataSource dataSource = new HikariDataSource();
    private static FileSystemCasStorage casStorage = new FileSystemCasStorage(tempCasRoot);
    private static FileSystemCasScanner casScanner = new FileSystemCasScanner(tempCasRoot);
    private static JdbcIndexRepository indexRepository = new JdbcIndexRepository(dataSource);
    private static ConcurrentHashMapCache catalogCache = new ConcurrentHashMapCache();
    private static HttpClient httpClient = HttpClient.newHttpClient();
    private static final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeAll
    static void initAll() throws IOException {
        tempCasRoot = Files.createTempDirectory("stvn_repo_ieee754_prelude_201_");
        casStorage = new FileSystemCasStorage(tempCasRoot);
        casScanner = new FileSystemCasScanner(tempCasRoot);

        String dbName = "stvn_ieee_" + UUID.randomUUID().toString().replace("-", "");
        String jdbcUrl = "jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE";

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setMaximumPoolSize(5);
        config.setMinimumIdle(1);

        dataSource = new HikariDataSource(config);
        DatabaseInitializer.initialize(dataSource, true);

        indexRepository = new JdbcIndexRepository(dataSource);
        catalogCache = new ConcurrentHashMapCache();
        var engine = new SimpleSchemaRepositoryEngine(casStorage, indexRepository, catalogCache);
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
    @DisplayName("IEEE-REPO-01: Textual .stvn_d schema with IEEE-754 & RFC 8259 JSON Prelude imports publishes (HTTP 201), projects 0 Prelude symbols, and converges idempotently (HTTP 200) across #strip and explicit :use aliases")
    void testTextualPublicationNonPreludeProjectionAndUseAliasConvergence() throws Exception {
        HttpResponse<String> pubRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + TELEMETRY_TEXT_SCHEMA_NAME))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(TELEMETRY_SCHEMA_STRIP_SOURCE))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, pubRes.statusCode(), "IEEE-754 & JSON Prelude .stvn_d must publish with HTTP 201: " + pubRes.body());

        JsonNode metadataJson = objectMapper.readTree(pubRes.body());
        String casHash = metadataJson.get("casHash").asText();
        assertEquals(64, casHash.length());

        String expectedFlat = StvnSchemaFlattener.flatten(
            Map.of(TELEMETRY_TEXT_SCHEMA_NAME, TELEMETRY_SCHEMA_STRIP_SOURCE),
            TELEMETRY_TEXT_SCHEMA_NAME
        );
        assertEquals(sha256Hex(expectedFlat), casHash);

        Path shardedEnvelope = tempCasRoot.resolve(casHash.substring(0, 2)).resolve(casHash + ".stvn_cas.stvn");
        assertTrue(Files.isRegularFile(shardedEnvelope), "2/64 .stvn_cas.stvn shard must exist on disk");

        assertTelemetrySymbolCatalogProjection(TELEMETRY_TEXT_SCHEMA_NAME, TELEMETRY_SCHEMA_STRIP_SOURCE);

        // Re-publish semantically equivalent schema using explicit :use alias maps -> HTTP 200 IdempotentCollision
        HttpResponse<String> aliasReplayRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + TELEMETRY_TEXT_SCHEMA_NAME))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(TELEMETRY_SCHEMA_EXPLICIT_ALIAS_SOURCE))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, aliasReplayRes.statusCode(), "Explicit :use alias variant must collide idempotently (HTTP 200): " + aliasReplayRes.body());
        assertEquals(casHash, objectMapper.readTree(aliasReplayRes.body()).get("casHash").asText());
    }

    @Test
    @DisplayName("IEEE-REPO-02: Strategy 0x08 .stvn_bd content negotiation (Accept: application/stvn-bin), binary re-publish HTTP 200 IdempotentCollision, and 1:1 RelationalProjectionSweeper restoration")
    void testStrategy0x08BinaryContentNegotiationBinaryIngressIdempotencyAndSweeperRestoration() throws Exception {
        HttpResponse<String> pubRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + TELEMETRY_TEXT_SCHEMA_NAME))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(TELEMETRY_SCHEMA_STRIP_SOURCE))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, pubRes.statusCode());
        String casHash = objectMapper.readTree(pubRes.body()).get("casHash").asText();

        // 1. Export Strategy 0x08 .stvn_bd binary frame via GET /api/v1/schemas/cas/{hash} (Accept: application/stvn-bin)
        HttpResponse<byte[]> binGetRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
                .header("Accept", "application/stvn-bin")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(200, binGetRes.statusCode());
        assertTrue(binGetRes.headers().firstValue("Content-Type").orElse("").contains("application/stvn-bin"));

        byte[] negotiatedBdBytes = binGetRes.body();
        assertTrue(negotiatedBdBytes.length > 20);
        assertEquals((byte) 'S', negotiatedBdBytes[0]);
        assertEquals((byte) 'T', negotiatedBdBytes[1]);
        assertEquals((byte) 'V', negotiatedBdBytes[2]);
        assertEquals((byte) 'N', negotiatedBdBytes[3]);
        assertEquals((byte) 0x88, negotiatedBdBytes[4], "Byte 4 must encode CRC-32C trailer (0x80) | Strategy 0x08 (0x08)");

        // Verify Strategy 0x08 Guard 3 union distinctness decodes :Ieee754BitExact32|64 and recursive :JsonValue cleanly
        var rootPtr = StvnBinaryDecoder.open(ByteBuffer.wrap(negotiatedBdBytes));
        SchemaIdentityStrategy.SelfDescribingSchema selfStrategy = assertInstanceOf(
            SchemaIdentityStrategy.SelfDescribingSchema.class,
            rootPtr.context().identityStrategy().orElseThrow()
        );
        assertEquals(TELEMETRY_SCHEMA_STRIP_SOURCE, selfStrategy.schemaSourceText());

        StvnCompilationResult<StvnDocument> decodedBd = StvnCompiler.compile(
            negotiatedBdBytes,
            TELEMETRY_BIN_SCHEMA_NAME,
            StvnParserConfig.DEFAULT
        );
        assertFalse(decodedBd.hasErrors(), () -> "Decoded Strategy 0x08 .stvn_bd failed compilation: " + decodedBd.diagnostics());
        assertTrue(decodedBd.document().orElseThrow().defs().findType(":TelemetryFrame").isPresent());
        assertTrue(decodedBd.document().orElseThrow().defs().findType(":JsonValue").isPresent());

        // 2. Posting .stvn_bd while .stvn_d already claims casHash enforces 1:1 Nominal Bijectivity (HTTP 409 AliasConflict)
        HttpResponse<String> aliasConflictRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + TELEMETRY_BIN_SCHEMA_NAME))
                .header("Content-Type", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(negotiatedBdBytes))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(409, aliasConflictRes.statusCode());

        // 3. Reset catalog/CAS state, publish negotiated .stvn_bd frame (HTTP 201, identical casHash), and re-publish (HTTP 200 IdempotentCollision)
        resetState();

        HttpResponse<String> binPub1 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + TELEMETRY_BIN_SCHEMA_NAME))
                .header("Content-Type", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(negotiatedBdBytes))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, binPub1.statusCode(), "Initial Strategy 0x08 .stvn_bd publish must return HTTP 201: " + binPub1.body());
        assertEquals(casHash, objectMapper.readTree(binPub1.body()).get("casHash").asText());
        assertTelemetrySymbolCatalogProjection(TELEMETRY_BIN_SCHEMA_NAME, TELEMETRY_SCHEMA_STRIP_SOURCE);

        HttpResponse<String> binPub2 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + TELEMETRY_BIN_SCHEMA_NAME))
                .header("Content-Type", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(negotiatedBdBytes))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, binPub2.statusCode(), "Idempotent Strategy 0x08 .stvn_bd re-publish must return HTTP 200: " + binPub2.body());
        assertEquals(casHash, objectMapper.readTree(binPub2.body()).get("casHash").asText());

        // 4. Wipe relational tables and verify 1:1 restoration via RelationalProjectionSweeper
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("DELETE FROM schema_symbol_catalog");
            stmt.execute("DELETE FROM schema_source_audit");
            stmt.execute("DELETE FROM version_catalog");
        }
        assertFalse(indexRepository.existsByHash(casHash));

        var sweeper = new RelationalProjectionSweeper(casStorage, indexRepository, casScanner, tempCasRoot);
        sweeper.run();

        assertTrue(indexRepository.existsByHash(casHash), "Sweeper must restore IEEE-754 & JSON Prelude schema projection");
        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(!Files.exists(quarantineDir) || isDirectoryEmpty(quarantineDir), "Zero files may be quarantined during valid restore");
        assertTelemetrySymbolCatalogProjection(TELEMETRY_TEXT_SCHEMA_NAME, TELEMETRY_SCHEMA_STRIP_SOURCE);
    }

    @Test
    @DisplayName("IEEE-REPO-03: Zero-Trust ingress fails closed with HTTP 422 (E030, E035, E037), astral USV pinning, 0 CAS shards, and 0 DB rows on direct-package :use leaks and closed reserved namespaces")
    void testZeroTrustIngressRejectsDirectPackageUseLeaksAndClosedReservedNamespacesFailClosed() throws Exception {
        record NamespaceFaultCase(
            String stem,
            String defsBody,
            String expectedCode,
            String expectedSymbolicId,
            String expectedPinnedToken
        ) {}

        List<NamespaceFaultCase> cases = List.of(
            new NamespaceFaultCase(
                "use_alias_child_leak",
                "    :use [ :org/stvnadore/prelude/ieee754 { :QuietNan64 :Q64 } ]\n    :LeakAlias :Q64",
                "E030",
                "UNDEFINED_TYPE",
                ":Q64"
            ),
            new NamespaceFaultCase(
                "use_strip_child_leak",
                "    :use [ :org/stvnadore/prelude/ieee754 { #strip } ]\n    :LeakStrip :Ieee754BitExact64",
                "E030",
                "UNDEFINED_TYPE",
                ":Ieee754BitExact64"
            ),
            new NamespaceFaultCase(
                "spoof_ieee754_pkg",
                "    :package :org/stvnadore/prelude/ieee754 {\n      :RogueType :Int\n    }",
                "E037",
                "ERR_RESERVED_PACKAGE_PROHIBITED",
                ":org/stvnadore/prelude/ieee754"
            ),
            new NamespaceFaultCase(
                "spoof_ieee754_bits_pkg",
                "    :package :org/stvnadore/prelude/ieee754/bits {\n      :RogueBits :Int\n    }",
                "E037",
                "ERR_RESERVED_PACKAGE_PROHIBITED",
                ":org/stvnadore/prelude/ieee754/bits"
            ),
            new NamespaceFaultCase(
                "unknown_prelude_subpkg",
                "    :use [ :org/stvnadore/prelude/unknown ]\n    :OkField :Int",
                "E035",
                "ERR_UNRESOLVED_PACKAGE_IN_HERMETIC_DOCUMENT",
                ":org/stvnadore/prelude/unknown"
            )
        );

        for (NamespaceFaultCase fault : cases) {
            String sourceText = String.join("\n",
                "{",
                "  // 🔬🛰️ Astral USV coordinate-offset sentinel",
                "  :meta {",
                "    #name \"" + fault.stem() + "\"",
                "    #domain \"observability\"",
                "    #kind #DEFS",
                "  }",
                "  :defs {",
                fault.defsBody(),
                "  }",
                "}"
            );

            // 1. Textual .stvn_d HTTP 422 + exact astral USV token pinning
            HttpResponse<String> textRes = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + fault.stem() + ".observability.stvn_d"))
                    .header("Content-Type", "application/stvn")
                    .POST(HttpRequest.BodyPublishers.ofString(sourceText))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(422, textRes.statusCode(), "Expected HTTP 422 on textual " + fault.stem() + ": " + textRes.body());
            JsonNode textDiags = objectMapper.readTree(textRes.body());
            assertEquals(1, textDiags.size(), "Expected single isolated diagnostic for " + fault.stem() + ": " + textRes.body());
            JsonNode td = textDiags.get(0);
            assertEquals(fault.expectedCode(), td.get("canonicalCode").asText());
            assertEquals(fault.expectedSymbolicId(), td.get("symbolicId").asText());

            StvnSourceOffsets offsets = StvnSourceOffsets.fromSource(sourceText);
            assertEquals(
                fault.expectedPinnedToken(),
                offsets.substringByCodePoints(td.get("startOffset").asInt(), td.get("endOffset").asInt()),
                "Astral USV [startOffset, endOffset) mismatch for " + fault.stem()
            );

            // 2. Strategy 0x08 binary .stvn_bd HTTP 422 parity
            byte[] binaryPayload = encodeRawStrategy0x08Definitions(fault.stem(), "observability", sourceText);
            HttpResponse<String> binRes = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + fault.stem() + ".observability.stvn_bd"))
                    .header("Content-Type", "application/stvn-bin")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(binaryPayload))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(422, binRes.statusCode(), "Expected HTTP 422 on binary .stvn_bd " + fault.stem() + ": " + binRes.body());
            JsonNode binDiags = objectMapper.readTree(binRes.body());
            assertEquals(1, binDiags.size(), "Expected single isolated binary diagnostic for " + fault.stem() + ": " + binRes.body());
            assertEquals(fault.expectedCode(), binDiags.get(0).get("canonicalCode").asText());
            assertEquals(fault.expectedSymbolicId(), binDiags.get(0).get("symbolicId").asText());
        }

        assertZeroCasFilesAndZeroDatabaseRows();
    }

    @Test
    @DisplayName("IEEE-REPO-04: Zero-Trust ingress fails closed with HTTP 422 across all 7 Prelude trait, sentinel, sNaN zero-payload, NaN capacity, -0.0, and nominal-brand violations")
    void testZeroTrustIngressRejectsTraitAndIllegalIeee754StatesWithAstralCoordinatePinning() throws Exception {
        String multiViolationSchema = String.join("\n",
            "{",
            "  // 🔬🛰️ Astral USV coordinate-offset sentinel",
            "  :meta {",
            "    #name \"illegal_ieee_states\"",
            "    #domain \"observability\"",
            "    #kind #DEFS",
            "  }",
            "  :defs {",
            "    :use [",
            "      :org/stvnadore/prelude/ieee754 { #strip }",
            "      :org/stvnadore/prelude/ieee754/bits { #strip }",
            "    ]",
            "    #RAW_F64         :Float 1.5",
            "    :IllegalFloatSet :Set(:Ieee754Float64)",
            "    #BAD_JSON        :JsonRfc8259Float64 #NAN",
            "    #BAD_NF          :Ieee754NonFiniteFloat64 #NEGATIVE_ZERO",
            "    #BAD_SNAN        :SignalingNan64 (#SIGNALING_NAN #POSITIVE 0)",
            "    #OVER_QNAN32     :QuietNan32 (#QUIET_NAN #NEGATIVE 4194304)",
            "    #RAW_NEG_0       :JsonRfc8259Float64 -0.0",
            "    #BAD_BRAND       :Ieee754Float64 #RAW_F64",
            "  }",
            "}"
        );

        record ExpectedFault(String canonicalCode, String symbolicId, String pinnedToken) {}
        List<ExpectedFault> expectedFaults = List.of(
            new ExpectedFault("E008", "TRAIT_VIOLATION", ":Ieee754Float64"),
            new ExpectedFault("E012", "ERR_CONSTRAINT_VIOLATION", "#NAN"),
            new ExpectedFault("E012", "ERR_CONSTRAINT_VIOLATION", "#NEGATIVE_ZERO"),
            new ExpectedFault("E012", "ERR_CONSTRAINT_VIOLATION", "0"),
            new ExpectedFault("E009", "ERR_INTEGER_OVERFLOW", "4194304"),
            new ExpectedFault("E009", "ERR_INVALID_NUMERIC_LITERAL", "-0.0"),
            new ExpectedFault("E027", "ERR_INCOMPATIBLE_NOMINAL_TYPE", "#RAW_F64")
        );

        // 1. Textual .stvn_d multi-error HTTP 422 + astral USV token pinning
        HttpResponse<String> textRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/illegal_ieee_states.observability.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(multiViolationSchema))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, textRes.statusCode(), "Multi-fault IEEE-754 Prelude schema must return HTTP 422: " + textRes.body());

        JsonNode diagnostics = objectMapper.readTree(textRes.body());
        assertEquals(expectedFaults.size(), diagnostics.size(), "Expected 7 accumulated diagnostics: " + textRes.body());

        StvnSourceOffsets offsets = StvnSourceOffsets.fromSource(multiViolationSchema);
        for (int i = 0; i < expectedFaults.size(); i++) {
            ExpectedFault exp = expectedFaults.get(i);
            JsonNode actual = diagnostics.get(i);
            assertEquals(exp.canonicalCode(), actual.get("canonicalCode").asText(), "Code mismatch at index " + i);
            assertEquals(exp.symbolicId(), actual.get("symbolicId").asText(), "SymbolicId mismatch at index " + i);
            assertEquals(
                exp.pinnedToken(),
                offsets.substringByCodePoints(actual.get("startOffset").asInt(), actual.get("endOffset").asInt()),
                "USV span mismatch at index " + i
            );
        }

        // 2. Strategy 0x08 binary .stvn_bd multi-error HTTP 422 parity across both binary routes
        byte[] binaryPayload = encodeRawStrategy0x08Definitions("illegal_ieee_states", "observability", multiViolationSchema);
        for (String endpoint : List.of(
            "/api/v1/schemas/illegal_ieee_states.observability.stvn_bd",
            "/api/v1/artifacts/binary/illegal_ieee_states.observability.stvn_bd"
        )) {
            HttpResponse<String> binRes = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + endpoint))
                    .header("Content-Type", "application/stvn-bin")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(binaryPayload))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(422, binRes.statusCode(), "Expected HTTP 422 on binary endpoint " + endpoint + ": " + binRes.body());
            JsonNode binDiags = objectMapper.readTree(binRes.body());
            assertEquals(expectedFaults.size(), binDiags.size(), "Expected 7 accumulated binary diagnostics: " + binRes.body());
            for (int i = 0; i < expectedFaults.size(); i++) {
                assertEquals(expectedFaults.get(i).canonicalCode(), binDiags.get(i).get("canonicalCode").asText());
                assertEquals(expectedFaults.get(i).symbolicId(), binDiags.get(i).get("symbolicId").asText());
            }
        }

        assertZeroCasFilesAndZeroDatabaseRows();
    }

    @Test
    @DisplayName("IEEE-REPO-05: RelationalProjectionSweeper isolates tampered .stvn_cas.stvn shards with sNaN 0 payload or #NAN in :JsonRfc8259Float64 into .quarantine/*.INVALID_INNER_AST.quarantine")
    void testRelationalProjectionSweeperQuarantinesTamperedIeee754CasShards() throws Exception {
        String tamperedSnanHash = "a".repeat(64);
        String tamperedSnanInner = String.join("\n",
            "{",
            "  :meta { #name \"tampered_snan\" #domain \"observability\" #kind #DEFS }",
            "  :defs {",
            "    :use [ :org/stvnadore/prelude/ieee754/bits { #strip } ]",
            "    #BAD_SNAN :SignalingNan64 (#SIGNALING_NAN #POSITIVE 0)",
            "  }",
            "}"
        );
        casStorage.write(
            tamperedSnanHash,
            StvnCasPackager.packageEnvelope("tampered_snan.observability.stvn_d", tamperedSnanHash, tamperedSnanInner)
                .getBytes(StandardCharsets.UTF_8)
        );

        String tamperedJsonHash = "b".repeat(64);
        String tamperedJsonInner = String.join("\n",
            "{",
            "  :meta { #name \"tampered_json\" #domain \"observability\" #kind #DEFS }",
            "  :defs {",
            "    :use [ :org/stvnadore/prelude/ieee754 { #strip } ]",
            "    #BAD_JSON :JsonRfc8259Float64 #NAN",
            "  }",
            "}"
        );
        casStorage.write(
            tamperedJsonHash,
            StvnCasPackager.packageEnvelope("tampered_json.observability.stvn_d", tamperedJsonHash, tamperedJsonInner)
                .getBytes(StandardCharsets.UTF_8)
        );

        var sweeper = new RelationalProjectionSweeper(casStorage, indexRepository, casScanner, tempCasRoot);
        sweeper.run();

        assertFalse(indexRepository.existsByHash(tamperedSnanHash));
        assertFalse(indexRepository.existsByHash(tamperedJsonHash));

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(Files.isDirectory(quarantineDir), "Quarantine directory must exist after tampered Prelude sweep");
        try (Stream<Path> qStream = Files.list(quarantineDir)) {
            List<String> names = qStream.map(p -> p.getFileName().toString()).sorted().toList();
            assertEquals(2, names.size(), "Expected 2 quarantined shards: " + names);
            assertTrue(
                names.get(0).startsWith(tamperedSnanHash + ".stvn_cas.stvn.")
                    && names.get(0).endsWith(".INVALID_INNER_AST.quarantine"),
                "Tampered sNaN 0 shard must relocate with INVALID_INNER_AST: " + names.get(0)
            );
            assertTrue(
                names.get(1).startsWith(tamperedJsonHash + ".stvn_cas.stvn.")
                    && names.get(1).endsWith(".INVALID_INNER_AST.quarantine"),
                "Tampered JSON #NAN shard must relocate with INVALID_INNER_AST: " + names.get(1)
            );
        }

        assertZeroCasFilesAndZeroDatabaseRows();
    }

    @Test
    @DisplayName("IEEE-REPO-06: Unpacked stvnadore-core:2.0.1-SNAPSHOT shared-fixtures Prelude parity (47 types, 8 #CONSTs, 12 contract rows) and frozen SHA-256 CAS digest stability")
    void testUnpackedUpstream201SharedFixturesParityAndFrozenCasDigestInvariance() throws Exception {
        // 1. Frozen 2.0.0 -> 2.0.1 SHA-256 CAS digest invariance on STVN_REPOSITORY_SPEC.md § 3.1.2 schema
        String baselineName = "customer_profile.crm.stvn_d";
        String baselineSource = "{:meta{#name \"customer_profile\" #domain \"crm\" #kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int :CustomerName{#minSize 1 #maxSize 128}:String}}";
        String baselineFlat = StvnSchemaFlattener.flatten(Map.of(baselineName, baselineSource), baselineName);
        assertEquals(
            "9c5d148fdaa68e5541f8953db7035c6893018fe023e93a171e7952941c2d305b",
            sha256Hex(baselineFlat),
            "Existing valid repository schemas must retain 100% identical SHA-256 CAS digests"
        );

        // 2. Unpacked prelude.stvn_core.stvn_d parity (4 packages, 47 nominal types + 8 regex #CONSTs = 55 symbols)
        Path unpackedPreludePath = Paths.get("target/test-classes/fixtures/syntax/valid/modules/prelude.stvn_core.stvn_d");
        assertTrue(Files.isRegularFile(unpackedPreludePath), "Missing unpacked fixture: " + unpackedPreludePath);
        String unpackedPreludeSrc = Files.readString(unpackedPreludePath, StandardCharsets.UTF_8);
        assertEquals(StvnPrelude.PRELUDE_STVN_D.trim(), unpackedPreludeSrc.trim());

        StvnCompilationResult<StvnDocument> preludeRes = StvnCompiler.compile(
            unpackedPreludeSrc,
            "prelude.stvn_core.stvn_d",
            StvnParserConfig.SYSTEM_STRICT
        );
        assertTrue(preludeRes.diagnostics().isEmpty(), () -> "Unpacked Prelude emitted diagnostics: " + preludeRes.diagnostics());
        StvnDocument systemStrictPreludeDoc = preludeRes.document().orElseThrow();
        assertThrows(
            IllegalStateException.class,
            () -> indexRepository.save(
                new SchemaMetadata("prelude.stvn_core.stvn_d", "sig", "9".repeat(64), "stvn_core"),
                unpackedPreludeSrc,
                systemStrictPreludeDoc.defs()
            ),
            "JdbcIndexRepository defense-in-depth guard must reject SYSTEM_STRICT Prelude catalog constants"
        );
        assertZeroCasFilesAndZeroDatabaseRows();

        assertEquals(
            Set.of(
                StvnVocabulary.PRELUDE_PACKAGE,
                StvnVocabulary.PRELUDE_META_PACKAGE,
                StvnVocabulary.PRELUDE_IEEE754_PACKAGE,
                StvnVocabulary.PRELUDE_IEEE754_BITS_PACKAGE
            ),
            StvnPrelude.declaredPreludePackages()
        );
        StvnDefsCatalog bootstrappedPreludeCatalog = StvnPrelude.preludeCatalog();
        assertEquals(47, bootstrappedPreludeCatalog.nominalTypes().size());
        assertEquals(8, bootstrappedPreludeCatalog.constants().size());

        // 3. Unpacked positive ieee754_and_json_prelude_bridge.stvn & .stvn_b parity under STRICT
        Path validBridgePath = Paths.get("target/test-classes/fixtures/syntax/valid/prelude/ieee754_and_json_prelude_bridge.stvn");
        Path validBridgeBinPath = Paths.get("target/test-classes/fixtures/syntax/valid/prelude/ieee754_and_json_prelude_bridge.stvn_b");
        assertTrue(Files.isRegularFile(validBridgePath), "Missing unpacked fixture: " + validBridgePath);
        assertTrue(Files.isRegularFile(validBridgeBinPath), "Missing unpacked binary fixture: " + validBridgeBinPath);

        String validBridgeSrc = Files.readString(validBridgePath, StandardCharsets.UTF_8);
        StvnCompilationResult<StvnDocument> validBridgeRes = StvnCompiler.compile(
            validBridgeSrc,
            validBridgePath.getFileName().toString(),
            StvnParserConfig.STRICT
        );
        assertFalse(validBridgeRes.hasErrors(), () -> "Positive Prelude bridge fixture failed: " + validBridgeRes.diagnostics());
        assertFalse(validBridgeRes.hasWarnings(), () -> "Positive Prelude bridge fixture emitted warnings: " + validBridgeRes.diagnostics());

        StvnDocument validBridgeDoc = validBridgeRes.document().orElseThrow();
        byte[] validBridgeBin = Files.readAllBytes(validBridgeBinPath);
        StvnDocument decodedBridgeDoc = StvnBinaryDecoder.decodeDocument(
            ByteBuffer.wrap(validBridgeBin),
            validBridgeDoc.rootType().orElseThrow()
        );
        assertEquals(validBridgeDoc.payload(), decodedBridgeDoc.payload());

        // 4. Unpacked negative ieee754_and_json_prelude_bridge_violations.stvn 1:1 parity against .contract.stvn_i (12 rows)
        Path invalidBridgePath = Paths.get("target/test-classes/fixtures/syntax/invalid/prelude/ieee754_and_json_prelude_bridge_violations.stvn");
        Path contractPath = Paths.get("target/test-classes/fixtures/syntax/invalid/prelude/ieee754_and_json_prelude_bridge_violations.contract.stvn_i");
        assertTrue(Files.isRegularFile(invalidBridgePath), "Missing unpacked negative fixture: " + invalidBridgePath);
        assertTrue(Files.isRegularFile(contractPath), "Missing unpacked contract sidecar: " + contractPath);

        String invalidBridgeSrc = Files.readString(invalidBridgePath, StandardCharsets.UTF_8);
        StvnCompilationResult<StvnDocument> invalidBridgeRes = StvnCompiler.compile(
            invalidBridgeSrc,
            invalidBridgePath.getFileName().toString(),
            StvnParserConfig.DEFAULT
        );
        assertTrue(invalidBridgeRes.hasErrors());
        List<StvnDiagnostic> actualDiagnostics = invalidBridgeRes.diagnostics();
        assertEquals(12, actualDiagnostics.size(), () -> "Expected 12 diagnostics, got: " + actualDiagnostics);

        String contractSrc = Files.readString(contractPath, StandardCharsets.UTF_8);
        StvnCompilationResult<StvnDocument> contractRes = StvnCompiler.compile(
            contractSrc,
            contractPath.toString(),
            StvnParserConfig.DEFAULT
        );
        assertFalse(contractRes.hasErrors(), () -> "Contract sidecar failed to compile: " + contractRes.diagnostics());
        StvnValue.StvnSeq contractRows = assertInstanceOf(
            StvnValue.StvnSeq.class,
            contractRes.document().orElseThrow().requirePayload()
        );
        assertEquals(12, contractRows.elements().size());

        for (int i = 0; i < 12; i++) {
            StvnDiagnostic actual = actualDiagnostics.get(i);
            StvnValue.StvnTuple expTuple = assertInstanceOf(StvnValue.StvnTuple.class, contractRows.elements().get(i));

            String expCode = assertInstanceOf(StvnValue.StvnEnum.class, expTuple.elements().get(0)).variantTag();
            String expSymbolic = assertInstanceOf(StvnValue.StvnEnum.class, expTuple.elements().get(1)).variantTag();
            String expSeverity = assertInstanceOf(StvnValue.StvnEnum.class, expTuple.elements().get(2)).variantTag();
            int expLine = assertInstanceOf(StvnValue.StvnInt.class, expTuple.elements().get(3)).value().intValueExact();
            int expOneBasedCol = assertInstanceOf(StvnValue.StvnInt.class, expTuple.elements().get(4)).value().intValueExact();
            int expStart = assertInstanceOf(StvnValue.StvnInt.class, expTuple.elements().get(5)).value().intValueExact();
            int expEnd = assertInstanceOf(StvnValue.StvnInt.class, expTuple.elements().get(6)).value().intValueExact();
            String expMessage = assertInstanceOf(StvnValue.StvnString.class, expTuple.elements().get(7)).value();

            assertEquals(expCode, StvnVocabulary.SIGIL_VALUE + actual.canonicalCode().orElse(""), "Code mismatch at row " + i);
            assertEquals(expSymbolic, StvnVocabulary.SIGIL_VALUE + actual.symbolicId().orElse(""), "SymbolicId mismatch at row " + i);
            assertEquals(expSeverity, StvnVocabulary.SIGIL_VALUE + actual.severity().name(), "Severity mismatch at row " + i);
            assertEquals(expLine, actual.line(), "Line mismatch at row " + i);
            assertEquals(expOneBasedCol, actual.column() + 1, "1-based column mismatch at row " + i);
            assertEquals(expStart, actual.startOffset(), "startOffset mismatch at row " + i);
            assertEquals(expEnd, actual.endOffset(), "endOffset mismatch at row " + i);
            assertEquals(expMessage, actual.message(), "Message mismatch at row " + i);
        }
    }

    private static void assertTelemetrySymbolCatalogProjection(String expectedSchemaName, String sourceText) throws Exception {
        StvnDefsCatalog defs = StvnCompiler.compile(sourceText, TELEMETRY_TEXT_SCHEMA_NAME, StvnParserConfig.DEFAULT)
            .document()
            .orElseThrow()
            .defs();

        try (Connection conn = dataSource.getConnection()) {
            try (PreparedStatement countStmt = conn.prepareStatement(
                "SELECT COUNT(*) FROM schema_symbol_catalog WHERE schema_name = ?"
            )) {
                countStmt.setString(1, expectedSchemaName);
                try (ResultSet rs = countStmt.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(11, rs.getInt(1), "Expected strictly 4 user TYPE rows and 7 user CONSTANT rows (0 Prelude rows)");
                }
            }

            try (Statement preludeCheck = conn.createStatement();
                 ResultSet rs = preludeCheck.executeQuery(
                     "SELECT COUNT(*) FROM schema_symbol_catalog "
                         + "WHERE symbol_fqni LIKE ':org/stvnadore/prelude%' "
                         + "OR symbol_fqni LIKE '#org/stvnadore/prelude%'"
                 )) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1), "Zero of the 55 Standard Library Prelude symbols may appear in schema_symbol_catalog");
            }

            assertSymbolRow(conn, expectedSchemaName, ":QuietNanCatalog64", "TYPE", ":Set", false, false, null, null, null);
            assertSymbolRow(conn, expectedSchemaName, ":JsonNull", "TYPE", ":Enum", false, false, null, null, null);
            assertSymbolRow(conn, expectedSchemaName, ":JsonValue", "TYPE", ":Union", false, false, null, null, null);
            assertSymbolRow(conn, expectedSchemaName, ":TelemetryFrame", "TYPE", ":Tuple", false, false, null, null, null);

            assertConstantRow(conn, defs, expectedSchemaName, "#STD_F32", ":Float", "32", "1.5", List.of("1.5"));
            assertConstantRow(conn, defs, expectedSchemaName, "#STD_F64", ":Float", "64", "20.0", List.of("20.0"));
            assertConstantRow(conn, defs, expectedSchemaName, "#JSON_NEG_0", ":Union", null, null, List.of("#NEGATIVE_ZERO"));
            assertConstantRow(conn, defs, expectedSchemaName, "#YAML_NAN", ":Union", null, null, List.of("#NAN"));
            assertConstantRow(
                conn, defs, expectedSchemaName, "#CANON_QNAN32", ":Tuple", null, null,
                List.of("(#QUIET_NAN #POSITIVE 0)")
            );
            assertConstantRow(
                conn, defs, expectedSchemaName, "#CANON_QNAN64", ":Tuple", null, null,
                List.of("(#QUIET_NAN #POSITIVE 0)")
            );
            assertConstantRow(
                conn, defs, expectedSchemaName, "#MAX_SNAN64", ":Union", null, null,
                List.of("#SIGNALING_NAN", "#NEGATIVE", "2251799813685247")
            );
        }
    }

    private static void assertConstantRow(
            Connection conn,
            StvnDefsCatalog defs,
            String schemaName,
            String fqni,
            String expectedRootKind,
            @Nullable String expectedCapacity,
            @Nullable String expectedExactNumeric,
            List<String> expectedBodyTokens
    ) throws Exception {
        StvnValue loweredValue = defs.findConstant(fqni).orElseThrow().value();
        String expectedCanonical = StvnCompiler.toCanonicalString(loweredValue);
        for (String token : expectedBodyTokens) {
            assertTrue(
                expectedCanonical.contains(token),
                "Expected canonical constant text for " + fqni + " to contain '" + token + "', got: " + expectedCanonical
            );
        }
        assertSymbolRow(
            conn,
            schemaName,
            fqni,
            "CONSTANT",
            expectedRootKind,
            false,
            false,
            expectedCapacity,
            expectedExactNumeric,
            expectedCanonical
        );
    }

    private static void assertSymbolRow(
            Connection conn,
            String schemaName,
            String fqni,
            String expectedCategory,
            String expectedRootKind,
            boolean expectedUnsigned,
            boolean expectedExactDecimal,
            @Nullable String expectedCapacity,
            @Nullable String expectedExactNumeric,
            @Nullable String expectedCanonicalValue
    ) throws Exception {
        String sql = "SELECT symbol_category, root_kind, is_unsigned, is_exact_decimal, "
            + "numeric_capacity_text, temporal_qualifier, iana_zone, exact_numeric_text, canonical_value_text "
            + "FROM schema_symbol_catalog WHERE schema_name = ? AND symbol_fqni = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, schemaName);
            stmt.setString(2, fqni);
            try (ResultSet rs = stmt.executeQuery()) {
                assertTrue(rs.next(), "Missing schema_symbol_catalog row for " + schemaName + " -> " + fqni);
                assertEquals(expectedCategory, rs.getString("symbol_category"));
                assertEquals(expectedRootKind, rs.getString("root_kind"));
                assertEquals(expectedUnsigned, rs.getBoolean("is_unsigned"));
                assertEquals(expectedExactDecimal, rs.getBoolean("is_exact_decimal"));
                assertNullableValue(expectedCapacity, rs.getString("numeric_capacity_text"));
                assertNull(rs.getString("temporal_qualifier"));
                assertNull(rs.getString("iana_zone"));
                assertNullableValue(expectedExactNumeric, rs.getString("exact_numeric_text"));
                assertNullableValue(expectedCanonicalValue, rs.getString("canonical_value_text"));
            }
        }
    }

    private static void assertNullableValue(@Nullable String expected, @Nullable String actual) {
        if (expected == null) {
            assertNull(actual);
        } else {
            assertEquals(expected, actual);
        }
    }

    private static byte[] encodeRawStrategy0x08Definitions(String name, String domain, String rawDefinitionsText) {
        var encoder = new StvnBinaryEncoder(
            true,
            new SchemaIdentityStrategy.SelfDescribingSchema(rawDefinitionsText),
            true
        );
        ByteBuffer encoded = encoder.encodeDefinitionsText(
            rawDefinitionsText,
            new StvnDocumentMeta(Optional.of(name), Optional.of(domain), Optional.of(StvnDocumentKind.DEFS))
        );
        byte[] bytes = new byte[encoded.remaining()];
        encoded.get(bytes);
        return bytes;
    }

    private static void assertZeroCasFilesAndZeroDatabaseRows() throws Exception {
        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            long casFileCount = stream
                .filter(p -> !p.toString().contains(".quarantine"))
                .filter(p -> p.toString().endsWith(".stvn_cas.stvn"))
                .count();
            assertEquals(0L, casFileCount, "Zero-Trust rejection / quarantine must leave 0 active .stvn_cas.stvn shards");
        }

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            for (String table : List.of("version_catalog", "schema_source_audit", "schema_symbol_catalog")) {
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + table)) {
                    assertTrue(rs.next());
                    assertEquals(0, rs.getInt(1), "Zero-Trust rejection / quarantine must commit 0 rows to " + table);
                }
            }
        }
    }

    private static boolean isDirectoryEmpty(Path dir) throws IOException {
        try (Stream<Path> list = Files.list(dir)) {
            return list.findAny().isEmpty();
        }
    }

    private static String sha256Hex(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }
}
