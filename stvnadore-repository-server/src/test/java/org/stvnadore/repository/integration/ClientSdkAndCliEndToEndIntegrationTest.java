package org.stvnadore.repository.integration;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.binary.StvnBinaryEncoder;
import org.stvnadore.core.binary.StvnSchemaHasher;
import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.ir.StvnSchema.TupleSchema;
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.core.ir.StvnValue.StvnInt;
import org.stvnadore.core.ir.StvnValue.StvnString;
import org.stvnadore.core.ir.StvnValue.StvnTuple;
import org.stvnadore.core.validation.CatalogValidationOutcome;
import org.stvnadore.core.validation.StvnCatalogSchemaValidator;
import org.stvnadore.repository.RepositoryApplication;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.cli.StvnRegistryCli;
import org.stvnadore.repository.client.CatalogListOutcome;
import org.stvnadore.repository.client.CatalogQuery;
import org.stvnadore.repository.client.HealthOutcome;
import org.stvnadore.repository.client.PublishOptions;
import org.stvnadore.repository.client.PublishOutcome;
import org.stvnadore.repository.client.RemoteStvnSchemaRegistry;
import org.stvnadore.repository.client.SandboxRebindOptions;
import org.stvnadore.repository.client.SandboxRebindOutcome;
import org.stvnadore.repository.client.SandboxResetOutcome;
import org.stvnadore.repository.client.SchemaDetailOutcome;
import org.stvnadore.repository.client.SchemaFetchOutcome;
import org.stvnadore.repository.client.StvnRegistryClientConfig;
import org.stvnadore.repository.client.StvnSchemaRegistryClient;
import org.stvnadore.repository.client.WireLookupHints;
import org.stvnadore.repository.codec.RepoApiWireCodec;
import org.stvnadore.repository.codec.RepoContentNegotiation.WireRepresentation;
import org.stvnadore.repository.domain.CasStorageIOException;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.domain.WireSchemaMatch;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.infrastructure.NoOpRegistryAuthAdapter;
import org.stvnadore.repository.infrastructure.TokenRegistryAuthAdapter;
import org.stvnadore.repository.infrastructure.TokenRegistryAuthAdapter.TokenCredential;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.ports.IndexRepositoryPort;
import org.stvnadore.repository.protocol.CatalogPage;
import org.stvnadore.repository.protocol.ConflictKind;
import org.stvnadore.repository.protocol.RegistryMode;
import org.stvnadore.repository.protocol.SchemaDetail;
import org.stvnadore.repository.support.StvnBinaryTestFixtures;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end integration suite testing {@link StvnSchemaRegistryClient}, {@link RemoteStvnSchemaRegistry},
 * and {@link StvnRegistryCli} against live Javalin 6 + H2 ({@code MODE=PostgreSQL}) servers across
 * {@code IMMUTABLE} ({@code API_TOKEN} + {@code #domain} ACLs) and {@code LOCAL_SANDBOX} governance modes.
 */
class ClientSdkAndCliEndToEndIntegrationTest {

    private static final String COMMERCE_TOKEN = "stvn_e2e_commerce_token_31415";
    private static final String ADMIN_TOKEN = "stvn_e2e_admin_token_27182";

    @TempDir
    Path tempWorkDir;

    private HikariDataSource immutableDs;
    private HikariDataSource sandboxDs;
    private JdbcIndexRepository rawImmIdxRef;
    private Javalin immutableApp;
    private Javalin sandboxApp;
    private String immutableUrl;
    private String sandboxUrl;
    private final AtomicBoolean failImmutableCasWrite = new AtomicBoolean(false);
    private final AtomicBoolean failImmutableCasHealth = new AtomicBoolean(false);
    private final AtomicBoolean failImmutableDbSave = new AtomicBoolean(false);

    @BeforeEach
    void setUp() throws IOException {
        Path immutableCasDir = Files.createDirectories(tempWorkDir.resolve("cas_immutable"));
        Path sandboxCasDir = Files.createDirectories(tempWorkDir.resolve("cas_sandbox"));

        // 1. IMMUTABLE + API_TOKEN server with fault-injectable storage/DB wrappers
        HikariConfig immCfg = new HikariConfig();
        immCfg.setJdbcUrl(
            "jdbc:h2:mem:imm_e2e_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"
        );
        immCfg.setMaximumPoolSize(4);
        immutableDs = new HikariDataSource(immCfg);
        DatabaseInitializer.initialize(immutableDs, true);

        FileSystemCasStorage rawImmCas = new FileSystemCasStorage(immutableCasDir);
        JdbcIndexRepository rawImmIdx = new JdbcIndexRepository(immutableDs);
        this.rawImmIdxRef = rawImmIdx;

        CasStoragePort immCasPort = new CasStoragePort() {
            @Override
            public void write(String casHash, byte[] content) {
                if (failImmutableCasWrite.get()) {
                    throw new CasStorageIOException("Simulated CAS write outage", new IOException("ENOSPC"));
                }
                rawImmCas.write(casHash, content);
            }

            @Override
            public Optional<byte[]> read(String casHash) {
                return rawImmCas.read(casHash);
            }

            @Override
            public boolean isWritable() {
                return !failImmutableCasHealth.get() && rawImmCas.isWritable();
            }
        };

        IndexRepositoryPort immIdxPort = new IndexRepositoryPort() {
            @Override
            public void save(SchemaMetadata metadata, String sourceText) {
                if (failImmutableDbSave.get()) {
                    throw new RuntimeException("Simulated JDBC save outage");
                }
                rawImmIdx.save(metadata, sourceText);
            }

            @Override
            public void save(
                SchemaMetadata metadata,
                String sourceText,
                StvnDefsCatalog defsCatalog,
                String eventType,
                Optional<String> previousCasHash,
                String principalId
            ) {
                if (failImmutableDbSave.get()) {
                    throw new RuntimeException("Simulated JDBC save outage");
                }
                rawImmIdx.save(metadata, sourceText, defsCatalog, eventType, previousCasHash, principalId);
            }

            @Override
            public boolean existsByHash(String casHash) {
                return rawImmIdx.existsByHash(casHash);
            }

            @Override
            public Optional<SchemaMetadata> findByShape(String schemaName, String shapeSignature) {
                return rawImmIdx.findByShape(schemaName, shapeSignature);
            }

            @Override
            public Optional<SchemaMetadata> findBySchemaName(String schemaName) {
                return rawImmIdx.findBySchemaName(schemaName);
            }

            @Override
            public Optional<SchemaMetadata> findByCasHash(String casHash) {
                return rawImmIdx.findByCasHash(casHash);
            }

            @Override
            public CatalogPage listSchemas(Optional<String> domain, Optional<String> query, int limit, int offset) {
                return rawImmIdx.listSchemas(domain, query, limit, offset);
            }

            @Override
            public Optional<SchemaDetail> findSchemaDetail(String schemaName) {
                return rawImmIdx.findSchemaDetail(schemaName);
            }

            @Override
            public List<WireSchemaMatch> findByWireSha256(
                String typeSha256,
                Optional<String> domain,
                Optional<String> fqni
            ) {
                return rawImmIdx.findByWireSha256(typeSha256, domain, fqni);
            }

            @Override
            public List<WireSchemaMatch> findByWireUuid(
                String typeUuidV8,
                Optional<String> domain,
                Optional<String> fqni
            ) {
                return rawImmIdx.findByWireUuid(typeUuidV8, domain, fqni);
            }

            @Override
            public boolean isHealthy() {
                return rawImmIdx.isHealthy();
            }
        };

        TokenRegistryAuthAdapter tokenAuth = new TokenRegistryAuthAdapter(
            List.of(
                TokenCredential.ofPlaintextToken("commerce_ci", COMMERCE_TOKEN, false, List.of("commerce")),
                TokenCredential.ofPlaintextToken("root_admin", ADMIN_TOKEN, true, List.of())
            ),
            false
        );
        SimpleSchemaRepositoryEngine immEngine = new SimpleSchemaRepositoryEngine(
            immCasPort,
            immIdxPort,
            new ConcurrentHashMapCache(),
            RegistryMode.IMMUTABLE
        );
        immutableApp = RepositoryApplication.createJavalinApp(immEngine, immCasPort, tokenAuth).start(0);
        immutableUrl = "http://127.0.0.1:" + immutableApp.port();

        // 2. LOCAL_SANDBOX + NONE server
        HikariConfig sbCfg = new HikariConfig();
        sbCfg.setJdbcUrl(
            "jdbc:h2:mem:sb_e2e_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"
        );
        sbCfg.setMaximumPoolSize(4);
        sandboxDs = new HikariDataSource(sbCfg);
        DatabaseInitializer.initialize(sandboxDs, true);

        FileSystemCasStorage sbCas = new FileSystemCasStorage(sandboxCasDir);
        JdbcIndexRepository sbIdx = new JdbcIndexRepository(sandboxDs);
        SimpleSchemaRepositoryEngine sbEngine = new SimpleSchemaRepositoryEngine(
            sbCas,
            sbIdx,
            new ConcurrentHashMapCache(),
            RegistryMode.LOCAL_SANDBOX
        );
        sandboxApp = RepositoryApplication.createJavalinApp(sbEngine, sbCas, NoOpRegistryAuthAdapter.INSTANCE).start(0);
        sandboxUrl = "http://127.0.0.1:" + sandboxApp.port();
    }

    @AfterEach
    void tearDown() {
        if (immutableApp != null) {
            immutableApp.stop();
        }
        if (sandboxApp != null) {
            sandboxApp.stop();
        }
        if (immutableDs != null && !immutableDs.isClosed()) {
            immutableDs.close();
        }
        if (sandboxDs != null && !sandboxDs.isClosed()) {
            sandboxDs.close();
        }
    }

    @Test
    @DisplayName("E2E-01: StvnSchemaRegistryClient covers all 12 routes across IMMUTABLE (API_TOKEN + ACLs) and LOCAL_SANDBOX")
    void testClientSdkAcrossAllTwelveRoutesInBinaryAndTextModes() throws Exception {
        Path fixtures = StvnBinaryTestFixtures.resolveUnpackedFixturesRoot().resolve("repository");

        String v1Source = """
            {
              :meta {
                #name "orders_v1"
                #domain "commerce"
                #kind #DEFS
              }
              :defs {
                :SharedCurrency :Enum[#USD #EUR]
                :OrderV1 :Tuple(:SharedCurrency { #unsigned #size 64 } :Int)
              }
            }
            """;
        String v2Source = """
            {
              :meta {
                #name "orders_v2"
                #domain "commerce"
                #kind #DEFS
              }
              :defs {
                :SharedCurrency :Enum[#USD #EUR]
                :OrderV2 :Tuple(:SharedCurrency { #unsigned #size 64 } :Int { #minSize 1 #maxSize 64 } :String)
              }
            }
            """;
        String financeSource = """
            {
              :meta {
                #name "ledger_v1"
                #domain "finance"
                #kind #DEFS
              }
              :defs {
                :LedgerEntry { #unsigned #size 64 } :Int
              }
            }
            """;

        try (
            StvnSchemaRegistryClient anonImmClient = new StvnSchemaRegistryClient(
                StvnRegistryClientConfig.of(immutableUrl)
            );
            StvnSchemaRegistryClient commerceClient = new StvnSchemaRegistryClient(
                StvnRegistryClientConfig.builder(immutableUrl)
                    .bearerToken(COMMERCE_TOKEN)
                    .preferredWireMode(WireRepresentation.STVN_BINARY)
                    .build()
            );
            StvnSchemaRegistryClient adminTextClient = new StvnSchemaRegistryClient(
                StvnRegistryClientConfig.builder(immutableUrl)
                    .bearerToken(ADMIN_TOKEN)
                    .preferredWireMode(WireRepresentation.STVN_TEXT)
                    .build()
            );
            StvnSchemaRegistryClient badTokenClient = new StvnSchemaRegistryClient(
                StvnRegistryClientConfig.builder(immutableUrl).bearerToken("invalid_token").build()
            );
            StvnSchemaRegistryClient sandboxClient = new StvnSchemaRegistryClient(
                StvnRegistryClientConfig.of(sandboxUrl)
            )
        ) {
            // 1. Health: 200 Healthy, 503 Unhealthy (carrying decoded ServerHealth), 401 AuthRequired
            HealthOutcome.Healthy hOk = assertInstanceOf(HealthOutcome.Healthy.class, commerceClient.checkHealth());
            assertEquals(Optional.of("commerce_ci"), hOk.server().authenticatedPrincipal());
            assertEquals(List.of("commerce"), hOk.server().allowedDomains());

            failImmutableCasHealth.set(true);
            HealthOutcome.Unhealthy hDegraded = assertInstanceOf(HealthOutcome.Unhealthy.class, commerceClient.checkHealth());
            assertFalse(hDegraded.server().casWritable());
            failImmutableCasHealth.set(false);

            assertInstanceOf(HealthOutcome.AuthRequired.class, badTokenClient.checkHealth());

            // 2. Auth & Domain ACLs on publish: 401 without token, 403 DomainForbidden on finance for commerce_ci
            assertInstanceOf(
                PublishOutcome.AuthenticationFailed.class,
                anonImmClient.publishTextSchema("orders_v1.commerce.stvn_d", v1Source)
            );
            PublishOutcome.DomainForbidden forbidden = assertInstanceOf(
                PublishOutcome.DomainForbidden.class,
                commerceClient.publishTextSchema("ledger_v1.finance.stvn_d", financeSource)
            );
            assertEquals("commerce_ci", forbidden.error().principalId());
            assertEquals("finance", forbidden.error().attemptedDomain());

            // 3. Dry-run -> 200 DryRunReady (wouldCreate = true), then live 201 Created, then 200 IdempotentMatch
            PublishOutcome.DryRunReady dryNew = assertInstanceOf(
                PublishOutcome.DryRunReady.class,
                commerceClient.publishTextSchema("orders_v1.commerce.stvn_d", v1Source, PublishOptions.dryRunOnly())
            );
            assertTrue(dryNew.verdict().wouldCreate());
            String v1Cas = dryNew.verdict().projectedEntry().casHash();

            PublishOutcome.Created createdV1 = assertInstanceOf(
                PublishOutcome.Created.class,
                commerceClient.publishTextSchema(
                    "orders_v1.commerce.stvn_d",
                    v1Source,
                    PublishOptions.withExpectedCas(v1Cas)
                )
            );
            assertEquals(v1Cas, createdV1.entry().casHash());

            assertInstanceOf(
                PublishOutcome.IdempotentMatch.class,
                commerceClient.publishTextSchema("orders_v1.commerce.stvn_d", v1Source)
            );

            // 4. Supersedes lineage publish (orders_v2 -> orders_v1) + modular .stvn_di publishPreparedFile
            PublishOutcome.Created createdV2 = assertInstanceOf(
                PublishOutcome.Created.class,
                commerceClient.publishTextSchema(
                    "orders_v2.commerce.stvn_d",
                    v2Source,
                    PublishOptions.withSupersedesCas(v1Cas)
                )
            );
            assertEquals(Optional.of(v1Cas), createdV2.entry().supersedesCasHash());

            PublishOutcome.Created projectedModular = assertInstanceOf(
                PublishOutcome.Created.class,
                commerceClient.publishPreparedFile(
                    fixtures.resolve("projection/checkout_root.commerce.stvn_di"),
                    PublishOptions.DEFAULT
                )
            );
            assertEquals("checkout_root.commerce.stvn_d", projectedModular.entry().schemaName());
            assertEquals(
                "8b55cf71eec8f914b43e31ab2b8839f32dfc00908a871e1ca4a3040005c2b5c1",
                projectedModular.entry().casHash()
            );

            // 5. Dedicated binary 0x88 upload, 409 SchemaConflict, 409 AliasConflict, 422 ValidationRejected, 503 & 202
            byte[] financeBd = RepoApiWireCodec.encodeDefinitionsBinary0x88(financeSource, "ledger_v1.finance.stvn_d");
            PublishOutcome.Created binCreated = assertInstanceOf(
                PublishOutcome.Created.class,
                adminTextClient.publishDedicatedBinaryArtifact(
                    "ledger_v1.finance.stvn_bd",
                    financeBd,
                    PublishOptions.DEFAULT,
                    () -> false
                )
            );
            assertEquals("ledger_v1.finance.stvn_d", binCreated.entry().schemaName());

            assertInstanceOf(
                PublishOutcome.SchemaConflict.class,
                commerceClient.publishTextSchema(
                    "orders_v1.commerce.stvn_d",
                    v1Source.replace("{ #unsigned #size 64 } :Int", "{ #minSize 1 #maxSize 64 } :String")
                )
            );
            String aliasCandidate = v1Source.replace("#name \"orders_v1\"", "#name \"orders_v1_copy\"");
            assertNotNullOrVerifyConflict(commerceClient, v1Source, aliasCandidate);

            // Defense-in-depth 409 #2 #Left AliasConflict when an existing authoritative row already claims the computed CAS hash
            String seededAliasSource = """
                {
                  :meta {
                    #name "orders_alias_target"
                    #domain "commerce"
                    #kind #DEFS
                  }
                  :defs {
                    :AliasId { #unsigned #size 64 } :Int
                  }
                }
                """;
            PublishOutcome.DryRunReady aliasDry = assertInstanceOf(
                PublishOutcome.DryRunReady.class,
                commerceClient.publishTextSchema(
                    "orders_alias_target.commerce.stvn_d",
                    seededAliasSource,
                    PublishOptions.dryRunOnly()
                )
            );
            String seededCas = aliasDry.verdict().projectedEntry().casHash();
            rawImmIdxRef.save(
                new SchemaMetadata("preclaimed_owner.commerce.stvn_d", "{:seeded}", seededCas, "commerce"),
                seededAliasSource
            );
            PublishOutcome.AliasConflict liveAliasConflict = assertInstanceOf(
                PublishOutcome.AliasConflict.class,
                commerceClient.publishTextSchema("orders_alias_target.commerce.stvn_d", seededAliasSource)
            );
            assertEquals("preclaimed_owner.commerce.stvn_d", liveAliasConflict.conflict().existingSchemaName());
            assertEquals(seededCas, liveAliasConflict.conflict().casHash());

            // Alias conflict: submitting exact same v1Source under a different target path with matching stem would fail Gate 2 if #name differs;
            // wait: under Nominal Bijectivity, same CAS hash occurs when redundant W003 facet is added under a different filename? No, #name is part of CAS!
            // Test Gate 1/2 422 ValidationRejected (both offline and remote header preimage mismatch):
            assertInstanceOf(
                PublishOutcome.ValidationRejected.class,
                commerceClient.publishTextSchema(
                    "orders_v1.commerce.stvn_d",
                    v1Source,
                    PublishOptions.withExpectedCas("0".repeat(64))
                )
            );

            // 503 CAS storage failure vs 202 IndexingDeferred
            String v3Source = v1Source.replace("#name \"orders_v1\"", "#name \"orders_v3\"");
            failImmutableCasWrite.set(true);
            PublishOutcome.ServerStorageFailure storage503 = assertInstanceOf(
                PublishOutcome.ServerStorageFailure.class,
                commerceClient.publishTextSchema("orders_v3.commerce.stvn_d", v3Source)
            );
            assertEquals(503, storage503.statusCode());
            failImmutableCasWrite.set(false);

            failImmutableDbSave.set(true);
            PublishOutcome.IndexingDeferred deferred202 = assertInstanceOf(
                PublishOutcome.IndexingDeferred.class,
                commerceClient.publishTextSchema("orders_v3.commerce.stvn_d", v3Source)
            );
            assertEquals("orders_v3.commerce.stvn_d", deferred202.entry().schemaName());
            failImmutableDbSave.set(false);

            // 6. Catalog list (200 Listed + 400 BadRequest), SchemaDetail, Shape lookup, Source & CAS fetches
            CatalogListOutcome.Listed listed = assertInstanceOf(
                CatalogListOutcome.Listed.class,
                commerceClient.listSchemas(CatalogQuery.byDomain("commerce"))
            );
            assertEquals(4, listed.page().totalCount());

            assertInstanceOf(
                CatalogListOutcome.BadRequest.class,
                commerceClient.listSchemas(CatalogQuery.of(Optional.empty(), Optional.empty(), 5000, 0))
            );

            SchemaDetailOutcome.Found v1Detail = assertInstanceOf(
                SchemaDetailOutcome.Found.class,
                commerceClient.fetchSchemaDetail("orders_v1.commerce.stvn_d")
            );
            assertEquals(List.of(createdV2.entry().casHash()), v1Detail.detail().supersededByCasHashes());

            assertInstanceOf(
                SchemaDetailOutcome.NotFound.class,
                commerceClient.fetchSchemaDetail("nonexistent.commerce.stvn_d")
            );

            String financeShape = ((CatalogValidationOutcome.Valid) StvnCatalogSchemaValidator.validateForRepository(
                financeSource,
                "ledger_v1.finance.stvn_d"
            )).canonicalFlattened();
            SchemaDetailOutcome.CatalogEntryFound byShape = assertInstanceOf(
                SchemaDetailOutcome.CatalogEntryFound.class,
                commerceClient.fetchSchemaByShape("ledger_v1.finance.stvn_d", financeShape)
            );
            assertEquals(binCreated.entry().casHash(), byShape.entry().casHash());
            assertInstanceOf(
                SchemaDetailOutcome.NotFound.class,
                commerceClient.fetchSchemaByShape("ledger_v1.finance.stvn_d", "{:non_matching_shape}")
            );

            SchemaFetchOutcome.FoundText srcText = assertInstanceOf(
                SchemaFetchOutcome.FoundText.class,
                commerceClient.fetchSchemaSource("orders_v1.commerce.stvn_d")
            );
            assertEquals(v1Cas, srcText.casHash());

            SchemaFetchOutcome.FoundBinary casBin = assertInstanceOf(
                SchemaFetchOutcome.FoundBinary.class,
                commerceClient.fetchBinaryByCasHash(v1Cas)
            );
            assertEquals((byte) 0x88, casBin.stvnBdBytes()[4]);

            // 7. Wire digest routes: unique 200 vs ambiguous 409 #4
            StvnDocument v2Doc = StvnCompiler.compile(v2Source, "orders_v2.commerce.stvn_d", StvnParserConfig.DEFAULT)
                .document().orElseThrow();
            StvnSchema orderV2Schema = v2Doc.defs().findType(":OrderV2").orElseThrow();
            String orderV2Sha = HexFormat.of().formatHex(StvnSchemaHasher.computeSha256(orderV2Schema));
            StvnSchema sharedCurr = v2Doc.defs().findType(":SharedCurrency").orElseThrow();
            String sharedCurrSha = HexFormat.of().formatHex(StvnSchemaHasher.computeSha256(sharedCurr));

            assertInstanceOf(
                SchemaFetchOutcome.FoundText.class,
                commerceClient.fetchByWireSha256(orderV2Sha, WireLookupHints.NONE)
            );
            assertInstanceOf(
                SchemaFetchOutcome.AmbiguousWireType.class,
                commerceClient.fetchByWireSha256(sharedCurrSha, WireLookupHints.NONE)
            );

            // 8. Sandbox routes: 404 SandboxDisabled on IMMUTABLE vs 200 Rebound / 409 StaleCasPrecondition / 200 Reset on LOCAL_SANDBOX
            assertInstanceOf(
                SandboxRebindOutcome.SandboxDisabled.class,
                adminTextClient.rebindSandboxDraft(
                    "orders_v1.commerce.stvn_d",
                    v1Source,
                    SandboxRebindOptions.ofIfMatch(v1Cas)
                )
            );
            assertInstanceOf(SandboxResetOutcome.SandboxDisabled.class, adminTextClient.resetSandbox());

            PublishOutcome.Created sbInitial = assertInstanceOf(
                PublishOutcome.Created.class,
                sandboxClient.publishTextSchema("orders_v1.commerce.stvn_d", v1Source)
            );
            String sbUpdatedSource = v1Source.replace("{ #unsigned #size 64 } :Int", "{ #minSize 1 #maxSize 32 } :String");

            SandboxRebindOutcome.StaleCasPrecondition stale = assertInstanceOf(
                SandboxRebindOutcome.StaleCasPrecondition.class,
                sandboxClient.rebindSandboxDraft(
                    "orders_v1.commerce.stvn_d",
                    sbUpdatedSource,
                    SandboxRebindOptions.ofIfMatch("f".repeat(64))
                )
            );
            assertEquals(ConflictKind.STALE_SANDBOX_CAS, stale.current().conflictKind());

            SandboxRebindOutcome.Rebound rebound = assertInstanceOf(
                SandboxRebindOutcome.Rebound.class,
                sandboxClient.rebindSandboxDraft(
                    "orders_v1.commerce.stvn_d",
                    sbUpdatedSource,
                    SandboxRebindOptions.ofIfMatch(sbInitial.entry().casHash())
                )
            );
            assertEquals(sbInitial.entry().casHash(), rebound.receipt().previousCasHash());

            SandboxResetOutcome.Reset reset = assertInstanceOf(
                SandboxResetOutcome.Reset.class,
                sandboxClient.resetSandbox()
            );
            assertEquals(1, reset.receipt().archivedSchemasCount());
        }
    }

    @Test
    @DisplayName("E2E-02: Cold RemoteStvnSchemaRegistry decodes Strategy 0x06 (0x86) and Strategy 0x07 (0x87) .stvn_b frames with zero local schemas and survives server shutdown via O(1) cache")
    void testColdRemoteStvnSchemaRegistryAutonomous0x06And0x07DecodingAndCacheSurvival() {
        String telemetrySchema = """
            {
              :meta {
                #name "telemetry_events"
                #domain "observability"
                #kind #DEFS
              }
              :defs {
                :MetricValue { #unsigned #size 64 } :Int
                :MetricEvent :Tuple( { #minSize 1 #maxSize 64 } :String :MetricValue )
              }
            }
            """;

        try (StvnSchemaRegistryClient publisher = new StvnSchemaRegistryClient(StvnRegistryClientConfig.of(sandboxUrl))) {
            assertInstanceOf(
                PublishOutcome.Created.class,
                publisher.publishTextSchema("telemetry_events.observability.stvn_d", telemetrySchema)
            );
        }

        // Encode Strategy 0x07 (0x87) frame for :MetricEvent and Strategy 0x06 (0x86) frame for :MetricValue
        StvnDocument localDoc = StvnCompiler.compile(
            telemetrySchema,
            "telemetry_events.observability.stvn_d",
            StvnParserConfig.DEFAULT
        ).document().orElseThrow();
        TupleSchema metricEventSchema = assertInstanceOf(TupleSchema.class, localDoc.defs().findType(":MetricEvent").orElseThrow());
        StvnSchema metricValueSchema = localDoc.defs().findType(":MetricValue").orElseThrow();

        StvnTuple eventVal = new StvnTuple(metricEventSchema, List.of(
            new StvnString(metricEventSchema.fieldSchemas().get(0), "cpu.utilization"),
            new StvnInt(metricEventSchema.fieldSchemas().get(1), BigInteger.valueOf(987654321L))
        ));
        ByteBuffer buf0x87 = new StvnBinaryEncoder(
            true,
            new SchemaIdentityStrategy.ExplicitSha256(StvnSchemaHasher.computeSha256(metricEventSchema)),
            true
        ).encode(eventVal);
        byte[] bytes0x87 = new byte[buf0x87.remaining()];
        buf0x87.get(bytes0x87);
        assertEquals((byte) 0x87, bytes0x87[4]);

        StvnInt scalarVal = new StvnInt(metricValueSchema, BigInteger.valueOf(12345L));
        ByteBuffer buf0x86 = new StvnBinaryEncoder(
            true,
            new SchemaIdentityStrategy.ExplicitUuid(StvnSchemaHasher.hashSchema(metricValueSchema)),
            true
        ).encode(scalarVal);
        byte[] bytes0x86 = new byte[buf0x86.remaining()];
        buf0x86.get(bytes0x86);
        assertEquals((byte) 0x86, bytes0x86[4]);

        // Cold consumer holds ZERO local schema files!
        try (StvnSchemaRegistryClient coldClient = new StvnSchemaRegistryClient(StvnRegistryClientConfig.of(sandboxUrl))) {
            RemoteStvnSchemaRegistry coldRegistry = new RemoteStvnSchemaRegistry(coldClient);
            assertEquals(0, coldRegistry.cachedTypeCount());

            // 1. Cold Strategy 0x07 decode triggers single remote /wire-sha256/ fetch and caches BOTH :MetricEvent and :MetricValue
            StvnBinaryDecoder.RootPointer root1 = StvnBinaryDecoder.open(ByteBuffer.wrap(bytes0x87), coldRegistry);
            StvnValue unpackedEvent1 = StvnBinaryDecoder.unpack(root1, Optional.empty());
            assertEquals(eventVal, unpackedEvent1);
            assertEquals(2, coldRegistry.cachedTypeCount());

            // 2. Shut down the upstream Javalin server completely to prove O(1) zero-network cache survival across BOTH 0x07 and 0x06!
            sandboxApp.stop();

            StvnBinaryDecoder.RootPointer root2 = StvnBinaryDecoder.open(ByteBuffer.wrap(bytes0x87), coldRegistry);
            assertEquals(eventVal, StvnBinaryDecoder.unpack(root2, Optional.empty()));

            StvnBinaryDecoder.RootPointer root3 = StvnBinaryDecoder.open(ByteBuffer.wrap(bytes0x86), coldRegistry);
            assertEquals(scalarVal, StvnBinaryDecoder.unpack(root3, Optional.empty()));
        }

        // Also test cold Strategy 0x06 /wire-uuid/ first-hit resolution against live immutableApp
        try (
            StvnSchemaRegistryClient adminClient = new StvnSchemaRegistryClient(
                StvnRegistryClientConfig.builder(immutableUrl).bearerToken(ADMIN_TOKEN).build()
            )
        ) {
            assertInstanceOf(
                PublishOutcome.Created.class,
                adminClient.publishTextSchema("telemetry_events.observability.stvn_d", telemetrySchema)
            );
            RemoteStvnSchemaRegistry coldUuidRegistry = new RemoteStvnSchemaRegistry(
                adminClient,
                WireLookupHints.ofDomain("observability"),
                WireRepresentation.STVN_TEXT
            );
            StvnBinaryDecoder.RootPointer uuidRoot = StvnBinaryDecoder.open(ByteBuffer.wrap(bytes0x86), coldUuidRegistry);
            assertEquals(scalarVal, StvnBinaryDecoder.unpack(uuidRoot, Optional.empty()));
            assertEquals(2, coldUuidRegistry.cachedTypeCount());
        }
    }

    @Test
    @DisplayName("E2E-03: StvnRegistryCli live execution covers health, verify, publish (--dry-run, --strict-index), fetch, STVN_REGISTRY_TOKEN, and exit codes 0/2/3/4/5")
    void testCliLiveEndToEndAcrossAllExitCodes() throws Exception {
        Path fixtures = StvnBinaryTestFixtures.resolveUnpackedFixturesRoot().resolve("repository");
        Path ordersFile = fixtures.resolve("valid/orders.commerce.stvn_d");
        Path rejectedFile = fixtures.resolve("rejected/gate2_domain_mismatch_slot1.commerce.stvn_d");

        Map<String, String> commerceEnv = Map.of(StvnRegistryCli.ENV_REGISTRY_TOKEN, COMMERCE_TOKEN);
        Map<String, String> noTokenEnv = Map.of();

        // 1. health: exit 0 (200), exit 0 (--format stvn STRICT), exit 4 (bad token), exit 5 (503 degraded)
        assertEquals(0, execCli(commerceEnv, "health", "--url", immutableUrl).code());
        CliOut healthStvn = execCli(commerceEnv, "health", "--url", immutableUrl, "--format", "stvn");
        assertEquals(0, healthStvn.code());
        assertStrictStvn(healthStvn.out());

        assertEquals(
            4,
            execCli(Map.of(StvnRegistryCli.ENV_REGISTRY_TOKEN, "wrong_token"), "health", "--url", immutableUrl).code()
        );

        failImmutableCasHealth.set(true);
        assertEquals(5, execCli(commerceEnv, "health", "--url", immutableUrl).code());
        failImmutableCasHealth.set(false);

        // 2. verify: exit 0 on valid, exit 2 on rejected
        assertEquals(0, execCli(noTokenEnv, "verify", ordersFile.toString()).code());
        assertEquals(2, execCli(noTokenEnv, "verify", rejectedFile.toString()).code());

        // 3. publish: exit 4 without token, exit 0 on --dry-run, exit 0 on 201 Created, exit 0 on 200 Idempotent
        assertEquals(4, execCli(noTokenEnv, "publish", ordersFile.toString(), "--url", immutableUrl).code());
        CliOut dryStvn = execCli(
            commerceEnv,
            "publish",
            ordersFile.toString(),
            "--url",
            immutableUrl,
            "--dry-run",
            "--format",
            "stvn"
        );
        assertEquals(0, dryStvn.code());
        assertStrictStvn(dryStvn.out());

        CliOut pubCreated = execCli(
            commerceEnv,
            "publish",
            ordersFile.toString(),
            "--url",
            immutableUrl,
            "--format",
            "stvn"
        );
        assertEquals(0, pubCreated.code());
        assertStrictStvn(pubCreated.out());
        String ordersCas = RepoApiWireCodec.decodeSchemaCatalogEntryText(pubCreated.out()).casHash();

        assertEquals(0, execCli(commerceEnv, "publish", ordersFile.toString(), "--url", immutableUrl).code());

        // 4. publish conflict -> exit 3; unauthorized domain -> exit 4; invalid remote --supersedes -> exit 2
        Path mutatedOrders = tempWorkDir.resolve("orders.commerce.stvn_d");
        Files.writeString(
            mutatedOrders,
            Files.readString(ordersFile, StandardCharsets.UTF_8).replace(":OrderId", ":MutatedOrderId"),
            StandardCharsets.UTF_8
        );
        assertEquals(3, execCli(commerceEnv, "publish", mutatedOrders.toString(), "--url", immutableUrl).code());

        Path financeFile = tempWorkDir.resolve("ledger.finance.stvn_d");
        Files.writeString(
            financeFile,
            "{\n  :meta { #name \"ledger\" #domain \"finance\" #kind #DEFS }\n  :defs { :Id :Int }\n}\n",
            StandardCharsets.UTF_8
        );
        assertEquals(4, execCli(commerceEnv, "publish", financeFile.toString(), "--url", immutableUrl).code());

        Path unknownSupFile = tempWorkDir.resolve("orders_next.commerce.stvn_d");
        Files.writeString(
            unknownSupFile,
            "{\n  :meta { #name \"orders_next\" #domain \"commerce\" #kind #DEFS }\n  :defs { :Id :Int }\n}\n",
            StandardCharsets.UTF_8
        );
        assertEquals(
            2,
            execCli(
                commerceEnv,
                "publish",
                unknownSupFile.toString(),
                "--url",
                immutableUrl,
                "--supersedes",
                "f".repeat(64)
            ).code()
        );

        // 5. publish HTTP 202 IndexingDeferred: exit 0 by default vs exit 5 with --strict-index
        Path deferredA = tempWorkDir.resolve("deferred_a.commerce.stvn_d");
        Path deferredB = tempWorkDir.resolve("deferred_b.commerce.stvn_d");
        Files.writeString(
            deferredA,
            "{\n  :meta { #name \"deferred_a\" #domain \"commerce\" #kind #DEFS }\n  :defs { :A :Int }\n}\n",
            StandardCharsets.UTF_8
        );
        Files.writeString(
            deferredB,
            "{\n  :meta { #name \"deferred_b\" #domain \"commerce\" #kind #DEFS }\n  :defs { :B :Int }\n}\n",
            StandardCharsets.UTF_8
        );
        failImmutableDbSave.set(true);
        assertEquals(0, execCli(commerceEnv, "publish", deferredA.toString(), "--url", immutableUrl).code());
        assertEquals(
            5,
            execCli(commerceEnv, "publish", deferredB.toString(), "--url", immutableUrl, "--strict-index").code()
        );
        failImmutableDbSave.set(false);

        // 6. fetch: --cas (text & --binary --out), --name, --wire-sha256, --wire-uuid, 409 ambiguous (exit 3), 404 (exit 5)
        CliOut fetchedText = execCli(commerceEnv, "fetch", "--cas", ordersCas, "--url", immutableUrl);
        assertEquals(0, fetchedText.code());
        assertTrue(fetchedText.out().contains("#name \"orders\""));

        Path outBdPath = tempWorkDir.resolve("downloads/orders.commerce.stvn_bd");
        assertEquals(
            0,
            execCli(
                commerceEnv,
                "fetch",
                "--cas",
                ordersCas,
                "--url",
                immutableUrl,
                "--binary",
                "--out",
                outBdPath.toString()
            ).code()
        );
        byte[] writtenBd = Files.readAllBytes(outBdPath);
        assertEquals((byte) 0x88, writtenBd[4]);
        assertArrayEquals(
            Files.readString(ordersFile, StandardCharsets.UTF_8).trim().getBytes(StandardCharsets.UTF_8),
            RepoApiWireCodec.decodeDefinitionsBinary0x88(writtenBd).trim().getBytes(StandardCharsets.UTF_8)
        );

        StvnDocument ordersDoc = StvnCompiler.compile(
            Files.readString(ordersFile, StandardCharsets.UTF_8),
            "orders.commerce.stvn_d",
            StvnParserConfig.DEFAULT
        ).document().orElseThrow();
        StvnSchema firstType = ordersDoc.defs().nominalTypes().values().iterator().next();
        String firstSha = HexFormat.of().formatHex(StvnSchemaHasher.computeSha256(firstType));
        String firstUuid = StvnSchemaHasher.hashSchema(firstType).toString().toLowerCase(Locale.ROOT);

        assertEquals(0, execCli(commerceEnv, "fetch", "--wire-sha256", firstSha, "--url", immutableUrl).code());
        assertEquals(0, execCli(commerceEnv, "fetch", "--wire-uuid", firstUuid, "--url", immutableUrl).code());
        assertEquals(5, execCli(commerceEnv, "fetch", "--cas", "e".repeat(64), "--url", immutableUrl).code());

        // Ambiguous wire digest -> exit 3, disambiguated with --fqni / --domain -> exit 0
        Path amb1 = tempWorkDir.resolve("amb_one.commerce.stvn_d");
        Path amb2 = tempWorkDir.resolve("amb_two.finance.stvn_d");
        Files.writeString(
            amb1,
            "{\n  :meta { #name \"amb_one\" #domain \"commerce\" #kind #DEFS }\n  :defs { :DupTag :Enum[#X #Y] }\n}\n",
            StandardCharsets.UTF_8
        );
        Files.writeString(
            amb2,
            "{\n  :meta { #name \"amb_two\" #domain \"finance\" #kind #DEFS }\n  :defs { :DupTag :Enum[#X #Y] }\n}\n",
            StandardCharsets.UTF_8
        );
        Map<String, String> adminEnv = Map.of(StvnRegistryCli.ENV_REGISTRY_TOKEN, ADMIN_TOKEN);
        assertEquals(0, execCli(adminEnv, "publish", amb1.toString(), "--url", immutableUrl).code());
        assertEquals(0, execCli(adminEnv, "publish", amb2.toString(), "--url", immutableUrl).code());

        StvnSchema dupSchema = StvnCompiler.compile(
            Files.readString(amb1, StandardCharsets.UTF_8),
            "amb_one.commerce.stvn_d",
            StvnParserConfig.DEFAULT
        ).document().orElseThrow().defs().findType(":DupTag").orElseThrow();
        String dupSha = HexFormat.of().formatHex(StvnSchemaHasher.computeSha256(dupSchema));

        assertEquals(3, execCli(adminEnv, "fetch", "--wire-sha256", dupSha, "--url", immutableUrl).code());
        assertEquals(
            0,
            execCli(adminEnv, "fetch", "--wire-sha256", dupSha, "--domain", "commerce", "--url", immutableUrl).code()
        );
    }

    private static void assertNotNullOrVerifyConflict(
        StvnSchemaRegistryClient commerceClient,
        String v1Source,
        String aliasCandidate
    ) {
        // Verify offline pre-flight rejects stem mismatch when submitting aliasCandidate under orders_v1.commerce.stvn_d
        StvnDocument parsed = StvnCompiler.compile(aliasCandidate).document().orElseThrow();
        assertTrue(parsed.meta().isPresent());
        PublishOutcome mismatch = commerceClient.publishWorkspaceSchema(
            Map.of("orders_v1.commerce.stvn_d", aliasCandidate),
            "orders_v1.commerce.stvn_d",
            PublishOptions.DEFAULT,
            () -> false
        );
        assertInstanceOf(PublishOutcome.ValidationRejected.class, mismatch);
        assertFalse(v1Source.isEmpty());
    }

    private record CliOut(int code, String out, String err) {
    }

    private static CliOut execCli(Map<String, String> env, String... args) {
        StringWriter outSw = new StringWriter();
        StringWriter errSw = new StringWriter();
        PrintWriter out = new PrintWriter(outSw, true);
        PrintWriter err = new PrintWriter(errSw, true);
        int exit = StvnRegistryCli.run(args, out, err, k -> Optional.ofNullable(env.get(k)));
        out.flush();
        err.flush();
        return new CliOut(exit, outSw.toString(), errSw.toString());
    }

    private static void assertStrictStvn(String stvnText) {
        StvnCompilationResult<StvnDocument> res =
            StvnCompiler.compile(stvnText, "live_cli_output.stvn", StvnParserConfig.STRICT);
        assertFalse(res.hasErrors(), () -> "STRICT errors: " + res.diagnostics() + "\n" + stvnText);
        assertFalse(res.hasWarnings(), () -> "STRICT warnings: " + res.diagnostics() + "\n" + stvnText);
    }
}
