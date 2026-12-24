package org.stvnadore.repository.infrastructure;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileSystemCasScannerTest {

    @TempDir
    Path tempDir;

    private FileSystemCasScanner scanner;

    @BeforeEach
    void setUp() {
        scanner = new FileSystemCasScanner(tempDir);
    }

    @Test
    void testScanEmptyDirectory() {
        List<String> hashes = scanner.listAllCasHashes();
        assertTrue(hashes.isEmpty());
    }

    @Test
    void testScanNonExistentDirectory() {
        FileSystemCasScanner nonExistentScanner = new FileSystemCasScanner(tempDir.resolve("does-not-exist"));
        List<String> hashes = nonExistentScanner.listAllCasHashes();
        assertTrue(hashes.isEmpty());
    }

    @Test
    void testScanTraversesStrictlyActive2By64EnvelopesAndExcludesQuarantineAndSandboxSuperseded() throws IOException {
        String hash1 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

        // Create canonical 2/64 path (.stvn_cas.stvn)
        Path dir1 = tempDir.resolve("ba");
        Files.createDirectories(dir1);
        Path file1 = dir1.resolve(hash1 + ".stvn_cas.stvn");
        Files.writeString(file1, "envelope data 1");

        // Create non-canonical files that must be ignored
        Files.writeString(dir1.resolve("invalid.txt"), "txt data");
        Files.writeString(dir1.resolve("short.stvn_cas.stvn"), "short hash");

        // Create files in .quarantine and .sandbox_superseded directories that must be excluded
        Path quarantineDir = tempDir.resolve(".quarantine");
        Files.createDirectories(quarantineDir);
        Files.writeString(
            quarantineDir.resolve("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ae.stvn_cas.stvn"),
            "quarantined"
        );

        Path supersededDir = tempDir.resolve(".sandbox_superseded");
        Files.createDirectories(supersededDir);
        Files.writeString(
            supersededDir.resolve("ca7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015af.stvn_cas.stvn"),
            "superseded"
        );
        Files.writeString(
            supersededDir.resolve("da7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015b0.stvn_cas.stvn.1772399100000.SANDBOX_REBIND"),
            "archived_rebind"
        );

        List<String> hashes = scanner.listAllCasHashes();
        assertEquals(List.of(hash1), hashes);
        assertFalse(hashes.contains("short"));
    }
}
