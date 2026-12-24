package org.stvnadore.repository.protocol;

/**
 * Transport, authentication, media-type, lookup, or storage protocol fault tuple
 * ({@code :org/stvnadore/repo/v1/ProtocolError}).
 *
 * @param errorCode POSIX protocol error identifier (see {@link ProtocolErrorCode})
 * @param message   Simplified Technical English error message ({@code 1..4096} code points)
 * @since 2.1.0
 */
public record ProtocolError(
    String errorCode,
    String message
) {
    /**
     * Validates non-empty error code and message text.
     *
     * @param errorCode POSIX error identifier
     * @param message   STE diagnostic message
     * @throws IllegalArgumentException if {@code errorCode} or {@code message} is empty
     */
    public ProtocolError {
        if (errorCode.isEmpty()) {
            throw new IllegalArgumentException("ProtocolError errorCode must not be empty");
        }
        if (message.isEmpty()) {
            throw new IllegalArgumentException("ProtocolError message must not be empty");
        }
        int usvCount = message.codePointCount(0, message.length());
        if (usvCount > CompileDiagnostic.MAX_DIAGNOSTIC_MESSAGE_USVS) {
            int cutOffset = message.offsetByCodePoints(0, CompileDiagnostic.MAX_DIAGNOSTIC_MESSAGE_USVS - 3);
            message = message.substring(0, cutOffset) + "...";
        }
    }

    /**
     * Creates a {@link ProtocolError} from a strongly typed {@link ProtocolErrorCode}.
     *
     * @param code    normative protocol error code
     * @param message Simplified Technical English explanation
     * @return immutable {@link ProtocolError}
     */
    public static ProtocolError of(ProtocolErrorCode code, String message) {
        return new ProtocolError(code.name(), message);
    }
}
