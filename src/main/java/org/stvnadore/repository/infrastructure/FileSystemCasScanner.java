package org.stvnadore.repository.infrastructure;

import org.jspecify.annotations.Nullable;
import org.stvnadore.repository.ports.CasDirectoryScannerPort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Local filesystem implementation of {@link CasDirectoryScannerPort}.
 * Walks the 2/64 sharded CAS directory for {@code .stvn_cas.stvn} envelopes,
 * skipping {@code .quarantine/} subdirectories.
 */
public class FileSystemCasScanner implements CasDirectoryScannerPort {
    private static final String CAS_ENVELOPE_SUFFIX = ".stvn_cas.stvn";
    private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private final Path root;

    /**
     * Constructs a {@link FileSystemCasScanner} for the specified root directory.
     *
     * @param root the base directory path of the CAS store
     */
    public FileSystemCasScanner(Path root) {
        this.root = root;
    }

    @Override
    public List<String> listAllCasHashes() {
        if (!Files.exists(root)) {
            return Collections.emptyList();
        }
        try (Stream<Path> stream = Files.walk(root)) {
            return stream
                .filter(Files::isRegularFile)
                .filter(path -> !path.toString().contains(".quarantine"))
                .filter(path -> path.getFileName().toString().endsWith(CAS_ENVELOPE_SUFFIX))
                .map(this::extractHashFromPath)
                .filter(hash -> hash != null && HEX_64_PATTERN.matcher(hash).matches())
                .toList();
        } catch (IOException e) {
            throw new RuntimeException("Failed to scan CAS directory: " + root, e);
        }
    }

    private @Nullable String extractHashFromPath(Path path) {
        String filename = path.getFileName().toString();
        if (filename.endsWith(CAS_ENVELOPE_SUFFIX)) {
            return filename.substring(0, filename.length() - CAS_ENVELOPE_SUFFIX.length());
        }
        return null;
    }
}
