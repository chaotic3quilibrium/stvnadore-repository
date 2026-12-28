package org.stvnadore.repository.codec;

/**
 * Normative HTTP media types and {@code Content-Type} values for the Pure-STVN repository wire protocol.
 *
 * @since 2.1.0
 */
public final class RepoMediaTypes {

    /** Base media type for UTF-8 textual STVN documents ({@code application/stvn}). */
    public static final String APPLICATION_STVN = "application/stvn";

    /** Canonical response {@code Content-Type} for UTF-8 textual STVN documents ({@code application/stvn; charset=utf-8}). */
    public static final String APPLICATION_STVN_UTF8 = "application/stvn; charset=utf-8";

    /** Base media type for binary STVN frames ({@code application/stvn-bin}). */
    public static final String APPLICATION_STVN_BIN = "application/stvn-bin";

    /** Canonical response {@code Content-Type} for protocol v1 binary STVN frames ({@code application/stvn-bin; proto=1}). */
    public static final String APPLICATION_STVN_BIN_PROTO_1 = "application/stvn-bin; proto=1";

    /** Binary upload alias media type accepted on schema binary ingress routes ({@code application/octet-stream}). */
    public static final String APPLICATION_OCTET_STREAM = "application/octet-stream";

    private RepoMediaTypes() {
        // Non-instantiable constants holder
    }
}
