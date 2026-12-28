package org.stvnadore.repository.domain;

import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Unchecked exception signaling a physical 2/64 Content-Addressable Storage (CAS) filesystem I/O failure.
 * <p>
 * Distinguishes physical CAS write/read failures ({@code HTTP 503 Service Unavailable}) from
 * post-CAS relational database faults ({@code HTTP 202 Accepted} deferred indexing).
 *
 * @since 2.1.0
 */
public class CasStorageIOException extends UncheckedIOException {

    /**
     * Constructs a {@link CasStorageIOException} with a Simplified Technical English message and root {@link IOException}.
     *
     * @param message descriptive filesystem storage failure message
     * @param cause   underlying {@link IOException}
     */
    public CasStorageIOException(String message, IOException cause) {
        super(message, cause);
    }
}
