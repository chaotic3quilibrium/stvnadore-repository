package org.stvnadore.repository.codec;

import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.binary.StvnBinaryDecoder.RootPointer;
import org.stvnadore.core.binary.StvnBinaryEncoder;
import org.stvnadore.core.binary.StvnSchemaHasher;
import org.stvnadore.core.binary.exceptions.StvnSerializationException;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.ir.StvnSchema.DateTimeMode;
import org.stvnadore.core.ir.StvnSchema.EitherSchema;
import org.stvnadore.core.ir.StvnSchema.EnumSchema;
import org.stvnadore.core.ir.StvnSchema.OptionSchema;
import org.stvnadore.core.ir.StvnSchema.SeqSchema;
import org.stvnadore.core.ir.StvnSchema.TupleSchema;
import org.stvnadore.core.ir.StvnSchema.UnionSchema;
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.core.ir.StvnValue.EitherBranch;
import org.stvnadore.core.ir.StvnValue.StvnBoolean;
import org.stvnadore.core.ir.StvnValue.StvnDateTime;
import org.stvnadore.core.ir.StvnValue.StvnEither;
import org.stvnadore.core.ir.StvnValue.StvnEnum;
import org.stvnadore.core.ir.StvnValue.StvnInt;
import org.stvnadore.core.ir.StvnValue.StvnOption;
import org.stvnadore.core.ir.StvnValue.StvnSeq;
import org.stvnadore.core.ir.StvnValue.StvnString;
import org.stvnadore.core.ir.StvnValue.StvnTuple;
import org.stvnadore.core.ir.StvnValue.StvnUnion;
import org.stvnadore.core.stdlib.StvnRepoApi;
import org.stvnadore.core.stdlib.StvnRepoApi.SymbolRootKind;
import org.stvnadore.repository.codec.RepoContentNegotiation.WireRepresentation;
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

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Total, reflection-free Pure-STVN wire codec translating Tier 1 {@code org.stvnadore.repository.protocol}
 * records to and from Strategy {@code 0x07} ({@code 0x87}) {@code application/stvn-bin} binary frames
 * and zero-warning hermetic {@code application/stvn} {@code #BODY} documents governed by
 * {@link StvnRepoApi}.
 *
 * @since 2.1.0
 */
public final class RepoApiWireCodec {

    private static final String TYPE_SERVER_HEALTH = "ServerHealth";
    private static final String TYPE_SCHEMA_CATALOG_ENTRY = "SchemaCatalogEntry";
    private static final String TYPE_DRY_RUN_VERDICT = "DryRunVerdict";
    private static final String TYPE_CATALOG_PAGE = "CatalogPage";
    private static final String TYPE_SCHEMA_DETAIL = "SchemaDetail";
    private static final String TYPE_SANDBOX_REBIND_RECEIPT = "SandboxRebindReceipt";
    private static final String TYPE_SANDBOX_RESET_RECEIPT = "SandboxResetReceipt";
    private static final String TYPE_REPO_ERROR_ENVELOPE = "RepoErrorEnvelope";

    private record CachedRootSchema(String bareName, StvnSchema schema, byte[] wireSha256) {
        static CachedRootSchema load(String bareName) {
            StvnSchema resolved = StvnRepoApi.findControlPlaneType(bareName)
                .orElseThrow(() -> new IllegalStateException("Missing bundled repo_api_v1 type: " + bareName));
            byte[] sha = StvnSchemaHasher.computeSha256(resolved);
            return new CachedRootSchema(bareName, resolved, sha);
        }
    }

    private static final CachedRootSchema ROOT_SERVER_HEALTH = CachedRootSchema.load(TYPE_SERVER_HEALTH);
    private static final CachedRootSchema ROOT_SCHEMA_CATALOG_ENTRY = CachedRootSchema.load(TYPE_SCHEMA_CATALOG_ENTRY);
    private static final CachedRootSchema ROOT_DRY_RUN_VERDICT = CachedRootSchema.load(TYPE_DRY_RUN_VERDICT);
    private static final CachedRootSchema ROOT_CATALOG_PAGE = CachedRootSchema.load(TYPE_CATALOG_PAGE);
    private static final CachedRootSchema ROOT_SCHEMA_DETAIL = CachedRootSchema.load(TYPE_SCHEMA_DETAIL);
    private static final CachedRootSchema ROOT_SANDBOX_REBIND_RECEIPT = CachedRootSchema.load(TYPE_SANDBOX_REBIND_RECEIPT);
    private static final CachedRootSchema ROOT_SANDBOX_RESET_RECEIPT = CachedRootSchema.load(TYPE_SANDBOX_RESET_RECEIPT);
    private static final CachedRootSchema ROOT_REPO_ERROR_ENVELOPE = CachedRootSchema.load(TYPE_REPO_ERROR_ENVELOPE);

    private RepoApiWireCodec() {
        // Non-instantiable stateless wire codec
    }

    // =========================================================================
    // 1. SERVER HEALTH (:ServerHealth)
    // =========================================================================

    /**
     * Encodes a {@link ServerHealth} record in the negotiated wire representation.
     *
     * @param representation target STVN wire representation
     * @param health         server health snapshot
     * @return UTF-8 bytes or Strategy {@code 0x07} ({@code 0x87}) binary frame
     */
    public static byte[] encodeServerHealth(WireRepresentation representation, ServerHealth health) {
        return encodeRoot(representation, ROOT_SERVER_HEALTH, toServerHealthValue(health));
    }

    /**
     * Encodes a {@link ServerHealth} record as a hermetic UTF-8 {@code .stvn} {@code #BODY} document.
     *
     * @param health server health snapshot
     * @return hermetic UTF-8 {@code .stvn} text ending with {@code \n}
     */
    public static String encodeServerHealthText(ServerHealth health) {
        return StvnRepoApi.formatHermeticControlPlaneBody(ROOT_SERVER_HEALTH.bareName(), toServerHealthValue(health));
    }

    /**
     * Encodes a {@link ServerHealth} record as a Strategy {@code 0x07} + CRC-32C ({@code 0x87}) binary frame.
     *
     * @param health server health snapshot
     * @return serialized {@code .stvn_b} byte array
     */
    public static byte[] encodeServerHealthBinary(ServerHealth health) {
        return encodeBinaryFrame(ROOT_SERVER_HEALTH, toServerHealthValue(health));
    }

    /**
     * Decodes a {@link ServerHealth} record from a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param bytes raw {@code .stvn_b} frame bytes
     * @return decoded {@link ServerHealth}
     */
    public static ServerHealth decodeServerHealthBinary(byte[] bytes) {
        return fromServerHealthValue(decodeBinaryValue(ROOT_SERVER_HEALTH, bytes));
    }

    /**
     * Decodes a {@link ServerHealth} record from a hermetic UTF-8 {@code .stvn} document.
     *
     * @param stvnText raw UTF-8 {@code .stvn} text
     * @return decoded {@link ServerHealth}
     */
    public static ServerHealth decodeServerHealthText(String stvnText) {
        return fromServerHealthValue(decodeTextValue(ROOT_SERVER_HEALTH, stvnText));
    }

    /**
     * Decodes a {@link ServerHealth} record according to {@code representation}.
     *
     * @param representation wire representation of {@code payloadBytes}
     * @param payloadBytes   raw response payload bytes
     * @return decoded {@link ServerHealth}
     */
    public static ServerHealth decodeServerHealth(WireRepresentation representation, byte[] payloadBytes) {
        return representation == WireRepresentation.STVN_BINARY
            ? decodeServerHealthBinary(payloadBytes)
            : decodeServerHealthText(new String(payloadBytes, StandardCharsets.UTF_8));
    }

    // =========================================================================
    // 2. SCHEMA CATALOG ENTRY (:SchemaCatalogEntry)
    // =========================================================================

    /**
     * Encodes a {@link SchemaCatalogEntry} record in the negotiated wire representation.
     *
     * @param representation target STVN wire representation
     * @param entry          schema catalog entry
     * @return UTF-8 bytes or Strategy {@code 0x07} ({@code 0x87}) binary frame
     */
    public static byte[] encodeSchemaCatalogEntry(WireRepresentation representation, SchemaCatalogEntry entry) {
        return encodeRoot(representation, ROOT_SCHEMA_CATALOG_ENTRY, toSchemaCatalogEntryValue(ROOT_SCHEMA_CATALOG_ENTRY.schema(), entry));
    }

    /**
     * Encodes a {@link SchemaCatalogEntry} record as a hermetic UTF-8 {@code .stvn} {@code #BODY} document.
     *
     * @param entry schema catalog entry
     * @return hermetic UTF-8 {@code .stvn} text
     */
    public static String encodeSchemaCatalogEntryText(SchemaCatalogEntry entry) {
        return StvnRepoApi.formatHermeticControlPlaneBody(
            ROOT_SCHEMA_CATALOG_ENTRY.bareName(),
            toSchemaCatalogEntryValue(ROOT_SCHEMA_CATALOG_ENTRY.schema(), entry)
        );
    }

    /**
     * Encodes a {@link SchemaCatalogEntry} record as a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param entry schema catalog entry
     * @return serialized {@code .stvn_b} byte array
     */
    public static byte[] encodeSchemaCatalogEntryBinary(SchemaCatalogEntry entry) {
        return encodeBinaryFrame(
            ROOT_SCHEMA_CATALOG_ENTRY,
            toSchemaCatalogEntryValue(ROOT_SCHEMA_CATALOG_ENTRY.schema(), entry)
        );
    }

    /**
     * Decodes a {@link SchemaCatalogEntry} record from a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param bytes raw {@code .stvn_b} frame bytes
     * @return decoded {@link SchemaCatalogEntry}
     */
    public static SchemaCatalogEntry decodeSchemaCatalogEntryBinary(byte[] bytes) {
        return fromSchemaCatalogEntryValue(decodeBinaryValue(ROOT_SCHEMA_CATALOG_ENTRY, bytes));
    }

    /**
     * Decodes a {@link SchemaCatalogEntry} record from a hermetic UTF-8 {@code .stvn} document.
     *
     * @param stvnText raw UTF-8 {@code .stvn} text
     * @return decoded {@link SchemaCatalogEntry}
     */
    public static SchemaCatalogEntry decodeSchemaCatalogEntryText(String stvnText) {
        return fromSchemaCatalogEntryValue(decodeTextValue(ROOT_SCHEMA_CATALOG_ENTRY, stvnText));
    }

    /**
     * Decodes a {@link SchemaCatalogEntry} record according to {@code representation}.
     *
     * @param representation wire representation of {@code payloadBytes}
     * @param payloadBytes   raw response payload bytes
     * @return decoded {@link SchemaCatalogEntry}
     */
    public static SchemaCatalogEntry decodeSchemaCatalogEntry(WireRepresentation representation, byte[] payloadBytes) {
        return representation == WireRepresentation.STVN_BINARY
            ? decodeSchemaCatalogEntryBinary(payloadBytes)
            : decodeSchemaCatalogEntryText(new String(payloadBytes, StandardCharsets.UTF_8));
    }

    // =========================================================================
    // 3. DRY-RUN VERDICT (:DryRunVerdict)
    // =========================================================================

    /**
     * Encodes a {@link DryRunVerdict} record in the negotiated wire representation.
     *
     * @param representation target STVN wire representation
     * @param verdict        dry-run verdict
     * @return UTF-8 bytes or Strategy {@code 0x07} ({@code 0x87}) binary frame
     */
    public static byte[] encodeDryRunVerdict(WireRepresentation representation, DryRunVerdict verdict) {
        return encodeRoot(representation, ROOT_DRY_RUN_VERDICT, toDryRunVerdictValue(verdict));
    }

    /**
     * Encodes a {@link DryRunVerdict} record as a hermetic UTF-8 {@code .stvn} {@code #BODY} document.
     *
     * @param verdict dry-run verdict
     * @return hermetic UTF-8 {@code .stvn} text
     */
    public static String encodeDryRunVerdictText(DryRunVerdict verdict) {
        return StvnRepoApi.formatHermeticControlPlaneBody(ROOT_DRY_RUN_VERDICT.bareName(), toDryRunVerdictValue(verdict));
    }

    /**
     * Encodes a {@link DryRunVerdict} record as a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param verdict dry-run verdict
     * @return serialized {@code .stvn_b} byte array
     */
    public static byte[] encodeDryRunVerdictBinary(DryRunVerdict verdict) {
        return encodeBinaryFrame(ROOT_DRY_RUN_VERDICT, toDryRunVerdictValue(verdict));
    }

    /**
     * Decodes a {@link DryRunVerdict} record from a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param bytes raw {@code .stvn_b} frame bytes
     * @return decoded {@link DryRunVerdict}
     */
    public static DryRunVerdict decodeDryRunVerdictBinary(byte[] bytes) {
        return fromDryRunVerdictValue(decodeBinaryValue(ROOT_DRY_RUN_VERDICT, bytes));
    }

    /**
     * Decodes a {@link DryRunVerdict} record from a hermetic UTF-8 {@code .stvn} document.
     *
     * @param stvnText raw UTF-8 {@code .stvn} text
     * @return decoded {@link DryRunVerdict}
     */
    public static DryRunVerdict decodeDryRunVerdictText(String stvnText) {
        return fromDryRunVerdictValue(decodeTextValue(ROOT_DRY_RUN_VERDICT, stvnText));
    }

    /**
     * Decodes a {@link DryRunVerdict} record according to {@code representation}.
     *
     * @param representation wire representation of {@code payloadBytes}
     * @param payloadBytes   raw response payload bytes
     * @return decoded {@link DryRunVerdict}
     */
    public static DryRunVerdict decodeDryRunVerdict(WireRepresentation representation, byte[] payloadBytes) {
        return representation == WireRepresentation.STVN_BINARY
            ? decodeDryRunVerdictBinary(payloadBytes)
            : decodeDryRunVerdictText(new String(payloadBytes, StandardCharsets.UTF_8));
    }

    // =========================================================================
    // 4. CATALOG PAGE (:CatalogPage)
    // =========================================================================

    /**
     * Encodes a {@link CatalogPage} record in the negotiated wire representation.
     *
     * @param representation target STVN wire representation
     * @param page           paginated catalog slice
     * @return UTF-8 bytes or Strategy {@code 0x07} ({@code 0x87}) binary frame
     */
    public static byte[] encodeCatalogPage(WireRepresentation representation, CatalogPage page) {
        return encodeRoot(representation, ROOT_CATALOG_PAGE, toCatalogPageValue(page));
    }

    /**
     * Encodes a {@link CatalogPage} record as a hermetic UTF-8 {@code .stvn} {@code #BODY} document.
     *
     * @param page paginated catalog slice
     * @return hermetic UTF-8 {@code .stvn} text
     */
    public static String encodeCatalogPageText(CatalogPage page) {
        return StvnRepoApi.formatHermeticControlPlaneBody(ROOT_CATALOG_PAGE.bareName(), toCatalogPageValue(page));
    }

    /**
     * Encodes a {@link CatalogPage} record as a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param page paginated catalog slice
     * @return serialized {@code .stvn_b} byte array
     */
    public static byte[] encodeCatalogPageBinary(CatalogPage page) {
        return encodeBinaryFrame(ROOT_CATALOG_PAGE, toCatalogPageValue(page));
    }

    /**
     * Decodes a {@link CatalogPage} record from a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param bytes raw {@code .stvn_b} frame bytes
     * @return decoded {@link CatalogPage}
     */
    public static CatalogPage decodeCatalogPageBinary(byte[] bytes) {
        return fromCatalogPageValue(decodeBinaryValue(ROOT_CATALOG_PAGE, bytes));
    }

    /**
     * Decodes a {@link CatalogPage} record from a hermetic UTF-8 {@code .stvn} document.
     *
     * @param stvnText raw UTF-8 {@code .stvn} text
     * @return decoded {@link CatalogPage}
     */
    public static CatalogPage decodeCatalogPageText(String stvnText) {
        return fromCatalogPageValue(decodeTextValue(ROOT_CATALOG_PAGE, stvnText));
    }

    /**
     * Decodes a {@link CatalogPage} record according to {@code representation}.
     *
     * @param representation wire representation of {@code payloadBytes}
     * @param payloadBytes   raw response payload bytes
     * @return decoded {@link CatalogPage}
     */
    public static CatalogPage decodeCatalogPage(WireRepresentation representation, byte[] payloadBytes) {
        return representation == WireRepresentation.STVN_BINARY
            ? decodeCatalogPageBinary(payloadBytes)
            : decodeCatalogPageText(new String(payloadBytes, StandardCharsets.UTF_8));
    }

    // =========================================================================
    // 5. SCHEMA DETAIL (:SchemaDetail)
    // =========================================================================

    /**
     * Encodes a {@link SchemaDetail} record in the negotiated wire representation.
     *
     * @param representation target STVN wire representation
     * @param detail         schema detail snapshot
     * @return UTF-8 bytes or Strategy {@code 0x07} ({@code 0x87}) binary frame
     */
    public static byte[] encodeSchemaDetail(WireRepresentation representation, SchemaDetail detail) {
        return encodeRoot(representation, ROOT_SCHEMA_DETAIL, toSchemaDetailValue(detail));
    }

    /**
     * Encodes a {@link SchemaDetail} record as a hermetic UTF-8 {@code .stvn} {@code #BODY} document.
     *
     * @param detail schema detail snapshot
     * @return hermetic UTF-8 {@code .stvn} text
     */
    public static String encodeSchemaDetailText(SchemaDetail detail) {
        return StvnRepoApi.formatHermeticControlPlaneBody(ROOT_SCHEMA_DETAIL.bareName(), toSchemaDetailValue(detail));
    }

    /**
     * Encodes a {@link SchemaDetail} record as a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param detail schema detail snapshot
     * @return serialized {@code .stvn_b} byte array
     */
    public static byte[] encodeSchemaDetailBinary(SchemaDetail detail) {
        return encodeBinaryFrame(ROOT_SCHEMA_DETAIL, toSchemaDetailValue(detail));
    }

    /**
     * Decodes a {@link SchemaDetail} record from a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param bytes raw {@code .stvn_b} frame bytes
     * @return decoded {@link SchemaDetail}
     */
    public static SchemaDetail decodeSchemaDetailBinary(byte[] bytes) {
        return fromSchemaDetailValue(decodeBinaryValue(ROOT_SCHEMA_DETAIL, bytes));
    }

    /**
     * Decodes a {@link SchemaDetail} record from a hermetic UTF-8 {@code .stvn} document.
     *
     * @param stvnText raw UTF-8 {@code .stvn} text
     * @return decoded {@link SchemaDetail}
     */
    public static SchemaDetail decodeSchemaDetailText(String stvnText) {
        return fromSchemaDetailValue(decodeTextValue(ROOT_SCHEMA_DETAIL, stvnText));
    }

    /**
     * Decodes a {@link SchemaDetail} record according to {@code representation}.
     *
     * @param representation wire representation of {@code payloadBytes}
     * @param payloadBytes   raw response payload bytes
     * @return decoded {@link SchemaDetail}
     */
    public static SchemaDetail decodeSchemaDetail(WireRepresentation representation, byte[] payloadBytes) {
        return representation == WireRepresentation.STVN_BINARY
            ? decodeSchemaDetailBinary(payloadBytes)
            : decodeSchemaDetailText(new String(payloadBytes, StandardCharsets.UTF_8));
    }

    // =========================================================================
    // 6. SANDBOX REBIND RECEIPT (:SandboxRebindReceipt)
    // =========================================================================

    /**
     * Encodes a {@link SandboxRebindReceipt} record in the negotiated wire representation.
     *
     * @param representation target STVN wire representation
     * @param receipt        sandbox rebind receipt
     * @return UTF-8 bytes or Strategy {@code 0x07} ({@code 0x87}) binary frame
     */
    public static byte[] encodeSandboxRebindReceipt(WireRepresentation representation, SandboxRebindReceipt receipt) {
        return encodeRoot(representation, ROOT_SANDBOX_REBIND_RECEIPT, toSandboxRebindReceiptValue(receipt));
    }

    /**
     * Encodes a {@link SandboxRebindReceipt} record as a hermetic UTF-8 {@code .stvn} {@code #BODY} document.
     *
     * @param receipt sandbox rebind receipt
     * @return hermetic UTF-8 {@code .stvn} text
     */
    public static String encodeSandboxRebindReceiptText(SandboxRebindReceipt receipt) {
        return StvnRepoApi.formatHermeticControlPlaneBody(
            ROOT_SANDBOX_REBIND_RECEIPT.bareName(),
            toSandboxRebindReceiptValue(receipt)
        );
    }

    /**
     * Encodes a {@link SandboxRebindReceipt} record as a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param receipt sandbox rebind receipt
     * @return serialized {@code .stvn_b} byte array
     */
    public static byte[] encodeSandboxRebindReceiptBinary(SandboxRebindReceipt receipt) {
        return encodeBinaryFrame(ROOT_SANDBOX_REBIND_RECEIPT, toSandboxRebindReceiptValue(receipt));
    }

    /**
     * Decodes a {@link SandboxRebindReceipt} record from a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param bytes raw {@code .stvn_b} frame bytes
     * @return decoded {@link SandboxRebindReceipt}
     */
    public static SandboxRebindReceipt decodeSandboxRebindReceiptBinary(byte[] bytes) {
        return fromSandboxRebindReceiptValue(decodeBinaryValue(ROOT_SANDBOX_REBIND_RECEIPT, bytes));
    }

    /**
     * Decodes a {@link SandboxRebindReceipt} record from a hermetic UTF-8 {@code .stvn} document.
     *
     * @param stvnText raw UTF-8 {@code .stvn} text
     * @return decoded {@link SandboxRebindReceipt}
     */
    public static SandboxRebindReceipt decodeSandboxRebindReceiptText(String stvnText) {
        return fromSandboxRebindReceiptValue(decodeTextValue(ROOT_SANDBOX_REBIND_RECEIPT, stvnText));
    }

    /**
     * Decodes a {@link SandboxRebindReceipt} record according to {@code representation}.
     *
     * @param representation wire representation of {@code payloadBytes}
     * @param payloadBytes   raw response payload bytes
     * @return decoded {@link SandboxRebindReceipt}
     */
    public static SandboxRebindReceipt decodeSandboxRebindReceipt(WireRepresentation representation, byte[] payloadBytes) {
        return representation == WireRepresentation.STVN_BINARY
            ? decodeSandboxRebindReceiptBinary(payloadBytes)
            : decodeSandboxRebindReceiptText(new String(payloadBytes, StandardCharsets.UTF_8));
    }

    // =========================================================================
    // 7. SANDBOX RESET RECEIPT (:SandboxResetReceipt)
    // =========================================================================

    /**
     * Encodes a {@link SandboxResetReceipt} record in the negotiated wire representation.
     *
     * @param representation target STVN wire representation
     * @param receipt        sandbox reset receipt
     * @return UTF-8 bytes or Strategy {@code 0x07} ({@code 0x87}) binary frame
     */
    public static byte[] encodeSandboxResetReceipt(WireRepresentation representation, SandboxResetReceipt receipt) {
        return encodeRoot(representation, ROOT_SANDBOX_RESET_RECEIPT, toSandboxResetReceiptValue(receipt));
    }

    /**
     * Encodes a {@link SandboxResetReceipt} record as a hermetic UTF-8 {@code .stvn} {@code #BODY} document.
     *
     * @param receipt sandbox reset receipt
     * @return hermetic UTF-8 {@code .stvn} text
     */
    public static String encodeSandboxResetReceiptText(SandboxResetReceipt receipt) {
        return StvnRepoApi.formatHermeticControlPlaneBody(
            ROOT_SANDBOX_RESET_RECEIPT.bareName(),
            toSandboxResetReceiptValue(receipt)
        );
    }

    /**
     * Encodes a {@link SandboxResetReceipt} record as a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param receipt sandbox reset receipt
     * @return serialized {@code .stvn_b} byte array
     */
    public static byte[] encodeSandboxResetReceiptBinary(SandboxResetReceipt receipt) {
        return encodeBinaryFrame(ROOT_SANDBOX_RESET_RECEIPT, toSandboxResetReceiptValue(receipt));
    }

    /**
     * Decodes a {@link SandboxResetReceipt} record from a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param bytes raw {@code .stvn_b} frame bytes
     * @return decoded {@link SandboxResetReceipt}
     */
    public static SandboxResetReceipt decodeSandboxResetReceiptBinary(byte[] bytes) {
        return fromSandboxResetReceiptValue(decodeBinaryValue(ROOT_SANDBOX_RESET_RECEIPT, bytes));
    }

    /**
     * Decodes a {@link SandboxResetReceipt} record from a hermetic UTF-8 {@code .stvn} document.
     *
     * @param stvnText raw UTF-8 {@code .stvn} text
     * @return decoded {@link SandboxResetReceipt}
     */
    public static SandboxResetReceipt decodeSandboxResetReceiptText(String stvnText) {
        return fromSandboxResetReceiptValue(decodeTextValue(ROOT_SANDBOX_RESET_RECEIPT, stvnText));
    }

    /**
     * Decodes a {@link SandboxResetReceipt} record according to {@code representation}.
     *
     * @param representation wire representation of {@code payloadBytes}
     * @param payloadBytes   raw response payload bytes
     * @return decoded {@link SandboxResetReceipt}
     */
    public static SandboxResetReceipt decodeSandboxResetReceipt(WireRepresentation representation, byte[] payloadBytes) {
        return representation == WireRepresentation.STVN_BINARY
            ? decodeSandboxResetReceiptBinary(payloadBytes)
            : decodeSandboxResetReceiptText(new String(payloadBytes, StandardCharsets.UTF_8));
    }

    // =========================================================================
    // 8. REPO ERROR ENVELOPE (:RepoErrorEnvelope)
    // =========================================================================

    /**
     * Encodes a 5-branch {@link RepoErrorEnvelope} in the negotiated wire representation.
     *
     * @param representation target STVN wire representation
     * @param envelope       control-plane error envelope
     * @return UTF-8 bytes or Strategy {@code 0x07} ({@code 0x87}) binary frame
     */
    public static byte[] encodeErrorEnvelope(WireRepresentation representation, RepoErrorEnvelope envelope) {
        return encodeRoot(representation, ROOT_REPO_ERROR_ENVELOPE, toRepoErrorEnvelopeValue(envelope));
    }

    /**
     * Encodes a {@link RepoErrorEnvelope} as a hermetic UTF-8 {@code .stvn} {@code #BODY} document.
     *
     * @param envelope control-plane error envelope
     * @return hermetic UTF-8 {@code .stvn} text
     */
    public static String encodeErrorEnvelopeText(RepoErrorEnvelope envelope) {
        return StvnRepoApi.formatHermeticControlPlaneBody(
            ROOT_REPO_ERROR_ENVELOPE.bareName(),
            toRepoErrorEnvelopeValue(envelope)
        );
    }

    /**
     * Encodes a {@link RepoErrorEnvelope} as a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param envelope control-plane error envelope
     * @return serialized {@code .stvn_b} byte array
     */
    public static byte[] encodeErrorEnvelopeBinary(RepoErrorEnvelope envelope) {
        return encodeBinaryFrame(ROOT_REPO_ERROR_ENVELOPE, toRepoErrorEnvelopeValue(envelope));
    }

    /**
     * Decodes a {@link RepoErrorEnvelope} from a Strategy {@code 0x07} ({@code 0x87}) binary frame.
     *
     * @param bytes raw {@code .stvn_b} frame bytes
     * @return decoded {@link RepoErrorEnvelope}
     */
    public static RepoErrorEnvelope decodeErrorEnvelopeBinary(byte[] bytes) {
        return fromRepoErrorEnvelopeValue(decodeBinaryValue(ROOT_REPO_ERROR_ENVELOPE, bytes));
    }

    /**
     * Decodes a {@link RepoErrorEnvelope} from a hermetic UTF-8 {@code .stvn} document.
     *
     * @param stvnText raw UTF-8 {@code .stvn} text
     * @return decoded {@link RepoErrorEnvelope}
     */
    public static RepoErrorEnvelope decodeErrorEnvelopeText(String stvnText) {
        return fromRepoErrorEnvelopeValue(decodeTextValue(ROOT_REPO_ERROR_ENVELOPE, stvnText));
    }

    /**
     * Decodes a {@link RepoErrorEnvelope} according to {@code representation}.
     *
     * @param representation wire representation of {@code payloadBytes}
     * @param payloadBytes   raw response payload bytes
     * @return decoded {@link RepoErrorEnvelope}
     */
    public static RepoErrorEnvelope decodeErrorEnvelope(WireRepresentation representation, byte[] payloadBytes) {
        return representation == WireRepresentation.STVN_BINARY
            ? decodeErrorEnvelopeBinary(payloadBytes)
            : decodeErrorEnvelopeText(new String(payloadBytes, StandardCharsets.UTF_8));
    }

    // =========================================================================
    // 9. STRATEGY 0x08 (0x88) .stvn_bd DEFINITIONS ARTIFACT FRAMING
    // =========================================================================

    /**
     * Encodes a valid UTF-8 {@code .stvn_d} definitions schema into a Strategy {@code 0x08}
     * ({@link SchemaIdentityStrategy.SelfDescribingSchema}) + CRC-32C ({@code 0x88}) {@code .stvn_bd} frame.
     *
     * @param definitionsSourceText UTF-8 {@code .stvn_d} source text
     * @param schemaFileName        canonical {@code .stvn_d} filename used for compilation metadata extraction
     * @return serialized little-endian {@code .stvn_bd} byte array with Byte 4 equal to {@code 0x88}
     * @throws StvnSerializationException if {@code definitionsSourceText} fails compilation
     */
    public static byte[] encodeDefinitionsBinary0x88(String definitionsSourceText, String schemaFileName) {
        String effectiveName = schemaFileName.endsWith(StvnVocabulary.EXT_STVN_BD)
            ? schemaFileName.substring(0, schemaFileName.length() - StvnVocabulary.EXT_STVN_BD.length())
                + StvnVocabulary.EXT_STVN_D
            : schemaFileName;
        StvnCompilationResult<StvnDocument> compiled = StvnCompiler.compile(
            definitionsSourceText,
            effectiveName,
            StvnParserConfig.DEFAULT
        );
        if (compiled.hasErrors() || compiled.document().isEmpty()) {
            throw new StvnSerializationException(
                "Cannot encode invalid .stvn_d schema into Strategy 0x08 binary frame: " + compiled.diagnostics()
            );
        }
        StvnDocument doc = compiled.document().get();
        StvnBinaryEncoder encoder = new StvnBinaryEncoder(
            true,
            new SchemaIdentityStrategy.SelfDescribingSchema(definitionsSourceText),
            true
        );
        ByteBuffer encoded = doc.meta().isPresent()
            ? encoder.encodeDefinitionsText(definitionsSourceText, doc.meta().get())
            : encoder.encode(doc);
        byte[] bytes = new byte[encoded.remaining()];
        encoded.get(bytes);
        return bytes;
    }

    /**
     * Extracts the UTF-8 {@code .stvn_d} definitions source text from a Strategy {@code 0x08}
     * ({@code .stvn_bd}) binary frame, verifying magic header and CRC-32C integrity.
     *
     * @param stvnBdBytes raw {@code .stvn_bd} binary frame bytes
     * @return embedded UTF-8 {@code .stvn_d} definitions source text
     */
    public static String decodeDefinitionsBinary0x88(byte[] stvnBdBytes) {
        RootPointer root = StvnBinaryDecoder.open(ByteBuffer.wrap(stvnBdBytes));
        return StvnBinaryDecoder.extractDefinitionsSource(root);
    }

    // =========================================================================
    // 10. INTERNAL WIRE ENCODE / DECODE & VALUE PROJECTORS
    // =========================================================================

    private static byte[] encodeRoot(WireRepresentation representation, CachedRootSchema root, StvnValue value) {
        if (representation == WireRepresentation.STVN_BINARY) {
            return encodeBinaryFrame(root, value);
        }
        return StvnRepoApi.formatHermeticControlPlaneBody(root.bareName(), value).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] encodeBinaryFrame(CachedRootSchema root, StvnValue value) {
        StvnBinaryEncoder encoder = new StvnBinaryEncoder(
            true,
            new SchemaIdentityStrategy.ExplicitSha256(Arrays.copyOf(root.wireSha256(), root.wireSha256().length)),
            true
        );
        ByteBuffer buf = encoder.encode(value);
        byte[] bytes = new byte[buf.remaining()];
        buf.get(bytes);
        return bytes;
    }

    private static StvnValue decodeBinaryValue(CachedRootSchema expectedRoot, byte[] bytes) {
        if (bytes.length < 6) {
            throw new StvnSerializationException("Control-plane binary frame is truncated (" + bytes.length + " bytes)");
        }
        if (bytes[4] != (byte) 0x87) {
            throw new StvnSerializationException(
                "Control-plane binary frame must use Strategy 0x07 + CRC-32C (0x87), found: 0x"
                    + Integer.toHexString(Byte.toUnsignedInt(bytes[4])).toUpperCase(Locale.ROOT)
            );
        }
        RootPointer root = StvnBinaryDecoder.open(ByteBuffer.wrap(bytes), StvnRepoApi.repoApiWireRegistry());
        return StvnBinaryDecoder.unpack(root, expectedRoot.schema());
    }

    private static StvnValue decodeTextValue(CachedRootSchema expectedRoot, String stvnText) {
        StvnCompilationResult<StvnDocument> compiled = StvnCompiler.compile(
            stvnText,
            "response" + StvnVocabulary.EXT_STVN,
            StvnParserConfig.DEFAULT
        );
        if (compiled.hasErrors() || compiled.document().isEmpty() || compiled.document().get().payload().isEmpty()) {
            String summary = compiled.diagnostics().isEmpty()
                ? "missing payload"
                : compiled.diagnostics().getFirst().message();
            throw new StvnSerializationException(
                "Failed to compile control-plane STVN text response for " + expectedRoot.bareName() + ": " + summary
            );
        }
        StvnValue payload = compiled.document().get().payload().get();
        byte[] actualSha = StvnSchemaHasher.computeSha256(payload.schema());
        if (!Arrays.equals(actualSha, expectedRoot.wireSha256())) {
            throw new StvnSerializationException(
                "Control-plane STVN text root schema mismatch: expected " + expectedRoot.bareName()
            );
        }
        return payload;
    }

    private static StvnValue toServerHealthValue(ServerHealth health) {
        TupleSchema schema = requireTupleSchema(ROOT_SERVER_HEALTH.schema());
        List<StvnSchema> fields = schema.fieldSchemas();
        return new StvnTuple(schema, List.of(
            new StvnString(fields.get(0), health.serverVersion()),
            new StvnString(fields.get(1), health.stvnSpecVersion()),
            toEnumValue(fields.get(2), health.registryMode().ordinal()),
            toEnumValue(fields.get(3), health.authMode().ordinal()),
            new StvnBoolean(fields.get(4), health.readAuthRequired()),
            new StvnBoolean(fields.get(5), health.databaseHealthy()),
            new StvnBoolean(fields.get(6), health.casWritable()),
            toOptionalStringValue(fields.get(7), health.authenticatedPrincipal()),
            toStringSeqValue(fields.get(8), health.allowedDomains())
        ));
    }

    private static ServerHealth fromServerHealthValue(StvnValue value) {
        List<StvnValue> el = requireTupleElements(value, 9);
        return new ServerHealth(
            requireString(el.get(0)),
            requireString(el.get(1)),
            RegistryMode.values()[requireEnumOrdinal(el.get(2), RegistryMode.values().length)],
            AuthMode.values()[requireEnumOrdinal(el.get(3), AuthMode.values().length)],
            requireBoolean(el.get(4)),
            requireBoolean(el.get(5)),
            requireBoolean(el.get(6)),
            requireOptionalString(el.get(7)),
            requireStringSeq(el.get(8))
        );
    }

    private static StvnValue toSchemaCatalogEntryValue(StvnSchema entrySchema, SchemaCatalogEntry entry) {
        TupleSchema schema = requireTupleSchema(entrySchema);
        List<StvnSchema> fields = schema.fieldSchemas();
        return new StvnTuple(schema, List.of(
            new StvnString(fields.get(0), entry.schemaName()),
            new StvnString(fields.get(1), entry.domain()),
            new StvnString(fields.get(2), entry.casHash()),
            toOptionalStringValue(fields.get(3), entry.supersedesCasHash()),
            toOffsetDateTimeValue(fields.get(4), entry.createdAt()),
            toUnsignedIntValue(fields.get(5), entry.warningsCount())
        ));
    }

    private static SchemaCatalogEntry fromSchemaCatalogEntryValue(StvnValue value) {
        List<StvnValue> el = requireTupleElements(value, 6);
        return new SchemaCatalogEntry(
            requireString(el.get(0)),
            requireString(el.get(1)),
            requireString(el.get(2)),
            requireOptionalString(el.get(3)),
            requireOffsetDateTime(el.get(4)),
            requireInt(el.get(5))
        );
    }

    private static StvnValue toDryRunVerdictValue(DryRunVerdict verdict) {
        TupleSchema schema = requireTupleSchema(ROOT_DRY_RUN_VERDICT.schema());
        List<StvnSchema> fields = schema.fieldSchemas();
        return new StvnTuple(schema, List.of(
            new StvnBoolean(fields.get(0), verdict.wouldCreate()),
            toSchemaCatalogEntryValue(fields.get(1), verdict.projectedEntry()),
            toDiagnosticSeqValue(fields.get(2), verdict.nonBlockingWarnings())
        ));
    }

    private static DryRunVerdict fromDryRunVerdictValue(StvnValue value) {
        List<StvnValue> el = requireTupleElements(value, 3);
        return new DryRunVerdict(
            requireBoolean(el.get(0)),
            fromSchemaCatalogEntryValue(el.get(1)),
            fromDiagnosticSeqValue(el.get(2))
        );
    }

    private static StvnValue toCatalogPageValue(CatalogPage page) {
        TupleSchema schema = requireTupleSchema(ROOT_CATALOG_PAGE.schema());
        List<StvnSchema> fields = schema.fieldSchemas();
        SeqSchema itemsSchema = requireSeqSchema(fields.get(0));
        List<StvnValue> itemValues = new ArrayList<>(page.items().size());
        for (SchemaCatalogEntry item : page.items()) {
            itemValues.add(toSchemaCatalogEntryValue(itemsSchema.elementSchema(), item));
        }
        return new StvnTuple(schema, List.of(
            new StvnSeq(itemsSchema, itemValues),
            toUnsignedIntValue(fields.get(1), page.totalCount()),
            toUnsignedIntValue(fields.get(2), page.limit()),
            toUnsignedIntValue(fields.get(3), page.offset())
        ));
    }

    private static CatalogPage fromCatalogPageValue(StvnValue value) {
        List<StvnValue> el = requireTupleElements(value, 4);
        List<StvnValue> rawItems = requireSeqElements(el.get(0));
        List<SchemaCatalogEntry> items = new ArrayList<>(rawItems.size());
        for (StvnValue rawItem : rawItems) {
            items.add(fromSchemaCatalogEntryValue(rawItem));
        }
        return new CatalogPage(
            items,
            requireInt(el.get(1)),
            requireInt(el.get(2)),
            requireInt(el.get(3))
        );
    }

    private static StvnValue toSymbolSummaryValue(StvnSchema summarySchema, SymbolSummary summary) {
        TupleSchema schema = requireTupleSchema(summarySchema);
        List<StvnSchema> fields = schema.fieldSchemas();
        return new StvnTuple(schema, List.of(
            new StvnString(fields.get(0), summary.symbolFqni()),
            toEnumValue(fields.get(1), summary.category().ordinal()),
            toEnumValue(fields.get(2), summary.rootKind().ordinal()),
            toOptionalStringValue(fields.get(3), summary.typeSha256()),
            toOptionalStringValue(fields.get(4), summary.typeUuidV8())
        ));
    }

    private static SymbolSummary fromSymbolSummaryValue(StvnValue value) {
        List<StvnValue> el = requireTupleElements(value, 5);
        return new SymbolSummary(
            requireString(el.get(0)),
            SymbolCategory.values()[requireEnumOrdinal(el.get(1), SymbolCategory.values().length)],
            SymbolRootKind.values()[requireEnumOrdinal(el.get(2), SymbolRootKind.values().length)],
            requireOptionalString(el.get(3)),
            requireOptionalString(el.get(4))
        );
    }

    private static StvnValue toSchemaDetailValue(SchemaDetail detail) {
        TupleSchema schema = requireTupleSchema(ROOT_SCHEMA_DETAIL.schema());
        List<StvnSchema> fields = schema.fieldSchemas();
        SeqSchema symbolsSeqSchema = requireSeqSchema(fields.get(2));
        List<StvnValue> symbolValues = new ArrayList<>(detail.symbols().size());
        for (SymbolSummary symbol : detail.symbols()) {
            symbolValues.add(toSymbolSummaryValue(symbolsSeqSchema.elementSchema(), symbol));
        }
        return new StvnTuple(schema, List.of(
            toSchemaCatalogEntryValue(fields.get(0), detail.entry()),
            toStringSeqValue(fields.get(1), detail.supersededByCasHashes()),
            new StvnSeq(symbolsSeqSchema, symbolValues)
        ));
    }

    private static SchemaDetail fromSchemaDetailValue(StvnValue value) {
        List<StvnValue> el = requireTupleElements(value, 3);
        List<StvnValue> rawSymbols = requireSeqElements(el.get(2));
        List<SymbolSummary> symbols = new ArrayList<>(rawSymbols.size());
        for (StvnValue rawSymbol : rawSymbols) {
            symbols.add(fromSymbolSummaryValue(rawSymbol));
        }
        return new SchemaDetail(
            fromSchemaCatalogEntryValue(el.get(0)),
            requireStringSeq(el.get(1)),
            symbols
        );
    }

    private static StvnValue toSandboxRebindReceiptValue(SandboxRebindReceipt receipt) {
        TupleSchema schema = requireTupleSchema(ROOT_SANDBOX_REBIND_RECEIPT.schema());
        List<StvnSchema> fields = schema.fieldSchemas();
        return new StvnTuple(schema, List.of(
            toSchemaCatalogEntryValue(fields.get(0), receipt.updatedEntry()),
            new StvnString(fields.get(1), receipt.previousCasHash()),
            toDiagnosticSeqValue(fields.get(2), receipt.warnings())
        ));
    }

    private static SandboxRebindReceipt fromSandboxRebindReceiptValue(StvnValue value) {
        List<StvnValue> el = requireTupleElements(value, 3);
        return new SandboxRebindReceipt(
            fromSchemaCatalogEntryValue(el.get(0)),
            requireString(el.get(1)),
            fromDiagnosticSeqValue(el.get(2))
        );
    }

    private static StvnValue toSandboxResetReceiptValue(SandboxResetReceipt receipt) {
        TupleSchema schema = requireTupleSchema(ROOT_SANDBOX_RESET_RECEIPT.schema());
        List<StvnSchema> fields = schema.fieldSchemas();
        return new StvnTuple(schema, List.of(
            toUnsignedIntValue(fields.get(0), receipt.archivedSchemasCount()),
            toUnsignedIntValue(fields.get(1), receipt.archivedShardsCount())
        ));
    }

    private static SandboxResetReceipt fromSandboxResetReceiptValue(StvnValue value) {
        List<StvnValue> el = requireTupleElements(value, 2);
        return new SandboxResetReceipt(
            requireInt(el.get(0)),
            requireInt(el.get(1))
        );
    }

    private static StvnValue toRepoErrorEnvelopeValue(RepoErrorEnvelope envelope) {
        UnionSchema unionSchema = requireUnionSchema(ROOT_REPO_ERROR_ENVELOPE.schema());
        List<StvnSchema> branches = unionSchema.branchSchemas();
        return switch (envelope) {
            case RepoErrorEnvelope.ValidationFailed vf -> new StvnUnion(
                unionSchema,
                BigInteger.ONE,
                toDiagnosticSeqValue(branches.get(0), vf.diagnostics())
            );
            case RepoErrorEnvelope.Conflict cf -> new StvnUnion(
                unionSchema,
                BigInteger.TWO,
                toConflictErrorValue(branches.get(1), cf.conflict())
            );
            case RepoErrorEnvelope.DomainForbidden df -> new StvnUnion(
                unionSchema,
                BigInteger.valueOf(3),
                toDomainForbiddenValue(branches.get(2), df.error())
            );
            case RepoErrorEnvelope.AmbiguousWireType aw -> new StvnUnion(
                unionSchema,
                BigInteger.valueOf(4),
                toAmbiguousWireTypeValue(branches.get(3), aw.error())
            );
            case RepoErrorEnvelope.Protocol pr -> new StvnUnion(
                unionSchema,
                BigInteger.valueOf(5),
                toProtocolErrorValue(branches.get(4), pr.error())
            );
        };
    }

    private static RepoErrorEnvelope fromRepoErrorEnvelopeValue(StvnValue value) {
        if (!(value instanceof StvnUnion union)) {
            throw new StvnSerializationException("Expected StvnUnion for RepoErrorEnvelope, got: " + value.getClass());
        }
        int branch = union.oneBasedBranchIndex().intValueExact();
        StvnValue inner = union.value();
        return switch (branch) {
            case 1 -> new RepoErrorEnvelope.ValidationFailed(fromDiagnosticSeqValue(inner));
            case 2 -> new RepoErrorEnvelope.Conflict(fromConflictErrorValue(inner));
            case 3 -> new RepoErrorEnvelope.DomainForbidden(fromDomainForbiddenValue(inner));
            case 4 -> new RepoErrorEnvelope.AmbiguousWireType(fromAmbiguousWireTypeValue(inner));
            case 5 -> new RepoErrorEnvelope.Protocol(fromProtocolErrorValue(inner));
            default -> throw new StvnSerializationException("Unknown RepoErrorEnvelope union branch: #" + branch);
        };
    }

    private static StvnValue toConflictErrorValue(StvnSchema conflictSchema, ConflictError conflict) {
        EitherSchema eitherSchema = requireEitherSchema(conflictSchema);
        return switch (conflict) {
            case ConflictError.AliasConflict ac -> {
                TupleSchema leftTuple = requireTupleSchema(eitherSchema.leftSchema());
                List<StvnSchema> lf = leftTuple.fieldSchemas();
                AliasConflictDetail d = ac.detail();
                StvnValue leftVal = new StvnTuple(leftTuple, List.of(
                    new StvnString(lf.get(0), d.submittedSchemaName()),
                    new StvnString(lf.get(1), d.existingSchemaName()),
                    new StvnString(lf.get(2), d.casHash())
                ));
                yield new StvnEither(eitherSchema, EitherBranch.LEFT, leftVal);
            }
            case ConflictError.SchemaConflict sc -> {
                TupleSchema rightTuple = requireTupleSchema(eitherSchema.rightSchema());
                List<StvnSchema> rf = rightTuple.fieldSchemas();
                SchemaConflictDetail d = sc.detail();
                StvnValue rightVal = new StvnTuple(rightTuple, List.of(
                    toEnumValue(rf.get(0), d.conflictKind().ordinal()),
                    new StvnString(rf.get(1), d.existingSchemaName()),
                    new StvnString(rf.get(2), d.existingDomain()),
                    new StvnString(rf.get(3), d.existingCasHash()),
                    toOffsetDateTimeValue(rf.get(4), d.existingCreatedAt()),
                    new StvnString(rf.get(5), d.submittedSchemaName()),
                    new StvnString(rf.get(6), d.submittedCasHash())
                ));
                yield new StvnEither(eitherSchema, EitherBranch.RIGHT, rightVal);
            }
        };
    }

    private static ConflictError fromConflictErrorValue(StvnValue value) {
        if (!(value instanceof StvnEither either)) {
            throw new StvnSerializationException("Expected StvnEither for ConflictError, got: " + value.getClass());
        }
        if (either.branch() == EitherBranch.LEFT) {
            List<StvnValue> el = requireTupleElements(either.value(), 3);
            return new ConflictError.AliasConflict(new AliasConflictDetail(
                requireString(el.get(0)),
                requireString(el.get(1)),
                requireString(el.get(2))
            ));
        }
        List<StvnValue> el = requireTupleElements(either.value(), 7);
        return new ConflictError.SchemaConflict(new SchemaConflictDetail(
            ConflictKind.values()[requireEnumOrdinal(el.get(0), ConflictKind.values().length)],
            requireString(el.get(1)),
            requireString(el.get(2)),
            requireString(el.get(3)),
            requireOffsetDateTime(el.get(4)),
            requireString(el.get(5)),
            requireString(el.get(6))
        ));
    }

    private static StvnValue toDomainForbiddenValue(StvnSchema domainSchema, DomainForbiddenError error) {
        TupleSchema schema = requireTupleSchema(domainSchema);
        List<StvnSchema> fields = schema.fieldSchemas();
        return new StvnTuple(schema, List.of(
            new StvnString(fields.get(0), error.principalId()),
            new StvnString(fields.get(1), error.attemptedDomain()),
            toStringSeqValue(fields.get(2), error.allowedDomains()),
            new StvnString(fields.get(3), error.message())
        ));
    }

    private static DomainForbiddenError fromDomainForbiddenValue(StvnValue value) {
        List<StvnValue> el = requireTupleElements(value, 4);
        return new DomainForbiddenError(
            requireString(el.get(0)),
            requireString(el.get(1)),
            requireStringSeq(el.get(2)),
            requireString(el.get(3))
        );
    }

    private static StvnValue toAmbiguousWireTypeValue(StvnSchema ambSchema, AmbiguousWireTypeError error) {
        TupleSchema schema = requireTupleSchema(ambSchema);
        List<StvnSchema> fields = schema.fieldSchemas();
        SeqSchema candidatesSchema = requireSeqSchema(fields.get(1));
        List<StvnValue> candidateValues = new ArrayList<>(error.candidateSchemas().size());
        for (SchemaCatalogEntry candidate : error.candidateSchemas()) {
            candidateValues.add(toSchemaCatalogEntryValue(candidatesSchema.elementSchema(), candidate));
        }
        return new StvnTuple(schema, List.of(
            new StvnString(fields.get(0), error.lookupKey()),
            new StvnSeq(candidatesSchema, candidateValues)
        ));
    }

    private static AmbiguousWireTypeError fromAmbiguousWireTypeValue(StvnValue value) {
        List<StvnValue> el = requireTupleElements(value, 2);
        List<StvnValue> rawCandidates = requireSeqElements(el.get(1));
        List<SchemaCatalogEntry> candidates = new ArrayList<>(rawCandidates.size());
        for (StvnValue rawCandidate : rawCandidates) {
            candidates.add(fromSchemaCatalogEntryValue(rawCandidate));
        }
        return new AmbiguousWireTypeError(requireString(el.get(0)), candidates);
    }

    private static StvnValue toProtocolErrorValue(StvnSchema protoSchema, ProtocolError error) {
        TupleSchema schema = requireTupleSchema(protoSchema);
        List<StvnSchema> fields = schema.fieldSchemas();
        return new StvnTuple(schema, List.of(
            new StvnString(fields.get(0), error.errorCode()),
            new StvnString(fields.get(1), error.message())
        ));
    }

    private static ProtocolError fromProtocolErrorValue(StvnValue value) {
        List<StvnValue> el = requireTupleElements(value, 2);
        return new ProtocolError(requireString(el.get(0)), requireString(el.get(1)));
    }

    private static StvnValue toDiagnosticSeqValue(StvnSchema seqSchemaRaw, List<CompileDiagnostic> diagnostics) {
        SeqSchema seqSchema = requireSeqSchema(seqSchemaRaw);
        TupleSchema diagSchema = requireTupleSchema(seqSchema.elementSchema());
        List<StvnSchema> diagFields = diagSchema.fieldSchemas();
        OptionSchema spanOptSchema = requireOptionSchema(diagFields.get(1));
        TupleSchema spanTupleSchema = requireTupleSchema(spanOptSchema.valueSchema());
        List<StvnSchema> spanFields = spanTupleSchema.fieldSchemas();

        List<StvnValue> elements = new ArrayList<>(diagnostics.size());
        for (CompileDiagnostic d : diagnostics) {
            Optional<StvnValue> spanVal = d.span().map(sp -> new StvnTuple(spanTupleSchema, List.of(
                toUnsignedIntValue(spanFields.get(0), sp.line()),
                toUnsignedIntValue(spanFields.get(1), sp.column()),
                toUnsignedIntValue(spanFields.get(2), sp.startOffset()),
                toUnsignedIntValue(spanFields.get(3), sp.endOffset())
            )));
            elements.add(new StvnTuple(diagSchema, List.of(
                new StvnString(diagFields.get(0), d.message()),
                new StvnOption(spanOptSchema, spanVal),
                toOptionalStringValue(diagFields.get(2), d.canonicalCode()),
                toOptionalStringValue(diagFields.get(3), d.symbolicId())
            )));
        }
        return new StvnSeq(seqSchema, elements);
    }

    private static List<CompileDiagnostic> fromDiagnosticSeqValue(StvnValue seqVal) {
        List<StvnValue> rawList = requireSeqElements(seqVal);
        List<CompileDiagnostic> result = new ArrayList<>(rawList.size());
        for (StvnValue rawDiag : rawList) {
            List<StvnValue> el = requireTupleElements(rawDiag, 4);
            Optional<DiagnosticSpan> span = requireOptionValue(el.get(1)).map(rawSpan -> {
                List<StvnValue> sp = requireTupleElements(rawSpan, 4);
                return new DiagnosticSpan(
                    requireInt(sp.get(0)),
                    requireInt(sp.get(1)),
                    requireInt(sp.get(2)),
                    requireInt(sp.get(3))
                );
            });
            result.add(new CompileDiagnostic(
                requireString(el.get(0)),
                span,
                requireOptionalString(el.get(2)),
                requireOptionalString(el.get(3))
            ));
        }
        return result;
    }

    private static StvnValue toEnumValue(StvnSchema rawSchema, int ordinal) {
        if (!(rawSchema instanceof EnumSchema enumSchema)) {
            throw new IllegalStateException("Expected EnumSchema, got: " + rawSchema.getClass());
        }
        String variantTag = enumSchema.rootVariants().get(ordinal);
        return new StvnEnum(enumSchema, variantTag, BigInteger.valueOf(ordinal));
    }

    private static StvnValue toOptionalStringValue(StvnSchema rawOptSchema, Optional<String> opt) {
        OptionSchema optSchema = requireOptionSchema(rawOptSchema);
        return new StvnOption(optSchema, opt.map(s -> new StvnString(optSchema.valueSchema(), s)));
    }

    private static StvnValue toStringSeqValue(StvnSchema rawSeqSchema, List<String> values) {
        SeqSchema seqSchema = requireSeqSchema(rawSeqSchema);
        List<StvnValue> elements = new ArrayList<>(values.size());
        for (String val : values) {
            elements.add(new StvnString(seqSchema.elementSchema(), val));
        }
        return new StvnSeq(seqSchema, elements);
    }

    private static StvnValue toUnsignedIntValue(StvnSchema intSchema, int value) {
        return new StvnInt(intSchema, BigInteger.valueOf(value));
    }

    private static StvnValue toOffsetDateTimeValue(StvnSchema dtSchema, OffsetDateTime odt) {
        LocalDateTime wallClock = odt.toLocalDateTime();
        ZoneOffset offset = odt.getOffset();
        String canonicalIso = formatCanonicalOffsetIso(wallClock, offset);
        return new StvnDateTime(
            dtSchema,
            DateTimeMode.OFFSET,
            wallClock,
            Optional.of(offset),
            Optional.empty(),
            canonicalIso
        );
    }

    private static String formatCanonicalOffsetIso(LocalDateTime localWallClock, ZoneOffset offset) {
        StringBuilder sb = new StringBuilder(36);
        int year = localWallClock.getYear();
        if (year < 0 || year > 9999) {
            sb.append(String.format(Locale.ROOT, "%+05d", year));
        } else {
            sb.append(String.format(Locale.ROOT, "%04d", year));
        }
        sb.append(String.format(
            Locale.ROOT,
            "-%02d-%02dT%02d:%02d:%02d",
            localWallClock.getMonthValue(),
            localWallClock.getDayOfMonth(),
            localWallClock.getHour(),
            localWallClock.getMinute(),
            localWallClock.getSecond()
        ));
        int nano = localWallClock.getNano();
        if (nano != 0) {
            String frac = String.format(Locale.ROOT, "%09d", nano);
            int end = frac.length();
            while (end > 1 && frac.charAt(end - 1) == '0') {
                end--;
            }
            sb.append('.').append(frac, 0, end);
        }
        sb.append(offset.getTotalSeconds() == 0 ? "Z" : offset.getId());
        return sb.toString();
    }

    private static TupleSchema requireTupleSchema(StvnSchema schema) {
        if (schema instanceof TupleSchema ts) {
            return ts;
        }
        throw new IllegalStateException("Expected TupleSchema, got: " + schema.getClass());
    }

    private static SeqSchema requireSeqSchema(StvnSchema schema) {
        if (schema instanceof SeqSchema ss) {
            return ss;
        }
        throw new IllegalStateException("Expected SeqSchema, got: " + schema.getClass());
    }

    private static OptionSchema requireOptionSchema(StvnSchema schema) {
        if (schema instanceof OptionSchema os) {
            return os;
        }
        throw new IllegalStateException("Expected OptionSchema, got: " + schema.getClass());
    }

    private static EitherSchema requireEitherSchema(StvnSchema schema) {
        if (schema instanceof EitherSchema es) {
            return es;
        }
        throw new IllegalStateException("Expected EitherSchema, got: " + schema.getClass());
    }

    private static UnionSchema requireUnionSchema(StvnSchema schema) {
        if (schema instanceof UnionSchema us) {
            return us;
        }
        throw new IllegalStateException("Expected UnionSchema, got: " + schema.getClass());
    }

    private static List<StvnValue> requireTupleElements(StvnValue value, int expectedArity) {
        if (!(value instanceof StvnTuple tuple) || tuple.elements().size() != expectedArity) {
            throw new StvnSerializationException(
                "Expected StvnTuple of arity " + expectedArity + ", got: " + value.getClass()
            );
        }
        return tuple.elements();
    }

    private static List<StvnValue> requireSeqElements(StvnValue value) {
        if (!(value instanceof StvnSeq seq)) {
            throw new StvnSerializationException("Expected StvnSeq, got: " + value.getClass());
        }
        return seq.elements();
    }

    private static Optional<StvnValue> requireOptionValue(StvnValue value) {
        if (!(value instanceof StvnOption opt)) {
            throw new StvnSerializationException("Expected StvnOption, got: " + value.getClass());
        }
        return opt.value();
    }

    private static String requireString(StvnValue value) {
        if (!(value instanceof StvnString str)) {
            throw new StvnSerializationException("Expected StvnString, got: " + value.getClass());
        }
        return str.value();
    }

    private static Optional<String> requireOptionalString(StvnValue value) {
        return requireOptionValue(value).map(RepoApiWireCodec::requireString);
    }

    private static List<String> requireStringSeq(StvnValue value) {
        List<StvnValue> raw = requireSeqElements(value);
        List<String> out = new ArrayList<>(raw.size());
        for (StvnValue item : raw) {
            out.add(requireString(item));
        }
        return out;
    }

    private static boolean requireBoolean(StvnValue value) {
        if (!(value instanceof StvnBoolean boolVal)) {
            throw new StvnSerializationException("Expected StvnBoolean, got: " + value.getClass());
        }
        return boolVal.value();
    }

    private static int requireInt(StvnValue value) {
        if (!(value instanceof StvnInt intVal)) {
            throw new StvnSerializationException("Expected StvnInt, got: " + value.getClass());
        }
        return intVal.value().intValueExact();
    }

    private static int requireEnumOrdinal(StvnValue value, int enumLength) {
        if (!(value instanceof StvnEnum enumVal)) {
            throw new StvnSerializationException("Expected StvnEnum, got: " + value.getClass());
        }
        int ord = enumVal.rootOrdinal().intValueExact();
        if (ord < 0 || ord >= enumLength) {
            throw new StvnSerializationException("Enum ordinal out of range: " + ord);
        }
        return ord;
    }

    private static OffsetDateTime requireOffsetDateTime(StvnValue value) {
        if (!(value instanceof StvnDateTime dt)) {
            throw new StvnSerializationException("Expected StvnDateTime, got: " + value.getClass());
        }
        return OffsetDateTime.of(dt.localWallClock(), dt.offset().orElse(ZoneOffset.UTC));
    }
}
