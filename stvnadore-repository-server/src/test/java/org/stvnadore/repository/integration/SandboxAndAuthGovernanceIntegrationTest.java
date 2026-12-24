package org.stvnadore.repository.integration;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.stvnadore.repository.RepositoryApplication;
import org.stvnadore.repository.RepositoryServerConfig;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.codec.RepoApiWireCodec;
import org.stvnadore.repository.codec.RepoHttpHeaders;
import org.stvnadore.repository.codec.RepoMediaTypes;
import org.stvnadore.repository.engine.RelationalProjectionSweeper;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasScanner;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.infrastructure.NoOpRegistryAuthAdapter;
import org.stvnadore.repository.infrastructure.TokenRegistryAuthAdapter;
import org.stvnadore.repository.infrastructure.TokenRegistryAuthAdapter.TokenCredential;
import org.stvnadore.repository.protocol.ConflictError;
import org.stvnadore.repository.protocol.ConflictKind;
import org.stvnadore.repository.protocol.ProtocolErrorCode;
import org.stvnadore.repository.protocol.RegistryMode;
import org.stvnadore.repository.protocol.RepoErrorEnvelope;
import org.stvnadore.repository.protocol.SandboxRebindReceipt;
import org.stvnadore.repository.protocol.SandboxResetReceipt;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;
import org.stvnadore.repository.protocol.ServerHealth;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration suite certifying {@code LOCAL_SANDBOX} governance (loopback bind guard, {@code 404} in
 * {@code IMMUTABLE} mode, {@code If-Match-CAS} rebind with same-hash shard protection, stale-CAS
 * {@code 409}, superseded-parent protection, {@code .sandbox_superseded/} sweeper isolation,
 * {@code /sandbox/reset}) and {@code API_TOKEN} Bearer authentication + {@code #domain} ACLs.
 */
class SandboxAndAuthGovernanceIntegrationTest {

    private static final String RAW_COMMERCE_TOKEN = "stvn_secret_commerce_token_9912";
    private static final String RAW_ADMIN_TOKEN = "stvn_secret_admin_token_7741";

    @TempDir
    Path tempCasRoot;

    private HikariDataSource dataSource;
    private FileSystemCasStorage casStorage;
    private JdbcIndexRepository indexRepository;
    private Javalin app;
    private HttpClient httpClient;

    @BeforeEach
    void setUp() {
        String dbName = "stvn_gov_" + UUID.randomUUID().toString().replace("-", "");
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE");
        config.setMaximumPoolSize(5);
        config.setMinimumIdle(1);

        dataSource = new HikariDataSource(config);
        DatabaseInitializer.initialize(dataSource, true);
        casStorage = new FileSystemCasStorage(tempCasRoot);
        indexRepository = new JdbcIndexRepository(dataSource);
        httpClient = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        if (app != null) {
            app.stop();
        }
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }

    @Test
    @DisplayName("GOV-01: RepositoryServerConfig defaults LOCAL_SANDBOX to 127.0.0.1 and rejects non-loopback binds without --allow-non-loopback-sandbox")
    void testLocalSandboxLoopbackBindGuard() {
        RepositoryServerConfig defaultSandbox = RepositoryServerConfig.fromEnvironment(
            Map.of("STVN_REGISTRY_MODE", "LOCAL_SANDBOX"),
            new String[0]
        );
        assertEquals("127.0.0.1", defaultSandbox.host());
        assertEquals(RegistryMode.LOCAL_SANDBOX, defaultSandbox.registryMode());

        assertThrows(
            IllegalArgumentException.class,
            () -> RepositoryServerConfig.fromEnvironment(
                Map.of("STVN_REGISTRY_MODE", "LOCAL_SANDBOX", "STVN_HOST", "0.0.0.0"),
                new String[0]
            )
        );

        RepositoryServerConfig explicitOverride = RepositoryServerConfig.fromEnvironment(
            Map.of("STVN_REGISTRY_MODE", "LOCAL_SANDBOX", "STVN_HOST", "0.0.0.0"),
            new String[] { RepositoryServerConfig.FLAG_ALLOW_NON_LOOPBACK_SANDBOX }
        );
        assertEquals("0.0.0.0", explicitOverride.host());
        assertTrue(explicitOverride.allowNonLoopbackSandbox());
    }

    @Test
    @DisplayName("GOV-02: IMMUTABLE mode returns HTTP 404 (#5 NOT_FOUND) on PUT /api/v1/sandbox/schemas/{name} and POST /api/v1/sandbox/reset")
    void testSandboxEndpointsReturn404InImmutableMode() throws Exception {
        var engine = new SimpleSchemaRepositoryEngine(
            casStorage,
            indexRepository,
            new ConcurrentHashMapCache(),
            RegistryMode.IMMUTABLE
        );
        app = RepositoryApplication.createJavalinApp(engine, casStorage, NoOpRegistryAuthAdapter.INSTANCE).start(0);
        int port = app.port();

        HttpResponse<String> putRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/sandbox/schemas/draft.commerce.stvn_d"))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.IF_MATCH_CAS, "a".repeat(64))
                .PUT(HttpRequest.BodyPublishers.ofString("{:meta{#name \"draft\"#domain \"commerce\"#kind #DEFS}:defs{:Id :Int}}"))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(404, putRes.statusCode());
        RepoErrorEnvelope.Protocol putErr = assertInstanceOf(
            RepoErrorEnvelope.Protocol.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(putRes.body())
        );
        assertEquals(ProtocolErrorCode.NOT_FOUND.name(), putErr.error().errorCode());

        HttpResponse<String> resetRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/sandbox/reset"))
                .header(RepoHttpHeaders.X_STVN_CONFIRM_SANDBOX_RESET, "true")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(404, resetRes.statusCode());
    }

    @Test
    @DisplayName("GOV-03: LOCAL_SANDBOX If-Match-CAS rebind enforces Refinement #1 same-hash shard protection, archives distinct hashes to .sandbox_superseded/, prevents sweeper resurrection, and resets cleanly")
    void testLocalSandboxSameHashProtectionDistinctHashArchivalLineageGuardAndReset() throws Exception {
        var engine = new SimpleSchemaRepositoryEngine(
            casStorage,
            indexRepository,
            new ConcurrentHashMapCache(),
            RegistryMode.LOCAL_SANDBOX
        );
        app = RepositoryApplication.createJavalinApp(engine, casStorage, NoOpRegistryAuthAdapter.INSTANCE).start(0);
        int port = app.port();

        String draftName = "checkout_draft.commerce.stvn_d";
        String draftV1 = """
            {
              // Initial draft comment v1
              :meta {
                #name "checkout_draft"
                #domain "commerce"
                #kind #DEFS
              }
              :defs {
                :CartId { #unsigned #size 64 } :Int
              }
            }
            """;
        String draftV1CommentOnlyEdit = """
            {
              // Updated doc comment preserving identical canonical zero-bracket CAS preimage!
              :meta {
                #name "checkout_draft"
                #domain "commerce"
                #kind #DEFS
              }
              :defs {
                :CartId { #unsigned #size 64 } :Int
              }
            }
            """;
        String draftV2DistinctShape = """
            {
              :meta {
                #name "checkout_draft"
                #domain "commerce"
                #kind #DEFS
              }
              :defs {
                :CartId { #unsigned #size 64 } :Int
                :CouponCode { #minSize 3 #maxSize 32 } :String
              }
            }
            """;

        // 1. Initial publish -> 201 Created
        HttpResponse<String> pubRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + draftName))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .POST(HttpRequest.BodyPublishers.ofString(draftV1))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, pubRes.statusCode());
        String v1Hash = RepoApiWireCodec.decodeSchemaCatalogEntryText(pubRes.body()).casHash();

        // POST mutation remains fail-closed (409 #SCHEMA_CONFLICT) even in LOCAL_SANDBOX
        HttpResponse<String> postMutRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + draftName))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .POST(HttpRequest.BodyPublishers.ofString(draftV2DistinctShape))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(409, postMutRes.statusCode());

        // 2. Refinement #1: Comment-only same-hash PUT rebind MUST keep active 2/64 shard intact and NOT archive to .sandbox_superseded/
        HttpResponse<String> sameHashPutRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/sandbox/schemas/" + draftName))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.IF_MATCH_CAS, v1Hash)
                .PUT(HttpRequest.BodyPublishers.ofString(draftV1CommentOnlyEdit))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, sameHashPutRes.statusCode());
        SandboxRebindReceipt sameHashReceipt = RepoApiWireCodec.decodeSandboxRebindReceiptText(sameHashPutRes.body());
        assertEquals(v1Hash, sameHashReceipt.previousCasHash());
        assertEquals(v1Hash, sameHashReceipt.updatedEntry().casHash());

        assertTrue(Files.isRegularFile(casStorage.getPathForHash(v1Hash)),
            "Same-hash sandbox rebind MUST NOT archive the active 2/64 shard");
        Path supersededDir = tempCasRoot.resolve(FileSystemCasStorage.SANDBOX_SUPERSEDED_DIR);
        assertFalse(Files.exists(supersededDir), "Zero files may enter .sandbox_superseded/ on same-hash rebind");

        HttpResponse<String> updatedCommentSource = httpClient.send(
            HttpRequest.newBuilder().uri(URI.create("http://localhost:" + port + "/api/v1/schemas/" + draftName + "/source")).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, updatedCommentSource.statusCode());
        assertTrue(updatedCommentSource.body().contains("Updated doc comment preserving identical canonical"));

        // 3. Stale If-Match-CAS -> 409 #2 #Right #STALE_SANDBOX_CAS
        HttpResponse<String> stalePutRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/sandbox/schemas/" + draftName))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.IF_MATCH_CAS, "b".repeat(64))
                .PUT(HttpRequest.BodyPublishers.ofString(draftV2DistinctShape))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(409, stalePutRes.statusCode());
        RepoErrorEnvelope.Conflict staleEnv = assertInstanceOf(
            RepoErrorEnvelope.Conflict.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(stalePutRes.body())
        );
        ConflictError.SchemaConflict staleDetail = assertInstanceOf(ConflictError.SchemaConflict.class, staleEnv.conflict());
        assertEquals(ConflictKind.STALE_SANDBOX_CAS, staleDetail.detail().conflictKind());

        // 4. Distinct-hash PUT rebind -> 200 :SandboxRebindReceipt, v1Hash archived to .sandbox_superseded/, sweeper ignores it
        HttpResponse<String> distinctPutRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/sandbox/schemas/" + draftName))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.IF_MATCH_CAS, v1Hash)
                .PUT(HttpRequest.BodyPublishers.ofString(draftV2DistinctShape))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, distinctPutRes.statusCode());
        SandboxRebindReceipt distinctReceipt = RepoApiWireCodec.decodeSandboxRebindReceiptText(distinctPutRes.body());
        String v2Hash = distinctReceipt.updatedEntry().casHash();
        assertNotEquals(v1Hash, v2Hash);
        assertEquals(v1Hash, distinctReceipt.previousCasHash());

        assertFalse(Files.exists(casStorage.getPathForHash(v1Hash)), "Superseded v1 shard must move out of active 2/64 path");
        assertTrue(Files.isRegularFile(casStorage.getPathForHash(v2Hash)), "New v2 shard must exist at active 2/64 path");
        assertTrue(Files.isDirectory(supersededDir));

        RelationalProjectionSweeper sweeper = new RelationalProjectionSweeper(
            casStorage,
            indexRepository,
            new FileSystemCasScanner(tempCasRoot),
            tempCasRoot
        );
        sweeper.run();
        assertFalse(indexRepository.existsByHash(v1Hash), "Sweeper must never resurrect .sandbox_superseded/ shards");
        assertTrue(indexRepository.existsByHash(v2Hash));

        // 5. Publish child schema superseding v2Hash -> attempting to rebind parent checkout_draft fails with 422 E031 / ERR_INVALID_SUPERSEDES_LINEAGE
        String childSource = "{\n  :meta { #name \"checkout_v3\" #domain \"commerce\" #kind #DEFS }\n  :defs { :CartId :Int }\n}";
        HttpResponse<String> childPub = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/checkout_v3.commerce.stvn_d"))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.X_STVN_SUPERSEDES_CAS, v2Hash)
                .POST(HttpRequest.BodyPublishers.ofString(childSource))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, childPub.statusCode());

        HttpResponse<String> lockedParentRebind = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/sandbox/schemas/" + draftName))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.IF_MATCH_CAS, v2Hash)
                .PUT(HttpRequest.BodyPublishers.ofString(draftV1))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(422, lockedParentRebind.statusCode());
        RepoErrorEnvelope.ValidationFailed lockedVf = assertInstanceOf(
            RepoErrorEnvelope.ValidationFailed.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(lockedParentRebind.body())
        );
        assertEquals(Optional.of("ERR_INVALID_SUPERSEDES_LINEAGE"), lockedVf.diagnostics().getFirst().symbolicId());

        // 6. POST /api/v1/sandbox/reset requires X-STVN-Confirm-Sandbox-Reset: true (400 without it, 200 when confirmed)
        HttpResponse<String> unconfirmedReset = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/sandbox/reset"))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, unconfirmedReset.statusCode());

        HttpResponse<String> confirmedReset = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/sandbox/reset"))
                .header(RepoHttpHeaders.X_STVN_CONFIRM_SANDBOX_RESET, "true")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, confirmedReset.statusCode());
        SandboxResetReceipt resetReceipt = RepoApiWireCodec.decodeSandboxResetReceiptText(confirmedReset.body());
        assertEquals(2, resetReceipt.archivedSchemasCount());
        assertEquals(2, resetReceipt.archivedShardsCount());
        assertFalse(indexRepository.existsByHash(v2Hash));
    }

    @Test
    @DisplayName("GOV-04: API_TOKEN authentication enforces 401 on missing/bad tokens (0 raw token leaks), 403 #3 :DomainForbiddenError on unauthorized #domain, health introspection, and principal_id audit rows")
    void testApiTokenAuthenticationDomainAclsAndPrincipalAuditAttribution() throws Exception {
        TokenRegistryAuthAdapter authAdapter = new TokenRegistryAuthAdapter(
            List.of(
                TokenCredential.ofPlaintextToken("commerce_bot", RAW_COMMERCE_TOKEN, false, List.of("commerce")),
                TokenCredential.ofPlaintextToken("root_admin", RAW_ADMIN_TOKEN, true, List.of())
            ),
            false
        );
        var engine = new SimpleSchemaRepositoryEngine(
            casStorage,
            indexRepository,
            new ConcurrentHashMapCache(),
            RegistryMode.LOCAL_SANDBOX
        );
        app = RepositoryApplication.createJavalinApp(engine, casStorage, authAdapter).start(0);
        int port = app.port();

        String commerceSchema = "{\n  :meta { #name \"orders\" #domain \"commerce\" #kind #DEFS }\n  :defs { :OrderId :Int }\n}";
        String financeSchema = "{\n  :meta { #name \"ledger\" #domain \"finance\" #kind #DEFS }\n  :defs { :LedgerId :Int }\n}";

        // 1. Missing token on write -> 401 UNAUTHORIZED
        HttpResponse<String> noTokenRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/orders.commerce.stvn_d"))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .POST(HttpRequest.BodyPublishers.ofString(commerceSchema))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(401, noTokenRes.statusCode());

        // 2. Invalid token -> 401 UNAUTHORIZED with 0 raw token leakage
        String forgedSecret = "ultra_sensitive_forged_token_value_12345";
        HttpResponse<String> badTokenRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/orders.commerce.stvn_d"))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.AUTHORIZATION, "Bearer " + forgedSecret)
                .POST(HttpRequest.BodyPublishers.ofString(commerceSchema))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(401, badTokenRes.statusCode());
        assertFalse(badTokenRes.body().contains(forgedSecret), "Wire response must NEVER echo raw Bearer tokens");

        // 3. commerce_bot publishing to finance -> 403 #3 :DomainForbiddenError
        HttpResponse<String> forbiddenRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/ledger.finance.stvn_d"))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.AUTHORIZATION, "Bearer " + RAW_COMMERCE_TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(financeSchema))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(403, forbiddenRes.statusCode());
        RepoErrorEnvelope.DomainForbidden forbiddenEnv = assertInstanceOf(
            RepoErrorEnvelope.DomainForbidden.class,
            RepoApiWireCodec.decodeErrorEnvelopeText(forbiddenRes.body())
        );
        assertEquals("commerce_bot", forbiddenEnv.error().principalId());
        assertEquals("finance", forbiddenEnv.error().attemptedDomain());
        assertEquals(List.of("commerce"), forbiddenEnv.error().allowedDomains());

        // 4. Health introspection for restricted commerce_bot vs unrestricted root_admin
        HttpResponse<String> botHealthRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/health"))
                .header(RepoHttpHeaders.AUTHORIZATION, "Bearer " + RAW_COMMERCE_TOKEN)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, botHealthRes.statusCode());
        ServerHealth botHealth = RepoApiWireCodec.decodeServerHealthText(botHealthRes.body());
        assertEquals(Optional.of("commerce_bot"), botHealth.authenticatedPrincipal());
        assertEquals(List.of("commerce"), botHealth.allowedDomains());

        HttpResponse<String> adminHealthRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/health"))
                .header(RepoHttpHeaders.AUTHORIZATION, "Bearer " + RAW_ADMIN_TOKEN)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        ServerHealth adminHealth = RepoApiWireCodec.decodeServerHealthText(adminHealthRes.body());
        assertEquals(Optional.of("root_admin"), adminHealth.authenticatedPrincipal());
        assertEquals(List.of(), adminHealth.allowedDomains(), "Unrestricted wildcard principal encodes [] on wire");

        // 5. Authorized commerce_bot publish + root_admin sandbox rebind -> audit rows record exact principal_id
        HttpResponse<String> okPubRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/schemas/orders.commerce.stvn_d"))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.AUTHORIZATION, "Bearer " + RAW_COMMERCE_TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(commerceSchema))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(201, okPubRes.statusCode());
        SchemaCatalogEntry published = RepoApiWireCodec.decodeSchemaCatalogEntryText(okPubRes.body());

        String reboundCommerce = "{\n  :meta { #name \"orders\" #domain \"commerce\" #kind #DEFS }\n  :defs { :OrderId { #unsigned #size 64 } :Int }\n}";
        HttpResponse<String> okRebindRes = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/sandbox/schemas/orders.commerce.stvn_d"))
                .header(RepoHttpHeaders.CONTENT_TYPE, RepoMediaTypes.APPLICATION_STVN)
                .header(RepoHttpHeaders.IF_MATCH_CAS, published.casHash())
                .header(RepoHttpHeaders.AUTHORIZATION, "Bearer " + RAW_ADMIN_TOKEN)
                .PUT(HttpRequest.BodyPublishers.ofString(reboundCommerce))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okRebindRes.statusCode());

        List<String> auditEvents = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(
                 "SELECT event_type, principal_id FROM schema_source_audit WHERE schema_name = ? ORDER BY audit_id ASC"
             )) {
            stmt.setString(1, "orders.commerce.stvn_d");
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    auditEvents.add(rs.getString("event_type") + ":" + rs.getString("principal_id"));
                }
            }
        }
        assertEquals(List.of("PUBLISHED:commerce_bot", "SANDBOX_REBIND:root_admin"), auditEvents);
    }
}
