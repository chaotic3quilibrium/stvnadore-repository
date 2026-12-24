package org.stvnadore.repository.infrastructure;

import org.stvnadore.repository.domain.CasStorageIOException;
import org.stvnadore.repository.ports.CasDirectoryScannerPort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Local filesystem implementation of {@link CasDirectoryScannerPort}.
 * <p>
 * Walks active 2/64 sharded CAS directories for {@code <hash_64>.stvn_cas.stvn} envelopes while
 * skipping dot-prefixed isolation folders ({@code .quarantine/} and {@code .sandbox_superseded/}).
 *
 * @since 2.0.0
 */
public class FileSystemCasScanner implements CasDirectoryScannerPort {

    private static final String CAS_ENVELOPE_SUFFIX = ".stvn_cas.stvn";
    private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private final Path root;

    /**
     * Constructs a {@link FileSystemCasScanner} rooted at {@code root}.
     *
     * @param root base directory path of the 2/64 CAS store
     */
    public FileSystemCasScanner(Path root) {
        this.root = root;
    }

    @Override
    public List<String> listAllCasHashes() {
        if (!Files.exists(root)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(root)) {
            return stream
                .filter(Files::isRegularFile)
                .filter(this::isActiveShardPath)
                .map(this::extractHashFromPath)
                .flatMap(Optional::stream)
                .filter(hash -> HEX_64_PATTERN.matcher(hash).matches())
                .sorted()
                .toList();
        } catch (IOException e) {
            throw new CasStorageIOException("Failed to scan CAS directory: " + root, e);
        }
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

    private Optional<String> extractHashFromPath(Path path) {
        String filename = path.getFileName().toString();
        if (filename.endsWith(CAS_ENVELOPE_SUFFIX)) {
            return Optional.of(filename.substring(0, filename.length() - CAS_ENVELOPE_SUFFIX.length()));
        }
        return Optional.empty();
    }
}
