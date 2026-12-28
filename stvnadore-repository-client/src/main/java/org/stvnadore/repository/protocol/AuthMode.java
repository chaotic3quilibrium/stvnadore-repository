package org.stvnadore.repository.protocol;

/**
 * Authentication enforcement mode of an STVN Schema Registry server ({@code :org/stvnadore/repo/v1/AuthMode}).
 *
 * @since 2.1.0
 */
public enum AuthMode {
    /**
     * Anonymous mode requiring no {@code Authorization} credentials.
     */
    NONE,

    /**
     * Scoped Bearer API token mode verifying constant-time SHA-256 digests and per-domain publish allowlists.
     */
    API_TOKEN
}
