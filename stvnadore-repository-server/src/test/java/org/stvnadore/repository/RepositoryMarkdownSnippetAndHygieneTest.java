package org.stvnadore.repository;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnDiagnostic.DiagnosticSeverity;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.repository.infrastructure.StvnCasPackager;
import org.stvnadore.repository.infrastructure.TokenRegistryAuthAdapter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Permanent reactor-wide Markdown hygiene, {@code ```stvn} snippet-compilation, CAS envelope
 * round-trip, and {@code schema.sql} DDL parity gate across every tracked {@code .md} document in
 * {@code ij_stvnadore_repository} (excluding {@code .git/**}, {@code temp/**}, {@code target/**},
 * and {@code build/**}).
 *
 * @since 2.0.1
 */
class RepositoryMarkdownSnippetAndHygieneTest {

    private static final Path REPO_ROOT = resolveRepoRoot();
    private static final Path SCHEMA_SQL_PATH =
        REPO_ROOT.resolve("stvnadore-repository-server/src/main/resources/schema.sql");
    private static final Pattern STVN_BLOCK_PATTERN = Pattern.compile("```stvn\\s*\\n(.*?)```", Pattern.DOTALL);
    private static final Pattern SQL_BLOCK_PATTERN = Pattern.compile("```sql\\s*\\n(.*?)```", Pattern.DOTALL);
    private static final Pattern FOREIGN_CODE_BLOCK_PATTERN =
        Pattern.compile("```(?!stvn\\b|mermaid\\b)[a-zA-Z0-9_+-]+\\s*\\n(.*?)```", Pattern.DOTALL);
    private static final Pattern MERMAID_BLOCK_PATTERN = Pattern.compile("```mermaid\\s*\\n(.*?)```", Pattern.DOTALL);
    private static final Pattern HEADING_PATTERN = Pattern.compile("(?m)^(#{1,6}\\s+.*)$");
    private static final Pattern NEGATIVE_HEADING_PATTERN =
        Pattern.compile("(?i)\\b(?:TRAP(?:\\s+\\d+)?|Invalid|Anti-Pattern|Negative\\s+Test\\s+Cases)\\b");
    private static final Pattern FILENAME_HINT_PATTERN =
        Pattern.compile("//\\s*(?:[A-Za-z0-9_ ]+:\\s*)?([a-zA-Z0-9_.-]+\\.stvn(?:_[a-z]+)?(?:\\.stvn)?)");
    private static final Pattern META_NAME_PATTERN = Pattern.compile("#name\\s+\"([a-zA-Z0-9_-]+)\"");
    private static final Pattern META_DOMAIN_PATTERN = Pattern.compile("#domain\\s+\"([a-zA-Z0-9_-]+)\"");
    private static final Pattern NEGATIVE_MARKER_PATTERN =
        Pattern.compile("(?i)(//\\s*FATAL:|//\\s*INVALID:|//\\s*Error\\b|TRAP\\s+\\d+|FATAL\\s+REJECTION)");
    private static final Pattern REJECTION_CONTEXT_PATTERN = Pattern.compile(
        "(?i)(removed|purged|excised|prohibited|rejected|legacy|anti-pattern|trap\\s+\\d+"
            + "|E025|E034|E037|E038|FENCE_DELIMITER_MISMATCH)"
    );

    private static final Pattern FORBIDDEN_1X_PROSE_PATTERN = Pattern.compile(
        "\\.stvn_(?:f|df|incl|inclf|bin|bf|bdf)\\b"
            + "|\\.stvn_cas(?!\\.stvn)|\\.cas\\.stvn\\b"
            + "|:(?:Uint[0-9]+\\b|Int(?:1|7|8|16|32|64|128)\\b|Float(?:32|64|Exact)\\b"
            + "|StringFixed\\w*|StringNonEmpty\\w*|String[0-9]+\\b"
            + "|SeqNonEmpty\\w*|SetNonEmpty\\w*|MapNonEmpty\\w*|MapInv\\w*"
            + "|DateTime(?:Offset|Zoned|Audited)\\b|Epoch(?:Seconds|Millis|Micros|Nanos)\\b)"
            + "|\\B#unit\\b|\"\"\"->|:org/stvnadore/prelude/(?:Uuid|Sha256|Email)\\b"
            + "|[0-9]+\\.[0-9]+\\.[0-9]+-SNAPSHOT|(?i:\\b" + "depr" + "ecat\\w*)"
            + "|2\\.0\\.0-PROPOSAL|RFC Proposal|\\b2/62\\b|MCT\\s*§"
            + "|\\b(?:Stvn(?:FlattenWorkspaceAction|StringCapacityUtils|TypeResolver|CanonicalDefinitionsResolver)"
            + "|DEFAULT_(?:UNBOUNDED_STRING_CAPACITY)"
            + "|openSelfDescribingBinary|UnsupportedStrategyException)\\b"
    );

    private static final Pattern CLOSED_FENCED_STRING_PATTERN =
        Pattern.compile("\"\"\"\\[([a-zA-Z0-9_-]{1,256})][ ]*\\n.*?\\[\\1]\"\"\"", Pattern.DOTALL);

    private static final Pattern CREATE_TABLE_PATTERN = Pattern.compile(
        "CREATE\\s+TABLE\\s+IF\\s+NOT\\s+EXISTS\\s+([a-zA-Z0-9_]+)\\s*\\((.*?)\\);",
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );
    private static final Pattern CREATE_INDEX_PATTERN = Pattern.compile(
        "CREATE\\s+INDEX\\s+IF\\s+NOT\\s+EXISTS\\s+([a-zA-Z0-9_]+)\\s+ON\\s+([a-zA-Z0-9_]+)\\s*\\(([^)]+)\\)\\s*;",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern AUTH_TOKENS_ASSIGNMENT_PATTERN = Pattern.compile(
        "(?:export\\s+STVN_AUTH_TOKENS|\\$env:STVN_AUTH_TOKENS)\\s*=\\s*\"([^\"]+)\""
    );
    private static final Pattern REGISTRY_TOKEN_ASSIGNMENT_PATTERN = Pattern.compile(
        "(?:export\\s+STVN_REGISTRY_TOKEN|\\$env:STVN_REGISTRY_TOKEN)\\s*=\\s*\"([^\"]+)\""
    );
    private static final Pattern H2_MEM_URL_PATTERN = Pattern.compile(
        "jdbc:h2:mem:[^\"'\\s`)]+"
    );
    private static final Pattern CODE_FENCE_BLOCK_PATTERN = Pattern.compile(
        "```[a-zA-Z0-9_+-]*\\s*\\n(.*?)```",
        Pattern.DOTALL
    );

    private static List<Path> markdownFiles = List.of();

    @TempDir
    static Path sharedTempDir = Paths.get(".");

    private static Path resolveRepoRoot() {
        Path cwd = Paths.get(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
        if (Files.exists(cwd.resolve("stvnadore-repository-server/src/main/resources/schema.sql"))) {
            return cwd;
        }
        Optional<Path> parent = Optional.ofNullable(cwd.getParent());
        if (parent.isPresent()
            && Files.exists(parent.get().resolve("stvnadore-repository-server/src/main/resources/schema.sql"))) {
            return parent.get();
        }
        Path nested = cwd.resolve("ij_stvnadore_repository");
        if (Files.exists(nested.resolve("stvnadore-repository-server/src/main/resources/schema.sql"))) {
            return nested;
        }
        throw new IllegalStateException("Unable to locate ij_stvnadore_repository root from user.dir=" + cwd);
    }

    @BeforeAll
    static void discoverMarkdownFiles() throws IOException {
        try (Stream<Path> walk = Files.walk(REPO_ROOT)) {
            markdownFiles = walk
                .filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().endsWith(".md"))
                .filter(RepositoryMarkdownSnippetAndHygieneTest::isTrackedDocumentationPath)
                .sorted(Comparator.comparing(p -> REPO_ROOT.relativize(p).toString().replace('\\', '/')))
                .toList();
        }
        assertFalse(markdownFiles.isEmpty(), "Expected tracked Markdown files in ij_stvnadore_repository");
        assertEquals(5, markdownFiles.size(),
            "Expected 5 tracked Markdown files in ij_stvnadore_repository, found: " + markdownFiles);
    }

    private static boolean isTrackedDocumentationPath(Path path) {
        Path rel = REPO_ROOT.relativize(path);
        for (Path part : rel) {
            String seg = part.toString();
            if (seg.equals(".git") || seg.equals("temp") || seg.equals("target") || seg.equals("build")) {
                return false;
            }
        }
        return true;
    }

    @Test
    @DisplayName("GATE-MD-01: Tracked Markdown files, .gitattributes, and .editorconfig enforce LF, EOF newline, zero tabs, and formatter immunity")
    void testLfEolZeroTabsAndEditorConfigProtection() throws IOException {
        List<String> violations = new ArrayList<>();

        Path editorConfig = REPO_ROOT.resolve(".editorconfig");
        assertTrue(Files.exists(editorConfig), "Missing root .editorconfig");
        byte[] ecBytes = Files.readAllBytes(editorConfig);
        assertZeroCrAndTrailingLf(".editorconfig", ecBytes, violations);
        String ecText = new String(ecBytes, StandardCharsets.UTF_8);
        assertTrue(
            ecText.contains("root = true")
                && ecText.contains("charset = utf-8")
                && ecText.contains("end_of_line = lf")
                && ecText.contains("insert_final_newline = true")
                && ecText.contains("[*.md]")
                && ecText.contains("ij_formatter_enabled = false")
                && ecText.contains("trim_trailing_whitespace = false"),
            ".editorconfig must enforce end_of_line = lf and disable IntelliJ formatter on [*.md]"
        );

        Path gitAttributes = REPO_ROOT.resolve(".gitattributes");
        assertTrue(Files.exists(gitAttributes), "Missing root .gitattributes");
        byte[] gaBytes = Files.readAllBytes(gitAttributes);
        assertZeroCrAndTrailingLf(".gitattributes", gaBytes, violations);
        String gaText = new String(gaBytes, StandardCharsets.UTF_8);
        assertTrue(
            Pattern.compile("(?m)^\\*\\s+text=auto\\s+eol=lf$").matcher(gaText).find(),
            ".gitattributes must enforce '* text=auto eol=lf'"
        );
        assertTrue(
            Pattern.compile("(?m)^\\*\\.md\\s+text\\s+eol=lf$").matcher(gaText).find(),
            ".gitattributes must enforce '*.md text eol=lf'"
        );
        assertTrue(
            Pattern.compile("(?m)^\\.editorconfig\\s+text\\s+eol=lf$").matcher(gaText).find(),
            ".gitattributes must enforce '.editorconfig text eol=lf'"
        );

        for (Path md : markdownFiles) {
            byte[] bytes = Files.readAllBytes(md);
            String rel = REPO_ROOT.relativize(md).toString().replace('\\', '/');
            assertZeroCrAndTrailingLf(rel, bytes, violations);

            String textWithoutFencedBodies = CLOSED_FENCED_STRING_PATTERN
                .matcher(new String(bytes, StandardCharsets.UTF_8))
                .replaceAll("");
            if (textWithoutFencedBodies.indexOf('\t') >= 0) {
                violations.add(rel + ": contains raw horizontal tab (0x09) outside closed STR-04 fenced string body");
            }
        }

        assertTrue(violations.isEmpty(), "Markdown/config EOL and tab hygiene violations:\n" + String.join("\n", violations));
    }

    private static void assertZeroCrAndTrailingLf(String label, byte[] bytes, List<String> violations) {
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == 0x0D) {
                violations.add(label + ": contains 0x0D (CR) byte at offset " + i);
                break;
            }
        }
        if (bytes.length > 0 && bytes[bytes.length - 1] != 0x0A) {
            violations.add(label + ": missing trailing LF (0x0A) newline at EOF");
        }
    }

    @Test
    @DisplayName("GATE-MD-02: Every fenced ```stvn block compiles with 0 errors and 0 warnings, and CAS envelopes round-trip via StvnCasPackager")
    void testAllMarkdownStvnSnippetsAndCasEnvelopesCompileDeterministically() throws IOException, NoSuchAlgorithmException {
        List<String> failures = new ArrayList<>();
        int positiveCount = 0;
        int casEnvelopeCount = 0;
        boolean verifiedRepoSpecCasPreimage = false;

        for (Path md : markdownFiles) {
            String rel = REPO_ROOT.relativize(md).toString().replace('\\', '/');
            Path fileSandbox = sharedTempDir.resolve(rel.replace('/', '_').replace('.', '_'));
            Files.createDirectories(fileSandbox);

            String content = Files.readString(md, StandardCharsets.UTF_8);
            Matcher m = STVN_BLOCK_PATTERN.matcher(content);
            int idx = 0;
            while (m.find()) {
                String raw = m.group(1);
                String prefix = content.substring(0, m.start());
                int startLine = (int) prefix.lines().count() + 1;
                String trimmed = raw.trim();
                boolean isRoot = isRootEnclosedDocument(trimmed);
                boolean isNegative = isNegativeSnippet(prefix, trimmed);

                String virtualFile = resolveVirtualFilename(trimmed, isRoot, idx);
                if (!isNegative && isRoot && (virtualFile.endsWith(".stvn_d") || virtualFile.endsWith(".stvn_di"))) {
                    Path staged = fileSandbox.resolve(virtualFile);
                    Optional<Path> parent = Optional.ofNullable(staged.getParent());
                    if (parent.isPresent()) {
                        Files.createDirectories(parent.get());
                    }
                    Files.writeString(staged, raw, StandardCharsets.UTF_8);
                }

                String toCompile = wrapFragmentIfNeeded(trimmed, isRoot, isNegative, idx);
                String effectiveFile = (!isNegative && !isRoot) ? wrappedFilename(trimmed, idx) : virtualFile;
                boolean isCasEnvelope = effectiveFile.endsWith(".stvn_cas.stvn")
                    || toCompile.contains("#domain \"stvn_cas\"");
                boolean isSystem = isCasEnvelope
                    || effectiveFile.contains(".stvn_core.")
                    || effectiveFile.contains(".stvn_ir.")
                    || effectiveFile.contains(".stvn_repo.");
                StvnParserConfig cfg = isSystem ? StvnParserConfig.SYSTEM_STRICT : StvnParserConfig.STRICT;
                var result = StvnCompiler.compileToResult(toCompile, fileSandbox.resolve(effectiveFile).toString(), cfg);

                if (isNegative) {
                    if (result.isSuccess() && !result.hasErrors()) {
                        failures.add(rel + ":" + startLine + " (block #" + idx + ") negative snippet compiled unexpectedly");
                    }
                } else {
                    positiveCount++;
                    boolean hasWarning = result.diagnostics().stream()
                        .anyMatch(d -> d.severity() == DiagnosticSeverity.WARNING);
                    if (!result.isSuccess() || result.hasErrors() || hasWarning) {
                        failures.add(rel + ":" + startLine + " (block #" + idx + ", " + effectiveFile + ") -> "
                            + result.diagnostics());
                    } else if (isCasEnvelope) {
                        casEnvelopeCount++;
                        verifyCasEnvelopeSnippet(rel, startLine, trimmed, result.document().orElseThrow(), failures);
                        if (rel.equals("docs/architecture/STVN_REPOSITORY_SPEC.md")) {
                            verifyRepoSpecAuthenticCasEnvelope(rel, startLine, trimmed, result.document().orElseThrow(), failures);
                            verifiedRepoSpecCasPreimage = true;
                        }
                    }
                }
                idx++;
            }
        }

        assertTrue(failures.isEmpty(), "Markdown STVN snippet or CAS envelope failures:\n" + String.join("\n", failures));
        assertEquals(9, positiveCount, "Expected 9 positive ```stvn blocks across ij_stvnadore_repository Markdown files");
        assertEquals(3, casEnvelopeCount, "Expected 3 .stvn_cas.stvn envelope blocks across ij_stvnadore_repository Markdown files");
        assertTrue(verifiedRepoSpecCasPreimage, "Expected STVN_REPOSITORY_SPEC.md § 3.1.2 CAS envelope preimage verification");
    }

    private static void verifyCasEnvelopeSnippet(
            String rel,
            int startLine,
            String envelopeBlock,
            StvnDocument compiledEnvelope,
            List<String> failures
    ) throws IOException {
        Optional<String> unpackedOpt = StvnCasPackager.unpackSourceText(envelopeBlock);
        if (unpackedOpt.isEmpty()) {
            failures.add(rel + ":" + startLine + " StvnCasPackager.unpackSourceText returned empty on .stvn_cas.stvn block");
            return;
        }

        StvnValue payload = compiledEnvelope.requirePayload();
        StvnValue.StvnTuple tuple = assertInstanceOf(StvnValue.StvnTuple.class, payload);
        if (tuple.elements().size() != 2
            || !(tuple.elements().get(0) instanceof StvnValue.StvnString schemaNameVal)) {
            failures.add(rel + ":" + startLine + " CAS envelope payload must be 2-element Tuple(:SchemaName :StvnDef)");
            return;
        }

        String innerSchemaName = schemaNameVal.value();
        String innerSource = unpackedOpt.get();
        Path innerVirtualPath = sharedTempDir.resolve("cas_inner").resolve(innerSchemaName);
        Optional<Path> parent = Optional.ofNullable(innerVirtualPath.getParent());
        if (parent.isPresent()) {
            Files.createDirectories(parent.get());
        }
        var innerCompile = StvnCompiler.compileToResult(innerSource, innerVirtualPath.toString(), StvnParserConfig.STRICT);
        boolean innerHasWarning = innerCompile.diagnostics().stream()
            .anyMatch(d -> d.severity() == DiagnosticSeverity.WARNING);
        if (!innerCompile.isSuccess() || innerCompile.hasErrors() || innerHasWarning) {
            failures.add(rel + ":" + startLine + " inner CAS schema '" + innerSchemaName + "' failed STRICT compile: "
                + innerCompile.diagnostics());
        }
    }

    private static void verifyRepoSpecAuthenticCasEnvelope(
            String rel,
            int startLine,
            String envelopeBlock,
            StvnDocument compiledEnvelope,
            List<String> failures
    ) throws NoSuchAlgorithmException {
        String declaredCasHash = compiledEnvelope.meta()
            .flatMap(m -> m.name())
            .orElse("");
        Optional<String> unpackedOpt = StvnCasPackager.unpackSourceText(envelopeBlock);
        if (unpackedOpt.isEmpty()) {
            return;
        }
        String innerSource = unpackedOpt.get();
        StvnValue.StvnTuple tuple = assertInstanceOf(StvnValue.StvnTuple.class, compiledEnvelope.requirePayload());
        String innerSchemaName = assertInstanceOf(StvnValue.StvnString.class, tuple.elements().get(0)).value();

        if (!"customer_profile.crm.stvn_d".equals(innerSchemaName)) {
            failures.add(rel + ":" + startLine + " expected 2-stem 'customer_profile.crm.stvn_d', found '" + innerSchemaName + "'");
            return;
        }

        String flattenedPreimage = StvnSchemaFlattener.flatten(Map.of(innerSchemaName, innerSource), innerSchemaName);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(flattenedPreimage.getBytes(StandardCharsets.UTF_8));
        String authenticCasHash = HexFormat.of().formatHex(digest);
        if (!authenticCasHash.equals(declaredCasHash)) {
            failures.add(rel + ":" + startLine + " CAS preimage SHA-256 mismatch: outer #name is '"
                + declaredCasHash + "' but flattened inner preimage hashes to '" + authenticCasHash + "'");
            return;
        }

        String expectedEnvelope = StvnCasPackager.packageEnvelope(innerSchemaName, authenticCasHash, innerSource);
        String strippedCommentEnvelope = stripLeadingLineComments(envelopeBlock).trim();
        if (!expectedEnvelope.equals(strippedCommentEnvelope)) {
            failures.add(rel + ":" + startLine + " STVN_REPOSITORY_SPEC.md § 3.1.2 envelope diverges from StvnCasPackager.packageEnvelope");
        }
    }

    @Test
    @DisplayName("GATE-MD-03 & GATE-MD-04: Prose and Mermaid blocks contain zero excised 1.x tokens, unfenced triple quotes, or HTML/newline Mermaid hazards")
    void testProseVocabularyAndMermaidHygiene() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path md : markdownFiles) {
            String rel = REPO_ROOT.relativize(md).toString().replace('\\', '/');
            String content = Files.readString(md, StandardCharsets.UTF_8);

            String positiveOnly = stripNegativeStvnBlocksPreservingLines(content);
            scanForForbidden1xTokens(rel, positiveOnly, violations);

            String stvnAndProseOnly = replaceMatchesWithBlankLines(positiveOnly, FOREIGN_CODE_BLOCK_PATTERN);
            scanForUnfencedTripleQuotes(rel, stvnAndProseOnly, violations);

            Matcher mm = MERMAID_BLOCK_PATTERN.matcher(content);
            while (mm.find()) {
                int startLine = (int) content.substring(0, mm.start()).lines().count() + 1;
                String mermaid = mm.group(1);
                if (mermaid.contains("<br")
                    || mermaid.contains("<i>")
                    || mermaid.contains("\\\"")
                    || mermaid.contains("\\n")) {
                    violations.add(rel + ":" + startLine + " Mermaid block contains forbidden <br>, <i>, \\\", or \\n escape");
                }
            }
        }
        assertTrue(violations.isEmpty(), "Markdown prose/Mermaid hygiene violations:\n" + String.join("\n", violations));
    }

    @Test
    @DisplayName("GATE-MD-05: Documented SQL DDL in STVN_REPOSITORY_SPEC.md and 01_STVN_SCHEMA_REPOSITORY_OVERVIEW.md matches stvnadore-repository-server/src/main/resources/schema.sql 1:1")
    void testSqlDdlParityAgainstSchemaSql() throws IOException {
        String schemaSql = stripSqlLineComments(Files.readString(SCHEMA_SQL_PATH, StandardCharsets.UTF_8));
        ParsedDdl canonicalDdl = parseSqlDdl(schemaSql);
        assertEquals(
            Set.of("version_catalog", "schema_source_audit", "schema_symbol_catalog"),
            canonicalDdl.tables().keySet(),
            "Expected 3 canonical tables in schema.sql"
        );
        assertEquals(8, canonicalDdl.indexes().size(), "Expected 8 canonical indexes in schema.sql");

        // 1. Verify 1:1 SQL DDL parity on STVN_REPOSITORY_SPEC.md fenced ```sql blocks
        String repoSpec = Files.readString(
            REPO_ROOT.resolve("docs/architecture/STVN_REPOSITORY_SPEC.md"),
            StandardCharsets.UTF_8
        );
        StringBuilder specSqlCombined = new StringBuilder();
        Matcher sqlMatcher = SQL_BLOCK_PATTERN.matcher(repoSpec);
        while (sqlMatcher.find()) {
            specSqlCombined.append(stripSqlLineComments(sqlMatcher.group(1))).append('\n');
        }
        ParsedDdl specDdl = parseSqlDdl(specSqlCombined.toString());
        assertEquals(
            canonicalDdl.tables().keySet(),
            specDdl.tables().keySet(),
            "STVN_REPOSITORY_SPEC.md documented SQL tables must match schema.sql"
        );
        for (var entry : canonicalDdl.tables().entrySet()) {
            String tableName = entry.getKey();
            TableDefinition expected = entry.getValue();
            TableDefinition actual = specDdl.tables().get(tableName);
            assertEquals(expected.columns(), actual.columns(),
                "STVN_REPOSITORY_SPEC.md column definitions mismatch for table '" + tableName + "'");
            assertEquals(expected.constraints(), actual.constraints(),
                "STVN_REPOSITORY_SPEC.md constraint definitions mismatch for table '" + tableName + "'");
        }
        assertEquals(
            canonicalDdl.indexes(),
            specDdl.indexes(),
            "STVN_REPOSITORY_SPEC.md CREATE INDEX definitions must match schema.sql 1:1"
        );

        // 2. Verify table, column/type, FK ON DELETE RESTRICT, and index parity on 01_STVN_SCHEMA_REPOSITORY_OVERVIEW.md
        String overviewDoc = Files.readString(
            REPO_ROOT.resolve("docs/architecture/01_STVN_SCHEMA_REPOSITORY_OVERVIEW.md"),
            StandardCharsets.UTF_8
        );
        assertFalse(overviewDoc.toUpperCase(Locale.ROOT).contains("ON DELETE CASCADE"),
            "01_STVN_SCHEMA_REPOSITORY_OVERVIEW.md must not document ON DELETE CASCADE");

        ParsedDdl overviewIndexes = parseSqlDdl(overviewDoc);
        assertEquals(
            canonicalDdl.indexes(),
            overviewIndexes.indexes(),
            "01_STVN_SCHEMA_REPOSITORY_OVERVIEW.md CREATE INDEX definitions must match schema.sql 1:1"
        );

        for (var tableEntry : canonicalDdl.tables().entrySet()) {
            String tableName = tableEntry.getKey();
            TableDefinition tableDef = tableEntry.getValue();
            String sectionHeader = "### Table: " + tableName;
            int sectionStart = overviewDoc.indexOf(sectionHeader);
            assertTrue(sectionStart >= 0,
                "01_STVN_SCHEMA_REPOSITORY_OVERVIEW.md missing section '" + sectionHeader + "'");
            int nextSection = overviewDoc.indexOf("### Table: ", sectionStart + sectionHeader.length());
            int hrBoundary = overviewDoc.indexOf("\n---", sectionStart + sectionHeader.length());
            int sectionEnd = overviewDoc.length();
            if (nextSection > sectionStart) {
                sectionEnd = Math.min(sectionEnd, nextSection);
            }
            if (hrBoundary > sectionStart) {
                sectionEnd = Math.min(sectionEnd, hrBoundary);
            }
            String tableSection = overviewDoc.substring(sectionStart, sectionEnd);

            for (var colEntry : tableDef.columnTypes().entrySet()) {
                String colName = colEntry.getKey();
                String expectedType = colEntry.getValue();
                Pattern rowPattern = Pattern.compile(
                    "\\|\\s*`" + Pattern.quote(colName) + "`\\s*\\|\\s*" + Pattern.quote(expectedType) + "\\s*\\|",
                    Pattern.CASE_INSENSITIVE
                );
                assertTrue(rowPattern.matcher(tableSection).find(),
                    "01_STVN_SCHEMA_REPOSITORY_OVERVIEW.md table '" + tableName + "' must document column `"
                        + colName + "` with SQL type `" + expectedType + "`");
            }
            for (String constraint : tableDef.constraints()) {
                if (constraint.contains("FOREIGN KEY") && constraint.contains("ON DELETE RESTRICT")) {
                    assertTrue(tableSection.contains("FOREIGN KEY") && tableSection.contains("ON DELETE RESTRICT"),
                        "01_STVN_SCHEMA_REPOSITORY_OVERVIEW.md table '" + tableName
                            + "' must document FOREIGN KEY with ON DELETE RESTRICT");
                }
                if (constraint.contains("UNIQUE (CAS_HASH)")) {
                    assertTrue(tableSection.toUpperCase(Locale.ROOT).contains("UNIQUE"),
                        "01_STVN_SCHEMA_REPOSITORY_OVERVIEW.md table '" + tableName
                            + "' must document UNIQUE constraint on cas_hash");
                }
            }
        }
    }

    @Test
    @DisplayName("GATE-MD-06: Documented STVN_AUTH_TOKENS and STVN_REGISTRY_TOKEN preimages match, H2 mem URLs carry PostgreSQL/pool flags, and code blocks avoid PowerShell empty DB_PASSWORD deletion")
    void testDocumentedAuthTokensH2UrlsAndPowerShellPasswordHygiene() throws IOException, NoSuchAlgorithmException {
        List<String> violations = new ArrayList<>();
        Set<String> documentedServerTokenDigests = new LinkedHashSet<>();
        List<Map.Entry<String, String>> documentedClientTokens = new ArrayList<>();
        int verifiedAuthTokenExamples = 0;
        int verifiedH2Urls = 0;

        for (Path md : markdownFiles) {
            String rel = REPO_ROOT.relativize(md).toString().replace('\\', '/');
            String content = Files.readString(md, StandardCharsets.UTF_8);

            Matcher authMatcher = AUTH_TOKENS_ASSIGNMENT_PATTERN.matcher(content);
            while (authMatcher.find()) {
                String spec = authMatcher.group(1);
                if (spec.contains("<") || spec.contains(">")) {
                    continue;
                }
                verifiedAuthTokenExamples++;
                try {
                    TokenRegistryAuthAdapter.fromConfigString(spec, false);
                    for (String rawEntry : spec.split(";")) {
                        String trimmed = rawEntry.trim();
                        if (trimmed.isEmpty()) {
                            continue;
                        }
                        String[] parts = trimmed.split(":");
                        if (parts.length == 3) {
                            documentedServerTokenDigests.add(parts[1].trim().toLowerCase(Locale.ROOT));
                        }
                    }
                } catch (IllegalArgumentException ex) {
                    violations.add(rel + ": invalid STVN_AUTH_TOKENS example '" + spec + "' -> " + ex.getMessage());
                }
            }

            Matcher clientTokenMatcher = REGISTRY_TOKEN_ASSIGNMENT_PATTERN.matcher(content);
            while (clientTokenMatcher.find()) {
                String rawToken = clientTokenMatcher.group(1);
                if (rawToken.contains("<") || rawToken.contains(">")) {
                    continue;
                }
                documentedClientTokens.add(Map.entry(rel, rawToken));
            }

            Matcher h2Matcher = H2_MEM_URL_PATTERN.matcher(content);
            while (h2Matcher.find()) {
                String url = h2Matcher.group();
                if (url.contains("<") || url.contains(">") || url.endsWith("...")) {
                    continue;
                }
                verifiedH2Urls++;
                String upperUrl = url.toUpperCase(Locale.ROOT);
                if (!upperUrl.contains("MODE=POSTGRESQL")
                    || !upperUrl.contains("DB_CLOSE_DELAY=-1")
                    || !upperUrl.contains("DATABASE_TO_LOWER=TRUE")) {
                    violations.add(rel + ": H2 in-memory URL missing mandatory compatibility flags: " + url);
                }
            }

            Matcher fenceMatcher = CODE_FENCE_BLOCK_PATTERN.matcher(content);
            while (fenceMatcher.find()) {
                String block = fenceMatcher.group(1);
                if (block.contains("$env:DB_PASSWORD = \"\"") || block.contains("$env:DB_PASSWORD=\"\"")) {
                    violations.add(rel + ": fenced code block assigns empty string to $env:DB_PASSWORD");
                }
            }
        }

        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        for (Map.Entry<String, String> clientTokenEntry : documentedClientTokens) {
            String rel = clientTokenEntry.getKey();
            String rawToken = clientTokenEntry.getValue();
            String clientDigest = HexFormat.of().formatHex(
                sha256.digest(rawToken.getBytes(StandardCharsets.UTF_8))
            );
            if (!documentedServerTokenDigests.contains(clientDigest)) {
                violations.add(rel + ": documented STVN_REGISTRY_TOKEN '" + rawToken
                    + "' hashes to SHA-256 '" + clientDigest
                    + "', which is absent from documented STVN_AUTH_TOKENS digests "
                    + documentedServerTokenDigests);
            }
        }

        assertTrue(verifiedAuthTokenExamples >= 3,
            "Expected at least 3 concrete STVN_AUTH_TOKENS examples in tracked Markdown, found: " + verifiedAuthTokenExamples);
        assertTrue(documentedClientTokens.size() >= 2,
            "Expected at least 2 concrete STVN_REGISTRY_TOKEN examples in tracked Markdown, found: " + documentedClientTokens.size());
        assertTrue(verifiedH2Urls >= 4,
            "Expected at least 4 concrete jdbc:h2:mem: URLs in tracked Markdown, found: " + verifiedH2Urls);
        assertTrue(violations.isEmpty(),
            "Documented configuration hygiene violations:\n" + String.join("\n", violations));
    }

    private record TableDefinition(
            Map<String, String> columns,
            Map<String, String> columnTypes,
            Set<String> constraints
    ) {
    }

    private record ParsedDdl(
            Map<String, TableDefinition> tables,
            Set<String> indexes
    ) {
    }

    private static String stripSqlLineComments(String sql) {
        return sql.replaceAll("(?m)^\\s*--.*$", "");
    }

    private static ParsedDdl parseSqlDdl(String sqlText) {
        Map<String, TableDefinition> tables = new LinkedHashMap<>();
        Matcher tm = CREATE_TABLE_PATTERN.matcher(sqlText);
        while (tm.find()) {
            String tableName = tm.group(1).toLowerCase(Locale.ROOT);
            String body = tm.group(2);
            List<String> items = splitTopLevelCommaItems(body);
            Map<String, String> columns = new LinkedHashMap<>();
            Map<String, String> columnTypes = new LinkedHashMap<>();
            Set<String> constraints = new LinkedHashSet<>();

            for (String rawItem : items) {
                String normalized = rawItem.trim().replaceAll("\\s+", " ");
                if (normalized.isEmpty()) {
                    continue;
                }
                if (normalized.toUpperCase(Locale.ROOT).startsWith("CONSTRAINT ")) {
                    constraints.add(normalizeSqlClause(normalized));
                } else {
                    int space = normalized.indexOf(' ');
                    assertTrue(space > 0, "Malformed SQL column clause: " + normalized);
                    String colName = normalized.substring(0, space).toLowerCase(Locale.ROOT);
                    String rest = normalizeSqlClause(normalized.substring(space + 1));
                    columns.put(colName, rest);
                    columnTypes.put(colName, extractSqlTypePrefix(rest));
                }
            }
            tables.put(tableName, new TableDefinition(columns, columnTypes, constraints));
        }

        Set<String> indexes = new LinkedHashSet<>();
        Matcher im = CREATE_INDEX_PATTERN.matcher(sqlText);
        while (im.find()) {
            String indexName = im.group(1).toLowerCase(Locale.ROOT);
            String tableName = im.group(2).toLowerCase(Locale.ROOT);
            String cols = im.group(3).trim().replaceAll("\\s*,\\s*", ", ").replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
            indexes.add(indexName + " ON " + tableName + " (" + cols + ")");
        }
        return new ParsedDdl(tables, indexes);
    }

    private static List<String> splitTopLevelCommaItems(String body) {
        List<String> result = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                result.add(body.substring(start, i));
                start = i + 1;
            }
        }
        if (start < body.length()) {
            result.add(body.substring(start));
        }
        return result;
    }

    private static String normalizeSqlClause(String clause) {
        return clause.trim()
            .replaceAll("\\s*\\(\\s*", " (")
            .replaceAll("\\s*\\)", ")")
            .replaceAll("([A-Za-z0-9_])\\s+\\(([0-9]+)\\)", "$1($2)")
            .replaceAll("\\s*,\\s*", ", ")
            .replaceAll("\\s+", " ")
            .toUpperCase(Locale.ROOT);
    }

    private static String extractSqlTypePrefix(String upperRest) {
        if (upperRest.startsWith("TIMESTAMP WITH TIME ZONE")) {
            return "TIMESTAMP WITH TIME ZONE";
        }
        if (upperRest.startsWith("BIGINT GENERATED ALWAYS AS IDENTITY")) {
            return "BIGINT GENERATED ALWAYS AS IDENTITY";
        }
        int space = upperRest.indexOf(' ');
        return space > 0 ? upperRest.substring(0, space) : upperRest;
    }

    private static String stripLeadingLineComments(String text) {
        int idx = 0;
        int len = text.length();
        while (idx < len) {
            while (idx < len && Character.isWhitespace(text.charAt(idx))) {
                idx++;
            }
            if (idx + 1 < len && text.charAt(idx) == '/' && text.charAt(idx + 1) == '/') {
                int nl = text.indexOf('\n', idx);
                if (nl < 0) {
                    return "";
                }
                idx = nl + 1;
            } else {
                break;
            }
        }
        return text.substring(idx);
    }

    private static boolean isRootEnclosedDocument(String trimmed) {
        String body = stripLeadingLineComments(trimmed);
        return body.startsWith("{") && body.endsWith("}");
    }

    private static boolean isNegativeSnippet(String markdownPrefix, String trimmedBlock) {
        if (NEGATIVE_MARKER_PATTERN.matcher(trimmedBlock).find()) {
            return true;
        }
        Matcher hm = HEADING_PATTERN.matcher(markdownPrefix);
        String lastHeading = "";
        int lastHeadingEnd = 0;
        while (hm.find()) {
            lastHeading = hm.group(1);
            lastHeadingEnd = hm.end();
        }
        if (!lastHeading.isEmpty() && NEGATIVE_HEADING_PATTERN.matcher(lastHeading).find()) {
            String sinceHeading = markdownPrefix.substring(lastHeadingEnd);
            boolean firstStvnUnderHeading = !sinceHeading.contains("```stvn");
            if (firstStvnUnderHeading && !trimmedBlock.contains("// VALID:")) {
                return true;
            }
        }
        return false;
    }

    private static String stripNegativeStvnBlocksPreservingLines(String content) {
        StringBuilder sb = new StringBuilder(content.length());
        Matcher m = STVN_BLOCK_PATTERN.matcher(content);
        int cursor = 0;
        while (m.find()) {
            sb.append(content, cursor, m.start());
            String prefix = content.substring(0, m.start());
            String trimmed = m.group(1).trim();
            if (isNegativeSnippet(prefix, trimmed)) {
                appendLineBreaksOnly(sb, m.group(0));
            } else {
                sb.append(m.group(0));
            }
            cursor = m.end();
        }
        sb.append(content, cursor, content.length());
        return sb.toString();
    }

    private static String replaceMatchesWithBlankLines(String content, Pattern pattern) {
        StringBuilder sb = new StringBuilder(content.length());
        Matcher m = pattern.matcher(content);
        int cursor = 0;
        while (m.find()) {
            sb.append(content, cursor, m.start());
            appendLineBreaksOnly(sb, m.group(0));
            cursor = m.end();
        }
        sb.append(content, cursor, content.length());
        return sb.toString();
    }

    private static void appendLineBreaksOnly(StringBuilder sb, String segment) {
        for (int i = 0; i < segment.length(); i++) {
            if (segment.charAt(i) == '\n') {
                sb.append('\n');
            }
        }
    }

    private static void scanForForbidden1xTokens(String rel, String positiveOnly, List<String> violations) {
        String[] lines = positiveOnly.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (REJECTION_CONTEXT_PATTERN.matcher(line).find()) {
                continue;
            }
            Matcher fm = FORBIDDEN_1X_PROSE_PATTERN.matcher(line);
            if (fm.find()) {
                violations.add(rel + ":" + (i + 1) + " forbidden 1.x/drift token '" + fm.group() + "': " + line.trim());
            }
        }
    }

    private static void scanForUnfencedTripleQuotes(String rel, String stvnAndProseOnly, List<String> violations) {
        String[] lines = stvnAndProseOnly.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (REJECTION_CONTEXT_PATTERN.matcher(line).find()) {
                continue;
            }
            int tq = 0;
            while ((tq = line.indexOf("\"\"\"", tq)) != -1) {
                boolean validOpen = (tq + 3 < line.length()) && line.charAt(tq + 3) == '[';
                boolean validClose = (tq > 0) && line.charAt(tq - 1) == ']';
                if (!validOpen && !validClose) {
                    violations.add(rel + ":" + (i + 1) + " unfenced triple-quote token: " + line.trim());
                    break;
                }
                tq += 3;
            }
        }
    }

    private static String resolveVirtualFilename(String trimmed, boolean isRoot, int idx) {
        Matcher fn = FILENAME_HINT_PATTERN.matcher(trimmed);
        if (fn.find()) {
            return fn.group(1);
        }
        String outerOnly = CLOSED_FENCED_STRING_PATTERN.matcher(trimmed).replaceAll("\"\"");
        Matcher nm = META_NAME_PATTERN.matcher(outerOnly);
        Matcher dm = META_DOMAIN_PATTERN.matcher(outerOnly);
        String stemName = nm.find() ? nm.group(1) : ("snippet_" + idx);
        String domainStem = dm.find() ? ("." + dm.group(1)) : ((!isRoot || outerOnly.contains("#domain")) ? ".spec" : "");
        if (outerOnly.contains("#kind #DEFS_INCLUDE")) {
            return stemName + domainStem + ".stvn_di";
        }
        if (outerOnly.contains("#kind #DEFS")) {
            return stemName + domainStem + ".stvn_d";
        }
        if (outerOnly.contains("#kind #BODY_INCLUDE")) {
            return stemName + domainStem + ".stvn_i";
        }
        return stemName + domainStem + ".stvn";
    }

    private static String wrapFragmentIfNeeded(String trimmed, boolean isRoot, boolean isNegative, int idx) {
        if (isNegative || isRoot) {
            return trimmed;
        }
        if ((trimmed.contains(":type") && trimmed.contains(":body"))
            || (trimmed.contains(":defs") && (trimmed.contains(":type") || trimmed.contains(":body")))) {
            return "{\n" + trimmed + "\n}";
        }
        if (trimmed.startsWith(":defs")) {
            return "{\n  :meta { #name \"snippet_" + idx + "\" #domain \"spec\" #kind #DEFS_INCLUDE }\n" + trimmed + "\n}";
        }
        return "{\n  :meta { #name \"snippet_" + idx + "\" #domain \"spec\" #kind #DEFS }\n  :defs {\n    "
            + trimmed + "\n  }\n}";
    }

    private static String wrappedFilename(String trimmed, int idx) {
        if ((trimmed.contains(":type") && trimmed.contains(":body"))
            || (trimmed.contains(":defs") && (trimmed.contains(":type") || trimmed.contains(":body")))) {
            return "snippet_" + idx + ".stvn";
        }
        if (trimmed.startsWith(":defs")) {
            return "snippet_" + idx + ".spec.stvn_di";
        }
        return "snippet_" + idx + ".spec.stvn_d";
    }
}
