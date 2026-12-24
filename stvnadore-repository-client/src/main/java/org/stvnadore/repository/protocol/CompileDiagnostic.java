package org.stvnadore.repository.protocol;

import org.stvnadore.core.StvnDiagnostic;

import java.util.Optional;

/**
 * Control-plane validation, preimage, or lineage diagnostic tuple ({@code :org/stvnadore/repo/v1/CompileDiagnostic}).
 *
 * @param message       Simplified Technical English diagnostic message ({@code 1..4096} Unicode code points)
 * @param span          located half-open {@link DiagnosticSpan} ({@code #Some}), or empty ({@code #None}) for header/lineage errors
 * @param canonicalCode optional normative compiler specification code ({@code E001}–{@code E040}, {@code W001}–{@code W003})
 * @param symbolicId    optional symbolic diagnostic identifier (for example {@code ERR_SCHEMA_IDENTITY_MISMATCH})
 * @since 2.1.0
 */
public record CompileDiagnostic(
    String message,
    Optional<DiagnosticSpan> span,
    Optional<String> canonicalCode,
    Optional<String> symbolicId
) {
    /** Maximum Unicode code-point cardinality permitted by {@code :DiagnosticMessage}. */
    public static final int MAX_DIAGNOSTIC_MESSAGE_USVS = 4096;

    /**
     * Validates non-empty message text and clamps messages exceeding {@link #MAX_DIAGNOSTIC_MESSAGE_USVS}
     * code points without splitting surrogate pairs.
     *
     * @param message       diagnostic message text
     * @param span          optional located coordinate span
     * @param canonicalCode optional normative canonical code
     * @param symbolicId    optional symbolic diagnostic identifier
     * @throws IllegalArgumentException if {@code message} is empty
     */
    public CompileDiagnostic {
        if (message.isEmpty()) {
            throw new IllegalArgumentException("Diagnostic message must not be empty");
        }
        int usvCount = message.codePointCount(0, message.length());
        if (usvCount > MAX_DIAGNOSTIC_MESSAGE_USVS) {
            int cutOffset = message.offsetByCodePoints(0, MAX_DIAGNOSTIC_MESSAGE_USVS - 3);
            message = message.substring(0, cutOffset) + "...";
        }
    }

    /**
     * Projects a core compiler {@link StvnDiagnostic} into a wire {@link CompileDiagnostic},
     * mapping unlocated coordinates ({@code line < 1} or {@code startOffset < 0}) cleanly to {@link Optional#empty()}.
     *
     * @param diagnostic upstream core diagnostic
     * @return immutable wire {@link CompileDiagnostic}
     */
    public static CompileDiagnostic fromStvnDiagnostic(StvnDiagnostic diagnostic) {
        boolean located = diagnostic.line() >= 1
            && diagnostic.column() >= 0
            && diagnostic.startOffset() >= 0
            && diagnostic.endOffset() >= diagnostic.startOffset();
        Optional<DiagnosticSpan> resolvedSpan = located
            ? Optional.of(new DiagnosticSpan(
                diagnostic.line(),
                diagnostic.column(),
                diagnostic.startOffset(),
                diagnostic.endOffset()
            ))
            : Optional.empty();
        String effectiveMessage = diagnostic.message().isEmpty() ? "Validation error" : diagnostic.message();
        return new CompileDiagnostic(
            effectiveMessage,
            resolvedSpan,
            diagnostic.canonicalCode(),
            diagnostic.symbolicId()
        );
    }

    /**
     * Creates a located wire {@link CompileDiagnostic} carrying explicit dual codes and half-open coordinates.
     *
     * @param canonicalCode normative canonical code ({@code E001}–{@code E040}, {@code W001}–{@code W003})
     * @param symbolicId    symbolic diagnostic identifier
     * @param message       Simplified Technical English diagnostic message
     * @param line          1-based line number ({@code >= 1})
     * @param column        0-based USV or byte column ({@code >= 0})
     * @param startOffset   0-based inclusive USV or byte start offset ({@code >= 0})
     * @param endOffset     0-based exclusive USV or byte end offset ({@code >= startOffset})
     * @return immutable located {@link CompileDiagnostic}
     */
    public static CompileDiagnostic located(
        String canonicalCode,
        String symbolicId,
        String message,
        int line,
        int column,
        int startOffset,
        int endOffset
    ) {
        return new CompileDiagnostic(
            message,
            Optional.of(new DiagnosticSpan(line, column, startOffset, endOffset)),
            Optional.of(canonicalCode),
            Optional.of(symbolicId)
        );
    }

    /**
     * Creates an unlocated ({@code span = #None}) wire {@link CompileDiagnostic} for HTTP header,
     * CAS preimage, or supersession lineage failures without invoking {@code DiagnosticBag.resolveDualCodes}.
     *
     * @param canonicalCode normative canonical code (for example {@code "E031"})
     * @param symbolicId    repository symbolic diagnostic identifier (for example {@code "ERR_CAS_PREIMAGE_MISMATCH"})
     * @param message       Simplified Technical English diagnostic message
     * @return immutable unlocated {@link CompileDiagnostic}
     */
    public static CompileDiagnostic unlocated(
        String canonicalCode,
        String symbolicId,
        String message
    ) {
        return new CompileDiagnostic(
            message,
            Optional.empty(),
            Optional.of(canonicalCode),
            Optional.of(symbolicId)
        );
    }
}
