package org.stvnadore.repository.protocol;

import java.util.List;

/**
 * Receipt returned by {@code PUT /api/v1/sandbox/schemas/{name}} after an atomic compare-and-swap
 * {@code LOCAL_SANDBOX} draft rebind ({@code :org/stvnadore/repo/v1/SandboxRebindReceipt}).
 *
 * @param updatedEntry    updated {@link SchemaCatalogEntry} after rebinding
 * @param previousCasHash 64-character lowercase SHA-256 Document CAS Hash matched by {@code If-Match-CAS}
 * @param warnings        non-blocking compiler warnings ({@code W002}, {@code W003})
 * @since 2.1.0
 */
public record SandboxRebindReceipt(
    SchemaCatalogEntry updatedEntry,
    String previousCasHash,
    List<CompileDiagnostic> warnings
) {
    /**
     * Freezes the warning sequence defensively.
     *
     * @param updatedEntry    updated catalog entry
     * @param previousCasHash prior Document CAS Hash
     * @param warnings        non-blocking compiler warnings
     */
    public SandboxRebindReceipt {
        warnings = List.copyOf(warnings);
    }
}
