package org.stvnadore.repository;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.stdlib.StvnPrelude;
import org.stvnadore.core.stdlib.StvnRepoApi;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Automated reactor-wide source and documentation hygiene gate enforcing {@link StvnVocabulary}
 * single-source-of-truth compliance across both {@code stvnadore-repository-client} and
 * {@code stvnadore-repository-server}.
 */
class StvnVocabularyHygieneTest {

    private static final Path REPO_ROOT = resolveRepoRoot();
    private static final List<Path> MAIN_JAVA_ROOTS = List.of(
        REPO_ROOT.resolve("stvnadore-repository-client/src/main/java"),
        REPO_ROOT.resolve("stvnadore-repository-server/src/main/java")
    );
    private static final List<Path> TEST_JAVA_ROOTS = List.of(
        REPO_ROOT.resolve("stvnadore-repository-client/src/test/java"),
        REPO_ROOT.resolve("stvnadore-repository-server/src/test/java")
    );
    private static final Path README_PATH = REPO_ROOT.resolve("README.md");
    private static final Path DOCS_ROOT = REPO_ROOT.resolve("docs");

    private static final Set<String> FORBIDDEN_EXACT_STRING_LITERALS = buildForbiddenExactStringLiterals();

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

    private static Set<String> buildForbiddenExactStringLiterals() {
        Set<String> forbidden = new LinkedHashSet<>(Set.of(
            ":Boolean", ":Int", ":Float", ":String", ":TimeEpoch", ":DateTime",
            ":Seq", ":Set", ":Map", ":Tuple", ":Option", ":Either", ":Union", ":Enum",
            ":MapEntry",
            ":meta", ":defs", ":type", ":body", ":include", ":package", ":use",
            "#unsigned", "#exact", "#invertible", "#preserveIndent",
            "#offset", "#zoned", "#audited", "#equatable", "#comparable",
            "#s", "#ms", "#us", "#ns",
            "#size", "#minSize", "#maxSize", "#minIncl", "#minExcl", "#maxExcl", "#maxIncl",
            "#regex", "#filterIncl", "#filterExcl", "#strip",
            "#name", "#domain", "#kind",
            "#BODY", "#DEFS", "#BODY_INCLUDE", "#DEFS_INCLUDE",
            "#TRUE", "#FALSE", "#T", "#F",
            "#Some", "#None", "#S", "#N",
            "#Left", "#Right", "#L", "#R",
            "NaN", "+Infinity", "-Infinity", "-0.0",
            ":", "#"
        ));
        forbidden.addAll(StvnPrelude.declaredPreludePackages());
        forbidden.addAll(StvnPrelude.preludeCatalog().nominalTypes().keySet());
        forbidden.addAll(StvnPrelude.preludeCatalog().constants().keySet());
        forbidden.addAll(StvnRepoApi.declaredRepoApiPackages());
        forbidden.addAll(StvnRepoApi.repoApiCatalog().nominalTypes().keySet());
        return Collections.unmodifiableSet(forbidden);
    }

    private static final Pattern INVENTED_TYPE_LITERAL_PATTERN =
        Pattern.compile(":(Value|Any|Record|Product|MapEntry)(?![A-Za-z0-9_])");

    private static final Pattern PURGED_1X_TEMPORAL_TYPE_PATTERN =
        Pattern.compile(":(DateTimeOffset|DateTimeZoned|DateTimeAudited|EpochSeconds|EpochMillis|EpochMicros|EpochNanos)(?![A-Za-z0-9_])");

    private static final Pattern PURGED_1X_FACET_PATTERN =
        Pattern.compile("#(sec|milli|micro|nano)(?![A-Za-z0-9_])");

    @Test
    @DisplayName("TC-HYGIENE-01: Zero hardcoded STVN vocabulary string literals in client and server src/main/java")
    void zeroHardcodedStvnVocabularyStringLiteralsInMainSource() throws IOException {
        assertTrue(FORBIDDEN_EXACT_STRING_LITERALS.contains(StvnVocabulary.SIGIL_TYPIC));
        assertTrue(FORBIDDEN_EXACT_STRING_LITERALS.contains(StvnVocabulary.PRELUDE_PACKAGE));
        assertTrue(FORBIDDEN_EXACT_STRING_LITERALS.contains(StvnRepoApi.REPO_API_PACKAGE));
        List<String> violations = new ArrayList<>();
        int scannedFiles = 0;

        for (Path mainRoot : MAIN_JAVA_ROOTS) {
            assertTrue(Files.isDirectory(mainRoot), "Expected main Java source directory: " + mainRoot);
            try (Stream<Path> paths = Files.walk(mainRoot)) {
                List<Path> javaFiles = paths
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .sorted()
                    .toList();
                scannedFiles += javaFiles.size();

                for (Path file : javaFiles) {
                    String source = Files.readString(file, StandardCharsets.UTF_8);
                    for (ExtractedLiteral lit : extractStringLiterals(source)) {
                        if (FORBIDDEN_EXACT_STRING_LITERALS.contains(lit.value())) {
                            violations.add(REPO_ROOT.relativize(file) + ":" + lit.line()
                                + " -> hardcoded STVN literal \"" + lit.value()
                                + "\" (use StvnVocabulary or StvnRepoApi constant instead)");
                        }
                    }
                }
            }
        }

        assertFalse(scannedFiles == 0, "Expected to scan main Java files across client and server modules");
        assertTrue(violations.isEmpty(),
            () -> "Found hardcoded STVN vocabulary string literals in src/main/java:\n"
                + String.join("\n", violations));
    }

    @Test
    @DisplayName("TC-HYGIENE-02: Zero invented (:Value, :Any, :Record, :Product, :MapEntry) or purged 1.x type literals in client and server Java sources")
    void zeroInventedOrPurged1xTypeLiteralsInSourceAndTests() throws IOException {
        List<String> violations = new ArrayList<>();
        List<Path> allRoots = new ArrayList<>();
        allRoots.addAll(MAIN_JAVA_ROOTS);
        allRoots.addAll(TEST_JAVA_ROOTS);

        for (Path root : allRoots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> paths = Files.walk(root)) {
                List<Path> javaFiles = paths
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("StvnVocabularyHygieneTest.java"))
                    .sorted()
                    .toList();

                for (Path file : javaFiles) {
                    String source = Files.readString(file, StandardCharsets.UTF_8);
                    for (ExtractedLiteral lit : extractStringLiterals(source)) {
                        Matcher inventedMatcher = INVENTED_TYPE_LITERAL_PATTERN.matcher(lit.value());
                        while (inventedMatcher.find()) {
                            violations.add(REPO_ROOT.relativize(file) + ":" + lit.line()
                                + " -> invented non-spec type literal '" + inventedMatcher.group() + "'");
                        }
                        Matcher purgedMatcher = PURGED_1X_TEMPORAL_TYPE_PATTERN.matcher(lit.value());
                        while (purgedMatcher.find()) {
                            violations.add(REPO_ROOT.relativize(file) + ":" + lit.line()
                                + " -> purged 1.x temporal type literal '" + purgedMatcher.group() + "'");
                        }
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(),
            () -> "Found invented or purged 1.x STVN type literals:\n" + String.join("\n", violations));
    }

    @Test
    @DisplayName("TC-HYGIENE-03: Zero purged 1.x tokens, invented types, or Mermaid syntax violations in README.md and docs/")
    void zeroDocumentationOrMermaidViolations() throws IOException {
        List<Path> markdownFiles = new ArrayList<>();
        if (Files.exists(README_PATH)) {
            markdownFiles.add(README_PATH);
        }
        if (Files.exists(DOCS_ROOT)) {
            try (Stream<Path> paths = Files.walk(DOCS_ROOT)) {
                paths.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".md"))
                    .sorted()
                    .forEach(markdownFiles::add);
            }
        }

        List<String> violations = new ArrayList<>();
        for (Path mdFile : markdownFiles) {
            List<String> lines = Files.readAllLines(mdFile, StandardCharsets.UTF_8);
            boolean inMermaid = false;
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                int lineNo = i + 1;

                Matcher invented = INVENTED_TYPE_LITERAL_PATTERN.matcher(line);
                if (invented.find()) {
                    violations.add(REPO_ROOT.relativize(mdFile) + ":" + lineNo + " -> invented type token " + invented.group());
                }
                Matcher purgedType = PURGED_1X_TEMPORAL_TYPE_PATTERN.matcher(line);
                if (purgedType.find()) {
                    violations.add(REPO_ROOT.relativize(mdFile) + ":" + lineNo + " -> purged 1.x temporal type " + purgedType.group());
                }
                Matcher purgedFacet = PURGED_1X_FACET_PATTERN.matcher(line);
                if (purgedFacet.find()) {
                    violations.add(REPO_ROOT.relativize(mdFile) + ":" + lineNo + " -> purged 1.x temporal facet " + purgedFacet.group());
                }

                String trimmed = line.trim();
                if (trimmed.startsWith("```mermaid")) {
                    inMermaid = true;
                    continue;
                }
                if (inMermaid && trimmed.startsWith("```")) {
                    inMermaid = false;
                    continue;
                }
                if (inMermaid) {
                    if (line.contains("<br>") || line.contains("<br/>") || line.contains("\\n")) {
                        violations.add(REPO_ROOT.relativize(mdFile) + ":" + lineNo + " -> forbidden HTML <br> or \\n escape in Mermaid block");
                    }
                    if (line.contains("\\\"")) {
                        violations.add(REPO_ROOT.relativize(mdFile) + ":" + lineNo + " -> forbidden escaped quote \\\" in Mermaid block");
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(),
            () -> "Found documentation or Mermaid hygiene violations:\n" + String.join("\n", violations));
    }

    private record ExtractedLiteral(String value, int line) {
    }

    private static List<ExtractedLiteral> extractStringLiterals(String source) {
        List<ExtractedLiteral> result = new ArrayList<>();
        int len = source.length();
        int i = 0;
        int line = 1;

        while (i < len) {
            char c = source.charAt(i);
            if (c == '\n') {
                line++;
                i++;
                continue;
            }
            if (c == '/' && i + 1 < len && source.charAt(i + 1) == '/') {
                i += 2;
                while (i < len && source.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (c == '/' && i + 1 < len && source.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
                    if (source.charAt(i) == '\n') {
                        line++;
                    }
                    i++;
                }
                i += 2;
                continue;
            }
            if (c == '\'') {
                i++;
                while (i < len && source.charAt(i) != '\'') {
                    if (source.charAt(i) == '\\' && i + 1 < len) {
                        i += 2;
                    } else {
                        if (source.charAt(i) == '\n') {
                            line++;
                        }
                        i++;
                    }
                }
                i++;
                continue;
            }
            if (c == '"' && i + 2 < len && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"') {
                int startLine = line;
                i += 3;
                StringBuilder sb = new StringBuilder();
                while (i + 2 < len && !(source.charAt(i) == '"' && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"')) {
                    char ch = source.charAt(i);
                    if (ch == '\n') {
                        line++;
                    }
                    if (ch == '\\' && i + 1 < len) {
                        sb.append(ch).append(source.charAt(i + 1));
                        i += 2;
                    } else {
                        sb.append(ch);
                        i++;
                    }
                }
                i += 3;
                result.add(new ExtractedLiteral(sb.toString(), startLine));
                continue;
            }
            if (c == '"') {
                int startLine = line;
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < len && source.charAt(i) != '"') {
                    char ch = source.charAt(i);
                    if (ch == '\\' && i + 1 < len) {
                        sb.append(ch).append(source.charAt(i + 1));
                        i += 2;
                    } else {
                        if (ch == '\n') {
                            line++;
                        }
                        sb.append(ch);
                        i++;
                    }
                }
                i++;
                result.add(new ExtractedLiteral(sb.toString(), startLine));
                continue;
            }
            i++;
        }
        return result;
    }
}
