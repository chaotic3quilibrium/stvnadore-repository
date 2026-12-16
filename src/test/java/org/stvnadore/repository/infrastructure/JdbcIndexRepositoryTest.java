package org.stvnadore.repository.infrastructure;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.core.ir.StvnValue.Ieee754SpecialKind;
import org.stvnadore.core.stdlib.StvnPrelude;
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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    @Test
    public void testFailClosedGuardRejectsForgedPreludeSymbolsAndRollsBack() throws SQLException {
        String baseSource = "{:meta{#name \"prelude_guard\"#domain \"test\"#kind #DEFS}:defs{:OkField :Int}}";
        StvnDocument doc = StvnCompiler.compile(baseSource, "prelude_guard.test.stvn_d", StvnParserConfig.DEFAULT)
            .document()
            .orElseThrow();
        StvnSchema okSchema = doc.defs().findType(":OkField").orElseThrow();
        StvnDefsCatalog prelude = StvnPrelude.preludeCatalog();

        List<String> forgedTypeFqnis = List.of(
            StvnVocabulary.PRELUDE_PACKAGE,
            StvnVocabulary.PRELUDE_TYPE_UUID_LOWER_CASE,
            StvnVocabulary.META_TYPE_DOCUMENT_KIND,
            StvnVocabulary.PRELUDE_TYPE_JSON_RFC8259_FLOAT64,
            StvnVocabulary.PRELUDE_TYPE_IEEE754_BIT_EXACT64,
            StvnVocabulary.PRELUDE_IEEE754_PACKAGE + "/RogueFloat"
        );

        int idx = 0;
        for (String badTypeFqni : forgedTypeFqnis) {
            String hexChar = Integer.toHexString(idx + 1);
            String casHash = hexChar.repeat(64);
            StvnSchema candidateSchema = prelude.findType(badTypeFqni).orElse(okSchema);
            StvnDefsCatalog forgedCatalog = new StvnDefsCatalog(
                Map.of(badTypeFqni, candidateSchema),
                Map.of()
            );
            SchemaMetadata metadata = new SchemaMetadata(
                "prelude_type_guard_" + idx + ".test.stvn_d",
                baseSource,
                casHash,
                "test"
            );
            assertThrows(
                IllegalStateException.class,
                () -> repository.save(metadata, baseSource, forgedCatalog),
                "Expected IllegalStateException on forged Prelude nominal type FQNI: " + badTypeFqni
            );
            assertFalse(repository.existsByHash(casHash));
            idx++;
        }

        StvnDefsCatalog.StvnConstant realPreludeConst = prelude.findConstant(
            StvnVocabulary.PRELUDE_CONST_UUID_LOWER_CASE_REGEX
        ).orElseThrow();
        List<Map<String, StvnDefsCatalog.StvnConstant>> forgedConstantMaps = List.of(
            Map.of(StvnVocabulary.PRELUDE_CONST_UUID_LOWER_CASE_REGEX, realPreludeConst),
            Map.of(
                StvnVocabulary.CONST_UUID_LOWER_CASE_REGEX,
                new StvnDefsCatalog.StvnConstant(
                    StvnVocabulary.CONST_UUID_LOWER_CASE_REGEX,
                    realPreludeConst.schema(),
                    realPreludeConst.value()
                )
            ),
            Map.of("#USER_KEY", realPreludeConst),
            Map.of(
                StvnVocabulary.SIGIL_VALUE + "org/stvnadore/prelude/ieee754/bits/ROGUE_NAN",
                new StvnDefsCatalog.StvnConstant(
                    StvnVocabulary.SIGIL_VALUE + "org/stvnadore/prelude/ieee754/bits/ROGUE_NAN",
                    realPreludeConst.schema(),
                    realPreludeConst.value()
                )
            )
        );

        for (int c = 0; c < forgedConstantMaps.size(); c++) {
            String hexChar = Integer.toHexString(10 + c);
            String casHash = hexChar.repeat(64);
            StvnDefsCatalog forgedCatalog = new StvnDefsCatalog(
                Map.of(":OkField", okSchema),
                forgedConstantMaps.get(c)
            );
            SchemaMetadata metadata = new SchemaMetadata(
                "prelude_const_guard_" + c + ".test.stvn_d",
                baseSource,
                casHash,
                "test"
            );
            assertThrows(
                IllegalStateException.class,
                () -> repository.save(metadata, baseSource, forgedCatalog),
                "Expected IllegalStateException on forged Prelude constant catalog entry #" + c
            );
            assertFalse(repository.existsByHash(casHash));
        }

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            for (String table : List.of("version_catalog", "schema_source_audit", "schema_symbol_catalog")) {
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + table)) {
                    assertTrue(rs.next());
                    assertEquals(0, rs.getInt(1), "Rolled-back Prelude guard must commit 0 rows to " + table);
                }
            }
        }
    }

    @Test
    public void testIeee754AndJsonPreludeUserTypesAndConstantsProjectWithoutLeakingPreludeCatalog() throws SQLException {
        String schemaName = "ieee754_json_catalog.observability.stvn_d";
        String sourceText = String.join("\n",
            "{",
            "  :meta {",
            "    #name \"ieee754_json_catalog\"",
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
            "    :SensorPayload51   :QuietNanPayload64",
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
            "",
            "    :package :aliased {",
            "      :use [ :org/stvnadore/prelude/ieee754 { :JsonRfc8259Float64 :JsonFloat64 } ]",
            "      :MetricFloat64 :JsonFloat64",
            "    }",
            "  }",
            "}"
        );

        StvnCompilationResult<StvnDocument> compiled = StvnCompiler.compile(
            sourceText,
            schemaName,
            StvnParserConfig.DEFAULT
        );
        assertFalse(compiled.hasErrors(), () -> "Valid IEEE-754/JSON Prelude schema failed: " + compiled.diagnostics());
        StvnDocument doc = compiled.document().orElseThrow();
        StvnDefsCatalog defs = doc.defs();

        // Verify in-memory TraitProfile derivation on user types built atop Prelude types
        StvnSchema nanCatalogSchema = defs.findType(":QuietNanCatalog64").orElseThrow();
        assertTrue(nanCatalogSchema.traits().equatable());
        assertFalse(nanCatalogSchema.traits().comparable());

        StvnSchema.UnionSchema jsonValueSchema = assertInstanceOf(
            StvnSchema.UnionSchema.class,
            defs.findType(":JsonValue").orElseThrow()
        );
        assertFalse(jsonValueSchema.traits().equatable());
        assertFalse(jsonValueSchema.traits().comparable());
        assertFalse(jsonValueSchema.branchSchemas().get(2).traits().comparable());

        String casHash = "8".repeat(64);
        repository.save(new SchemaMetadata(schemaName, sourceText, casHash, "observability"), sourceText, defs);

        try (Connection conn = dataSource.getConnection()) {
            try (PreparedStatement countStmt = conn.prepareStatement(
                "SELECT COUNT(*) FROM schema_symbol_catalog WHERE schema_name = ?"
            )) {
                countStmt.setString(1, schemaName);
                try (ResultSet rs = countStmt.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(12, rs.getInt(1), "Expected strictly 5 user TYPE rows and 7 user CONSTANT rows (0 Prelude rows)");
                }
            }

            try (Statement preludeLeakStmt = conn.createStatement();
                 ResultSet rs = preludeLeakStmt.executeQuery(
                     "SELECT COUNT(*) FROM schema_symbol_catalog "
                         + "WHERE symbol_fqni LIKE ':org/stvnadore/prelude%' "
                         + "OR symbol_fqni LIKE '#org/stvnadore/prelude%'"
                 )) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1), "Zero Standard Library Prelude symbols may ever enter schema_symbol_catalog");
            }

            // Assert all 11 columns across user nominal types
            assertFullSymbolRow(conn, schemaName, ":SensorPayload51", "TYPE", ":Int", true, false, "51", null, null, null, null);
            assertFullSymbolRow(conn, schemaName, ":QuietNanCatalog64", "TYPE", ":Set", false, false, null, null, null, null, null);
            assertFullSymbolRow(conn, schemaName, ":JsonNull", "TYPE", ":Enum", false, false, null, null, null, null, null);
            assertFullSymbolRow(conn, schemaName, ":JsonValue", "TYPE", ":Union", false, false, null, null, null, null, null);
            assertFullSymbolRow(conn, schemaName, ":aliased/MetricFloat64", "TYPE", ":Union", false, false, null, null, null, null, null);

            // Assert all 11 columns across branded finite scalar, sentinel union, and NaN tuple/union constants (Guard 2)
            assertFullConstantRow(conn, defs, schemaName, "#STD_F32", ":Float", false, false, "32", "1.5", List.of("1.5"));
            assertFullConstantRow(conn, defs, schemaName, "#STD_F64", ":Float", false, false, "64", "20.0", List.of("20.0"));
            assertFullConstantRow(conn, defs, schemaName, "#JSON_NEG_0", ":Union", false, false, null, null, List.of("#NEGATIVE_ZERO"));
            assertFullConstantRow(conn, defs, schemaName, "#YAML_NAN", ":Union", false, false, null, null, List.of("#NAN"));
            assertFullConstantRow(
                conn, defs, schemaName, "#CANON_QNAN32", ":Tuple", false, false, null, null,
                List.of("(#QUIET_NAN #POSITIVE 0)")
            );
            assertFullConstantRow(
                conn, defs, schemaName, "#CANON_QNAN64", ":Tuple", false, false, null, null,
                List.of("(#QUIET_NAN #POSITIVE 0)")
            );
            assertFullConstantRow(
                conn, defs, schemaName, "#MAX_SNAN64", ":Union", false, false, null, null,
                List.of("#SIGNALING_NAN", "#NEGATIVE", "2251799813685247")
            );
        }
    }

    private static void assertFullConstantRow(
            Connection conn,
            StvnDefsCatalog defs,
            String schemaName,
            String fqni,
            String expectedRootKind,
            boolean expectedUnsigned,
            boolean expectedExactDecimal,
            @Nullable String expectedCapacity,
            @Nullable String expectedExactNumeric,
            List<String> expectedBodyTokens
    ) throws SQLException {
        StvnValue loweredValue = defs.findConstant(fqni).orElseThrow().value();
        String expectedCanonical = StvnCompiler.toCanonicalString(loweredValue);
        for (String token : expectedBodyTokens) {
            assertTrue(
                expectedCanonical.contains(token),
                "Expected canonical value string for " + fqni + " to contain '" + token + "', got: " + expectedCanonical
            );
        }
        assertFullSymbolRow(
            conn,
            schemaName,
            fqni,
            "CONSTANT",
            expectedRootKind,
            expectedUnsigned,
            expectedExactDecimal,
            expectedCapacity,
            null,
            null,
            expectedExactNumeric,
            expectedCanonical
        );
    }

    private static void assertFullSymbolRow(
            Connection conn,
            String schemaName,
            String fqni,
            String expectedCategory,
            String expectedRootKind,
            boolean expectedUnsigned,
            boolean expectedExactDecimal,
            @Nullable String expectedCapacity,
            @Nullable String expectedTemporalQualifier,
            @Nullable String expectedIanaZone,
            @Nullable String expectedExactNumeric,
            @Nullable String expectedCanonicalValue
    ) throws SQLException {
        String sql = "SELECT symbol_category, root_kind, is_unsigned, is_exact_decimal, "
            + "numeric_capacity_text, temporal_qualifier, iana_zone, exact_numeric_text, canonical_value_text "
            + "FROM schema_symbol_catalog WHERE schema_name = ? AND symbol_fqni = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, schemaName);
            stmt.setString(2, fqni);
            try (ResultSet rs = stmt.executeQuery()) {
                assertTrue(rs.next(), "Missing schema_symbol_catalog row for " + fqni);
                assertEquals(expectedCategory, rs.getString("symbol_category"));
                assertEquals(expectedRootKind, rs.getString("root_kind"));
                assertEquals(expectedUnsigned, rs.getBoolean("is_unsigned"));
                assertEquals(expectedExactDecimal, rs.getBoolean("is_exact_decimal"));
                assertNullableColumn(expectedCapacity, rs.getString("numeric_capacity_text"), "numeric_capacity_text");
                assertNullableColumn(expectedTemporalQualifier, rs.getString("temporal_qualifier"), "temporal_qualifier");
                assertNullableColumn(expectedIanaZone, rs.getString("iana_zone"), "iana_zone");
                assertNullableColumn(expectedExactNumeric, rs.getString("exact_numeric_text"), "exact_numeric_text");
                assertNullableColumn(expectedCanonicalValue, rs.getString("canonical_value_text"), "canonical_value_text");
            }
        }
    }

    private static void assertNullableColumn(@Nullable String expected, @Nullable String actual, String colName) {
        if (expected == null) {
            assertNull(actual, "Expected NULL for column " + colName + ", got: " + actual);
        } else {
            assertEquals(expected, actual, "Mismatch on column " + colName);
        }
    }
}
