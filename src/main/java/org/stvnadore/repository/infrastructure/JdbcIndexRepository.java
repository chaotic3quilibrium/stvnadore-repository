package org.stvnadore.repository.infrastructure;

import org.jspecify.annotations.Nullable;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.core.ir.StvnValue.Ieee754SpecialKind;
import org.stvnadore.core.stdlib.StvnPrelude;
import org.stvnadore.repository.domain.DuplicateIndexException;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.ports.IndexRepositoryPort;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;

/**
 * ANSI SQL implementation of {@link IndexRepositoryPort} compatible with PostgreSQL and H2.
 * <p>
 * Persists version catalog entries, historical source audit logs, and lossless CPU-bias-free
 * pure-IR symbol projections ({@code schema_symbol_catalog}) within a single database transaction.
 */
public class JdbcIndexRepository implements IndexRepositoryPort {
    private static final String SYMBOL_CATEGORY_TYPE = "TYPE";
    private static final String SYMBOL_CATEGORY_CONSTANT = "CONSTANT";
    private static final String ROOT_KIND_POISONED = "POISONED";
    private static final String PRELUDE_TYPIC_NAMESPACE_PREFIX = StvnVocabulary.PRELUDE_PACKAGE + "/";
    private static final String PRELUDE_VALUE_NAMESPACE_PREFIX =
        StvnVocabulary.SIGIL_VALUE
            + StvnVocabulary.PRELUDE_PACKAGE.substring(StvnVocabulary.SIGIL_TYPIC.length())
            + "/";

    private final DataSource dataSource;

    /**
     * Constructs a {@link JdbcIndexRepository} backed by the given {@link DataSource}.
     *
     * @param dataSource the JDBC data source
     */
    public JdbcIndexRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public void save(SchemaMetadata metadata, String sourceText) throws DuplicateIndexException {
        save(metadata, sourceText, StvnDefsCatalog.EMPTY);
    }

    @Override
    public void save(SchemaMetadata metadata, String sourceText, StvnDefsCatalog defsCatalog)
            throws DuplicateIndexException {
        String insertCatalogSql =
            "INSERT INTO version_catalog (schema_name, domain, shape_signature, cas_hash) VALUES (?, ?, ?, ?)";
        String insertAuditSql =
            "INSERT INTO schema_source_audit (schema_name, cas_hash, source_text) VALUES (?, ?, ?)";
        String insertSymbolSql =
            "INSERT INTO schema_symbol_catalog (" +
                "schema_name, symbol_fqni, symbol_category, root_kind, is_unsigned, is_exact_decimal, " +
                "numeric_capacity_text, temporal_qualifier, iana_zone, exact_numeric_text, canonical_value_text" +
            ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement stmt = conn.prepareStatement(insertCatalogSql)) {
                    stmt.setString(1, metadata.schemaName());
                    stmt.setString(2, metadata.domain());
                    stmt.setString(3, metadata.shapeSignature());
                    stmt.setString(4, metadata.casHash());
                    stmt.executeUpdate();
                }

                try (PreparedStatement stmt = conn.prepareStatement(insertAuditSql)) {
                    stmt.setString(1, metadata.schemaName());
                    stmt.setString(2, metadata.casHash());
                    stmt.setString(3, sourceText);
                    stmt.executeUpdate();
                }

                if (!defsCatalog.nominalTypes().isEmpty() || !defsCatalog.constants().isEmpty()) {
                    try (PreparedStatement stmt = conn.prepareStatement(insertSymbolSql)) {
                        for (Map.Entry<String, StvnSchema> entry : defsCatalog.nominalTypes().entrySet()) {
                            String fqni = entry.getKey();
                            assertNonPreludeSymbolFqni(fqni);
                            StvnSchema schema = entry.getValue();
                            stmt.setString(1, metadata.schemaName());
                            stmt.setString(2, fqni);
                            stmt.setString(3, SYMBOL_CATEGORY_TYPE);
                            stmt.setString(4, resolveRootKind(schema));
                            stmt.setBoolean(5, isUnsignedSchema(schema));
                            stmt.setBoolean(6, isExactDecimalSchema(schema));
                            setNullableString(stmt, 7, resolveNumericCapacityText(schema));
                            setNullableString(stmt, 8, resolveSchemaTemporalQualifier(schema));
                            stmt.setNull(9, Types.VARCHAR);
                            stmt.setNull(10, Types.VARCHAR);
                            stmt.setNull(11, Types.VARCHAR);
                            stmt.addBatch();
                        }

                        for (Map.Entry<String, StvnDefsCatalog.StvnConstant> entry : defsCatalog.constants().entrySet()) {
                            String fqni = entry.getKey();
                            assertNonPreludeSymbolFqni(fqni);
                            StvnDefsCatalog.StvnConstant constant = entry.getValue();
                            assertNonPreludeSymbolFqni(constant.fqni());
                            StvnSchema schema = constant.schema();
                            StvnValue value = constant.value();
                            stmt.setString(1, metadata.schemaName());
                            stmt.setString(2, fqni);
                            stmt.setString(3, SYMBOL_CATEGORY_CONSTANT);
                            stmt.setString(4, resolveRootKind(schema));
                            stmt.setBoolean(5, isUnsignedSchema(schema));
                            stmt.setBoolean(6, isExactDecimalSchema(schema));
                            setNullableString(stmt, 7, resolveNumericCapacityText(schema));
                            setNullableString(stmt, 8, resolveValueTemporalQualifier(value, schema));
                            setNullableString(stmt, 9, resolveIanaZone(value));
                            setNullableString(stmt, 10, resolveExactNumericText(value));
                            stmt.setString(11, StvnCompiler.toCanonicalString(value));
                            stmt.addBatch();
                        }
                        stmt.executeBatch();
                    }
                }

                conn.commit();
            } catch (RuntimeException | Error e) {
                conn.rollback();
                throw e;
            } catch (SQLException e) {
                conn.rollback();
                if (e.getSQLState() != null && e.getSQLState().startsWith("23")) {
                    throw new DuplicateIndexException("Duplicate index violation for schema: " + metadata.schemaName(), e);
                }
                throw new RuntimeException("Database error saving schema index: " + metadata.schemaName(), e);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to obtain database connection", e);
        }
    }

    private static void assertNonPreludeSymbolFqni(String fqni) {
        StvnDefsCatalog prelude = StvnPrelude.preludeCatalog();
        if (fqni.equals(StvnVocabulary.PRELUDE_PACKAGE)
            || fqni.startsWith(PRELUDE_TYPIC_NAMESPACE_PREFIX)
            || fqni.startsWith(PRELUDE_VALUE_NAMESPACE_PREFIX)
            || prelude.nominalTypes().containsKey(fqni)
            || prelude.findConstant(fqni).isPresent()) {
            throw new IllegalStateException(
                "Standard Library Prelude symbol is prohibited in schema_symbol_catalog: " + fqni
            );
        }
    }

    private static void setNullableString(PreparedStatement stmt, int index, @Nullable String value)
            throws SQLException {
        if (value == null) {
            stmt.setNull(index, Types.VARCHAR);
        } else {
            stmt.setString(index, value);
        }
    }

    private static String resolveRootKind(StvnSchema schema) {
        return switch (schema) {
            case StvnSchema.BooleanSchema ignored -> StvnVocabulary.TYPE_BOOLEAN;
            case StvnSchema.IntSchema ignored -> StvnVocabulary.TYPE_INT;
            case StvnSchema.FloatSchema ignored -> StvnVocabulary.TYPE_FLOAT;
            case StvnSchema.StringSchema ignored -> StvnVocabulary.TYPE_STRING;
            case StvnSchema.TimeEpochSchema ignored -> StvnVocabulary.TYPE_TIME_EPOCH;
            case StvnSchema.DateTimeSchema ignored -> StvnVocabulary.TYPE_DATE_TIME;
            case StvnSchema.EnumSchema ignored -> StvnVocabulary.TYPE_ENUM;
            case StvnSchema.EnumSubsetSchema ignored -> StvnVocabulary.TYPE_ENUM;
            case StvnSchema.TupleSchema ignored -> StvnVocabulary.TYPE_TUPLE;
            case StvnSchema.OptionSchema ignored -> StvnVocabulary.TYPE_OPTION;
            case StvnSchema.EitherSchema ignored -> StvnVocabulary.TYPE_EITHER;
            case StvnSchema.UnionSchema ignored -> StvnVocabulary.TYPE_UNION;
            case StvnSchema.SeqSchema ignored -> StvnVocabulary.TYPE_SEQ;
            case StvnSchema.SetSchema ignored -> StvnVocabulary.TYPE_SET;
            case StvnSchema.MapSchema ignored -> StvnVocabulary.TYPE_MAP;
            case StvnSchema.PoisonedSchema ignored -> ROOT_KIND_POISONED;
        };
    }

    private static boolean isUnsignedSchema(StvnSchema schema) {
        return schema instanceof StvnSchema.IntSchema intSchema && intSchema.unsigned();
    }

    private static boolean isExactDecimalSchema(StvnSchema schema) {
        return schema instanceof StvnSchema.FloatSchema floatSchema
            && floatSchema.representation() == StvnSchema.FloatRepresentation.EXACT_DECIMAL;
    }

    private static @Nullable String resolveNumericCapacityText(StvnSchema schema) {
        return switch (schema) {
            case StvnSchema.IntSchema intSchema -> intSchema.bitWidth().toString(10);
            case StvnSchema.FloatSchema floatSchema -> switch (floatSchema.representation()) {
                case IEEE_32 -> "32";
                case IEEE_64 -> "64";
                case EXACT_DECIMAL -> floatSchema.exactMaxDigits().toString(10);
            };
            case StvnSchema.TimeEpochSchema epochSchema -> epochSchema.scale().bitWidth().toString(10);
            default -> null;
        };
    }

    private static @Nullable String resolveSchemaTemporalQualifier(StvnSchema schema) {
        return switch (schema) {
            case StvnSchema.TimeEpochSchema epochSchema -> mapTemporalScaleKeyword(epochSchema.scale());
            case StvnSchema.DateTimeSchema dateTimeSchema -> mapDateTimeModeKeyword(dateTimeSchema.mode());
            default -> null;
        };
    }

    private static @Nullable String resolveValueTemporalQualifier(StvnValue value, StvnSchema schema) {
        return switch (value) {
            case StvnValue.StvnTimeEpoch epochValue -> mapTemporalScaleKeyword(epochValue.scale());
            case StvnValue.StvnDateTime dateTimeValue -> mapDateTimeModeKeyword(dateTimeValue.mode());
            default -> resolveSchemaTemporalQualifier(schema);
        };
    }

    private static @Nullable String resolveIanaZone(StvnValue value) {
        if (value instanceof StvnValue.StvnDateTime dateTimeValue) {
            return dateTimeValue.zone().map(ZoneId::getId).orElse(null);
        }
        return null;
    }

    private static @Nullable String resolveExactNumericText(StvnValue value) {
        return switch (value) {
            case StvnValue.StvnInt intValue -> intValue.value().toString(10);
            case StvnValue.StvnFloat floatValue -> {
                if (floatValue.specialKind() != Ieee754SpecialKind.FINITE || floatValue.negativeZero()) {
                    throw new IllegalStateException(
                        "Prohibited non-finite or signed negative-zero float state in Canonical IR"
                    );
                }
                yield floatValue.decimalValue().toPlainString();
            }
            case StvnValue.StvnTimeEpoch epochValue -> epochValue.epochTicks().toString(10);
            default -> null;
        };
    }

    private static String mapTemporalScaleKeyword(StvnSchema.TemporalScale scale) {
        return switch (scale) {
            case NS -> StvnVocabulary.FACET_KW_SCALE_NS;
            case US -> StvnVocabulary.FACET_KW_SCALE_US;
            case MS -> StvnVocabulary.FACET_KW_SCALE_MS;
            case S -> StvnVocabulary.FACET_KW_SCALE_S;
        };
    }

    private static String mapDateTimeModeKeyword(StvnSchema.DateTimeMode mode) {
        return switch (mode) {
            case OFFSET -> StvnVocabulary.FACET_KW_OFFSET;
            case ZONED -> StvnVocabulary.FACET_KW_ZONED;
            case AUDITED -> StvnVocabulary.FACET_KW_AUDITED;
        };
    }

    @Override
    public boolean existsByHash(String casHash) {
        String sql = "SELECT 1 FROM version_catalog WHERE cas_hash = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, casHash);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Database error checking existence of hash: " + casHash, e);
        }
    }

    @Override
    public Optional<SchemaMetadata> findByShape(String schemaName, String shapeSignature) {
        String sql = "SELECT schema_name, domain, shape_signature, cas_hash FROM version_catalog WHERE schema_name = ? AND shape_signature = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, schemaName);
            stmt.setString(2, shapeSignature);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new SchemaMetadata(
                        rs.getString("schema_name"),
                        rs.getString("shape_signature"),
                        rs.getString("cas_hash"),
                        rs.getString("domain")
                    ));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Database error finding schema by shape: " + schemaName, e);
        }
    }

    @Override
    public Optional<SchemaMetadata> findBySchemaName(String schemaName) {
        String sql = "SELECT schema_name, domain, shape_signature, cas_hash FROM version_catalog WHERE schema_name = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, schemaName);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new SchemaMetadata(
                        rs.getString("schema_name"),
                        rs.getString("shape_signature"),
                        rs.getString("cas_hash"),
                        rs.getString("domain")
                    ));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Database error finding schema by name: " + schemaName, e);
        }
    }

    @Override
    public Optional<SchemaMetadata> findByCasHash(String casHash) {
        String sql = "SELECT schema_name, domain, shape_signature, cas_hash FROM version_catalog WHERE cas_hash = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, casHash);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new SchemaMetadata(
                        rs.getString("schema_name"),
                        rs.getString("shape_signature"),
                        rs.getString("cas_hash"),
                        rs.getString("domain")
                    ));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Database error finding schema by hash: " + casHash, e);
        }
    }
}
