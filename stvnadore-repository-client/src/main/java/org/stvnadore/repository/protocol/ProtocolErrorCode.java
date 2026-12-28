package org.stvnadore.repository.protocol;

/**
 * Normative POSIX error codes emitted inside {@link ProtocolError} ({@code :org/stvnadore/repo/v1/ProtocolError}).
 *
 * @since 2.1.0
 */
public enum ProtocolErrorCode {
    /**
     * Malformed URI path parameter, query bound, missing precondition header, or invalid binary preamble ({@code HTTP 400}).
     */
    BAD_REQUEST,

    /**
     * Missing or invalid {@code Authorization: Bearer <token>} header ({@code HTTP 401}).
     */
    UNAUTHORIZED,

    /**
     * Requested schema, CAS digest, wire digest, or disabled sandbox endpoint was not found ({@code HTTP 404}).
     */
    NOT_FOUND,

    /**
     * Requested {@code Accept} media type does not permit {@code application/stvn-bin} or {@code application/stvn} ({@code HTTP 406}).
     */
    NOT_ACCEPTABLE,

    /**
     * Submitted write {@code Content-Type} is neither {@code application/stvn} nor {@code application/stvn-bin} ({@code HTTP 415}).
     */
    UNSUPPORTED_MEDIA_TYPE,

    /**
     * Physical CAS filesystem or backing database storage failed to service the request ({@code HTTP 503}).
     */
    STORAGE_UNAVAILABLE
}
