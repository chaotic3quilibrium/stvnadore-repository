package org.stvnadore.repository.ports;

import org.stvnadore.repository.domain.CasStorageIOException;

import java.util.Optional;

/**
 * Hexagonal port for reading, writing, probing, and archiving physical 2/64 Content-Addressable Storage (CAS)
 * {@code <hash_64>.stvn_cas.stvn} envelope shards.
 *
 * @since 2.0.0
 */
public interface CasStoragePort {

    /**
     * Writes immutable CAS envelope bytes under the 2/64 sharded path for {@code casHash}.
     *
     * @param casHash 64-character hexadecimal SHA-256 digest
     * @param content UTF-8 {@code .stvn_cas.stvn} envelope bytes
     * @throws CasStorageIOException if physical directory creation or file persistence fails
     */
    void write(String casHash, byte[] content);

    /**
     * Writes or atomically replaces an active 2/64 {@code .stvn_cas.stvn} shard during a same-hash
     * {@code LOCAL_SANDBOX} comment or layout rebind without archiving the active shard.
     *
     * @param casHash 64-character hexadecimal SHA-256 digest
     * @param content updated UTF-8 {@code .stvn_cas.stvn} envelope bytes
     * @throws CasStorageIOException if physical file persistence fails
     */
    default void writeOrReplaceSandboxShard(String casHash, byte[] content) {
        write(casHash, content);
    }

    /**
     * Reads raw CAS envelope bytes for {@code casHash} if the 2/64 shard exists on disk.
     *
     * @param casHash 64-character hexadecimal SHA-256 digest
     * @return {@link Optional} containing the raw shard bytes, or empty if absent
     * @throws CasStorageIOException if reading an existing shard fails
     */
    Optional<byte[]> read(String casHash);

    /**
     * Relocates a superseded 2/64 shard into {@code <CAS_ROOT>/.sandbox_superseded/} during a
     * {@code LOCAL_SANDBOX} compare-and-swap rebind to a distinct {@code cas_hash}.
     *
     * @param casHash 64-character hexadecimal SHA-256 digest to archive
     * @param reason  POSIX audit event tag (for example {@code "SANDBOX_REBIND"})
     * @return {@code true} if an active shard existed and was relocated
     * @throws CasStorageIOException if relocating the shard fails
     */
    default boolean archiveSuperseded(String casHash, String reason) {
        return false;
    }

    /**
     * Relocates all active 2/64 {@code .stvn_cas.stvn} shards into {@code <CAS_ROOT>/.sandbox_superseded/}
     * during {@code POST /api/v1/sandbox/reset}.
     *
     * @param reason POSIX audit event tag (for example {@code "SANDBOX_RESET"})
     * @return count of relocated active shards
     * @throws CasStorageIOException if directory traversal or shard relocation fails
     */
    default int archiveAllActiveShards(String reason) {
        return 0;
    }

    /**
     * Probes whether the underlying CAS root directory is writable.
     *
     * @return {@code true} when the CAS root can create and delete a probe file
     */
    default boolean isWritable() {
        return true;
    }
}
