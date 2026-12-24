package org.stvnadore.repository.codec;

/**
 * Normative HTTP request and response header names governed by {@code STVN-SPEC-REPO-03} ({@code 2.1.0}).
 *
 * @since 2.1.0
 */
public final class RepoHttpHeaders {

    /** Standard RFC 9110 {@code Accept} request header. */
    public static final String ACCEPT = "Accept";

    /** Standard RFC 9110 {@code Content-Type} header. */
    public static final String CONTENT_TYPE = "Content-Type";

    /** Standard RFC 9110 {@code Authorization} request header ({@code Bearer <token>}). */
    public static final String AUTHORIZATION = "Authorization";

    /** Standard RFC 9110 {@code Location} response header emitted on {@code 201 Created}. */
    public static final String LOCATION = "Location";

    /** Standard RFC 9110 {@code ETag} response header quoting the 64-hex Document CAS Hash. */
    public static final String ETAG = "ETag";

    /** Optional client-computed 64-hex SHA-256 Document CAS preimage verification header. */
    public static final String X_STVN_EXPECTED_CAS = "X-STVN-Expected-CAS";

    /** Optional evolutionary lineage header pointing to a prior same-domain 64-hex Document CAS Hash. */
    public static final String X_STVN_SUPERSEDES_CAS = "X-STVN-Supersedes-CAS";

    /** Optional dry-run pre-flight header ({@code true} or {@code false}). */
    public static final String X_STVN_DRY_RUN = "X-STVN-Dry-Run";

    /** Response header reporting the count of non-blocking compiler warnings ({@code W002}, {@code W003}). */
    public static final String X_STVN_WARNINGS_COUNT = "X-STVN-Warnings-Count";

    /** Response header carrying the 64-hex Document CAS Hash on {@code #DEFS} source and wire-lookup routes. */
    public static final String X_STVN_DOCUMENT_CAS = "X-STVN-Document-CAS";

    /** Response header carrying the resolved {@code :Type} FQNI on {@code /wire-sha256/} and {@code /wire-uuid/} routes. */
    public static final String X_STVN_SYMBOL_FQNI = "X-STVN-Symbol-FQNI";

    /** Mandatory optimistic compare-and-swap precondition header on {@code PUT /api/v1/sandbox/schemas/{name}}. */
    public static final String IF_MATCH_CAS = "If-Match-CAS";

    /** Mandatory confirmation header ({@code true}) on {@code POST /api/v1/sandbox/reset}. */
    public static final String X_STVN_CONFIRM_SANDBOX_RESET = "X-STVN-Confirm-Sandbox-Reset";

    private RepoHttpHeaders() {
        // Non-instantiable constants holder
    }
}
