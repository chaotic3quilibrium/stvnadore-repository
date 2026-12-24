package org.stvnadore.repository.support;

import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryEncoder;
import org.stvnadore.core.ir.StvnDocument;

import java.net.URISyntaxException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Optional;

/**
 * Produces spec-compliant Strategy {@code 0x08} ({@code .stvn_bd}) binary frames and resolves
 * unpacked {@code stvnadore-core:zip:fixtures} directories across Maven Surefire and IDE runners.
 *
 * @since 2.0.0
 */
public final class StvnBinaryTestFixtures {

    private StvnBinaryTestFixtures() {
    }

    /**
     * Compiles a textual definitions schema and encodes it into a Strategy {@code 0x08}
     * ({@link SchemaIdentityStrategy.SelfDescribingSchema}) binary definitions frame with CRC-32C trailer.
     *
     * @param schemaName       nominal {@code .stvn_d} or {@code .stvn_bd} filename
     * @param schemaSourceText valid STVN definitions schema text
     * @return serialized little-endian {@code .stvn_bd} byte array
     */
    public static byte[] encodeSelfDescribingDefs(String schemaName, String schemaSourceText) {
        String compilePath = schemaName.endsWith(".stvn_bd")
            ? schemaName.substring(0, schemaName.length() - ".stvn_bd".length()) + ".stvn_d"
            : schemaName;
        StvnCompilationResult<StvnDocument> compiled = StvnCompiler.compile(
            schemaSourceText,
            compilePath,
            StvnParserConfig.DEFAULT
        );
        if (compiled.hasErrors() || compiled.document().isEmpty()) {
            throw new IllegalArgumentException("Test fixture failed STVN compilation: " + compiled.diagnostics());
        }
        StvnBinaryEncoder encoder = new StvnBinaryEncoder(
            true,
            new SchemaIdentityStrategy.SelfDescribingSchema(schemaSourceText),
            true
        );
        ByteBuffer buf = encoder.encodeDefinitionsText(
            schemaSourceText,
            compiled.document().get().requireMeta()
        );
        byte[] bytes = new byte[buf.remaining()];
        buf.get(bytes);
        return bytes;
    }

    /**
     * Resolves the unpacked {@code fixtures/} directory produced by {@code maven-dependency-plugin}
     * from {@code stvnadore-core:zip:fixtures}.
     *
     * @return resolved filesystem path to unpacked {@code fixtures/}
     */
    public static Path resolveUnpackedFixturesRoot() {
        Optional<URL> classpathUrl = Optional.ofNullable(StvnBinaryTestFixtures.class.getResource("/fixtures"));
        if (classpathUrl.isPresent()) {
            try {
                Path candidate = Paths.get(classpathUrl.get().toURI());
                if (Files.isDirectory(candidate)) {
                    return candidate;
                }
            } catch (URISyntaxException ignored) {
                // Fall back to relative target probing
            }
        }
        Path direct = Paths.get("target/test-classes/fixtures").toAbsolutePath().normalize();
        if (Files.isDirectory(direct)) {
            return direct;
        }
        Path moduleRelative = Paths.get("stvnadore-repository-server/target/test-classes/fixtures")
            .toAbsolutePath().normalize();
        if (Files.isDirectory(moduleRelative)) {
            return moduleRelative;
        }
        Path nested = Paths.get("ij_stvnadore_repository/stvnadore-repository-server/target/test-classes/fixtures")
            .toAbsolutePath().normalize();
        if (Files.isDirectory(nested)) {
            return nested;
        }
        throw new IllegalStateException("Unpacked stvnadore-core fixtures directory was not found.");
    }
}
