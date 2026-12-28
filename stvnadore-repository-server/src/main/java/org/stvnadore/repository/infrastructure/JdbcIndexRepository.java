package org.stvnadore.repository.infrastructure;

import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.StvnSchemaHasher;
import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.core.ir.StvnValue.Ieee754SpecialKind;
import org.stvnadore.core.stdlib.StvnPrelude;
import org.stvnadore.core.stdlib.StvnRepoApi;
import org.stvnadore.core.stdlib.StvnRepoApi.SymbolRootKind;
import org.stvnadore.repository.domain.AuthPrincipal;
import org.stvnadore.repository.domain.DuplicateIndexException;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.domain.WireSchemaMatch;
import org.stvnadore.repository.ports.IndexRepositoryPort;
import org.stvnadore.repository.protocol.CatalogPage;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;
import org.stvnadore.repository.protocol.SchemaDetail;
import org.stvnadore.repository.protocol.SymbolCategory;
import org.stvnadore.repository.protocol.SymbolSummary;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * ANSI SQL implementation of {@link IndexRepositoryPort} compatible across PostgreSQL 15+ and H2
 * ({@code MODE=PostgreSQL}).
 * <p>
 * Persists catalog entries, supersession lineage, source audit events, lossless CPU-bias-free Pure-IR
 * symbol projections, and per-{@code :Type} Strategy {@code 0x06}/{@code 0x07} wire digests within
 * atomic JDBC transactions.
 *
 * @since 2.0.0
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
    private static final String REPO_ROOT_PACKAGE = StvnVocabulary.SIGIL_TYPIC + "org/stvnadore/repo";
    private static final String REPO_TYPIC_NAMESPACE_PREFIX = REPO_ROOT_PACKAGE + "/";
    private static final String REPO_VALUE_NAMESPACE_PREFIX = StvnVocabulary.SIGIL_VALUE + "org/stvnadore/repo/";

    private static final String SELECT_CATALOG_COLUMNS =
        "SELECT schema_name, domain, shape_signature, cas_hash, supersedes_cas_hash, created_at FROM version_catalog";

    private static final String INSERT_SYMBOL_SQL =
        "INSERT INTO schema_symbol_catalog ("
            + "schema_name, symbol_fqni, symbol_category, root_kind, is_unsigned, is_exact_decimal, "
            + "numeric_capacity_text, temporal_qualifier, iana_zone, exact_numeric_text, canonical_value_text, "
            + "type_sha256, type_uuid_v8"
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private final DataSource dataSource;

    /**
     * Constructs a {@link JdbcIndexRepository} backed by {@code dataSource}.
     *
     * @param dataSource configured JDBC {@link DataSource}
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
        save(
            metadata,
            sourceText,
            defsCatalog,
            EVENT_PUBLISHED,
            Optional.empty(),
            AuthPrincipal.ANONYMOUS.principalId()
        );
    }

    @Override
    public void save(
            SchemaMetadata metadata,
            String sourceText,
            StvnDefsCatalog defsCatalog,
            String eventType,
            Optional<String> previousCasHash,
            String principalId
    ) throws DuplicateIndexException {
        String insertCatalogSql =
            "INSERT INTO version_catalog ("
                + "schema_name, domain, shape_signature, cas_hash, supersedes_cas_hash, created_at, updated_at"
                + ") VALUES (?, ?, ?, ?, ?, ?, ?)";
        String insertAuditSql =
            "INSERT INTO schema_source_audit ("
                + "schema_name, cas_hash, source_text, event_type, previous_cas_hash, principal_id, created_at"
                + ") VALUES (?, ?, ?, ?, ?, ?, ?)";

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement stmt = conn.prepareStatement(insertCatalogSql)) {
                    stmt.setString(1, metadata.schemaName());
                    stmt.setString(2, metadata.domain());
                    stmt.setString(3, metadata.shapeSignature());
                    stmt.setString(4, metadata.casHash());
                    setOptionalString(stmt, 5, metadata.supersedesCasHash());
                    stmt.setObject(6, metadata.createdAt());
                    stmt.setObject(7, metadata.createdAt());
                    stmt.executeUpdate();
                }

                try (PreparedStatement stmt = conn.prepareStatement(insertAuditSql)) {
                    stmt.setString(1, metadata.schemaName());
                    stmt.setString(2, metadata.casHash());
                    stmt.setString(3, sourceText);
                    stmt.setString(4, eventType);
                    setOptionalString(stmt, 5, previousCasHash);
                    stmt.setString(6, principalId);
                    stmt.setObject(7, metadata.createdAt());
                    stmt.executeUpdate();
                }

                insertSymbolProjections(conn, metadata.schemaName(), defsCatalog);

                conn.commit();
            } catch (RuntimeException | Error e) {
                conn.rollback();
                throw e;
            } catch (SQLException e) {
                conn.rollback();
                if (isIntegrityConstraintViolation(e)) {
                    throw new DuplicateIndexException(
                        "Duplicate index violation for schema: " + metadata.schemaName(),
                        e
                    );
                }
                throw new RuntimeException("Database error saving schema index: " + metadata.schemaName(), e);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to obtain database connection", e);
        }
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
        String sql = SELECT_CATALOG_COLUMNS + " WHERE schema_name = ? AND shape_signature = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, schemaName);
            stmt.setString(2, shapeSignature);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapSchemaMetadata(rs));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Database error finding schema by shape: " + schemaName, e);
        }
    }

    @Override
    public Optional<SchemaMetadata> findBySchemaName(String schemaName) {
        String sql = SELECT_CATALOG_COLUMNS + " WHERE schema_name = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, schemaName);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapSchemaMetadata(rs));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Database error finding schema by name: " + schemaName, e);
        }
    }

    @Override
    public Optional<SchemaMetadata> findByCasHash(String casHash) {
        String sql = SELECT_CATALOG_COLUMNS + " WHERE cas_hash = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, casHash);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapSchemaMetadata(rs));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Database error finding schema by hash: " + casHash, e);
        }
    }

    @Override
    public CatalogPage listSchemas(Optional<String> domain, Optional<String> query, int limit, int offset) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<String> params = new ArrayList<>();
        if (domain.isPresent() && !domain.get().isBlank()) {
            where.append(" AND domain = ?");
            params.add(domain.get().trim());
        }
        if (query.isPresent() && !query.get().isBlank()) {
            where.append(" AND LOWER(schema_name) LIKE ? ESCAPE '\\'");
            params.add("%" + escapeLikePattern(query.get().trim().toLowerCase(Locale.ROOT)) + "%");
        }

        String countSql = "SELECT COUNT(*) FROM version_catalog" + where;
        String pageSql = SELECT_CATALOG_COLUMNS + where + " ORDER BY domain ASC, schema_name ASC LIMIT ? OFFSET ?";

        try (Connection conn = dataSource.getConnection()) {
            int totalCount = 0;
            try (PreparedStatement countStmt = conn.prepareStatement(countSql)) {
                for (int i = 0; i < params.size(); i++) {
                    countStmt.setString(i + 1, params.get(i));
                }
                try (ResultSet rs = countStmt.executeQuery()) {
                    if (rs.next()) {
                        totalCount = rs.getInt(1);
                    }
                }
            }

            List<SchemaCatalogEntry> items = new ArrayList<>();
            try (PreparedStatement pageStmt = conn.prepareStatement(pageSql)) {
                int idx = 1;
                for (String param : params) {
                    pageStmt.setString(idx++, param);
                }
                pageStmt.setInt(idx++, limit);
                pageStmt.setInt(idx, offset);
                try (ResultSet rs = pageStmt.executeQuery()) {
                    while (rs.next()) {
                        items.add(mapSchemaMetadata(rs).toCatalogEntry());
                    }
                }
            }
            return new CatalogPage(items, totalCount, limit, offset);
        } catch (SQLException e) {
            throw new RuntimeException("Database error listing catalog schemas", e);
        }
    }

    @Override
    public Optional<SchemaDetail> findSchemaDetail(String schemaName) {
        Optional<SchemaMetadata> metaOpt = findBySchemaName(schemaName);
        if (metaOpt.isEmpty()) {
            return Optional.empty();
        }
        SchemaMetadata metadata = metaOpt.get();
        String reverseLineageSql =
            "SELECT cas_hash FROM version_catalog WHERE supersedes_cas_hash = ? ORDER BY created_at ASC, schema_name ASC";
        String symbolsSql =
            "SELECT symbol_fqni, symbol_category, root_kind, type_sha256, type_uuid_v8 "
                + "FROM schema_symbol_catalog WHERE schema_name = ? ORDER BY symbol_fqni ASC";

        try (Connection conn = dataSource.getConnection()) {
            List<String> supersededBy = new ArrayList<>();
            try (PreparedStatement stmt = conn.prepareStatement(reverseLineageSql)) {
                stmt.setString(1, metadata.casHash());
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        Optional.ofNullable(rs.getString("cas_hash")).ifPresent(supersededBy::add);
                    }
                }
            }

            List<SymbolSummary> symbols = new ArrayList<>();
            try (PreparedStatement stmt = conn.prepareStatement(symbolsSql)) {
                stmt.setString(1, schemaName);
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        String fqni = requireColumn(rs, "symbol_fqni");
                        String categoryRaw = requireColumn(rs, "symbol_category");
                        String rootKindRaw = requireColumn(rs, "root_kind");
                        SymbolCategory category = SYMBOL_CATEGORY_TYPE.equals(categoryRaw)
                            ? SymbolCategory.TYPE
                            : SymbolCategory.CONSTANT;
                        SymbolRootKind rootKind = SymbolRootKind.fromVocabularyTypeToken(rootKindRaw)
                            .orElseThrow(() -> new IllegalStateException(
                                "Unrecognized root_kind token in schema_symbol_catalog: " + rootKindRaw
                            ));
                        Optional<String> typeSha256 = Optional.ofNullable(rs.getString("type_sha256"));
                        Optional<String> typeUuidV8 = Optional.ofNullable(rs.getString("type_uuid_v8"));
                        symbols.add(new SymbolSummary(fqni, category, rootKind, typeSha256, typeUuidV8));
                    }
                }
            }

            return Optional.of(new SchemaDetail(metadata.toCatalogEntry(), supersededBy, symbols));
        } catch (SQLException e) {
            throw new RuntimeException("Database error reading schema detail for: " + schemaName, e);
        }
    }

    @Override
    public List<WireSchemaMatch> findByWireSha256(String typeSha256, Optional<String> domain, Optional<String> fqni) {
        return queryByWireColumn("type_sha256", typeSha256.toLowerCase(Locale.ROOT), domain, fqni);
    }

    @Override
    public List<WireSchemaMatch> findByWireUuid(String typeUuidV8, Optional<String> domain, Optional<String> fqni) {
        return queryByWireColumn("type_uuid_v8", typeUuidV8.toLowerCase(Locale.ROOT), domain, fqni);
    }

    @Override
    public boolean hasSupersedingChildren(String casHash) {
        String sql = "SELECT 1 FROM version_catalog WHERE supersedes_cas_hash = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, casHash);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Database error checking child supersession references for: " + casHash, e);
        }
    }

    @Override
    public boolean rebindSandboxSchema(
            SchemaMetadata updatedMetadata,
            String expectedOldCasHash,
            String sourceText,
            StvnDefsCatalog defsCatalog,
            String principalId
    ) throws DuplicateIndexException {
        String updateCatalogSql =
            "UPDATE version_catalog "
                + "SET domain = ?, shape_signature = ?, cas_hash = ?, supersedes_cas_hash = ?, updated_at = ? "
                + "WHERE schema_name = ? AND cas_hash = ?";
        String deleteSymbolsSql = "DELETE FROM schema_symbol_catalog WHERE schema_name = ?";
        String insertAuditSql =
            "INSERT INTO schema_source_audit ("
                + "schema_name, cas_hash, source_text, event_type, previous_cas_hash, principal_id, created_at"
                + ") VALUES (?, ?, ?, ?, ?, ?, ?)";

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                int updatedRows;
                try (PreparedStatement stmt = conn.prepareStatement(updateCatalogSql)) {
                    stmt.setString(1, updatedMetadata.domain());
                    stmt.setString(2, updatedMetadata.shapeSignature());
                    stmt.setString(3, updatedMetadata.casHash());
                    setOptionalString(stmt, 4, updatedMetadata.supersedesCasHash());
                    stmt.setObject(5, updatedMetadata.createdAt());
                    stmt.setString(6, updatedMetadata.schemaName());
                    stmt.setString(7, expectedOldCasHash);
                    updatedRows = stmt.executeUpdate();
                }

                if (updatedRows == 0) {
                    conn.rollback();
                    return false;
                }

                try (PreparedStatement stmt = conn.prepareStatement(deleteSymbolsSql)) {
                    stmt.setString(1, updatedMetadata.schemaName());
                    stmt.executeUpdate();
                }

                insertSymbolProjections(conn, updatedMetadata.schemaName(), defsCatalog);

                try (PreparedStatement stmt = conn.prepareStatement(insertAuditSql)) {
                    stmt.setString(1, updatedMetadata.schemaName());
                    stmt.setString(2, updatedMetadata.casHash());
                    stmt.setString(3, sourceText);
                    stmt.setString(4, EVENT_SANDBOX_REBIND);
                    stmt.setString(5, expectedOldCasHash);
                    stmt.setString(6, principalId);
                    stmt.setObject(7, updatedMetadata.createdAt());
                    stmt.executeUpdate();
                }

                conn.commit();
                return true;
            } catch (RuntimeException | Error e) {
                conn.rollback();
                throw e;
            } catch (SQLException e) {
                conn.rollback();
                if (isIntegrityConstraintViolation(e)) {
                    throw new DuplicateIndexException(
                        "Duplicate CAS hash collision during sandbox rebind for: " + updatedMetadata.schemaName(),
                        e
                    );
                }
                throw new RuntimeException(
                    "Database error rebinding sandbox schema: " + updatedMetadata.schemaName(),
                    e
                );
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to obtain database connection for sandbox rebind", e);
        }
    }

    @Override
    public int resetSandboxCatalog() {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                int count = 0;
                try (PreparedStatement countStmt = conn.prepareStatement("SELECT COUNT(*) FROM version_catalog");
                     ResultSet rs = countStmt.executeQuery()) {
                    if (rs.next()) {
                        count = rs.getInt(1);
                    }
                }
                try (PreparedStatement delSymbols = conn.prepareStatement("DELETE FROM schema_symbol_catalog")) {
                    delSymbols.executeUpdate();
                }
                try (PreparedStatement delAudit = conn.prepareStatement("DELETE FROM schema_source_audit")) {
                    delAudit.executeUpdate();
                }
                try (PreparedStatement clearLineage =
                         conn.prepareStatement("UPDATE version_catalog SET supersedes_cas_hash = NULL")) {
                    clearLineage.executeUpdate();
                }
                try (PreparedStatement delCatalog = conn.prepareStatement("DELETE FROM version_catalog")) {
                    delCatalog.executeUpdate();
                }
                conn.commit();
                return count;
            } catch (RuntimeException | Error e) {
                conn.rollback();
                throw e;
            } catch (SQLException e) {
                conn.rollback();
                throw new RuntimeException("Database error resetting sandbox catalog", e);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to obtain database connection for sandbox reset", e);
        }
    }

    @Override
    public boolean isHealthy() {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement("SELECT 1");
             ResultSet rs = stmt.executeQuery()) {
            return rs.next();
        } catch (SQLException e) {
            return false;
        }
    }

    private List<WireSchemaMatch> queryByWireColumn(
            String columnName,
            String digestValue,
            Optional<String> domain,
            Optional<String> fqni
    ) {
        StringBuilder sql = new StringBuilder(
            "SELECT vc.schema_name, vc.domain, vc.shape_signature, vc.cas_hash, "
                + "vc.supersedes_cas_hash, vc.created_at, sc.symbol_fqni "
                + "FROM version_catalog vc "
                + "JOIN schema_symbol_catalog sc ON vc.schema_name = sc.schema_name "
                + "WHERE sc.symbol_category = 'TYPE' AND sc." + columnName + " = ?"
        );
        List<String> extraParams = new ArrayList<>();
        if (domain.isPresent() && !domain.get().isBlank()) {
            sql.append(" AND vc.domain = ?");
            extraParams.add(domain.get().trim());
        }
        if (fqni.isPresent() && !fqni.get().isBlank()) {
            sql.append(" AND sc.symbol_fqni = ?");
            extraParams.add(fqni.get().trim());
        }
        sql.append(" ORDER BY vc.schema_name ASC, sc.symbol_fqni ASC");

        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql.toString())) {
            stmt.setString(1, digestValue);
            for (int i = 0; i < extraParams.size(); i++) {
                stmt.setString(i + 2, extraParams.get(i));
            }
            Map<String, WireSchemaMatch> distinctBySchema = new LinkedHashMap<>();
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    SchemaMetadata meta = mapSchemaMetadata(rs);
                    String matchedFqni = requireColumn(rs, "symbol_fqni");
                    distinctBySchema.putIfAbsent(
                        meta.schemaName(),
                        new WireSchemaMatch(meta.toCatalogEntry(), matchedFqni)
                    );
                }
            }
            return List.copyOf(distinctBySchema.values());
        } catch (SQLException e) {
            throw new RuntimeException("Database error querying wire digest (" + columnName + "): " + digestValue, e);
        }
    }

    private static void insertSymbolProjections(
            Connection conn,
            String schemaName,
            StvnDefsCatalog defsCatalog
    ) throws SQLException {
        if (defsCatalog.nominalTypes().isEmpty() && defsCatalog.constants().isEmpty()) {
            return;
        }
        try (PreparedStatement stmt = conn.prepareStatement(INSERT_SYMBOL_SQL)) {
            for (Map.Entry<String, StvnSchema> entry : defsCatalog.nominalTypes().entrySet()) {
                String fqni = entry.getKey();
                assertNonSystemSymbolFqni(fqni);
                StvnSchema schema = entry.getValue();
                String typeSha256 = HexFormat.of().formatHex(StvnSchemaHasher.computeSha256(schema));
                String typeUuidV8 = StvnSchemaHasher.hashSchema(schema).toString().toLowerCase(Locale.ROOT);

                stmt.setString(1, schemaName);
                stmt.setString(2, fqni);
                stmt.setString(3, SYMBOL_CATEGORY_TYPE);
                stmt.setString(4, resolveRootKind(schema));
                stmt.setBoolean(5, isUnsignedSchema(schema));
                stmt.setBoolean(6, isExactDecimalSchema(schema));
                setOptionalString(stmt, 7, resolveNumericCapacityText(schema));
                setOptionalString(stmt, 8, resolveSchemaTemporalQualifier(schema));
                stmt.setNull(9, Types.VARCHAR);
                stmt.setNull(10, Types.VARCHAR);
                stmt.setNull(11, Types.VARCHAR);
                stmt.setString(12, typeSha256);
                stmt.setString(13, typeUuidV8);
                stmt.addBatch();
            }

            for (Map.Entry<String, StvnDefsCatalog.StvnConstant> entry : defsCatalog.constants().entrySet()) {
                String fqni = entry.getKey();
                assertNonSystemSymbolFqni(fqni);
                StvnDefsCatalog.StvnConstant constant = entry.getValue();
                assertNonSystemSymbolFqni(constant.fqni());
                StvnSchema schema = constant.schema();
                StvnValue value = constant.value();

                stmt.setString(1, schemaName);
                stmt.setString(2, fqni);
                stmt.setString(3, SYMBOL_CATEGORY_CONSTANT);
                stmt.setString(4, resolveRootKind(schema));
                stmt.setBoolean(5, isUnsignedSchema(schema));
                stmt.setBoolean(6, isExactDecimalSchema(schema));
                setOptionalString(stmt, 7, resolveNumericCapacityText(schema));
                setOptionalString(stmt, 8, resolveValueTemporalQualifier(value, schema));
                setOptionalString(stmt, 9, resolveIanaZone(value));
                setOptionalString(stmt, 10, resolveExactNumericText(value));
                stmt.setString(11, StvnCompiler.toCanonicalString(value));
                stmt.setNull(12, Types.VARCHAR);
                stmt.setNull(13, Types.VARCHAR);
                stmt.addBatch();
            }
            stmt.executeBatch();
        }
    }

    private static void assertNonSystemSymbolFqni(String fqni) {
        StvnDefsCatalog prelude = StvnPrelude.preludeCatalog();
        StvnDefsCatalog repoApi = StvnRepoApi.repoApiCatalog();
        if (StvnRepoApi.isBundledSystemSymbolFqni(fqni)
            || StvnRepoApi.isBundledSystemUsePackageTarget(fqni)
            || fqni.equals(StvnVocabulary.PRELUDE_PACKAGE)
            || fqni.equals(REPO_ROOT_PACKAGE)
            || fqni.startsWith(PRELUDE_TYPIC_NAMESPACE_PREFIX)
            || fqni.startsWith(PRELUDE_VALUE_NAMESPACE_PREFIX)
            || fqni.startsWith(REPO_TYPIC_NAMESPACE_PREFIX)
            || fqni.startsWith(REPO_VALUE_NAMESPACE_PREFIX)
            || prelude.nominalTypes().containsKey(fqni)
            || prelude.findConstant(fqni).isPresent()
            || repoApi.nominalTypes().containsKey(fqni)
            || repoApi.findConstant(fqni).isPresent()) {
            throw new IllegalStateException(
                "Bundled system symbol is prohibited in schema_symbol_catalog: " + fqni
            );
        }
    }

    private static SchemaMetadata mapSchemaMetadata(ResultSet rs) throws SQLException {
        return new SchemaMetadata(
            requireColumn(rs, "schema_name"),
            requireColumn(rs, "shape_signature"),
            requireColumn(rs, "cas_hash"),
            requireColumn(rs, "domain"),
            Optional.ofNullable(rs.getString("supersedes_cas_hash")),
            readUtcTimestamp(rs, "created_at"),
            0
        );
    }

    private static String requireColumn(ResultSet rs, String column) throws SQLException {
        return Optional.ofNullable(rs.getString(column))
            .orElseThrow(() -> new SQLException("Unexpected NULL value in NOT NULL column: " + column));
    }

    private static OffsetDateTime readUtcTimestamp(ResultSet rs, String column) throws SQLException {
        return Optional.ofNullable(rs.getObject(column, OffsetDateTime.class))
            .map(ts -> ts.withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS))
            .orElseGet(() -> OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS));
    }

    private static void setOptionalString(PreparedStatement stmt, int index, Optional<String> value)
            throws SQLException {
        if (value.isPresent()) {
            stmt.setString(index, value.get());
        } else {
            stmt.setNull(index, Types.VARCHAR);
        }
    }

    private static boolean isIntegrityConstraintViolation(SQLException ex) {
        return Optional.ofNullable(ex.getSQLState())
            .map(state -> state.startsWith("23"))
            .orElse(false);
    }

    private static String escapeLikePattern(String raw) {
        return raw
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_");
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

    private static Optional<String> resolveNumericCapacityText(StvnSchema schema) {
        return switch (schema) {
            case StvnSchema.IntSchema intSchema -> Optional.of(intSchema.bitWidth().toString(10));
            case StvnSchema.FloatSchema floatSchema -> Optional.of(switch (floatSchema.representation()) {
                case IEEE_32 -> "32";
                case IEEE_64 -> "64";
                case EXACT_DECIMAL -> floatSchema.exactMaxDigits().toString(10);
            });
            case StvnSchema.TimeEpochSchema epochSchema -> Optional.of(epochSchema.scale().bitWidth().toString(10));
            default -> Optional.empty();
        };
    }

    private static Optional<String> resolveSchemaTemporalQualifier(StvnSchema schema) {
        return switch (schema) {
            case StvnSchema.TimeEpochSchema epochSchema -> Optional.of(mapTemporalScaleKeyword(epochSchema.scale()));
            case StvnSchema.DateTimeSchema dateTimeSchema -> Optional.of(mapDateTimeModeKeyword(dateTimeSchema.mode()));
            default -> Optional.empty();
        };
    }

    private static Optional<String> resolveValueTemporalQualifier(StvnValue value, StvnSchema schema) {
        return switch (value) {
            case StvnValue.StvnTimeEpoch epochValue -> Optional.of(mapTemporalScaleKeyword(epochValue.scale()));
            case StvnValue.StvnDateTime dateTimeValue -> Optional.of(mapDateTimeModeKeyword(dateTimeValue.mode()));
            default -> resolveSchemaTemporalQualifier(schema);
        };
    }

    private static Optional<String> resolveIanaZone(StvnValue value) {
        if (value instanceof StvnValue.StvnDateTime dateTimeValue) {
            return dateTimeValue.zone().map(ZoneId::getId);
        }
        return Optional.empty();
    }

    private static Optional<String> resolveExactNumericText(StvnValue value) {
        return switch (value) {
            case StvnValue.StvnInt intValue -> Optional.of(intValue.value().toString(10));
            case StvnValue.StvnFloat floatValue -> {
                if (floatValue.specialKind() != Ieee754SpecialKind.FINITE || floatValue.negativeZero()) {
                    throw new IllegalStateException(
                        "Prohibited non-finite or signed negative-zero float state in Canonical IR"
                    );
                }
                yield Optional.of(floatValue.decimalValue().toPlainString());
            }
            case StvnValue.StvnTimeEpoch epochValue -> Optional.of(epochValue.epochTicks().toString(10));
            default -> Optional.empty();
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
}
