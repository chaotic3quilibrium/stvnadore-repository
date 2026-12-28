package org.stvnadore.repository.client;

import java.util.Optional;

/**
 * Tier 1 request options for {@code POST /api/v1/schemas/{name}} and {@code POST /api/v1/artifacts/binary/{name}}.
 *
 * @param expectedCasHash   optional 64-character lowercase hexadecimal SHA-256 preimage header ({@code X-STVN-Expected-CAS})
 * @param supersedesCasHash optional 64-character lowercase hexadecimal SHA-256 predecessor header ({@code X-STVN-Supersedes-CAS})
 * @param dryRun            {@code true} to execute side-effect-free validation and conflict pre-flight ({@code X-STVN-Dry-Run: true})
 * @since 2.1.0
 */
public record PublishOptions(
    Optional<String> expectedCasHash,
    Optional<String> supersedesCasHash,
    boolean dryRun
) {
    /** Default live publication options without preimage, lineage, or dry-run headers. */
    public static final PublishOptions DEFAULT =
        new PublishOptions(Optional.empty(), Optional.empty(), false);

    /** Side-effect-free dry-run options ({@code X-STVN-Dry-Run: true}) without preimage or lineage headers. */
    public static final PublishOptions DRY_RUN =
        new PublishOptions(Optional.empty(), Optional.empty(), true);

    /**
     * Returns side-effect-free dry-run options ({@code X-STVN-Dry-Run: true}).
     *
     * @return dry-run {@link PublishOptions}
     */
    public static PublishOptions dryRunOnly() {
        return DRY_RUN;
    }

    /**
     * Returns side-effect-free dry-run options carrying optional expected CAS and supersession hashes.
     *
     * @param expectedCasHash   optional expected Document CAS Hash
     * @param supersedesCasHash optional superseded predecessor Document CAS Hash
     * @return dry-run {@link PublishOptions}
     */
    public static PublishOptions dryRun(
        Optional<String> expectedCasHash,
        Optional<String> supersedesCasHash
    ) {
        return new PublishOptions(expectedCasHash, supersedesCasHash, true);
    }

    /**
     * Returns live publication options pinning {@code X-STVN-Expected-CAS}.
     *
     * @param expectedCasHash client-computed 64-hex SHA-256 Document CAS Hash
     * @return {@link PublishOptions} with expected CAS verification
     */
    public static PublishOptions withExpectedCas(String expectedCasHash) {
        return new PublishOptions(Optional.of(expectedCasHash), Optional.empty(), false);
    }

    /**
     * Returns live publication options declaring {@code X-STVN-Supersedes-CAS}.
     *
     * @param supersedesCasHash 64-hex Document CAS Hash of the prior same-domain epoch
     * @return {@link PublishOptions} with evolutionary lineage
     */
    public static PublishOptions withSupersedesCas(String supersedesCasHash) {
        return new PublishOptions(Optional.empty(), Optional.of(supersedesCasHash), false);
    }

    /**
     * Creates custom {@link PublishOptions}.
     *
     * @param expectedCasHash   optional expected 64-hex Document CAS Hash
     * @param supersedesCasHash optional superseded 64-hex Document CAS Hash
     * @param dryRun            whether dry-run mode is enabled
     * @return immutable {@link PublishOptions}
     */
    public static PublishOptions of(
        Optional<String> expectedCasHash,
        Optional<String> supersedesCasHash,
        boolean dryRun
    ) {
        return new PublishOptions(expectedCasHash, supersedesCasHash, dryRun);
    }
}
