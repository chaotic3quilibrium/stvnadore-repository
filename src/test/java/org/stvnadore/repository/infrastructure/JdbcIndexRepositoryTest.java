package org.stvnadore.repository.infrastructure;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.core.ir.StvnValue.Ieee754SpecialKind;
import org.stvnadore.repository.domain.DuplicateIndexException;
import org.stvnadore.repository.domain.SchemaMetadata;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class JdbcIndexRepositoryTest {

    private HikariDataSource dataSource;
    private JdbcIndexRepository repository;

    @BeforeEach
    public void setUp() {
        String dbName = "stvn_" + UUID.randomUUID().toString().replace("-", "");
        String jdbcUrl = "jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE";

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setMaximumPoolSize(5);
        config.setMinimumIdle(1);

        dataSource = new HikariDataSource(config);
        DatabaseInitializer.initialize(dataSource, true);
        repository = new JdbcIndexRepository(dataSource);
    }

    @AfterEach
    public void tearDown() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }

    @Test
    public void testSaveAndFindSuccessWithPureIrDefsProjection() throws SQLException {
        String schemaName = "user_account.identity.stvn_d";
        String sourceText = String.join("\n",
            "{",
            "  :meta {",
            "    #name \"user_account\"",
            "    #domain \"identity\"",
            "    #kind #DEFS",
            "  }",
            "  :defs {",
            "    :AccountId { #unsigned #size 64 } :Int",
            "    :DisplayName { #minSize 1 #maxSize 128 } :String",
            "    #DEFAULT_QUOTA :AccountId 1000",
            "  }",
            "}"
        ) + "\n";
        StvnCompilationResult<StvnDocument> compiled = StvnCompiler.compile(
            sourceText,
            schemaName,
            StvnParserConfig.DEFAULT
        );
        assertFalse(compiled.hasErrors());
        StvnDocument document = compiled.document().orElseThrow();

        String shapeSig = "{:meta{#name \"user_account\"#domain \"identity\"#kind #DEFS}:defs{:AccountId{#unsigned #size 64}:Int :DisplayName{#minSize 1 #maxSize 128}:String #DEFAULT_QUOTA :AccountId 1000}}";
        String casHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

        SchemaMetadata metadata = new SchemaMetadata(schemaName, shapeSig, casHash, "identity");
        repository.save(metadata, sourceText, document.defs());

        assertTrue(repository.existsByHash(casHash));

        Optional<SchemaMetadata> byShape = repository.findByShape(schemaName, shapeSig);
        assertTrue(byShape.isPresent());
        assertEquals(schemaName, byShape.get().schemaName());
        assertEquals(shapeSig, byShape.get().shapeSignature());
        assertEquals(casHash, byShape.get().casHash());

        Optional<SchemaMetadata> byName = repository.findBySchemaName(schemaName);
        assertTrue(byName.isPresent());
        assertEquals(metadata, byName.get());

        // Verify record in schema_source_audit and schema_symbol_catalog tables
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT schema_name, cas_hash, source_text FROM schema_source_audit WHERE schema_name = 'user_account.identity.stvn_d'")) {
            assertTrue(rs.next());
            assertEquals(schemaName, rs.getString("schema_name"));
            assertEquals(casHash, rs.getString("cas_hash"));
            assertEquals(sourceText, rs.getString("source_text"));
        }

        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement("SELECT COUNT(*) FROM schema_symbol_catalog WHERE schema_name = ?")) {
            stmt.setString(1, schemaName);
            try (ResultSet rs = stmt.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(3, rs.getInt(1), "Must project 2 nominal types and 1 constant into schema_symbol_catalog");
            }
        }
    }

    @Test
    public void testSaveDuplicateSchemaNameThrowsDuplicateIndexExceptionAndRollsBack() throws SQLException {
        String schemaName = "duplicate_schema.test.stvn_d";
        String hash1 = "1111111111111111111111111111111111111111111111111111111111111111";
        String hash2 = "2222222222222222222222222222222222222222222222222222222222222222";
        String source1 = "{:meta{#name \"duplicate_schema\"#domain \"test\"#kind #DEFS}:defs{:FieldA :String}}";
        String source2 = "{:meta{#name \"duplicate_schema\"#domain \"test\"#kind #DEFS}:defs{:FieldB :Int}}";

        repository.save(new SchemaMetadata(schemaName, source1, hash1, "test"), source1);

        assertThrows(DuplicateIndexException.class, () ->
            repository.save(new SchemaMetadata(schemaName, source2, hash2, "test"), source2)
        );

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM schema_source_audit WHERE schema_name = 'duplicate_schema.test.stvn_d'")) {
            assertTrue(rs.next());
            assertEquals(1, rs.getInt(1), "Rolled-back duplicate transaction must not leave orphaned audit rows");
        }
    }

    @Test
    public void testSaveDuplicateCasHashThrowsDuplicateIndexException() {
        String hash = "3333333333333333333333333333333333333333333333333333333333333333";
        String sourceA = "{:meta{#name \"schema_a\"#domain \"test\"#kind #DEFS}:defs{:Field :String}}";
        String sourceB = "{:meta{#name \"schema_b\"#domain \"test\"#kind #DEFS}:defs{:Field :String}}";

        repository.save(new SchemaMetadata("schema_a.test.stvn_d", sourceA, hash, "test"), sourceA);

        assertThrows(DuplicateIndexException.class, () ->
            repository.save(new SchemaMetadata("schema_b.test.stvn_d", sourceB, hash, "test"), sourceB)
        );
    }

    @Test
    public void testExistsByHashNonExistentReturnsFalse() {
        assertFalse(repository.existsByHash("0000000000000000000000000000000000000000000000000000000000000000"));
    }

    @Test
    public void testFindByShapeNonExistentReturnsEmpty() {
        Optional<SchemaMetadata> result = repository.findByShape("unknown.stvn_d", "{:meta{#name \"unknown\"#domain \"test\"#kind #DEFS}:defs{:X :Int}}");
        assertTrue(result.isEmpty());
    }

    @Test
    public void testFindBySchemaNameNonExistentReturnsEmpty() {
        Optional<SchemaMetadata> result = repository.findBySchemaName("unknown.stvn_d");
        assertTrue(result.isEmpty());
    }

    @Test
    public void testFindByCasHashExistingReturnsMetadata() {
        String schemaName = "cas_hash_test.test.stvn_d";
        String shapeSig = "{:meta{#name \"cas_hash_test\"#domain \"test\"#kind #DEFS}:defs{:Foo :String}}";
        String casHash = "4444444444444444444444444444444444444444444444444444444444444444";
        SchemaMetadata metadata = new SchemaMetadata(schemaName, shapeSig, casHash, "test");

        repository.save(metadata, shapeSig);

        Optional<SchemaMetadata> found = repository.findByCasHash(casHash);
        assertTrue(found.isPresent());
        assertEquals(metadata, found.get());
    }

    @Test
    public void testSaveAndFindWithExplicitDomain() {
        String schemaName = "order_event.ecommerce.stvn_d";
        String shapeSig = "{:meta{#name \"order_event\"#domain \"ecommerce\"#kind #DEFS}:defs{:Order :String}}";
        String casHash = "6666666666666666666666666666666666666666666666666666666666666666";
        String domain = "ecommerce";
        SchemaMetadata metadata = new SchemaMetadata(schemaName, shapeSig, casHash, domain);

        repository.save(metadata, shapeSig);

        Optional<SchemaMetadata> byName = repository.findBySchemaName(schemaName);
        assertTrue(byName.isPresent());
        assertEquals(domain, byName.get().domain());
        assertEquals(metadata, byName.get());

        Optional<SchemaMetadata> byShape = repository.findByShape(schemaName, shapeSig);
        assertTrue(byShape.isPresent());
        assertEquals(domain, byShape.get().domain());

        Optional<SchemaMetadata> byHash = repository.findByCasHash(casHash);
        assertTrue(byHash.isPresent());
        assertEquals(domain, byHash.get().domain());
    }

    @Test
    public void testFailClosedGuardRejectsForgedNonFiniteAndNegativeZeroStvnFloatAndRollsBack() throws SQLException {
        String baseSource = "{:meta{#name \"float_guard\"#domain \"test\"#kind #DEFS}:defs{:F64 :Float}}";
        StvnDocument doc = StvnCompiler.compile(baseSource, "float_guard.test.stvn_d", StvnParserConfig.DEFAULT)
            .document()
            .orElseThrow();
        StvnSchema floatSchema = doc.defs().findType(":F64").orElseThrow();

        record InvalidFloatCase(Ieee754SpecialKind kind, boolean negativeZero, String hashChar) {}
        List<InvalidFloatCase> invalidCases = List.of(
            new InvalidFloatCase(Ieee754SpecialKind.NAN, false, "a"),
            new InvalidFloatCase(Ieee754SpecialKind.POSITIVE_INFINITY, false, "b"),
            new InvalidFloatCase(Ieee754SpecialKind.NEGATIVE_INFINITY, false, "c"),
            new InvalidFloatCase(Ieee754SpecialKind.FINITE, true, "d")
        );

        for (InvalidFloatCase invalidCase : invalidCases) {
            StvnValue.StvnFloat forgedFloat = Mockito.mock(StvnValue.StvnFloat.class);
            Mockito.when(forgedFloat.specialKind()).thenReturn(invalidCase.kind());
            Mockito.when(forgedFloat.negativeZero()).thenReturn(invalidCase.negativeZero());
            Mockito.when(forgedFloat.schema()).thenReturn(floatSchema);

            StvnDefsCatalog forgedCatalog = new StvnDefsCatalog(
                Map.of(":F64", floatSchema),
                Map.of("#FORGED", new StvnDefsCatalog.StvnConstant("#FORGED", floatSchema, forgedFloat))
            );
            String casHash = invalidCase.hashChar().repeat(64);
            SchemaMetadata metadata = new SchemaMetadata(
                "float_guard_" + invalidCase.hashChar() + ".test.stvn_d",
                baseSource,
                casHash,
                "test"
            );

            assertThrows(
                IllegalStateException.class,
                () -> repository.save(metadata, baseSource, forgedCatalog)
            );
            assertFalse(repository.existsByHash(casHash));
        }

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            for (String table : List.of("version_catalog", "schema_source_audit", "schema_symbol_catalog")) {
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + table)) {
                    assertTrue(rs.next());
                    assertEquals(0, rs.getInt(1), "Rolled-back IllegalStateException must commit 0 rows to " + table);
                }
            }
        }
    }

    @Test
    public void testUnsignedZeroScalePreservationAndSubnormalBoundaryProjection() throws SQLException {
        String schemaName = "numeric_zeros.finance.stvn_d";
        String sourceText = String.join("\n",
            "{",
            "  :meta {",
            "    #name \"numeric_zeros\"",
            "    #domain \"finance\"",
            "    #kind #DEFS",
            "  }",
            "  :defs {",
            "    :F32 { #size 32 } :Float",
            "    :ExactMoney { #exact #maxSize 18 #minIncl 0.00 } :Float",
            "    :ExactTiny { #exact } :Float",
            "    :EpochMs { #ms #minIncl 0 } :TimeEpoch",
            "    #ZERO_HEX :Int 0x0",
            "    #ZERO_EPOCH :EpochMs 0b0",
            "    #ZERO_EXACT_1 :ExactMoney 0.0",
            "    #ZERO_EXACT_2 :ExactMoney 0.00",
            "    #MIN_SUB_32 :F32 -1.401298464324817e-45",
            "    #MIN_SUB_64 :Float -4.9406564584124654e-324",
            "    #TINY_EXACT :ExactTiny -1.0e-400",
            "  }",
            "}"
        );
        StvnDocument doc = StvnCompiler.compile(sourceText, schemaName, StvnParserConfig.DEFAULT)
            .document()
            .orElseThrow();
        StvnDefsCatalog defs = doc.defs();
        String casHash = "7".repeat(64);
        repository.save(new SchemaMetadata(schemaName, sourceText, casHash, "finance"), sourceText, defs);

        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(
                 "SELECT exact_numeric_text, canonical_value_text FROM schema_symbol_catalog WHERE schema_name = ? AND symbol_fqni = ?"
             )) {
            assertConstantTexts(stmt, defs, schemaName, "#ZERO_HEX", "0", "0");
            assertConstantTexts(stmt, defs, schemaName, "#ZERO_EPOCH", "0", "0");
            assertConstantTexts(stmt, defs, schemaName, "#ZERO_EXACT_1", "0.0", "0.0");
            assertConstantTexts(stmt, defs, schemaName, "#ZERO_EXACT_2", "0.00", "0.00");
            assertConstantTexts(
                stmt,
                defs,
                schemaName,
                "#MIN_SUB_32",
                "-0." + "0".repeat(44) + "1401298464324817",
                "-1.401298464324817E-45"
            );
            assertConstantTexts(
                stmt,
                defs,
                schemaName,
                "#MIN_SUB_64",
                "-0." + "0".repeat(323) + "49406564584124654",
                "-4.9406564584124654E-324"
            );
            String expectedExact400 = "-0." + "0".repeat(399) + "10";
            assertConstantTexts(stmt, defs, schemaName, "#TINY_EXACT", expectedExact400, expectedExact400);
        }
    }

    private static void assertConstantTexts(
            PreparedStatement stmt,
            StvnDefsCatalog defs,
            String schemaName,
            String fqni,
            String expectedExactNumeric,
            String expectedBodyToken
    ) throws SQLException {
        StvnValue loweredValue = defs.findConstant(fqni).orElseThrow().value();
        String coreCanonical = StvnCompiler.toCanonicalString(loweredValue);
        assertTrue(
            coreCanonical.endsWith(":body " + expectedBodyToken + "}"),
            "Expected StvnCompiler.toCanonicalString for " + fqni + " to end with ':body " + expectedBodyToken + "}', got: " + coreCanonical
        );

        stmt.setString(1, schemaName);
        stmt.setString(2, fqni);
        try (ResultSet rs = stmt.executeQuery()) {
            assertTrue(rs.next(), "Missing constant row for " + fqni);
            assertEquals(expectedExactNumeric, rs.getString("exact_numeric_text"));
            assertEquals(coreCanonical, rs.getString("canonical_value_text"));
        }
    }
}
