package org.stvnadore.repository.domain;

import java.util.Arrays;
import java.util.Optional;

/**
 * Tier 1 command record for publishing or dry-run validating a textual {@code .stvn_d} or binary
 * Strategy {@code 0x08} {@code .stvn_bd} schema artifact.
 *
 * @param schemaName        submitted filename path parameter
 * @param sourceText        optional UTF-8 STVN definitions source text
 * @param binaryPayload     optional Strategy {@code 0x08} binary frame bytes
 * @param expectedCasHash   optional {@code X-STVN-Expected-CAS} 64-hex preimage assertion
 * @param supersedesCasHash optional {@code X-STVN-Supersedes-CAS} 64-hex lineage pointer
 * @param dryRun            {@code true} when {@code X-STVN-Dry-Run: true} is requested
 * @param principal         authenticated or anonymous caller principal
 * @since 2.0.0
 */
public record PublishRequest(
    String schemaName,
    Optional<String> sourceText,
    Optional<byte[]> binaryPayload,
    Optional<String> expectedCasHash,
    Optional<String> supersedesCasHash,
    boolean dryRun,
    AuthPrincipal principal
) {
    /**
     * Defensively copies {@code binaryPayload} when present.
     *
     * @param schemaName        submitted filename path parameter
     * @param sourceText        optional UTF-8 STVN definitions source text
     * @param binaryPayload     optional binary frame bytes
     * @param expectedCasHash   optional expected CAS hash
     * @param supersedesCasHash optional prior epoch CAS hash
     * @param dryRun            whether dry-run mode is enabled
     * @param principal         caller principal
     */
    public PublishRequest {
        binaryPayload = binaryPayload.map(b -> Arrays.copyOf(b, b.length));
    }

    /**
     * Constructs a default textual schema publication request without optional headers.
     *
     * @param schemaName submitted schema filename
     * @param sourceText raw UTF-8 STVN schema source content
     */
    public PublishRequest(String schemaName, String sourceText) {
        this(
            schemaName,
            Optional.of(sourceText),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            false,
            AuthPrincipal.ANONYMOUS
        );
    }

    /**
     * Constructs a default binary schema publication request without optional headers.
     *
     * @param schemaName    submitted schema filename
     * @param binaryPayload raw Strategy {@code 0x08} binary payload bytes
     */
    public PublishRequest(String schemaName, byte[] binaryPayload) {
        this(
            schemaName,
            Optional.empty(),
            Optional.of(binaryPayload),
            Optional.empty(),
            Optional.empty(),
            false,
            AuthPrincipal.ANONYMOUS
        );
    }
}
