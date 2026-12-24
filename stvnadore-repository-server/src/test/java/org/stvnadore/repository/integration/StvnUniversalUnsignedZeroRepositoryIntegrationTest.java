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
import org.stvnadore.core.StvnDiagnostic;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.StvnSourceOffsets;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.binary.StvnBinaryEncoder;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnDocumentKind;
import org.stvnadore.core.ir.StvnDocumentMeta;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.codec.RepoApiWireCodec;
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
import org.stvnadore.repository.support.StvnBinaryTestFixtures;

import java.io.IOException;
import java.math.BigDecimal;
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
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Zero-Jackson integration verification suite certifying Zero-Trust {@code .stvn_d} and Strategy
 * {@code 0x8} {@code .stvn_bd} schema ingress, lossless projection, forensic quarantine, and upstream
 * {@code stvnadore-core} shared-fixture parity for the Universal Unsigned Zero Invariant ({@code E009}).
 */
class StvnUniversalUnsignedZeroRepositoryIntegrationTest {

    private static Path tempCasRoot = Paths.get("target/temp_cas_uuz_210");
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
        tempCasRoot = Files.createTempDirectory("stvn_repo_uuz_210_");
        casStorage = new FileSystemCasStorage(tempCasRoot);
        casScanner = new FileSystemCasScanner(tempCasRoot);

        String dbName = "stvn_uuz_" + UUID.randomUUID().toString().replace("-", "");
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
    @DisplayName("UUZ-REPO-01: Textual .stvn_d Zero-Trust ingress fails closed with HTTP 422 E009, astral USV coordinate pinning, 0 CAS shards, and 0 DB rows")
    void testTextualZeroTrustIngressRejectsNegativeZeroAndSubnormalZeroTiesWithAstralCoordinatePinning() throws Exception {
        String invalidMultiConstructSchema = String.join("\n",
            "{",
            "  // 🔬🚀 Astral USV coordinate-offset sentinel",
            "  :meta {",
            "    #name \"prohibited_zeros\"",
            "    #domain \"finance\"",
            "    #kind #DEFS",
            "  }",
            "  :defs {",
            "    :BadFloatNegZero { #minIncl -0.0 } :Float",
            "    :BadFloatIntNegZero { #minIncl -0 } :Float",
            "    :BadF32ZeroTie { #size 32 #minIncl -1.0e-50 } :Float",
            "    :BadF64ZeroTie { #minIncl 1.0e-400 } :Float",
            "    :BadIntHexNegZero { #minIncl -0x0 } :Int",
            "    :BadEpochBinNegZero { #ms #minIncl -0b0 } :TimeEpoch",
            "    #BAD_ZERO :Float -0.00",
            "    #BAD_SUB :Float -1.0e-400",
            "    #BAD_INT :Int -0o0",
            "  }",
            "}"
        );

        HttpResponse<String> response = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/prohibited_zeros.finance.stvn_d"))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(invalidMultiConstructSchema))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );

        assertEquals(422, response.statusCode());
        RepoErrorEnvelope.ValidationFailed vf = assertInstanceOf(
            RepoErrorEnvelope.ValidationFailed.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(response.body())
        );

        List<String> expectedPinnedTokens = List.of(
            "-0.0", "-0", "-1.0e-50", "1.0e-400", "-0x0", "-0b0", "-0.00", "-1.0e-400", "-0o0"
        );
        assertEquals(expectedPinnedTokens.size(), vf.diagnostics().size());

        StvnSourceOffsets offsets = StvnSourceOffsets.fromSource(invalidMultiConstructSchema);
        for (int i = 0; i < expectedPinnedTokens.size(); i++) {
            CompileDiagnostic diag = vf.diagnostics().get(i);
            assertEquals(Optional.of("E009"), diag.canonicalCode());
            assertEquals(Optional.of("ERR_INVALID_NUMERIC_LITERAL"), diag.symbolicId());
            DiagnosticSpan span = diag.span().orElseThrow();
            assertEquals(
                expectedPinnedTokens.get(i),
                offsets.substringByCodePoints(span.startOffset(), span.endOffset()),
                "Diagnostic #" + i + " must pin exact USV span after astral UTF-8 comment"
            );
        }

        String exactZeroTieBoundarySchema = String.join("\n",
            "{",
            "  :meta { #name \"exact_tie_bounds\" #domain \"finance\" #kind #DEFS }",
            "  :defs {",
            "    :F32 { #size 32 } :Float",
            "    :Exact { #exact #maxExcl -0.0e0 } :Float",
            "    #TIE_32 :F32 -" + StvnVocabulary.FLOAT32_SUBNORMAL_ZERO_TIE.toPlainString(),
            "    #TIE_64 :Float -" + StvnVocabulary.FLOAT64_SUBNORMAL_ZERO_TIE.toPlainString(),
            "  }",
            "}"
        );
        HttpResponse<byte[]> tieRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/exact_tie_bounds.finance.stvn_d"))
                .header("Content-Type", "application/stvn")
                .header("Accept", "application/stvn-bin")
                .POST(HttpRequest.BodyPublishers.ofString(exactZeroTieBoundarySchema))
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(422, tieRes.statusCode());
        RepoErrorEnvelope.ValidationFailed tieVf = assertInstanceOf(
            RepoErrorEnvelope.ValidationFailed.class,
            RepoApiWireCodec.decodeErrorEnvelopeBinary(tieRes.body())
        );
        assertEquals(3, tieVf.diagnostics().size());
        for (CompileDiagnostic diag : tieVf.diagnostics()) {
            assertEquals(Optional.of("E009"), diag.canonicalCode());
            assertEquals(Optional.of("ERR_INVALID_NUMERIC_LITERAL"), diag.symbolicId());
        }

        assertZeroCasFilesAndZeroDatabaseRows();
    }

    @Test
    @DisplayName("UUZ-REPO-02: Strategy 0x8 binary .stvn_bd Zero-Trust ingress rejects negative-zero and subnormal zero-ties with HTTP 422 E009")
    void testBinaryStrategy0x08IngressRejectsNegativeZeroAndSubnormalZeroTiesFailClosed() throws Exception {
        String illegalBinaryDefsText = String.join("\n",
            "{",
            "  :meta { #name \"binary_neg_zero\" #domain \"finance\" #kind #DEFS }",
            "  :defs {",
            "    :BadBound { #minIncl -0.0 } :Float",
            "    :BadSub32 { #size 32 #minIncl -1.0e-50 } :Float",
            "    #BAD_ZERO :Float -0.00",
            "    #BAD_INT :Int -0o0",
            "  }",
            "}"
        );

        var encoder = new StvnBinaryEncoder(true, new SchemaIdentityStrategy.SelfDescribingSchema(illegalBinaryDefsText), true);
        ByteBuffer encoded = encoder.encodeDefinitionsText(
            illegalBinaryDefsText,
            new StvnDocumentMeta(Optional.of("binary_neg_zero"), Optional.of("finance"), Optional.of(StvnDocumentKind.DEFS))
        );
        byte[] binaryPayload = new byte[encoded.remaining()];
        encoded.get(binaryPayload);

        for (String endpoint : List.of(
            "/api/v1/schemas/binary_neg_zero.finance.stvn_bd",
            "/api/v1/artifacts/binary/binary_neg_zero.finance.stvn_bd"
        )) {
            HttpResponse<String> response = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + endpoint))
                    .header("Content-Type", "application/stvn-bin")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(binaryPayload))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );

            assertEquals(422, response.statusCode());
            RepoErrorEnvelope.ValidationFailed vf = assertInstanceOf(
                RepoErrorEnvelope.ValidationFailed.class,
                RepoApiWireCodec.decodeErrorEnvelopeText(response.body())
            );
            assertEquals(4, vf.diagnostics().size());
            for (CompileDiagnostic diag : vf.diagnostics()) {
                assertEquals(Optional.of("E009"), diag.canonicalCode());
                assertEquals(Optional.of("ERR_INVALID_NUMERIC_LITERAL"), diag.symbolicId());
            }
        }

        assertZeroCasFilesAndZeroDatabaseRows();
    }

    @Test
    @DisplayName("UUZ-REPO-03: Valid unsigned zeros, scale-preserved 0.00, and smallest IEEE-754 subnormals publish, negotiate Strategy 0x8 binary, and reconcile vs. sweeper quarantine")
    void testPositiveUnsignedZeroScalePreservedExactAndSmallestSubnormalsPublishNegotiateAndReconcile() throws Exception {
        String schemaName = "unsigned_zero_subnormals.finance.stvn_d";
        String validSchemaSource = String.join("\n",
            "{",
            "  :meta { #name \"unsigned_zero_subnormals\" #domain \"finance\" #kind #DEFS }",
            "  :defs {",
            "    :SignedZeroBound { #minIncl 0 #maxExcl 100 } :Int",
            "    :Uint64 { #unsigned #size 64 #maxExcl 1000000 } :Int",
            "    :EpochNs { #ns #minIncl 0x0 #maxExcl 1000000 } :TimeEpoch",
            "    :F32 { #size 32 #minIncl -1.401298464324817e-45 #maxIncl 1.401298464324817e-45 } :Float",
            "    :F64Sub { #minIncl -4.9406564584124654e-324 #maxIncl 4.9406564584124654e-324 } :Float",
            "    :ExactMoney { #exact #maxSize 18 #minIncl 0.00 #maxExcl 1000.00 } :Float",
            "    :ExactSub { #exact #minIncl -1.0e-400 #maxExcl 1.0e-400 } :Float",
            "    #ZERO_DEC :Int 0",
            "    #ZERO_HEX :Int 0x0",
            "    #ZERO_BIN :Uint64 0b0",
            "    #ZERO_OCT :EpochNs 0o0",
            "    #ZERO_F32 :F32 0.0",
            "    #ZERO_F64 :Float 0.0e0",
            "    #ZERO_EXACT_1 :ExactMoney 0.0",
            "    #ZERO_EXACT_2 :ExactMoney 0.00",
            "    #NEG_MIN_SUB_32 :F32 -" + StvnVocabulary.FLOAT32_MIN_SUBNORMAL_TEXT,
            "    #POS_MIN_SUB_32 :F32 " + StvnVocabulary.FLOAT32_MIN_SUBNORMAL_TEXT,
            "    #NEG_MIN_SUB_64 :F64Sub -" + StvnVocabulary.FLOAT64_MIN_SUBNORMAL_TEXT,
            "    #POS_MIN_SUB_64 :F64Sub " + StvnVocabulary.FLOAT64_MIN_SUBNORMAL_TEXT,
            "    #NEG_EXACT_400 :ExactSub -1.0e-400",
            "  }",
            "}"
        );

        HttpResponse<String> pubRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + schemaName))
                .header("Content-Type", "application/stvn")
                .POST(HttpRequest.BodyPublishers.ofString(validSchemaSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, pubRes.statusCode());

        String casHash = RepoApiWireCodec.decodeSchemaCatalogEntryText(pubRes.body()).casHash();
        String expectedFlat = StvnSchemaFlattener.flatten(Map.of(schemaName, validSchemaSource), schemaName);
        assertEquals(sha256Hex(expectedFlat), casHash);

        HttpResponse<byte[]> binRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/cas/" + casHash))
                .header("Accept", "application/stvn-bin")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(200, binRes.statusCode());
        var root = StvnBinaryDecoder.open(ByteBuffer.wrap(binRes.body()));
        SchemaIdentityStrategy.SelfDescribingSchema self = assertInstanceOf(
            SchemaIdentityStrategy.SelfDescribingSchema.class,
            root.context().identityStrategy().orElseThrow()
        );
        String roundTrippedFlat = StvnSchemaFlattener.flatten(Map.of(schemaName, self.schemaSourceText()), schemaName);
        assertEquals(casHash, sha256Hex(roundTrippedFlat));

        assertProjectedConstants(schemaName, validSchemaSource);

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("DELETE FROM schema_symbol_catalog");
            stmt.execute("DELETE FROM schema_source_audit");
            stmt.execute("DELETE FROM version_catalog");
        }
        assertFalse(indexRepository.existsByHash(casHash));

        String tamperedHash = "f".repeat(64);
        String tamperedInner = "{:meta{#name \"tampered_zero\"#domain \"finance\"#kind #DEFS}:defs{:Bad{#minIncl -0.0}:Float}}";
        String tamperedEnvelope = StvnCasPackager.packageEnvelope("tampered_zero.finance.stvn_d", tamperedHash, tamperedInner);
        casStorage.write(tamperedHash, tamperedEnvelope.getBytes(StandardCharsets.UTF_8));

        var sweeper = new RelationalProjectionSweeper(casStorage, indexRepository, casScanner, tempCasRoot);
        sweeper.run();

        assertTrue(indexRepository.existsByHash(casHash));
        assertProjectedConstants(schemaName, validSchemaSource);
        assertFalse(indexRepository.existsByHash(tamperedHash));

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        try (Stream<Path> qFiles = Files.list(quarantineDir)) {
            List<String> quarantinedNames = qFiles.map(p -> p.getFileName().toString()).toList();
            assertEquals(1, quarantinedNames.size());
            assertTrue(quarantinedNames.getFirst().endsWith(".INVALID_INNER_AST.quarantine"));
        }
    }

    @Test
    @DisplayName("UUZ-REPO-04: Upstream stvnadore-core shared-fixtures E009 parity (53 rows across 4 contracts) and frozen CAS digest stability")
    void testUpstreamCoreSharedFixturesParityAndCasDigestStability() throws Exception {
        String baselineName = "customer_profile.crm.stvn_d";
        String baselineSource = "{:meta{#name \"customer_profile\" #domain \"crm\" #kind #DEFS}:defs{:CustomerId{#unsigned #size 64}:Int :CustomerName{#minSize 1 #maxSize 128}:String}}";
        String baselineFlat = StvnSchemaFlattener.flatten(Map.of(baselineName, baselineSource), baselineName);
        assertEquals("9c5d148fdaa68e5541f8953db7035c6893018fe023e93a171e7952941c2d305b", sha256Hex(baselineFlat));

        Path invalidBoundsDir = fixturesRoot.resolve("syntax/invalid/bounds");
        List<String> invalidFixtureNames = List.of(
            "float_subnormal_underflow_to_zero_32_and_64.stvn",
            "universal_unsigned_zero_explicit_and_implicit_sums.stvn",
            "universal_unsigned_zero_float_modes_and_bounds.stvn",
            "universal_unsigned_zero_int_and_time_epoch_all_radices_astral.stvn"
        );

        int totalE009Count = 0;
        for (String fixtureName : invalidFixtureNames) {
            Path fixturePath = invalidBoundsDir.resolve(fixtureName);
            assertTrue(Files.isRegularFile(fixturePath));
            String source = Files.readString(fixturePath, StandardCharsets.UTF_8);
            StvnCompilationResult<StvnDocument> res = StvnCompiler.compile(source, fixtureName, StvnParserConfig.DEFAULT);
            assertTrue(res.hasErrors());
            for (StvnDiagnostic d : res.diagnostics()) {
                assertEquals("E009", d.canonicalCode().orElse(""));
                assertEquals("ERR_INVALID_NUMERIC_LITERAL", d.symbolicId().orElse(""));
                totalE009Count++;
            }
        }
        assertEquals(53, totalE009Count);

        Path validScalarFixture = fixturesRoot.resolve("syntax/valid/scalars/unsigned_zero_and_subnormal_float_boundaries.stvn");
        String validSource = Files.readString(validScalarFixture, StandardCharsets.UTF_8);
        StvnCompilationResult<StvnDocument> validRes = StvnCompiler.compile(
            validSource,
            validScalarFixture.getFileName().toString(),
            StvnParserConfig.STRICT
        );
        assertFalse(validRes.hasErrors());
        assertFalse(validRes.hasWarnings());
    }

    private static void assertProjectedConstants(String schemaName, String validSchemaSource) throws Exception {
        var defs = StvnCompiler.compile(validSchemaSource, schemaName, StvnParserConfig.DEFAULT)
            .document()
            .orElseThrow()
            .defs();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(
                 "SELECT exact_numeric_text, canonical_value_text FROM schema_symbol_catalog WHERE schema_name = ? AND symbol_fqni = ?"
             )) {
            assertRow(stmt, defs, schemaName, "#ZERO_DEC", "0", "0");
            assertRow(stmt, defs, schemaName, "#ZERO_HEX", "0", "0");
            assertRow(stmt, defs, schemaName, "#ZERO_BIN", "0", "0");
            assertRow(stmt, defs, schemaName, "#ZERO_OCT", "0", "0");
            assertRow(stmt, defs, schemaName, "#ZERO_F32", "0.0", "0.0");
            assertRow(stmt, defs, schemaName, "#ZERO_F64", "0.0", "0.0");
            assertRow(stmt, defs, schemaName, "#ZERO_EXACT_1", "0.0", "0.0");
            assertRow(stmt, defs, schemaName, "#ZERO_EXACT_2", "0.00", "0.00");

            assertEquals(1, new BigDecimal(queryExactText(stmt, schemaName, "#ZERO_EXACT_1")).scale());
            assertEquals(2, new BigDecimal(queryExactText(stmt, schemaName, "#ZERO_EXACT_2")).scale());

            assertRow(stmt, defs, schemaName, "#NEG_MIN_SUB_32", new BigDecimal("-" + StvnVocabulary.FLOAT32_MIN_SUBNORMAL_TEXT).toPlainString(), "-1.401298464324817E-45");
            assertRow(stmt, defs, schemaName, "#POS_MIN_SUB_32", new BigDecimal(StvnVocabulary.FLOAT32_MIN_SUBNORMAL_TEXT).toPlainString(), "1.401298464324817E-45");
            assertRow(stmt, defs, schemaName, "#NEG_MIN_SUB_64", new BigDecimal("-" + StvnVocabulary.FLOAT64_MIN_SUBNORMAL_TEXT).toPlainString(), "-4.9406564584124654E-324");
            assertRow(stmt, defs, schemaName, "#POS_MIN_SUB_64", new BigDecimal(StvnVocabulary.FLOAT64_MIN_SUBNORMAL_TEXT).toPlainString(), "4.9406564584124654E-324");
            String plainExact400 = new BigDecimal("-1.0e-400").toPlainString();
            assertRow(stmt, defs, schemaName, "#NEG_EXACT_400", plainExact400, plainExact400);
        }
    }

    private static void assertRow(
            PreparedStatement stmt,
            org.stvnadore.core.ir.StvnDefsCatalog defs,
            String schemaName,
            String fqni,
            String expectedExactNumeric,
            String expectedBodyToken
    ) throws Exception {
        String expectedCanonical = StvnCompiler.toCanonicalString(defs.findConstant(fqni).orElseThrow().value());
        assertTrue(expectedCanonical.endsWith(":body " + expectedBodyToken + "}"));
        stmt.setString(1, schemaName);
        stmt.setString(2, fqni);
        try (ResultSet rs = stmt.executeQuery()) {
            assertTrue(rs.next());
            assertEquals(expectedExactNumeric, rs.getString("exact_numeric_text"));
            assertEquals(expectedCanonical, rs.getString("canonical_value_text"));
        }
    }

    private static String queryExactText(PreparedStatement stmt, String schemaName, String fqni) throws Exception {
        stmt.setString(1, schemaName);
        stmt.setString(2, fqni);
        try (ResultSet rs = stmt.executeQuery()) {
            assertTrue(rs.next());
            return rs.getString("exact_numeric_text");
        }
    }

    private static void assertZeroCasFilesAndZeroDatabaseRows() throws Exception {
        try (Stream<Path> stream = Files.walk(tempCasRoot)) {
            long casFileCount = stream.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count();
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

    private static String sha256Hex(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }
}
