package org.stvnadore.repository;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.stdlib.StvnPrelude;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Automated source-level and documentation-level hygiene gate enforcing {@link StvnVocabulary}
 * single-source-of-truth compliance, zero invented or purged 1.x type literals, and Mermaid
 * diagram syntax compliance across {@code ij_stvnadore_repository}.
 */
@NullMarked
class StvnVocabularyHygieneTest {

    private static final Path MAIN_JAVA_ROOT = Path.of("src/main/java/org/stvnadore/repository");
    private static final Path TEST_JAVA_ROOT = Path.of("src/test/java/org/stvnadore/repository");
    private static final Path README_PATH = Path.of("README.md");
    private static final Path DOCS_ROOT = Path.of("docs");

    /**
     * Exact STVN vocabulary string literals that must never be hardcoded in production Java files
     * outside {@link StvnVocabulary}.
     */
    private static final Set<String> FORBIDDEN_EXACT_STRING_LITERALS = buildForbiddenExactStringLiterals();

    private static Set<String> buildForbiddenExactStringLiterals() {
        Set<String> forbidden = new LinkedHashSet<>(Set.of(
            // Built-in types
            ":Boolean", ":Int", ":Float", ":String", ":TimeEpoch", ":DateTime",
            ":Seq", ":Set", ":Map", ":Tuple", ":Option", ":Either", ":Union", ":Enum",
            ":MapEntry",
            // Document & module keywords
            ":meta", ":defs", ":type", ":body", ":include", ":package", ":use",
            // Facet keywords
            "#unsigned", "#exact", "#invertible", "#preserveIndent",
            "#offset", "#zoned", "#audited", "#equatable", "#comparable",
            "#s", "#ms", "#us", "#ns",
            "#size", "#minSize", "#maxSize", "#minIncl", "#minExcl", "#maxExcl", "#maxIncl",
            "#regex", "#filterIncl", "#filterExcl", "#strip",
            "#name", "#domain", "#kind",
            // Document kind symbols
            "#BODY", "#DEFS", "#BODY_INCLUDE", "#DEFS_INCLUDE",
            // Built-in constant & wrapper symbols
            "#TRUE", "#FALSE", "#T", "#F",
            "#Some", "#None", "#S", "#N",
            "#Left", "#Right", "#L", "#R",
            // Special float literals
            "NaN", "+Infinity", "-Infinity", "-0.0",
            // Sigils
            ":", "#"
        ));
        forbidden.addAll(StvnPrelude.declaredPreludePackages());
        forbidden.addAll(StvnPrelude.preludeCatalog().nominalTypes().keySet());
        forbidden.addAll(StvnPrelude.preludeCatalog().constants().keySet());
        return Collections.unmodifiableSet(forbidden);
    }

    /**
     * Regex matching invented non-spec type names (:Value, :Any, :Record, :Product, :MapEntry)
     * as standalone or embedded type tokens in string literals.
     */
    private static final Pattern INVENTED_TYPE_LITERAL_PATTERN =
        Pattern.compile(":(Value|Any|Record|Product|MapEntry)(?![A-Za-z0-9_])");

    /**
     * Regex matching purged STVN 1.x temporal type tokens inside string literals.
     */
    private static final Pattern PURGED_1X_TEMPORAL_TYPE_PATTERN =
        Pattern.compile(":(DateTimeOffset|DateTimeZoned|DateTimeAudited|EpochSeconds|EpochMillis|EpochMicros|EpochNanos)(?![A-Za-z0-9_])");

    /**
     * Regex matching purged STVN 1.x temporal facet keywords in Markdown documentation.
     */
    private static final Pattern PURGED_1X_FACET_PATTERN =
        Pattern.compile("#(sec|milli|micro|nano)(?![A-Za-z0-9_])");

    @Test
    @DisplayName("TC-HYGIENE-01: Zero hardcoded STVN vocabulary string literals in src/main/java")
    void zeroHardcodedStvnVocabularyStringLiteralsInMainSource() throws IOException {
        assertTrue(FORBIDDEN_EXACT_STRING_LITERALS.contains(StvnVocabulary.SIGIL_TYPIC));
        assertTrue(FORBIDDEN_EXACT_STRING_LITERALS.contains(StvnVocabulary.PRELUDE_PACKAGE));
        assertTrue(FORBIDDEN_EXACT_STRING_LITERALS.contains(StvnVocabulary.PRELUDE_META_PACKAGE));
        assertTrue(FORBIDDEN_EXACT_STRING_LITERALS.contains(StvnVocabulary.PRELUDE_IEEE754_PACKAGE));
        assertTrue(FORBIDDEN_EXACT_STRING_LITERALS.contains(StvnVocabulary.PRELUDE_IEEE754_BITS_PACKAGE));
        assertTrue(FORBIDDEN_EXACT_STRING_LITERALS.contains(StvnVocabulary.PRELUDE_TYPE_JSON_RFC8259_FLOAT64));
        assertTrue(FORBIDDEN_EXACT_STRING_LITERALS.contains(StvnVocabulary.PRELUDE_TYPE_IEEE754_BIT_EXACT64));
        List<String> violations = new ArrayList<>();

        try (Stream<Path> paths = Files.walk(MAIN_JAVA_ROOT)) {
            List<Path> javaFiles = paths
                .filter(Files::isRegularFile)
                .filter(p -> p.toString().endsWith(".java"))
                .sorted()
                .toList();

            for (Path file : javaFiles) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                List<ExtractedLiteral> literals = extractStringLiterals(source);
                for (ExtractedLiteral lit : literals) {
                    if (FORBIDDEN_EXACT_STRING_LITERALS.contains(lit.value())) {
                        violations.add(file + ":" + lit.line()
                            + " -> hardcoded STVN literal \"" + lit.value()
                            + "\" (use StvnVocabulary constant instead)");
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(),
            () -> "Found hardcoded STVN vocabulary string literals in src/main/java:\n"
                + String.join("\n", violations));
    }

    @Test
    @DisplayName("TC-HYGIENE-02: Zero invented (:Value, :Any, :Record, :Product, :MapEntry) or purged 1.x type literals in src/main/java and src/test/java")
    void zeroInventedOrPurged1xTypeLiteralsInSourceAndTests() throws IOException {
        List<String> violations = new ArrayList<>();

        for (Path root : List.of(MAIN_JAVA_ROOT, TEST_JAVA_ROOT)) {
            try (Stream<Path> paths = Files.walk(root)) {
                List<Path> javaFiles = paths
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("StvnVocabularyHygieneTest.java"))
                    .sorted()
                    .toList();

                for (Path file : javaFiles) {
                    String source = Files.readString(file, StandardCharsets.UTF_8);
                    List<ExtractedLiteral> literals = extractStringLiterals(source);
                    for (ExtractedLiteral lit : literals) {
                        Matcher inventedMatcher = INVENTED_TYPE_LITERAL_PATTERN.matcher(lit.value());
                        while (inventedMatcher.find()) {
                            violations.add(file + ":" + lit.line()
                                + " -> invented non-spec type literal '" + inventedMatcher.group()
                                + "' inside \"" + lit.value() + "\"");
                        }
                        Matcher purgedMatcher = PURGED_1X_TEMPORAL_TYPE_PATTERN.matcher(lit.value());
                        while (purgedMatcher.find()) {
                            violations.add(file + ":" + lit.line()
                                + " -> purged 1.x temporal type literal '" + purgedMatcher.group()
                                + "' inside \"" + lit.value() + "\"");
                        }
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(),
            () -> "Found invented or purged 1.x STVN type literals:\n"
                + String.join("\n", violations));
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
                    violations.add(mdFile + ":" + lineNo + " -> invented type token " + invented.group());
                }
                Matcher purgedType = PURGED_1X_TEMPORAL_TYPE_PATTERN.matcher(line);
                if (purgedType.find()) {
                    violations.add(mdFile + ":" + lineNo + " -> purged 1.x temporal type " + purgedType.group());
                }
                Matcher purgedFacet = PURGED_1X_FACET_PATTERN.matcher(line);
                if (purgedFacet.find()) {
                    violations.add(mdFile + ":" + lineNo + " -> purged 1.x temporal facet " + purgedFacet.group());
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
                        violations.add(mdFile + ":" + lineNo + " -> forbidden HTML <br> or \\n escape in Mermaid block");
                    }
                    if (line.contains("\\\"")) {
                        violations.add(mdFile + ":" + lineNo + " -> forbidden escaped quote \\\" in Mermaid block");
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(),
            () -> "Found documentation or Mermaid hygiene violations:\n"
                + String.join("\n", violations));
    }

    private record ExtractedLiteral(String value, int line) {}

    /**
     * Lexical scanner that extracts all standard double-quoted string literals and text blocks
     * from Java source code while ignoring line comments ({@code //}), block comments ({@code /* ... * /}),
     * and character literals ({@code '...'}).
     */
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
            // Line comment
            if (c == '/' && i + 1 < len && source.charAt(i + 1) == '/') {
                i += 2;
                while (i < len && source.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            // Block comment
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
            // Character literal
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
            // Text block """..."""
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
                        if (source.charAt(i + 1) == '\n') {
                            line++;
                        }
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
            // Standard string literal "..."
            if (c == '"') {
                int startLine = line;
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < len && source.charAt(i) != '"') {
                    char ch = source.charAt(i);
                    if (ch == '\\' && i + 1 < len) {
                        char next = source.charAt(i + 1);
                        switch (next) {
                            case 'n' -> sb.append('\n');
                            case 'r' -> sb.append('\r');
                            case 't' -> sb.append('\t');
                            case '"' -> sb.append('"');
                            case '\\' -> sb.append('\\');
                            default -> sb.append(next);
                        }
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
