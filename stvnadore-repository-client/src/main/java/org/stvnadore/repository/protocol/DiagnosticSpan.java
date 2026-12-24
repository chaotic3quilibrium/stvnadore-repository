package org.stvnadore.repository.protocol;

/**
 * Located half-open diagnostic coordinate span ({@code :org/stvnadore/repo/v1/DiagnosticSpan}).
 * <p>
 * Textual compilation diagnostics report 1-based {@code line} and 0-based Unicode Scalar Value (USV)
 * {@code column}, {@code startOffset}, and {@code endOffset}. Binary frame diagnostics report
 * {@code line = 1} and 0-based byte offsets.
 *
 * @param line        1-based source line index ({@code >= 1})
 * @param column      0-based USV or byte column offset ({@code >= 0})
 * @param startOffset 0-based inclusive USV or byte start offset ({@code >= 0})
 * @param endOffset   0-based exclusive USV or byte end offset ({@code >= startOffset})
 * @since 2.1.0
 */
public record DiagnosticSpan(
    int line,
    int column,
    int startOffset,
    int endOffset
) {
    /**
     * Validates non-negative half-open span invariants and positive 1-based line numbering.
     *
     * @param line        1-based source line index
     * @param column      0-based USV or byte column offset
     * @param startOffset 0-based inclusive start offset
     * @param endOffset   0-based exclusive end offset
     * @throws IllegalArgumentException if {@code line < 1}, {@code column < 0}, {@code startOffset < 0},
     *                                  or {@code endOffset < startOffset}
     */
    public DiagnosticSpan {
        if (line < 1 || column < 0 || startOffset < 0 || endOffset < startOffset) {
            throw new IllegalArgumentException(
                "Invalid DiagnosticSpan coordinates: ("
                    + line + ", " + column + ", " + startOffset + ", " + endOffset + ")"
            );
        }
    }
}
