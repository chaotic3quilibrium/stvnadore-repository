package org.stvnadore.repository.support;

import org.jspecify.annotations.NullMarked;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryEncoder;
import org.stvnadore.core.ir.StvnDocument;

import java.nio.ByteBuffer;

/**
 * Produces spec-compliant STVN 2.0.0 Strategy 0x08 ({@code .stvn_bd}) binary frames using {@link StvnBinaryEncoder}.
 */
@NullMarked
public final class StvnBinaryTestFixtures {

    private StvnBinaryTestFixtures() {
    }

    /**
     * Compiles a textual definitions schema and encodes it into a Strategy 0x08
     * ({@link SchemaIdentityStrategy.SelfDescribingSchema}) binary definitions frame with CRC-32C trailer.
     *
     * @param schemaName       nominal {@code .stvn_d} or {@code .stvn_bd} filename
     * @param schemaSourceText valid STVN 2.0.0 definitions schema text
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
            throw new IllegalArgumentException("Test fixture failed STVN 2.0.0 compilation: " + compiled.diagnostics());
        }
        var encoder = new StvnBinaryEncoder(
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
}
