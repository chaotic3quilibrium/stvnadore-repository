package org.stvnadore.repository.integration;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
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
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.core.stdlib.StvnPrelude;
import org.stvnadore.core.stdlib.StvnRepoApi;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.codec.RepoApiWireCodec;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.edge.SchemaPublishHandler;
import org.stvnadore.repository.engine.RelationalProjectionSweeper;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasScanner;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.infrastructure.StvnCasPackager;
import org.stvnadore.repository.protocol.CompileDiagnostic;
import org.stvnadore.repository.protocol.DiagnosticSpan;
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
 * Zero-Jackson integration verification suite certifying Zero-Trust {@code .stvn_d} and Strategy
 * {@code 0x08} {@code .stvn_bd} schema ingress, non-system {@code schema_symbol_catalog} projection,
 * {@code 0x88} binary content negotiation, {@link RelationalProjectionSweeper} reconciliation, and
 * upstream {@code stvnadore-core} shared-fixture parity across the IEEE-754 &amp; JSON Prelude Bridge.
 */
class StvnIeee754AndJsonPreludeRepositoryIntegrationTest {

    private static final String TELEMETRY_TEXT_SCHEMA_NAME = "ieee754_json_telemetry.observability.stvn_d";
    private static final String TELEMETRY_BIN_SCHEMA_NAME = "ieee754_json_telemetry.observability.stvn_bd";

    private static final String TELEMETRY_SCHEMA_STRIP_SOURCE = String.join("\n",
        "{",
        "  :meta { #name \"ieee754_json_telemetry\" #domain \"observability\" #kind #DEFS }",
        "  :defs {",
        "    :use [",
        "      :org/stvnadore/prelude/ieee754 { #strip }",
        "      :org/stvnadore/prelude/ieee754/bits { #strip }",
        "    ]",
        "    #STD_F32      :FiniteFloat32 1.5",
        "    #STD_F64      :FiniteFloat64 20.0",
        "    #JSON_NEG_0   :JsonRfc8259Float64 #NEGATIVE_ZERO",
        "    #YAML_NAN     :Ieee754Float64 #NAN",
        "    #CANON_QNAN32 :QuietNan32 (#QUIET_NAN #POSITIVE 0)",
        "    #CANON_QNAN64 :QuietNan64 (#QUIET_NAN #POSITIVE 0)",
        "    #MAX_SNAN64   :Ieee754BitExact64 (#SIGNALING_NAN #NEGATIVE 2251799813685247)",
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
        "  :meta { #name \"ieee754_json_telemetry\" #domain \"observability\" #kind #DEFS }",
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
        "    #STD_F32      :F32 1.5",
        "    #STD_F64      :F64 20.0",
        "    #JSON_NEG_0   :JsonFloat64 #NEGATIVE_ZERO",
        "    #YAML_NAN     :YamlFloat64 #NAN",
        "    #CANON_QNAN32 :Q32 (#QUIET_NAN #POSITIVE 0)",
        "    #CANON_QNAN64 :Q64 (#QUIET_NAN #POSITIVE 0)",
        "    #MAX_SNAN64   :Bits64 (#SIGNALING_NAN #NEGATIVE 2251799813685247)",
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

    private static Path tempCasRoot = Paths.get("target/temp_cas_ieee754_prelude_210");
    private static Javalin app = Javalin.create();
    private static int port;
    private static HikariDataSource dataSource = new HikariDataSource();
    private static FileSystemCasStorage casStorage = new FileSystemCasStorage(tempCasRoot);
    private static FileSystemCasScanner casScanner = new FileSystemCasScanner(tempCasRoot);
    private static JdbcIndexRepository indexRepository = new JdbcIndexRepository(dataSource);
    private static HttpClient httpClient = HttpClient.newHttpClient();
    private static Path fixturesRoot = Paths.get("target/test-classes/fixtures");

    @BeforeAll
    static void initAll() throws IOException {
        fixturesRoot = StvnBinaryTestFixtures.resolveUnpackedFixturesRoot();
        tempCasRoot = Files.createTempDirectory("stvn_repo_ieee754_prelude_210_");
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
        var catalogCache = new ConcurrentHashMapCache();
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
        assertEquals(201, pubRes.statusCode());

        SchemaCatalogEntry entry = RepoApiWireCodec.decodeSchemaCatalogEntryText(pubRes.body());
        String casHash = entry.casHash();
        assertEquals(64, casHash.length());

        String expectedFlat = StvnSchemaFlattener.flatten(
            Map.of(TELEMETRY_TEXT_SCHEMA_NAME, TELEMETRY_SCHEMA_STRIP_SOURCE),
            TELEMETRY_TEXT_SCHEMA_NAME
        );
        assertEquals(sha256Hex(expectedFlat), casHash);

        assertTelemetrySymbolCatalogProjection(TELEMETRY_TEXT_SCHEMA_NAME, TELEMETRY_SCHEMA_STRIP_SOURCE);

        HttpResponse<String> aliasReplayRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + TELEMETRY_TEXT_SCHEMA_NAME))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(TELEMETRY_SCHEMA_EXPLICIT_ALIAS_SOURCE))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, aliasReplayRes.statusCode());
        assertEquals(casHash, RepoApiWireCodec.decodeSchemaCatalogEntryText(aliasReplayRes.body()).casHash());
    }

    @Test
    @DisplayName("IEEE-REPO-02: Strategy 0x08 .stvn_bd content negotiation (Accept: application/stvn-bin), canonical .stvn_d convergence (HTTP 200), and 1:1 RelationalProjectionSweeper restoration")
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
        String casHash = RepoApiWireCodec.decodeSchemaCatalogEntryText(pubRes.body()).casHash();

        HttpResponse<byte[]> binGetRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
                .header("Accept", "application/stvn-bin")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(200, binGetRes.statusCode());
        byte[] negotiatedBdBytes = binGetRes.body();
        assertEquals((byte) 0x88, negotiatedBdBytes[4]);

        var rootPtr = StvnBinaryDecoder.open(ByteBuffer.wrap(negotiatedBdBytes));
        SchemaIdentityStrategy.SelfDescribingSchema selfStrategy = assertInstanceOf(
            SchemaIdentityStrategy.SelfDescribingSchema.class,
            rootPtr.context().identityStrategy().orElseThrow()
        );
        assertEquals(TELEMETRY_SCHEMA_STRIP_SOURCE, selfStrategy.schemaSourceText());

        // Posting .stvn_bd normalizes to canonical TELEMETRY_TEXT_SCHEMA_NAME -> HTTP 200 IdempotentCollision
        HttpResponse<String> idempCrossFormat = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + TELEMETRY_BIN_SCHEMA_NAME))
                .header("Content-Type", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(negotiatedBdBytes))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, idempCrossFormat.statusCode());
        assertEquals(TELEMETRY_TEXT_SCHEMA_NAME, RepoApiWireCodec.decodeSchemaCatalogEntryText(idempCrossFormat.body()).schemaName());

        // Reset state, publish negotiated .stvn_bd first (HTTP 201), and re-publish (HTTP 200)
        resetState();
        HttpResponse<String> binPub1 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + TELEMETRY_BIN_SCHEMA_NAME))
                .header("Content-Type", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(negotiatedBdBytes))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, binPub1.statusCode());
        SchemaCatalogEntry binEntry1 = RepoApiWireCodec.decodeSchemaCatalogEntryText(binPub1.body());
        assertEquals(TELEMETRY_TEXT_SCHEMA_NAME, binEntry1.schemaName());
        assertEquals(casHash, binEntry1.casHash());
        assertTelemetrySymbolCatalogProjection(TELEMETRY_TEXT_SCHEMA_NAME, TELEMETRY_SCHEMA_STRIP_SOURCE);

        HttpResponse<String> binPub2 = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + TELEMETRY_BIN_SCHEMA_NAME))
                .header("Content-Type", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofByteArray(negotiatedBdBytes))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, binPub2.statusCode());

        // Wipe relational tables and verify 1:1 restoration via RelationalProjectionSweeper
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("DELETE FROM schema_symbol_catalog");
            stmt.execute("DELETE FROM schema_source_audit");
            stmt.execute("DELETE FROM version_catalog");
        }
        assertFalse(indexRepository.existsByHash(casHash));

        var sweeper = new RelationalProjectionSweeper(casStorage, indexRepository, casScanner, tempCasRoot);
        sweeper.run();

        assertTrue(indexRepository.existsByHash(casHash));
        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(!Files.exists(quarantineDir) || isDirectoryEmpty(quarantineDir));
        assertTelemetrySymbolCatalogProjection(TELEMETRY_TEXT_SCHEMA_NAME, TELEMETRY_SCHEMA_STRIP_SOURCE);
    }

    @Test
    @DisplayName("IEEE-REPO-03 & 04: Zero-Trust ingress fails closed with HTTP 422, astral USV pinning, 0 CAS shards, and 0 DB rows across namespace, trait, sNaN, and brand faults")
    void testZeroTrustIngressRejectsNamespaceAndIllegalIeee754StatesWithAstralCoordinatePinning() throws Exception {
        record NamespaceFaultCase(
            String stem,
            String defsBody,
            String expectedCode,
            String expectedSymbolicId,
            String expectedPinnedToken
        ) {}

        List<NamespaceFaultCase> cases = List.of(
            new NamespaceFaultCase("use_alias_child_leak", "    :use [ :org/stvnadore/prelude/ieee754 { :QuietNan64 :Q64 } ]\n    :LeakAlias :Q64", "E030", "UNDEFINED_TYPE", ":Q64"),
            new NamespaceFaultCase("use_strip_child_leak", "    :use [ :org/stvnadore/prelude/ieee754 { #strip } ]\n    :LeakStrip :Ieee754BitExact64", "E030", "UNDEFINED_TYPE", ":Ieee754BitExact64"),
            new NamespaceFaultCase("spoof_ieee754_pkg", "    :package :org/stvnadore/prelude/ieee754 {\n      :RogueType :Int\n    }", "E037", "ERR_RESERVED_PACKAGE_PROHIBITED", ":org/stvnadore/prelude/ieee754"),
            new NamespaceFaultCase("spoof_repo_pkg", "    :package :org/stvnadore/repo/v1 {\n      :RogueRepo :Int\n    }", "E037", "ERR_RESERVED_PACKAGE_PROHIBITED", ":org/stvnadore/repo/v1"),
            new NamespaceFaultCase("unknown_prelude_subpkg", "    :use [ :org/stvnadore/prelude/unknown ]\n    :OkField :Int", "E035", "ERR_UNRESOLVED_PACKAGE_IN_HERMETIC_DOCUMENT", ":org/stvnadore/prelude/unknown")
        );

        for (NamespaceFaultCase fault : cases) {
            String sourceText = String.join("\n",
                "{",
                "  // 🔬🛰️ Astral USV coordinate-offset sentinel",
                "  :meta { #name \"" + fault.stem() + "\" #domain \"observability\" #kind #DEFS }",
                "  :defs {",
                fault.defsBody(),
                "  }",
                "}"
            );

            HttpResponse<String> textRes = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + fault.stem() + ".observability.stvn_d"))
                    .header("Content-Type", "application/stvn")
                    .POST(HttpRequest.BodyPublishers.ofString(sourceText))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(422, textRes.statusCode());
            RepoErrorEnvelope.ValidationFailed textVf = assertInstanceOf(
                RepoErrorEnvelope.ValidationFailed.class,
                RepoApiWireCodec.decodeErrorEnvelopeText(textRes.body())
            );
            assertEquals(1, textVf.diagnostics().size());
            CompileDiagnostic td = textVf.diagnostics().getFirst();
            assertEquals(Optional.of(fault.expectedCode()), td.canonicalCode());
            assertEquals(Optional.of(fault.expectedSymbolicId()), td.symbolicId());
            DiagnosticSpan span = td.span().orElseThrow();
            StvnSourceOffsets offsets = StvnSourceOffsets.fromSource(sourceText);
            assertEquals(fault.expectedPinnedToken(), offsets.substringByCodePoints(span.startOffset(), span.endOffset()));

            byte[] binaryPayload = encodeRawStrategy0x08Definitions(fault.stem(), "observability", sourceText);
            HttpResponse<String> binRes = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + fault.stem() + ".observability.stvn_bd"))
                    .header("Content-Type", "application/stvn-bin")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(binaryPayload))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(422, binRes.statusCode());
            RepoErrorEnvelope.ValidationFailed binVf = assertInstanceOf(
                RepoErrorEnvelope.ValidationFailed.class,
                RepoApiWireCodec.decodeErrorEnvelopeText(binRes.body())
            );
            assertEquals(Optional.of(fault.expectedCode()), binVf.diagnostics().getFirst().canonicalCode());
        }

        // IEEE-REPO-04: 7 multi-violation Prelude faults
        String multiViolationSchema = String.join("\n",
            "{",
            "  // 🔬🛰️ Astral USV coordinate-offset sentinel",
            "  :meta { #name \"illegal_ieee_states\" #domain \"observability\" #kind #DEFS }",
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

        HttpResponse<String> multiRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/illegal_ieee_states.observability.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(multiViolationSchema))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, multiRes.statusCode());
        RepoErrorEnvelope.ValidationFailed multiVf = assertInstanceOf(
            RepoErrorEnvelope.ValidationFailed.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(multiRes.body())
        );
        assertEquals(expectedFaults.size(), multiVf.diagnostics().size());

        StvnSourceOffsets offsets = StvnSourceOffsets.fromSource(multiViolationSchema);
        for (int i = 0; i < expectedFaults.size(); i++) {
            ExpectedFault exp = expectedFaults.get(i);
            CompileDiagnostic actual = multiVf.diagnostics().get(i);
            assertEquals(Optional.of(exp.canonicalCode()), actual.canonicalCode());
            assertEquals(Optional.of(exp.symbolicId()), actual.symbolicId());
            DiagnosticSpan span = actual.span().orElseThrow();
            assertEquals(exp.pinnedToken(), offsets.substringByCodePoints(span.startOffset(), span.endOffset()));
        }

        assertZeroCasFilesAndZeroDatabaseRows();
    }

    @Test
    @DisplayName("IEEE-REPO-05 & 06: Sweeper quarantines tampered sNaN/JSON shards, and unpacked Prelude + RepoApi system guards roll back cleanly")
    void testSweeperQuarantineAndUnpackedSystemGuards() throws Exception {
        String tamperedSnanHash = "a".repeat(64);
        String tamperedSnanInner = "{\n  :meta { #name \"tampered_snan\" #domain \"observability\" #kind #DEFS }\n  :defs {\n    :use [ :org/stvnadore/prelude/ieee754/bits { #strip } ]\n    #BAD_SNAN :SignalingNan64 (#SIGNALING_NAN #POSITIVE 0)\n  }\n}";
        casStorage.write(
            tamperedSnanHash,
            StvnCasPackager.packageEnvelope("tampered_snan.observability.stvn_d", tamperedSnanHash, tamperedSnanInner)
                .getBytes(StandardCharsets.UTF_8)
        );

        var sweeper = new RelationalProjectionSweeper(casStorage, indexRepository, casScanner, tempCasRoot);
        sweeper.run();
        assertFalse(indexRepository.existsByHash(tamperedSnanHash));

        Path unpackedPreludePath = fixturesRoot.resolve("syntax/valid/modules/prelude.stvn_core.stvn_d");
        assertTrue(Files.isRegularFile(unpackedPreludePath));
        String unpackedPreludeSrc = Files.readString(unpackedPreludePath, StandardCharsets.UTF_8);
        assertEquals(StvnPrelude.PRELUDE_STVN_D.trim(), unpackedPreludeSrc.trim());

        assertThrows(
            IllegalStateException.class,
            () -> indexRepository.save(
                new SchemaMetadata("prelude.stvn_core.stvn_d", "sig", "9".repeat(64), "stvn_core"),
                unpackedPreludeSrc,
                StvnPrelude.preludeCatalog()
            )
        );
        assertThrows(
            IllegalStateException.class,
            () -> indexRepository.save(
                new SchemaMetadata("repo_api_v1.stvn_repo.stvn_d", "sig", "8".repeat(64), "stvn_repo"),
                StvnRepoApi.REPO_API_V1_STVN_D,
                StvnRepoApi.repoApiCatalog()
            )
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

        // Verify 12 negative bridge contract rows
        Path invalidBridgePath = fixturesRoot.resolve("syntax/invalid/prelude/ieee754_and_json_prelude_bridge_violations.stvn");
        Path contractPath = fixturesRoot.resolve("syntax/invalid/prelude/ieee754_and_json_prelude_bridge_violations.contract.stvn_i");
        StvnCompilationResult<StvnDocument> invalidBridgeRes = StvnCompiler.compile(
            Files.readString(invalidBridgePath, StandardCharsets.UTF_8),
            invalidBridgePath.getFileName().toString(),
            StvnParserConfig.DEFAULT
        );
        assertEquals(12, invalidBridgeRes.diagnostics().size());
        StvnCompilationResult<StvnDocument> contractRes = StvnCompiler.compile(
            Files.readString(contractPath, StandardCharsets.UTF_8),
            contractPath.toString(),
            StvnParserConfig.DEFAULT
        );
        assertFalse(contractRes.hasErrors());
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
                    assertEquals(11, rs.getInt(1));
                }
            }

            try (Statement systemCheck = conn.createStatement();
                 ResultSet rs = systemCheck.executeQuery(
                     "SELECT COUNT(*) FROM schema_symbol_catalog "
                         + "WHERE symbol_fqni LIKE ':org/stvnadore/prelude%' "
                         + "OR symbol_fqni LIKE '#org/stvnadore/prelude%' "
                         + "OR symbol_fqni LIKE ':org/stvnadore/repo%' "
                         + "OR symbol_fqni LIKE '#org/stvnadore/repo%'"
                 )) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }

            assertSymbolRow(conn, expectedSchemaName, ":QuietNanCatalog64", "TYPE", ":Set", null, null, null);
            assertSymbolRow(conn, expectedSchemaName, ":JsonNull", "TYPE", ":Enum", null, null, null);
            assertSymbolRow(conn, expectedSchemaName, ":JsonValue", "TYPE", ":Union", null, null, null);
            assertSymbolRow(conn, expectedSchemaName, ":TelemetryFrame", "TYPE", ":Tuple", null, null, null);

            assertConstantRow(conn, defs, expectedSchemaName, "#STD_F32", ":Float", "32", "1.5");
            assertConstantRow(conn, defs, expectedSchemaName, "#STD_F64", ":Float", "64", "20.0");
            assertConstantRow(conn, defs, expectedSchemaName, "#JSON_NEG_0", ":Union", null, null);
            assertConstantRow(conn, defs, expectedSchemaName, "#YAML_NAN", ":Union", null, null);
            assertConstantRow(conn, defs, expectedSchemaName, "#CANON_QNAN32", ":Tuple", null, null);
            assertConstantRow(conn, defs, expectedSchemaName, "#CANON_QNAN64", ":Tuple", null, null);
            assertConstantRow(conn, defs, expectedSchemaName, "#MAX_SNAN64", ":Union", null, null);
        }
    }

    private static void assertConstantRow(
            Connection conn,
            StvnDefsCatalog defs,
            String schemaName,
            String fqni,
            String expectedRootKind,
            @Nullable String expectedCapacity,
            @Nullable String expectedExactNumeric
    ) throws Exception {
        StvnValue loweredValue = defs.findConstant(fqni).orElseThrow().value();
        String expectedCanonical = StvnCompiler.toCanonicalString(loweredValue);
        assertSymbolRow(conn, schemaName, fqni, "CONSTANT", expectedRootKind, expectedCapacity, expectedExactNumeric, expectedCanonical);
    }

    private static void assertSymbolRow(
            Connection conn,
            String schemaName,
            String fqni,
            String expectedCategory,
            String expectedRootKind,
            @Nullable String expectedCapacity,
            @Nullable String expectedExactNumeric,
            @Nullable String expectedCanonicalValue
    ) throws Exception {
        String sql = "SELECT symbol_category, root_kind, numeric_capacity_text, exact_numeric_text, canonical_value_text "
            + "FROM schema_symbol_catalog WHERE schema_name = ? AND symbol_fqni = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, schemaName);
            stmt.setString(2, fqni);
            try (ResultSet rs = stmt.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(expectedCategory, rs.getString("symbol_category"));
                assertEquals(expectedRootKind, rs.getString("root_kind"));
                assertNullableValue(expectedCapacity, rs.getString("numeric_capacity_text"));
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
        var encoder = new StvnBinaryEncoder(true, new SchemaIdentityStrategy.SelfDescribingSchema(rawDefinitionsText), true);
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
            assertEquals(0L, casFileCount);
        }
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            for (String table : List.of("version_catalog", "schema_source_audit", "schema_symbol_catalog")) {
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + table)) {
                    assertTrue(rs.next());
                    assertEquals(0, rs.getInt(1));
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
