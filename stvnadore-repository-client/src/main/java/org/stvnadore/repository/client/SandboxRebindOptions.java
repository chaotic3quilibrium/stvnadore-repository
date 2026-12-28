package org.stvnadore.repository.client;

import java.util.Optional;

/**
 * Tier 1 optimistic compare-and-swap options for {@code PUT /api/v1/sandbox/schemas/{name}}
 * in {@code LOCAL_SANDBOX} governance mode.
 *
 * @param ifMatchCasHash    mandatory 64-character hexadecimal precondition hash sent as {@code If-Match-CAS}
 * @param expectedCasHash   optional 64-character hexadecimal SHA-256 preimage assertion ({@code X-STVN-Expected-CAS})
 * @param supersedesCasHash optional 64-character hexadecimal SHA-256 predecessor hash ({@code X-STVN-Supersedes-CAS})
 * @since 2.1.0
 */
public record SandboxRebindOptions(
    String ifMatchCasHash,
    Optional<String> expectedCasHash,
    Optional<String> supersedesCasHash
) {
    /**
     * Validates that {@code ifMatchCasHash} is non-blank.
     *
     * @param ifMatchCasHash    mandatory {@code If-Match-CAS} precondition hash
     * @param expectedCasHash   optional expected new Document CAS Hash
     * @param supersedesCasHash optional superseded predecessor Document CAS Hash
     * @throws IllegalArgumentException if {@code ifMatchCasHash} is blank
     */
    public SandboxRebindOptions {
        if (ifMatchCasHash.isBlank()) {
            throw new IllegalArgumentException("SandboxRebindOptions ifMatchCasHash must not be blank.");
        }
        ifMatchCasHash = ifMatchCasHash.trim();
    }

    /**
     * Creates {@link SandboxRebindOptions} with the mandatory {@code If-Match-CAS} precondition hash.
     *
     * @param ifMatchCasHash current remote 64-hex Document CAS Hash
     * @return immutable {@link SandboxRebindOptions}
     */
    public static SandboxRebindOptions ofIfMatch(String ifMatchCasHash) {
        return new SandboxRebindOptions(ifMatchCasHash, Optional.empty(), Optional.empty());
    }

    /**
     * Creates {@link SandboxRebindOptions} with optional expected CAS and supersession headers.
     *
     * @param ifMatchCasHash    current remote 64-hex Document CAS Hash
     * @param expectedCasHash   optional expected new 64-hex Document CAS Hash
     * @param supersedesCasHash optional superseded 64-hex Document CAS Hash
     * @return immutable {@link SandboxRebindOptions}
     */
    public static SandboxRebindOptions of(
        String ifMatchCasHash,
        Optional<String> expectedCasHash,
        Optional<String> supersedesCasHash
    ) {
        return new SandboxRebindOptions(ifMatchCasHash, expectedCasHash, supersedesCasHash);
    }
}
