package org.stvnadore.repository.ports;

import java.util.List;

/**
 * Port interface for traversing the physical 2/64 CAS directory tree and listing active
 * 64-character SHA-256 Document CAS Hashes (excluding dot-prefixed isolation folders).
 *
 * @since 2.0.0
 */
public interface CasDirectoryScannerPort {

    /**
     * Traverses the 2/64 split-path CAS directory and returns all active 64-character lowercase SHA-256 hashes.
     *
     * @return immutable list of discovered 64-hex CAS hashes
     */
    List<String> listAllCasHashes();
}
