package org.stvnadore.repository.infrastructure;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.stvnadore.repository.domain.SchemaMetadata;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConcurrentHashMapCacheTest {

    private ConcurrentHashMapCache cache;

    @BeforeEach
    void setUp() {
        cache = new ConcurrentHashMapCache();
    }

    @Test
    void testGetMissReturnsEmpty() {
        Optional<SchemaMetadata> result = cache.get("non-existent", "sig123");
        assertTrue(result.isEmpty());
    }

    @Test
    void testPutAndGetHit() {
        SchemaMetadata metadata = new SchemaMetadata("test-schema", "shape-sig-abc", "hash-xyz");
        cache.put(metadata);

        Optional<SchemaMetadata> result = cache.get("test-schema", "shape-sig-abc");
        assertTrue(result.isPresent());
        assertEquals(metadata, result.get());
    }

    @Test
    void testGetMissWithDifferentSignature() {
        SchemaMetadata metadata = new SchemaMetadata("test-schema", "shape-sig-abc", "hash-xyz");
        cache.put(metadata);

        Optional<SchemaMetadata> result = cache.get("test-schema", "different-sig");
        assertTrue(result.isEmpty());
    }

    @Test
    void testInvalidateAndClearEvictTargetedEntries() {
        SchemaMetadata m1 = new SchemaMetadata("alpha.test.stvn_d", "sig1", "1".repeat(64), "test");
        SchemaMetadata m2 = new SchemaMetadata("beta.test.stvn_d", "sig2", "2".repeat(64), "test");
        cache.put(m1);
        cache.put(m2);

        cache.invalidate("alpha.test.stvn_d");
        assertTrue(cache.get("alpha.test.stvn_d", "sig1").isEmpty());
        assertTrue(cache.get("beta.test.stvn_d", "sig2").isPresent());

        cache.clear();
        assertTrue(cache.get("beta.test.stvn_d", "sig2").isEmpty());
    }
}
