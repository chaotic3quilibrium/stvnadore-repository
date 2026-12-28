package org.stvnadore.repository.integration;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnSourceOffsets;
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.core.ir.StvnValue.StvnInt;
import org.stvnadore.core.ir.StvnValue.StvnOption;
import org.stvnadore.core.ir.StvnValue.StvnSeq;
import org.stvnadore.core.ir.StvnValue.StvnString;
import org.stvnadore.core.ir.StvnValue.StvnTuple;
import org.stvnadore.core.stdlib.StvnRepoApi;
import org.stvnadore.core.validation.CatalogValidationOutcome;
import org.stvnadore.core.validation.StvnCatalogSchemaValidator;
import org.stvnadore.repository.RepositoryApplication;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.codec.RepoApiWireCodec;
import org.stvnadore.repository.codec.RepoHttpHeaders;
import org.stvnadore.repository.codec.RepoMediaTypes;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.infrastructure.NoOpRegistryAuthAdapter;
import org.stvnadore.repository.protocol.CompileDiagnostic;
import org.stvnadore.repository.protocol.DiagnosticSpan;
import org.stvnadore.repository.protocol.DryRunVerdict;
import org.stvnadore.repository.protocol.RegistryMode;
import org.stvnadore.repository.protocol.RepoErrorEnvelope;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;
import org.stvnadore.repository.protocol.ServerHealth;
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
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Polyglot server conformance suite unpacking {@code shared-fixtures/repository/{valid,projection,rejected,wire}/**}
 * from {@code stvnadore-core:2.1.0-SNAPSHOT:zip:fixtures} and executing every vector directly through the
 * live Javalin + H2 Pure-STVN HTTP ingress pipeline in both Strategy {@code 0x07} ({@code 0x87}) binary
 * and hermetic {@code .stvn} text modes.
 */
class SharedRepositoryFixturesServerConformanceTest {

    private static Path repositoryFixturesRoot = Paths.get("target/test-classes/fixtures/repository");
    private static Path tempCasRoot = Paths.get("target/temp_cas_conformance");
    private static HikariDataSource dataSource = new HikariDataSource();
    private static FileSystemCasStorage casStorage = new FileSystemCasStorage(tempCasRoot);
    private static Javalin app = Javalin.create();
    private static int port;
    private static HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeAll
    static void initAll() throws IOException {
        repositoryFixturesRoot = StvnBinaryTestFixtures.resolveUnpackedFixturesRoot().resolve("repository");
        assertTrue(Files.isDirectory(repositoryFixturesRoot), "Expected unpacked fixtures/repository directory: " + repositoryFixturesRoot);

        tempCasRoot = Files.createTempDirectory("stvn_conformance_cas_");
        casStorage = new FileSystemCasStorage(tempCasRoot);

        String dbName = "stvn_conf_" + UUID.randomUUID().toString().replace("-", "");
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE");
        config.setMaximumPoolSize(5);
        config.setMinimumIdle(1);

        dataSource = new HikariDataSource(config);
        DatabaseInitializer.initialize(dataSource, true);

        var indexRepo = new JdbcIndexRepository(dataSource);
        var engine = new SimpleSchemaRepositoryEngine(
            casStorage,
            indexRepo,
            new ConcurrentHashMapCache(),
            RegistryMode.IMMUTABLE
        );
        app = RepositoryApplication.createJavalinApp(engine, casStorage, NoOpRegistryAuthAdapter.INSTANCE).start(0);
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
    @DisplayName("CONFORM-01: Live HTTP ingress matches shared-fixtures/repository/valid/** contracts 1:1 (including 1-stem normalization & W002 warnings)")
    void testValidFixturesOverLiveHttpIngress() throws Exception {
        Path validDir = repositoryFixturesRoot.resolve("valid");
        List<Path> schemaFiles;
        try (Stream<Path> list = Files.list(validDir)) {
            schemaFiles = list
                .filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().endsWith(".stvn_d"))
                .sorted(Comparator.comparing(Path::toString))
                .toList();
        }
        assertEquals(2, schemaFiles.size(), "Expected orders.commerce.stvn_d and telemetry_single_stem.stvn_d");

        for (Path schemaFile : schemaFiles) {
            resetState();
            String submittedFileName = schemaFile.getFileName().toString();
            String rawSource = Files.readString(schemaFile, StandardCharsets.UTF_8);

            String stem0 = deriveStemSlot0(submittedFileName);
            Path sidecarPath = validDir.resolve(stem0 + ".valid_contract.stvn_i");
            StvnTuple contract = assertInstanceOf(
                StvnTuple.class,
                StvnCompiler.compile(Files.readString(sidecarPath, StandardCharsets.UTF_8), sidecarPath.toString(), StvnParserConfig.DEFAULT)
                    .document().orElseThrow().requirePayload()
            );
            String expectedCanonicalName = assertInstanceOf(StvnString.class, contract.elements().get(0)).value();
            String expectedDomain = assertInstanceOf(StvnString.class, contract.elements().get(1)).value();
            String expectedCasHash = assertInstanceOf(StvnString.class, contract.elements().get(2)).value();
            StvnSeq expectedWarnings = assertInstanceOf(StvnSeq.class, contract.elements().get(3));

            // 1. Dry-run pre-flight in binary 0x87 mode verifies exact warning spans against .valid_contract.stvn_i
            HttpResponse<byte[]> dryRes = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + submittedFileName))
                    .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                    .header(RepoHttpHeaders.ACCEPT, RepoMediaTypes.APPLICATION_STVN_BIN)
                    .header(RepoHttpHeaders.X_STVN_DRY_RUN, "true")
                    .POST(HttpRequest.BodyPublishers.ofString(rawSource))
                    .build(),
                HttpResponse.BodyHandlers.ofByteArray()
            );
            assertEquals(200, dryRes.statusCode());
            DryRunVerdict verdict = RepoApiWireCodec.decodeDryRunVerdictBinary(dryRes.body());
            assertTrue(verdict.wouldCreate());
            assertEquals(expectedCanonicalName, verdict.projectedEntry().schemaName());
            assertEquals(expectedDomain, verdict.projectedEntry().domain());
            assertEquals(expectedCasHash, verdict.projectedEntry().casHash());
            assertDiagnosticsMatchContract(expectedWarnings, verdict.nonBlockingWarnings(), submittedFileName);

            // 2. Live publication in hermetic text mode -> 201 Created
            HttpResponse<String> pubRes = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + submittedFileName))
                    .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                    .header(RepoHttpHeaders.X_STVN_EXPECTED_CAS, expectedCasHash)
                    .POST(HttpRequest.BodyPublishers.ofString(rawSource))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(201, pubRes.statusCode());
            assertEquals(
                String.valueOf(expectedWarnings.elements().size()),
                pubRes.headers().firstValue(RepoHttpHeaders.X_STVN_WARNINGS_COUNT).orElse("")
            );
            SchemaCatalogEntry entry = RepoApiWireCodec.decodeSchemaCatalogEntryText(pubRes.body());
            assertEquals(expectedCanonicalName, entry.schemaName());
            assertEquals(expectedDomain, entry.domain());
            assertEquals(expectedCasHash, entry.casHash());
        }
    }

    @Test
    @DisplayName("CONFORM-02: Modular .stvn_di -> pretty .stvn_d projection fixture publishes over HTTP with 1:1 golden CAS parity")
    void testModularProjectionFixtureOverLiveHttpIngress() throws Exception {
        Path projDir = repositoryFixturesRoot.resolve("projection");
        Path rootModular = projDir.resolve("checkout_root.commerce.stvn_di");
        Path goldenPretty = projDir.resolve("checkout_root.commerce.stvn_d");
        Path validSidecar = projDir.resolve("checkout_root.valid_contract.stvn_i");

        CatalogValidationOutcome.Valid projected = assertInstanceOf(
            CatalogValidationOutcome.Valid.class,
            StvnCatalogSchemaValidator.prepareForPublication(rootModular)
        );
        assertEquals(Files.readString(goldenPretty, StandardCharsets.UTF_8), projected.publishableSource());

        StvnTuple contract = assertInstanceOf(
            StvnTuple.class,
            StvnCompiler.compile(Files.readString(validSidecar, StandardCharsets.UTF_8), validSidecar.toString(), StvnParserConfig.DEFAULT)
                .document().orElseThrow().requirePayload()
        );
        String expectedName = assertInstanceOf(StvnString.class, contract.elements().get(0)).value();
        String expectedCas = assertInstanceOf(StvnString.class, contract.elements().get(2)).value();

        HttpResponse<byte[]> pubRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + projected.canonicalSchemaName()))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.ACCEPT, RepoMediaTypes.APPLICATION_STVN_BIN)
                .header(RepoHttpHeaders.X_STVN_EXPECTED_CAS, expectedCas)
                .POST(HttpRequest.BodyPublishers.ofString(projected.publishableSource()))
                .build(),
            HttpResponse.BodyHandlers.ofByteArray()
        );
        assertEquals(201, pubRes.statusCode());
        SchemaCatalogEntry entry = RepoApiWireCodec.decodeSchemaCatalogEntryBinary(pubRes.body());
        assertEquals(expectedName, entry.schemaName());
        assertEquals(expectedCas, entry.casHash());
    }

    @Test
    @DisplayName("CONFORM-03: All 7 Gate 1/2 rejected vectors fail closed over HTTP 422 with 1:1 coordinate parity in both 0x87 binary and hermetic text modes")
    void testRejectedFixturesOverLiveHttpIngress() throws Exception {
        Path rejectedDir = repositoryFixturesRoot.resolve("rejected");
        List<Path> rejectedFixtures;
        try (Stream<Path> list = Files.list(rejectedDir)) {
            rejectedFixtures = list
                .filter(Files::isRegularFile)
                .filter(p -> !p.getFileName().toString().endsWith(".rejected_contract.stvn_i"))
                .sorted(Comparator.comparing(Path::toString))
                .toList();
        }
        assertEquals(7, rejectedFixtures.size());

        for (Path fixture : rejectedFixtures) {
            String fileName = fixture.getFileName().toString();
            String rawSource = Files.readString(fixture, StandardCharsets.UTF_8);
            String stem0 = deriveStemSlot0(fileName);
            Path contractPath = rejectedDir.resolve(stem0 + ".rejected_contract.stvn_i");

            StvnSeq expectedDiagSeq = assertInstanceOf(
                StvnSeq.class,
                StvnCompiler.compile(Files.readString(contractPath, StandardCharsets.UTF_8), contractPath.toString(), StvnParserConfig.DEFAULT)
                    .document().orElseThrow().requirePayload()
            );

            // 1. Verify HTTP 422 in Strategy 0x07 (0x87) binary mode
            HttpResponse<byte[]> binRes = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + fileName))
                    .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                    .header(RepoHttpHeaders.ACCEPT, RepoMediaTypes.APPLICATION_STVN_BIN)
                    .POST(HttpRequest.BodyPublishers.ofString(rawSource))
                    .build(),
                HttpResponse.BodyHandlers.ofByteArray()
            );
            assertEquals(422, binRes.statusCode(), "Expected HTTP 422 for " + fileName);
            assertEquals((byte) 0x87, binRes.body()[4]);
            RepoErrorEnvelope.ValidationFailed binVf = assertInstanceOf(
                RepoErrorEnvelope.ValidationFailed.class,
                RepoApiWireCodec.decodeErrorEnvelopeBinary(binRes.body())
            );
            assertDiagnosticsMatchContract(expectedDiagSeq, binVf.diagnostics(), fileName);

            // 2. Verify HTTP 422 in hermetic .stvn text mode
            HttpResponse<String> textRes = httpClient.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + fileName))
                    .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                    .header(RepoHttpHeaders.ACCEPT, RepoMediaTypes.APPLICATION_STVN)
                    .POST(HttpRequest.BodyPublishers.ofString(rawSource))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(422, textRes.statusCode());
            RepoErrorEnvelope.ValidationFailed textVf = assertInstanceOf(
                RepoErrorEnvelope.ValidationFailed.class,
                RepoApiWireCodec.decodeErrorEnvelopeText(textRes.body())
            );
            assertDiagnosticsMatchContract(expectedDiagSeq, textVf.diagnostics(), fileName);

            if ("gate2_missing_domain_astral_usv.stvn_d".equals(fileName)) {
                DiagnosticSpan astralSpan = textVf.diagnostics().getFirst().span().orElseThrow();
                StvnSourceOffsets offsets = StvnSourceOffsets.fromSource(rawSource);
                assertEquals(":meta", offsets.substringByCodePoints(astralSpan.startOffset(), astralSpan.endOffset()));
            }
        }

        // Confirm zero CAS shards and zero DB rows across all 7 rejected vectors
        try (Stream<Path> walk = Files.walk(tempCasRoot)) {
            assertEquals(0L, walk.filter(p -> p.toString().endsWith(".stvn_cas.stvn")).count());
        }
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM version_catalog")) {
            assertTrue(rs.next());
            assertEquals(0, rs.getInt(1));
        }
    }

    @Test
    @DisplayName("CONFORM-04: RepoApiWireCodec matches shared-fixtures/repository/wire/** 0x87 binary frames, hermetic .stvn files, and repo_api_v1 digest manifest byte-for-byte")
    void testUpstreamWireFixturesByteForByteParity() throws IOException {
        Path wireDir = repositoryFixturesRoot.resolve("wire");
        String healthText = Files.readString(wireDir.resolve("control_plane_health_0x87.stvn"), StandardCharsets.UTF_8);
        byte[] healthBin = Files.readAllBytes(wireDir.resolve("control_plane_health_0x87.stvn_b"));

        ServerHealth fromText = RepoApiWireCodec.decodeServerHealthText(healthText);
        ServerHealth fromBin = RepoApiWireCodec.decodeServerHealthBinary(healthBin);
        assertEquals(fromText, fromBin);
        assertEquals(healthText, RepoApiWireCodec.encodeServerHealthText(fromText));
        assertArrayEquals(healthBin, RepoApiWireCodec.encodeServerHealthBinary(fromBin));

        String errText = Files.readString(wireDir.resolve("control_plane_error_envelope_0x87.stvn"), StandardCharsets.UTF_8);
        byte[] errBin = Files.readAllBytes(wireDir.resolve("control_plane_error_envelope_0x87.stvn_b"));

        RepoErrorEnvelope envFromText = RepoApiWireCodec.decodeErrorEnvelopeText(errText);
        RepoErrorEnvelope envFromBin = RepoApiWireCodec.decodeErrorEnvelopeBinary(errBin);
        assertEquals(envFromText, envFromBin);
        assertEquals(errText, RepoApiWireCodec.encodeErrorEnvelopeText(envFromText));
        assertArrayEquals(errBin, RepoApiWireCodec.encodeErrorEnvelopeBinary(envFromBin));

        Path manifestPath = wireDir.resolve("repo_api_v1_digests.manifest.stvn_i");
        StvnTuple manifest = assertInstanceOf(
            StvnTuple.class,
            StvnCompiler.compile(Files.readString(manifestPath, StandardCharsets.UTF_8), manifestPath.toString(), StvnParserConfig.DEFAULT)
                .document().orElseThrow().requirePayload()
        );
        String manifestRepoApiCas = assertInstanceOf(StvnString.class, manifest.elements().get(0)).value();
        assertEquals(StvnRepoApi.repoApiCasHash(), manifestRepoApiCas);
    }

    private static void assertDiagnosticsMatchContract(
            StvnSeq expectedSeq,
            List<CompileDiagnostic> actualList,
            String label
    ) {
        assertEquals(expectedSeq.elements().size(), actualList.size(), "Diagnostic count mismatch for " + label);
        for (int i = 0; i < actualList.size(); i++) {
            StvnTuple exp = assertInstanceOf(StvnTuple.class, expectedSeq.elements().get(i));
            CompileDiagnostic act = actualList.get(i);

            String expMsg = assertInstanceOf(StvnString.class, exp.elements().get(0)).value();
            StvnOption expSpanOpt = assertInstanceOf(StvnOption.class, exp.elements().get(1));
            Optional<String> expCode = extractOptionalString(exp.elements().get(2));
            Optional<String> expSym = extractOptionalString(exp.elements().get(3));

            assertEquals(expMsg, act.message(), "Diagnostic message mismatch at #" + i + " for " + label);
            assertEquals(expCode, act.canonicalCode(), "Canonical code mismatch at #" + i + " for " + label);
            assertEquals(expSym, act.symbolicId(), "Symbolic ID mismatch at #" + i + " for " + label);

            if (expSpanOpt.value().isEmpty()) {
                assertTrue(act.span().isEmpty(), "Expected #None span at #" + i + " for " + label);
            } else {
                StvnTuple spanTuple = assertInstanceOf(StvnTuple.class, expSpanOpt.value().get());
                int expLine = assertInstanceOf(StvnInt.class, spanTuple.elements().get(0)).value().intValueExact();
                int expCol = assertInstanceOf(StvnInt.class, spanTuple.elements().get(1)).value().intValueExact();
                int expStart = assertInstanceOf(StvnInt.class, spanTuple.elements().get(2)).value().intValueExact();
                int expEnd = assertInstanceOf(StvnInt.class, spanTuple.elements().get(3)).value().intValueExact();
                assertEquals(
                    Optional.of(new DiagnosticSpan(expLine, expCol, expStart, expEnd)),
                    act.span(),
                    "DiagnosticSpan mismatch at #" + i + " for " + label
                );
            }
        }
    }

    private static Optional<String> extractOptionalString(StvnValue value) {
        StvnOption opt = assertInstanceOf(StvnOption.class, value);
        return opt.value().map(v -> assertInstanceOf(StvnString.class, v).value());
    }

    private static String deriveStemSlot0(String fileName) {
        int dot = fileName.indexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }
}
