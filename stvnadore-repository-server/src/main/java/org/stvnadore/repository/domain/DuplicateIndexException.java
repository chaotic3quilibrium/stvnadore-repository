package org.stvnadore.repository.domain;

/**
 * Thrown when an attempt is made to insert a duplicate schema name or Document CAS hash into the relational catalog.
 *
 * @since 2.0.0
 */
public class DuplicateIndexException extends RuntimeException {

    /**
     * Constructs a {@link DuplicateIndexException} with a detail message.
     *
     * @param message the detail message
     */
    public DuplicateIndexException(String message) {
        super(message);
    }

    /**
     * Constructs a {@link DuplicateIndexException} with a detail message and cause.
     *
     * @param message the detail message
     * @param cause   the underlying cause
     */
    public DuplicateIndexException(String message, Throwable cause) {
        super(message, cause);
    }
}
