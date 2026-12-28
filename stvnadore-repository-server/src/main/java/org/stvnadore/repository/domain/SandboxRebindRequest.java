package org.stvnadore.repository.domain;

import java.util.Arrays;
import java.util.Optional;

/**
 * Tier 1 command record for an atomic compare-and-swap {@code LOCAL_SANDBOX} draft rebind
 * ({@code PUT /api/v1/sandbox/schemas/{name}}).
 *
 * @param schemaName        target schema filename
 * @param ifMatchCasHash    required 64-hex {@code If-Match-CAS} precondition digest
 * @param sourceText        optional UTF-8 {@code .stvn_d} source text
 * @param binaryPayload     optional Strategy {@code 0x08} {@code .stvn_bd} binary bytes
 * @param expectedCasHash   optional {@code X-STVN-Expected-CAS} preimage digest
 * @param supersedesCasHash optional {@code X-STVN-Supersedes-CAS} lineage pointer
 * @param principal         authenticated or anonymous caller principal
 * @since 2.1.0
 */
public record SandboxRebindRequest(
    String schemaName,
    String ifMatchCasHash,
    Optional<String> sourceText,
    Optional<byte[]> binaryPayload,
    Optional<String> expectedCasHash,
    Optional<String> supersedesCasHash,
    AuthPrincipal principal
) {
    /**
     * Defensively copies {@code binaryPayload} when present.
     *
     * @param schemaName        target schema filename
     * @param ifMatchCasHash    expected current CAS digest
     * @param sourceText        optional UTF-8 STVN text
     * @param binaryPayload     optional binary bytes
     * @param expectedCasHash   optional expected new CAS hash
     * @param supersedesCasHash optional superseded CAS hash
     * @param principal         caller principal
     */
    public SandboxRebindRequest {
        binaryPayload = binaryPayload.map(b -> Arrays.copyOf(b, b.length));
    }
}
