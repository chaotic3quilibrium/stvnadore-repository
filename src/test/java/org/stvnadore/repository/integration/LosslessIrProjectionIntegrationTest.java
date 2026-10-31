package org.stvnadore.repository.integration;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.domain.PublishRequest;
import org.stvnadore.repository.domain.PublishResult;
import org.stvnadore.repository.engine.RelationalProjectionSweeper;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasScanner;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.support.StvnBinaryTestFixtures;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end pure-IR relational projection integration test verifying CPU-bias-free,
 * lossless storage of nominal types and typed constants in {@code schema_symbol_catalog}.
 */
class LosslessIrProjectionIntegrationTest {

    private static final String HUGE_256_INT =
        "1606938044258990275541962092341162602522202993782792835301383"; // 2^200 + 7
    private static final String MAX_UINT64 =
        "18446744073709551615"; // 2^64 - 1 (> Long.MAX_VALUE)
    private static final String EXACT_DECIMAL_62 =
        "3.1415926535897932384626433832795028841971693993751058209749445";
    private static final String NANO_TICKS_2_POW_100 =
        "1267650600228229401496703205376"; // 2^100 (> Long.MAX_VALUE)

    private static final String LOSSLESS_SCHEMA_SOURCE = """
        {
          :meta {
            #name "lossless_ledger"
            #domain "finance"
            #kind #DEFS
          }
          :defs {
            :Int256 { #size 256 } :Int
            :UInt64 { #unsigned #size 64 } :Int
            :Exact80 { #exact #maxSize 80 } :Float
            :NanoEpoch128 { #ns } :TimeEpoch
            :OffsetStamp { #offset } :DateTime
            :ZonedStamp { #zoned } :DateTime
            :AuditedStamp { #audited } :DateTime
            :Role :Enum [#ADMIN #OPERATOR #AUDITOR]
            :ActiveRole { #filterIncl [#ADMIN #OPERATOR] } :Role
            :LedgerRecord :Tuple(:UInt64 :Exact80 :ActiveRole)

            #HUGE_INT :Int256 1606938044258990275541962092341162602522202993782792835301383
            #MAX_UINT64 :UInt64 18446744073709551615
            #EXACT_PI_62 :Exact80 3.1415926535897932384626433832795028841971693993751058209749445
            #EPOCH_2_POW_100 :NanoEpoch128 1267650600228229401496703205376
            #TS_OFFSET :OffsetStamp "2026-10-31T14:30:00.123456789-04:00"
            #TS_ZONED :ZonedStamp "2026-10-31T14:30:00.123456789[America/New_York]"
            #TS_AUDITED :AuditedStamp "2026-10-31T14:30:00.123456789-04:00[America/New_York]"
            #GENESIS_RECORD :LedgerRecord (18446744073709551615 3.1415926535897932384626433832795028841971693993751058209749445 #ADMIN)
          }
        }
        """;

    @TempDir
    Path tempCasRoot;

    private HikariDataSource dataSource;
    private FileSystemCasStorage casStorage;
    private FileSystemCasScanner casScanner;
    private JdbcIndexRepository indexRepository;
    private SimpleSchemaRepositoryEngine engine;
    private RelationalProjectionSweeper sweeper;

    @BeforeEach
    void setUp() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:lossless_ir_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
        config.setUsername("sa");
        config.setPassword("");
        dataSource = new HikariDataSource(config);
        DatabaseInitializer.initialize(dataSource, true);

        casStorage = new FileSystemCasStorage(tempCasRoot);
        casScanner = new FileSystemCasScanner(tempCasRoot);
        indexRepository = new JdbcIndexRepository(dataSource);
        engine = new SimpleSchemaRepositoryEngine(
            casStorage,
            indexRepository,
            new ConcurrentHashMapCache()
        );
        sweeper = new RelationalProjectionSweeper(casStorage, indexRepository, casScanner, tempCasRoot);
    }

    @AfterEach
    void tearDown() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @Test
    @DisplayName("LOSSLESS-IR-01: Textual .stvn_d publication projects 256-bit Int, unsigned 64-bit Int, 80-digit exact Float, 128-bit #ns TimeEpoch, tripartite DateTime, Enum subset, and Tuple losslessly")
    void testLosslessTextualPublicationProjection() throws Exception {
        String schemaName = "lossless_ledger.finance.stvn_d";
        PublishResult result = engine.publish(new PublishRequest(schemaName, LOSSLESS_SCHEMA_SOURCE));
        assertInstanceOf(PublishResult.Success.class, result);

        assertLosslessCatalogRows(schemaName);
    }

    @Test
    @DisplayName("LOSSLESS-IR-02: Binary .stvn_bd publication persists canonical .stvn_cas.stvn envelope and reconciles losslessly via RelationalProjectionSweeper without quarantine")
    void testBinaryPublicationAndSweeperReconciliationLosslessProjection() throws Exception {
        String binarySchemaName = "lossless_ledger.finance.stvn_bd";
        byte[] binaryPayload = StvnBinaryTestFixtures.encodeSelfDescribingDefs(binarySchemaName, LOSSLESS_SCHEMA_SOURCE);

        PublishResult result = engine.publish(new PublishRequest(binarySchemaName, null, binaryPayload));
        PublishResult.Success success = assertInstanceOf(PublishResult.Success.class, result);
        assertLosslessCatalogRows(binarySchemaName);

        // Simulate catastrophic relational index loss while preserving physical 2/64 CAS files
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.executeUpdate("DELETE FROM schema_symbol_catalog");
            stmt.executeUpdate("DELETE FROM schema_source_audit");
            stmt.executeUpdate("DELETE FROM version_catalog");
        }
        assertFalse(indexRepository.existsByHash(success.metadata().casHash()));

        // Execute sweeper: binary-published envelope is canonical .stvn_d inside .stvn_cas.stvn
        sweeper.run();

        Path quarantineDir = tempCasRoot.resolve(".quarantine");
        assertTrue(!Files.exists(quarantineDir) || isDirEmpty(quarantineDir),
            "Binary-published schema envelope must reconcile cleanly with zero quarantined files");
        assertTrue(indexRepository.existsByHash(success.metadata().casHash()),
            "Sweeper must restore relational catalog entry for binary-published schema");

        // Sweeper restores canonical .stvn_d nominal filename packaged inside .stvn_cas.stvn
        assertLosslessCatalogRows("lossless_ledger.finance.stvn_d");
    }

    private void assertLosslessCatalogRows(String expectedSchemaName) throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            // 1. 256-bit signed :Int constant (2^200 + 7)
            assertSymbolRow(conn, expectedSchemaName, "#HUGE_INT", "CONSTANT", ":Int",
                false, false, "256", null, null, HUGE_256_INT);
            assertEquals(new BigInteger(HUGE_256_INT),
                new BigInteger(queryColumn(conn, expectedSchemaName, "#HUGE_INT", "exact_numeric_text")));

            // 2. 64-bit unsigned :Int constant (2^64 - 1, exceeds signed 64-bit SQL BIGINT)
            assertSymbolRow(conn, expectedSchemaName, "#MAX_UINT64", "CONSTANT", ":Int",
                true, false, "64", null, null, MAX_UINT64);
            BigInteger maxUint64 = new BigInteger(queryColumn(conn, expectedSchemaName, "#MAX_UINT64", "exact_numeric_text"));
            assertTrue(maxUint64.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0);
            assertEquals(new BigInteger(MAX_UINT64), maxUint64);

            // 3. Arbitrary-precision #exact #maxSize 80 :Float constant (62 exact digits)
            assertSymbolRow(conn, expectedSchemaName, "#EXACT_PI_62", "CONSTANT", ":Float",
                false, true, "80", null, null, EXACT_DECIMAL_62);
            assertEquals(new BigDecimal(EXACT_DECIMAL_62),
                new BigDecimal(queryColumn(conn, expectedSchemaName, "#EXACT_PI_62", "exact_numeric_text")));

            // 4. 128-bit #ns :TimeEpoch constant (2^100 ticks)
            assertSymbolRow(conn, expectedSchemaName, "#EPOCH_2_POW_100", "CONSTANT", ":TimeEpoch",
                false, false, "128", "#ns", null, NANO_TICKS_2_POW_100);
            assertEquals(new BigInteger(NANO_TICKS_2_POW_100),
                new BigInteger(queryColumn(conn, expectedSchemaName, "#EPOCH_2_POW_100", "exact_numeric_text")));

            // 5. Tripartite :DateTime constants (#offset, #zoned, #audited preserving IANA zone)
            assertSymbolRow(conn, expectedSchemaName, "#TS_OFFSET", "CONSTANT", ":DateTime",
                false, false, null, "#offset", null, null);
            assertSymbolRow(conn, expectedSchemaName, "#TS_ZONED", "CONSTANT", ":DateTime",
                false, false, null, "#zoned", "America/New_York", null);
            assertSymbolRow(conn, expectedSchemaName, "#TS_AUDITED", "CONSTANT", ":DateTime",
                false, false, null, "#audited", "America/New_York", null);

            // 6. Nominal types (:ActiveRole Enum subset and :LedgerRecord Tuple) + Tuple constant
            assertSymbolRow(conn, expectedSchemaName, ":ActiveRole", "TYPE", ":Enum",
                false, false, null, null, null, null);
            assertSymbolRow(conn, expectedSchemaName, ":LedgerRecord", "TYPE", ":Tuple",
                false, false, null, null, null, null);
            String tupleCanonical = queryColumn(conn, expectedSchemaName, "#GENESIS_RECORD", "canonical_value_text");
            assertTrue(tupleCanonical.contains(MAX_UINT64) && tupleCanonical.contains(EXACT_DECIMAL_62) && tupleCanonical.contains("#ADMIN"),
                "Tuple constant canonical value text must preserve exact constituent values: " + tupleCanonical);
        }
    }

    private static void assertSymbolRow(
            Connection conn,
            String schemaName,
            String symbolFqni,
            String expectedCategory,
            String expectedRootKind,
            boolean expectedUnsigned,
            boolean expectedExactDecimal,
            String expectedCapacity,
            String expectedTemporalQualifier,
            String expectedIanaZone,
            String expectedExactNumeric
    ) throws Exception {
        String sql = """
            SELECT symbol_category, root_kind, is_unsigned, is_exact_decimal,
                   numeric_capacity_text, temporal_qualifier, iana_zone, exact_numeric_text
              FROM schema_symbol_catalog
             WHERE schema_name = ? AND symbol_fqni = ?
            """;
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, schemaName);
            stmt.setString(2, symbolFqni);
            try (ResultSet rs = stmt.executeQuery()) {
                assertTrue(rs.next(), "Missing projected symbol row for " + schemaName + " -> " + symbolFqni);
                assertEquals(expectedCategory, rs.getString("symbol_category"));
                assertEquals(expectedRootKind, rs.getString("root_kind"));
                assertEquals(expectedUnsigned, rs.getBoolean("is_unsigned"));
                assertEquals(expectedExactDecimal, rs.getBoolean("is_exact_decimal"));
                assertEquals(expectedCapacity, rs.getString("numeric_capacity_text"));
                assertEquals(expectedTemporalQualifier, rs.getString("temporal_qualifier"));
                if (expectedIanaZone == null) {
                    assertNull(rs.getString("iana_zone"));
                } else {
                    assertEquals(expectedIanaZone, rs.getString("iana_zone"));
                }
                if (expectedExactNumeric == null) {
                    assertNull(rs.getString("exact_numeric_text"));
                } else {
                    assertEquals(expectedExactNumeric, rs.getString("exact_numeric_text"));
                }
            }
        }
    }

    private static String queryColumn(Connection conn, String schemaName, String symbolFqni, String column)
            throws Exception {
        String sql = "SELECT " + column + " FROM schema_symbol_catalog WHERE schema_name = ? AND symbol_fqni = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, schemaName);
            stmt.setString(2, symbolFqni);
            try (ResultSet rs = stmt.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }

    private static boolean isDirEmpty(Path path) {
        try (var stream = Files.list(path)) {
            return stream.findAny().isEmpty();
        } catch (IOException e) {
            return true;
        }
    }
}
