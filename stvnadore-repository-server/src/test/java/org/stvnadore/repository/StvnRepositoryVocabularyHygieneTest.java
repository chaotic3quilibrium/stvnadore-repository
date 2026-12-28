package org.stvnadore.repository;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.stvnadore.core.StvnVocabulary;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Automated reactor-wide hygiene gate asserting token discipline, zero Jackson imports/calls,
 * and zero ANTLR CST or legacy 1.x AST coupling across both {@code stvnadore-repository-client}
 * and {@code stvnadore-repository-server}.
 */
class StvnRepositoryVocabularyHygieneTest {

    private static final Path REPO_ROOT = resolveRepoRoot();
    private static final List<Path> MAIN_SRC_ROOTS = List.of(
        REPO_ROOT.resolve("stvnadore-repository-client/src/main/java"),
        REPO_ROOT.resolve("stvnadore-repository-server/src/main/java")
    );
    private static final List<Path> ALL_SRC_ROOTS = List.of(
        REPO_ROOT.resolve("stvnadore-repository-client/src"),
        REPO_ROOT.resolve("stvnadore-repository-server/src")
    );

    private static final Pattern STRING_LITERAL_PATTERN = Pattern.compile("\"([^\"]*)\"");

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

    private static final List<String> FORBIDDEN_RAW_TOKENS = List.of(
        StvnVocabulary.TYPE_BOOLEAN,
        StvnVocabulary.TYPE_INT,
        StvnVocabulary.TYPE_FLOAT,
        StvnVocabulary.TYPE_STRING,
        StvnVocabulary.TYPE_TIME_EPOCH,
        StvnVocabulary.TYPE_DATE_TIME,
        StvnVocabulary.TYPE_SEQ,
        StvnVocabulary.TYPE_SET,
        StvnVocabulary.TYPE_MAP,
        StvnVocabulary.TYPE_TUPLE,
        StvnVocabulary.TYPE_OPTION,
        StvnVocabulary.TYPE_EITHER,
        StvnVocabulary.TYPE_UNION,
        StvnVocabulary.TYPE_ENUM,
        StvnVocabulary.KEYWORD_DEFS,
        StvnVocabulary.KEYWORD_TYPE,
        StvnVocabulary.KEYWORD_BODY,
        StvnVocabulary.KEYWORD_INCLUDE,
        StvnVocabulary.KEYWORD_PACKAGE,
        StvnVocabulary.KEYWORD_USE,
        StvnVocabulary.VAL_TRUE,
        StvnVocabulary.VAL_FALSE,
        StvnVocabulary.VAL_SOME,
        StvnVocabulary.VAL_NONE,
        StvnVocabulary.VAL_LEFT,
        StvnVocabulary.VAL_RIGHT,
        StvnVocabulary.FACET_KW_UNSIGNED,
        StvnVocabulary.FACET_KW_EXACT,
        StvnVocabulary.FACET_KW_INVERTIBLE,
        StvnVocabulary.FACET_KW_PRESERVE_INDENT,
        StvnVocabulary.FACET_KW_OFFSET,
        StvnVocabulary.FACET_KW_ZONED,
        StvnVocabulary.FACET_KW_AUDITED,
        StvnVocabulary.FACET_KW_EQUATABLE,
        StvnVocabulary.FACET_KW_COMPARABLE,
        StvnVocabulary.FACET_KW_SCALE_S,
        StvnVocabulary.FACET_KW_SCALE_MS,
        StvnVocabulary.FACET_KW_SCALE_US,
        StvnVocabulary.FACET_KW_SCALE_NS,
        StvnVocabulary.FACET_KW_SIZE,
        StvnVocabulary.FACET_KW_MIN_SIZE,
        StvnVocabulary.FACET_KW_MAX_SIZE,
        StvnVocabulary.FACET_KW_MIN_INCL,
        StvnVocabulary.FACET_KW_MIN_EXCL,
        StvnVocabulary.FACET_KW_MAX_EXCL,
        StvnVocabulary.FACET_KW_MAX_INCL,
        StvnVocabulary.FACET_KW_REGEX,
        StvnVocabulary.FACET_KW_FILTER_INCL,
        StvnVocabulary.FACET_KW_FILTER_EXCL,
        StvnVocabulary.FACET_KW_STRIP,
        ":Int32", ":Int64", ":Uint8", ":Uint16", ":Uint32", ":Uint64",
        ":Float32", ":Float64", ":StringFixed", ":StringNonEmpty",
        ":SeqNonEmpty", ":MapInv"
    );

    @Test
    @DisplayName("HYGIENE-01: Zero raw typic, facet, or obsolete 1.x literals across client and server src/main/java")
    void testZeroRawStringLiteralsInMainJava() throws IOException {
        List<String> violations = new ArrayList<>();

        for (Path mainSrc : MAIN_SRC_ROOTS) {
            try (Stream<Path> stream = Files.walk(mainSrc)) {
                List<Path> javaFiles = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .toList();

                for (Path file : javaFiles) {
                    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i).trim();
                        if (line.startsWith("//") || line.startsWith("*") || line.startsWith("/*") || line.startsWith("import ")) {
                            continue;
                        }
                        Matcher matcher = STRING_LITERAL_PATTERN.matcher(line);
                        while (matcher.find()) {
                            String literal = matcher.group(1);
                            for (String forbidden : FORBIDDEN_RAW_TOKENS) {
                                if (literal.equals(forbidden)
                                    || literal.contains(forbidden + " ")
                                    || literal.contains(" " + forbidden)
                                    || literal.contains(forbidden + "(")
                                    || literal.contains(forbidden + "[")) {
                                    violations.add(REPO_ROOT.relativize(file) + ":" + (i + 1)
                                        + " contains raw literal: \"" + literal + "\" (use StvnVocabulary)");
                                }
                            }
                        }
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(),
            "Found raw token string literals in src/main/java:\n" + String.join("\n", violations));
    }

    @Test
    @DisplayName("HYGIENE-02 & HYGIENE-03: Zero Jackson, ctx.json, ANTLR CST/lowering, or obsolete 1.x symbols across entire reactor")
    void testZeroJacksonAntlrCstAndLegacyAstCoupling() throws IOException {
        List<String> forbiddenSymbols = List.of(
            "com.fasterxml." + "jackson",
            "ObjectMapper",
            "JsonNode",
            "org.antlr.v4.runtime",
            "org.stvnadore.core.parser",
            "org.stvnadore.core.ast",
            "org.stvnadore.core.lowering",
            "StvnStringCapacityUtils",
            "StvnTypeResolver",
            "DEFAULT_UNBOUNDED_STRING_CAPACITY",
            "stvnInclfContent"
        );
        List<String> violations = new ArrayList<>();

        for (Path srcRoot : ALL_SRC_ROOTS) {
            try (Stream<Path> stream = Files.walk(srcRoot)) {
                List<Path> javaFiles = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("StvnRepositoryVocabularyHygieneTest.java"))
                    .toList();

                for (Path file : javaFiles) {
                    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i);
                        for (String forbidden : forbiddenSymbols) {
                            if (line.contains(forbidden)) {
                                violations.add(REPO_ROOT.relativize(file) + ":" + (i + 1)
                                    + " references prohibited symbol: " + forbidden);
                            }
                        }
                    }
                }
            }
        }

        for (Path mainSrc : MAIN_SRC_ROOTS) {
            try (Stream<Path> stream = Files.walk(mainSrc)) {
                List<Path> javaFiles = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .toList();
                for (Path file : javaFiles) {
                    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                    for (int i = 0; i < lines.size(); i++) {
                        if (lines.get(i).contains(".json(")) {
                            violations.add(REPO_ROOT.relativize(file) + ":" + (i + 1)
                                + " invokes prohibited Javalin .json(...) serializer");
                        }
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(),
            "Prohibited Jackson, ctx.json, ANTLR CST, or 1.x AST coupling detected:\n" + String.join("\n", violations));
    }
}
