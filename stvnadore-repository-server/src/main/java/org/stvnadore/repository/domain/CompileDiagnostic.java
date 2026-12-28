package org.stvnadore.repository.domain;

import org.stvnadore.core.StvnDiagnostic;
import org.stvnadore.repository.protocol.DiagnosticSpan;

import java.util.Optional;

/**
 * Tier 1 repository validation diagnostic capturing exact 0-based Unicode Scalar Value (USV) or binary byte spans
 * ({@link Optional#empty()} when unlocated) and normative STVN 2.1.0 dual diagnostic identifiers.
 *
 * @param message       Simplified Technical English diagnostic message free of parser-generator jargon
 * @param span          optional half-open {@link DiagnosticSpan} ({@code #Some} when located, {@code #None} for header/lineage faults)
 * @param canonicalCode optional normative specification code ({@code E001}–{@code E040}, {@code W001}–{@code W003})
 * @param symbolicId    optional symbolic diagnostic identifier ({@code ERR_*} or {@code WARN_*})
 * @since 2.0.0
 */
public record CompileDiagnostic(
    String message,
    Optional<DiagnosticSpan> span,
    Optional<String> canonicalCode,
    Optional<String> symbolicId
) {
    /**
     * Validates non-empty message text and clamps to {@code :DiagnosticMessage} bounds.
     *
     * @param message       diagnostic message text
     * @param span          optional located coordinate span
     * @param canonicalCode optional normative canonical code
     * @param symbolicId    optional symbolic diagnostic identifier
     */
    public CompileDiagnostic {
        org.stvnadore.repository.protocol.CompileDiagnostic normalized =
            new org.stvnadore.repository.protocol.CompileDiagnostic(message, span, canonicalCode, symbolicId);
        message = normalized.message();
    }

    /**
     * Convenience constructor creating a located diagnostic without explicit dual code identifiers.
     *
     * @param message     descriptive error message
     * @param line        1-based source line index ({@code >= 1} for located spans)
     * @param column      0-based character column offset ({@code >= 0})
     * @param startOffset 0-based inclusive start offset ({@code >= 0})
     * @param endOffset   0-based exclusive end offset ({@code >= startOffset})
     */
    public CompileDiagnostic(String message, int line, int column, int startOffset, int endOffset) {
        this(
            message,
            toOptionalSpan(line, column, startOffset, endOffset),
            Optional.empty(),
            Optional.empty()
        );
    }

    /**
     * Convenience constructor creating a line/column diagnostic with zero offset width.
     *
     * @param message descriptive error message
     * @param line    1-based source line index
     * @param column  0-based character column offset
     */
    public CompileDiagnostic(String message, int line, int column) {
        this(message, line, column, 0, 0);
    }

    /**
     * Returns the 1-based line number if located, or {@code 0} when unlocated.
     *
     * @return 1-based line number or {@code 0}
     */
    public int line() {
        return span.map(DiagnosticSpan::line).orElse(0);
    }

    /**
     * Returns the 0-based USV or byte column offset if located, or {@code 0} when unlocated.
     *
     * @return 0-based column offset or {@code 0}
     */
    public int column() {
        return span.map(DiagnosticSpan::column).orElse(0);
    }

    /**
     * Returns the 0-based inclusive USV or byte start offset if located, or {@code 0} when unlocated.
     *
     * @return 0-based inclusive start offset or {@code 0}
     */
    public int startOffset() {
        return span.map(DiagnosticSpan::startOffset).orElse(0);
    }

    /**
     * Returns the 0-based exclusive USV or byte end offset if located, or {@code 0} when unlocated.
     *
     * @return 0-based exclusive end offset or {@code 0}
     */
    public int endOffset() {
        return span.map(DiagnosticSpan::endOffset).orElse(0);
    }

    /**
     * Converts this server domain diagnostic to the shared wire {@link org.stvnadore.repository.protocol.CompileDiagnostic}.
     *
     * @return wire-protocol {@link org.stvnadore.repository.protocol.CompileDiagnostic}
     */
    public org.stvnadore.repository.protocol.CompileDiagnostic toProtocol() {
        return new org.stvnadore.repository.protocol.CompileDiagnostic(message, span, canonicalCode, symbolicId);
    }

    /**
     * Projects an upstream {@link StvnDiagnostic} into a repository {@link CompileDiagnostic},
     * preserving verbatim STE message text, exact USV/byte coordinates, and dual diagnostic codes.
     *
     * @param diagnostic upstream core compiler diagnostic
     * @return projected repository diagnostic
     */
    public static CompileDiagnostic from(StvnDiagnostic diagnostic) {
        org.stvnadore.repository.protocol.CompileDiagnostic wire =
            org.stvnadore.repository.protocol.CompileDiagnostic.fromStvnDiagnostic(diagnostic);
        Optional<String> effectiveSymbolic = wire.symbolicId().isPresent()
            ? wire.symbolicId()
            : diagnostic.errorCode();
        return new CompileDiagnostic(
            wire.message(),
            wire.span(),
            wire.canonicalCode(),
            effectiveSymbolic
        );
    }

    /**
     * Constructs a located repository {@link CompileDiagnostic} carrying explicit canonical and symbolic codes.
     *
     * @param canonicalCode normative canonical specification code ({@code E001}–{@code E040}, {@code W001}–{@code W003})
     * @param symbolicId    symbolic diagnostic identifier
     * @param detailMessage Simplified Technical English diagnostic message
     * @param line          1-based source line index
     * @param column        0-based character or byte column offset
     * @param startOffset   0-based inclusive character or byte start offset
     * @param endOffset     0-based exclusive character or byte end offset
     * @return constructed repository diagnostic
     */
    public static CompileDiagnostic ofCode(
        String canonicalCode,
        String symbolicId,
        String detailMessage,
        int line,
        int column,
        int startOffset,
        int endOffset
    ) {
        return new CompileDiagnostic(
            detailMessage,
            toOptionalSpan(line, column, startOffset, endOffset),
            Optional.of(canonicalCode),
            Optional.of(symbolicId)
        );
    }

    /**
     * Constructs an unlocated ({@code span = #None}) repository {@link CompileDiagnostic} for HTTP header,
     * CAS preimage, or supersession lineage rejections.
     *
     * @param canonicalCode normative canonical specification code (for example {@code "E031"})
     * @param symbolicId    symbolic diagnostic identifier (for example {@code "ERR_CAS_PREIMAGE_MISMATCH"})
     * @param detailMessage Simplified Technical English diagnostic message
     * @return unlocated repository diagnostic
     */
    public static CompileDiagnostic unlocated(
        String canonicalCode,
        String symbolicId,
        String detailMessage
    ) {
        return new CompileDiagnostic(
            detailMessage,
            Optional.empty(),
            Optional.of(canonicalCode),
            Optional.of(symbolicId)
        );
    }

    private static Optional<DiagnosticSpan> toOptionalSpan(int line, int column, int startOffset, int endOffset) {
        if (line >= 1 && column >= 0 && startOffset >= 0 && endOffset >= startOffset) {
            return Optional.of(new DiagnosticSpan(line, column, startOffset, endOffset));
        }
        return Optional.empty();
    }
}
