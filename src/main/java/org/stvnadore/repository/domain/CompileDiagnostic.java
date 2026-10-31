package org.stvnadore.repository.domain;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.stvnadore.core.StvnDiagnostic;

/**
 * Represents a compilation or validation diagnostic returned by the repository engine.
 * Captures exact source coordinates, half-open character spans, and dual STVN 2.0.0 diagnostic
 * identifiers for Value-Oriented Programming (VOP) error localization.
 *
 * @param message       the descriptive diagnostic message free of parser-generator jargon
 * @param line          1-based source line index
 * @param column        0-based character column offset
 * @param startOffset   0-based character start index of the erroneous token span (inclusive)
 * @param endOffset     0-based character end index of the erroneous token span (exclusive)
 * @param canonicalCode optional canonical specification code ({@code E001}–{@code E040}, {@code W001}–{@code W003})
 * @param symbolicId    optional symbolic diagnostic identifier ({@code ERR_*} or {@code WARN_*})
 */
@NullMarked
public record CompileDiagnostic(
    String message,
    int line,
    int column,
    int startOffset,
    int endOffset,
    @Nullable String canonicalCode,
    @Nullable String symbolicId
) {
    /**
     * Backward-compatible convenience constructor defaulting diagnostic code identifiers to {@code null}.
     *
     * @param message     the descriptive error message
     * @param line        1-based source line index
     * @param column      0-based character column offset
     * @param startOffset 0-based character start index of the erroneous token span (inclusive)
     * @param endOffset   0-based character end index of the erroneous token span (exclusive)
     */
    public CompileDiagnostic(String message, int line, int column, int startOffset, int endOffset) {
        this(message, line, column, startOffset, endOffset, null, null);
    }

    /**
     * Backward-compatible convenience constructor defaulting offset spans to zero and code identifiers to {@code null}.
     *
     * @param message the descriptive error message
     * @param line    1-based source line index
     * @param column  0-based character column offset
     */
    public CompileDiagnostic(String message, int line, int column) {
        this(message, line, column, 0, 0, null, null);
    }

    /**
     * Projects an upstream {@link StvnDiagnostic} into a repository {@link CompileDiagnostic},
     * preserving exact source spans and dual diagnostic identifiers.
     *
     * @param diagnostic the upstream compiler diagnostic
     * @return the projected repository diagnostic
     */
    public static CompileDiagnostic from(StvnDiagnostic diagnostic) {
        String canonical = diagnostic.canonicalCode().orElse(null);
        String symbolic = diagnostic.symbolicId().orElseGet(() -> diagnostic.errorCode().orElse(null));
        String prefix = symbolic != null ? symbolic : canonical;
        String formattedMessage = (prefix != null && !diagnostic.message().contains(prefix))
            ? prefix + ": " + diagnostic.message()
            : diagnostic.message();
        return new CompileDiagnostic(
            formattedMessage,
            diagnostic.line(),
            diagnostic.column(),
            diagnostic.startOffset(),
            diagnostic.endOffset(),
            canonical,
            symbolic
        );
    }

    /**
     * Constructs a repository boundary {@link CompileDiagnostic} carrying explicit canonical and symbolic codes.
     *
     * @param canonicalCode the canonical specification code (for example, {@code "E033"})
     * @param symbolicId    the symbolic diagnostic identifier (for example, {@code "ERR_SCHEMA_IDENTITY_MISMATCH"})
     * @param detailMessage the user-facing diagnostic detail message
     * @param line          1-based source line index
     * @param column        0-based character column offset
     * @param startOffset   0-based inclusive character start offset
     * @param endOffset     0-based exclusive character end offset
     * @return the constructed repository diagnostic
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
        String formattedMessage = detailMessage.contains(symbolicId)
            ? detailMessage
            : symbolicId + ": " + detailMessage;
        return new CompileDiagnostic(
            formattedMessage,
            line,
            column,
            startOffset,
            endOffset,
            canonicalCode,
            symbolicId
        );
    }
}
