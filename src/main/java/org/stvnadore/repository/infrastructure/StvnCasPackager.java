package org.stvnadore.repository.infrastructure;

import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnDocumentKind;
import org.stvnadore.core.ir.StvnDocumentMeta;
import org.stvnadore.core.ir.StvnValue;

import java.util.Optional;

/**
 * Packaging utility for wrapping and unwrapping canonical STVN 2.0.0 CAS envelope documents
 * ({@code <hash_64>.stvn_cas.stvn}).
 */
public class StvnCasPackager {
    private static final String SYSTEM_CAS_DOMAIN = "stvn_cas";

    private StvnCasPackager() {
        // Utility class, non-instantiable
    }

    /**
     * Packages raw schema source text into a canonical STVN 2.0.0 CAS envelope document.
     *
     * @param schemaName nominal schema identifier ({@code .stvn_d} or {@code .stvn_bd})
     * @param casHash    64-character lowercase hexadecimal SHA-256 digest
     * @param sourceText raw STVN schema definitions source content
     * @return formatted STVN CAS envelope document string
     */
    public static String packageEnvelope(String schemaName, String casHash, String sourceText) {
        String tag = "SHA256-" + casHash;
        String targetName = schemaName;
        if (targetName.endsWith(".stvn_bd")) {
            targetName = targetName.substring(0, targetName.length() - ".stvn_bd".length()) + ".stvn_d";
        }
        if (!targetName.endsWith(".stvn_d")) {
            targetName = targetName + ".stvn_d";
        }
        return "{" + StvnVocabulary.KEYWORD_META + "{" +
               StvnVocabulary.FACET_KW_META_NAME + " \"" + casHash + "\"" +
               StvnVocabulary.FACET_KW_META_DOMAIN + " \"" + SYSTEM_CAS_DOMAIN + "\"" +
               StvnVocabulary.FACET_KW_META_KIND + " " + StvnVocabulary.KIND_KW_BODY + "}" +
               StvnVocabulary.KEYWORD_DEFS + "{:SchemaName " + StvnVocabulary.TYPE_STRING + " " +
               ":StvnDef{" + StvnVocabulary.FACET_KW_PRESERVE_INDENT + " " + StvnVocabulary.VAL_TRUE_SHORT + "}" + StvnVocabulary.TYPE_STRING + "}" +
               StvnVocabulary.KEYWORD_TYPE + " " + StvnVocabulary.TYPE_TUPLE + "(:SchemaName :StvnDef)" +
               StvnVocabulary.KEYWORD_BODY + " (\"" + targetName + "\" \"\"\"[" + tag + "]\n" +
               sourceText + "\n" +
               "[" + tag + "]\"\"\")}";
    }

    /**
     * Unpacks raw inner schema source code from an STVN 2.0.0 CAS envelope document using
     * {@link StvnParserConfig#SYSTEM_DEFAULT}.
     *
     * @param envelopeText the envelope document text
     * @return {@link Optional} containing the raw inner source code if valid, or empty otherwise
     */
    public static Optional<String> unpackSourceText(String envelopeText) {
        StvnCompilationResult<StvnDocument> result = StvnCompiler.compile(
            envelopeText,
            null,
            StvnParserConfig.SYSTEM_DEFAULT
        );
        if (result.hasErrors() || result.document().isEmpty()) {
            return Optional.empty();
        }
        StvnDocument doc = result.document().get();
        if (doc.meta().isEmpty()) {
            return Optional.empty();
        }
        StvnDocumentMeta meta = doc.meta().get();
        if (meta.domain().isEmpty() || !SYSTEM_CAS_DOMAIN.equals(meta.domain().get())) {
            return Optional.empty();
        }
        if (meta.kind().isEmpty() || meta.kind().get() != StvnDocumentKind.BODY) {
            return Optional.empty();
        }
        if (doc.payload().isPresent() && doc.payload().get() instanceof StvnValue.StvnTuple tuple) {
            if (tuple.elements().size() == 2 && tuple.elements().get(1) instanceof StvnValue.StvnString sourceVal) {
                return Optional.of(sourceVal.value().trim());
            }
        }
        return Optional.empty();
    }
}
