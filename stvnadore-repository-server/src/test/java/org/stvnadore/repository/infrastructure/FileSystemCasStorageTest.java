package org.stvnadore.repository.infrastructure;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.stvnadore.repository.domain.CasStorageIOException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileSystemCasStorageTest {

    @TempDir
    Path tempDir;

    private FileSystemCasStorage storage;

    @BeforeEach
    void setUp() {
        storage = new FileSystemCasStorage(tempDir);
    }

    @Test
    void testWriteAndReadSuccess() throws IOException {
        String casHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        byte[] content = "test content".getBytes(StandardCharsets.UTF_8);

        storage.write(casHash, content);

        String prefix = casHash.substring(0, 2);
        Path expectedFile = tempDir.resolve(prefix).resolve(casHash + ".stvn_cas.stvn");
        assertTrue(Files.exists(expectedFile));
        assertArrayEquals(content, Files.readAllBytes(expectedFile));

        Optional<byte[]> readContent = storage.read(casHash);
        assertTrue(readContent.isPresent());
        assertArrayEquals(content, readContent.get());
        assertTrue(storage.isWritable());
    }

    @Test
    void testNonCanonicalFileNamesAreIgnoredWithoutLegacyShims() throws IOException {
        String casHash = "ab1216bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        String prefix = casHash.substring(0, 2);
        Path dir = tempDir.resolve(prefix);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(casHash + ".txt"), "unrecognized artifact");

        assertTrue(storage.read(casHash).isEmpty(), "Storage must read exclusively <prefix_2>/<hash_64>.stvn_cas.stvn");
    }

    @Test
    void testWriteImmutabilityGuardVsSandboxSameHashReplaceAndArchival() {
        String casHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        byte[] originalContent = "original content".getBytes(StandardCharsets.UTF_8);
        byte[] modifiedContent = "mutated content".getBytes(StandardCharsets.UTF_8);

        storage.write(casHash, originalContent);
        storage.write(casHash, modifiedContent);
        assertArrayEquals(originalContent, storage.read(casHash).orElseThrow());

        // Sandbox same-hash comment/layout update replaces active shard in place
        storage.writeOrReplaceSandboxShard(casHash, modifiedContent);
        assertArrayEquals(modifiedContent, storage.read(casHash).orElseThrow());

        // Sandbox archival moves shard to .sandbox_superseded/
        assertTrue(storage.archiveSuperseded(casHash, "SANDBOX_REBIND"));
        assertTrue(storage.read(casHash).isEmpty());
        assertTrue(Files.isDirectory(tempDir.resolve(FileSystemCasStorage.SANDBOX_SUPERSEDED_DIR)));
    }

    @Test
    void testArchiveAllActiveShardsMovesOnlyActiveShards() {
        String hash1 = "11".repeat(32);
        String hash2 = "22".repeat(32);
        storage.write(hash1, "shard1".getBytes(StandardCharsets.UTF_8));
        storage.write(hash2, "shard2".getBytes(StandardCharsets.UTF_8));

        int archived = storage.archiveAllActiveShards("SANDBOX_RESET");
        assertEquals(2, archived);
        assertTrue(storage.read(hash1).isEmpty());
        assertTrue(storage.read(hash2).isEmpty());
    }

    @Test
    void testWriteFailsWithCasStorageIOExceptionWhenRootIsRegularFile() throws IOException {
        Path blockingFile = tempDir.resolve("file_not_dir");
        Files.writeString(blockingFile, "blocked");
        FileSystemCasStorage brokenStorage = new FileSystemCasStorage(blockingFile);

        assertFalse(brokenStorage.isWritable());
        assertThrows(
            CasStorageIOException.class,
            () -> brokenStorage.write("aa".repeat(32), "payload".getBytes(StandardCharsets.UTF_8))
        );
    }

    @Test
    void testReadNonExistentReturnsEmpty() {
        String casHash = "ffff16bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        assertTrue(storage.read(casHash).isEmpty());
    }

    @Test
    void testInvalidHashThrowsException() {
        assertThrows(IllegalArgumentException.class, () -> storage.write("abc", new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> storage.read("abc"));
        String nonHex64 = "zz7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        assertThrows(IllegalArgumentException.class, () -> storage.write(nonHex64, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> storage.read(nonHex64));
    }
}
