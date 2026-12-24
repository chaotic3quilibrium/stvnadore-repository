package org.stvnadore.repository.protocol;

/**
 * Receipt returned by {@code POST /api/v1/sandbox/reset} after archiving active sandbox shards
 * and clearing catalog tables ({@code :org/stvnadore/repo/v1/SandboxResetReceipt}).
 *
 * @param archivedSchemasCount count of cataloged schemas cleared from {@code version_catalog} ({@code >= 0})
 * @param archivedShardsCount  count of physical 2/64 {@code .stvn_cas.stvn} shards relocated to {@code .sandbox_superseded/} ({@code >= 0})
 * @since 2.1.0
 */
public record SandboxResetReceipt(
    int archivedSchemasCount,
    int archivedShardsCount
) {
    /**
     * Validates non-negative archival counts.
     *
     * @param archivedSchemasCount count of cleared catalog rows
     * @param archivedShardsCount  count of archived physical CAS shards
     * @throws IllegalArgumentException if either count is negative
     */
    public SandboxResetReceipt {
        if (archivedSchemasCount < 0 || archivedShardsCount < 0) {
            throw new IllegalArgumentException(
                "SandboxResetReceipt counts must be >= 0: schemas="
                    + archivedSchemasCount + ", shards=" + archivedShardsCount
            );
        }
    }
}
