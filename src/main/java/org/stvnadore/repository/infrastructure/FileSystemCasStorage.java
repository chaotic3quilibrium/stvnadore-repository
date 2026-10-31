package org.stvnadore.repository.infrastructure;

import org.stvnadore.repository.ports.CasStoragePort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Filesystem implementation of {@link CasStoragePort}.
 * Enforces clean-sheet STVN 2.0.0 2/64 path sharding:
 * {@code <root>/<hash_prefix_2>/<full_hash_64>.stvn_cas.stvn}.
 */
public class FileSystemCasStorage implements CasStoragePort {
    private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");
    private final Path root;

    /**
     * Constructs a new {@link FileSystemCasStorage} rooted at the given directory.
     *
     * @param root the base storage directory path
     */
    public FileSystemCasStorage(Path root) {
        this.root = root;
    }

    @Override
    public void write(String casHash, byte[] content) {
        if (casHash == null || !HEX_64_PATTERN.matcher(casHash).matches()) {
            throw new IllegalArgumentException("Invalid CAS hash. Expected 64-character hex string, got: " + casHash);
        }
        Path targetFile = getPathForHash(casHash);
        if (Files.exists(targetFile)) {
            // Write immutability guard: CAS content is immutable once written
            return;
        }
        try {
            Files.createDirectories(targetFile.getParent());
            Files.write(targetFile, content);
        } catch (IOException e) {
            throw new RuntimeException("Failed to write CAS content for hash: " + casHash, e);
        }
    }

    @Override
    public byte[] read(String casHash) {
        if (casHash == null || !HEX_64_PATTERN.matcher(casHash).matches()) {
            throw new IllegalArgumentException("Invalid CAS hash. Expected 64-character hex string, got: " + casHash);
        }
        Path targetFile = getPathForHash(casHash);
        try {
            if (!Files.exists(targetFile)) {
                return null;
            }
            return Files.readAllBytes(targetFile);
        } catch (IOException e) {
            throw new RuntimeException("Failed to read CAS content for hash: " + casHash, e);
        }
    }

    /**
     * Computes the normalized 2/64 sharded file path for a 64-character CAS hash.
     *
     * @param casHash 64-character hexadecimal hash
     * @return resolved path on disk: {@code <root>/<prefix_2>/<full_hash_64>.stvn_cas.stvn}
     */
    public Path getPathForHash(String casHash) {
        String normalized = casHash.toLowerCase(Locale.ROOT);
        String prefix = normalized.substring(0, 2);
        return root.resolve(prefix).resolve(normalized + ".stvn_cas.stvn");
    }
}
