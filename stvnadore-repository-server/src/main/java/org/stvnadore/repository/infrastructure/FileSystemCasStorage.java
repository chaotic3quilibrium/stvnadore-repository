package org.stvnadore.repository.infrastructure;

import org.stvnadore.repository.domain.CasStorageIOException;
import org.stvnadore.repository.ports.CasStoragePort;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Filesystem implementation of {@link CasStoragePort} enforcing STVN 2/64 path sharding
 * ({@code <root>/<hash_prefix_2>/<full_hash_64>.stvn_cas.stvn}), fail-closed {@link CasStorageIOException}
 * durability signaling, and {@code .sandbox_superseded/} isolation archival.
 *
 * @since 2.0.0
 */
public class FileSystemCasStorage implements CasStoragePort {

    /** Directory under {@code <CAS_ROOT>} holding superseded or reset {@code LOCAL_SANDBOX} shards. */
    public static final String SANDBOX_SUPERSEDED_DIR = ".sandbox_superseded";

    private static final String CAS_ENVELOPE_SUFFIX = ".stvn_cas.stvn";
    private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");
    private final Path root;

    /**
     * Constructs a new {@link FileSystemCasStorage} rooted at {@code root}.
     *
     * @param root base storage directory path
     */
    public FileSystemCasStorage(Path root) {
        this.root = root;
    }

    @Override
    public void write(String casHash, byte[] content) {
        validateCasHash(casHash);
        Path targetFile = getPathForHash(casHash);
        if (Files.exists(targetFile)) {
            // Write-immutability guard: once persisted, an active CAS shard is immutable
            return;
        }
        try {
            Optional<Path> parentOpt = Optional.ofNullable(targetFile.getParent());
            if (parentOpt.isPresent()) {
                Files.createDirectories(parentOpt.get());
            }
            Files.write(targetFile, content);
        } catch (IOException e) {
            throw new CasStorageIOException("Failed to write CAS content for hash: " + casHash, e);
        }
    }

    @Override
    public void writeOrReplaceSandboxShard(String casHash, byte[] content) {
        validateCasHash(casHash);
        Path targetFile = getPathForHash(casHash);
        try {
            Optional<Path> parentOpt = Optional.ofNullable(targetFile.getParent());
            if (parentOpt.isPresent()) {
                Files.createDirectories(parentOpt.get());
            }
            Files.write(
                targetFile,
                content,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
            );
        } catch (IOException e) {
            throw new CasStorageIOException("Failed to update sandbox CAS shard for hash: " + casHash, e);
        }
    }

    @Override
    public Optional<byte[]> read(String casHash) {
        validateCasHash(casHash);
        Path targetFile = getPathForHash(casHash);
        try {
            if (!Files.exists(targetFile)) {
                return Optional.empty();
            }
            return Optional.of(Files.readAllBytes(targetFile));
        } catch (IOException e) {
            throw new CasStorageIOException("Failed to read CAS content for hash: " + casHash, e);
        }
    }

    @Override
    public boolean archiveSuperseded(String casHash, String reason) {
        validateCasHash(casHash);
        Path sourceFile = getPathForHash(casHash);
        if (!Files.exists(sourceFile)) {
            return false;
        }
        Path supersededDir = root.resolve(SANDBOX_SUPERSEDED_DIR);
        String archiveName = sourceFile.getFileName().toString() + "." + System.currentTimeMillis() + "." + reason;
        Path targetFile = supersededDir.resolve(archiveName);
        try {
            Files.createDirectories(supersededDir);
            moveAtomicallyOrFallback(sourceFile, targetFile);
            return true;
        } catch (IOException e) {
            throw new CasStorageIOException("Failed to archive superseded sandbox CAS shard: " + casHash, e);
        }
    }

    @Override
    public int archiveAllActiveShards(String reason) {
        if (!Files.exists(root)) {
            return 0;
        }
        try {
            List<Path> activeFiles;
            try (Stream<Path> walk = Files.walk(root)) {
                activeFiles = walk
                    .filter(Files::isRegularFile)
                    .filter(this::isActiveShardPath)
                    .toList();
            }
            if (activeFiles.isEmpty()) {
                return 0;
            }
            Path supersededDir = root.resolve(SANDBOX_SUPERSEDED_DIR);
            Files.createDirectories(supersededDir);
            long timestamp = System.currentTimeMillis();
            int moved = 0;
            for (Path source : activeFiles) {
                String archiveName = source.getFileName().toString() + "." + timestamp + "." + moved + "." + reason;
                moveAtomicallyOrFallback(source, supersededDir.resolve(archiveName));
                moved++;
            }
            return moved;
        } catch (IOException e) {
            throw new CasStorageIOException("Failed to archive active sandbox CAS shards under: " + root, e);
        }
    }

    @Override
    public boolean isWritable() {
        try {
            if (Files.exists(root) && !Files.isDirectory(root)) {
                return false;
            }
            Files.createDirectories(root);
            Path probe = Files.createTempFile(root, ".cas_health_probe_", ".tmp");
            Files.deleteIfExists(probe);
            return true;
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    /**
     * Computes the normalized 2/64 sharded file path for a 64-character Document CAS Hash.
     *
     * @param casHash 64-character hexadecimal SHA-256 digest
     * @return resolved path {@code <root>/<prefix_2>/<full_hash_64>.stvn_cas.stvn}
     */
    public Path getPathForHash(String casHash) {
        validateCasHash(casHash);
        String normalized = casHash.toLowerCase(Locale.ROOT);
        String prefix = normalized.substring(0, 2);
        return root.resolve(prefix).resolve(normalized + CAS_ENVELOPE_SUFFIX);
    }

    private boolean isActiveShardPath(Path path) {
        Path relative = root.relativize(path);
        for (Path segment : relative) {
            if (segment.toString().startsWith(".")) {
                return false;
            }
        }
        return path.getFileName().toString().endsWith(CAS_ENVELOPE_SUFFIX);
    }

    private static void validateCasHash(String casHash) {
        if (!HEX_64_PATTERN.matcher(casHash).matches()) {
            throw new IllegalArgumentException(
                "Invalid CAS hash. Expected 64-character hexadecimal string, got: " + casHash
            );
        }
    }

    private static void moveAtomicallyOrFallback(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
