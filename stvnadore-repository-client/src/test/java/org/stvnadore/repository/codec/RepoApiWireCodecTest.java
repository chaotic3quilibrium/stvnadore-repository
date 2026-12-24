package org.stvnadore.repository.codec;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnDiagnostic;
import org.stvnadore.core.StvnDiagnostic.DiagnosticSeverity;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.stdlib.StvnRepoApi.SymbolRootKind;
import org.stvnadore.repository.codec.RepoContentNegotiation.AcceptDecision;
import org.stvnadore.repository.codec.RepoContentNegotiation.WireRepresentation;
import org.stvnadore.repository.codec.RepoContentNegotiation.WriteContentTypeDecision;
import org.stvnadore.repository.protocol.AliasConflictDetail;
import org.stvnadore.repository.protocol.AmbiguousWireTypeError;
import org.stvnadore.repository.protocol.AuthMode;
import org.stvnadore.repository.protocol.CatalogPage;
import org.stvnadore.repository.protocol.CompileDiagnostic;
import org.stvnadore.repository.protocol.ConflictError;
import org.stvnadore.repository.protocol.ConflictKind;
import org.stvnadore.repository.protocol.DiagnosticSpan;
import org.stvnadore.repository.protocol.DomainForbiddenError;
import org.stvnadore.repository.protocol.DryRunVerdict;
import org.stvnadore.repository.protocol.ProtocolError;
import org.stvnadore.repository.protocol.ProtocolErrorCode;
import org.stvnadore.repository.protocol.RegistryMode;
import org.stvnadore.repository.protocol.RepoErrorEnvelope;
import org.stvnadore.repository.protocol.SandboxRebindReceipt;
import org.stvnadore.repository.protocol.SandboxResetReceipt;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;
import org.stvnadore.repository.protocol.SchemaConflictDetail;
import org.stvnadore.repository.protocol.SchemaDetail;
import org.stvnadore.repository.protocol.ServerHealth;
import org.stvnadore.repository.protocol.SymbolCategory;
import org.stvnadore.repository.protocol.SymbolSummary;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit and upstream shared-fixture conformance suite verifying {@link RepoApiWireCodec} and
 * {@link RepoContentNegotiation} across all {@code repo_api_v1.stvn_repo.stvn_d} types in both
 * Strategy {@code 0x07} ({@code 0x87}) binary and zero-warning hermetic {@code .stvn} text modes.
 */
class RepoApiWireCodecTest {

    private static final String HASH_A = "5da5eff2b68b503cc7f21502aca46ad6411505a3cb90369ad6a4537c7ec8069f";
    private static final String HASH_B = "3d985de547399a8cc5808a35b9b7ab8488132b47fab156bbe1f99b8b472c9fd8";
    private static final String UUID_A = "264f1614-1b0c-8327-b848-06026c9f22ba";
    private static final OffsetDateTime TS_UTC = OffsetDateTime.of(2026, 12, 24, 13, 0, 0, 123_000_000, ZoneOffset.UTC);

    @Test
    @DisplayName("CODEC-01: ServerHealth, SchemaCatalogEntry, DryRunVerdict, CatalogPage, SchemaDetail, and Sandbox receipts round-trip in 0x87 binary and 0-warning hermetic .stvn text")
    void testControlPlaneSuccessPayloadsRoundTripBinaryAndZeroWarningText() {
        ServerHealth health = new ServerHealth(
            "2.1.0",
            "2.1.0",
            RegistryMode.LOCAL_SANDBOX,
            AuthMode.API_TOKEN,
            false,
            true,
            true,
            Optional.of("ci_publisher"),
            List.of("billing", "commerce")
        );
        byte[] healthBin = RepoApiWireCodec.encodeServerHealthBinary(health);
        assertEquals((byte) 0x87, healthBin[4]);
        assertEquals(health, RepoApiWireCodec.decodeServerHealthBinary(healthBin));

        String healthText = RepoApiWireCodec.encodeServerHealthText(health);
        assertZeroWarningStrictCompile(healthText, "health_probe.stvn");
        assertEquals(health, RepoApiWireCodec.decodeServerHealthText(healthText));

        SchemaCatalogEntry entry = new SchemaCatalogEntry(
            "orders_v2.commerce.stvn_d",
            "commerce",
            HASH_A,
            Optional.of(HASH_B),
            TS_UTC,
            1
        );
        byte[] entryBin = RepoApiWireCodec.encodeSchemaCatalogEntryBinary(entry);
        assertEquals((byte) 0x87, entryBin[4]);
        assertEquals(entry, RepoApiWireCodec.decodeSchemaCatalogEntryBinary(entryBin));
        String entryText = RepoApiWireCodec.encodeSchemaCatalogEntryText(entry);
        assertZeroWarningStrictCompile(entryText, "publish_receipt.stvn");
        assertEquals(entry, RepoApiWireCodec.decodeSchemaCatalogEntryText(entryText));

        CompileDiagnostic w002 = CompileDiagnostic.located(
            "W002",
            "WARN_DOCUMENT_DOMAIN_OMITTED_IN_FILENAME",
            "Declared #domain 'commerce' is omitted from filename stem slot 1 { #name \"orders_v2\" }",
            4, 12, 58, 73
        );
        DryRunVerdict dryRun = new DryRunVerdict(true, entry, List.of(w002));
        assertEquals(dryRun, RepoApiWireCodec.decodeDryRunVerdictBinary(RepoApiWireCodec.encodeDryRunVerdictBinary(dryRun)));
        String dryRunText = RepoApiWireCodec.encodeDryRunVerdictText(dryRun);
        assertZeroWarningStrictCompile(dryRunText, "dry_run.stvn");
        assertEquals(dryRun, RepoApiWireCodec.decodeDryRunVerdictText(dryRunText));

        CatalogPage page = new CatalogPage(List.of(entry), 1, 100, 0);
        assertEquals(page, RepoApiWireCodec.decodeCatalogPageBinary(RepoApiWireCodec.encodeCatalogPageBinary(page)));
        String pageText = RepoApiWireCodec.encodeCatalogPageText(page);
        assertZeroWarningStrictCompile(pageText, "catalog_page.stvn");
        assertEquals(page, RepoApiWireCodec.decodeCatalogPageText(pageText));

        List<SymbolSummary> allRootKinds = new ArrayList<>();
        int idx = 0;
        for (SymbolRootKind rootKind : SymbolRootKind.values()) {
            allRootKinds.add(new SymbolSummary(
                ":commerce/Type_" + idx,
                SymbolCategory.TYPE,
                rootKind,
                Optional.of(HASH_A),
                Optional.of(UUID_A)
            ));
            idx++;
        }
        allRootKinds.add(new SymbolSummary(
            "#commerce/DEFAULT_LIMIT",
            SymbolCategory.CONSTANT,
            SymbolRootKind.INT,
            Optional.empty(),
            Optional.empty()
        ));

        SchemaDetail detail = new SchemaDetail(entry, List.of(HASH_B), allRootKinds);
        byte[] detailBin = RepoApiWireCodec.encodeSchemaDetailBinary(detail);
        assertEquals((byte) 0x87, detailBin[4]);
        assertEquals(detail, RepoApiWireCodec.decodeSchemaDetailBinary(detailBin));
        String detailText = RepoApiWireCodec.encodeSchemaDetailText(detail);
        assertZeroWarningStrictCompile(detailText, "schema_detail.stvn");
        assertEquals(detail, RepoApiWireCodec.decodeSchemaDetailText(detailText));

        SandboxRebindReceipt rebindReceipt = new SandboxRebindReceipt(entry, HASH_B, List.of(w002));
        assertEquals(
            rebindReceipt,
            RepoApiWireCodec.decodeSandboxRebindReceiptBinary(RepoApiWireCodec.encodeSandboxRebindReceiptBinary(rebindReceipt))
        );
        String rebindText = RepoApiWireCodec.encodeSandboxRebindReceiptText(rebindReceipt);
        assertZeroWarningStrictCompile(rebindText, "rebind_receipt.stvn");
        assertEquals(rebindReceipt, RepoApiWireCodec.decodeSandboxRebindReceiptText(rebindText));

        SandboxResetReceipt resetReceipt = new SandboxResetReceipt(4, 4);
        assertEquals(
            resetReceipt,
            RepoApiWireCodec.decodeSandboxResetReceiptBinary(RepoApiWireCodec.encodeSandboxResetReceiptBinary(resetReceipt))
        );
        String resetText = RepoApiWireCodec.encodeSandboxResetReceiptText(resetReceipt);
        assertZeroWarningStrictCompile(resetText, "reset_receipt.stvn");
        assertEquals(resetReceipt, RepoApiWireCodec.decodeSandboxResetReceiptText(resetText));
    }

    @Test
    @DisplayName("CODEC-02: All 5 RepoErrorEnvelope union branches and located (#Some) vs. unlocated (#None) diagnostic spans round-trip losslessly")
    void testAllFiveRepoErrorEnvelopeBranchesAndDiagnosticSpanTotality() {
        StvnDiagnostic unlocatedCore = StvnDiagnostic.ofDual(
            "Header preimage mismatch",
            DiagnosticSeverity.ERROR,
            -1, -1, -1, -1,
            "E031",
            "ERR_CAS_PREIMAGE_MISMATCH"
        );
        CompileDiagnostic mappedUnlocated = CompileDiagnostic.fromStvnDiagnostic(unlocatedCore);
        assertTrue(mappedUnlocated.span().isEmpty());

        CompileDiagnostic locatedDiag = CompileDiagnostic.located(
            "E033",
            "ERR_DOCUMENT_DOMAIN_MISMATCH",
            "Declared #domain 'billing' does not match filename stem slot 1 'commerce'",
            4, 12, 64, 73
        );
        assertEquals(Optional.of(new DiagnosticSpan(4, 12, 64, 73)), locatedDiag.span());

        SchemaCatalogEntry cand1 = new SchemaCatalogEntry("a.commerce.stvn_d", "commerce", HASH_A, Optional.empty(), TS_UTC, 0);
        SchemaCatalogEntry cand2 = new SchemaCatalogEntry("b.billing.stvn_d", "billing", HASH_B, Optional.empty(), TS_UTC, 0);

        List<RepoErrorEnvelope> envelopes = List.of(
            new RepoErrorEnvelope.ValidationFailed(List.of(locatedDiag, mappedUnlocated)),
            new RepoErrorEnvelope.Conflict(new ConflictError.AliasConflict(
                new AliasConflictDetail("alias.commerce.stvn_d", "orders.commerce.stvn_d", HASH_A)
            )),
            new RepoErrorEnvelope.Conflict(new ConflictError.SchemaConflict(
                new SchemaConflictDetail(
                    ConflictKind.STALE_SANDBOX_CAS,
                    "orders.commerce.stvn_d",
                    "commerce",
                    HASH_A,
                    TS_UTC,
                    "orders.commerce.stvn_d",
                    HASH_B
                )
            )),
            new RepoErrorEnvelope.DomainForbidden(new DomainForbiddenError(
                "billing_ci",
                "gaming",
                List.of("billing"),
                "Principal 'billing_ci' is not authorized to publish to domain 'gaming'."
            )),
            new RepoErrorEnvelope.AmbiguousWireType(new AmbiguousWireTypeError(HASH_A, List.of(cand1, cand2))),
            new RepoErrorEnvelope.Protocol(ProtocolError.of(
                ProtocolErrorCode.STORAGE_UNAVAILABLE,
                "Physical CAS filesystem failed to write schema envelope."
            ))
        );

        int idx = 0;
        for (RepoErrorEnvelope env : envelopes) {
            byte[] bin = RepoApiWireCodec.encodeErrorEnvelopeBinary(env);
            assertEquals((byte) 0x87, bin[4]);
            assertEquals(env, RepoApiWireCodec.decodeErrorEnvelopeBinary(bin));

            String text = RepoApiWireCodec.encodeErrorEnvelopeText(env);
            assertZeroWarningStrictCompile(text, "error_" + idx + ".stvn");
            assertEquals(env, RepoApiWireCodec.decodeErrorEnvelopeText(text));
            idx++;
        }
    }

    @Test
    @DisplayName("CODEC-03: Upstream shared-fixtures/repository/wire golden 0x87 binary and hermetic .stvn pairs decode and re-encode byte-for-byte")
    void testUpstreamSharedFixturesControlPlane0x87WireParity() throws Exception {
        Path wireDir = Paths.get("target/test-classes/fixtures/repository/wire");
        Path healthTextPath = wireDir.resolve("control_plane_health_0x87.stvn");
        Path healthBinPath = wireDir.resolve("control_plane_health_0x87.stvn_b");
        Path errTextPath = wireDir.resolve("control_plane_error_envelope_0x87.stvn");
        Path errBinPath = wireDir.resolve("control_plane_error_envelope_0x87.stvn_b");

        assertTrue(Files.isRegularFile(healthBinPath), "Missing unpacked fixture: " + healthBinPath);
        assertTrue(Files.isRegularFile(errBinPath), "Missing unpacked fixture: " + errBinPath);

        String goldenHealthText = Files.readString(healthTextPath, StandardCharsets.UTF_8);
        byte[] goldenHealthBin = Files.readAllBytes(healthBinPath);
        ServerHealth decodedHealthFromBin = RepoApiWireCodec.decodeServerHealthBinary(goldenHealthBin);
        ServerHealth decodedHealthFromText = RepoApiWireCodec.decodeServerHealthText(goldenHealthText);
        assertEquals(decodedHealthFromText, decodedHealthFromBin);
        assertArrayEquals(goldenHealthBin, RepoApiWireCodec.encodeServerHealthBinary(decodedHealthFromBin));
        assertEquals(goldenHealthText, RepoApiWireCodec.encodeServerHealthText(decodedHealthFromText));

        String goldenErrText = Files.readString(errTextPath, StandardCharsets.UTF_8);
        byte[] goldenErrBin = Files.readAllBytes(errBinPath);
        RepoErrorEnvelope decodedErrFromBin = RepoApiWireCodec.decodeErrorEnvelopeBinary(goldenErrBin);
        RepoErrorEnvelope decodedErrFromText = RepoApiWireCodec.decodeErrorEnvelopeText(goldenErrText);
        assertEquals(decodedErrFromText, decodedErrFromBin);
        assertArrayEquals(goldenErrBin, RepoApiWireCodec.encodeErrorEnvelopeBinary(decodedErrFromBin));
        assertEquals(goldenErrText, RepoApiWireCodec.encodeErrorEnvelopeText(decodedErrFromText));
    }

    @Test
    @DisplayName("CODEC-04: RFC 9110 Accept and Content-Type negotiation selects 0x87 binary, hermetic text, or 406/415 deterministically")
    void testAcceptAndContentTypeNegotiation() {
        assertEquals(
            new AcceptDecision.Selected(WireRepresentation.STVN_TEXT),
            RepoContentNegotiation.negotiateAccept(Optional.empty())
        );
        assertEquals(
            new AcceptDecision.Selected(WireRepresentation.STVN_TEXT),
            RepoContentNegotiation.negotiateAccept(Optional.of("*/*"))
        );
        assertEquals(
            new AcceptDecision.Selected(WireRepresentation.STVN_TEXT),
            RepoContentNegotiation.negotiateAccept(Optional.of("application/stvn; charset=utf-8"))
        );
        assertEquals(
            new AcceptDecision.Selected(WireRepresentation.STVN_BINARY),
            RepoContentNegotiation.negotiateAccept(Optional.of("application/stvn-bin; proto=1"))
        );
        assertEquals(
            new AcceptDecision.Selected(WireRepresentation.STVN_BINARY),
            RepoContentNegotiation.negotiateAccept(Optional.of("application/stvn; q=0.5, application/stvn-bin; q=0.9"))
        );
        assertInstanceOf(
            AcceptDecision.NotAcceptable.class,
            RepoContentNegotiation.negotiateAccept(Optional.of("application/json"))
        );
        assertInstanceOf(
            AcceptDecision.NotAcceptable.class,
            RepoContentNegotiation.negotiateAccept(Optional.of("application/stvn-bin; proto=2"))
        );

        assertInstanceOf(
            WriteContentTypeDecision.TextSchema.class,
            RepoContentNegotiation.classifyDualWriteContentType(Optional.of("application/stvn; charset=utf-8"))
        );
        assertInstanceOf(
            WriteContentTypeDecision.BinarySchema.class,
            RepoContentNegotiation.classifyDualWriteContentType(Optional.of("application/stvn-bin; proto=1"))
        );
        assertInstanceOf(
            WriteContentTypeDecision.Unsupported.class,
            RepoContentNegotiation.classifyDualWriteContentType(Optional.of("application/json"))
        );
        assertInstanceOf(
            WriteContentTypeDecision.BinarySchema.class,
            RepoContentNegotiation.classifyDedicatedBinaryContentType(Optional.empty())
        );
        assertInstanceOf(
            WriteContentTypeDecision.Unsupported.class,
            RepoContentNegotiation.classifyDedicatedBinaryContentType(Optional.of("application/json"))
        );
    }

    private static void assertZeroWarningStrictCompile(String hermeticStvn, String arbitraryFileName) {
        assertFalse(hermeticStvn.contains("\r"), "Hermetic STVN text must use pure Unix LF");
        StvnCompilationResult<StvnDocument> compiled = StvnCompiler.compile(
            hermeticStvn,
            arbitraryFileName,
            StvnParserConfig.STRICT
        );
        assertFalse(compiled.hasErrors(), () -> "Hermetic STVN text emitted errors: " + compiled.diagnostics() + "\n" + hermeticStvn);
        assertFalse(compiled.hasWarnings(), () -> "Hermetic STVN text emitted warnings: " + compiled.diagnostics() + "\n" + hermeticStvn);
    }
}
