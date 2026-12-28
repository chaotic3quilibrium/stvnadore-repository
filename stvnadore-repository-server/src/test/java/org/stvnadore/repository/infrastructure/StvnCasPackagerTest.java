package org.stvnadore.repository.infrastructure;

import org.junit.jupiter.api.Test;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnValue;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StvnCasPackagerTest {

    @Test
    void testPackageEnvelopeCorrectStructureAndParsing() {
        String schemaName = "user_profile.crm.stvn_d";
        String casHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        String sourceText = """
            {
              :meta {
                #name "user_profile"
                #domain "crm"
                #kind #DEFS
              }
              :defs {
                :UserId { #unsigned #size 64 } :Int
              }
            }""";

        String envelope = StvnCasPackager.packageEnvelope(schemaName, casHash, sourceText);

        assertTrue(envelope.contains(":meta{#name \"" + casHash + "\"#domain \"stvn_cas\"#kind #BODY}"));
        assertTrue(envelope.contains(":defs{"));
        assertTrue(envelope.contains(":SchemaName :String"));
        assertTrue(envelope.contains(":StvnDef{" + StvnVocabulary.FACET_KW_PRESERVE_INDENT + " " + StvnVocabulary.VAL_TRUE_SHORT + "}:String"));
        assertTrue(envelope.contains(":type :Tuple(:SchemaName :StvnDef)"));
        assertTrue(envelope.contains(":body ("));
        assertTrue(envelope.contains("\"user_profile.crm.stvn_d\""));
        assertTrue(envelope.contains("\"\"\"[SHA256-ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad]"));
        assertTrue(envelope.contains("[SHA256-ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad]\"\"\""));

        StvnCompilationResult<StvnDocument> compiled = StvnCompiler.compile(
            envelope,
            casHash + ".stvn_cas.stvn",
            StvnParserConfig.SYSTEM_DEFAULT
        );
        assertFalse(compiled.hasErrors());
        assertTrue(compiled.document().isPresent());
        assertTrue(compiled.document().get().payload().isPresent());

        StvnValue value = compiled.document().get().payload().get();
        StvnValue.StvnTuple tuple = assertInstanceOf(StvnValue.StvnTuple.class, value);
        assertEquals(2, tuple.elements().size());

        StvnValue.StvnString nameVal = assertInstanceOf(StvnValue.StvnString.class, tuple.elements().get(0));
        StvnValue.StvnString sourceVal = assertInstanceOf(StvnValue.StvnString.class, tuple.elements().get(1));

        assertEquals(schemaName, nameVal.value());
        assertEquals(sourceText, sourceVal.value().trim());
    }

    @Test
    void testPackageEnvelopeNormalizesBinaryDefsExtensionToTextDefs() {
        String casHash = "1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcdef";
        String sourceText = "{:meta{#name \"user_profile\"#domain \"crm\"#kind #DEFS}:defs{:UserId :Int}}";

        String envelope = StvnCasPackager.packageEnvelope("user_profile.crm.stvn_bd", casHash, sourceText);
        assertTrue(envelope.contains("\"user_profile.crm.stvn_d\""));
        assertFalse(envelope.contains("\"user_profile.crm.stvn_bd\""));
    }

    @Test
    void testUnpackSourceTextSuccess() {
        String schemaName = "order_events.orders.stvn_d";
        String casHash = "cafebabedeadbeef0123456789abcdefcafebabedeadbeef0123456789abcdef";
        String sourceText = "{\n  :meta {\n    #name \"order_events\"\n    #domain \"orders\"\n    #kind #DEFS\n  }\n  :defs {\n    :OrderId { #unsigned #size 64 } :Int\n  }\n}";

        String envelope = StvnCasPackager.packageEnvelope(schemaName, casHash, sourceText);

        Optional<String> unpackedSource = StvnCasPackager.unpackSourceText(envelope);
        assertTrue(unpackedSource.isPresent());
        assertEquals(sourceText, unpackedSource.get());
    }

    @Test
    void testUnpackSourceTextInvalidSyntax() {
        Optional<String> unpackedSource = StvnCasPackager.unpackSourceText("invalid syntax");
        assertTrue(unpackedSource.isEmpty());
    }

    @Test
    void testSystemCatalogEnvelopesTargetingSystemDomainsCompileUnderSystemDefault() {
        String schemaName = "user_profile.crm.stvn_d";
        String casHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        String innerSource = "{\n  :meta {\n    #name \"user_profile\"\n    #domain \"crm\"\n    #kind #DEFS\n  }\n  :defs {\n    :UserId { #unsigned #size 64 } :Int\n  }\n}";
        String tag = "SHA256-" + casHash;

        String[] systemDomains = new String[] { "stvn_cas", "stvn_core", "stvn_ir", "stvn_repo" };

        for (String domain : systemDomains) {
            String envelope = "{:meta{#name \"" + casHash + "\"#domain \"" + domain + "\"#kind #BODY}"
                + StvnVocabulary.KEYWORD_DEFS + "{:SchemaName " + StvnVocabulary.TYPE_STRING + " "
                + ":StvnDef{" + StvnVocabulary.FACET_KW_PRESERVE_INDENT + " " + StvnVocabulary.VAL_TRUE_SHORT + "}" + StvnVocabulary.TYPE_STRING + "}"
                + StvnVocabulary.KEYWORD_TYPE + " " + StvnVocabulary.TYPE_TUPLE + "(:SchemaName :StvnDef)"
                + StvnVocabulary.KEYWORD_BODY + " (\"" + schemaName + "\" \"\"\"[" + tag + "]\n"
                + innerSource + "\n"
                + "[" + tag + "]\"\"\")}";

            StvnCompilationResult<StvnDocument> userResult =
                StvnCompiler.compile(envelope, "probe.stvn", StvnParserConfig.DEFAULT);
            assertTrue(userResult.hasErrors(), "User compilation must reject reserved system domain: " + domain);
            assertTrue(userResult.diagnostics().stream().anyMatch(d ->
                    d.canonicalCode().filter("E038"::equals).isPresent()
                        && d.symbolicId().filter("ERR_RESERVED_DOMAIN_PROHIBITED"::equals).isPresent()),
                "Must report E038 / ERR_RESERVED_DOMAIN_PROHIBITED diagnostic");

            StvnCompilationResult<StvnDocument> systemResult =
                StvnCompiler.compile(envelope, "probe.stvn", StvnParserConfig.SYSTEM_DEFAULT);
            assertFalse(systemResult.hasErrors(), "System catalog envelope must compile cleanly under SYSTEM_DEFAULT for domain: " + domain);

            Optional<String> unpacked = StvnCasPackager.unpackSourceText(envelope);
            if ("stvn_cas".equals(domain)) {
                assertTrue(unpacked.isPresent());
                assertEquals(innerSource, unpacked.get());
            } else {
                assertTrue(unpacked.isEmpty(), "unpackSourceText must reject non-stvn_cas domain: " + domain);
            }
        }
    }
}
