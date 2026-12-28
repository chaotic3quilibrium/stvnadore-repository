package org.stvnadore.repository.infrastructure;

import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.ports.VersionCatalogCache;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe pure-JDK implementation of {@link VersionCatalogCache} backed by {@link ConcurrentHashMap}.
 *
 * @since 2.0.0
 */
public class ConcurrentHashMapCache implements VersionCatalogCache {

    private final ConcurrentHashMap<String, SchemaMetadata> cache = new ConcurrentHashMap<>();

    /**
     * Constructs a new empty {@link ConcurrentHashMapCache}.
     */
    public ConcurrentHashMapCache() {
    }

    @Override
    public Optional<SchemaMetadata> get(String schemaName, String shapeSignature) {
        String key = buildKey(schemaName, shapeSignature);
        return Optional.ofNullable(cache.get(key));
    }

    @Override
    public void put(SchemaMetadata metadata) {
        String key = buildKey(metadata.schemaName(), metadata.shapeSignature());
        cache.put(key, metadata);
    }

    @Override
    public void invalidate(String schemaName) {
        String prefix = schemaName + ':';
        cache.keySet().removeIf(k -> k.startsWith(prefix));
    }

    @Override
    public void clear() {
        cache.clear();
    }

    private static String buildKey(String schemaName, String shapeSignature) {
        return schemaName + ':' + shapeSignature;
    }
}
