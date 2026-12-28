package org.stvnadore.repository.cli;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.ir.StvnDocument;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.module.ModuleDescriptor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Offline unit and packaging hygiene suite for {@link StvnRegistryCli}:
 * {@code shared-fixtures/repository/**} validation, modular {@code .stvn_di} partial-include
 * directory graphs, astral USV {@code file:line:usvCol} coordinate pinning, zero-warning
 * {@code STRICT} compilation of {@code --format stvn}, batch/security CLI guards, and
 * unshaded primary {@code -client} vs. shaded {@code -cli} classifier JAR boundary verification.
 */
class StvnRegistryCliUnitTest {

    private static Path resolveClientModuleRoot() {
        Path cwd = Paths.get(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
        if (Files.isRegularFile(cwd.resolve("src/main/java/module-info.java"))) {
            return cwd;
        }
        Path child = cwd.resolve("stvnadore-repository-client");
        if (Files.isRegularFile(child.resolve("src/main/java/module-info.java"))) {
            return child;
        }
        throw new IllegalStateException("Cannot resolve stvnadore-repository-client root from user.dir=" + cwd);
    }

    private static Path resolveRepositoryFixturesDir() {
        Path moduleRoot = resolveClientModuleRoot();
        Path unpacked = moduleRoot.resolve("target/test-classes/fixtures/repository");
        assertTrue(Files.isDirectory(unpacked), "Expected unpacked fixtures directory: " + unpacked);
        return unpacked;
    }

    private record CliRunResult(int exitCode, String stdout, String stderr) {
    }

    private static CliRunResult runCli(Map<String, String> env, String... args) {
        StringWriter outSw = new StringWriter();
        StringWriter errSw = new StringWriter();
        PrintWriter out = new PrintWriter(outSw, true);
        PrintWriter err = new PrintWriter(errSw, true);
        int code = StvnRegistryCli.run(args, out, err, key -> Optional.ofNullable(env.get(key)));
        out.flush();
        err.flush();
        return new CliRunResult(code, outSw.toString(), errSw.toString());
    }

    @Test
    @DisplayName("CLI-UNIT-01: Offline verify succeeds on valid .stvn_d, modular .stvn_di projection tree, and anonymous partial .stvn_di includes")
    void testOfflineVerifyValidSingleModularAndAnonymousPartialTrees(@TempDir Path tempDir) throws IOException {
        Path fixtures = resolveRepositoryFixturesDir();

        // 1. Single valid .stvn_d -> exit 0
        Path ordersFile = fixtures.resolve("valid/orders.commerce.stvn_d");
        CliRunResult singleOk = runCli(Map.of(), "verify", ordersFile.toString());
        assertEquals(StvnRegistryCli.EXIT_OK, singleOk.exitCode(), () -> "stderr: " + singleOk.stderr());
        assertTrue(singleOk.stdout().contains("VALID orders.commerce.stvn_d -> orders.commerce.stvn_d cas_hash="));

        // 2. Single 1-stem valid .stvn_d emitting W002 advisory warning -> exit 0 with warning on stderr
        Path singleStem = fixtures.resolve("valid/telemetry_single_stem.stvn_d");
        CliRunResult warnOk = runCli(Map.of(), "verify", singleStem.toString());
        assertEquals(StvnRegistryCli.EXIT_OK, warnOk.exitCode());
        assertTrue(warnOk.stdout().contains("telemetry_single_stem.observability.stvn_d"));
        assertTrue(warnOk.stderr().contains("WARNING [W002/WARN_DOCUMENT_DOMAIN_OMITTED_IN_FILENAME]"));

        // 3. Modular projection directory (checkout_root.commerce.stvn_di + common_money.commerce.stvn_di) -> exit 0
        Path projDir = fixtures.resolve("projection");
        CliRunResult projOk = runCli(Map.of(), "verify", projDir.toString());
        assertEquals(StvnRegistryCli.EXIT_OK, projOk.exitCode(), () -> "stderr: " + projOk.stderr());
        assertTrue(projOk.stdout().contains("8b55cf71eec8f914b43e31ab2b8839f32dfc00908a871e1ca4a3040005c2b5c1"));

        // 4. Directory containing a root .stvn_di + anonymous partial helper partials/money_partial.stvn_di (no #name/#domain)
        Path partialsDir = tempDir.resolve("partials");
        Files.createDirectories(partialsDir);
        Files.writeString(
            partialsDir.resolve("money_partial.stvn_di"),
            """
            {
              :meta {
                #kind #DEFS_INCLUDE
              }
              :defs {
                :package :org/example/partial {
                  :Cents { #unsigned #size 64 } :Int
                }
              }
            }
            """,
            StandardCharsets.UTF_8
        );
        Files.writeString(
            tempDir.resolve("invoice_root.billing.stvn_di"),
            """
            {
              :meta {
                #name "invoice_root"
                #domain "billing"
                #kind #DEFS_INCLUDE
              }
              :defs {
                :include [ "partials/money_partial.stvn_di" ]
                :use [ :org/example/partial { #strip } ]
                :InvoiceTotal :Tuple( :Cents )
              }
            }
            """,
            StandardCharsets.UTF_8
        );

        CliRunResult partialTreeOk = runCli(Map.of(), "verify", tempDir.toString());
        assertEquals(StvnRegistryCli.EXIT_OK, partialTreeOk.exitCode(), () -> "stderr: " + partialTreeOk.stderr());
        assertTrue(partialTreeOk.stdout().contains("invoice_root.billing.stvn_d"));
        assertFalse(partialTreeOk.stderr().contains("ERR_SCHEMA_IDENTITY_MISMATCH"));

        // Injecting a semantic error inside the anonymous partial helper pins the helper file:line:usvCol and exits 2
        Files.writeString(
            partialsDir.resolve("money_partial.stvn_di"),
            """
            {
              :meta {
                #kind #DEFS_INCLUDE
              }
              :defs {
                :package :org/example/partial {
                  :Cents :UndefinedHelperType
                }
              }
            }
            """,
            StandardCharsets.UTF_8
        );
        CliRunResult brokenPartialRes = runCli(Map.of(), "verify", tempDir.toString());
        assertEquals(StvnRegistryCli.EXIT_VALIDATION_OR_USAGE, brokenPartialRes.exitCode());
        assertTrue(
            brokenPartialRes.stderr().contains("partials/money_partial.stvn_di:7:"),
            () -> "Expected helper relative coordinate line, got: " + brokenPartialRes.stderr()
        );
    }

    @Test
    @DisplayName("CLI-UNIT-02: Astral USV coordinate accuracy (file:line:usvCol) and STRICT 0-warning compilation of '--format stvn'")
    void testAstralUsvCoordinatePinningAndFormatStvnStrictCompilation() {
        Path fixtures = resolveRepositoryFixturesDir();
        Path astralRejected = fixtures.resolve("rejected/gate2_missing_domain_astral_usv.stvn_d");

        // 1. --format text pins 1-based line 3 and 0-based USV column 2 with zero '-1:-1' prefixes
        CliRunResult textRej = runCli(Map.of(), "verify", astralRejected.toString(), "--format", "text");
        assertEquals(StvnRegistryCli.EXIT_VALIDATION_OR_USAGE, textRej.exitCode());
        assertTrue(
            textRej.stderr().contains("gate2_missing_domain_astral_usv.stvn_d:3:2: ERROR [E031/ERR_SCHEMA_IDENTITY_MISMATCH]"),
            () -> "Unexpected astral diagnostic line: " + textRej.stderr()
        );
        assertFalse(textRej.stderr().contains("-1:-1"));

        // 2. --format stvn on rejected fixture compiles under StvnParserConfig.STRICT with 0 errors and 0 warnings
        CliRunResult stvnRej = runCli(Map.of(), "verify", astralRejected.toString(), "--format", "stvn");
        assertEquals(StvnRegistryCli.EXIT_VALIDATION_OR_USAGE, stvnRej.exitCode());
        assertZeroWarningStrictStvn(stvnRej.stdout(), "verify_rejected_output.stvn");

        // 3. --format stvn on valid directory (including W002 warning fixture) compiles under STRICT with 0 errors and 0 warnings
        CliRunResult stvnOk = runCli(Map.of(), "verify", fixtures.resolve("valid").toString(), "--format", "stvn");
        assertEquals(StvnRegistryCli.EXIT_OK, stvnOk.exitCode(), () -> "stderr: " + stvnOk.stderr());
        assertZeroWarningStrictStvn(stvnOk.stdout(), "verify_valid_output.stvn");
    }

    @Test
    @DisplayName("CLI-UNIT-03: Help, version, usage validation, batch --supersedes guard, and offline cleartext HTTP token protection")
    void testCliUsageAndOfflineSecurityExitCodes(@TempDir Path emptyDir) {
        Path fixtures = resolveRepositoryFixturesDir();

        CliRunResult helpRes = runCli(Map.of(), "--help");
        assertEquals(StvnRegistryCli.EXIT_OK, helpRes.exitCode());
        assertTrue(helpRes.stdout().contains("STVN_REGISTRY_TOKEN"));

        CliRunResult verRes = runCli(Map.of(), "--version");
        assertEquals(StvnRegistryCli.EXIT_OK, verRes.exitCode());
        assertTrue(verRes.stdout().contains(StvnRegistryCli.CLI_VERSION));

        // Empty args, unknown command, missing directory, empty directory -> exit 2
        assertEquals(StvnRegistryCli.EXIT_VALIDATION_OR_USAGE, runCli(Map.of()).exitCode());
        assertEquals(StvnRegistryCli.EXIT_VALIDATION_OR_USAGE, runCli(Map.of(), "unknown").exitCode());
        assertEquals(
            StvnRegistryCli.EXIT_VALIDATION_OR_USAGE,
            runCli(Map.of(), "verify", emptyDir.resolve("missing.stvn_d").toString()).exitCode()
        );
        assertEquals(
            StvnRegistryCli.EXIT_VALIDATION_OR_USAGE,
            runCli(Map.of(), "verify", emptyDir.toString()).exitCode()
        );

        // Batch directory publish with --supersedes -> exit 2 offline
        CliRunResult batchSup = runCli(
            Map.of(),
            "publish",
            fixtures.resolve("valid").toString(),
            "--url",
            "http://127.0.0.1:8080",
            "--supersedes",
            "a".repeat(64)
        );
        assertEquals(StvnRegistryCli.EXIT_VALIDATION_OR_USAGE, batchSup.exitCode());
        assertTrue(batchSup.stderr().contains("--supersedes"));

        // fetch --binary without --out -> exit 2 offline
        CliRunResult binNoOut = runCli(
            Map.of(),
            "fetch",
            "--cas",
            "a".repeat(64),
            "--url",
            "http://127.0.0.1:8080",
            "--binary"
        );
        assertEquals(StvnRegistryCli.EXIT_VALIDATION_OR_USAGE, binNoOut.exitCode());

        // Offline cleartext HTTP + STVN_REGISTRY_TOKEN -> exit 4 with 0 raw secret leaks
        String secret = "super_secret_ci_token_55192";
        Map<String, String> authEnv = Map.of(StvnRegistryCli.ENV_REGISTRY_TOKEN, secret);

        CliRunResult blockedHealth = runCli(authEnv, "health", "--url", "http://registry.example.com:8080");
        assertEquals(StvnRegistryCli.EXIT_AUTH_OR_SECURITY, blockedHealth.exitCode());
        assertFalse(blockedHealth.stdout().contains(secret));
        assertFalse(blockedHealth.stderr().contains(secret));

        CliRunResult blockedHealthStvn = runCli(
            authEnv,
            "health",
            "--url",
            "http://registry.example.com:8080",
            "--format",
            "stvn"
        );
        assertEquals(StvnRegistryCli.EXIT_AUTH_OR_SECURITY, blockedHealthStvn.exitCode());
        assertFalse(blockedHealthStvn.stdout().contains(secret));
        assertZeroWarningStrictStvn(blockedHealthStvn.stdout(), "blocked_health.stvn");

        CliRunResult blockedPub = runCli(
            authEnv,
            "publish",
            fixtures.resolve("valid/orders.commerce.stvn_d").toString(),
            "--url",
            "http://registry.example.com:8080"
        );
        assertEquals(StvnRegistryCli.EXIT_AUTH_OR_SECURITY, blockedPub.exitCode());
        assertFalse(blockedPub.stderr().contains(secret));

        CliRunResult blockedFetch = runCli(
            authEnv,
            "fetch",
            "--cas",
            "a".repeat(64),
            "--url",
            "http://registry.example.com:8080"
        );
        assertEquals(StvnRegistryCli.EXIT_AUTH_OR_SECURITY, blockedFetch.exitCode());
        assertFalse(blockedFetch.stderr().contains(secret));
    }

    @Test
    @DisplayName("CLI-UNIT-04: JPMS module-info exports, unshaded primary -client.jar, and shaded -cli.jar boundary verification")
    void testJpmsModuleAndUnshadedVsCliJarPackagingBoundaries() throws IOException {
        Path clientRoot = resolveClientModuleRoot();
        Path classesDir = clientRoot.resolve("target/classes");
        Path moduleInfoClass = classesDir.resolve("module-info.class");
        assertTrue(Files.isRegularFile(moduleInfoClass), "Expected compiled module-info.class: " + moduleInfoClass);

        try (InputStream in = Files.newInputStream(moduleInfoClass)) {
            ModuleDescriptor descriptor = ModuleDescriptor.read(in);
            assertEquals("org.stvnadore.repository.client", descriptor.name());
            Set<String> exportedPackages = descriptor.exports().stream()
                .map(ModuleDescriptor.Exports::source)
                .collect(java.util.stream.Collectors.toSet());
            assertEquals(
                Set.of(
                    "org.stvnadore.repository.protocol",
                    "org.stvnadore.repository.codec",
                    "org.stvnadore.repository.client",
                    "org.stvnadore.repository.cli"
                ),
                exportedPackages
            );
        }

        // Confirm target/classes itself contains 0 core or parser runtime classes
        assertFalse(Files.exists(classesDir.resolve("org/stvnadore/core")));
        assertFalse(Files.exists(classesDir.resolve("org/antlr")));

        // Confirm pom.xml preserves <createDependencyReducedPom>false</createDependencyReducedPom> and -cli classifier
        String clientPom = Files.readString(clientRoot.resolve("pom.xml"), StandardCharsets.UTF_8);
        assertTrue(clientPom.contains("<shadedArtifactAttached>true</shadedArtifactAttached>"));
        assertTrue(clientPom.contains("<shadedClassifierName>cli</shadedClassifierName>"));
        assertTrue(clientPom.contains("<createDependencyReducedPom>false</createDependencyReducedPom>"));

        // Dual-lifecycle check (Lockstep Refinement 4):
        // During 'clean test', JARs are not yet packaged; during 'clean verify' (-Dstvn.verify.packaged.jars=true),
        // both JARs MUST exist and satisfy strict unshaded vs. shaded invariants.
        Path targetDir = clientRoot.resolve("target");
        String configuredVersion = System.getProperty("stvn.client.version", "2.1.0-SNAPSHOT");
        Path primaryJar = targetDir.resolve("stvnadore-repository-client-" + configuredVersion + ".jar");
        Path cliJar = targetDir.resolve("stvnadore-repository-client-" + configuredVersion + "-cli.jar");

        boolean requirePackagedJars = Boolean.getBoolean("stvn.verify.packaged.jars");
        if (!requirePackagedJars && (!Files.isRegularFile(primaryJar) || !Files.isRegularFile(cliJar))) {
            try (Stream<Path> list = Files.list(targetDir)) {
                Optional<Path> discoveredCli = list
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().startsWith("stvnadore-repository-client-")
                        && p.getFileName().toString().endsWith("-cli.jar"))
                    .findFirst();
                Assumptions.assumeTrue(
                    discoveredCli.isPresent(),
                    "Skipping post-package JAR archive inspection during pre-package 'test' lifecycle phase"
                );
            }
        }

        assertTrue(Files.isRegularFile(primaryJar), "Missing primary unshaded client JAR: " + primaryJar);
        assertTrue(Files.isRegularFile(cliJar), "Missing shaded -cli classifier JAR: " + cliJar);

        // 1. Primary JAR MUST be 100% unshaded
        try (JarFile primaryZip = new JarFile(primaryJar.toFile())) {
            Manifest manifest = primaryZip.getManifest();
            assertNotNull(manifest, "Primary JAR must contain META-INF/MANIFEST.MF");
            assertEquals(
                "org.stvnadore.repository.cli.StvnRegistryCli",
                manifest.getMainAttributes().getValue(Attributes.Name.MAIN_CLASS)
            );
            assertNotNull(primaryZip.getEntry("module-info.class"), "Primary JAR must retain module-info.class");
            assertNotNull(
                primaryZip.getEntry("org/stvnadore/repository/client/StvnSchemaRegistryClient.class"),
                "Primary JAR must contain StvnSchemaRegistryClient"
            );

            List<String> shadedLeaks = findMatchingEntries(primaryZip, List.of("org/stvnadore/core/", "org/antlr/"));
            assertTrue(
                shadedLeaks.isEmpty(),
                () -> "Primary client JAR must remain 100% unshaded, found leaked entries: " + shadedLeaks
            );
        }

        // 2. -cli classifier JAR MUST bundle standalone runtime classes and exclude signature files & root module-info.class
        try (JarFile cliZip = new JarFile(cliJar.toFile())) {
            Manifest manifest = cliZip.getManifest();
            assertNotNull(manifest, "-cli JAR must contain META-INF/MANIFEST.MF");
            assertEquals(
                "org.stvnadore.repository.cli.StvnRegistryCli",
                manifest.getMainAttributes().getValue(Attributes.Name.MAIN_CLASS)
            );
            assertNotNull(cliZip.getEntry("org/stvnadore/repository/cli/StvnRegistryCli.class"));
            assertNotNull(cliZip.getEntry("org/stvnadore/core/StvnCompiler.class"), "-cli JAR must bundle stvnadore-core");
            assertFalse(
                findMatchingEntries(cliZip, List.of("org/antlr/")).isEmpty(),
                "-cli JAR must bundle parser runtime classes"
            );
            assertTrue(
                cliZip.getEntry("module-info.class") == null,
                "-cli fat JAR must exclude root module-info.class"
            );

            List<String> signatureLeaks = new ArrayList<>();
            Enumeration<JarEntry> entries = cliZip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.startsWith("META-INF/")
                    && (name.endsWith(".SF") || name.endsWith(".DSA") || name.endsWith(".RSA"))) {
                    signatureLeaks.add(name);
                }
            }
            assertTrue(signatureLeaks.isEmpty(), () -> "Found signature files in -cli JAR: " + signatureLeaks);
        }
    }

    private static List<String> findMatchingEntries(JarFile jarFile, List<String> prefixes) {
        List<String> matches = new ArrayList<>();
        Enumeration<JarEntry> entries = jarFile.entries();
        while (entries.hasMoreElements()) {
            String name = entries.nextElement().getName();
            for (String prefix : prefixes) {
                if (name.startsWith(prefix)) {
                    matches.add(name);
                    break;
                }
            }
        }
        return matches;
    }

    private static void assertZeroWarningStrictStvn(String stvnText, String fileName) {
        assertFalse(stvnText.isBlank(), "Expected non-blank STVN output");
        StvnCompilationResult<StvnDocument> compiled =
            StvnCompiler.compile(stvnText, fileName, StvnParserConfig.STRICT);
        assertFalse(compiled.hasErrors(), () -> "STVN output failed STRICT compile: " + compiled.diagnostics() + "\n" + stvnText);
        assertFalse(compiled.hasWarnings(), () -> "STVN output emitted warnings: " + compiled.diagnostics() + "\n" + stvnText);
    }
}
