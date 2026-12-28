package org.stvnadore.repository.domain;

import org.stvnadore.repository.protocol.SchemaCatalogEntry;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * Immutable catalog metadata record capturing the authoritative nominal schema filename,
 * canonical flattened shape signature, 64-hex Document CAS Hash, domain, supersession lineage,
 * and UTC registration timestamp.
 *
 * @param schemaName        authoritative catalog filename ({@code <name>.<domain>.stvn_d})
 * @param shapeSignature    zero-bracket canonical flattened structural shape preimage
 * @param casHash           64-character lowercase hexadecimal SHA-256 Document CAS Hash
 * @param domain            logical POSIX {@code #domain} namespace
 * @param supersedesCasHash optional prior same-domain 64-hex Document CAS Hash
 * @param createdAt         microsecond-normalized UTC registration timestamp
 * @param warningsCount     non-negative count of non-blocking compiler warnings ({@code W002}, {@code W003})
 * @since 2.0.0
 */
public record SchemaMetadata(
    String schemaName,
    String shapeSignature,
    String casHash,
    String domain,
    Optional<String> supersedesCasHash,
    OffsetDateTime createdAt,
    int warningsCount
) {
    /**
     * Normalizes {@code createdAt} to UTC microsecond precision for deterministic JDBC parity.
     *
     * @param schemaName        authoritative catalog filename
     * @param shapeSignature    canonical flattened shape preimage
     * @param casHash           64-hex Document CAS Hash
     * @param domain            POSIX domain namespace
     * @param supersedesCasHash optional superseded Document CAS Hash
     * @param createdAt         registration timestamp
     * @param warningsCount     non-negative warning count
     */
    public SchemaMetadata {
        if (warningsCount < 0) {
            throw new IllegalArgumentException("warningsCount must be >= 0, got: " + warningsCount);
        }
        createdAt = createdAt.withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * Convenience constructor defaulting lineage to empty, {@code createdAt} to current UTC time, and {@code warningsCount} to {@code 0}.
     *
     * @param schemaName     authoritative catalog filename
     * @param shapeSignature canonical flattened structural shape signature
     * @param casHash        64-character lowercase hexadecimal SHA-256 content address
     * @param domain         logical namespace domain of the schema
     */
    public SchemaMetadata(String schemaName, String shapeSignature, String casHash, String domain) {
        this(
            schemaName,
            shapeSignature,
            casHash,
            domain,
            Optional.empty(),
            OffsetDateTime.now(ZoneOffset.UTC),
            0
        );
    }

    /**
     * Backward-compatible constructor defaulting {@code domain} to {@code "default"}.
     *
     * @param schemaName     authoritative catalog filename
     * @param shapeSignature canonical flattened structural shape signature
     * @param casHash        64-character lowercase hexadecimal SHA-256 content address
     */
    public SchemaMetadata(String schemaName, String shapeSignature, String casHash) {
        this(schemaName, shapeSignature, casHash, "default");
    }

    /**
     * Returns a copy of this metadata carrying an updated non-blocking warning count.
     *
     * @param updatedWarningsCount non-negative warning count
     * @return updated {@link SchemaMetadata}
     */
    public SchemaMetadata withWarningsCount(int updatedWarningsCount) {
        return new SchemaMetadata(
            schemaName,
            shapeSignature,
            casHash,
            domain,
            supersedesCasHash,
            createdAt,
            updatedWarningsCount
        );
    }

    /**
     * Projects this server metadata record into a control-plane {@link SchemaCatalogEntry}.
     *
     * @return immutable wire {@link SchemaCatalogEntry}
     */
    public SchemaCatalogEntry toCatalogEntry() {
        return new SchemaCatalogEntry(
            schemaName,
            domain,
            casHash,
            supersedesCasHash,
            createdAt,
            warningsCount
        );
    }
}
